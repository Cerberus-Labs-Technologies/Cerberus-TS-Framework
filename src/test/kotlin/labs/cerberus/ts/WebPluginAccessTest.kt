package labs.cerberus.ts

import labs.cerberus.ts.service.*
import labs.cerberus.ts.web.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URI
import java.net.http.*
import java.nio.file.Path
import java.util.concurrent.atomic.*
import kotlin.test.*

/** What a plugin can rely on when it grants access to single web accounts. */
class WebPluginAccessTest {
    @TempDir lateinit var directory: Path
    private lateinit var web: WebInterfaceService
    private fun page(id: String) = WebPage(id, id, module = "index.js")
    private val resource: (String) -> InputStream? = { ByteArrayInputStream("export function mount(){}".toByteArray()) }
    private fun fixture(routes: (RestService) -> List<AutoCloseable>) = WebFixture(directory) { _, rest ->
        web = WebInterfaceService(rest, emptyMap())
        listOf(web, rest.route("GET", "/api/web/status") { RestResponse() }, rest.route("GET", "/api/plugins/music/bots") { RestResponse() }) + routes(rest)
    }

    @Test fun `game server accounts reach only the game server plugin and their own page`() {
        fixture { rest -> listOf(rest.route("POST", "/api/plugins/pelican/servers") { RestResponse(201) }, rest.route("GET", "/api/plugins/pelican/servers") { RestResponse() }) }.use { web ->
            web.session("Owner", WebAccounts.Role.ADMIN)
            this.web.register("music", "Musik", page("control"), mapOf("index.js" to "a"), resource)
            this.web.register("pelican", "Gameserver", page("servers"), mapOf("index.js" to "a"), resource)
            val player = web.session("Player", WebAccounts.Role.GAMESERVER)
            web.expect(201, "POST", "/api/plugins/pelican/servers", emptyMap<String, Any>(), player)
            web.expect(200, "GET", "/api/plugins/pelican/servers", headers = player)
            assertEquals(listOf("pelican"), web.expect(200, "GET", "/api/web/pages", headers = player).map { it["plugin"].asText() })
            for (path in listOf("/api/web/status", "/api/web/audit", "/api/plugins/music/bots", "/api/plugins/pelicanx/servers"))
                web.expect(403, "GET", path, headers = player)
        }
    }
    @Test fun `the game server plugin decides itself about writes of every other role`() {
        fixture { rest -> listOf(rest.route("POST", "/api/plugins/pelican/servers") { RestResponse(201) }, rest.route("POST", "/api/plugins/other/x") { RestResponse(201) }) }.use { web ->
            web.session("Owner", WebAccounts.Role.ADMIN)
            for (role in listOf(WebAccounts.Role.VIEWER, WebAccounts.Role.MUSIC)) {
                val login = web.session("User$role", role)
                web.expect(201, "POST", "/api/plugins/pelican/servers", emptyMap<String, Any>(), login)
                web.expect(403, "POST", "/api/plugins/other/x", emptyMap<String, Any>(), login)
            }
        }
    }
    @Test fun `a plugin learns which account is calling and nothing for a token`() {
        val seen = AtomicReference<WebAccounts.User?>()
        fixture { rest -> listOf(rest.route("POST", "/api/plugins/pelican/who") { seen.set(it.webUser); RestResponse() }) }.use { web ->
            web.session("Owner", WebAccounts.Role.ADMIN)
            val player = web.session("Player", WebAccounts.Role.GAMESERVER)
            web.expect(200, "POST", "/api/plugins/pelican/who", emptyMap<String, Any>(), player)
            assertEquals("Player", seen.get()?.username); assertEquals(WebAccounts.Role.GAMESERVER, seen.get()?.role)
            assertEquals(web.accounts.users().first { it.username == "Player" }.id, seen.get()?.id)
            web.expect(200, "POST", "/api/plugins/pelican/who", emptyMap<String, Any>())
            assertNull(seen.get())
        }
    }
    @Test fun `a page with its own rule is listed only for accounts it accepts`() {
        fixture { emptyList() }.use { web ->
            val owner = web.session("Owner", WebAccounts.Role.ADMIN); val reader = web.session("Reader", WebAccounts.Role.VIEWER)
            this.web.register("open", "Offen", page("all"), mapOf("index.js" to "a"), resource)
            this.web.register("closed", "Eigen", page("some"), mapOf("index.js" to "a"), { it.username == "Owner" }, resource)
            fun listed(headers: Map<String, String>) = web.expect(200, "GET", "/api/web/pages", headers = headers).map { it["plugin"].asText() }.toSet()
            assertEquals(setOf("open", "closed"), listed(owner)); assertEquals(setOf("open"), listed(reader))
            assertEquals(setOf("open"), listed(mapOf("Authorization" to "Bearer ${web.read}")))
        }
    }
    @Test fun `plugins write their own entries into the change log`() {
        fixture { rest -> listOf(rest.route("POST", "/api/plugins/pelican/servers") { it.audit("Gameserver erstellt", "Survival"); RestResponse(201) },
            rest.route("POST", "/api/plugins/pelican/power") { RestResponse() },
            rest.route("POST", "/api/plugins/pelican/refused") { it.audit("Gameserver erstellt", "Zu viel"); RestResponse(409) }) }.use { web ->
            web.session("Owner", WebAccounts.Role.ADMIN)
            val player = web.session("Player", WebAccounts.Role.GAMESERVER)
            web.expect(201, "POST", "/api/plugins/pelican/servers", emptyMap<String, Any>(), player)
            web.expect(200, "POST", "/api/plugins/pelican/power", emptyMap<String, Any>(), player)
            web.expect(409, "POST", "/api/plugins/pelican/refused", emptyMap<String, Any>(), player)
            val entry = web.audit().single()
            assertEquals(listOf("Player", "Gameserver erstellt", "Survival"), listOf("actor", "action", "detail").map { entry[it].asText() })
        }
    }
    @Test fun `stream routes pass bodies through beyond the memory limit and refuse unknown or excessive sizes`() {
        val received = AtomicLong(); val closed = AtomicBoolean(); val size = 40L * 1024 * 1024
        fun zeros(length: Long) = object : InputStream() {
            private var left = length
            override fun read() = if (left-- > 0) 7 else -1
            override fun read(target: ByteArray, offset: Int, count: Int): Int {
                if (left <= 0) return -1
                val n = minOf(count.toLong(), left).toInt(); target.fill(7, offset, offset + n); left -= n; return n
            }
            override fun close() { closed.set(true) }
        }
        fixture { rest -> listOf(
            rest.streamRoute("POST", "/api/plugins/pelican/files", size) { request, body ->
                assertEquals(0, request.body.size); received.set(body.transferTo(java.io.OutputStream.nullOutputStream())); RestResponse(body = mapOf("by" to request.webUser?.username)) },
            rest.streamRoute("POST", "/api/plugins/pelican/small", 10) { _, body -> RestResponse(body = mapOf("size" to body.readAllBytes().size)) },
            rest.route("GET", "/api/plugins/pelican/files") { RestResponse(body = StreamBody(size, zeros(size)), contentType = "application/octet-stream") },
            rest.route("GET", "/api/plugins/pelican/short") { RestResponse(body = StreamBody(size, zeros(1000)), contentType = "application/octet-stream") }) }.use { web ->
            web.session("Owner", WebAccounts.Role.ADMIN)
            val player = web.session("Player", WebAccounts.Role.GAMESERVER)
            fun upload(publisher: HttpRequest.BodyPublisher, headers: Map<String, String> = player, path: String = "files") = HttpClient.newHttpClient().use { client ->
                client.send(HttpRequest.newBuilder(URI("http://127.0.0.1:${web.rest.port}/api/plugins/pelican/$path")).apply { headers.forEach(::header) }.POST(publisher).build(), HttpResponse.BodyHandlers.ofString()) }
            fun get(path: String) = HttpClient.newHttpClient().use { client ->
                client.send(HttpRequest.newBuilder(URI("http://127.0.0.1:${web.rest.port}/api/plugins/pelican/$path")).apply { player.forEach(::header) }.build(), HttpResponse.BodyHandlers.ofInputStream()).let { it to it.body().use { body -> runCatching { body.transferTo(java.io.OutputStream.nullOutputStream()) } } } }
            val sent = upload(HttpRequest.BodyPublishers.fromPublisher(HttpRequest.BodyPublishers.ofInputStream { zeros(size) }, size))
            assertEquals(200, sent.statusCode(), sent.body()); assertEquals("{\"by\":\"Player\"}", sent.body()); assertEquals(size, received.get())
            assertEquals(411, upload(HttpRequest.BodyPublishers.ofInputStream { zeros(10) }).statusCode())
            assertEquals("{\"size\":10}", upload(HttpRequest.BodyPublishers.ofByteArray(ByteArray(10)), path = "small").body())
            assertEquals(413, upload(HttpRequest.BodyPublishers.ofByteArray(ByteArray(11)), path = "small").statusCode())
            assertEquals(403, upload(HttpRequest.BodyPublishers.ofByteArray(ByteArray(3)), player - "X-CSRF-Token").statusCode())
            closed.set(false)
            val (response, length) = get("files")
            assertEquals(size, response.headers().firstValueAsLong("content-length").orElse(-1)); assertEquals(size, length.getOrThrow()); assertTrue(closed.get())
            // A source that ends early must not look like a complete download.
            assertTrue(get("short").second.isFailure)
        }
    }
}
