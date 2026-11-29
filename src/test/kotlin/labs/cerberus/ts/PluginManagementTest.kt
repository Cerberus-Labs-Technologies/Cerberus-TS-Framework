package labs.cerberus.ts

import labs.cerberus.ts.command.CommandService
import labs.cerberus.ts.event.EventBus
import labs.cerberus.ts.plugin.*
import labs.cerberus.ts.query.ConnectionConfig
import labs.cerberus.ts.service.*
import labs.cerberus.ts.teamspeak.TeamSpeakServer
import labs.cerberus.ts.web.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.*
import java.nio.file.*
import java.time.Duration
import java.util.jar.*
import javax.tools.ToolProvider
import kotlin.test.*

/** Compiles an actual third-party JAR; lifecycle tests do not load fixture classes from the parent. */
object ManagedPluginJarFixture {
    @JvmStatic fun main(args: Array<String>) {
        val root = Path.of(args.single())
        create(root.resolve("v1")); create(root.resolve("v2"), version="2"); create(root.resolve("broken"), name="broken", fail=true)
    }
    @JvmStatic @JvmOverloads fun create(directory: Path, name: String = "pluginqa", version: String = "1", dependency: String? = null, fail: Boolean = false, padding: Int = 0, entity: Boolean = false): Path {
        Files.createDirectories(directory)
        val source = directory.resolve("Managed.java")
        Files.writeString(source, """
            package fixture;
            import labs.cerberus.ts.plugin.*;
            import labs.cerberus.ts.service.*;
            import labs.cerberus.ts.web.*;
            import java.time.Duration;
            import java.util.Map;
            import kotlin.Unit;
            public class Managed extends JavaPlugin {
                ${if (entity) "@jakarta.persistence.Entity public static class Record { @jakarta.persistence.Id public int id; public Record() {} }" else ""}
                private final String version = "$version";
                private String key() {return "cerberus.test.managed."+getDescription().getId();}
                public void onLoad() {
                    System.setProperty(key()+".loaded",version);
                    getContext().command("probe_"+getDescription().getId(), "", null, ctx -> {ctx.reply(version); return Unit.INSTANCE;});
                }
                public void onEnable() {
                    getContext().on(String.class,0,event->{System.setProperty(key()+".event",event);return Unit.INSTANCE;});
                    getContext().route("GET","/api/plugins/"+getDescription().getId()+"/probe",req->new RestResponse(200,Map.of("version",version),Map.of(),"application/json"));
                    getContext().task(Duration.ofMillis(10),Duration.ofMillis(20),()->{System.setProperty(key()+".tick",Long.toString(System.nanoTime()));return Unit.INSTANCE;});
                    if(getServer().getWeb().isAvailable())getServer().getWeb().registerPage(new WebPage("probe","Plugin-Test","", "index.js",null,90),Map.of("index.js","web/index.js"));
                    if($fail)throw new IllegalStateException("SECRET_PLUGIN_FAILURE");
                }
                public void onDisable() {System.setProperty(key()+".disabled",version);}
            }
        """.trimIndent())
        val classes = Files.createDirectories(directory.resolve("classes"))
        val classpath = listOf(JavaPlugin::class.java, Function1::class.java, jakarta.persistence.Entity::class.java).map { Path.of(it.protectionDomain.codeSource.location.toURI()).toString() }.distinct().joinToString(java.io.File.pathSeparator)
        val diagnostics = java.io.StringWriter(); val compiler = checkNotNull(ToolProvider.getSystemJavaCompiler())
        compiler.getStandardFileManager(null, null, null).use { files ->
            check(compiler.getTask(diagnostics, files, null, listOf("-proc:none", "-classpath", classpath, "-d", classes.toString()), null, files.getJavaFileObjects(source.toFile())).call()) { diagnostics.toString() }
        }
        val path = directory.resolve("$name.jar")
        JarOutputStream(Files.newOutputStream(path)).use { out ->
            fun entry(name: String, bytes: ByteArray) { out.putNextEntry(JarEntry(name)); out.write(bytes); out.closeEntry() }
            entry("plugin.yml", "name: $name\nversion: '$version'\nmain: fixture.Managed\n${dependency?.let { "depend: [$it]\n" } ?: ""}".toByteArray())
            entry("web/index.js", "export function mount(root){root.textContent='Plugin direkt geladen';return()=>{}}".toByteArray())
            Files.walk(classes).use { files -> files.filter(Files::isRegularFile).forEach { entry(classes.relativize(it).toString().replace('\\','/'), Files.readAllBytes(it)) } }
            if (padding > 0) entry("padding.bin", ByteArray(padding).also { java.util.Random(5).nextBytes(it) })
        }
        return path
    }
}

