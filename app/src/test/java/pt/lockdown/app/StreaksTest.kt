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

    @Test fun recordeComDiasMausEFerias() {
        // 3 dias, 2 de férias, 2 dias: são 5 seguidos (o recorde não pode ser menor do que a sequência).
        assertEquals(5, Streaks.best(setOf(d(0), d(1), d(4), d(5), d(6)), setOf(d(2), d(3))))
        // Férias no fim ou no início não acrescentam nada.
        assertEquals(2, Streaks.best(setOf(d(5), d(6)), setOf(d(3), d(4), d(7))))
        assertEquals(1, Streaks.best(setOf(d(0), d(3)), setOf(d(1))))
        assertEquals(0, Streaks.best(emptySet(), setOf(d(1))))
    }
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

    /** O caso real: do ecrã inicial para a lição, o "fechou" do inicial chega depois do "abriu" da lição. */
    @Test fun mudarDeEcraNaoFechaODuolingo() {
        val ev = listOf(
            Duolingo.Ev(0L, "Home", true),
            Duolingo.Ev(10_000L, "Home", false),      // pausa
            Duolingo.Ev(10_100L, "Lesson", true),
            Duolingo.Ev(10_600L, "Home", false),      // parado, chega depois
            Duolingo.Ev(610_000L, "Lesson", false),
            Duolingo.Ev(610_100L, "Home", true),
            Duolingo.Ev(670_000L, "Home", false),
            Duolingo.Ev(670_500L, "Home", false))
        // 0 → 670 s, menos a falha de 0,1 s entre ecrãs.
        assertEquals(669_800L, Duolingo.visibleMs(ev, 0L, 1_000_000L))
    }

    @Test fun licaoAindaAberta() {
        val ev = listOf(Duolingo.Ev(0L, "Home", true), Duolingo.Ev(5_000L, "Home", false),
            Duolingo.Ev(5_000L, "Lesson", true), Duolingo.Ev(5_400L, "Home", false))
        assertEquals(600_000L, Duolingo.visibleMs(ev, 0L, 600_000L))
    }

    @Test fun abertoAMeiaNoite() =
        assertEquals(40_000L, Duolingo.visibleMs(listOf(Duolingo.Ev(40_000L, "Lesson", false)), 0L, 90_000L))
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
