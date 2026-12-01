package labs.cerberus.ts.voice

import java.util.concurrent.ConcurrentHashMap

/** Data visible to this ordinary voice client; missing privileges are reported in warnings. */
data class VoiceServerStructure(
    val server: Map<String, String>, val channels: List<Map<String, String>>,
    val serverGroups: List<Map<String, String>>, val channelGroups: List<Map<String, String>>,
    val groupPermissions: List<VoiceGroupPermissions>, val warnings: List<String>
)
data class VoiceGroupPermissions(val kind: String, val id: Int, val permissions: List<Map<String, String>>)

/** Observes the full-client bootstrap and notifications before TS3J dispatches them asynchronously. */
internal class ClientStructureReader {
    private val channels = ConcurrentHashMap<Int, Map<String, String>>()
    @Volatile private var server: Map<String, String> = emptyMap()
    private val lock = Any()
    private var expected = emptySet<String>()
    private var received = mutableListOf<Map<String, String>>()
    fun observe(name: String, values: Map<String, String>) {
        // TS3J represents a valueless wire field as null despite its Java generic signature.
        val row = values.mapValues { it.value.orEmpty() }
        if (name == "initserver") server = row.filterKeys { it in setOf("virtualserver_name", "virtualserver_platform", "virtualserver_version", "virtualserver_unique_identifier") }.toMap()
        if (name == "channellist") row["cid"]?.toIntOrNull()?.let { channels[it] = row.toMap() }
        synchronized(lock) { if (name in expected) received.add(row.toMap()) }
    }
    @Synchronized fun capture(execute: (String, Map<String, String>) -> List<Map<String, String>>): VoiceServerStructure {
        val warnings = mutableListOf<String>()
        fun read(name: String, parameters: Map<String, String> = emptyMap(), notifications: Set<String> = setOf("notify$name")): List<Map<String, String>> {
            synchronized(lock) { expected = notifications; received = mutableListOf() }
            return try {
                val inline = execute(name, parameters).map { row -> row.mapValues { it.value.orEmpty() } }
                synchronized(lock) {
                    (inline + received).distinct().filter { row ->
                        // Unsolicited edits can arrive during an inspection; keep only the requested object.
                        parameters.all { (key, value) -> row[key] == null || row[key] == value }
                    }
                }
            } catch (failure: Exception) {
                if (failure is InterruptedException || Thread.currentThread().isInterrupted) throw InterruptedException()
                // No raw exception messages: they may contain connection or command credentials.
                val reason = if (failure is com.github.manevolent.ts3j.command.CommandException) "TS ${failure.errorId}" else failure.javaClass.simpleName
                warnings += "$name${parameters.values.singleOrNull()?.let { " ($it)" }.orEmpty()} nicht lesbar ($reason)."
                emptyList()
            } finally { synchronized(lock) { expected = emptySet(); received.clear() } }
        }
        // The channel tree arrives on connect, even on servers that reject the Query-style channellist command.
        check(channels.isNotEmpty()) { "Der Client hat keine Channel-Liste empfangen." }
        check(channels.size <= 512) { "Maximal 512 Channels pro Vorlage." }
        val copiedChannels = channels.toSortedMap().map { (id, initial) ->
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val info = read("channelinfo", mapOf("cid" to "$id"), setOf("notifychannelinfo")).firstOrNull().orEmpty()
            val description = read("channelgetdescription", mapOf("cid" to "$id"), setOf("notifychanneldescriptionchanged")).firstOrNull()
            Thread.sleep(80) // Stay below ordinary full-client flood limits.
            (initial + info + description.orEmpty()).filterKeys { it in CHANNEL_FIELDS }.toMap()
        }
        val groups = listOf("server" to "sgid", "channel" to "cgid").associate { (kind, _) ->
            kind to read("${kind}grouplist").filter { it["type"] == "1" }.also { check(it.size <= 128) { "Maximal 128 Gruppen je Typ." } }
        }
        val permissionNames = read("permissionlist").mapNotNull { row ->
            val id = row["permid"] ?: return@mapNotNull null
            val name = row["permname"] ?: row["permsid"] ?: return@mapNotNull null
            id to name
        }.toMap()
        val permissions = groups.flatMap { (kind, values) -> values.mapNotNull { group ->
            val key = if (kind == "server") "sgid" else "cgid"
            val id = group[key]?.toIntOrNull() ?: return@mapNotNull null
            val raw = read("${kind}grouppermlist", mapOf(key to "$id"))
            val mapped = raw.mapNotNull { permission ->
                val name = permission["permsid"] ?: permissionNames[permission["permid"]]
                if (name == null) null else (permission.filterKeys { it in setOf("permvalue", "permnegated", "permskip") } + ("permsid" to name))
            }
            if (raw.size != mapped.size) warnings += "${kind}-Gruppe $id: Rechte ohne lesbaren Namen wurden ausgelassen."
            Thread.sleep(100)
            VoiceGroupPermissions(kind, id, mapped)
        } }
        fun visible(kind: String) = groups.getValue(kind).map { row -> row.filterKeys { it in setOf("sgid", "cgid", "name", "type", "sortid", "namemode", "savedb") } }
        return VoiceServerStructure(server.toMap(), copiedChannels, visible("server"), visible("channel"), permissions, warnings.distinct())
    }
    companion object {
        private val CHANNEL_FIELDS = setOf("cid", "pid", "cpid", "channel_order", "channel_name", "channel_topic", "channel_description",
            "channel_codec", "channel_codec_quality", "channel_flag_default", "channel_flag_password", "channel_flag_permanent", "channel_flag_semi_permanent",
            "channel_maxclients", "channel_maxfamilyclients", "channel_flag_maxclients_unlimited", "channel_flag_maxfamilyclients_unlimited", "channel_flag_maxfamilyclients_inherited",
            "channel_needed_talk_power", "channel_name_phonetic", "channel_codec_is_unencrypted")
    }
}
