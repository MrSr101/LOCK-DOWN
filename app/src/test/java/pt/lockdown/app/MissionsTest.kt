package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class MissionsTest {
    @Test fun bedWindowFrom23To11() {
        val bed = 23 * 60
        assertEquals(0, Plan.minutesSinceBed(23 * 60, bed))
        assertEquals(90, Plan.minutesSinceBed(30, bed)) // 00:30
        assertEquals(11 * 60 + 59, Plan.minutesSinceBed(10 * 60 + 59, bed))
        assertNull(Plan.minutesSinceBed(11 * 60, bed))
        assertNull(Plan.minutesSinceBed(22 * 60 + 59, bed))
        assertNull(Plan.minutesSinceBed(15 * 60, bed))
    }

    @Test fun bedAfterMidnight() {
        val bed = 30 // 00:30
        assertEquals(0, Plan.minutesSinceBed(30, bed))
        assertNull(Plan.minutesSinceBed(23 * 60 + 50, bed))
        assertNull(Plan.minutesSinceBed(29, bed))
    }

    @Test fun nightBelongsToTheDayItStarted() {
        val bed = 23 * 60
        assertEquals(LocalDate.of(2026, 12, 21), Plan.nightOf(LocalDateTime.of(2026, 12, 22, 1, 30), bed))
        assertEquals(LocalDate.of(2026, 12, 21), Plan.nightOf(LocalDateTime.of(2026, 12, 21, 23, 5), bed))
        assertNull(Plan.nightOf(LocalDateTime.of(2026, 12, 21, 12, 0), bed))
    }

    @Test fun missionRemindersEveryTwoHoursUntil22() {
        assertEquals(listOf(19 * 60, 21 * 60), Plan.missionSlots(19 * 60))
        assertEquals(listOf(8 * 60, 10 * 60, 12 * 60, 14 * 60), Plan.missionSlots(8 * 60)) // no máximo 4
        assertEquals(listOf(22 * 60 + 30), Plan.missionSlots(22 * 60 + 30)) // depois das 22:00 só um aviso
        assertEquals(0, Plan.slotsDue(19 * 60, 18 * 60 + 59))
        assertEquals(1, Plan.slotsDue(19 * 60, 19 * 60))
        assertEquals(2, Plan.slotsDue(19 * 60, 23 * 60))
        assertEquals(21 * 60, Plan.nextSlot(19 * 60, 19 * 60))
        assertNull(Plan.nextSlot(19 * 60, 21 * 60))
    }

    @Test fun missionDaysAndEncoding() {
        val m = Mission(7, "Levar o lixo", setOf(2, 4), 21, 15)
        assertEquals(m, Mission.decode(m.encode()))
        assertTrue(m.dueOn(LocalDate.of(2026, 12, 22))) // terça
        assertFalse(m.dueOn(LocalDate.of(2026, 12, 21))) // segunda
        val once = Mission(8, "Ir aos correios", emptySet(), 10, 0, "2026-12-17")
        assertEquals(once, Mission.decode(once.encode()))
        assertTrue(once.dueOn(LocalDate.of(2026, 12, 17)))
        assertFalse(once.dueOn(LocalDate.of(2026, 12, 18)))
        assertEquals("Limpar a cozinha", Mission.DEFAULTS.first { it.id == 2 }.name)
        // separadores não estragam a lista
        assertEquals("a b c", Mission.decode(Mission(1, "a|b;c", setOf(1), 9, 0).encode())!!.name)
    }

    @Test fun photoSimilarity() {
        val a = floatArrayOf(1f, 0f, 0f)
        val b = floatArrayOf(0.9f, 0.1f, 0f)
        val c = floatArrayOf(0f, 1f, 0f)
        assertEquals(1f, PhotoMatch.cosine(a, a), 1e-5f)
        assertEquals(0f, PhotoMatch.cosine(a, c), 1e-5f)
        assertTrue(PhotoMatch.best(b, listOf(c, a)) > 0.9f)
        val decoded = PhotoMatch.decode(PhotoMatch.encode(b))
        assertEquals(b.toList(), decoded.toList())
        val o = PhotoObject(3, "Cafeteira", listOf(a, b), 0.7f)
        val back = PhotoMatch.decodeObject(PhotoMatch.encodeObject(o))!!
        assertEquals(o.name, back.name)
        assertEquals(o.threshold, back.threshold, 1e-6f)
        assertEquals(o.refs.map { it.toList() }, back.refs.map { it.toList() })
    }

    @Test fun photoThresholdLearnsFromReferencePhotos() {
        val a = floatArrayOf(1f, 0f)
        val far = floatArrayOf(0f, 1f)
        // fotos de referência muito diferentes entre si: não pede mais do que o mínimo
        assertEquals(PhotoMatch.MIN_THRESHOLD, PhotoMatch.threshold(listOf(a, far)), 1e-6f)
        // fotos quase iguais: nunca pede mais do que o máximo (de manhã a luz muda)
        assertEquals(PhotoMatch.MAX_THRESHOLD, PhotoMatch.threshold(listOf(a, a, a)), 1e-6f)
    }

    @Test fun weeklySummaryText() {
        val s = WeekSummary(LocalDate.of(2026, 12, 14), 7, 4, 5, 6, 3, 10, 12, 900, 3 * 3_600_000L,
            5 * 3_600_000L, 10 * 3_600_000L)
        val lines = s.lines()
        assertTrue(lines.contains("🔥 Treinaste 4 de 7 dias"))
        assertTrue(lines.contains("✅ Missões feitas: 10 de 12"))
        assertTrue(lines.contains("📱 Nas apps bloqueadas: 3 h (semana passada: 5 h)"))
        assertEquals(7 * 3_600_000L, s.savedMs)
        assertEquals("1 h 5 min", Summary.duration(65 * 60_000L))
        assertEquals("45 min", Summary.duration(45 * 60_000L))
        // sem dados de antes: não inventa tempo poupado
        assertNull(s.copy(baselineWeekMs = null).savedMs)
        assertEquals(LocalDate.of(2026, 12, 14), Summary.weekStart(LocalDate.of(2026, 12, 20)))
    }
}