class PluginManagementTest {
    @TempDir lateinit var directory: Path
    private fun jar(name: String = "pluginqa", version: String = "1", dependency: String? = null, fail: Boolean = false, padding: Int = 0, entity: Boolean = false) =
        Files.readAllBytes(ManagedPluginJarFixture.create(directory.resolve("source-$name-$version"), name, version, dependency, fail, padding, entity))
    private fun fixture(data: Path = directory.resolve("data"), jars: Path = directory.resolve("plugins"), database: DatabaseService? = null, action: (PluginManager, CommandService, EventBus, RestService, WebInterfaceService) -> Unit) {
        val events = EventBus(); val services = Services()
        database?.let { services.register(DatabaseService::class.java,it) }
        TeamSpeakServer(ConnectionConfig(password = "fixture"), events).use { server ->
            val commands = CommandService(server, PermissionService(directory.resolve("permissions.json")))
            TaskService().use { tasks -> RestService(TokenService(directory.resolve("tokens.json"))).use { rest ->
                WebInterfaceService(rest, emptyMap()).use { web ->
                    services.register(EventBus::class.java, events); services.register(CommandService::class.java, commands)
                    services.register(TaskService::class.java, tasks); services.register(RestService::class.java, rest); services.register(WebInterfaceService::class.java, web)
                    PluginManager(services, data).use { manager -> manager.load(jars); manager.enable(); action(manager, commands, events, rest, web) }
                }
            } }
        }
    }
    private fun invoke(commands: CommandService, input: String) = mutableListOf<String>().also { commands.console(input, it::add) }
    @Test fun `hot activation cleanup fresh instance and class replacement preserve configuration and unrelated plugins`() {
        val bytes = jar(); val replacement = jar(version = "2"); val other = jar("other")
        fixture { manager, commands, events, rest, web ->
            manager.install("pluginqa.jar", bytes); manager.install("other.jar", other); manager.enable("other")
            assertNull(manager.getPlugin("pluginqa")); assertTrue(invoke(commands,"probe_pluginqa").single().startsWith("Unknown command"))
            manager.enable("pluginqa"); val first = manager.getPlugin("pluginqa")!!
            assertEquals(listOf("1"), invoke(commands,"probe_pluginqa")); assertEquals(2, web.pages().size)
            events.publish("before"); assertEquals("before",System.getProperty("cerberus.test.managed.pluginqa.event"))
            val configuration = directory.resolve("data/pluginqa/config.yml"); Files.writeString(configuration,"operator: retained\n")
            manager.disable("pluginqa"); assertFalse((first as JavaPlugin).isEnabled); assertNull(manager.getPlugin("pluginqa"))
            events.publish("after"); assertEquals("before",System.getProperty("cerberus.test.managed.pluginqa.event")); assertEquals(listOf("other"),web.pages().map { it.plugin })
            Thread.sleep(80); val tick=System.getProperty("cerberus.test.managed.pluginqa.tick"); Thread.sleep(80); assertEquals(tick,System.getProperty("cerberus.test.managed.pluginqa.tick"))
            rest.route("GET","/api/plugins/pluginqa/probe") { RestResponse() }.close()
            manager.enable("pluginqa"); assertNotSame(first,manager.getPlugin("pluginqa")); assertEquals(listOf("1"),invoke(commands,"probe_pluginqa"))
            manager.delete("pluginqa"); assertEquals("operator: retained\n",Files.readString(configuration)); assertFalse(Files.exists(directory.resolve("plugins/pluginqa.jar")))
            manager.install("pluginqa.jar",replacement); manager.enable("pluginqa"); assertEquals(listOf("2"),invoke(commands,"probe_pluginqa")); assertTrue(manager.isEnabled("other"))
        }
    }
    @Test fun `disabled and deleted bundled plugins stay disabled or absent after panel refresh and restart`() {
        val bytes=jar(); val jars=Files.createDirectories(directory.resolve("plugins")); val path=jars.resolve("cerberus-bundled-pluginqa.jar")
        Files.write(path,bytes)
        fixture { manager, _, _, _, _ -> manager.disable("pluginqa") }
        fixture { manager, _, _, _, _ -> assertFalse(manager.inventory().single().enabled); assertNull(manager.getPlugin("pluginqa")); manager.enable("pluginqa"); manager.delete("pluginqa") }
        Files.write(path,bytes) // Pelican copies selected bundled JARs again before bot startup.
        fixture { manager, _, _, _, _ -> assertTrue(manager.inventory().isEmpty()); assertFalse(Files.exists(path)) }
    }
    @Test fun `dependency guards and failed activation leave other plugins and routes usable`() {
        val base=jar("base"); val child=jar("child",dependency="base"); val broken=jar("broken",fail=true)
        fixture { manager,commands,_,rest,web ->
            manager.install("child.jar",child); assertFailsWith<IllegalStateException>{manager.enable("child")}
            manager.install("base.jar",base); manager.enable("base"); manager.enable("child")
            assertFailsWith<IllegalStateException>{manager.disable("base")}; assertFailsWith<IllegalStateException>{manager.delete("base")}
            manager.disable("child"); manager.disable("base"); assertFailsWith<IllegalStateException>{manager.delete("base")}
            manager.delete("child"); manager.enable("base")
            manager.install("broken.jar",broken)
            val error=assertFailsWith<IllegalStateException>{manager.enable("broken")}; assertFalse(error.message.orEmpty().contains("SECRET"))
            assertEquals(listOf("1"),invoke(commands,"probe_base")); assertEquals(listOf("base"),web.pages().map { it.plugin })
            assertTrue(invoke(commands,"probe_broken").single().startsWith("Unknown command"))
            rest.route("GET","/api/plugins/broken/probe") { RestResponse() }.close()
        }
    }
    @Test fun `new ORM mappings are staged without initializing plugin code until database bootstrap can register them`() {
        val bytes=jar(entity=true)
        val config=Files.createDirectories(directory.resolve("database"))
        Files.writeString(config.resolve("default.yml"),"jdbcUrl: 'jdbc:h2:mem:${java.util.UUID.randomUUID()}'\n")
        DatabaseService().use { database ->
            database.load(config)
            fixture(database=database) { manager,_,_,_,_ ->
                val status=manager.install("pluginqa.jar",bytes)
                assertTrue(status.restartRequired)
                assertFailsWith<IllegalStateException>{manager.enable("pluginqa")}
                assertNull(manager.getPlugin("pluginqa"))
            }
        }
        fixture { manager,_,_,_,_ ->
            assertFalse(manager.inventory().single().restartRequired)
            assertEquals(setOf("fixture.Managed${'$'}Record"),manager.persistenceClasses().map { it.name }.toSet())
        }
    }
    @Test fun `HTTP management authenticates writes uploads beyond normal body limit and rejects unsafe archives without replacement`() {
        val bytes=jar(padding=1100000)
        val tokens=TokenService(directory.resolve("api-tokens.json")); val read=tokens.generate(setOf("GET /api/web/*")); val admin=tokens.generate(setOf("GET /api/web/*","POST /api/web/*","DELETE /api/web/*"))
        fixture { manager,_,_,_,_ -> RestService(tokens).use { api -> WebPluginApi(manager,api).use {
            api.route("POST","/api/web/ordinary") { RestResponse() }; api.start(InetSocketAddress("127.0.0.1",0))
            HttpClient.newHttpClient().use { client ->
                fun request(method: String,path: String,body: ByteArray=byteArrayOf(),token: String?=admin): HttpResponse<String> = client.send(HttpRequest.newBuilder(URI("http://127.0.0.1:${api.port}/api/web/$path"))
                    .apply { if(token!=null)header("Authorization","Bearer $token") }.header("Content-Type","application/java-archive")
                    .method(method,HttpRequest.BodyPublishers.ofByteArray(body)).build(),HttpResponse.BodyHandlers.ofString())
                for ((method,path) in listOf("POST" to "plugins/upload?filename=pluginqa.jar","POST" to "plugins/pluginqa/enable","POST" to "plugins/pluginqa/disable","DELETE" to "plugins/pluginqa")) {
                    assertEquals(401,request(method,path,byteArrayOf(1),read).statusCode()); assertEquals(401,request(method,path,byteArrayOf(1),null).statusCode())
                }
                assertTrue(manager.inventory().isEmpty())
                assertEquals(413,request("POST","ordinary",bytes).statusCode())
                assertEquals(400,request("POST","plugins/upload?filename=..%2Fevil.jar",bytes).statusCode())
                assertEquals(400,request("POST","plugins/upload?filename=invalid.jar","not a jar".toByteArray()).statusCode())
                assertEquals(201,request("POST","plugins/upload?filename=pluginqa.jar",bytes).statusCode())
                assertEquals(409,request("POST","plugins/upload?filename=second.jar",bytes).statusCode())
                assertEquals(409,request("POST","plugins/upload?filename=pluginqa.jar",bytes).statusCode())
                assertEquals(200,request("POST","plugins/pluginqa/enable").statusCode()); assertTrue(manager.isEnabled("pluginqa"))
                assertEquals(200,request("POST","plugins/pluginqa/disable").statusCode()); assertFalse(manager.isEnabled("pluginqa"))
                assertEquals(200,request("DELETE","plugins/pluginqa").statusCode()); assertTrue(manager.inventory().isEmpty())
                assertEquals(404,request("POST","plugins/absent/enable").statusCode())
                assertEquals(413,request("POST","plugins/upload?filename=large.jar",ByteArray(PluginManager.MAX_UPLOAD_BYTES+1)).statusCode())
                assertTrue(Files.list(directory.resolve("plugins")).use { it.toList().isEmpty() })
            }
        } } }
    }
}
