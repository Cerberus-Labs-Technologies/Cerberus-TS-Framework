package labs.cerberus.ts.voice

import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.TimeUnit

/** Error messages may contain raw protocol commands and secrets. Keep only types and frames. */
internal class VoiceTransportDiagnostics(
    private val clock: () -> Long = System::nanoTime,
    private val log: (String, Throwable) -> Unit
) {
    private var lastReport: Long? = null
    private var suppressed = 0L
    private var lastSignature: List<Any?>? = null

    @Synchronized fun report(error: Throwable, context: String) {
        val now = clock()
        val signature = listOf(error.javaClass, error.stackTrace.firstOrNull(), error.cause?.javaClass)
        if (signature == lastSignature && lastReport?.let { now - it < TimeUnit.SECONDS.toNanos(30) } == true) {
            suppressed++
            return
        }
        log("Voice transport failed: ${error.javaClass.simpleName} $context suppressed=$suppressed", safeTrace(error))
        suppressed = 0
        lastReport = now
        lastSignature = signature
    }

    private fun safeTrace(error: Throwable): Throwable {
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var remainingFrames = 256
        fun copy(source: Throwable, depth: Int): Throwable {
            if (depth >= 8 || seen.size >= 16 || !seen.add(source))
                return Throwable("Further exception details omitted").apply { stackTrace = emptyArray() }
            // Only this exact TS3J size-check format is allowed to contribute numeric metadata.
            val size = Regex("packet too large: ([0-9]{1,6}); (VOICE|VOICE_WHISPER) cannot split")
                .matchEntire(source.message.orEmpty())
            val detail = size?.let { " code=VOICE_PACKET_TOO_LARGE packetBytes=${it.groupValues[1]} packetType=${it.groupValues[2]}" }.orEmpty()
            return Throwable(source.javaClass.name + detail).apply {
                stackTrace = source.stackTrace.take(minOf(64, remainingFrames)).toTypedArray()
                remainingFrames -= stackTrace.size
                source.cause?.let { initCause(copy(it, depth + 1)) }
                source.suppressed.take(4).forEach { addSuppressed(copy(it, depth + 1)) }
            }
        }
        return copy(error, 0)
    }
}
