package labs.cerberus.ts.pelican

import labs.cerberus.ts.rest.RestException
import labs.cerberus.ts.web.WebAccounts
import java.net.http.HttpClient
import java.util.UUID
import java.util.concurrent.*
import java.util.logging.Logger

/** Who owns which server and what everyone may do. Every call with an account checks it here, before the panel is asked. */
internal class GameServers(private val store: Store, private val accounts: () -> List<WebAccounts.User>, private val http: HttpClient, private val log: Logger) : AutoCloseable {
    private class Snapshot(val started: Long, val servers: Map<String, ServerInfo>)
    private class Measured(val at: Long, val usage: Usage?)
    private val worker = Executors.newVirtualThreadPerTaskExecutor()
    private val creating = ConcurrentHashMap.newKeySet<String>()
    private val measured = ConcurrentHashMap<String, Measured>()
    private val measuring = ConcurrentHashMap<String, Future<*>>()
    private val fetching = Any()
    @Volatile private var snapshot: Snapshot? = null
    @Volatile private var trouble: Pair<Long, PanelException>? = null
    @Volatile private var checked = 0L
    private val changes = java.util.concurrent.atomic.AtomicLong()
    val consoles = Consoles(http, ::panel, { snapshot = null })
    @Volatile private var opened: Pair<Connection, Panel>? = null

    // ---- Access

    private fun administrator(user: WebAccounts.User) = user.role == WebAccounts.Role.ADMIN
    fun member(user: WebAccounts.User) = administrator(user) || user.id in store.state.grants
    private fun requireMember(user: WebAccounts.User) {
        if (!member(user)) throw RestException(403, "Dein Konto ist noch nicht für Gameserver freigeschaltet. Bitte einen Administrator darum.")
    }
    /** Someone else's server answers like one that does not exist. */
    fun require(user: WebAccounts.User, uuid: String): Managed {
        requireMember(user)
        return store.state.servers.firstOrNull { it.uuid == uuid && (administrator(user) || it.owner == user.id) } ?: throw RestException(404, "Diesen Gameserver gibt es nicht.")
    }
    fun panel(): Panel {
        val connection = store.state.connection ?: throw PanelException(409, "Es ist noch kein Panel verbunden.")
        return opened?.takeIf { it.first == connection }?.second ?: Panel(connection.panelUrl, connection.applicationKey, connection.clientKey, http).also { opened = connection to it }
    }

    // ---- Reading

    /** What the panel lists for our user. Shared by all accounts, so that many open pages do not multiply the requests. */
    private fun snapshot(maximumAge: Long = SNAPSHOT_AGE): Snapshot {
        snapshot?.takeIf { now() - it.started < maximumAge }?.let { return it }
        return synchronized(fetching) {
            snapshot?.takeIf { now() - it.started < maximumAge } ?: run {
                // While the panel is away, everybody who waited here would otherwise wait for a timeout of their own.
                trouble?.takeIf { now() - it.first < maximumAge }?.let { throw it.second }
                val revision = changes.get(); val started = now()
                try { Snapshot(started, panel().servers().associateBy(ServerInfo::uuid)) } catch (e: PanelException) { trouble = now() to e; throw e }
                    .also { trouble = null; if (changes.get() == revision) snapshot = it }
            }
        }
    }
    private fun invalidate() { changes.incrementAndGet(); snapshot = null }
    /** Confirmed servers the panel no longer lists. A server confirmed after the list was fetched is simply newer. */
    private fun gone(server: Managed, live: Snapshot) = server.uuid != null && server.uuid !in live.servers && server.since < live.started

