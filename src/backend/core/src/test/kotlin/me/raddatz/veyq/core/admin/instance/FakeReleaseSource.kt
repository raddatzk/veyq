package me.raddatz.veyq.core.admin.instance

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * An in-test HTTP server standing in for a release source — a mirror in `release_assets.py`'s layout or the GitHub
 * Releases API — that records every request it receives, so a test can assert both what the check read and what it
 * did **not** send (no request at all; nothing naming the running release).
 *
 * Each route answers its [Route]: a body, a status, a delay before the answer, or a redirect. A listing served in pages
 * ([pages], [github]) reads `per_page` and `page` from the query as GitHub does. A path with no route is a 404, which a
 * test notices as a failed check.
 */
class FakeReleaseSource : AutoCloseable {

    /** One request as it arrived: the method, the path with its query, and every header line. */
    data class Seen(val method: String, val uri: String, val headers: List<String>) {
        fun mentions(text: String): Boolean = uri.contains(text) || headers.any { it.contains(text) }
    }

    data class Route(val status: Int = 200, val body: ByteArray = ByteArray(0), val delayMs: Long = 0, val location: String? = null)

    private val routes = mutableMapOf<String, (query: Map<String, String>) -> Route>()
    val seen: MutableList<Seen> = CopyOnWriteArrayList()

    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newFixedThreadPool(4)
        createContext("/") { exchange ->
            exchange.use {
                seen += Seen(
                    it.requestMethod,
                    it.requestURI.toString(),
                    it.requestHeaders.flatMap { (name, values) -> values.map { v -> "$name: $v" } },
                )
                val query = it.requestURI.query.orEmpty().split("&").filter { p -> "=" in p }
                    .associate { p -> p.substringBefore("=") to p.substringAfter("=") }
                val route = synchronized(routes) { routes[it.requestURI.path] }?.invoke(query) ?: Route(status = 404)
                if (route.delayMs > 0) Thread.sleep(route.delayMs)
                route.location?.let { location -> it.responseHeaders.add("Location", location) }
                it.responseHeaders.add("Content-Type", "application/json")
                if (route.body.isEmpty()) {
                    it.sendResponseHeaders(route.status, -1)
                } else {
                    it.sendResponseHeaders(route.status, route.body.size.toLong())
                    it.responseBody.write(route.body)
                }
            }
        }
        start()
    }

    val base: String get() = "http://127.0.0.1:${server.address.port}"

    fun route(path: String, route: Route): FakeReleaseSource = apply { synchronized(routes) { routes[path] = { route } } }

    /** Serve [path] in pages: [page] answers for a page number (from 1) and a page size, GitHub's defaults 1 and 30. */
    fun pages(path: String, page: (number: Int, size: Int) -> Route): FakeReleaseSource = apply {
        synchronized(routes) { routes[path] = { query -> page(query["page"]?.toInt() ?: 1, query["per_page"]?.toInt() ?: 30) } }
    }

    /** Serve [entries] (each a release's JSON, newest first) as GitHub's list: a page past the last is an empty array. */
    fun github(path: String, entries: List<String>): FakeReleaseSource = pages(path) { number, size ->
        Route(body = entries.drop((number - 1) * size).take(size).joinToString(",", "[", "]").toByteArray())
    }

    fun json(path: String, body: String): FakeReleaseSource = route(path, Route(body = body.toByteArray()))

    /**
     * Serve a mirror under [prefix]: `releases.json` listing [releases] (`tag` to `date`), and a manifest per tag whose
     * major is in [unscheduledTags] marked unscheduled.
     */
    fun mirror(prefix: String, releases: List<Pair<String, String>>, unscheduledTags: Set<String> = emptySet()): FakeReleaseSource = apply {
        val list = releases.joinToString(",") { (tag, date) ->
            """{"tag":"$tag","date":"$date","prerelease":false,"manifest":"$tag/manifest.json"}"""
        }
        json("$prefix/releases.json", """{"releases":[$list]}""")
        releases.forEach { (tag, date) -> json("$prefix/$tag/manifest.json", manifest(tag, date, tag in unscheduledTags)) }
    }

    override fun close() = server.stop(0)

    companion object {
        /** One entry of GitHub's list, padded to [bytes] as a real one is by its assets (20–24 KB, measured 2026-12-16). */
        fun githubEntry(tag: String, published: String = "2027-05-01", bytes: Int = 0): String {
            val head = """{"tag_name":"$tag","published_at":"${published}T08:00:00Z","prerelease":false,"draft":false,"body":""""
            return head + "x".repeat(maxOf(0, bytes - head.length - 2)) + "\"}"
        }

        fun manifest(tag: String, date: String, unscheduled: Boolean): String =
            """{"release":"${tag.removePrefix("v")}","date":"$date","images":{"app":"veyq:local","admin":"veyq-admin:local"},"unscheduled":$unscheduled}"""
    }
}
