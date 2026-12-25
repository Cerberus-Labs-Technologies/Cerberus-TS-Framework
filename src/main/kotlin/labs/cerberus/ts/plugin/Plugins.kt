package labs.cerberus.ts.plugin

import labs.cerberus.ts.command.CommandContext
import labs.cerberus.ts.command.CommandService
import labs.cerberus.ts.command.CommandSpec
import labs.cerberus.ts.command.CriterionMatcher
import labs.cerberus.ts.command.ValueMatcher
import labs.cerberus.ts.event.EventBus
import labs.cerberus.ts.service.*
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Properties
import java.util.jar.JarFile
import java.io.InputStream
import java.io.FilterInputStream

interface CerberusPlugin {
    fun onLoad(context: PluginContext) {}
    fun onEnable() {}
    fun onDisable() {}
}

class ResourceScope : AutoCloseable {
    private val resources = mutableListOf<AutoCloseable>()
    private var closed = false
    @Synchronized fun <T : AutoCloseable> own(resource: T): T {
        if (closed) { resource.close(); error("Plugin scope is closed") }
        resources += resource
        return resource
    }
    @Synchronized override fun close() {
        if (closed) return
        closed = true
        var failure: Exception? = null
        resources.asReversed().forEach {
            try { it.close() } catch (e: Exception) { if (failure == null) failure = e else failure.addSuppressed(e) }
        }
        resources.clear()
        failure?.let { throw it }
    }
}

class PluginContext internal constructor(val id: String, val services: Services, val dataDirectory: Path,
    private val scope: ResourceScope, val description: PluginDescriptor,
    internal val manager: PluginManager, private val resources: (String) -> InputStream?) {
    fun getResource(path: String): InputStream? {
        require(path.isNotBlank() && !path.startsWith('/') && '\\' !in path && path.split('/').none { it == ".." || it == "." })
        return resources(path)
    }
    fun <T : AutoCloseable> own(resource: T) = scope.own(resource)
    fun inject(target: Any) = services.inject(target, InjectionContext(id, ::getResource))
    fun listen(listener: Any): AutoCloseable {
        inject(listener)
        return own(services.get<EventBus>().register(listener))
    }
    inline fun <reified T : Any> service(): T = services.get()
    fun <T : Any> on(type: Class<T>, order: Int = 0, action: (T) -> Unit) =
        own(services.get<EventBus>().subscribe(type, order, listener = action))
    inline fun <reified T : Any> on(order: Int = 0, noinline action: (T) -> Unit) = on(T::class.java, order, action)
    fun command(name: String, description: String = "", permission: String? = null, action: (CommandContext) -> Unit) =
        own(services.get<CommandService>().register(name, description, permission) {
            if (manager.isEnabled(id)) action(it) else it.reply("Plugin is not enabled.")
        })
    fun command(spec: CommandSpec) = own(services.get<CommandService>().registerCommand(spec, available = { manager.isEnabled(id) }))
    fun <T : Any> matcher(type: Class<T>, matcher: ValueMatcher<T>) = own(services.get<CommandService>().matchers.register(type, matcher))
    fun <T : Any> matcher(matcher: CriterionMatcher<T>): AutoCloseable {
        inject(matcher)
        return own(services.get<CommandService>().matchers.registerMatcher(matcher))
    }
    fun task(delay: Duration = Duration.ZERO, interval: Duration? = null, action: () -> Unit) =
        own(services.get<TaskService>().schedule(delay, interval, action))
    fun task(task: Task): TaskHandle = own(services.get<TaskService>().scheduleTask(task))
    fun route(method: String, path: String, action: (RestRequest) -> RestResponse) =
        own(services.get<RestService>().route(method, path, action))
    fun controller(controller: Any): AutoCloseable {
        inject(controller)
        return own(services.get<RestService>().registerController(controller))
    }
    fun <T : Any> provide(type: Class<T>, instance: T) = own(services.register(type, instance))
}