    fun overview(user: WebAccounts.User): Map<String, Any?> {
        val admin = administrator(user); val state = store.state
        if (!member(user)) return mapOf("access" to "none")
        val base = mapOf("access" to if (admin) "admin" else "member", "connected" to (state.connection != null), "user" to user.id)
        if (state.connection == null) return base + mapOf("servers" to emptyList<Any>(), "templates" to emptyList<Any>())
        settle()
        var problem: String? = null
        val live = try { snapshot().also(::remember) } catch (e: PanelException) { problem = e.message; Snapshot(0, emptyMap()) }
        val names = accounts().associate { it.id to it.username }
        val mine = store.state.servers.filter { admin || it.owner == user.id }
        val present = mine.filterNot { gone(it, live) }
        if (problem == null) measure(present.mapNotNull(Managed::uuid).filter { live.servers[it]?.status == null })
        val result = base + mapOf("problem" to problem, "servers" to present.map { describe(it, live, names, admin) },
            "templates" to store.state.templates.filter(Template::offered).map(::offer),
            "quota" to store.state.grants[user.id]?.takeUnless { admin }?.let { mapOf("maxServers" to it.maxServers, "maxMemory" to it.maxMemory) },
            "used" to store.state.servers.filter { it.owner == user.id && !gone(it, live) }.let { own -> mapOf("servers" to own.size, "memory" to own.sumOf { memory(it, live) }) })
        if (!admin) return result
        val known = store.state.servers.mapNotNull(Managed::uuid).toSet()
        return result + mapOf("accounts" to accounts().filter { it.status == WebAccounts.Status.ACTIVE }.map { mapOf("id" to it.id, "name" to it.username) },
            "unassigned" to live.servers.values.filter { it.uuid !in known }.map { mapOf("id" to it.uuid, "name" to it.name, "address" to it.address) },
            "gone" to mine.filter { gone(it, live) }.map { mapOf("key" to it.key, "name" to it.name, "owner" to (names[it.owner] ?: it.ownerName)) })
    }
    /** Keeps names and sizes changed in the panel, so that they are still right while it is away. */
    private fun remember(live: Snapshot) {
        fun current(server: Managed) = live.servers[server.uuid]?.let { if (it.name == server.name && it.memory == server.memory) server else server.copy(name = it.name, memory = it.memory) } ?: server
        if (store.state.servers.any { current(it) !== it }) store.update { state -> state.copy(servers = state.servers.map(::current)) }
    }
    private fun memory(server: Managed, live: Snapshot) = live.servers[server.uuid]?.memory ?: server.memory
    /** Null stands for what only the panel knows: while it is away or has not finished creating, nobody can say. */
    private fun describe(server: Managed, live: Snapshot, names: Map<String, String>, admin: Boolean): Map<String, Any?> {
        val info = live.servers[server.uuid]
        val watched = server.uuid?.let(consoles::live)
        val usage = watched?.second ?: server.uuid?.let { measured[it]?.usage }
        val owner = if (admin) mapOf("owner" to server.owner?.let { mapOf("id" to it, "name" to (names[it] ?: server.ownerName), "deleted" to (it !in names)) }) else emptyMap()
        return owner + mapOf("id" to server.uuid, "key" to server.key, "name" to (info?.name ?: server.name),
            "template" to store.state.templates.firstOrNull { it.id == server.template }?.name, "address" to info?.address,
            "memory" to memory(server, live), "cpu" to info?.cpu, "disk" to info?.disk, "backups" to info?.backups,
            "state" to when { server.uuid == null -> "creating"; info == null -> if (live.started == 0L) "unknown" else "creating"; info.status != null -> info.status; else -> watched?.first ?: usage?.state ?: "unknown" },
            "usage" to usage?.takeIf { info != null && info.status == null }, "deletable" to server.created)
    }
    private fun offer(template: Template) = mapOf("id" to template.id, "name" to template.name, "description" to template.description, "memory" to template.memory,
        "cpu" to template.cpu, "disk" to template.disk, "backups" to template.backups, "variables" to template.variables.filter(TemplateVariable::editable))

    /** The panel allows 240 requests a minute and caches this itself for 20 seconds, so a longer list is asked less often. */
    private fun measure(servers: List<String>) {
        val age = maxOf(15_000L, servers.size * 500L)
        val due = servers.filter { now() - (measured[it]?.at ?: 0) >= age && consoles.live(it) == null }
        val running = due.mapNotNull { uuid -> measuring.computeIfAbsent(uuid) { worker.submit {
            try { measured[uuid] = Measured(now(), try { panel().usage(uuid) } catch (_: PanelException) { null }) } finally { measuring.remove(uuid) }
        } } }
        // Only the very first look waits; afterwards the last known values are good enough until the next one.
        if (due.any { !measured.containsKey(it) }) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
            running.forEach { runCatching { it.get(maxOf(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS) } }
        }
    }

