// v4: End-to-end test for scripts/Launcher.groovy multi-task dispatch.
// Runs the real launcher in child JVMs so exit codes and output order are real.
// Usage: java -cp "lib/*" groovy.ui.GroovyMain scripts/lib/LauncherTest.groovy
// (build lib/ first: ./gradlew packageLibs && mkdir -p lib && cp build/lib/*.jar lib/)

import java.nio.file.Files

int passed = 0
int failed = 0
def check = { String name, boolean ok ->
    if (ok) { println "  PASS: ${name}"; passed++ }
    else    { println "  FAIL: ${name}"; failed++ }
}

def findRepoRoot = {
    def configured = System.getProperty('dtc.repoRoot')
    if (configured) return new File(configured).absoluteFile
    def dir = new File('.').canonicalFile
    while (dir != null) {
        if (new File(dir, 'scripts/Launcher.groovy').isFile()) return dir
        dir = dir.parentFile
    }
    new File('.').absoluteFile
}
def repoRoot = findRepoRoot()
def tmp = File.createTempDir('launcher-test', '')
def install = new File(tmp, 'install/scripts')
def project = new File(tmp, 'project')
new File(install, 'lib').mkdirs()
new File(project, 'scripts').mkdirs()
new File(install, 'lib/TaskLauncher.groovy').bytes =
        new File(repoRoot, 'scripts/lib/TaskLauncher.groovy').bytes

def task = { File dir, String name, String marker, String body ->
    new File(dir, "${name}.groovy").text = "#!/usr/bin/env groovy\n// @task\n${marker}${body}\n"
}

// Installed fixture tasks
task(install, 'generateHTML', '', 'println "HTML"')
task(install, 'generatePDF', '', 'println "PDF"')
task(install, 'generateSite', '', 'println "SITE"')
task(install, 'copyTask', '// @args required\n', 'println "COPY:" + (args as List)')
task(install, 'createTask', '// @args optional\n', 'println "CREATE:" + (args as List)')
task(install, 'downloadTemplate', '// @args optional\n', 'println "TEMPLATE:" + (args as List)')
task(install, 'failTask', '', 'println "FAILING"\nSystem.exit 3')

// Project-local fixture task (the issue's repro used validateContent + generateSite)
task(new File(project, 'scripts'), 'validateContent', '', 'println "VALIDATE"')

def classpath = System.getProperty('java.class.path').split(File.pathSeparator).collect { entry ->
    new File(entry).isAbsolute() ? entry : new File(repoRoot, entry).path
}.join(File.pathSeparator)
def javaBin = new File(System.getProperty('java.home'), 'bin/java')
if (!javaBin.exists()) javaBin = new File(System.getProperty('java.home'), 'bin/java.exe')
def launcher = new File(repoRoot, 'scripts/Launcher.groovy').absolutePath

def runLauncher = { File scriptsHome, File docDir, List<String> cliArgs ->
    def cmd = [javaBin.absolutePath.toString(), '-cp', classpath.toString(),
               "-DdocDir=${docDir.absolutePath}".toString(),
               "-Ddtc.scriptsHome=${scriptsHome.absolutePath}".toString(),
               "-Ddtc.repoRoot=${repoRoot.absolutePath}".toString(),
               '-DDTC_HEADLESS=true', 'groovy.ui.GroovyMain',
               launcher.toString()] + cliArgs.collect { it.toString() }
    def pb = new ProcessBuilder(cmd)
    pb.directory(repoRoot)
    pb.environment().remove('DTC_PROJECT_SCRIPTS_DIR')
    def proc = pb.start()
    def out = new ByteArrayOutputStream()
    def err = new ByteArrayOutputStream()
    proc.waitForProcessOutput(out, err)
    def outText = out.toString('UTF-8')
    def errText = err.toString('UTF-8')
    [exit: proc.exitValue(), out: outText, err: errText, all: outText + errText]
}
def runFixture = { List<String> cliArgs -> runLauncher(install, project, cliArgs) }

