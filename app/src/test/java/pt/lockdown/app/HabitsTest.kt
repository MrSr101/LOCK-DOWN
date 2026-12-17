package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class HabitsTest {
    private val mon = LocalDate.of(2026, 12, 14)

    @Test
    fun tresDesafiosDiferentesPorSemana() {
        val all = Challenges.POOL.map { it.id }.toSet()
        val a = Challenges.pick(mon, all)
        val b = Challenges.pick(mon.plusDays(7), all)
        assertEquals(3, a.size)
        assertEquals(3, a.map { it.id }.toSet().size)
        assertTrue(a != b)
        assertFalse(Challenges.pick(mon, all - "duo").any { it.id == "duo" })
        assertEquals(a, Challenges.pick(mon, all)) // a mesma semana dá sempre os mesmos
    }

    @Test
    fun diaMauUmaVezPorSemanaENaoPerdeASequencia() {
        val wed = mon.plusDays(2)
        assertTrue(BadDay.usedThisWeek(setOf(mon), wed))
        assertFalse(BadDay.usedThisWeek(setOf(mon.minusDays(1)), wed))
        assertEquals(5, BadDay.half(10))
        assertEquals(3, BadDay.half(5))
        // treinou seg e ter, quarta foi dia mau, treinou quinta: a sequência continua (3 dias de treino)
        val days = setOf(mon, mon.plusDays(1), mon.plusDays(3))
        assertEquals(1, Streaks.current(days, mon.plusDays(3)))
        assertEquals(3, Streaks.current(days, mon.plusDays(3), skip = setOf(mon.plusDays(2))))
    }

    @Test
    fun agua() {
        val t = 1_000_000L
        assertEquals(t + 90 * 60_000L, Water.next(t, 0L, 0L))
        assertEquals(t + 100 + 90 * 60_000L, Water.next(t, t + 100, t + 50))
    }

    @Test
    fun planoParaAmanha() {
        assertEquals(mon.plusDays(1), Plan3.target(mon, 22))
        assertEquals(mon, Plan3.target(mon, 1)) // de madrugada ainda é para hoje
    }
}