    // ---- Creating and removing

    fun create(user: WebAccounts.User, templateId: String, requested: String, values: Map<String, String>): Managed {
        requireMember(user)
        val connection = store.state.connection ?: throw PanelException(409, "Es ist noch kein Panel verbunden.")
        val template = store.state.templates.firstOrNull { it.id == templateId && it.offered } ?: throw RestException(404, "Diese Vorlage gibt es nicht mehr.")
        val name = name(requested)
        (values.keys - template.variables.filter(TemplateVariable::editable).map(TemplateVariable::key).toSet()).firstOrNull()?.let { throw RestException(400, "Die Einstellung $it ist in dieser Vorlage festgelegt.") }
        val environment = template.variables.associate { it.key to value(values[it.key] ?: it.value) }
        settle()
        val live = snapshot()
        val key = UUID.randomUUID().toString()
        creating += key
        try {
            store.update { state ->
                // Checked and reserved in one step: two requests at the same time must not both take the last place.
                if (!administrator(user)) {
                    val grant = state.grants[user.id] ?: throw RestException(403, "Dein Konto ist nicht mehr freigeschaltet.")
                    val own = state.servers.filter { it.owner == user.id && !gone(it, live) }
                    if (own.size >= grant.maxServers) throw RestException(409, "Dein Konto darf ${if (grant.maxServers == 1) "einen Server" else "${grant.maxServers} Server"} haben. Lösche zuerst einen anderen.")
                    val free = grant.maxMemory - own.sumOf { memory(it, live) }
                    if (template.memory > free) throw RestException(409, "Diese Vorlage braucht ${gigabytes(template.memory)} RAM, dir bleiben noch ${gigabytes(maxOf(0, free))}.")
                }
                state.copy(servers = state.servers + Managed(key, null, null, user.id, user.username, template.id, name, template.memory, true, 0))
            }
            return try {
                panel().create(key, name, connection.ownerId, template, environment, "Erstellt über Cerberus TS von ${user.username}").let { (id, uuid) -> confirm(key, id, uuid) }
            } catch (e: PanelException) {
                // The panel may have created it and only failed to say so. As long as that is open, the place stays taken.
                val found = if (e.refused) null else try { panel().find(key) } catch (_: PanelException) {
                    log.warning("Ob der Gameserver $key angelegt wurde, ist noch offen: ${e.message}")
                    throw PanelException(null, "${e.message} Ob der Server angelegt wurde, prüft das Framework weiter. Lade die Liste in ein paar Minuten neu.")
                }
                if (found == null) { store.update { state -> state.copy(servers = state.servers.filterNot { it.key == key }) }; throw e }
                confirm(key, found.first, found.second)
            }
        } finally { creating -= key; invalidate() }
    }
    private fun confirm(key: String, id: Int, uuid: String): Managed = store.update { state ->
        state.copy(servers = state.servers.map { if (it.key == key) it.copy(uuid = uuid, panelId = id, since = now()) else it })
    }.servers.first { it.key == key }
    /** Clears up servers whose creation ended without an answer. */
    private fun settle() {
        val open = store.state.servers.filter { it.uuid == null && it.key !in creating }
        if (open.isEmpty() || trouble != null || now() - checked < 20_000) return
        checked = now()
        open.forEach { server ->
            val found = try { panel().find(server.key) } catch (_: PanelException) { return }
            if (found != null) confirm(server.key, found.first, found.second)
            else store.update { state -> state.copy(servers = state.servers.filterNot { it.key == server.key }) }
            invalidate()
        }
    }
    fun delete(user: WebAccounts.User, uuid: String, expectedName: String): String {
        val server = require(user, uuid)
        if (!server.created) throw RestException(409, "Diesen Server hat nicht das Framework angelegt. Löschen lässt er sich nur im Panel.")
        val name = snapshot().servers[uuid]?.name ?: server.name
        if (expectedName != name) throw RestException(400, "Der eingegebene Name stimmt nicht mit „$name“ überein.")
        try { panel().delete(server.panelId!!, uuid, server.key, store.state.connection!!.ownerId) } finally { invalidate() }
        consoles.close(uuid); measured.remove(uuid)
        store.update { state -> state.copy(servers = state.servers.filterNot { it.key == server.key }) }
        return name
    }
    /** Hands a server to an account; one the panel lists for our user without an entry here is taken over. */
    fun assign(uuid: String, accountId: String?): Pair<String, String?> {
        val account = accountId?.let { id -> accounts().firstOrNull { it.id == id } ?: throw RestException(404, "Dieses Web-Konto gibt es nicht mehr.") }
        val info = snapshot().servers[uuid] ?: throw RestException(404, "Diesen Gameserver gibt es nicht.")
        store.update { state ->
            if (state.servers.any { it.uuid == uuid }) state.copy(servers = state.servers.map { if (it.uuid == uuid) it.copy(owner = account?.id, ownerName = account?.username) else it })
            else state.copy(servers = state.servers + Managed(UUID.randomUUID().toString(), uuid, info.panelId, account?.id, account?.username, null, info.name, info.memory, false, now()))
        }
        return info.name to account?.username
    }
    /** Forgets a server that no longer exists in the panel. */
    fun forget(key: String) {
        val live = snapshot(0)
        store.update { state ->
            val server = state.servers.firstOrNull { it.key == key } ?: throw RestException(404, "Diesen Eintrag gibt es nicht mehr.")
            if (!gone(server, live)) throw RestException(409, "Dieser Server besteht im Panel noch.")
            state.copy(servers = state.servers.filterNot { it.key == key })
        }
    }

