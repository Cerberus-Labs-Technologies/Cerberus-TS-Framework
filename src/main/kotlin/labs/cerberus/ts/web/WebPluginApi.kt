package labs.cerberus.ts.web

import labs.cerberus.ts.plugin.PluginManager
import labs.cerberus.ts.plugin.ResourceScope
import labs.cerberus.ts.rest.*
import labs.cerberus.ts.service.RestResponse
import labs.cerberus.ts.service.RestService

/** Core-owned routes remain available when a plugin removes its own web pages. */
class WebPluginApi(private val plugins: PluginManager, rest: RestService) : AutoCloseable {
    private val scope = ResourceScope()
    init {
        try {
            scope.own(rest.registerController(Controller()))
            scope.own(rest.route("POST", "/api/web/plugins/upload", PluginManager.MAX_UPLOAD_BYTES) { request ->
                val contentType = request.headers["content-type"]?.singleOrNull()?.substringBefore(';')?.lowercase()
                if (contentType !in setOf("application/java-archive", "application/octet-stream", "application/zip"))
                    throw RestException(415, "Plugin als JAR-Datei hochladen.")
                val filename = request.queryParameters["filename"]?.singleOrNull()
                    ?: throw RestException(400, "Genau einen JAR-Dateinamen angeben.")
                call { RestResponse(201, plugins.install(filename, request.body)) }
            })
        } catch (error: Throwable) { scope.close(); throw error }
    }
    private fun <T> call(action: () -> T): T = try { action() }
        catch (error: NoSuchElementException) { throw RestException(404, error.message ?: "Plugin nicht gefunden.") }
        catch (error: IllegalArgumentException) { throw RestException(400, error.message ?: "Ungültige Plugin-Anfrage.") }
        catch (error: IllegalStateException) { throw RestException(409, error.message ?: "Plugin-Aktion derzeit nicht möglich.") }
        catch (_: java.io.IOException) { throw RestException(500, "Plugin-Dateien konnten nicht verarbeitet werden. Dateirechte und freien Speicher prüfen.") }
    @RestController("/api/web/plugins")
    inner class Controller {
        @RequestMapping(RequestMethod.GET, "") fun list() = plugins.inventory()
        @RequestMapping(RequestMethod.POST, "/{id}/enable")
        fun enable(@PathParam("id") id: String) = call { plugins.enable(id) }
        @RequestMapping(RequestMethod.POST, "/{id}/disable")
        fun disable(@PathParam("id") id: String) = call { plugins.disable(id) }
        @RequestMapping(RequestMethod.DELETE, "/{id}")
        fun delete(@PathParam("id") id: String) = call { plugins.delete(id); mapOf("removed" to true) }
    }
    override fun close() = scope.close()
}
