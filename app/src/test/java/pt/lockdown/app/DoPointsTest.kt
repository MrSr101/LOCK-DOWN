package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Test

class DoPointsTest {
    @Test fun costume() {
        assertEquals(null, DoPoints.typical(emptyList()))
        assertEquals(20, DoPoints.typical(listOf(40, 18, 20, 22, 19, 25)))  // só as últimas 5: 18 19 20 22 25
    }

    @Test fun maisDepressaMaisPontos() {
        val a = DoPoints.of(chosen = 20, actual = 15, extended = false, typical = 20)
        val b = DoPoints.of(chosen = 20, actual = 10, extended = false, typical = 20)
        assertEquals(30 + 15, a.total)
        assertEquals(30 + 30, b.total)
    }

    /** O exemplo do David: louça na máquina (costume 10 min), escolhe 60 e acaba em 30: nada. */
    @Test fun tempoSemSentidoNaoDa() {
        assertEquals(0, DoPoints.of(chosen = 60, actual = 30, extended = false, typical = 10).total)
    }

    @Test fun depressaDemaisNaoContaVelocidade() {
        assertEquals(30, DoPoints.of(chosen = 20, actual = 7, extended = false, typical = 20).total)
    }

    @Test fun pedirMaisTempoTiraODentroDoTempo() {
        assertEquals(0, DoPoints.of(chosen = 15, actual = 18, extended = true, typical = null).total)
    }

    @Test fun primeiraVez() {
        assertEquals(30, DoPoints.of(chosen = 15, actual = 12, extended = false, typical = null).total)
    }
}
