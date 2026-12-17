package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class StreaksTest {
    private val today = LocalDate.of(2026, 12, 17)
    private fun d(n: Long) = today.minusDays(n)

    @Test fun contaAteHoje() = assertEquals(3, Streaks.current(setOf(d(0), d(1), d(2), d(4)), today))

    @Test fun hojeAindaNaoContaMasOntemSim() = assertEquals(2, Streaks.current(setOf(d(1), d(2)), today))

    @Test fun perdeuASequencia() = assertEquals(0, Streaks.current(setOf(d(2), d(3)), today))

    @Test fun recorde() = assertEquals(4, Streaks.best(setOf(d(0), d(5), d(6), d(7), d(8), d(10))))

    @Test fun proximaMeta() {
        assertEquals(3, Streaks.nextMilestone(0))
        assertEquals(7, Streaks.nextMilestone(3))
        assertEquals(400, Streaks.nextMilestone(365))
    }
}
