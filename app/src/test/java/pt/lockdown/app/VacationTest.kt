package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class VacationTest {
    private val d = LocalDate.of(2027, 7, 1)

    @Test fun duasSemanasGratis() {
        assertEquals(0, Vacation.costOf(emptySet(), d, 14))
        assertEquals(3 * Vacation.COST, Vacation.costOf(emptySet(), d, 17))
    }

    @Test fun contaOAno() {
        val before = Vacation.plan(LocalDate.of(2027, 3, 1), 10)
        assertEquals(6 * Vacation.COST, Vacation.costOf(before, d, 10))
        // No ano seguinte volta a ser grátis.
        assertEquals(0, Vacation.costOf(before + Vacation.plan(d, 10), LocalDate.of(2028, 1, 10), 7))
    }

    @Test fun umaVezPorSemana() {
        val mon = LocalDate.of(2027, 7, 5)
        assertTrue(Incognito.usedThisWeek(setOf(mon), mon.plusDays(3)))
        assertEquals(false, Incognito.usedThisWeek(setOf(mon), mon.plusDays(7)))
    }
}
