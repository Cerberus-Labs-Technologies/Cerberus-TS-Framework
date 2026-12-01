package labs.cerberus.ts.voice

import com.github.manevolent.ts3j.identity.LocalIdentity
import java.nio.file.*
import java.nio.file.attribute.PosixFilePermissions

/** Upgrade proof of work without changing the public/private key or the client's UID. */
internal object VoiceIdentities {
    const val MIN_SECURITY = 20
    fun load(path: Path): LocalIdentity {
        Files.createDirectories(path.parent)
        val existing = Files.exists(path)
        val identity = if (existing) Files.newInputStream(path).use(LocalIdentity::read) else LocalIdentity.generateNew(MIN_SECURITY)
        if (existing && identity.securityLevel >= MIN_SECURITY) return identity
        identity.improveSecurity(MIN_SECURITY)
        val attributes = if (path.fileSystem.supportedFileAttributeViews().contains("posix"))
            arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))) else emptyArray()
        val temporary = Files.createTempFile(path.parent, ".identity-", ".ini", *attributes)
        try {
            identity.save(temporary.toFile())
            val replace = if (existing) arrayOf(StandardCopyOption.REPLACE_EXISTING) else emptyArray()
            try { Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, *replace) }
            catch (_: AtomicMoveNotSupportedException) { Files.move(temporary, path, *replace) }
        } finally { Files.deleteIfExists(temporary) }
        return identity
    }
}

/** Stable codes only; never forward the server's raw rejection text or credentials. */
internal class VoiceLoginRejection(code: String) : java.io.IOException(code)
internal fun voiceLoginRejection(failure: Throwable): VoiceLoginRejection? {
    val codes = mapOf(
        "could not validate client identity" to "VOICE_IDENTITY_REJECTED",
        "invalid server password" to "VOICE_PASSWORD_REJECTED",
        "client is banned" to "VOICE_BANNED",
        "client is flooding" to "VOICE_FLOOD_REJECTED",
        "client version outdated" to "VOICE_VERSION_REJECTED",
        "too many clones already connected" to "VOICE_CLONES_REJECTED"
    )
    return generateSequence(failure) { it.cause }.take(8)
        .mapNotNull { codes[it.message?.lowercase(java.util.Locale.ROOT)] }.firstOrNull()?.let(::VoiceLoginRejection)
}