// The reported bug: project-local task followed by a built-in task
def r = runFixture(['validateContent', 'generateSite'])
check('project-local task then built-in task exits 0', r.exit == 0)
check('both tasks ran in order',
        r.out.contains('VALIDATE') && r.out.contains('SITE') &&
        r.out.indexOf('VALIDATE') < r.out.indexOf('SITE'))

r = runFixture(['generateHTML', 'generatePDF'])
check('two built-in tasks both run in order',
        r.exit == 0 && r.out.contains('HTML') && r.out.contains('PDF') &&
        r.out.indexOf('HTML') < r.out.indexOf('PDF'))

// `copyTask generateHTML` must keep copying generateHTML, not run it
r = runFixture(['copyTask', 'generateHTML'])
check('required positional arg naming a task is not dispatched',
        r.exit == 0 && r.out.contains('COPY:[generateHTML]') &&
        !r.out.readLines().contains('HTML'))

r = runFixture(['copyTask', 'generateHTML', 'generatePDF'])
check('task after a filled required positional arg still runs',
        r.exit == 0 && r.out.contains('COPY:[generateHTML]') &&
        r.out.readLines().contains('PDF') && !r.out.readLines().contains('HTML'))

r = runFixture(['createTask', 'myFoo'])
check('optional positional arg stays with its task',
        r.exit == 0 && r.out.contains('CREATE:[myFoo]'))

r = runFixture(['createTask', 'generateHTML'])
check('task name after an optional-arg task runs as a second task',
        r.exit == 0 && r.out.contains('CREATE:[]') && r.out.readLines().contains('HTML'))

r = runFixture(['downloadTemplate', '--lang=DE', 'generateSite'])
check('option flag does not swallow the following task',
        r.exit == 0 && r.out.contains('TEMPLATE:[--lang=DE]') && r.out.readLines().contains('SITE'))

r = runFixture(['failTask', 'generateSite'])
check('failing task stops the chain with its exit code',
        r.exit == 3 && r.out.contains('FAILING') && !r.out.contains('SITE'))

new File(project, 'escape.groovy').text = "// @task\nprintln 'ESCAPED'\n"
r = runFixture(['../escape'])
check('invalid task name is rejected before resolving a path',
        r.exit == 2 && !r.out.contains('ESCAPED') && r.err.contains("Unknown task '../escape'"))

// --- real installed scripts: copyTask and early-return tasks keep chains alive ---
def realInstall = new File(repoRoot, 'scripts')
def realProject = new File(tmp, 'real-project')
new File(realProject, 'scripts').mkdirs()
new File(realProject, 'src/docs').mkdirs()
new File(realProject, 'docToolchainConfig.groovy').text = """\
inputPath = 'src/docs'
outputPath = 'build'
inputFiles = []
imageDirs = []
"""
// Project override so the chain has a cheap, observable second task.
task(new File(realProject, 'scripts'), 'generateSite', '', 'println "REAL-SITE"')

r = runLauncher(realInstall, realProject, ['copyTask', 'generateHTML'])
check('real copyTask generateHTML copies the task without running it',
        r.exit == 0 &&
        new File(realProject, 'scripts/generateHTML.groovy').isFile() &&
        !r.out.contains('docToolchain v4 — generateHTML') &&
        !r.out.contains('REAL-SITE'))

r = runLauncher(realInstall, realProject, ['exportExcel', 'generateSite'])
check('real exportExcel with no workbooks returns without stopping the chain',
        r.exit == 0 && r.out.contains('No .xlsx files found') && r.out.contains('REAL-SITE'))

r = runLauncher(realInstall, realProject, ['exportPPT', 'generateSite'])
check('real exportPPT with no presentations returns without stopping the chain',
        r.exit == 0 && r.out.contains('No .pptx files found') && r.out.contains('REAL-SITE'))

Files.walk(tmp.toPath()).sorted(Comparator.reverseOrder()).forEach { it.toFile().delete() }

println ""
println "Launcher: ${passed} passed, ${failed} failed"
if (failed > 0) System.exit 1
