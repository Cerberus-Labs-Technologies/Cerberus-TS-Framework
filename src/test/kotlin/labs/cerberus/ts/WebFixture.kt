package labs.cerberus.ts

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import labs.cerberus.ts.event.EventBus
import labs.cerberus.ts.query.ConnectionConfig
import labs.cerberus.ts.service.*
import labs.cerberus.ts.teamspeak.TeamSpeakServer
import labs.cerberus.ts.web.*
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.*
import java.nio.file.Path
import java.time.Duration
import kotlin.test.assertEquals

/** Real HTTP in front of the stateful protocol partner, with accounts, tokens and the change log. */
internal class WebFixture(directory: Path, limit: Int = 1000, apis: (TeamSpeakServer, RestService) -> List<AutoCloseable>) : AutoCloseable {
    val query = AdministrationFixture()
    val server = TeamSpeakServer(ConnectionConfig(password = "test", minimumCommandInterval = Duration.ZERO), EventBus()) { query }.apply { connect() }
    val accounts = WebAccounts(directory.resolve("accounts.json"), null)
    private val mapper = jacksonObjectMapper()
    private val tokens = TokenService(directory.resolve("tokens.json"))
    val admin = tokens.generate(setOf("GET /api/web/*", "POST /api/web/*", "PUT /api/web/*", "DELETE /api/web/*", "POST /api/plugins/*"))
    val read = tokens.generate(setOf("GET /api/web/*"))
    val rest = RestService(tokens)
    private val owned = listOf(WebAudit(directory.resolve("audit.jsonl"), rest, limit = limit), WebAuthApi(accounts, rest)) + apis(server, rest)
    private val client = HttpClient.newHttpClient()
    init { rest.start(InetSocketAddress("127.0.0.1", 0)) }
    fun send(method: String, path: String, body: Any? = null, headers: Map<String, String> = mapOf("Authorization" to "Bearer $admin")): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI("http://127.0.0.1:${rest.port}$path")).timeout(Duration.ofSeconds(10))
            .header("X-Cerberus-Client", "web").header("Content-Type", "application/json")
        headers.forEach(builder::header)
        return client.send(builder.method(method, body?.let { HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(it)) }
            ?: HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString())
    }
    fun expect(status: Int, method: String, path: String, body: Any? = null, headers: Map<String, String> = mapOf("Authorization" to "Bearer $admin")): JsonNode {
        val response = send(method, path, body, headers)
        assertEquals(status, response.statusCode(), "$method $path: ${response.body()}")
        return mapper.readTree(response.body().ifEmpty { "null" })
    }
    /** Registers an account and returns the headers of its browser session. */
    fun session(name: String, role: WebAccounts.Role): Map<String, String> {
        val first = accounts.setupRequired()
        val user = accounts.register(name, PASSWORD, if (first) accounts.setupCode() else null)
        if (!first) accounts.update(user.id, role, WebAccounts.Status.ACTIVE)
        val response = send("POST", "/api/auth/login", mapOf("username" to name, "password" to PASSWORD), emptyMap())
        assertEquals(200, response.statusCode(), response.body())
        return mapOf("Cookie" to response.headers().firstValue("Set-Cookie").orElseThrow().substringBefore(';'),
            "X-CSRF-Token" to mapper.readTree(response.body())["csrfToken"].asText())
    }
    fun sent(name: String) = query.commands.filter { it.name == name }
    fun audit() = expect(200, "GET", "/api/web/audit").toList()
    override fun close() { owned.asReversed().forEach(AutoCloseable::close); rest.close(); server.close(); client.close() }
    companion object { const val PASSWORD = "A correct horse battery password!" }
}
