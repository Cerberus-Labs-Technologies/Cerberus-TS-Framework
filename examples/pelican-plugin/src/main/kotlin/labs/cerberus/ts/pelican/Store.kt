package labs.cerberus.ts.pelican

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.*
import java.nio.file.attribute.PosixFilePermissions

/** [ownerId] is the panel user without administrator rights that owns every server of this plugin. */
internal data class Connection(val panelUrl: String, val applicationKey: String, val clientKey: String, val ownerId: Int, val ownerName: String) {
    override fun toString() = "Connection(ownerId=$ownerId)"
}
/** What one web account may use in total. Memory is in MiB everywhere. */
internal data class Grant(val maxServers: Int, val maxMemory: Int)
internal data class TemplateVariable(val key: String, val name: String, val description: String, val rules: List<String>, val value: String, val editable: Boolean)
internal data class Template(val id: String, val name: String, val description: String, val egg: Int, val eggName: String, val image: String,
    val memory: Int, val cpu: Int, val disk: Int, val backups: Int, val ports: List<String>, val tags: List<String>, val offered: Boolean,
    val variables: List<TemplateVariable>)
/**
 * A server this plugin is responsible for. [key] is its `external_id` in the panel, [uuid] stays null until the panel has
 * confirmed it, and [created] is false for servers an administrator handed over. [since] is when [uuid] became known.
 */
internal data class Managed(val key: String, val uuid: String?, val panelId: Int?, val owner: String?, val ownerName: String?, val template: String?,
    val name: String, val memory: Int, val created: Boolean, val since: Long)
internal data class State(val version: Int = 1, val connection: Connection? = null, val templates: List<Template> = emptyList(),
    val grants: Map<String, Grant> = emptyMap(), val servers: List<Managed> = emptyList())

/** One private file, because it holds the panel keys. A change is on disk before anyone sees it. */
internal class Store(private val file: Path) {
    private val mapper = jacksonObjectMapper()
    @Volatile var state: State = if (Files.exists(file)) {
        check(Files.size(file) <= 8 * 1024 * 1024) { "Die Gameserver-Datei ist zu groß." }
        mapper.readValue(file.toFile(), State::class.java).also {
            check(it.version == 1) { "Unbekannte Version der Gameserver-Datei: ${it.version}" }
            check(it.servers.map(Managed::key).distinct().size == it.servers.size) { "Doppelte Einträge in der Gameserver-Datei." }
        }
    } else State()
        private set

    @Synchronized fun update(change: (State) -> State): State {
        val next = change(state)
        if (next == state) return next
        Files.createDirectories(file.parent)
        val temporary = Files.createTempFile(file.parent, ".servers-", ".tmp")
        try {
            if (Files.getFileStore(temporary).supportsFileAttributeView("posix"))
                Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"))
            mapper.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), next)
            try { Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING) }
            catch (_: AtomicMoveNotSupportedException) { Files.move(temporary, file, REPLACE_EXISTING) }
            state = next
        } finally { Files.deleteIfExists(temporary) }
        return next
    }
}
