package example

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.*
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.attribute.PosixFilePermissions

/** Password is written only to the owner's private profile file, never to status responses. */
data class MusicServer(val host: String, val port: Int = 9987, val password: String? = null) {
    fun validated(): MusicServer {
        require(host.isNotEmpty() && host.length <= 253 && host.matches(Regex("[A-Za-z0-9._:-]+")) &&
            (!host.contains(':') || host.count { it == ':' } >= 2 && host.matches(Regex("[A-Fa-f0-9:.]+")))) {
            "Server-Adresse ohne Protokoll und Port eingeben (Hostname, IPv4 oder IPv6)."
        }
        require(port in 1..65535) { "Voice-UDP-Port: 1 bis 65535." }
        require(password == null || password.length <= 1024 && password.none { it.isISOControl() }) { "Ungültiges Server-Passwort." }
        return this
    }
    override fun toString() = "MusicServer(host=$host, port=$port)"
}

/** Definitions are independent of playback state. Only permanent definitions reach disk. */
internal data class BotProfile(val kind: String, val id: String, val channelId: Int, val nickname: String,
    val channelPassword: String? = null, val permanent: Boolean = false, val startSource: String? = null,
    val volume: Int = 25, val externalServer: MusicServer? = null) {
    fun validated(): BotProfile {
        require(kind in setOf("audio", "video"))
        require(id.matches(Regex("[a-z][a-z0-9_-]{0,19}"))) { "Bot-ID: maximal 20 Kleinbuchstaben, Ziffern, _ oder -." }
        externalServer?.validated()
        require(externalServer == null || kind == "audio") { "Externe Server werden für Audio-Bots unterstützt." }
        require(channelId > 0 || channelId == 0 && externalServer != null) { "Ungültiger Channel." }
        require(channelId != 0 || channelPassword.isNullOrEmpty()) { "Für einen Channel mit Passwort seine Channel-ID angeben." }
        require(nickname.length in 3..30 && nickname.none { it.isISOControl() }) { "Name: 3 bis 30 Zeichen ohne Steuerzeichen" }
        require(volume in 0..100) { "Lautstärke: 0 bis 100." }
        require(channelPassword == null || channelPassword.length <= 1024) { "Channel-Passwort zu lang." }
        require(startSource == null || startSource.isNotBlank() && startSource.length <= 8192 && startSource.none { it == '\u0000' || it == '\r' || it == '\n' }) { "Ungültige Startquelle." }
        return this
    }
}

internal class BotProfiles(private val file: Path) {
    private data class Document(val version: Int = 1, val bots: List<BotProfile> = emptyList())
    private val mapper = jacksonObjectMapper()
    private var profiles = linkedMapOf<Pair<String, String>, BotProfile>()
    init {
        if (Files.exists(file)) {
            check(Files.size(file) <= 2 * 1024 * 1024) { "Bot-Profildatei ist zu groß." }
            val document = mapper.readValue(file.toFile(), Document::class.java)
            check(document.version == 1 && document.bots.size <= 200) { "Ungültige Bot-Profildatei." }
            document.bots.forEach { profile ->
                profile.validated()
                check(profile.permanent && profiles.put(profile.kind to profile.id, profile) == null) { "Ungültige oder doppelte Bot-Profile." }
            }
        }
    }
    @Synchronized fun list(kind: String? = null) = profiles.values.filter { kind == null || it.kind == kind }
    @Synchronized fun get(kind: String, id: String) = profiles[kind to id]
    @Synchronized fun put(profile: BotProfile) {
        profile.validated()
        update(LinkedHashMap(profiles).apply { put(profile.kind to profile.id, profile) })
    }
    @Synchronized fun remove(kind: String, id: String) = update(LinkedHashMap(profiles).apply { remove(kind to id) })
    private fun update(next: LinkedHashMap<Pair<String, String>, BotProfile>) {
        Files.createDirectories(file.parent)
        val temporary = Files.createTempFile(file.parent, ".bots-", ".tmp")
        try {
            if (Files.getFileStore(temporary).supportsFileAttributeView("posix"))
                Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"))
            mapper.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), Document(bots = next.values.filter { it.permanent }))
            try { Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING) }
            catch (_: AtomicMoveNotSupportedException) { Files.move(temporary, file, REPLACE_EXISTING) }
            profiles = next
        } finally { Files.deleteIfExists(temporary) }
    }
}
