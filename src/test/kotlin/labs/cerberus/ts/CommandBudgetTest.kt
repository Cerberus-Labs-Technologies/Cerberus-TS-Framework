package labs.cerberus.ts

import labs.cerberus.ts.query.*
import java.time.Duration
import kotlin.test.*

class CommandBudgetTest {
    private var now = 0L
    private fun millis(value: Long) = value * 1_000_000
    private fun budget(interval: Long, chat: Boolean = true) = CommandBudget(Duration.ofMillis(interval), chat, clock = { now })
    /** Sends as many commands as are accepted right now; every answer arrives immediately. */
    private fun CommandBudget.burst(chat: Boolean): Int =
        generateSequence { tryBegin(chat, chat)?.also(::end) }.take(1000).count()

    @Test fun `the default interval allows nine commands without a pause and then waits for the window`() {
        val budget = budget(350)
        assertEquals(9, budget.burst(chat = true))
        assertEquals(millis(3150), budget.delay(chat = true, urgent = true))
        now += millis(3149); assertEquals(0, budget.burst(chat = true))
        now += millis(1); assertEquals(9, budget.burst(chat = true))
    }

    @Test fun `background commands leave four places for chat commands`() {
        val budget = budget(350)
        assertEquals(5, budget.burst(chat = false))
        assertEquals(4, budget.burst(chat = true))
        now += millis(3150)
        assertEquals(9, budget.burst(chat = true)); assertEquals(0, budget.burst(chat = false))
    }

    @Test fun `every configured interval keeps its number of commands`() {
        assertEquals(mapOf(100L to 31, 700L to 4, 1000L to 3, 5000L to 1), listOf(100L, 700L, 1000L, 5000L).associateWith { budget(it).burst(chat = true) })
        val slow = budget(5000); slow.burst(chat = true)
        assertEquals(millis(5000), slow.delay(chat = true, urgent = true))
        assertEquals(1000, budget(0).burst(chat = false))
    }

    @Test fun `without chat commands nothing is reserved`() = assertEquals(4, budget(700, chat = false).burst(chat = false))

    @Test fun `a place is taken until one window after the answer`() {
        val budget = budget(5000)
        val use = assertNotNull(budget.tryBegin(chat = true, urgent = true))
        now += millis(2000); budget.end(use)
        assertEquals(millis(5000), budget.delay(chat = true, urgent = true))
    }

    @Test fun `sustained background work gets the whole budget evenly spaced`() {
        val budget = budget(350)
        val sent = mutableListOf<Long>()
        while (now < millis(60_000)) {
            val use = budget.tryBegin(chat = false, urgent = false)
            if (use == null) now += millis(1) else { sent += now; now += millis(26); budget.end(use) }
        }
        val later = sent.filter { it > millis(30_000) }
        assertTrue(later.size in 80..86, "${later.size} commands in 30 s")
        assertTrue(later.zipWithNext { a, b -> b - a }.min() >= millis(340), "bursts under sustained load")
        // The server counts every sliding three seconds and refuses the eleventh command.
        assertTrue(sent.all { start -> sent.count { it >= start && it < start + millis(3000) } <= 9 })
    }

    /** Observed on a real bot: two and five queries, each five seconds after the last pass, and the keepalive of the bot. */
    @Test fun `regular plugin queries always leave four places for chat commands`() {
        class Source(val queries: Int, var start: Long, val pause: Long) { var left = queries }
        val budget = budget(350); val sent = mutableListOf<Long>()
        val sources = listOf(Source(2, millis(400), 5000), Source(5, 0, 5000), Source(3, millis(30_000), 60_000))
        while (now < millis(300_000)) {
            for (source in sources) while (now >= source.start) {
                budget.end(budget.tryBegin(chat = false, urgent = false) ?: break)
                sent += now
                if (--source.left == 0) { source.left = source.queries; source.start = now + millis(source.pause) }
            }
            assertTrue(sent.count { now - it < millis(3150) } <= 5, "background uses the places for chat commands after ${now / 1_000_000} ms")
            now += millis(50)
        }
        assertTrue(sent.size > 300, "${sent.size} queries in five minutes")
    }

    @Test fun `a refusal by the server pauses all commands`() {
        for (interval in listOf(350L, 0L)) {
            val budget = budget(interval)
            budget.refused()
            assertEquals(0, budget.burst(chat = true)); assertEquals(millis(3150), budget.delay(chat = true, urgent = true))
            now += millis(3150); assertNotNull(budget.tryBegin(chat = true, urgent = true))
        }
    }

    @Test fun `connections to one server share their budget because it counts per address`() {
        val interval = Duration.ofMillis(353)
        assertSame(CommandBudget.of("Voice.example.org", interval), CommandBudget.of("voice.example.org", interval))
        assertNotSame(CommandBudget.of("voice.example.org", interval), CommandBudget.of("other.example.org", interval))
    }
}
