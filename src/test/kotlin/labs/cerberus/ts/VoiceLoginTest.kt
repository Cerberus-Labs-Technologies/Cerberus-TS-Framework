package labs.cerberus.ts

import com.github.manevolent.ts3j.audio.Microphone
import com.github.manevolent.ts3j.event.TS3Listener
import com.github.manevolent.ts3j.protocol.socket.client.LocalTeamspeakClientSocket
import labs.cerberus.ts.voice.Ts3jVoiceProvider
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.TimeoutException
import kotlin.test.*

class VoiceLoginTest {
    @TempDir lateinit var directory: Path
    private class Client(val fail: Exception? = null, val cleanup: Exception? = null, val refusal: Throwable? = null) : LocalTeamspeakClientSocket() {
        var receivedPassword: String? = null
        var connected = false
        var closed = false
        override fun addListener(listener: TS3Listener) {}
        override fun setMicrophone(microphone: Microphone?) {}
        override fun isConnected() = connected
        override fun connect(address: InetSocketAddress, password: String?, timeout: Long) {
            receivedPassword = password; connected = true
            refusal?.let { exceptionHandler.accept(it) }
            fail?.let { throw it }
        }
        override fun disconnect(reason: String?) { connected = false; cleanup?.let { throw it } }
        override fun close() { closed = true; connected = false }
    }
    @Test fun `provider encodes plain server passwords once for clientinit without modifying their contents`() {
        for ((plain, encoded) in listOf(
            "password" to "W6ph5Mm5Pz8GgiULbPgzG37mj9g=",
            "päss wörd!\\" to "GFSkxQpDQ9CR5pqyarbhcV+khfM="
        )) {
            val socket = Client()
            Ts3jVoiceProvider { socket }.connect("127.0.0.1", 9987, directory.resolve("identity.ini").toString(), "Login Test", plain).use {
                assertEquals(encoded, socket.receivedPassword)
            }
            assertTrue(socket.closed)
        }
    }
    @Test fun `null and empty passwords preserve unprotected server login`() {
        for (password in listOf(null, "")) {
            val socket = Client()
            Ts3jVoiceProvider { socket }.connect("127.0.0.1", 9987, directory.resolve("identity.ini").toString(), "Login Test", password).close()
            assertNull(socket.receivedPassword); assertTrue(socket.closed)
        }
    }
    @Test fun `cleanup cannot hide the original connection rejection`() {
        val rejection = IOException("fixture rejection")
        val cleanup = TimeoutException("fixture disconnect timeout")
        val socket = Client(rejection, cleanup)
        val thrown = assertFailsWith<IOException> {
            Ts3jVoiceProvider { socket }.connect("127.0.0.1", 9987, directory.resolve("identity.ini").toString(), "Login Test", "password")
        }
        assertSame(rejection, thrown); assertContentEquals(listOf(cleanup), thrown.suppressed.toList())
        assertTrue(socket.closed)
    }
    @Test fun `weak saved identities are strengthened without losing their keys UID or assignments`() {
        val path=directory.resolve("weak.ini")
        val weak=com.github.manevolent.ts3j.identity.LocalIdentity.load(java.math.BigInteger.valueOf(12345))
        weak.improveSecurity(8);weak.save(path.toFile())
        val uid=weak.uid;val privateKey=weak.privateKey
        val upgraded=labs.cerberus.ts.voice.VoiceIdentities.load(path)
        assertEquals(uid,upgraded.uid);assertEquals(privateKey,upgraded.privateKey)
        assertTrue(upgraded.securityLevel>=20)
        val reloaded=com.github.manevolent.ts3j.identity.LocalIdentity.read(path.toFile())
        assertEquals(uid,reloaded.uid);assertEquals(upgraded.keyOffset,reloaded.keyOffset);assertTrue(reloaded.securityLevel>=20)
        if(path.fileSystem.supportedFileAttributeViews().contains("posix"))assertEquals(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"),java.nio.file.Files.getPosixFilePermissions(path))
        assertEquals(1L,java.nio.file.Files.list(directory).use { it.count() })
    }
    @Test fun `known server identity refusal is reported instead of the library timeout without raw server text`() {
        val refusal=java.io.IOException(com.github.manevolent.ts3j.command.CommandProcessException("could not validate client identity"))
        val socket=Client(fail=TimeoutException(),refusal=refusal)
        val error=assertFailsWith<java.io.IOException> {
            Ts3jVoiceProvider { socket }.connect("127.0.0.1",9987,directory.resolve("identity.ini").toString(),"Login Test",null)
        }
        assertEquals("VOICE_IDENTITY_REJECTED",error.message);assertNull(error.cause);assertTrue(socket.closed)
        assertNull(labs.cerberus.ts.voice.voiceLoginRejection(java.io.IOException("private credential must never be shown")))
    }

}
