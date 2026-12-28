package labs.cerberus.ts.service

import java.nio.file.Path

data class PermissionGroup(val id: String, val permissions: Map<String, Int>, val parents: Set<String>, val serverGroup: Int?)
data class PermissionSubject(val id: String, val permissions: Map<String, Int>, val groups: Set<String>)

/** [entry] decided; [groups] leads to it, starting with a group the person belongs to. Empty for an entry of their own. */
internal data class PermissionDecision(val value: Int, val entry: String, val groups: List<String>)

/** Framework permissions are independent of TeamSpeak's own permission engine. */
class PermissionService(path: Path) {
    private data class Subject(val permissions: MutableMap<String, Int> = linkedMapOf(),
        val parents: MutableSet<String> = linkedSetOf(), var serverGroup: Int? = null)
    private val store = JsonStore(path)
    private val users = linkedMapOf<String, Subject>()
    private val groups = linkedMapOf<String, Subject>()

    init {
        val root = store.read()
        fun load(key: String, target: MutableMap<String, Subject>) {
            root.path(key).properties().forEach { (id, value) ->
                target[id] = Subject(value.path("permissions").properties().associate { it.key to it.value.intValue() }.toMutableMap(),
                    value.path("parents").map { it.asText() }.toMutableSet(), value.get("serverGroup")?.takeUnless { it.isNull }?.intValue())
            }
        }
        load("users", users); load("groups", groups)
        (users.values + groups.values).forEach { subject -> require(subject.parents.all(groups::containsKey)) { "Missing permission group" } }
        groups.keys.forEach { validateGraph(it, emptySet()) }
    }

    @Synchronized fun createGroup(id: String) {
        require(validGroupName(id)) { "Invalid group name" }
        require(groups.keys.none { it.equals(id, ignoreCase = true) }) { "Group already exists" }
        groups[id] = Subject(); save()
    }

    @Synchronized fun grantUser(uniqueId: String, permission: String, value: Int) {
        validatePermission(permission)
        users.getOrPut(uniqueId) { Subject() }.permissions[permission] = value; save()
    }
    @Synchronized fun grantGroup(id: String, permission: String, value: Int) {
        validatePermission(permission)
        groups.getValue(id).permissions[permission] = value; save()
    }
    @Synchronized fun addMember(uniqueId: String, group: String) {
        require(group in groups)
        users.getOrPut(uniqueId) { Subject() }.parents.add(group); save()
    }
    @Synchronized fun removeMember(uniqueId: String, group: String) {
        users[uniqueId]?.parents?.remove(group); save()
    }
    @Synchronized fun inherit(group: String, parent: String) {
        require(parent in groups)
        val subject = groups.getValue(group)
        if (!subject.parents.add(parent)) return
        try { validateGraph(group, emptySet()) }
        catch (e: Exception) { subject.parents.remove(parent); throw e }
        save()
    }
    @Synchronized fun removeInheritance(group: String, parent: String) {
        if (groups.getValue(group).parents.remove(parent)) save()
    }
    /** Members and inheriting groups lose what they had through this group. */
    @Synchronized fun deleteGroup(id: String) {
        require(id in groups) { "Unknown group" }
        groups.remove(id)
        (users.values + groups.values).forEach { it.parents.remove(id) }
        save()
    }
    @Synchronized fun linkServerGroup(group: String, serverGroup: Int?) {
        require(serverGroup == null || serverGroup > 0)
        groups.getValue(group).serverGroup = serverGroup; save()
    }
    @Synchronized fun removeUserPermission(uniqueId: String, permission: String) {
        users[uniqueId]?.permissions?.remove(permission); save()
    }
    @Synchronized fun removeGroupPermission(group: String, permission: String) {
        groups.getValue(group).permissions.remove(permission); save()
    }
    @Synchronized fun findGroup(id: String): PermissionGroup? = groups[id]?.let {
        PermissionGroup(id, java.util.Map.copyOf(it.permissions), java.util.Set.copyOf(it.parents), it.serverGroup)
    }
    @Synchronized fun findSubject(id: String): PermissionSubject? = users[id]?.let {
        PermissionSubject(id, java.util.Map.copyOf(it.permissions), java.util.Set.copyOf(it.parents))
    }
    @Synchronized fun subjects(): List<PermissionSubject> = users.keys.mapNotNull(::findSubject)
    @Synchronized fun groups(): List<PermissionGroup> = groups.keys.mapNotNull(::findGroup)

    @Synchronized fun value(uniqueId: String, permission: String, serverGroups: Set<Int> = emptySet()): Int? =
        decide(uniqueId, permission, serverGroups)?.value
    @Synchronized internal fun decide(uniqueId: String, permission: String, serverGroups: Set<Int> = emptySet()): PermissionDecision? {
        validatePermission(permission)
        match(users[uniqueId]?.permissions.orEmpty(), permission)?.let { (entry, value) -> return PermissionDecision(value, entry, emptyList()) }
        return strongest(memberships(uniqueId, serverGroups).mapNotNull { groupDecision(it, permission, emptyList()) })
    }
    @Synchronized internal fun memberships(uniqueId: String, serverGroups: Set<Int>): Set<String> =
        users[uniqueId]?.parents.orEmpty() + groups.filterValues { it.serverGroup in serverGroups }.keys
    fun allows(uniqueId: String, permission: String, serverGroups: Set<Int> = emptySet(), minimum: Int = 1): Boolean =
        (value(uniqueId, permission, serverGroups) ?: 0) >= minimum

    private fun groupDecision(id: String, permission: String, seen: List<String>): PermissionDecision? {
        check(id !in seen) { "Circular permission inheritance" }
        val subject = groups.getValue(id); val way = seen + id
        match(subject.permissions, permission)?.let { (entry, value) -> return PermissionDecision(value, entry, way) }
        return strongest(subject.parents.mapNotNull { groupDecision(it, permission, way) })
    }
    /** Among groups one denial outweighs every grant. */
    private fun strongest(decisions: List<PermissionDecision>) = decisions.filter { it.value <= 0 }.minByOrNull { it.value } ?: decisions.maxByOrNull { it.value }
    private fun match(values: Map<String, Int>, permission: String): Pair<String, Int>? {
        fun entry(name: String) = values[name]?.let { name to it }
        entry(permission)?.let { return it }
        var prefix = permission
        while ('.' in prefix) {
            prefix = prefix.substringBeforeLast('.')
            entry("$prefix.*")?.let { return it }
        }
        return entry("*")
    }
    private fun validateGraph(id: String, seen: Set<String>) {
        require(id !in seen) { "Circular permission inheritance" }
        groups.getValue(id).parents.forEach { validateGraph(it, seen + id) }
    }
    private fun validatePermission(permission: String) {
        require(validPermission(permission)) { "Invalid permission" }
    }
    private fun save() {
        fun serialize(values: Map<String, Subject>) = values.mapValues { (_, subject) ->
            mapOf("permissions" to subject.permissions, "parents" to subject.parents, "serverGroup" to subject.serverGroup)
        }
        store.write(mapOf("users" to serialize(users), "groups" to serialize(groups)))
    }
    internal companion object {
        private val groupName = Regex("[\\p{L}\\p{N}](?:[\\p{L}\\p{N} _.-]{0,38}[\\p{L}\\p{N}_.-])?")
        private val permissionName = Regex("(?:[a-zA-Z0-9_-]+:)?(?:[a-zA-Z0-9_-]+\\.)*(?:[a-zA-Z0-9_-]+|\\*)")
        fun validGroupName(value: String) = value.matches(groupName)
        fun validPermission(value: String) = value.matches(permissionName)
    }
}