data class PluginStatus(val id: String, val name: String, val version: String, val description: String,
    val authors: List<String>, val filename: String, val enabled: Boolean, val loaded: Boolean,
    val state: String, val dependencies: List<String>, val requiredBy: List<String>, val bundled: Boolean,
    val restartRequired: Boolean, val error: String?)

/** Serializes lifecycle changes; every activation receives a fresh instance and resource scope. */
class PluginManager(private val services: Services, private val dataDirectory: Path) : AutoCloseable {
    private data class Loaded(val descriptor: PluginDescriptor, val plugin: CerberusPlugin, val scope: ResourceScope,
        @Volatile var enabled: Boolean = false)
    private data class Installed(val descriptor: PluginDescriptor, val source: Path, val bundled: Boolean,
        var loader: URLClassLoader? = null, var snapshot: Path? = null, var error: String? = null,
        var restartRequired: Boolean = false)
    private val loaded = java.util.concurrent.CopyOnWriteArrayList<Loaded>()
    private val installed = linkedMapOf<String, Installed>()
    private val disabled = mutableSetOf<String>()
    private val deletedBundled = mutableSetOf<String>()
    private val mapper = com.fasterxml.jackson.module.kotlin.jacksonObjectMapper()
    private val stateFile = dataDirectory.resolve(".manager-state.json")
    private val runtimeDirectory = Files.createTempDirectory("cerberus-plugins-")
    private var classLoader: URLClassLoader? = null
    private var pluginDirectory: Path? = null
    private var started = false
    private var ready = false
    private var closed = false
    fun descriptions(): List<PluginDescriptor> = loaded.map { it.descriptor }
    internal fun isEnabled(id: String): Boolean = loaded.firstOrNull { it.descriptor.id == id }?.enabled == true
    internal fun persistenceClassLoader(): ClassLoader = classLoader ?: CerberusPlugin::class.java.classLoader
    /** Scan bytecode first, loading only mapped types without running their static initializers. */
    internal fun persistenceClasses(): Set<Class<*>> {
        val loader = classLoader ?: return emptySet()
        if (loader.urLs.isEmpty()) return emptySet()
        return io.github.classgraph.ClassGraph().enableClasspathEntries(*loader.urLs)
            .enableClassInfo().enableAnnotationInfo().scan().use { scan ->
                mappedAnnotations.flatMap { scan.getClassesWithAnnotation(it).map { info -> Class.forName(info.name, false, loader) } }.toSet()
            }
    }
    @Synchronized fun inventory(): List<PluginStatus> = installed.values.map { entry ->
        val descriptor = entry.descriptor
        val runtime = loaded.firstOrNull { it.descriptor.id == descriptor.id }
        PluginStatus(descriptor.id, descriptor.name, descriptor.version, descriptor.description, descriptor.authors,
            entry.source.fileName.toString(), runtime?.enabled == true, runtime != null,
            when { entry.restartRequired -> "RESTART_REQUIRED"; entry.error != null -> "ERROR"; runtime?.enabled == true -> "ENABLED"
                runtime != null -> "LOADED"; descriptor.id in disabled -> "DISABLED"; else -> "INSTALLED" },
            descriptor.dependencies.sorted(), dependents(descriptor.id).map { it.descriptor.id }.sorted(), entry.bundled,
            entry.restartRequired, entry.error)
    }.sortedBy { it.id }
    private fun dependents(id: String) = installed.values.filter { id in it.descriptor.dependencies }
    private fun entry(id: String): Installed = installed[id.lowercase(java.util.Locale.ROOT)]
        ?: throw NoSuchElementException("Dieses Plugin ist nicht installiert.")
    private fun available() { check(started && ready && !closed) { "Die Plugin-Verwaltung ist noch nicht bereit oder wird beendet." } }
    private fun regular(path: Path) = Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)
    private fun descriptor(path: Path, upload: Boolean = false): PluginDescriptor {
        require(regular(path)) { "Plugin-JAR muss eine reguläre Datei sein." }
        JarFile(path.toFile()).use { jar ->
            val yaml = jar.getJarEntry("plugin.yml")
            val legacy = jar.getJarEntry("META-INF/cerberus.properties")
            require(yaml == null || legacy == null) { "Use plugin.yml or META-INF/cerberus.properties, not both: ${path.fileName}" }
            val metadata = yaml ?: legacy ?: throw IllegalArgumentException("Missing plugin.yml: ${path.fileName}")
            val bytes = jar.getInputStream(metadata).use { it.readNBytes(65537) }
            require(bytes.size <= 65536) { "Plugin-Metadaten sind zu groß." }
            val description = if (yaml != null) PluginDescriptor.readYaml(bytes.inputStream()) else {
                val properties = Properties(); bytes.inputStream().use(properties::load); PluginDescriptor.read(properties)
            }
            if (upload) {
                require(description.id.length <= 100 && jar.getJarEntry(description.main.replace('.', '/') + ".class") != null) { "Hauptklasse fehlt im Plugin-JAR." }
                var total = 0L; var count = 0
                jar.entries().asSequence().forEach { item ->
                    require(++count <= 20000 && item.size >= 0) { "Ungültiges Plugin-Archiv." }
                    total += item.size
                    require(total <= 256L * 1024 * 1024) { "Entpacktes Plugin-Archiv ist zu groß." }
                }
            }
            return description
        }
    }
    private fun readState() {
        if (!Files.exists(stateFile, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
        require(regular(stateFile) && Files.size(stateFile) <= 262144) { "Ungültiger Plugin-Verwaltungsstatus." }
        val root = mapper.readTree(Files.readAllBytes(stateFile))
        for ((name, target) in listOf("disabled" to disabled, "deletedBundled" to deletedBundled)) {
            val values = root.path(name)
            require(values.isMissingNode || values.isArray) { "Ungültiger Plugin-Verwaltungsstatus." }
            values.forEach { require(it.isTextual && it.asText().matches(Regex("[a-z][a-z0-9_.-]*"))) }
            target += values.map { it.asText() }
        }
    }
    private fun saveState() {
        Files.createDirectories(dataDirectory)
        require(!Files.isSymbolicLink(stateFile)) { "Plugin-Verwaltungsstatus darf kein symbolischer Link sein." }
        val temporary = Files.createTempFile(dataDirectory, ".manager-", ".tmp")
        try {
            mapper.writeValue(temporary.toFile(), mapOf("disabled" to disabled.sorted(), "deletedBundled" to deletedBundled.sorted()))
            try { Files.move(temporary, stateFile, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
            catch (_: java.nio.file.AtomicMoveNotSupportedException) { Files.move(temporary, stateFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
        } finally { Files.deleteIfExists(temporary) }
    }
    private fun persisted(change: () -> Unit) {
        val oldDisabled = disabled.toSet(); val oldDeleted = deletedBundled.toSet()
        try { change(); saveState() } catch (error: Exception) {
            disabled.clear(); disabled += oldDisabled; deletedBundled.clear(); deletedBundled += oldDeleted; throw error
        }
    }
    @Synchronized fun load(directory: Path) {
        check(!started && !closed); started = true
        Files.createDirectories(directory); pluginDirectory = directory.toRealPath()
        readState()
        val jars = Files.list(pluginDirectory).use { stream -> stream.filter { it.fileName.toString().endsWith(".jar") }.sorted().toList() }
        val entries = jars.map { path ->
            val d = descriptor(path)
            Installed(d, path, path.fileName.toString() == "cerberus-bundled-${d.id}.jar")
        }.filterNot { item ->
            if (item.bundled && item.descriptor.id in deletedBundled) { Files.delete(item.source); true } else false
        }
        require(entries.map { it.descriptor.id }.distinct().size == entries.size) { "Duplicate plugin ID" }
        // Missing dependencies may have been uploaded separately. Keep these plugins visible but inactive.
        val known = entries.map { it.descriptor.id }.toSet()
        val ordered = dependencyOrder(entries.map { it.descriptor.copy(dependencies = it.descriptor.dependencies.intersect(known)) })
        entries.forEach { installed[it.descriptor.id] = it; it.snapshot = Files.copy(it.source, runtimeDirectory.resolve(it.source.fileName)) }
        val loader = URLClassLoader(entries.map { it.snapshot!!.toUri().toURL() }.toTypedArray(), CerberusPlugin::class.java.classLoader)
        classLoader = loader; entries.forEach { it.loader = loader }
        try {
            ordered.forEach { d ->
                val item = installed.getValue(d.id)
                if (d.id !in disabled && item.descriptor.dependencies.all { dep -> loaded.any { it.descriptor.id == dep } }) instantiate(item)
            }
        } catch (error: Throwable) {
            try { close() } catch (cleanup: Exception) { error.addSuppressed(cleanup) }; throw error
        }
    }
    private fun instantiate(item: Installed): Loaded {
        val descriptor = item.descriptor
        val plugin = Class.forName(descriptor.main, true, item.loader!!).asSubclass(CerberusPlugin::class.java).getDeclaredConstructor().newInstance()
        val scope = ResourceScope(); val entry = Loaded(descriptor, plugin, scope); loaded += entry
        val path = dataDirectory.resolve(descriptor.id); Files.createDirectories(path)
        val context = PluginContext(descriptor.id, services, path, scope, descriptor, this) { name ->
            val jar = JarFile(item.snapshot!!.toFile()); val resource = jar.getJarEntry(name)
            if (resource == null) { jar.close(); null } else object : FilterInputStream(jar.getInputStream(resource)) {
                override fun close() { try { super.close() } finally { jar.close() } }
            }
        }
        context.inject(plugin); plugin.onLoad(context)
        scope.own(services.get<EventBus>().register(plugin, includeEventHandlers = false))
        return entry
    }
    private fun activate(entry: Loaded) {
        entry.enabled = true; (entry.plugin as? JavaPlugin)?.updateEnabled(true); entry.plugin.onEnable()
    }
    @Synchronized fun enable() {
        check(!closed)
        try { loaded.forEach { if (!it.enabled) activate(it) }; ready = true }
        catch (error: Throwable) { try { close() } catch (cleanup: Exception) { error.addSuppressed(cleanup) }; throw error }
    }
    @Synchronized fun enable(id: String): PluginStatus {
        available(); val item = entry(id)
        if (isEnabled(item.descriptor.id)) return inventory().first { it.id == item.descriptor.id }
        check(!item.restartRequired) { "Dieses Plugin benötigt einen Bot-Neustart, bevor es geladen werden kann." }
        val missing = item.descriptor.dependencies.filterNot(::isEnabled)
        check(missing.isEmpty()) { "Zuerst benötigte Plugins aktivieren: ${missing.sorted().joinToString(", ")}" }
        try {
            if (item.loader == null) {
                val parents = (item.descriptor.dependencies + item.descriptor.softDependencies).mapNotNull { installed[it]?.loader }.distinct()
                item.snapshot = Files.copy(item.source, runtimeDirectory.resolve(java.util.UUID.randomUUID().toString() + ".jar"))
                item.loader = object : URLClassLoader(arrayOf(item.snapshot!!.toUri().toURL()), CerberusPlugin::class.java.classLoader) {
                    override fun findClass(name: String): Class<*> = try { super.findClass(name) } catch (original: ClassNotFoundException) {
                        parents.forEach { try { return it.loadClass(name) } catch (_: ClassNotFoundException) {} }; throw original
                    }
                }
            }
            val runtime = loaded.firstOrNull { it.descriptor.id == item.descriptor.id } ?: instantiate(item)
            activate(runtime); persisted { disabled -= item.descriptor.id }; item.error = null
        } catch (error: Throwable) {
            loaded.firstOrNull { it.descriptor.id == item.descriptor.id }?.let { runtime ->
                try { deactivate(runtime) } catch (_: Throwable) { item.restartRequired = true }
            }
            item.error = "Plugin konnte nicht aktiviert werden. Plugin-Version und Serverprotokoll prüfen."
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "Plugin ${item.descriptor.id} activation failed: ${error.javaClass.simpleName}", error)
            throw IllegalStateException(item.error)
        }
        return inventory().first { it.id == item.descriptor.id }
    }
    private fun deactivate(entry: Loaded) {
        entry.enabled = false; (entry.plugin as? JavaPlugin)?.updateEnabled(false)
        var failure: Throwable? = null
        try { entry.plugin.onDisable() } catch (error: Throwable) { failure = error }
        try { entry.scope.close() } catch (error: Throwable) { if (failure == null) failure = error else failure.addSuppressed(error) }
        loaded.remove(entry); failure?.let { throw it }
    }
    @Synchronized fun disable(id: String): PluginStatus {
        available(); val item = entry(id)
        val required = dependents(item.descriptor.id).filter { child -> loaded.any { it.descriptor.id == child.descriptor.id } }
        check(required.isEmpty()) { "Zuerst abhängige Plugins deaktivieren: ${required.joinToString { it.descriptor.name }}" }
        persisted { disabled += item.descriptor.id }
        loaded.firstOrNull { it.descriptor.id == item.descriptor.id }?.let { runtime ->
            try { deactivate(runtime) } catch (_: Throwable) {
                item.restartRequired = true; item.error = "Plugin-Aufräumen fehlgeschlagen. Vor erneutem Aktivieren den Bot neu starten."
                throw IllegalStateException(item.error)
            }
        }
        return inventory().first { it.id == item.descriptor.id }
    }
    @Synchronized fun install(filename: String, bytes: ByteArray): PluginStatus {
        available()
        require(filename.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,119}\\.jar")) && !filename.startsWith("cerberus-bundled-")) { "Ungültiger oder reservierter JAR-Dateiname." }
        require(bytes.isNotEmpty() && bytes.size <= MAX_UPLOAD_BYTES) { "Plugin-JAR: maximal 32 MiB." }
        val destination = pluginDirectory!!.resolve(filename)
        check(!Files.exists(destination, java.nio.file.LinkOption.NOFOLLOW_LINKS)) { "Diese JAR-Datei existiert bereits. Vorher das alte Plugin löschen." }
        val staging = Files.createTempDirectory(pluginDirectory, ".upload-")
        val temporary = staging.resolve("plugin.jar")
        try {
            Files.write(temporary, bytes)
            val descriptor = try { descriptor(temporary, upload = true) } catch (_: Exception) { throw IllegalArgumentException("Ungültiges Plugin-JAR. plugin.yml, API-Version und Hauptklasse prüfen.") }
            check(descriptor.id !in installed) { "Ein Plugin mit dieser ID ist bereits installiert: ${descriptor.id}" }
            val prospective = installed.values.map { it.descriptor } + descriptor
            val known = prospective.map { it.id }.toSet()
            dependencyOrder(prospective.map { it.copy(dependencies = it.dependencies.intersect(known)) })
            val needsRestart = services.find(DatabaseService::class.java)?.unitIds()?.isNotEmpty() == true &&
                io.github.classgraph.ClassGraph().enableClasspathEntries(temporary.toUri().toURL()).enableClassInfo().enableAnnotationInfo().scan().use { scan ->
                    mappedAnnotations.any { scan.getClassesWithAnnotation(it).isNotEmpty() }
                }
            // Persist inactive intent before publishing the JAR: a crash between these writes
            // must never activate an upload that was meant to remain installed only.
            persisted { disabled += descriptor.id }
            Files.move(temporary, destination)
            installed[descriptor.id] = Installed(descriptor, destination, false, restartRequired = needsRestart)
            return inventory().first { it.id == descriptor.id }
        } finally { Files.deleteIfExists(temporary); Files.deleteIfExists(staging) }
    }
    @Synchronized fun delete(id: String) {
        available(); val item = entry(id)
        val required = dependents(item.descriptor.id)
        check(required.isEmpty()) { "Zuerst abhängige Plugins entfernen: ${required.joinToString { it.descriptor.name }}" }
        disable(id)
        if (item.bundled) persisted { deletedBundled += item.descriptor.id }
        check(regular(item.source)) { "Plugin-Datei wurde außerhalb der Verwaltung geändert. Bot neu starten." }
        Files.delete(item.source); installed.remove(item.descriptor.id)
        if (item.loader !== classLoader) { item.loader?.close(); item.snapshot?.let(Files::deleteIfExists) }
        // Retain disabled/deleted markers: bundled sync and operator restores must not silently reactivate code.
    }
    fun descriptors(): List<PluginDescriptor> = descriptions()
    fun getPlugin(name: String): CerberusPlugin? = loaded.find { it.descriptor.id == name.lowercase(java.util.Locale.ROOT) }?.plugin
    @Synchronized override fun close() {
        if (closed) return
        closed = true; ready = false
        var failure: Throwable? = null
        fun cleanup(action: () -> Unit) { try { action() } catch (error: Throwable) { if (failure == null) failure = error else failure.addSuppressed(error) } }
        loaded.reversed().forEach { entry -> cleanup { deactivate(entry) } }
        installed.values.mapNotNull { it.loader }.distinct().filter { it !== classLoader }.forEach { loader -> cleanup { loader.close() } }
        cleanup { classLoader?.close() }; classLoader = null; installed.clear()
        cleanup { Files.walk(runtimeDirectory).use { paths -> paths.sorted(java.util.Comparator.reverseOrder()).forEach(Files::deleteIfExists) } }
        failure?.let { throw it }
    }

    companion object {
        const val MAX_UPLOAD_BYTES = 32 * 1024 * 1024
        private val mappedAnnotations = setOf("jakarta.persistence.Entity", "jakarta.persistence.Embeddable", "jakarta.persistence.MappedSuperclass", "jakarta.persistence.Converter")
        fun dependencyOrder(descriptors: List<PluginDescriptor>): List<PluginDescriptor> {
            val byId = descriptors.associateBy { it.id }
            require(byId.size == descriptors.size) { "Duplicate plugin ID" }
            val parents = byId.mapValues { (_, value) -> value.dependencies.toMutableSet() }
            fun reaches(from: String, target: String, seen: Set<String> = emptySet()): Boolean =
                from == target || (from !in seen && parents[from].orEmpty().any { reaches(it, target, seen + from) })
            // Validate mandatory dependencies before optional ordering can influence traversal.
            byId.forEach { (id, descriptor) ->
                descriptor.dependencies.forEach { dependency ->
                    require(dependency in byId) { "Missing plugin dependency: $dependency" }
                    require(!reaches(dependency, id)) { "Circular plugin dependency: $id" }
                }
            }
            fun optional(child: String, parent: String) {
                if (child in byId && parent in byId && !reaches(parent, child)) parents.getValue(child).add(parent)
            }
            byId.keys.sorted().forEach { id ->
                byId.getValue(id).softDependencies.sorted().forEach { optional(id, it) }
                byId.getValue(id).loadBefore.sorted().forEach { optional(it, id) }
            }
            val result = mutableListOf<PluginDescriptor>()
            val visiting = mutableSetOf<String>()
            val visited = mutableSetOf<String>()
            fun visit(id: String) {
                if (id in visited) return
                require(visiting.add(id)) { "Circular plugin dependency: $id" }
                val descriptor = byId[id] ?: error("Missing plugin dependency: $id")
                parents.getValue(id).sorted().forEach(::visit)
                visiting.remove(id); visited.add(id); result += descriptor
            }
            byId.keys.sorted().forEach(::visit)
            return result
        }
    }
}