    // ---- Operating

    fun power(uuid: String, signal: String) {
        if (signal !in setOf("start", "stop", "restart", "kill")) throw RestException(400, "Unbekannte Aktion.")
        // Watching shows the change at once; the panel would repeat the old state for up to 20 seconds.
        consoles.watch(uuid)
        panel().power(uuid, signal)
        measured.remove(uuid)
    }
    fun command(uuid: String, command: String) {
        if (command.isBlank() || command.length > 1000 || command.any(Char::isISOControl)) throw RestException(400, "Ein Befehl hat eine Zeile und höchstens 1000 Zeichen.")
        panel().command(uuid, command)
    }
    fun acceptEula(uuid: String) {
        if (snapshot().servers[uuid]?.eula != true) throw RestException(409, "Dieser Server braucht keine Zustimmung zur Minecraft-EULA.")
        consoles.watch(uuid)
        panel().write(uuid, "/eula.txt", "eula=true\n".toByteArray())
        consoles.eulaAccepted(uuid)
        panel().power(uuid, "restart")
    }
    fun settings(user: WebAccounts.User, server: Managed): Map<String, Any?> {
        val uuid = server.uuid!!; val (variables, images) = panel().startup(uuid)
        val template = store.state.templates.firstOrNull { it.id == server.template }
        val open = template?.variables?.filter(TemplateVariable::editable)?.map(TemplateVariable::key)?.toSet()
        // Owners get what their template leaves open; administrators everything the egg allows.
        val shown = if (administrator(user)) variables else variables.filter { it.editable && (open == null || it.key in open) }
        return mapOf("name" to (snapshot().servers[uuid]?.name ?: server.name), "image" to panel().currentImage(uuid), "images" to images, "variables" to shown)
    }
    fun change(user: WebAccounts.User, server: Managed, requested: String?, image: String?, values: Map<String, String>): Map<String, Any?> {
        val uuid = server.uuid!!; val before = settings(user, server)
        val name = requested?.let(::name)
        @Suppress("UNCHECKED_CAST") val editable = (before["variables"] as List<TemplateVariable>).filter(TemplateVariable::editable).associateBy(TemplateVariable::key)
        (values.keys - editable.keys).firstOrNull()?.let { throw RestException(400, "Die Einstellung $it lässt sich hier nicht ändern.") }
        try {
            if (name != null && name != before["name"]) panel().rename(uuid, name)
            if (image != null && image != before["image"]) panel().image(uuid, image)
            values.forEach { (key, value) -> if (value(value) != editable.getValue(key).value) try { panel().variable(uuid, key, value) }
                catch (e: PanelException) { throw PanelException(e.status, "${editable.getValue(key).name}: ${e.message}") } }
        } finally { invalidate() }
        return settings(user, server)
    }
    /** After a failed installation the panel locks its owner out, so the attempt is repeated with the other key. */
    fun reinstall(uuid: String) {
        val info = snapshot(0).servers[uuid]
        try { if (info?.status in setOf("install_failed", "reinstall_failed")) panel().reinstall(info!!.panelId) else panel().reinstall(uuid) }
        finally { invalidate(); consoles.close(uuid) }
    }
    fun restore(uuid: String, backup: String, truncate: Boolean) { try { panel().restore(uuid, backup, truncate) } finally { invalidate() } }
    fun title(server: Managed) = snapshot?.servers?.get(server.uuid)?.name ?: server.name

