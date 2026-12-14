package org.docToolchain.tasks

import org.docToolchain.atlassian.confluence.clients.InMemoryConfluenceClient
import org.docToolchain.configuration.ConfigService
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path

/**
 * UC-3 Publish to Confluence: removal of orphaned pages (#512) and moved pages.
 * Each feature names the business rule (BR-3.x in spec/01_use_cases.adoc) it checks.
 */
class Asciidoc2ConfluenceOrphanedPagesSpec extends Specification {

    static final String ANCESTOR = 'Docs Home'
    static final String MARKER_BODY = '<p>old</p><ac:placeholder>hash: #0123456789abcdef#</ac:placeholder>'

    @TempDir
    Path tmp

    InMemoryConfluenceClient confluence
    String ancestorId

    def setup() {
        confluence = new InMemoryConfluenceClient(new ConfigService(config([:])))
        ancestorId = confluence.addPage(ANCESTOR, null, '<p>home</p>')
    }

    def "UC-3 BR-3.3: a section removed from the document deletes its page"() {
        given: 'a document with the sections A and B, published once'
        publish(document(A: [], B: []), [deleteOrphanedPages: true])
        String idOfA = confluence.pageByTitle('A').id

        when: 'section B is renamed to C and the document is published again'
        publish(document(A: [], C: []), [deleteOrphanedPages: true])

        then: 'the page of B is gone, C exists, and A kept its id'
        confluence.pageByTitle('B') == null
        confluence.pageByTitle('C') != null
        confluence.pageByTitle('A').id == idOfA
    }

    def "UC-3 BR-3.1: without the option no page is deleted"() {
        given:
        publish(document(A: [], B: []), [:])

        when:
        publish(document(A: [], C: []), [:])

        then:
        confluence.pageByTitle('B') != null
        confluence.deletedIds.isEmpty()
    }

    def "UC-3 BR-3.3: a page without the docToolchain marker is kept"() {
        given: 'a page written by hand below the ancestor'
        confluence.addPage('Meeting Notes', ancestorId, '<p>written by hand</p>')

        when:
        publish(document(A: []), [deleteOrphanedPages: true])

        then:
        confluence.pageByTitle('Meeting Notes') != null
    }

    def "UC-3 BR-3.2: pages outside the ancestor are never deleted"() {
        given: 'a page published by docToolchain elsewhere in the space'
        confluence.addPage('Other Doc', null, MARKER_BODY)

        when:
        publish(document(A: []), [deleteOrphanedPages: true])

        then:
        confluence.pageByTitle('Other Doc') != null
    }

    def "UC-3 BR-3.2: an input without ancestor is not cleaned up"() {
        given: 'a page with the marker at the top of the space'
        confluence.addPage('Stale', null, MARKER_BODY)

        when: 'the input has no ancestor'
        publish(document(A: []), [deleteOrphanedPages: true], null)

        then:
        confluence.pageByTitle('Stale') != null
        confluence.deletedIds.isEmpty()
    }

    def "UC-3 BR-3.4: nothing is deleted below an ancestor when the run published no page there"() {
        given:
        publish(document(A: [], B: []), [deleteOrphanedPages: true])

        when: 'the document is empty'
        publish('<html><head></head><body><div id="content"></div></body></html>', [deleteOrphanedPages: true])

        then:
        confluence.pageByTitle('A') != null
        confluence.pageByTitle('B') != null
    }

    def "UC-3 BR-3.5: a subpage whose parent section was renamed moves to the new parent"() {
        given: 'chapter A with the subpage A1, published as page tree'
        publish(document(A: ['A1']), [deleteOrphanedPages: true, subpagesForSections: 2])
        String idOfA1 = confluence.pageByTitle('A1').id

        when: 'chapter A is renamed to B'
        publish(document(B: ['A1']), [deleteOrphanedPages: true, subpagesForSections: 2])

        then: 'A1 kept its id and now lives below B, and the old chapter page is gone'
        confluence.pageByTitle('A1').id == idOfA1
        confluence.pageByTitle('A1').parentId == confluence.pageByTitle('B').id
        confluence.pageByTitle('A') == null
    }

    def "UC-3 BR-3.5: a moved page is moved even when its content is unchanged"() {
        given:
        publish(document(A: ['X'], B: []), [subpagesForSections: 2])

        when: 'subsection X moves from chapter A to chapter B, word for word'
        publish(document(A: [], B: ['X']), [subpagesForSections: 2])

        then:
        confluence.pageByTitle('X').parentId == confluence.pageByTitle('B').id
    }

    def "UC-3 BR-3.5: moving and cleaning up also work with a globally configured ancestor"() {
        given: 'the ancestor is set for all inputs, not per input'
        def global = [deleteOrphanedPages: true, subpagesForSections: 2, ancestorId: ancestorId]
        publish(document(A: ['A1']), global, null)

        when:
        publish(document(B: ['A1']), global, null)

        then:
        confluence.pageByTitle('A1').parentId == confluence.pageByTitle('B').id
        confluence.pageByTitle('A') == null
    }

    // --- helpers ---------------------------------------------------------------

    private void publish(String html, Map confluenceOptions, String inputAncestorId = ancestorId) {
        new File(tmp.toFile(), 'doc.html').setText(html, 'utf-8')
        def input = [file: 'doc.html']
        if (inputAncestorId) {
            input.ancestorId = inputAncestorId
        }
        def task = new Asciidoc2ConfluenceTask(config(confluenceOptions + [input: [input]]), tmp.toString())
        task.@confluenceClient = confluence
        task.execute()
    }

    private ConfigObject config(Map confluenceOptions) {
        def config = new ConfigObject()
        config.docDir = tmp?.toString() ?: '.'
        config.confluence.api = 'https://example.atlassian.net/wiki/rest/api'
        config.confluence.credentials = 'user:token'
        config.confluence.spaceKey = 'DOC'
        config.confluence.useV1Api = true
        // as in template_config/Config.groovy
        config.confluence.pagePrefix = ''
        config.confluence.pageSuffix = ''
        confluenceOptions.each { key, value -> config.confluence[key] = value }
        return config
    }

    /** Asciidoctor-style HTML: one sect1 per key, one sect2 per listed child. */
    private static String document(Map<String, List<String>> sections) {
        def body = sections.collect { title, children ->
            def subsections = children.collect { child ->
                "<div class=\"sect2\"><h3 id=\"_${child.toLowerCase()}\">${child}</h3><p>Text of ${child}.</p></div>"
            }.join('')
            "<div class=\"sect1\"><h2 id=\"_${title.toLowerCase()}\">${title}</h2>" +
                "<div class=\"sectionbody\"><p>Text of ${title}.</p>${subsections}</div></div>"
        }.join('\n')
        """<html><head><title>Doc</title></head><body>
<div id="header"><h1>Doc</h1></div>
<div id="content">
<div id="preamble"><div class="sectionbody"><p>Intro.</p></div></div>
${body}
</div></body></html>"""
    }
}
