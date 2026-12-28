package labs.cerberus.ts.web

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import labs.cerberus.ts.rest.RestException
import labs.cerberus.ts.service.RestRequest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.nio.file.*
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Semaphore

/** Separate web identities; TeamSpeak identities and existing API tokens retain their own permissions. */
class WebAccounts(private val file: Path, publicUrl: String? = System.getenv("CERBERUS_WEB_PUBLIC_URL"),
    private val clock: Clock = Clock.systemUTC()) {
    enum class Role { ADMIN, MUSIC, GAMESERVER, VIEWER }
    enum class Status { ACTIVE, PENDING, DISABLED }
    data class User(val id: String, val username: String, val role: Role, val status: Status, val createdAt: Long)
    private data class Account(val user: User, val salt: String, val passwordHash: String)
    private data class Session(val hash: String, val userId: String, val expiresAt: Long, val persistent: Boolean)
    private data class State(val version: Int = 1, val accounts: List<Account> = emptyList(), val sessions: List<Session> = emptyList())
    data class Login(val user: User, val token: String, val expiresAt: Long, val persistent: Boolean) {
        fun response() = mapOf("user" to user, "csrfToken" to digest("csrf:$token"), "expiresAt" to expiresAt)
    }
    private val mapper = jacksonObjectMapper()
    private val random = SecureRandom()
    private val crypto = Semaphore(4)
    private val dummySalt = ByteArray(16).also(random::nextBytes)
    private var state = if (Files.exists(file)) {
        check(Files.size(file) <= 4 * 1024 * 1024) { "Web account store is too large" }
        mapper.readValue(file.toFile(), State::class.java).also {
            check(it.version == 1 && it.accounts.size <= 256 && it.sessions.size <= 2048)
            check(it.accounts.map { a -> canonical(a.user.username) }.distinct().size == it.accounts.size)
            check(it.accounts.map { a -> a.user.id }.distinct().size == it.accounts.size)
            it.accounts.forEach { a -> check(decode(a.salt).size == 16 && decode(a.passwordHash).size == 32) }
        }
    } else State()
    private var setupHash: String? = null
    private var setupExpires = 0L
    private data class Attempts(val expiresAt: Long, val count: Int)
    private val attempts = linkedMapOf<String, Attempts>()
    val publicOrigin = publicUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
        val uri = java.net.URI(value)
        require(uri.path.orEmpty() in setOf("", "/")) { "CERBERUS_WEB_PUBLIC_URL must be an HTTP(S) origin" }
        origin(uri.toString().removeSuffix("/")) ?: throw IllegalArgumentException("CERBERUS_WEB_PUBLIC_URL must be an HTTP(S) origin")
    }
    @Synchronized fun setupRequired() = state.accounts.isEmpty()
    @Synchronized fun setupCode(): String {
        check(setupRequired()) { "Ein Admin-Konto ist bereits eingerichtet." }
        return secret().also { setupHash = digest(it); setupExpires = now() + Duration.ofMinutes(15).seconds }
    }
    @Synchronized fun users(): List<User> = state.accounts.map { it.user }.sortedBy { canonical(it.username) }
    private fun now() = clock.instant().epochSecond
    private fun secret() = encode(ByteArray(32).also(random::nextBytes))
    private fun validatePassword(value: String) {
        require(value.length in 12..128 && value.none { it == '\u0000' }) { "Passwort: 12 bis 128 Zeichen." }
    }
    private fun password(value: String, salt: ByteArray): ByteArray {
        if (!crypto.tryAcquire()) throw RestException(429, "Zu viele Anmeldungen. Bitte kurz warten.")
        val chars = value.toCharArray()
        val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt).withMemoryAsKB(19456).withIterations(2).withParallelism(1).build()
        return try { ByteArray(32).also { Argon2BytesGenerator().apply { init(parameters) }.generateBytes(chars, it) } }
        finally { chars.fill('\u0000'); parameters.clear(); crypto.release() }
    }
    @Synchronized fun throttle(key: String, maximum: Int = 30, seconds: Long = 900) {
        val time = now()
        attempts.entries.removeIf { it.value.expiresAt <= time }
        val previous = attempts[key]
        if (previous == null && attempts.size >= 4096 || previous != null && previous.count >= maximum)
            throw RestException(429, "Zu viele Versuche. Bitte später erneut versuchen.")
        attempts[key] = Attempts(previous?.expiresAt ?: (time + seconds), (previous?.count ?: 0) + 1)
    }
    fun register(username: String, value: String, code: String?): User {
        canonical(username); validatePassword(value)
        synchronized(this) { validateRegistration(username, code) }
        val salt = ByteArray(16).also(random::nextBytes)
        val hash = password(value, salt)
        return synchronized(this) {
            validateRegistration(username, code)
            val first = setupRequired()
            val user = User(UUID.randomUUID().toString(), username, if (first) Role.ADMIN else Role.VIEWER,
                if (first) Status.ACTIVE else Status.PENDING, now())
            commit(state.copy(accounts = state.accounts + Account(user, encode(salt), encode(hash))))
            if (first) { setupHash = null; setupExpires = 0 }
            user
        }
    }
    private fun validateRegistration(username: String, code: String?) {
        if (state.accounts.size >= 256) throw RestException(409, "Maximale Anzahl von Web-Konten erreicht.")
        if (state.accounts.any { canonical(it.user.username) == canonical(username) }) throw RestException(409, "Dieser Benutzername ist bereits vergeben.")
        if (setupRequired()) {
            val expected = setupHash ?: throw RestException(403,
                "Kein Einrichtungscode aktiv. In der Konsole web-setup eingeben; nach einem Framework-Neustart ist ein neuer Code nötig.")
            if (setupExpires <= now()) throw RestException(403,
                "Der Einrichtungscode ist abgelaufen. In der Konsole mit web-setup einen neuen Code erstellen.")
            val supplied = code?.let(::normalizeSetupCode)
            if (supplied == null || !equal(digest(supplied), expected)) throw RestException(403,
                "Der Einrichtungscode stimmt nicht überein. Den zuletzt mit web-setup erzeugten Code aus dieser Framework-Konsole kopieren (Groß-/Kleinschreibung beachten).")
        }
    }
    fun login(username: String, value: String, persistent: Boolean): Login {
        val name = runCatching { canonical(username) }.getOrNull()
        if (value.length > 128) throw RestException(401, "Benutzername oder Passwort ist falsch.")
        val account = synchronized(this) { state.accounts.firstOrNull { canonical(it.user.username) == name } }
        val hash = password(value, account?.salt?.let(::decode) ?: dummySalt)
        if (account == null || !MessageDigest.isEqual(hash, decode(account.passwordHash)))
            throw RestException(401, "Benutzername oder Passwort ist falsch.")
        return synchronized(this) {
            val current = state.accounts.firstOrNull { it.user.id == account.user.id }
            if (current != account) throw RestException(401, "Anmeldung wiederholen.")
            if (account.user.status != Status.ACTIVE) throw RestException(403,
                if (account.user.status == Status.PENDING) "Dein Konto wartet auf die Freigabe durch einen Administrator." else "Dein Konto wurde deaktiviert.")
            issue(account.user, persistent)
        }
    }
    private fun issue(user: User, persistent: Boolean): Login {
        val token = secret()
        val session = Session(digest(token), user.id, now() + if (persistent) Duration.ofDays(30).seconds else Duration.ofHours(12).seconds, persistent)
        val live = state.sessions.filter { it.expiresAt > now() }
        val kept = live.filterNot { it.userId == user.id } + live.filter { it.userId == user.id }.takeLast(11)
        if (kept.size >= 2048) throw RestException(429, "Zu viele aktive Sitzungen.")
        commit(state.copy(sessions = kept + session))
        return Login(user, token, session.expiresAt, persistent)
    }
    @Synchronized fun session(token: String): Login? {
        if (!token.matches(Regex("[A-Za-z0-9_-]{43}"))) return null
        val session = state.sessions.firstOrNull { it.hash == digest(token) && it.expiresAt > now() } ?: return null
        val user = state.accounts.firstOrNull { it.user.id == session.userId && it.user.status == Status.ACTIVE }?.user ?: return null
        return Login(user, token, session.expiresAt, session.persistent)
    }
    @Synchronized fun logout(token: String) { commit(state.copy(sessions = state.sessions.filterNot { it.hash == digest(token) || it.expiresAt <= now() })) }
    @Synchronized fun update(id: String, role: Role, status: Status): User {
        val previous = state.accounts.firstOrNull { it.user.id == id } ?: throw RestException(404, "Benutzer nicht gefunden.")
        val user = previous.user.copy(role = role, status = status)
        if (user == previous.user) return user
        val next = state.copy(accounts = state.accounts.map { if (it.user.id == id) it.copy(user = user) else it }, sessions = state.sessions.filterNot { it.userId == id })
        requireAdministrator(next)
        commit(next)
        return user
    }
    @Synchronized fun remove(id: String) {
        if (state.accounts.none { it.user.id == id }) throw RestException(404, "Benutzer nicht gefunden.")
        val next = state.copy(accounts = state.accounts.filterNot { it.user.id == id }, sessions = state.sessions.filterNot { it.userId == id })
        requireAdministrator(next); commit(next)
    }
    private fun requireAdministrator(next: State) {
        if (next.accounts.none { it.user.role == Role.ADMIN && it.user.status == Status.ACTIVE })
            throw RestException(409, "Der letzte aktive Administrator kann nicht entfernt oder herabgestuft werden.")
    }
    fun changePassword(login: Login, currentPassword: String, nextPassword: String): Login {
        validatePassword(nextPassword)
        val account = synchronized(this) { state.accounts.firstOrNull { it.user.id == login.user.id } } ?: throw RestException(401, "Erneut anmelden.")
        if (currentPassword.length > 128 || !MessageDigest.isEqual(password(currentPassword, decode(account.salt)), decode(account.passwordHash)))
            throw RestException(400, "Das aktuelle Passwort ist falsch.")
        val salt = ByteArray(16).also(random::nextBytes); val hash = password(nextPassword, salt)
        return synchronized(this) {
            if (state.accounts.firstOrNull { it.user.id == login.user.id } != account || session(login.token) == null) throw RestException(401, "Erneut anmelden.")
            // Commit the password and revoke every old session before issuing the replacement.
            commit(state.copy(accounts = state.accounts.map { if (it == account) it.copy(salt = encode(salt), passwordHash = encode(hash)) else it }, sessions = state.sessions.filterNot { it.userId == account.user.id }))
            issue(account.user, login.persistent)
        }
    }
    fun resetPassword(username: String): String {
        val name = canonical(username)
        val value = secret().take(24); val salt = ByteArray(16).also(random::nextBytes); val hash = password(value, salt)
        synchronized(this) {
            val account = state.accounts.firstOrNull { canonical(it.user.username) == name } ?: throw IllegalArgumentException("Benutzer nicht gefunden.")
            commit(state.copy(accounts = state.accounts.map { if (it == account) it.copy(salt = encode(salt), passwordHash = encode(hash)) else it }, sessions = state.sessions.filterNot { it.userId == account.user.id }))
        }
        return value
    }
    private fun commit(next: State) {
        Files.createDirectories(file.toAbsolutePath().parent)
        val temporary = Files.createTempFile(file.toAbsolutePath().parent, ".web-accounts-", ".tmp")
        try {
            if (Files.getFileStore(temporary).supportsFileAttributeView("posix")) Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"))
            mapper.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), next)
            try { Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            catch (_: AtomicMoveNotSupportedException) { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING) }
            state = next
        } finally { Files.deleteIfExists(temporary) }
    }
    companion object {
        const val COOKIE = "cerberus_session"
        /** This plugin knows which account may do what, so its API is open to every active account. */
        private const val GAME_SERVERS = "/api/plugins/pelican/"
        fun allowed(user: User, method: String, path: String): Boolean {
            if (!path.startsWith("/api/web/") && !path.startsWith("/api/plugins/")) return false
            if (user.role != Role.ADMIN && ADMIN_ONLY.any { path == it || path.startsWith("$it/") }) return false
            val reads = method in setOf("GET", "HEAD")
            return path.startsWith(GAME_SERVERS) || when (user.role) {
                Role.ADMIN -> true
                Role.VIEWER -> reads
                Role.MUSIC -> reads || path.startsWith("/api/plugins/music/")
                // Not even the TeamSpeak data: the page list only names what this account may open.
                Role.GAMESERVER -> reads && path == "/api/web/pages"
            }
        }
        /** Contain IP addresses, who did what and who may do what, so even reading them needs an administrator. */
        private val ADMIN_ONLY = listOf("/api/web/bans", "/api/web/audit", "/api/web/bot-permissions")
        // Console selection can include its label, terminal colours, wrapped lines or invisible clipboard marks.
        // Preserve every meaningful character (including case, '-' and '_'); never extract a code from arbitrary text.
        private fun normalizeSetupCode(value: String): String? {
            val code = value.replace(Regex("\u001B\\[[0-9;]*m"), "")
                .filterNot { it.isWhitespace() || Character.isSpaceChar(it) || Character.getType(it) == Character.FORMAT.toInt() }
                .removePrefix("Einrichtungscode(15Minutengültig):")
            return code.takeIf { it.matches(Regex("[A-Za-z0-9_-]{43}")) }
        }
        internal fun origin(value: String): String? {
            val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            if (scheme !in setOf("http", "https") || uri.host == null || uri.userInfo != null || !uri.path.orEmpty().isEmpty() || uri.rawQuery != null || uri.rawFragment != null || uri.port != -1 && uri.port !in 1..65535) return null
            val port = uri.port.takeIf { it != -1 && it != if (scheme == "https") 443 else 80 }
            return "$scheme://${uri.host.lowercase(Locale.ROOT)}" + (port?.let { ":$it" } ?: "")
        }
        fun digest(value: String) = encode(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))
        private fun equal(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(Charsets.US_ASCII), b.toByteArray(Charsets.US_ASCII))
        private fun encode(value: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(value)
        private fun decode(value: String) = Base64.getUrlDecoder().decode(value)
        private fun canonical(value: String): String {
            require(value.matches(Regex("[A-Za-z0-9][A-Za-z0-9_.-]{2,31}"))) { "Benutzername: 3 bis 32 Buchstaben, Ziffern, Punkt, _ oder -." }
            return value.lowercase(Locale.ROOT)
        }
    }
}
