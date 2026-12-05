package labs.cerberus.ts.music

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

class MusicBotLimitException(maxBots: Int) : IllegalStateException(
    "Maximale Musik-Bot-Anzahl ($maxBots) erreicht. Vorhandene Bots entfernen oder das Limit erhöhen.")

data class MusicLimits(val maxBots: Int, val allocatedBots: Int, val minBots: Int = 1, val upperBound: Int = 32)

/** A service-local override: private plugin services keep their own configuration and storage. */
internal class MusicSettings(private val file: Path?, defaultMaxBots: Int) {
    private val mapper = ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
    var maxBots: Int = if (file != null && Files.exists(file)) {
        val saved = Files.newInputStream(file).use { mapper.readTree(it) }.path("maxBots")
        require(saved.isIntegralNumber && saved.canConvertToInt() && saved.intValue() in 1..32) {
            "Ungültiges Musik-Bot-Limit in $file: ganze Zahl von 1 bis 32 erforderlich"
        }
        saved.intValue()
    } else defaultMaxBots
        private set

    fun save(value: Int) {
        require(value in 1..32) { "Das Musik-Bot-Limit muss eine ganze Zahl von 1 bis 32 sein." }
        if (file == null) { maxBots = value; return }
        val parent = file.toAbsolutePath().parent
        Files.createDirectories(parent)
        val temporary = Files.createTempFile(parent, ".music-settings-", ".tmp")
        try {
            mapper.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), mapOf("maxBots" to value))
            try { Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            catch (_: AtomicMoveNotSupportedException) { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING) }
            maxBots = value
        } finally { Files.deleteIfExists(temporary) }
    }
}
