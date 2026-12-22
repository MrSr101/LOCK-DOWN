package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Test

class TasksTest {
    @Test fun surpriseDoublesSometimes() {
        assertEquals(Tasks.MISSION_POINTS * 2, Tasks.missionPoints(0.0))
        assertEquals(Tasks.MISSION_POINTS * 2, Tasks.missionPoints(0.009))
        assertEquals(Tasks.MISSION_POINTS, Tasks.missionPoints(0.01))
        assertEquals(Tasks.MISSION_POINTS, Tasks.missionPoints(0.99))
    }

    @Test fun missionStepsSurviveSaving() {
        val m = Mission(4, "Limpar o quarto", listOf(MTime(setOf(6, 7), 10 * 60)), steps = listOf("Roupa no cesto", "Cama feita"))
        assertEquals(m, Mission.decode(m.encode()))
        // missões guardadas antes dos passos continuam a abrir
        val old = Mission.decode("2|Limpar a cozinha|1,2,3,4,5,6,7@1140|")
        assertEquals(emptyList<String>(), old!!.steps)
        assertEquals(listOf(19 * 60), old.times.map { it.minute })
    }
}

class WeeklyTest {
    @Test fun groupsByWeekWithZeroGaps() {
        val d = java.time.LocalDate.of(2026, 12, 1) // terça
        val log = mapOf(d to 100L, d.plusDays(1) to 50L, d.plusDays(14) to 30L)
        val w = Weekly.of(log, d.plusDays(16))
        assertEquals(listOf(150L, 0L, 30L), w.map { it.second })
        assertEquals(java.time.LocalDate.of(2026, 11, 30), w.first().first) // segunda-feira
        assertEquals(emptyList<Pair<java.time.LocalDate, Long>>(), Weekly.of(emptyMap(), d))
    }
}
