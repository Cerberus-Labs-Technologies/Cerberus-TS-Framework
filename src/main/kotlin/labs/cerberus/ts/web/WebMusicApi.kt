package labs.cerberus.ts.web

import com.fasterxml.jackson.databind.JsonNode
import labs.cerberus.ts.music.MusicService
import labs.cerberus.ts.rest.*
import labs.cerberus.ts.service.RestService

/** Core namespace keeps global settings outside the MUSIC role's plugin write permissions. */
class WebMusicApi(private val music: MusicService, rest: RestService) : AutoCloseable {
    private val registration = rest.registerController(Controller())
    @RestController("/api/web/music/settings")
    inner class Controller {
        @RequestMapping(RequestMethod.GET, "") fun settings() = music.limits()
        @RequestMapping(RequestMethod.PUT, "")
        fun update(@RequestBody body: JsonNode): Any {
            val value = body.path("maxBots")
            if (!body.isObject || body.size() != 1 || !value.isIntegralNumber || !value.canConvertToInt() || value.intValue() !in 1..32)
                throw RestException(400, "Das Musik-Bot-Limit muss eine ganze Zahl von 1 bis 32 sein (maxBots).")
            return try { music.setMaxBots(value.intValue()) }
            catch (_: java.io.IOException) { throw RestException(500, "Das Musik-Bot-Limit konnte nicht gespeichert werden. Dateirechte und freien Speicher prüfen.") }
            catch (_: IllegalStateException) { throw RestException(409, "Der Musikdienst wird beendet.") }
        }
    }
    override fun close() = registration.close()
}
