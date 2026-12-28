package labs.cerberus.ts.web

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import labs.cerberus.ts.plugin.ResourceScope
import labs.cerberus.ts.rest.RestException
import labs.cerberus.ts.service.*
import java.net.URI
import java.security.MessageDigest

/** Cookie authentication is opt-in for web/plugin APIs; scoped bearer authentication stays available. */
class WebAuthApi(private val accounts: WebAccounts, rest: RestService) : AutoCloseable {
    private val scope = ResourceScope()
    private val mapper = jacksonObjectMapper().enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
    private data class Credentials(val username: String, val password: String, val remember: Boolean = true)
    private data class Registration(val username: String, val password: String, val setupCode: String? = null)
    private data class Update(val role: WebAccounts.Role, val status: WebAccounts.Status)
    private data class Password(val currentPassword: String, val newPassword: String)
    init {
        try {
            scope.own(rest.authenticateSessions { request ->
                if (!request.path.startsWith("/api/web/") && !request.path.startsWith("/api/plugins/")) false
                else {
                    val login = requireSession(request)
                    if (!WebAccounts.allowed(login.user, request.method, request.path)) throw RestException(403, "Für diese Aktion fehlen dir die Rechte.")
                    request.webUser = login.user
                    request.sessionBearer = login.token // Compatibility for plugin APIs binding resources to the bearer, e.g. video previews.
                    true
                }
            })
            route(rest, "GET", "/status") { response(mapOf("setupRequired" to accounts.setupRequired(), "registration" to true)) }
            route(rest, "GET", "/session") { response(requireSession(it).response()) }
            route(rest, "POST", "/register") { request ->
                writeRequest(request)
                accounts.throttle("register:${request.remoteAddress}", 10, 3600)
                val body = body<Registration>(request)
                val user = accounts.register(body.username, body.password, body.setupCode)
                response(mapOf("pending" to (user.status == WebAccounts.Status.PENDING), "message" to
                    if (user.status == WebAccounts.Status.PENDING) "Registrierung erfolgreich. Ein Administrator muss dein Konto freischalten." else "Admin-Konto erstellt. Du kannst dich jetzt anmelden."), 201)
            }
            route(rest, "POST", "/login") { request ->
                writeRequest(request)
                accounts.throttle("login-ip:${request.remoteAddress}", 100)
                val body = body<Credentials>(request)
                accounts.throttle("login-user:${WebAccounts.digest(body.username.lowercase(java.util.Locale.ROOT))}", 20)
                signedIn(accounts.login(body.username, body.password, body.remember), request)
            }
            route(rest, "POST", "/logout") { request ->
                val login = requireSession(request); accounts.logout(login.token)
                response(null, 204, mapOf("Set-Cookie" to cookie("", request, 0)))
            }
            route(rest, "POST", "/password") { request ->
                val login = requireSession(request); accounts.throttle("password:${login.user.id}", 10)
                val body = body<Password>(request)
                signedIn(accounts.changePassword(login, body.currentPassword, body.newPassword), request)
            }
            route(rest, "GET", "/users") { request -> admin(request); response(accounts.users()) }
            route(rest, "PUT", "/users/{id}") { request ->
                admin(request); val body = body<Update>(request)
                request.auditDetail = "${username(request)}, Rolle ${body.role}, Status ${body.status}"
                response(accounts.update(request.pathParameters.getValue("id"), body.role, body.status))
            }
            route(rest, "DELETE", "/users/{id}") { request ->
                admin(request); request.auditDetail = username(request)
                accounts.remove(request.pathParameters.getValue("id")); response(null, 204)
            }
        } catch (e: Throwable) { scope.close(); throw e }
    }
    private fun route(rest: RestService, method: String, suffix: String, action: (RestRequest) -> RestResponse) {
        scope.own(rest.publicRoute(method, "/api/auth$suffix", 16384) { request ->
            try { action(request) }
            catch (e: IllegalArgumentException) { response(mapOf("error" to (e.message ?: "Ungültige Eingabe.")), 400) }
        })
    }
    private inline fun <reified T> body(request: RestRequest): T {
        if (request.body.size > 16384) throw RestException(413, "Anfrage zu groß.")
        return try { mapper.readValue(request.body, T::class.java) }
        catch (_: Exception) { throw RestException(400, "Ungültige Eingabe.") }
    }
    private fun response(body: Any?, status: Int = 200, headers: Map<String, String> = emptyMap()) = RestResponse(status, body,
        headers + mapOf("Cache-Control" to "no-store", "Pragma" to "no-cache"))
    private fun header(request: RestRequest, name: String) = request.headers[name]?.singleOrNull()
    private fun cookieToken(request: RestRequest): String? {
        val values = request.headers["cookie"].orEmpty().flatMap { it.split(';') }.map { it.trim() }
            .filter { it.substringBefore('=') == WebAccounts.COOKIE }
        return values.singleOrNull()?.substringAfter('=', "")
    }
    private fun requireSession(request: RestRequest): WebAccounts.Login {
        val login = cookieToken(request)?.let(accounts::session) ?: throw RestException(401, "Deine Sitzung ist abgelaufen. Bitte erneut anmelden.")
        request.actor = login.user.username
        if (request.method !in setOf("GET", "HEAD", "OPTIONS")) {
            writeRequest(request, json = false)
            val supplied = header(request, "x-csrf-token") ?: ""
            val expected = WebAccounts.digest("csrf:${login.token}")
            if (!MessageDigest.isEqual(supplied.toByteArray(Charsets.UTF_8), expected.toByteArray(Charsets.UTF_8))) throw RestException(403, "Sicherheitsprüfung fehlgeschlagen. Seite neu laden.")
        }
        return login
    }
    private fun username(request: RestRequest) = request.pathParameters.getValue("id").let { id -> accounts.users().find { it.id == id }?.username ?: id }
    private fun admin(request: RestRequest) {
        if (requireSession(request).user.role != WebAccounts.Role.ADMIN) throw RestException(403, "Nur Administratoren können Web-Konten verwalten.")
    }
    private fun writeRequest(request: RestRequest, json: Boolean = true) {
        if (header(request, "sec-fetch-site") == "cross-site") throw RestException(403, "Fremde Herkunft ist nicht erlaubt.")
        val origin = header(request, "origin")
        if ("origin" in request.headers && origin == null) throw RestException(403, "Fremde Herkunft ist nicht erlaubt.")
        if (origin != null) {
            val actual = WebAccounts.origin(origin)
            val scheme = runCatching { URI(origin).scheme?.lowercase(java.util.Locale.ROOT) }.getOrNull()
            val expected = accounts.publicOrigin ?: header(request, "host")?.let { WebAccounts.origin("$scheme://$it") }
            val valid = actual != null && actual == expected
            if (!valid) throw RestException(403, "Fremde Herkunft ist nicht erlaubt.")
        }
        if (json && (header(request, "x-cerberus-client") != "web" || header(request, "content-type")?.substringBefore(';')?.trim() != "application/json"))
            throw RestException(403, "Anfrage aus dem Webinterface erforderlich.")
    }
    private fun cookie(token: String, request: RestRequest, age: Long?): String {
        val secure = accounts.publicOrigin?.startsWith("https://") == true || request.secureTransport || header(request, "origin")?.startsWith("https://", true) == true
        return "${WebAccounts.COOKIE}=$token; Path=/; HttpOnly; SameSite=Lax" + (if (secure) "; Secure" else "") + (age?.let { "; Max-Age=$it" } ?: "")
    }
    private fun signedIn(login: WebAccounts.Login, request: RestRequest) = response(login.response(), headers = mapOf("Set-Cookie" to
        cookie(login.token, request, if (login.persistent) java.time.Duration.ofDays(30).seconds else null)))
    override fun close() = scope.close()
}
