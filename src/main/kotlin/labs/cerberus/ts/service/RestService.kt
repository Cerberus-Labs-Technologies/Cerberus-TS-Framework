package labs.cerberus.ts.service

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import labs.cerberus.ts.rest.ControllerBindings
import labs.cerberus.ts.rest.RestException
import labs.cerberus.ts.web.WebAccounts
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class RestRequest @JvmOverloads constructor(val method: String, val path: String, val query: String?, val body: ByteArray,
    val pathParameters: Map<String, String> = emptyMap(), val headers: Map<String, List<String>> = emptyMap()) {
    internal var remoteAddress: String = "unknown"
    internal var secureTransport: Boolean = false
    internal var sessionBearer: String? = null
    /** Web account behind this request, for the change log. */
    internal var actor: String? = null
    /** The web account behind this request, null for API tokens and public routes. */
    var webUser: WebAccounts.User? = null
        internal set
    internal var auditAction: String? = null
    /** What a handler changed, in words. Must not contain secrets. */
    internal var auditDetail: String? = null
    /** Puts this request into the change log, once it succeeds. [detail] is shown to administrators and must not contain secrets. */
    fun audit(action: String, detail: String? = null) {
        require(action.isNotBlank() && action.length <= 80)
        auditAction = action; auditDetail = detail?.take(300)
    }
    val queryParameters: Map<String, List<String>> by lazy {
        try {
            query?.takeIf(String::isNotEmpty)?.split('&')?.groupBy({ URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) },
                { URLDecoder.decode(it.substringAfter('=', ""), Charsets.UTF_8) }).orEmpty()
        } catch (_: IllegalArgumentException) { throw RestException(400, "Invalid query encoding") }
    }
}
/** A response that is passed on while it is read, for files too large to hold in memory. [input] is always closed. */
class StreamBody(val length: Long, val input: InputStream) { init { require(length >= 0) } }
data class RestResponse @JvmOverloads constructor(val status: Int = 200, val body: Any? = emptyMap<String, String>(),
    val headers: Map<String, String> = emptyMap(), val contentType: String = "application/json; charset=utf-8") {
    init {
        require(status in 100..599)
        (headers + ("Content-Type" to contentType)).forEach { (name, value) ->
            require(name.matches(Regex("[A-Za-z0-9-]+")) && name.lowercase() !in setOf("content-length", "transfer-encoding", "connection")) { "Invalid HTTP response header" }
            require(value.none { it == '\r' || it == '\n' || it == '\u0000' }) { "Invalid HTTP response header value" }
        }
    }
}

class RestService(private val tokens: TokenService, database: DatabaseService? = null) : AutoCloseable {
    private val invocation = MethodInvocation(database)
    private data class Route(val method: String, val path: String, val segments: List<String>, val key: String,
        val secured: Boolean, val maximumBodyBytes: Long, val streams: Boolean, val action: (RestRequest, InputStream) -> RestResponse, val active: AtomicBoolean = AtomicBoolean(true)) {
        val specificity = segments.count { !it.startsWith(':') }
        fun match(candidate: String): Map<String, String>? {
            val parts = candidate.split('/')
            if (parts.size != segments.size) return null
            val values = linkedMapOf<String, String>()
            segments.zip(parts).forEach { (pattern, value) ->
                if (pattern.startsWith(':')) { if (value.isEmpty()) return null; values[pattern.drop(1)] = value }
                else if (pattern != value) return null
            }
            return values
        }
    }
    @Volatile private var routes: List<Route> = emptyList()
    private val mapper = ObjectMapper().registerKotlinModule().enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
    /** Reads what arrives: many callers may be slow, and waiting for them costs next to nothing here. */
    private val readers = Executors.newVirtualThreadPerTaskExecutor()
    /**
     * Answers requests, on purpose not with virtual threads. Plugins and libraries wait while they hold a lock, and on
     * Java 21 each such wait occupies one of the few threads that carry all virtual ones, about one per processor core.
     * Once they all wait for a virtual thread that can no longer run, nothing is answered until the next restart.
     */
    private val handlers = ThreadPoolExecutor(MAXIMUM_REQUESTS, MAXIMUM_REQUESTS, 30, TimeUnit.SECONDS, LinkedBlockingQueue(),
        Thread.ofPlatform().daemon().name("cerberus-web-", 1).factory()).apply { allowCoreThreadTimeOut(true) }
    private val concurrency = Semaphore(MAXIMUM_REQUESTS)
    @Volatile private var http: HttpServer? = null
    private var closed = false
    @Volatile private var sessionAuthentication: ((RestRequest) -> Boolean)? = null
    @Synchronized internal fun authenticateSessions(authenticate: (RestRequest) -> Boolean): AutoCloseable {
        check(sessionAuthentication == null && !closed)
        sessionAuthentication = authenticate
        return AutoCloseable { synchronized(this) { if (sessionAuthentication === authenticate) sessionAuthentication = null } }
    }
    @Volatile private var writeObserver: ((request: RestRequest, route: String, status: Int) -> Unit)? = null
    /** One place that sees every completed write, so that a new endpoint cannot be forgotten. */
    @Synchronized internal fun observeWrites(observer: (request: RestRequest, route: String, status: Int) -> Unit): AutoCloseable {
        check(writeObserver == null && !closed)
        writeObserver = observer
        return AutoCloseable { synchronized(this) { if (writeObserver === observer) writeObserver = null } }
    }
    val port: Int? get() = http?.address?.port

