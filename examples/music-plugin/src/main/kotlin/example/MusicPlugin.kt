package example

import labs.cerberus.ts.plugin.JavaPlugin
import labs.cerberus.ts.music.MusicBotLimitException
import labs.cerberus.ts.music.MusicService
import labs.cerberus.ts.music.MusicStatus
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import java.util.concurrent.*
import labs.cerberus.ts.rest.RestException
import labs.cerberus.ts.web.WebPage
import java.util.concurrent.atomic.AtomicBoolean

/** Paper-style optional plugin. Network and media work stays off the Query event dispatcher. */
class MusicPlugin : JavaPlugin() {
    private val busy = AtomicBoolean()
    private val stopping = AtomicBoolean()
    private val ownership = Any()
    private val ownedVideoBots = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val ownedBots = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val worker = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("cerberus-music-commands").factory())
    private lateinit var profiles: BotProfiles
    private val restoreErrors = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, String>()
    private val mapper = jacksonObjectMapper()
    override fun onEnable() {
        profiles = BotProfiles(dataFolder.toPath().resolve("bots.json"))
        val startupProfiles = profiles.list()
        // Reserve the command worker before publishing routes or command executors.
        if (startupProfiles.isNotEmpty()) busy.set(true)
        val music = getService(MusicService::class.java)
        getCommand("music")!!.setExecutor { sender, _, _, args ->
            if (args.isEmpty()) return@setExecutor false
            if (!busy.compareAndSet(false, true)) {
                sender.sendMessage("Ein Musik-Befehl läuft noch. Bitte kurz warten.")
                return@setExecutor true
            }
            try {
                worker.execute {
                    try {
                        fun argument(index: Int) = args.getOrNull(index) ?: throw IllegalArgumentException("Argument fehlt. Siehe !music help")
                        fun integer(index: Int) = argument(index).toIntOrNull() ?: throw IllegalArgumentException("Zahl erwartet")
                        fun source() = args.drop(2).joinToString(" ").also { require(it.isNotBlank()) { "Musikquelle fehlt" } }
                        when (argument(0).lowercase()) {
                            "help" -> sender.sendMessage("!music create <id> <channel-id> [name] | play/add <id> <Datei/URL> | pause/resume/skip/stop/status/queue/remove <id> | volume <id> <0-100> | move <id> <channel-id> | list")
                            "create" -> {
                                val id = argument(1)
                                val status = createBot(id, integer(2), args.drop(3).joinToString(" "))
                                sender.sendMessage("Musik-Bot $id verbunden (Client ${status.clientId}).")
                            }
                            "list" -> sender.sendMessage(music.list().joinToString("\n", transform = ::describe).ifBlank { "Keine Musik-Bots verbunden." })
                            "play" -> { music.bot(argument(1)).play(source()); sender.sendMessage("Wiedergabe wird geladen.") }
                            "add" -> { music.bot(argument(1)).enqueue(source()); sender.sendMessage("Zur Warteschlange hinzugefügt.") }
                            "pause" -> { music.bot(argument(1)).pause(); sender.sendMessage("Pausiert.") }
                            "resume" -> { music.bot(argument(1)).resume(); sender.sendMessage("Wiedergabe fortgesetzt.") }
                            "skip" -> { music.bot(argument(1)).skip(); sender.sendMessage("Titel übersprungen.") }
                            "stop" -> { music.bot(argument(1)).stop(); sender.sendMessage("Wiedergabe gestoppt und Warteschlange geleert.") }
                            "volume" -> { perform("audio", argument(1), "volume", volume = integer(2)); sender.sendMessage("Lautstärke: ${integer(2)} %.") }
                            "move" -> { perform("audio", argument(1), "move", channelId = integer(2)); sender.sendMessage("Musik-Bot verschoben.") }
                            "status", "queue" -> sender.sendMessage(describe(music.bot(argument(1)).status()))
                            "remove" -> { removeBot(argument(1)); sender.sendMessage("Musik-Bot getrennt.") }
                            else -> sender.sendMessage("Unbekannter Musik-Befehl. Siehe !music help")
                        }
                    } catch (e: Exception) {
                        val detail = if (e is IllegalArgumentException || e is IllegalStateException) e.message else e.javaClass.simpleName
                        runCatching { sender.sendMessage("Musik-Befehl fehlgeschlagen: $detail") }
                    } finally { busy.set(false) }
                }
            } catch (e: Exception) { busy.set(false); throw e }
            true
        }
        if (server.web.isAvailable) {
            server.web.registerController(MusicWebController(this, music))
            server.web.registerPage(WebPage("control", "Musik-Bots", "Musik abspielen, Bots verbinden und Warteschlangen verwalten.", "index.js", "style.css", 50),
                mapOf("index.js" to "web/index.js", "style.css" to "web/style.css", "video.js" to "web/video.js", "preview.js" to "web/preview.js", "persistence.js" to "web/persistence.js", "artwork.js" to "web/artwork.js"))
        }
        if (startupProfiles.isNotEmpty()) {
            worker.execute {
                try {
                    startupProfiles.forEach { profile ->
                        if (!stopping.get()) runCatching { connectProfile(profile) }.onFailure {
                            restoreErrors[profile.kind to profile.id] = "Automatischer Start fehlgeschlagen. ${connectionHint(it)} Erneut verbinden."
                            logger.warning("Permanenter ${profile.kind}-Bot ${profile.id} konnte nicht starten (${it.javaClass.simpleName}).")
                        }
                    }
                } finally { busy.set(false) }
            }
        }
        logger.info("Musik-Befehle bereit: !music help")
    }
    private fun describe(status: MusicStatus) = buildString {
        append("${status.id}: ${if (status.connected) "verbunden" else "getrennt"}, ${status.volume} %, ")
        append(if (status.paused) "pausiert" else status.current?.let { "spielt $it" } ?: "bereit")
        append("; Warteschlange: ${status.queued.joinToString().ifBlank { "leer" }}")
        status.metadata?.let { info -> append("; Aktuell: ${listOfNotNull(info.artist, info.title).joinToString(" – ")}"); info.station?.let { append(" ($it)") } }
        status.error?.let { append("; Fehler: $it") }
        status.presentationError?.let { append("; Beschreibung/Avatar: $it") }
    }
    internal fun createBot(id: String, channelId: Int, nickname: String, channelPassword: String? = null,
        permanent: Boolean = false, startSource: String? = null, volume: Int = 50, externalServer: MusicServer? = null): MusicStatus {
        check(profiles.get("audio", id) == null) { "Ein Bot mit dieser ID existiert bereits." }
        val profile = BotProfile("audio", id, channelId, nickname.ifBlank { "Cerberus Music $id".take(30) }, channelPassword,
            permanent, startSource?.trim()?.takeIf { it.isNotEmpty() }, volume, externalServer).validated()
        connectProfile(profile)
        try { profiles.put(profile) } catch (e: Exception) { getService(MusicService::class.java).remove(id); ownedBots -= id; throw e }
        return getService(MusicService::class.java).bot(id).status()
    }
    private fun connectAudio(profile: BotProfile): MusicStatus {
        val id = profile.id; val channelId = profile.channelId
        val nickname = profile.nickname; val channelPassword = profile.channelPassword
        val name = nickname.ifBlank { "Cerberus Music $id".take(30) }
        require(name.length in 3..30 && name.none { it.isISOControl() }) { "Name: 3 bis 30 Zeichen ohne Steuerzeichen" }
        // An external client needs only its own voice connection, independently of the main Query.
        val target = profile.externalServer ?: run {
            val voice = server.teamSpeak
            if (!voice.isConnected) throw RestException(503, "Die Query-Verbindung zum TeamSpeak-Server fehlt.")
            MusicServer(voice.config.host, voice.serverInfo().getValue("virtualserver_port").toInt(),
                System.getenv("CERBERUS_VOICE_PASSWORD"))
        }
        val status = getService(MusicService::class.java).create(id, target.host, target.port, channelId, name,
            target.password, channelPassword)
        synchronized(ownership) {
            if (stopping.get()) {
                getService(MusicService::class.java).remove(id)
                throw RestException(503, "Das Musik-Plugin wird beendet.")
            }
            ownedBots += id
        }
        return status
    }
    internal fun createVideoBot(id: String, channelId: Int, nickname: String, channelPassword: String? = null,
        permanent: Boolean = false, startSource: String? = null, volume: Int = 25): labs.cerberus.ts.music.VideoStatus {
        check(profiles.get("video", id) == null) { "Ein Bot mit dieser ID existiert bereits." }
        val profile = BotProfile("video", id, channelId, nickname.ifBlank { "Cerberus Video $id".take(30) }, channelPassword,
            permanent, startSource?.trim()?.takeIf { it.isNotEmpty() }, volume).validated()
        connectProfile(profile)
        try { profiles.put(profile) } catch (e: Exception) { getService(MusicService::class.java).video.remove(id); ownedVideoBots -= id; throw e }
        return getService(MusicService::class.java).video.bot(id).status()
    }
    private fun connectVideo(profile: BotProfile): labs.cerberus.ts.music.VideoStatus {
        val id = profile.id; val channelId = profile.channelId
        val nickname = profile.nickname; val channelPassword = profile.channelPassword
        val voice = server.teamSpeak
        if (!voice.isConnected) throw RestException(503, "Die Query-Verbindung zum TeamSpeak-Server fehlt.")
        val video = getService(MusicService::class.java).video
        val status = video.create(id, voice.config.host, voice.serverInfo().getValue("virtualserver_port").toInt(), channelId,
            nickname.ifBlank { "Cerberus Video $id".take(30) }, System.getenv("CERBERUS_VOICE_PASSWORD"), channelPassword)
        synchronized(ownership) {
            if (stopping.get()) { video.remove(id); throw RestException(503, "Das Musik-Plugin wird beendet.") }
            ownedVideoBots += id
        }
        return status
    }
    internal fun removeVideoBot(id: String) {
        requireProfile("video", id); profiles.remove("video", id)
        if (getService(MusicService::class.java).video.list().any { it.id == id }) getService(MusicService::class.java).video.remove(id)
        ownedVideoBots -= id; restoreErrors.remove("video" to id)
    }
    internal fun removeBot(id: String) {
        requireProfile("audio", id); profiles.remove("audio", id)
        if (getService(MusicService::class.java).list().any { it.id == id }) getService(MusicService::class.java).remove(id)
        ownedBots -= id; restoreErrors.remove("audio" to id)
    }
    private fun requireProfile(kind: String, id: String) = profiles.get(kind, id)
        ?: throw RestException(404, "Dieser Bot existiert nicht mehr.")
    internal fun settings(kind: String, id: String, permanent: Boolean, startSource: String?): ObjectNode {
        val old = requireProfile(kind, id)
        profiles.put(old.copy(permanent = permanent, startSource = startSource?.trim()?.takeIf { it.isNotEmpty() }))
        return statuses(kind).first { it.path("id").asText() == id }
    }
    internal fun statuses(kind: String): List<ObjectNode> {
        val music = getService(MusicService::class.java)
        val live = if (kind == "audio") music.list().associateBy { it.id } else music.video.list().associateBy { it.id }
        return profiles.list(kind).map { profile ->
            val node = live[profile.id]?.let { mapper.valueToTree<ObjectNode>(it) }
                ?: mapper.createObjectNode().put("id", profile.id).put("connected", false).put("clientId", 0)
                    .put("phase", if (restoreErrors.containsKey(kind to profile.id)) "ERROR" else "LOADING")
                    .put("volume", profile.volume).put("paused", false).put("viewers", 0).put("previewViewers", 0)
                    .also { it.putArray("queued"); it.put("error", restoreErrors[kind to profile.id]) }
            node.put("permanent", profile.permanent).put("startSource", profile.startSource)
                .put("channelId", profile.channelId).put("nickname", profile.nickname)
            if (kind == "audio") node.put("avatarRevision", music.avatar(profile.id)?.revision)
            node.put("external", profile.externalServer != null)
            profile.externalServer?.let { target ->
                node.putObject("server").put("host", target.host).put("port", target.port)
                    .put("passwordConfigured", !target.password.isNullOrEmpty())
            }
            node
        }
    }
    internal fun avatar(id: String): labs.cerberus.ts.music.MusicAvatar {
        requireProfile("audio", id)
        return getService(MusicService::class.java).avatar(id)
            ?: throw RestException(404, "Für diesen Bot ist noch kein Avatar verfügbar.")
    }
    private fun connectProfile(profile: BotProfile) {
        val music = getService(MusicService::class.java)
        try {
            if (profile.kind == "audio") {
                connectAudio(profile)
                music.bot(profile.id).volume(profile.volume)
                profile.startSource?.let { music.bot(profile.id).play(it) }
            } else {
                connectVideo(profile)
                music.video.bot(profile.id).action("volume", volume = profile.volume)
                profile.startSource?.let { music.video.bot(profile.id).action("play", source = it) }
            }
            restoreErrors.remove(profile.kind to profile.id)
        } catch (e: Exception) {
            // A failed start must not leave an orphaned connection or discard its saved definition.
            if (profile.kind == "audio" && ownedBots.remove(profile.id)) runCatching { music.remove(profile.id) }
            if (profile.kind == "video" && ownedVideoBots.remove(profile.id)) runCatching { music.video.remove(profile.id) }
            throw e
        }
    }
    internal fun perform(kind: String, id: String, action: String, source: String? = null,
        volume: Int? = null, channelId: Int? = null, channelPassword: String? = null): ObjectNode {
        val profile = requireProfile(kind, id)
        val updated = when (action) {
            "volume" -> profile.copy(volume = volume ?: throw RestException(400, "Lautstärke fehlt.")).validated()
            "move" -> {
                require(channelId != null && channelId > 0) { "Zum Verschieben eine positive Channel-ID angeben." }
                profile.copy(channelId = channelId, channelPassword = channelPassword).validated()
            }
            else -> profile
        }
        val music = getService(MusicService::class.java)
        val connected = if (kind == "audio") music.list().any { it.id == id && it.connected }
            else music.video.list().any { it.id == id && it.connected }
        // A deleted/inaccessible startup channel can be corrected before retrying a failed connection.
        if (action == "move" && !connected) {
            profiles.put(updated)
            return statuses(kind).first { it.path("id").asText() == id }
        }
        if (action == "connect") {
            val reconnect = {
                if (kind == "audio" && music.list().any { it.id == id }) { music.remove(id); ownedBots -= id }
                if (kind == "video" && music.video.list().any { it.id == id }) { music.video.remove(id); ownedVideoBots -= id }
                try { connectProfile(profile) } catch (e: Exception) {
                    restoreErrors[kind to id] = "Verbindung fehlgeschlagen. ${connectionHint(e)}"
                    throw e
                }
            }
            if (kind == "audio") synchronized(music) {
                // Share the service lock with limit updates and creation; reject before removing an existing bot.
                if (music.limits().let { it.allocatedBots > it.maxBots })
                    throw RestException(409, "Musik-Bot-Limit überschritten. Vorhandene Bots entfernen oder das Limit erhöhen; dieser Bot bleibt unverändert.")
                reconnect()
            } else reconnect()
        } else if (kind == "video") {
            music.video.bot(id).action(action, source, volume, channelId, channelPassword)
        } else {
            val bot = music.bot(id)
            when (action) {
                "play" -> bot.play(source ?: throw RestException(400, "Musikquelle fehlt."))
                "enqueue" -> bot.enqueue(source ?: throw RestException(400, "Musikquelle fehlt."))
                "pause" -> bot.pause()
                "resume" -> bot.resume()
                "skip" -> bot.skip()
                "stop" -> bot.stop()
                "volume" -> bot.volume(volume ?: throw RestException(400, "Lautstärke fehlt."))
                "move" -> bot.move(channelId ?: throw RestException(400, "Channel fehlt."), channelPassword)
                else -> throw RestException(400, "Unbekannte Musik-Aktion.")
            }
        }
        if (action in setOf("volume", "move")) profiles.put(updated)
        return statuses(kind).first { it.path("id").asText() == id }
    }
    /** Web writes share the command worker, so competing operations are rejected rather than queued. */
    internal fun <T> webWrite(action: () -> T): T {
        if (stopping.get()) throw RestException(503, "Das Musik-Plugin wird beendet.")
        if (!busy.compareAndSet(false, true)) throw RestException(409, "Ein Musik-Befehl läuft noch. Bitte kurz warten.")
        val future = try { worker.submit(Callable { try { action() } finally { busy.set(false) } }) }
        catch (_: RejectedExecutionException) { busy.set(false); throw RestException(503, "Das Musik-Plugin wird beendet.") }
        try { return future.get() }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); throw RestException(503, "Anfrage unterbrochen. Status vor erneutem Senden prüfen.") }
        catch (_: CancellationException) { throw RestException(503, "Das Musik-Plugin wird beendet.") }
        catch (e: ExecutionException) {
            when (val cause = e.cause) {
                is RestException -> throw cause
                is IllegalArgumentException -> throw RestException(400, cause.message ?: "Ungültige Musik-Eingabe.")
                is IllegalStateException -> throw RestException(409, cause.message ?: "Musik-Aktion derzeit nicht möglich.")
                else -> { logger.warning("Musik-Webaktion fehlgeschlagen: ${cause?.javaClass?.simpleName}"); throw RestException(502, "Die Musik-Aktion ist fehlgeschlagen. ${connectionHint(cause)}") }
            }
        }
    }
    /** Only known protocol codes become text; never forward raw remote messages or credentials. */
    private fun connectionHint(failure: Throwable?): String {
        var cause = failure
        repeat(8) {
            if (cause is MusicBotLimitException) return cause.message!!
            when (cause?.message) {
                "VOICE_PASSWORD_REJECTED" -> return "Das Server-Passwort wurde abgelehnt."
                "VOICE_IDENTITY_REJECTED" -> return "Die Bot-Identität wurde vom Zielserver abgelehnt."
                "VOICE_BANNED" -> return "Der Bot ist auf dem Zielserver gebannt."
                "VOICE_FLOOD_REJECTED" -> return "Der Zielserver begrenzt Verbindungen. Später erneut versuchen."
                "VOICE_VERSION_REJECTED" -> return "Der Zielserver hat die Client-Version abgelehnt."
                "VOICE_CLONES_REJECTED" -> return "Der Zielserver erlaubt keine weitere Verbindung dieser Identität."
            }
            cause = cause?.cause
        }
        return "Server-Adresse, Voice-UDP-Port, Channel, Passwort und Serverrechte prüfen."
    }
    override fun onDisable() {
        stopping.set(true)
        worker.shutdownNow().forEach { (it as? Future<*>)?.cancel(false) }
        try { worker.awaitTermination(15, TimeUnit.SECONDS) }
        catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        val ids = synchronized(ownership) { ownedBots.toList().also { ownedBots.clear() } }
        ids.forEach { id -> runCatching { getService(MusicService::class.java).remove(id) } }
        val videoIds = synchronized(ownership) { ownedVideoBots.toList().also { ownedVideoBots.clear() } }
        videoIds.forEach { id -> runCatching { getService(MusicService::class.java).video.remove(id) } }
    }
}
