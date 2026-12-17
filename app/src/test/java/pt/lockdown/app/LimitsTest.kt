package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LimitsTest {
    private val min = 60_000L

    @Test
    fun pausaChegaAos30MinSeguidos() {
        var s = Session.State()
        var t = 1_000_000L
        var warns = mutableListOf<Int>()
        var started = false
        // 30 min em passos de 1 s
        repeat(30 * 60) {
            t += 1_000L
            val step = Session.use(s, t, 1_000L, 30, 15)
            s = step.state
            step.warn?.let { warns += it }
            if (step.breakStarted) started = true
        }
        assertTrue(started)
        assertEquals(listOf(5, 1), warns)
        assertTrue(Session.onBreak(s, t + 14 * min))
        assertFalse(Session.onBreak(s, t + 15 * min))
        // Depois da pausa a conta recomeça do zero.
        assertEquals(0L, Session.current(s, t + 15 * min, 15))
    }

    @Test
    fun sairUmBocadoNaoRecomecaAConta() {
        var s = Session.State()
        s = Session.use(s, 10 * min, 20 * min, 30, 15).state
        // 5 min fora e volta: continua nos 20
        assertEquals(20 * min, Session.current(s, 15 * min, 15))
        s = Session.use(s, 15 * min, 1_000L, 30, 15).state
        assertEquals(20 * min + 1_000L, s.used)
        // 15 min fora: recomeça
        assertEquals(0L, Session.current(s, 30 * min + 1, 15))
    }

    @Test
    fun semLimiteNaoConta() {
        val step = Session.use(Session.State(), 5 * min, 90 * min, 0, 15)
        assertFalse(step.breakStarted)
        assertNull(step.warn)
    }

    @Test
    fun apertarContaJaAliviarSoAmanha() {
        assertTrue(Session.limitStricter(20, 30))
        assertFalse(Session.limitStricter(45, 30))
        assertFalse(Session.limitStricter(0, 30))
        assertTrue(Session.limitStricter(30, 0))
        assertTrue(Session.breakStricter(20, 15))
        assertFalse(Session.breakStricter(10, 15))
        assertTrue(Overdue.stricter(0, 30))
        assertFalse(Overdue.stricter(60, 30))
        assertFalse(Overdue.stricter(-1, 30))
        assertTrue(Overdue.stricter(120, -1))
    }

    @Test
    fun ecraDaMissaoNuncaDeNoite() {
        val bed = 23 * 60
        // 19:00 limpar a cozinha, 30 min de atraso
        assertFalse(Overdue.due(19 * 60, 19 * 60 + 29, bed, 30))
        assertTrue(Overdue.due(19 * 60, 19 * 60 + 30, bed, 30))
        assertFalse(Overdue.due(19 * 60, 23 * 60, bed, 30)) // hora de deitar
        assertFalse(Overdue.due(19 * 60, 20 * 60, bed, -1)) // desligado
        assertTrue(Overdue.allowedNow(15 * 60, bed, false))
        assertFalse(Overdue.allowedNow(23 * 60 + 30, bed, true)) // depois de deitar
        assertFalse(Overdue.allowedNow(8 * 60, bed, false))      // antes de desligar o alarme
        assertTrue(Overdue.allowedNow(8 * 60 + 30, bed, true))   // alarme desligado
        // Deitar depois da meia-noite
        assertTrue(Overdue.allowedNow(9 * 60, 30, true))
        assertFalse(Overdue.allowedNow(9 * 60, 30, false))
    }

    @Test
    fun chamadasEMapasNuncaTapados() {
        assertTrue("com.samsung.android.incallui" in Overdue.SAFE)
        assertTrue("com.google.android.apps.maps" in Overdue.SAFE)
        assertTrue("pt.lockdown.app" in Overdue.SAFE)
        assertFalse("com.sec.android.app.launcher" in Overdue.SAFE)
        assertFalse("com.instagram.android" in Overdue.SAFE)
    }
}
