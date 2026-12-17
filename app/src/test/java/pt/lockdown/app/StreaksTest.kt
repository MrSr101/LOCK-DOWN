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

class DuolingoTest {
    @Test fun somaSessoes() {
        val ev = listOf(1_000L to true, 61_000L to false, 100_000L to true, 160_000L to false)
        assertEquals(120_000L, Duolingo.foregroundMs(ev, 0L, 200_000L))
    }

    @Test fun sessaoAbertaContaAteAgora() =
        assertEquals(50_000L, Duolingo.foregroundMs(listOf(150_000L to true), 0L, 200_000L))

    @Test fun comecouAntesDaMeiaNoite() =
        assertEquals(30_000L, Duolingo.foregroundMs(listOf(-10_000L to true, 30_000L to false), 0L, 100_000L))
}

class WarningsTest {
    @Test fun avisosDaNoite() {
        assertEquals(60, Warnings.nightWarning(21, 0))
        assertEquals(30, Warnings.nightWarning(21, 30))
        assertEquals(1, Warnings.nightWarning(21, 59))
        assertEquals(null, Warnings.nightWarning(21, 45))
        assertEquals(null, Warnings.nightWarning(22, 0))
    }

    @Test fun avisosDoSaldo() {
        assertEquals(10, Warnings.bankWarning(10 * 60_000L + 500, 10 * 60_000L - 100))
        assertEquals(null, Warnings.bankWarning(9 * 60_000L, 8 * 60_000L))
        assertEquals(1, Warnings.bankWarning(60_500L, 59_500L))
        // um salto grande (ex.: app reaberta) só dá o aviso mais próximo
        assertEquals(5, Warnings.bankWarning(61 * 60_000L, 4 * 60_000L))
    }
}
