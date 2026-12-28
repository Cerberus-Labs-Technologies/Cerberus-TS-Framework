package labs.cerberus.ts

import labs.cerberus.ts.event.EventBus
import labs.cerberus.ts.query.*
import labs.cerberus.ts.teamspeak.TeamSpeakServer
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

class QueryHomeTest {
    private class Connection : QueryConnection {
        override var supportsNotifications=true
        override var isOpen=true
        var location=9;var default=7;var ownId=99;var failMove=false;var failCreate=false
        val commands=CopyOnWriteArrayList<QueryCommand>()
        var before:(QueryCommand)->Unit={}
        val listeners=CopyOnWriteArrayList<(QueryNotification)->Unit>()
        override fun execute(command: QueryCommand): QueryResponse {
            before(command);commands+=command
            val rows=when(command.name) {
                "version" -> listOf(mapOf("version" to "6.0"))
                "whoami" -> listOf(mapOf("client_id" to "$ownId","client_channel_id" to "$location","virtualserver_id" to "1"))
                "channellist" -> listOf(mapOf("cid" to "$default","channel_flag_default" to "1"))
                "channelcreate" -> { location=10;if(failCreate)throw QueryException(QueryError(2568,"denied"));listOf(mapOf("cid" to "10")) }
                "clientmove" -> {
                    if(failMove)throw QueryException(QueryError(2568,"denied"))
                    assertEquals("$ownId",command.parameters["clid"])
                    location=command.parameters.getValue("cid").toInt();emptyList()
                }
                else -> emptyList()
            }
            return QueryResponse(rows,QueryError(0,"ok"))
        }
        fun moved(channel:Int){location=channel;listeners.forEach { it(QueryNotification("notifyclientmoved",listOf(mapOf("clid" to "$ownId","ctid" to "$channel","reasonid" to "0")))) }}
        override fun onNotification(listener:(QueryNotification)->Unit):AutoCloseable {listeners+=listener;return AutoCloseable { listeners-=listener }}
        override fun onDisconnect(listener:(Throwable?)->Unit)=AutoCloseable {}
        override fun close(){isOpen=false}
    }
    private fun fixture(action:(TeamSpeakServer,Connection)->Unit) {
        val c=Connection()
        TeamSpeakServer(ConnectionConfig(password="test"),EventBus()) { c }.use { server -> server.connect();action(server,c) }
    }
    @Test fun `connect and channel creation return only own query to the actual default`()=fixture { server,c ->
        assertEquals(7,c.location);c.commands.clear()
        assertEquals("10",server.execute(command("channelcreate","channel_name" to "Room")).single()["cid"])
        assertEquals(7,c.location)
        assertEquals(listOf("channelcreate","whoami","channellist","clientmove"),c.commands.map { it.name })
        assertEquals(setOf("flags"),c.commands.first { it.name=="channellist" }.options)
    }
    @Test fun `own move notification triggers maintenance and new default is discovered`()=fixture { server,c ->
        c.default=42;c.moved(10);server.maintainQueryChannel();assertEquals(42,c.location)
        c.commands.clear();server.maintainQueryChannel();assertTrue(c.commands.isEmpty())
    }
    @Test fun `restore failure keeps creation ID original exception and retries`()=fixture { server,c ->
        c.failMove=true
        assertEquals("10",server.execute(command("channelcreate","channel_name" to "Room")).single()["cid"])
        assertNotNull(server.queryHomeError)
        c.failCreate=true;assertFailsWith<QueryException> { server.execute(command("channelcreate","channel_name" to "Room")) }
        val before=c.commands.size;server.maintainQueryChannel();assertEquals(before,c.commands.size)
        c.failMove=false;assertTrue(server.returnQueryToDefaultChannel());assertEquals(7,c.location);assertNull(server.queryHomeError)
    }
    @Test fun `HTTP sessions are unaffected`() {
        val c=Connection().also { it.supportsNotifications=false }
        TeamSpeakServer(ConnectionConfig(password="test"),EventBus()) { c }.use { server ->
            server.connect();c.commands.clear();server.execute(command("channelcreate","channel_name" to "Room"))
            assertEquals(listOf("channelcreate"),c.commands.map { it.name });assertFalse(server.returnQueryToDefaultChannel())
        }
    }
    /** The connection orders commands itself; a lock around it would make chat commands wait for plugin queries. */
    @Test fun `only commands that depend on the own channel wait for the way home`()=fixture { server,c ->
        val home=java.util.concurrent.CountDownLatch(1);val reached=java.util.concurrent.CountDownLatch(1)
        val threads=java.util.concurrent.Executors.newCachedThreadPool()
        try {
            c.commands.clear();c.before={ if(it.name=="whoami"){reached.countDown();home.await()} }
            val creation=threads.submit { server.execute(command("channelcreate","channel_name" to "Room")) }
            assertTrue(reached.await(2,java.util.concurrent.TimeUnit.SECONDS))
            val message=threads.submit { server.channelMessage("Hello") }
            threads.submit { server.execute(command("clientinfo","clid" to 5)) }.get(2,java.util.concurrent.TimeUnit.SECONDS)
            Thread.sleep(50);assertFalse(message.isDone)
            home.countDown();creation.get(2,java.util.concurrent.TimeUnit.SECONDS);message.get(2,java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(listOf("channelcreate","clientinfo","whoami","channellist","clientmove","sendtextmessage"),c.commands.map { it.name })
        } finally { home.countDown();threads.shutdownNow() }
    }
}
