package org.docToolchain.atlassian.confluence.clients

import org.docToolchain.configuration.ConfigService

/**
 * A Confluence space kept in memory, for service-level tests of the publishing
 * flow. It mimics the REST behaviour the publisher relies on: titles are unique
 * per space, and deleting a page moves its children up to the deleted page's parent.
 */
class InMemoryConfluenceClient extends ConfluenceClient {

    final Map<String, Map> pages = [:]
    final List<String> deletedIds = []
    private int nextId = 1000

    InMemoryConfluenceClient(ConfigService configService) {
        super(configService)
    }

    String addPage(String title, String parentId, String body) {
        String id = (nextId++).toString()
        pages[id] = [id: id, title: title, parentId: parentId, body: body, version: 1]
        return id
    }

    Map pageByTitle(String title) {
        pages.values().find { it.title == title }
    }

    List<String> childTitles(String parentId) {
        pages.values().findAll { it.parentId == parentId }*.title.sort()
    }

    private Map summary(Map page) {
        [title: page.title, id: page.id, parentId: page.parentId]
    }

    @Override
    Map fetchPagesBySpaceKey(String spaceKey, Integer pageLimit) {
        pages.values().collectEntries { [(it.title.toLowerCase()): summary(it)] }
    }

    @Override
    Map fetchPagesByAncestorId(List<String> pageIds, Integer pageLimit) {
        def result = [:]
        def queue = new ArrayList<String>(pageIds)
        while (!queue.isEmpty()) {
            String parent = queue.remove(0)
            pages.values().findAll { it.parentId == parent }.each { child ->
                result[child.title.toLowerCase()] = summary(child)
                queue << child.id
            }
        }
        return result
    }

    @Override
    def fetchPageByPageId(String id) {
        def page = pages[id]
        if (!page) {
            return null
        }
        [id: page.id, title: page.title, version: [number: page.version],
         body: [storage: [value: page.body]]]
    }

    @Override
    def deletePage(String id) {
        def page = pages.remove(id)
        deletedIds << id
        pages.values().findAll { it.parentId == id }.each { it.parentId = page.parentId }
        return [:]
    }

    @Override
    def updatePage(String pageId, String title, String confluenceSpaceKey, Object localPage, Integer pageVersion, String pageVersionComment, String parentId) {
        def page = pages[pageId]
        page.title = title
        page.body = localPage.toString()
        page.version = pageVersion
        if (parentId) {
            page.parentId = parentId
        }
        return [id: pageId]
    }

    @Override
    def createPage(String title, String confluenceSpaceKey, Object localPage, String pageVersionComment, String parentId) {
        if (pageByTitle(title)) {
            throw new IllegalStateException("A page with title '${title}' already exists in this space")
        }
        return [id: addPage(title, parentId, localPage.toString())]
    }

    @Override
    protected fetchPageIdByName(String name, String spaceKey) {
        def page = pageByTitle(name)
        return page ? [results: [[id: page.id]]] : [results: []]
    }

    @Override
    def verifyCredentials() { [:] }

    @Override
    def addLabel(Object pageId, Object label) { [:] }

    @Override
    def getAttachment(Object pageId, Object filename) { null }

    @Override
    def updateAttachment(String pageId, String attachmentId, InputStream inputStream, String fileName, String note, String localHash) { [:] }

    @Override
    def createAttachment(String pageId, InputStream inputStream, String fileName, String note, String localHash) { [:] }

    @Override
    def attachmentHasChanged(Object attachment, Object localHash) { false }
}