    // ---- Administration

    fun administration(): Map<String, Any?> {
        val state = store.state; val known = accounts()
        return mapOf("connection" to state.connection?.let { mapOf("panelUrl" to it.panelUrl, "owner" to it.ownerName) },
            "templates" to state.templates.map { template -> mapOf("template" to template, "servers" to state.servers.count { it.template == template.id }) },
            "accounts" to known.filter { it.role != WebAccounts.Role.ADMIN }.map { account -> mapOf("id" to account.id, "name" to account.username, "role" to account.role, "status" to account.status,
                "grant" to state.grants[account.id], "servers" to state.servers.count { it.owner == account.id }) })
    }
    fun connect(url: String, applicationKey: String?, clientKey: String?): Connection {
        val previous = store.state.connection
        val origin = try { Panel.origin(url) } catch (e: IllegalArgumentException) { throw RestException(400, e.message!!) }
        // A stored key stays with the address it was entered for. Otherwise changing the address would send it somewhere else.
        val stored = previous?.takeIf { it.panelUrl == origin }
        val application = key(applicationKey, "papp_") ?: stored?.applicationKey ?: throw RestException(400, "Application-Schlüssel eingeben.")
        val client = key(clientKey, "pacc_") ?: stored?.clientKey ?: throw RestException(400, "Client-Schlüssel eingeben.")
        val (id, name) = Panel(origin, application, client, http).verify()
        val connection = Connection(origin, application, client, id, name)
        store.update { it.copy(connection = connection) }
        consoles.closeAll(); measured.clear(); trouble = null; invalidate()
        return connection
    }
    private fun key(value: String?, prefix: String): String? {
        val key = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
        if (key.length > 200 || !key.all { it.isLetterOrDigit() && it.code < 128 || it == '_' }) throw RestException(400, "Das ist kein Schlüssel aus dem Panel.")
        if (!key.startsWith(prefix)) throw RestException(400, if (prefix == "papp_") "Ein Application-Schlüssel beginnt mit papp_. Du findest ihn im Adminbereich unter API Keys." else "Ein Client-Schlüssel beginnt mit pacc_. Erstelle ihn im Profil des eigenen Panel-Benutzers unter API Keys.")
        return key
    }
    fun save(template: Template): Template {
        val problem = with(template) { when {
            name.isBlank() || name.length > 60 || name.any(Char::isISOControl) -> "Name: 1 bis 60 Zeichen."
            description.length > 300 -> "Beschreibung: höchstens 300 Zeichen."
            memory !in 128..1_048_576 -> "RAM: mindestens 128 MB."
            cpu !in 10..12_800 -> "CPU: mindestens 10 %. 100 % entsprechen einem Kern."
            disk !in 256..10_485_760 -> "Speicherplatz: mindestens 256 MB."
            backups !in 0..50 -> "Backups: 0 bis 50."
            image.isBlank() || image.length > 255 -> "Docker-Image auswählen."
            ports.isEmpty() || ports.size > 20 || ports.any { !validPorts(it) } -> "Ports: einzelne Ports oder Bereiche bis 1000 Ports, zum Beispiel 25565-25600."
            tags.size > 20 || tags.any { it.isBlank() || it.length > 60 } -> "Node-Tags: höchstens 20 mit je 60 Zeichen."
            variables.map(TemplateVariable::key).distinct().size != variables.size || variables.size > 200 -> "Jede Einstellung darf nur einmal vorkommen."
            else -> null
        } }
        if (problem != null) throw RestException(400, problem)
        // The egg decides what exists and what owners may change, not the browser.
        val egg = panel().egg(template.egg)
        @Suppress("UNCHECKED_CAST") val known = (egg["variables"] as List<Map<String, Any?>>)
        val chosen = template.variables.associateBy(TemplateVariable::key)
        @Suppress("UNCHECKED_CAST") val images = (egg["images"] as List<Map<String, String>>).map { it["image"] }
        if (template.image !in images) throw RestException(400, "Dieses Docker-Image bietet das Egg nicht an.")
        val complete = template.copy(name = template.name.trim(), eggName = egg["name"].toString(), variables = known.map { variable ->
            val own = chosen[variable["key"]]
            @Suppress("UNCHECKED_CAST") TemplateVariable(variable["key"].toString(), variable["name"].toString(), variable["description"].toString(), variable["rules"] as List<String>,
                value(own?.value ?: variable["value"].toString()), own?.editable == true && variable["editable"] == true)
        })
        complete.variables.firstOrNull { "required" in it.rules && it.value.isBlank() && !it.editable }
            ?.let { throw RestException(400, "„${it.name}“ braucht einen Wert, sonst lässt sich aus der Vorlage kein Server erstellen.") }
        store.update { state ->
            if (state.templates.any { it.id != complete.id && it.name.equals(complete.name, true) }) throw RestException(409, "Eine Vorlage mit diesem Namen gibt es schon.")
            if (state.templates.none { it.id == complete.id }) { if (state.templates.size >= 100) throw RestException(409, "Mehr als 100 Vorlagen sind nicht möglich."); state.copy(templates = state.templates + complete) }
            else state.copy(templates = state.templates.map { if (it.id == complete.id) complete else it })
        }
        return complete
    }
    fun template(id: String) = store.state.templates.firstOrNull { it.id == id } ?: throw RestException(404, "Diese Vorlage gibt es nicht mehr.")
    fun removeTemplate(id: String): String {
        val template = template(id)
        store.update { state ->
            val used = state.servers.count { it.template == id }
            if (used > 0) throw RestException(409, "${if (used == 1) "Ein Server nutzt" else "$used Server nutzen"} diese Vorlage noch. Biete sie stattdessen nicht mehr an.")
            state.copy(templates = state.templates.filterNot { it.id == id })
        }
        return template.name
    }
    /** @return name of the account */
    fun grant(accountId: String, grant: Grant?): String {
        val account = accounts().firstOrNull { it.id == accountId } ?: throw RestException(404, "Dieses Web-Konto gibt es nicht mehr.")
        if (account.role == WebAccounts.Role.ADMIN) throw RestException(409, "Administratoren dürfen ohnehin alles.")
        if (grant != null && (grant.maxServers !in 0..100 || grant.maxMemory !in 0..1_048_576)) throw RestException(400, "Server: 0 bis 100. RAM: 0 bis 1024 GB.")
        store.update { it.copy(grants = if (grant == null) it.grants - accountId else it.grants + (accountId to grant)) }
        return account.username
    }
    override fun close() { consoles.close(); worker.shutdownNow() }

    companion object {
        private const val SNAPSHOT_AGE = 5_000L
        private fun now() = System.currentTimeMillis()
        fun gigabytes(megabytes: Int) = java.text.DecimalFormat("0.##", java.text.DecimalFormatSymbols(java.util.Locale.GERMANY)).format(megabytes / 1024.0) + " GB"
        private fun name(value: String): String {
            val name = value.trim()
            if (name.isEmpty() || name.length > 60 || name.any(Char::isISOControl)) throw RestException(400, "Name: 1 bis 60 Zeichen.")
            return name
        }
        private fun value(value: String): String {
            if (value.length > 2000 || value.any(Char::isISOControl)) throw RestException(400, "Eine Einstellung hat eine Zeile und höchstens 2000 Zeichen.")
            return value
        }
        private fun validPorts(value: String): Boolean {
            val (first, last) = Regex("(\\d{1,5})(?:-(\\d{1,5}))?").matchEntire(value)?.destructured?.let { (a, b) -> a.toInt() to (b.ifEmpty { a }).toInt() } ?: return false
            return first in 1024..65535 && last in first..65535 && last - first < 1000
        }
    }
}
