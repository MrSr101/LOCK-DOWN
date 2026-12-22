package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EffortTest {
    private val m = 60_000L
    private val q = Effort.SLICE_MS
    /** A Fitbit escreve calorias totais em bocados de 15 min. */
    private fun fit(i: Int, kcal: Double, manual: Boolean = false) = CalSpan(i * q, (i + 1) * q, kcal, "fitbit", false, manual)
    private fun samsung(i: Int, kcal: Double) = CalSpan(i * q, (i + 1) * q, kcal, "samsung", false)

    @Test fun ficaAAppQueMediuMais() {
        // Futebol: a Samsung (sem relógio) só vê o repouso; a Fitbit mediu 250 kcal por fatia.
        val l = (0..3).flatMap { listOf(samsung(it, 18.0), fit(it, 250.0)) }
        assertEquals(1000.0 - 4 * 18.0, Effort.kcal(l, 0, 4 * q), 0.5)
        // Metade de uma fatia vale metade.
        assertEquals((250.0 - 18.0) / 2, Effort.kcal(l, 0, q / 2), 0.5)
        assertEquals(0.0, Effort.kcal(emptyList(), 0, q), 0.0)
    }

    @Test fun registosSobrepostosNaoSomam() {
        val l = listOf(CalSpan(0, 60 * m, 600.0, "a", true), CalSpan(0, 60 * m, 600.0, "a", true))
        assertEquals(600.0, Effort.kcal(l, 0, 60 * m), 0.5)
    }

    @Test fun futebolSemTreinoGravado() {
        // Repouso, aquecimento, 1.ª parte, intervalo, 2.ª parte, repouso.
        val v = listOf(18.0, 18.0, 60.0, 250.0, 240.0, 40.0, 260.0, 250.0, 50.0, 18.0, 18.0)
        val runs = Effort.runs(v.mapIndexed { i, k -> fit(i, k) }, 0, v.size * q)
        assertEquals(1, runs.size)
        assertEquals(2 * q, runs[0].start); assertEquals(9 * q, runs[0].end)
        assertEquals((2..8).sumOf { v[it] - 18.0 }, runs[0].kcal.toDouble(), 1.0)
    }

    @Test fun andarEEscritoAMaoNaoContam() {
        assertTrue(Effort.runs((0..8).map { fit(it, 70.0) }, 0, 9 * q).isEmpty())
        assertTrue(Effort.runs((0..8).map { fit(it, 300.0, manual = true) }, 0, 9 * q).isEmpty())
        // Uma só fatia forte (15 min) também não.
        assertTrue(Effort.runs(listOf(fit(0, 18.0), fit(1, 200.0), fit(2, 18.0), fit(3, 18.0)), 0, 4 * q).isEmpty())
    }

    @Test fun doisJogosNoMesmoDia() {
        val v = listOf(200.0, 200.0, 18.0, 18.0, 18.0, 200.0, 200.0, 18.0)
        val runs = Effort.runs(v.mapIndexed { i, k -> fit(i, k) }, 0, v.size * q)
        assertEquals(listOf(0L to 2 * q, 5 * q to 7 * q), runs.map { it.start to it.end })
    }

    @Test fun esperaPelosDadosTodos() {
        val a = 5 * m; val b = 50 * m
        val l = listOf(fit(0, 200.0), fit(1, 200.0))
        assertFalse(Effort.complete(l, a, b, b + 5 * m))                    // ainda só chegou meia hora
        assertTrue(Effort.complete(l + fit(2, 200.0) + fit(3, 40.0) + fit(4, 18.0), a, b, b + 20 * m))
        assertFalse(Effort.complete(l + fit(2, 200.0) + fit(3, 40.0), a, b, b + 15 * m)) // a última fatia pode crescer
        assertTrue(Effort.complete(l + fit(2, 200.0) + fit(3, 40.0), a, b, b + 61 * m))
        assertTrue(Effort.complete(listOf(CalSpan(a, b, 300.0, "strava", true)), a, b, b + m))
    }

    @Test fun minutosComDados() {
        assertEquals(30, Effort.covered(listOf(fit(0, 20.0), fit(1, 20.0), samsung(1, 5.0)), 0, 4 * q))
        assertEquals(0, Effort.covered(emptyList(), 0, q))
    }
}
