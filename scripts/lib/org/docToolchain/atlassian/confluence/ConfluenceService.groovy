package org.docToolchain.atlassian.confluence

import org.docToolchain.atlassian.confluence.clients.ConfluenceClient
import org.docToolchain.configuration.ConfigService
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Entities
import org.jsoup.parser.Parser

class ConfluenceService {

    private final ConfigService configService

    ConfluenceService(ConfigService configService) {
        this.configService = configService
    }

    String checkAndBuildCanonicalFileName(String filename) {
            String canonicalFilePath = "${configService.getConfigProperty("docDir")}/${filename.trim()}".trim()
            println "publish ${filename}"

            if (filename ==~ /.*[.](ad|adoc|asciidoc)$/) {
                println "HINT:"
                println "please first convert ${canonicalFilePath} to html by executing generateHTML"
                println "the generated file will be found in ${configService.getConfigProperty("outputPath")}/html5/. and has to be referenced instead of the .adoc file"
                throw new RuntimeException("config problem")
            }
            return canonicalFilePath
    }

    Document parseFile(File htmlFile) {
        String html = htmlFile.getText('utf-8')
        Document dom = Jsoup.parse(html, 'utf-8', Parser.xmlParser())
        dom.outputSettings().prettyPrint(false)//makes html() preserve linebreaks and spacing
        dom.outputSettings().escapeMode(Entities.EscapeMode.xhtml) //This will ensure xhtml validity regarding entities
        dom.outputSettings().charset("UTF-8") //does no harm :-)
        return dom
    }

    ArrayList getKeywords(Document dom) {
        ArrayList keywords = new ArrayList()
        dom.select('meta[name=keywords]').each { kw ->
            kw.attr('content').split(',').each { skw ->
                keywords << skw.trim()
            }
            println "Keywords:" + keywords
        }
        return keywords
    }

    /**
     * True if a page body carries the hash placeholder that
     * Asciidoc2ConfluenceTask.generateAndAttachToC writes into every page it publishes.
     * Pages written by hand carry none.
     */
    static boolean isPublishedByDocToolchain(String storageBody) {
        storageBody != null && (storageBody =~ /hash: #[^#]+#/).find()
    }

    /** UC-3 BR-3.3: the pages below an ancestor that this run did not publish. */
    static List<Map> findUnpublishedPages(Map pagesBelowAncestor, Set<String> publishedIds) {
        pagesBelowAncestor.values().findAll { !publishedIds.contains(it.id?.toString()) } as List
    }

    /**
     * UC-3 BR-3.2/BR-3.3 (#512): deletes the pages below the ancestor that docToolchain
     * published earlier but not in this run, e.g. after a section was renamed or removed.
     * Pages without the docToolchain marker stay. Returns the deleted pages.
     */
    List<Map> deleteOrphanedPages(ConfluenceClient confluenceClient, String ancestorId, Set<String> publishedIds, Integer pageLimit) {
        def pagesBelowAncestor = confluenceClient.fetchPagesByAncestorId([ancestorId], pageLimit)
        def orphans = findUnpublishedPages(pagesBelowAncestor, publishedIds).findAll { page ->
            def fullPage = confluenceClient.retrieveFullPageById(page.id as String)
            isPublishedByDocToolchain(fullPage?.body?.storage?.value?.toString())
        }
        orphans.each { page ->
            confluenceClient.deletePage(page.id as String)
            println "> deleted orphaned page: ${page.title} (${page.id})"
        }
        println "${orphans.size()} orphaned page(s) deleted below ancestor ${ancestorId}"
        return orphans
    }

    def wipeConfluenceSpace(ConfluenceClient confluenceClient) {
        String spaceKey = configService.getConfigProperty('confluence.spaceKey')
        def allPages = confluenceClient.fetchPagesBySpaceKey(spaceKey, 100)
        println("Deleting ${allPages.size()} pages from space ${spaceKey}")
        allPages.each { key, page ->
            println("Deleting page: [${page.title}]")
            confluenceClient.deletePage(page.id)
        }
        println("Successfully wiped ${spaceKey}")
    }
}
