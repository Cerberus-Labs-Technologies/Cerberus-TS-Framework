package labs.cerberus.ts

import labs.cerberus.ts.voice.VoiceTransportDiagnostics
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.test.*

class VoiceTransportDiagnosticsTest {
    @Test fun `diagnostics retain cause and suppressed stacks without any original messages`() {
        val logs = mutableListOf<Pair<String, Throwable>>()
        val diagnostics = VoiceTransportDiagnostics { text, error -> logs += text to error }
        val cause = IllegalArgumentException("token=private-token audio=private-audio")
        val failure = IOException("password=private-password", cause).apply {
            addSuppressed(IllegalStateException("command=private-command"))
        }
        diagnostics.report(failure, "connection=2 clientId=42 state=CONNECTED bufferedPackets=20 paused=false")
        val (context, safe) = logs.single()
        assertContains(context, "connection=2 clientId=42")
        assertContains(context, "suppressed=0")
        assertContentEquals(failure.stackTrace.take(64), safe.stackTrace.toList())
        assertContentEquals(cause.stackTrace.take(64), safe.cause!!.stackTrace.toList())
        val trace = safe.stackTraceToString()
        assertContains(trace, "java.io.IOException")
        assertContains(trace, "java.lang.IllegalArgumentException")
        assertContains(trace, "java.lang.IllegalStateException")
        assertContains(trace, "Caused by:")
        assertContains(trace, "Suppressed:")
        assertFalse("private-" in trace)
        assertEquals("password=private-password", failure.message)
    }

    @Test fun `identical failure floods are counted while new failure paths log immediately`() {
        var now = 0L
        val logs = mutableListOf<String>()
        val diagnostics = VoiceTransportDiagnostics(clock = { now }) { message, _ -> logs += message }
        val repeated = IllegalArgumentException("not logged")
        repeat(100) { diagnostics.report(repeated, "connection=1") }
        assertEquals(1, logs.size)
        now = TimeUnit.SECONDS.toNanos(30)
        diagnostics.report(repeated, "connection=1")
        assertEquals(2, logs.size); assertContains(logs.last(), "suppressed=99")
        diagnostics.report(IOException("different type"), "connection=1")
        assertEquals(3, logs.size)
    }

    @Test fun `only exact known packet size messages contribute safe numeric metadata`() {
        val traces = mutableListOf<String>()
        val diagnostics = VoiceTransportDiagnostics { _, error -> traces += error.stackTraceToString() }
        diagnostics.report(IllegalArgumentException("packet too large: 517; VOICE cannot split"), "connection=1")
        assertContains(traces.single(), "code=VOICE_PACKET_TOO_LARGE packetBytes=517 packetType=VOICE")
        // A server or plugin cannot smuggle text after an otherwise matching diagnostic.
        VoiceTransportDiagnostics { _, error -> traces += error.stackTraceToString() }.report(
            IllegalArgumentException("packet too large: 517; VOICE cannot split token=private-token"), "connection=1")
        assertFalse("private-token" in traces.last())
        assertFalse("packetBytes" in traces.last())
    }

    @Test fun `cyclic causes deep stacks and suppressed failures are bounded`() {
        val first = IOException("private-first")
        val second = IOException("private-second")
        first.initCause(second); second.initCause(first)
        first.stackTrace = Array(1000) { StackTraceElement("Fixture", "run", "Fixture.kt", 42) }
        repeat(100) { first.addSuppressed(IllegalStateException("private-suppressed")) }
        var safe: Throwable? = null
        VoiceTransportDiagnostics { _, error -> safe = error }.report(first, "connection=1")
        val trace = assertNotNull(safe)
        assertEquals(64, trace.stackTrace.size)
        assertEquals(4, trace.suppressed.size)
        assertContains(trace.cause!!.cause!!.message.orEmpty(), "omitted")
        assertTrue(trace.stackTraceToString().length < 64000)
        assertFalse("private-" in trace.stackTraceToString())
    }
}
