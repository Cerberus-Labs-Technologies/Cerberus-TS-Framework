package labs.cerberus.ts

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import labs.cerberus.ts.service.*
import labs.cerberus.ts.web.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.*
import java.nio.file.Files
import java.nio.file.Path
import java.time.*
import kotlin.test.*

class WebAuthTest {
    @TempDir lateinit var directory: Path
    private val mapper = jacksonObjectMapper()
    private val password = "A correct horse battery password!"
    private class TestClock(var time: Instant = Instant.parse("2026-11-30T12:00:00Z")) : Clock() {
        override fun instant() = time
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: ZoneId) = this
    }
    private data class Login(val cookie: String, val csrf: String)
    private inner class Fixture(val clock: TestClock = TestClock(), origin: String? = null) : AutoCloseable {
        val accounts = WebAccounts(directory.resolve("web/accounts.json"), origin, clock)
        val tokens = TokenService(directory.resolve("tokens.json"))
        val rest = RestService(tokens)
        val auth = WebAuthApi(accounts, rest)
        val client = HttpClient.newHttpClient()
        init {
            rest.route("GET", "/api/web/status") { RestResponse(body = mapOf("ok" to true)) }
            rest.route("PUT", "/api/web/music/settings") { RestResponse(body = mapOf("maxBots" to 6)) }
            rest.route("GET", "/api/web/music/settings") { RestResponse(body = mapOf("maxBots" to 6)) }
            rest.route("POST", "/api/web/plugins/upload") { RestResponse(body = mapOf("ok" to true)) }
            rest.route("POST", "/api/plugins/music/bots/radio/actions") { request -> RestResponse(body = mapOf("owner" to (request.headers["authorization"]?.singleOrNull() != null))) }
            rest.route("GET", "/api/plugins/other/status") { RestResponse(body = mapOf("ok" to true)) }
            rest.route("POST", "/api/plugins/other/action") { RestResponse(body = mapOf("ok" to true)) }
            rest.start(InetSocketAddress("127.0.0.1", 0))
        }
        fun request(method: String, path: String, body: Any? = null, login: Login? = null,
            headers: Map<String, String> = emptyMap(), csrf: Boolean = true, clientHeader: Boolean = true): HttpResponse<String> {
            val builder = HttpRequest.newBuilder(URI("http://127.0.0.1:${rest.port}$path"))
            if (clientHeader) builder.header("X-Cerberus-Client", "web")
            if (body != null) builder.header("Content-Type", "application/json")
            if (login != null) { builder.header("Cookie", login.cookie); if (csrf) builder.header("X-CSRF-Token", login.csrf) }
            headers.forEach(builder::header)
            return client.send(builder.method(method, body?.let { HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(it)) } ?: HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString())
        }
        fun register(name: String, code: String? = null) = request("POST", "/api/auth/register", mapOf("username" to name, "password" to password, "setupCode" to code))
        fun signIn(name: String, secret: String = password, remember: Boolean = true, headers: Map<String, String> = emptyMap()): Pair<Login, HttpResponse<String>> {
            val response = request("POST", "/api/auth/login", mapOf("username" to name, "password" to secret, "remember" to remember), headers = headers)
            assertEquals(200, response.statusCode(), response.body())
            return Login(response.headers().firstValue("Set-Cookie").orElseThrow().substringBefore(';'), mapper.readTree(response.body())["csrfToken"].asText()) to response
        }
        fun setup(): Login { assertEquals(201, register("Owner", accounts.setupCode()).statusCode()); return signIn("Owner").first }
        override fun close() { auth.close(); rest.close(); client.close() }
    }
    @Test fun `first admin requires a single use expiring console setup code and subsequent registrations are pending`() {
        Fixture().use { f ->
            assertEquals(200, f.request("GET", "/api/auth/status").statusCode())
            assertEquals(403, f.register("Owner").statusCode())
            assertEquals(413, f.request("POST", "/api/auth/login", mapOf("username" to "Owner", "password" to "x".repeat(17000))).statusCode())
            val expired = f.accounts.setupCode(); f.clock.time = f.clock.time.plusSeconds(901)
            assertEquals(403, f.register("Owner", expired).statusCode())
            val code = f.accounts.setupCode()
            assertEquals(201, f.register("Owner", code).statusCode())
            assertFalse(f.accounts.setupRequired()); assertFails { f.accounts.setupCode() }
            assertEquals(409, f.register("owner").statusCode())
            assertEquals(400, f.request("POST", "/api/auth/register", mapOf("username" to "Mallory", "password" to password, "role" to "ADMIN")).statusCode())
            assertEquals(201, f.register("Listener", code).statusCode())
            assertEquals(WebAccounts.Status.PENDING, f.accounts.users().first { it.username == "Listener" }.status)
            assertEquals(403, f.request("POST", "/api/auth/login", mapOf("username" to "Listener", "password" to password)).statusCode())
            assertEquals(401, f.request("GET", "/api/web/status").statusCode())
        }
    }
    @Test fun `setup accepts copied console output and wrapping without changing meaningful code characters`() {
        val copies: List<(String) -> String> = listOf(
            { "  $it\r\n" },
            { "Einrichtungscode (15 Minuten gültig): $it" },
            { "\u001B[32mEinrichtungscode (15 Minuten gültig): \u001B[0m$it\u001B[0m" },
            { "\uFEFF\u200B\u00A0${it.take(20)}\r\n${it.drop(20)}\u2060\u00A0" }
        )
        copies.forEachIndexed { index, copy ->
            val accounts = WebAccounts(directory.resolve("copy-$index.json"), null)
            val code = accounts.setupCode()
            val user = accounts.register("Owner", password, copy(code))
            assertEquals(WebAccounts.Role.ADMIN, user.role)
            assertFalse(accounts.setupRequired())
        }
        Fixture().use { f ->
            val code = f.accounts.setupCode()
            for (invalid in listOf("other output: $code", "$code extra", "$code$code",
                (if (code[0] == 'X') "Y" else "X") + code.drop(1))) {
                assertEquals(403, f.register("Owner", invalid).statusCode())
            }
            assertEquals(201, f.register("Owner", "\u200B Einrichtungscode (15 Minuten gültig): $code \uFEFF").statusCode())
        }
    }
    @Test fun `setup explains missing expired and superseded codes without allowing them`() {
        val beforeRestart = Fixture().use { f ->
            val missing = f.register("Owner", "x".repeat(43))
            assertEquals(403, missing.statusCode()); assertContains(missing.body(), "Kein Einrichtungscode aktiv")
            val expired = f.accounts.setupCode()
            f.clock.time = f.clock.time.plusSeconds(900)
            val response = f.register("Owner", expired)
            assertEquals(403, response.statusCode()); assertContains(response.body(), "abgelaufen")
            val superseded = f.accounts.setupCode()
            val current = f.accounts.setupCode()
            val mismatch = f.register("Owner", superseded)
            assertEquals(403, mismatch.statusCode()); assertContains(mismatch.body(), "zuletzt mit web-setup")
            current
        }
        Fixture().use { f ->
            val response = f.register("Owner", beforeRestart)
            assertEquals(403, response.statusCode()); assertContains(response.body(), "Framework-Neustart")
            assertEquals(201, f.register("Owner", f.accounts.setupCode()).statusCode())
        }
    }
    @Test fun `persistent sessions survive reload and new services while only salted hashes reach disk`() {
        val login = Fixture().use { f ->
            val login = f.setup()
            val session = f.request("GET", "/api/auth/session", login = login)
            assertEquals(200, session.statusCode()); assertEquals(login.csrf, mapper.readTree(session.body())["csrfToken"].asText())
            assertEquals("no-store", session.headers().firstValue("Cache-Control").orElseThrow())
            val json = Files.readString(directory.resolve("web/accounts.json"))
            assertFalse(json.contains(password)); assertFalse(json.contains(login.cookie.substringAfter('=')))
            assertFalse(session.body().contains("passwordHash")); assertFalse(session.body().contains("salt"))
            if (Files.getFileStore(directory).supportsFileAttributeView("posix")) assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(directory.resolve("web/accounts.json"))))
            login
        }
        Fixture().use { f ->
            assertEquals(200, f.request("GET", "/api/web/status", login = login).statusCode())
            assertEquals(200, f.request("GET", "/api/auth/session", login = login).statusCode())
            f.clock.time = f.clock.time.plus(Duration.ofDays(31))
            assertEquals(401, f.request("GET", "/api/web/status", login = login).statusCode())
        }
    }
    @Test fun `cookie writes require csrf and same origin while bearer scope behavior stays compatible`() {
        Fixture().use { f ->
            val login = f.setup()
            assertEquals(403, f.request("PUT", "/api/web/music/settings", mapOf("maxBots" to 8), login, csrf = false).statusCode())
            assertEquals(200, f.request("PUT", "/api/web/music/settings", mapOf("maxBots" to 8), login).statusCode())
            val path = "/api/plugins/music/bots/radio/actions"
            assertEquals(403, f.request("POST", path, emptyMap<String,String>(), login, csrf = false).statusCode())
            assertEquals(403, f.request("POST", path, emptyMap<String,String>(), login, mapOf("Origin" to "https://evil.example")).statusCode())
            assertEquals(403, f.request("POST", path, emptyMap<String,String>(), login, mapOf("Sec-Fetch-Site" to "cross-site")).statusCode())
            val action = f.request("POST", path, emptyMap<String,String>(), login)
            assertEquals(200, action.statusCode()); assertTrue(mapper.readTree(action.body())["owner"].asBoolean()) // Existing preview ownership sees the session bearer.
            assertEquals(403, f.request("POST", "/api/auth/login", mapOf("username" to "Owner", "password" to password), clientHeader = false).statusCode())
            val token = f.tokens.generate(setOf("POST $path"))
            assertEquals(200, f.request("POST", path, emptyMap<String,String>(), headers = mapOf("Authorization" to "Bearer $token")).statusCode())
            assertEquals(401, f.request("GET", "/api/web/status", login = login, headers = mapOf("Authorization" to "Bearer invalid")).statusCode())
            assertEquals(204, f.request("POST", "/api/auth/logout", login = login).statusCode())
            assertEquals(401, f.request("GET", "/api/web/status", login = login).statusCode())
        }
    }
    @Test fun `roles are enforced for plugin actions and account management and changes revoke sessions`() {
        Fixture().use { f ->
            val owner = f.setup()
            assertEquals(201, f.register("Member").statusCode())
            val member = f.accounts.users().first { it.username == "Member" }
            fun update(role: String, status: String = "ACTIVE") = f.request("PUT", "/api/auth/users/${member.id}", mapOf("role" to role, "status" to status), owner)
            assertEquals(200, update("VIEWER").statusCode())
            val viewer = f.signIn("Member").first
            assertEquals(200, f.request("GET", "/api/web/music/settings", login = viewer).statusCode())
            assertEquals(403, f.request("PUT", "/api/web/music/settings", mapOf("maxBots" to 8), viewer).statusCode())
            assertEquals(200, f.request("GET", "/api/plugins/other/status", login = viewer).statusCode())
            assertEquals(403, f.request("GET", "/api/auth/users", login = viewer).statusCode())
            assertEquals(403, f.request("POST", "/api/plugins/music/bots/radio/actions", emptyMap<String,String>(), viewer).statusCode())
            assertEquals(200, update("MUSIC").statusCode())
            assertEquals(401, f.request("GET", "/api/web/status", login = viewer).statusCode())
            val music = f.signIn("Member").first
            assertEquals(200, f.request("GET", "/api/web/music/settings", login = music).statusCode())
            assertEquals(403, f.request("PUT", "/api/web/music/settings", mapOf("maxBots" to 8), music).statusCode())
            assertEquals(200, f.request("POST", "/api/plugins/music/bots/radio/actions", emptyMap<String,String>(), music).statusCode())
            assertEquals(403, f.request("POST", "/api/plugins/other/action", emptyMap<String,String>(), music).statusCode())
            assertEquals(403, f.request("POST", "/api/web/plugins/upload", emptyMap<String,String>(), music).statusCode())
            assertEquals(403, f.request("PUT", "/api/auth/users/${member.id}", mapOf("role" to "ADMIN", "status" to "ACTIVE"), music).statusCode())
            assertEquals(200, update("MUSIC", "DISABLED").statusCode())
            assertEquals(401, f.request("GET", "/api/web/status", login = music).statusCode())
            val ownerId = f.accounts.users().first { it.username == "Owner" }.id
            assertEquals(409, f.request("DELETE", "/api/auth/users/$ownerId", login = owner).statusCode())
            assertEquals(409, f.request("PUT", "/api/auth/users/$ownerId", mapOf("role" to "VIEWER", "status" to "ACTIVE"), owner).statusCode())
            assertEquals(200, f.request("GET", "/api/web/status", login = owner).statusCode())
            assertEquals(204, f.request("DELETE", "/api/auth/users/${member.id}", login = owner).statusCode())
        }
    }
    @Test fun `password change revokes old sessions and console recovery replaces the password`() {
        Fixture().use { f ->
            val first = f.setup(); val second = f.signIn("Owner").first
            val newPassword = "A completely different password!"
            assertEquals(400, f.request("POST", "/api/auth/password", mapOf("currentPassword" to "wrong", "newPassword" to newPassword), first).statusCode())
            val response = f.request("POST", "/api/auth/password", mapOf("currentPassword" to password, "newPassword" to newPassword), first)
            assertEquals(200, response.statusCode())
            assertEquals(401, f.request("GET", "/api/auth/session", login = first).statusCode())
            assertEquals(401, f.request("GET", "/api/auth/session", login = second).statusCode())
            assertEquals(401, f.request("POST", "/api/auth/login", mapOf("username" to "Owner", "password" to password)).statusCode())
            val current = f.signIn("Owner", newPassword).first
            val recovery = f.accounts.resetPassword("Owner")
            assertEquals(401, f.request("GET", "/api/auth/session", login = current).statusCode())
            f.signIn("Owner", recovery)
        }
    }
    @Test fun `https cookies and short sessions have explicit flags and brute force attempts are limited`() {
        Fixture(origin = "HTTPS://BOT.EXAMPLE:443/").use { f ->
            val first = f.setup()
            val response = f.signIn("Owner", headers = mapOf("Origin" to "https://bot.example")).second
            val cookie = response.headers().firstValue("Set-Cookie").orElseThrow()
            assertTrue(cookie.contains("HttpOnly")); assertTrue(cookie.contains("SameSite=Lax")); assertTrue(cookie.contains("Secure")); assertTrue(cookie.contains("Max-Age=2592000"))
            val short = f.signIn("Owner", remember = false)
            assertFalse(short.second.headers().firstValue("Set-Cookie").orElseThrow().contains("Max-Age"))
            f.clock.time = f.clock.time.plus(Duration.ofHours(13))
            assertEquals(401, f.request("GET", "/api/auth/session", login = short.first).statusCode())
            assertEquals(200, f.request("GET", "/api/auth/session", login = first).statusCode())
            repeat(20) { assertEquals(401, f.request("POST", "/api/auth/login", mapOf("username" to "Nobody", "password" to "wrong")).statusCode()) }
            assertEquals(429, f.request("POST", "/api/auth/login", mapOf("username" to "Nobody", "password" to "wrong")).statusCode())
        }
    }
}