    fun route(method: String, path: String, action: (RestRequest) -> RestResponse): AutoCloseable =
        register(listOf(prepare(method, path, true, action)))
    /** Large bodies are opt-in per authenticated route; all other endpoints retain their 1 MiB limit. */
    fun route(method: String, path: String, maximumBodyBytes: Int, action: (RestRequest) -> RestResponse): AutoCloseable =
        register(listOf(prepare(method, path, true, action, maximumBodyBytes)))
    /**
     * Hands the body to [action] while it arrives, for uploads too large to hold in memory. The caller must name the size
     * in advance; [RestRequest.body] stays empty.
     */
    fun streamRoute(method: String, path: String, maximumBodyBytes: Long, action: (RestRequest, InputStream) -> RestResponse): AutoCloseable =
        register(listOf(prepare(method, path, true, maximumBodyBytes, true, action)))
    /** Public endpoints are explicit; route() calls always require authentication. */
    fun publicRoute(method: String, path: String, action: (RestRequest) -> RestResponse): AutoCloseable =
        register(listOf(prepare(method, path, false, action)))
    fun publicRoute(method: String, path: String, maximumBodyBytes: Int, action: (RestRequest) -> RestResponse): AutoCloseable =
        register(listOf(prepare(method, path, false, action, maximumBodyBytes)))
    fun registerController(controller: Any): AutoCloseable = registerController(controller, "")
    fun registerController(controller: Any, prefix: String): AutoCloseable = register(ControllerBindings.routes(controller, mapper, invocation).map {
        prepare(it.method, prefix + it.path, it.secured, it.handler)
    })
    private fun prepare(method: String, path: String, secured: Boolean, action: (RestRequest) -> RestResponse, maximumBodyBytes: Int = 1024 * 1024): Route {
        require(maximumBodyBytes in 1..(32 * 1024 * 1024))
        return prepare(method, path, secured, maximumBodyBytes.toLong(), false) { request, _ -> action(request) }
    }
    private fun prepare(method: String, path: String, secured: Boolean, maximumBodyBytes: Long, streams: Boolean, action: (RestRequest, InputStream) -> RestResponse): Route {
        require(maximumBodyBytes > 0)
        require(method in setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS") && TokenService.validPath(path))
        require('?' !in path && '#' !in path)
        val segments = path.split('/').map { if (it.startsWith('{') && it.endsWith('}')) ":${it.substring(1, it.length - 1)}" else it }
        val names = segments.filter { it.startsWith(':') }.map { it.drop(1) }
        require(names.all { it.matches(Regex("[A-Za-z][A-Za-z0-9_]*")) } && names.distinct().size == names.size) { "Invalid or duplicate path parameter" }
        val shape = segments.joinToString("/") { if (it.startsWith(':')) ":" else it }
        return Route(method, path, segments, "$method $shape", secured, maximumBodyBytes, streams, action)
    }
    @Synchronized private fun register(entries: List<Route>): AutoCloseable {
        check(!closed) { "REST service is closed" }
        require(entries.map { it.key }.distinct().size == entries.size) { "Duplicate controller route" }
        check(routes.none { existing -> entries.any { it.key == existing.key } }) { "Duplicate REST route" }
        val combined = routes + entries
        combined.forEachIndexed { index, route -> combined.drop(index + 1).forEach { other ->
            require(route.method != other.method || route.specificity != other.specificity || route.segments.size != other.segments.size ||
                route.segments.zip(other.segments).any { (a, b) -> !a.startsWith(':') && !b.startsWith(':') && a != b }) { "Ambiguous REST routes" }
        } }
        routes = (routes + entries).sortedWith(compareByDescending<Route> { it.specificity }.thenBy { it.key })
        return AutoCloseable { synchronized(this) {
            entries.forEach { it.active.set(false) }; routes = routes.filterNot { route -> entries.any { it === route } }
        } }
    }

    @Synchronized fun start(address: InetSocketAddress = InetSocketAddress("127.0.0.1", 8080)) {
        check(!closed && http == null)
        val server = HttpServer.create(address, 32)
        server.executor = readers
        server.createContext("/") { exchange ->
            if (!concurrency.tryAcquire()) refuse(exchange)
            else try { handlers.submit { answer(exchange) }.get() } finally { concurrency.release() }
        }
        try { server.start(); http = server } catch (e: Exception) { server.stop(0); throw e }
    }

    private fun refuse(exchange: HttpExchange) = exchange.use {
        val head = it.requestMethod == "HEAD"
        it.responseHeaders.set("Content-Type", "application/json"); it.responseHeaders.set("X-Content-Type-Options", "nosniff")
        it.responseHeaders.set("Cache-Control", "no-store")
        it.sendResponseHeaders(503, if (head) -1 else BUSY.size.toLong())
        if (!head) it.responseBody.write(BUSY)
    }

    private fun answer(exchange: HttpExchange) {
        var source: StreamBody? = null
        try {
            val path = exchange.requestURI.path
            val route = routes.firstOrNull { it.method == exchange.requestMethod && it.match(path) != null }
            val request = RestRequest(exchange.requestMethod, path, exchange.requestURI.rawQuery, byteArrayOf(),
                route?.match(path).orEmpty(), exchange.requestHeaders.entries.associate { it.key.lowercase() to it.value.toList() }).also {
                it.remoteAddress = exchange.remoteAddress.address.hostAddress
                it.secureTransport = exchange is com.sun.net.httpserver.HttpsExchange
            }
            var handled: RestRequest? = null
            val response = try {
                when {
                    !TokenService.validPath(path) || Regex("%(?:2f|5c|00)", RegexOption.IGNORE_CASE).containsMatchIn(exchange.requestURI.rawPath) -> RestResponse(400, mapOf("error" to "Invalid path"))
                    (route?.secured != false) && !authorized(request) ->
                        RestResponse(401, mapOf("error" to "Unauthorized"))
                    route == null || !route.active.get() -> RestResponse(404, mapOf("error" to "Not found"))
                    else -> {
                        val length = request.headers["content-length"]?.singleOrNull()?.toLongOrNull()
                        val body = if (route.streams) byteArrayOf() else exchange.requestBody.readNBytes(route.maximumBodyBytes.toInt() + 1)
                        if (route.streams && length == null) RestResponse(411, mapOf("error" to "Content-Length required"))
                        else if ((if (route.streams) length!! else body.size.toLong()) > route.maximumBodyBytes) RestResponse(413, mapOf("error" to "Body too large"))
                        else route.action(request.copy(body = body, headers = request.headers +
                            (request.sessionBearer?.let { mapOf("authorization" to listOf("Bearer $it")) } ?: emptyMap())).also {
                            it.remoteAddress = request.remoteAddress; it.secureTransport = request.secureTransport
                            it.actor = request.actor; it.webUser = request.webUser; handled = it
                        }, exchange.requestBody)
                    }
                }
            } catch (e: RestException) { RestResponse(e.status, mapOf("error" to e.message)) }
            catch (_: Exception) { RestResponse(500, mapOf("error" to "Internal server error")) }
            if (request.method !in setOf("GET", "HEAD", "OPTIONS")) handled?.let { writeObserver?.invoke(it, route!!.path, response.status) }
            val contentType = response.headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value ?: response.contentType
            val stream = (response.body as? StreamBody)?.also { source = it }
            val bytes = when {
                stream != null -> byteArrayOf()
                response.body is ByteArray -> response.body
                contentType.substringBefore(';').equals("application/json", true) -> mapper.writeValueAsBytes(response.body)
                response.body == null -> byteArrayOf()
                else -> response.body.toString().toByteArray(Charsets.UTF_8)
            }
            exchange.responseHeaders.set("Content-Type", contentType)
            exchange.responseHeaders.set("X-Content-Type-Options", "nosniff")
            response.headers.forEach { (name, value) -> exchange.responseHeaders.set(name, value) }
            if (route?.secured == true || path.startsWith("/api/auth/")) exchange.responseHeaders.set("Cache-Control", "no-store")
            val noBody = response.status in setOf(204, 304) || exchange.requestMethod == "HEAD"
            val length = stream?.length ?: bytes.size.toLong()
            exchange.sendResponseHeaders(response.status, if (noBody || length == 0L) -1 else length)
            // A source that ends early leaves the promised length unfulfilled, which breaks the connection: the caller notices.
            if (!noBody && length > 0) stream?.input?.transferTo(exchange.responseBody) ?: exchange.responseBody.write(bytes)
        } catch (_: Exception) {
            runCatching { exchange.sendResponseHeaders(500, -1) }
        } finally { source?.let { runCatching { it.input.close() } }; exchange.close() }
    }

    private fun authorized(request: RestRequest): Boolean {
        val bearer = request.headers["authorization"]
        if (bearer != null) {
            request.actor = "API-Token"
            return bearer.size == 1 && bearer.single().startsWith("Bearer ") &&
                tokens.verify(bearer.single().removePrefix("Bearer "), request.method, request.path)
        }
        return sessionAuthentication?.invoke(request) == true
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true; http?.stop(0); http = null; readers.shutdownNow(); handlers.shutdownNow()
        routes.forEach { it.active.set(false) }; routes = emptyList()
    }

    private companion object {
        const val MAXIMUM_REQUESTS = 64
        /** Ready to send, so that refusing takes no more than writing it. */
        val BUSY = """{"error":"Busy"}""".toByteArray()
    }
}
