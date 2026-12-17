package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MorningTest {
    private val min = 60_000L

    @Test fun penaltyCountsMinutesAfterGrace() {
        assertEquals(0, Morning.penalty(2 * min, 3))
        assertEquals(0, Morning.penalty(3 * min + 59_000L, 3))
        assertEquals(10, Morning.penalty(4 * min, 3))
        // 16 minutos, como na primeira manhã: 13 minutos a mais
        assertEquals(130, Morning.penalty(16 * min, 3))
        assertEquals(160, Morning.penalty(16 * min, 0))
        assertEquals(0, Morning.penalty(-5 * min, 3))
        // nunca mais de 2 horas
        assertEquals((Morning.PENALTY_MAX_MIN - 3) * 10, Morning.penalty(10 * 60 * min, 3))
    }

    @Test fun sunriseGoesFromDarkToLight() {
        val at = 1_000_000_000L
        assertEquals(0f, Morning.progress(at - 20 * min, at), 0.001f)
        assertEquals(0f, Morning.progress(at - 10 * min, at), 0.001f)
        assertEquals(0.5f, Morning.progress(at - 5 * min, at), 0.001f)
        assertEquals(1f, Morning.progress(at + min, at), 0.001f)
        assertEquals(0.01f, Morning.brightness(0f), 0.001f)
        assertEquals(1f, Morning.brightness(1f), 0.001f)
        assertTrue(Morning.brightness(0.5f) < 0.5f) // começa devagar
        assertEquals(0xFF000000.toInt(), Morning.sky(0f))
        assertEquals(0xFFFFE9C4.toInt(), Morning.sky(1f))
        val mid = Morning.sky(0.8f)
        assertTrue((mid shr 16 and 0xFF) > (mid and 0xFF)) // quente: mais vermelho do que azul
    }

    @Test fun firstStepWindow() {
        val woke = 5_000_000L
        assertFalse(Morning.inFirstStep(0L, woke))
        assertTrue(Morning.inFirstStep(woke, woke + 10 * min))
        assertTrue(Morning.inFirstStep(woke, woke + 30 * min))
        assertFalse(Morning.inFirstStep(woke, woke + 31 * min))
        assertTrue(Morning.inFirstStep(woke, woke + 33 * min, Morning.LEAVE_LATE_MS))
        assertFalse(Morning.inFirstStep(woke, woke - min))
    }

    @Test fun cleanupListsOldUnusedAppsBiggestFirst() {
        val day = 24 * 60 * min
        val now = 400 * day
        val apps = listOf(
            AppUse("a", "Usada ontem", now - day, now - 300 * day, 50),
            AppUse("b", "Velha pequena", now - 40 * day, now - 300 * day, 10),
            AppUse("c", "Velha grande", 0L, now - 300 * day, 900),
            AppUse("d", "Acabada de instalar", 0L, now - 2 * day, 500),
        )
        assertEquals(listOf("c", "b"), Cleanup.unused(apps, now).map { it.pkg })
        assertEquals("há 40 dias", Cleanup.ago(now - 40 * day, now))
        assertEquals("há 3 meses", Cleanup.ago(now - 95 * day, now))
        assertEquals("1.5 GB", Cleanup.size(1_500_000_000L).replace(',', '.'))
    }
}
