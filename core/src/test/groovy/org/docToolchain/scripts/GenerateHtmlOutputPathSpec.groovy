package org.docToolchain.scripts

import spock.lang.Specification
import spock.lang.TempDir

/**
 * Acceptance tests for the output layout of the v4 generateHTML task script (issue #1757).
 *
 * Each input file keeps its directory relative to inputPath below build/html5/, so two
 * documents with the same file name in different directories no longer overwrite each
 * other. The script is run the way dtcw4 and the v4 smoke test run task scripts: direct
 * JVM execution via groovy.ui.GroovyMain, with -DdocDir pointing at the project.
 */
class GenerateHtmlOutputPathSpec extends Specification {

    @TempDir
    File projectDir

    // repo root: where scripts/generateHTML.groovy lives (core:test runs from core/)
    private static final File REPO_ROOT = ['.', '..', '../..']
            .collect { new File(it).canonicalFile }
            .find { new File(it, 'scripts/generateHTML.groovy').exists() }

    def setupSpec() {
        assert REPO_ROOT != null: 'could not locate scripts/generateHTML.groovy'
    }

    private void writeConfig(List<String> files) {
        def entries = files.collect { "[file: '${it}', formats: ['html']]" }.join(',\n    ')
        new File(projectDir, 'docToolchainConfig.groovy').text = """
            outputPath = 'build'
            inputPath  = 'src/docs'
            inputFiles = [
                ${entries}
            ]
        """.stripIndent()
    }

    private File source(String path, String text) {
        def f = new File(projectDir, "src/docs/${path}")
        f.parentFile.mkdirs()
        f.text = text
        f
    }

    private File html(String path) {
        new File(projectDir, "build/html5/${path}")
    }

    private Map run() {
        def java = new File(System.getProperty('java.home'), 'bin/java').absolutePath
        def cmd = [java,
                   '-cp', System.getProperty('java.class.path'),
                   "-DdocDir=${projectDir.absolutePath}".toString(),
                   "-Ddtc.scriptsHome=${new File(REPO_ROOT, 'scripts').absolutePath}".toString(),
                   '-DDTC_HEADLESS=true',
                   'groovy.ui.GroovyMain',
                   'scripts/generateHTML.groovy']
        def proc = cmd.execute((String[]) null, REPO_ROOT)
        def out = new StringBuilder()
        def err = new StringBuilder()
        proc.consumeProcessOutput(out, err)
        proc.waitForOrKill(300000)
        [exit: proc.exitValue(), out: out.toString(), err: err.toString()]
    }

    def "same-named inputs in different directories produce separate HTML files"() {
        given: 'two index.adoc files in different directories'
            source('spec/r0/index.adoc', '= Spec\n\nSPEC-CONTENT\n')
            source('architecture/index.adoc', '= Architecture\n\nARCH-CONTENT\n')
            writeConfig(['spec/r0/index.adoc', 'architecture/index.adoc'])

        when: 'generateHTML runs'
            def r = run()

        then: 'each document is written below its own source directory'
            r.exit == 0
            html('spec/r0/index.html').text.contains('SPEC-CONTENT')
            html('architecture/index.html').text.contains('ARCH-CONTENT')
            !html('index.html').exists()
    }

    def "a top-level input still lands directly in build/html5"() {
        given: 'one input file without a subdirectory'
            source('manual.adoc', '= Manual\n\nMANUAL-CONTENT\n')
            writeConfig(['manual.adoc'])

        when:
            def r = run()

        then:
            r.exit == 0
            html('manual.html').text.contains('MANUAL-CONTENT')
    }

    def "two inputs that resolve to the same output file fail the build"() {
        given: 'two sources whose names differ only in the AsciiDoc extension'
            source('guide/index.adoc', '= One\n')
            source('guide/index.asciidoc', '= Two\n')
            writeConfig(['guide/index.adoc', 'guide/index.asciidoc'])

        when:
            def r = run()

        then: 'the build fails with a message naming both inputs, before rendering anything'
            r.exit != 0
            (r.out + r.err).contains('guide/index.adoc')
            (r.out + r.err).contains('guide/index.asciidoc')
            !html('guide/index.html').exists()
    }

    def "image links in a nested document resolve to the copied image"() {
        given: 'a nested document that references an image from the shared images folder'
            source('spec/r0/index.adoc', '= Spec\n\nimage::diagram.png[Diagram]\n')
            def png = new File(projectDir, 'src/docs/images/diagram.png')
            png.parentFile.mkdirs()
            png.bytes = [0x89, 0x50, 0x4E, 0x47] as byte[]
            writeConfig(['spec/r0/index.adoc'])

        when:
            def r = run()

        then: 'the img src, resolved against the HTML file, points at an existing file'
            r.exit == 0
            def page = html('spec/r0/index.html')
            def m = page.text =~ /<img src="([^"]+)"/
            m.find()
            def target = new File(page.parentFile, m.group(1)).canonicalFile
            target.isFile()
            target.bytes == png.bytes
    }
}
