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

    @Test fun missionRemindersBeforeAndAfter() {
        val bed = 23 * 60
        val slots = Plan.missionSlots(19 * 60, bed, 3)
        // antes: 16:00, 17:00, 18:00 · à hora: 19:00 · depois: 19:30 … 21:00 · depois de 5 em 5 min até às 23:00
        assertEquals(listOf(16 * 60, 17 * 60, 18 * 60, 19 * 60, 19 * 60 + 30, 20 * 60, 20 * 60 + 30, 21 * 60),
            slots.take(8))
        assertEquals(21 * 60 + 5, slots[8])
        assertEquals(22 * 60 + 55, slots.last())
        assertTrue(slots.all { it < bed })
        assertEquals(Plan.Phase.BEFORE, Plan.phase(18 * 60, 19 * 60))
        assertEquals(Plan.Phase.NOW, Plan.phase(19 * 60, 19 * 60))
        assertEquals(Plan.Phase.AFTER, Plan.phase(21 * 60, 19 * 60))
        assertEquals(Plan.Phase.LATE, Plan.phase(21 * 60 + 5, 19 * 60))
        assertEquals(20 * 60, Plan.lastDue(slots, 20 * 60 + 10))
        assertEquals(20 * 60 + 30, Plan.nextSlot(slots, 20 * 60 + 10))
        assertNull(Plan.lastDue(slots, 15 * 60))
        // sem avisos antes; missão depois da hora de deitar só avisa até à meia-noite
        assertEquals(8 * 60, Plan.missionSlots(8 * 60, bed, 0).first())
        assertEquals(listOf(23 * 60 + 30), Plan.missionSlots(23 * 60 + 30, bed, 0))
        // a missão das 00:30 não avisa às 23:30 do dia anterior
        assertEquals(30, Plan.missionSlots(30, bed, 2).first())
    }

    @Test fun missionWithSeveralTimes() {
        val m = Mission(7, "Levar os irmãos", listOf(MTime(setOf(1, 2, 3, 4, 5), 8 * 60), MTime(setOf(3), 15 * 60)))
        assertEquals(m, Mission.decode(m.encode()))
        assertEquals(listOf(8 * 60, 15 * 60), m.timesOn(LocalDate.of(2026, 12, 23))) // quarta
        assertEquals(listOf(8 * 60), m.timesOn(LocalDate.of(2026, 12, 22))) // terça
        assertFalse(m.timesOn(LocalDate.of(2026, 12, 26)).isNotEmpty()) // sábado
        val once = Mission(8, "Ir aos correios", listOf(MTime(emptySet(), 10 * 60)), "2026-12-17")
        assertEquals(once, Mission.decode(once.encode()))
        assertTrue(once.timesOn(LocalDate.of(2026, 12, 17)).isNotEmpty())
        assertFalse(once.timesOn(LocalDate.of(2026, 12, 18)).isNotEmpty())
        assertTrue(once.isOnce)
        // missões guardadas pela versão 0.3 continuam a funcionar
        val old = Mission.decode("2|Limpar a cozinha|1,2,3,4,5,6,7|19|0|")!!
        assertEquals(listOf(MTime((1..7).toSet(), 19 * 60)), old.times)
        assertEquals("Limpar a cozinha", Mission.DAVID.first { it.id == 2 }.name)
        assertTrue(Mission.DEFAULTS.isEmpty()) // para o público começa vazio
        val withPhoto = Mission(9, "Limpar o quarto", listOf(MTime(setOf(6), 600, listOf("Cama feita"))), photo = true)
        assertEquals(withPhoto, Mission.decode(withPhoto.encode()))
        assertFalse(Mission.decode(Mission(9, "x", listOf(MTime(setOf(6), 600))).encode())!!.photo)
        assertEquals("a b c d", Mission.decode(Mission(1, "a|b;c/d", listOf(MTime(setOf(1), 540))).encode())!!.name)
        assertEquals("7:900", Occ(m, 15 * 60).key)
        assertEquals("15:00", Occ(m, 15 * 60).time)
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
