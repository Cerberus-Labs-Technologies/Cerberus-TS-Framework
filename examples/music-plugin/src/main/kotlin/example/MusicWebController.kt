package example

import labs.cerberus.ts.music.MusicService
import labs.cerberus.ts.rest.*

/** The same bearer method/path scopes as other plugin APIs; no arbitrary Query commands. */
@RestController("")
class MusicWebController(private val plugin: MusicPlugin, private val music: MusicService) {
    data class Create(val id: String, val channelId: Int, val nickname: String = "", val channelPassword: String? = null)
    data class Action(val action: String, val source: String? = null, val volume: Int? = null,
        val channelId: Int? = null, val channelPassword: String? = null)
    data class Channel(val id: Int, val parentId: Int, val name: String)

    @RequestMapping(RequestMethod.GET, "/bots") fun bots() = music.list()
    @RequestMapping(RequestMethod.GET, "/channels") fun channels(): List<Channel> {
        val server = plugin.server.teamSpeak
        if (!server.isConnected) throw RestException(503, "Die Query-Verbindung zum TeamSpeak-Server fehlt.")
        return server.channels(refresh = true).map { Channel(it.id, it.parentId, it.name) }
    }
    @RequestMapping(RequestMethod.POST, "/bots") fun create(@RequestBody body: Create) = plugin.webWrite {
        if (music.list().any { it.id == body.id }) throw RestException(409, "Ein Bot mit dieser ID existiert bereits.")
        plugin.createBot(body.id, body.channelId, body.nickname, body.channelPassword)
    }
    @RequestMapping(RequestMethod.DELETE, "/bots/{id}") fun remove(@PathParam("id") id: String) = plugin.webWrite {
        requireBot(id)
        plugin.removeBot(id)
    }
    @RequestMapping(RequestMethod.POST, "/bots/{id}/actions")
    fun action(@PathParam("id") id: String, @RequestBody body: Action) = plugin.webWrite {
        val bot = requireBot(id)
        when (body.action) {
            "play" -> bot.play(body.source ?: throw RestException(400, "Musikquelle fehlt."))
            "enqueue" -> bot.enqueue(body.source ?: throw RestException(400, "Musikquelle fehlt."))
            "pause" -> bot.pause()
            "resume" -> bot.resume()
            "skip" -> bot.skip()
            "stop" -> bot.stop()
            "volume" -> bot.volume(body.volume ?: throw RestException(400, "Lautstärke fehlt."))
            "move" -> bot.move(body.channelId ?: throw RestException(400, "Channel fehlt."), body.channelPassword)
            else -> throw RestException(400, "Unbekannte Musik-Aktion.")
        }
        bot.status()
    }
    @RequestMapping(RequestMethod.GET, "/video") fun video() = mapOf("available" to music.video.available(), "bots" to music.video.list(), "maxViewers" to 4, "maxHeight" to 720)
    @RequestMapping(RequestMethod.POST, "/video") fun createVideo(@RequestBody body: Create) = plugin.webWrite {
        plugin.createVideoBot(body.id, body.channelId, body.nickname, body.channelPassword)
    }
    @RequestMapping(RequestMethod.POST, "/video/{id}/actions")
    fun videoAction(@PathParam("id") id: String, @RequestBody body: Action) = plugin.webWrite {
        requireVideo(id).action(body.action, body.source, body.volume, body.channelId, body.channelPassword)
    }
    @RequestMapping(RequestMethod.DELETE, "/video/{id}") fun removeVideo(@PathParam("id") id: String) = plugin.webWrite {
        requireVideo(id)
        plugin.removeVideoBot(id)
        mapOf("removed" to true)
    }
    private fun <T> previewCall(action: () -> T): T = try { action() }
        catch (e: IllegalArgumentException) { throw RestException(400, e.message ?: "Ungültige Video-Vorschau.") }
        catch (e: IllegalStateException) { throw RestException(409, e.message ?: "Video-Vorschau ist derzeit nicht verfügbar.") }
    data class PreviewAnswer(val sdp: String)
    data class PreviewCandidates(val candidates: List<labs.cerberus.ts.music.PreviewCandidate>)
    private fun previewOwner(request: labs.cerberus.ts.service.RestRequest): String {
        val value = request.headers.entries.firstOrNull { it.key.equals("Authorization", true) }?.value?.singleOrNull()
            ?: throw RestException(401, "Anmeldung erforderlich.")
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))
    }
    @RequestMapping(RequestMethod.POST, "/video/{id}/preview")
    fun preview(@PathParam("id") id: String, request: labs.cerberus.ts.service.RestRequest) = previewCall {
        requireVideo(id).preview("preview.open", previewOwner(request))
    }
    @RequestMapping(RequestMethod.GET, "/video/{id}/preview/{session}")
    fun previewPoll(@PathParam("id") id: String, @PathParam("session") session: String, request: labs.cerberus.ts.service.RestRequest) = previewCall {
        val after = request.queryParameters["after"]?.let { it.singleOrNull()?.toIntOrNull() ?: throw RestException(400, "Ungültiger Vorschau-Kandidatenstand.") } ?: 0
        requireVideo(id).preview("preview.poll", previewOwner(request), session, after = after)
    }
    @RequestMapping(RequestMethod.POST, "/video/{id}/preview/{session}/answer")
    fun previewAnswer(@PathParam("id") id: String, @PathParam("session") session: String, @RequestBody body: PreviewAnswer, request: labs.cerberus.ts.service.RestRequest) = previewCall {
        requireVideo(id).preview("preview.answer", previewOwner(request), session, sdp = body.sdp)
    }
    @RequestMapping(RequestMethod.POST, "/video/{id}/preview/{session}/candidates")
    fun previewCandidates(@PathParam("id") id: String, @PathParam("session") session: String, @RequestBody body: PreviewCandidates, request: labs.cerberus.ts.service.RestRequest) = previewCall {
        requireVideo(id).preview("preview.candidates", previewOwner(request), session, candidates = body.candidates)
    }
    @RequestMapping(RequestMethod.DELETE, "/video/{id}/preview/{session}")
    fun previewClose(@PathParam("id") id: String, @PathParam("session") session: String, request: labs.cerberus.ts.service.RestRequest) = previewCall {
        requireVideo(id).preview("preview.close", previewOwner(request), session)
    }
    private fun requireVideo(id: String) = music.video.list().firstOrNull { it.id == id }?.let { music.video.bot(id) }
        ?: throw RestException(404, "Dieser Video-Bot existiert nicht mehr.")
    private fun requireBot(id: String) = music.list().firstOrNull { it.id == id }?.let { music.bot(id) }
        ?: throw RestException(404, "Dieser Musik-Bot existiert nicht mehr.")
}
