package labs.cerberus.ts.pelican

import labs.cerberus.ts.plugin.JavaPlugin
import labs.cerberus.ts.web.WebAccounts
import labs.cerberus.ts.web.WebPage
import java.net.http.HttpClient
import java.time.Duration

/** Game servers for web accounts. The panel stays behind the framework: browsers never learn its address or its keys. */
class PelicanPlugin : JavaPlugin() {
    override fun onEnable() {
        if (!server.web.isAvailable) { logger.warning("Gameserver brauchen das Webinterface (web.enabled=true)."); return }
        // Redirects are refused, because following one would send a panel key to another address.
        val http = own(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build().let { client -> object : AutoCloseable {
            val client = client
            override fun close() = client.shutdownNow()
        } }).client
        val servers = own(GameServers(Store(dataFolder.toPath().resolve("servers.json")), server.web::accounts, http, logger))
        val api = GameServerApi(servers)
        server.web.registerController(api)
        api.streams(server.web)
        val assets = listOf("index.js", "dom.js", "server.js", "files.js", "backups.js", "admin.js", "style.css")
        server.web.registerPage(WebPage("servers", "Gameserver", "Eigene Gameserver erstellen, starten und verwalten.", "index.js", "style.css", 40),
            assets.associateWith { "web/$it" }) { user -> user.role == WebAccounts.Role.GAMESERVER || servers.member(user) }
    }
}
