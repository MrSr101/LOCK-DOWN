package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTest {
    private val m = 60_000L
    private val h = 60 * m
    /** Meia-noite do dia em que acordou; horas negativas = véspera. */
    private val mid = 1_000 * 24 * h
    private fun fit(from: Double, to: Double, vararg awake: Pair<Double, Double>) = SleepSpan("fitbit", at(from), at(to),
        awake.map { at(it.first) to at(it.second) }, stages = true)
    private fun samsung(from: Double, to: Double) = SleepSpan("samsung", at(from), at(to))
    private fun at(x: Double) = mid + (x * h).toLong()

    @Test fun descontaOTempoAcordado() {
        // Na cama das 23:30 às 7:00, acordado 30 min a meio e a última meia hora.
        val n = SleepNight.of(listOf(fit(-0.5, 7.0, 3.0 to 3.5, 6.5 to 7.0)), mid)!!
        assertEquals(390, n.minutes)
        assertEquals(at(6.5), n.woke)
    }

    @Test fun duasAppsNaoSomamEOFicaORelogio() {
        // A Samsung, sem fases, acha que foram 9 h; o relógio mediu 5 h.
        val n = SleepNight.of(listOf(samsung(-1.0, 8.0), fit(1.0, 6.0)), mid)!!
        assertEquals(300, n.minutes)
        assertEquals(at(6.0), n.woke)
        assertEquals(540, SleepNight.of(listOf(samsung(-1.0, 8.0)), mid)!!.minutes)
    }

    @Test fun noiteEmDoisBocadosESobrepostos() {
        assertEquals(6 * 60, SleepNight.of(listOf(fit(0.0, 4.0), fit(5.0, 7.0)), mid)!!.minutes)
        // O mesmo sono gravado duas vezes pela mesma app conta uma vez.
        assertEquals(7 * 60, SleepNight.of(listOf(fit(0.0, 6.0), fit(1.0, 7.0)), mid)!!.minutes)
    }

    @Test fun sestaDaVesperaNaoENoite() {
        assertNull(SleepNight.of(listOf(fit(-5.0, -4.0)), mid))
        assertEquals(300, SleepNight.of(listOf(fit(-5.0, -4.0), fit(1.0, 6.0)), mid)!!.minutes)
        // Adormeceu e acordou antes da meia-noite: ainda não há noite.
        assertNull(SleepNight.of(listOf(fit(-2.5, -1.0)), mid))
        assertNull(SleepNight.of(emptyList(), mid))
    }

    @Test fun soValeVinteHoras() {
        val n = SleepNight(400, at(8.0))
        assertTrue(n.fresh(at(8.0) + 20 * h))
        assertFalse(n.fresh(at(8.0) + 20 * h + m))
        assertFalse(n.fresh(at(7.0)))
        assertEquals(n, SleepNight.decode(n.encode()))
        assertNull(SleepNight.decode(""))
    }
}
