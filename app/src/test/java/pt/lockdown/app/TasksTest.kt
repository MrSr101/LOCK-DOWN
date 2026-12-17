package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Test

class TasksTest {
    @Test fun surpriseDoublesSometimes() {
        assertEquals(Tasks.MISSION_POINTS * 2, Tasks.missionPoints(0.0))
        assertEquals(Tasks.MISSION_POINTS * 2, Tasks.missionPoints(0.19))
        assertEquals(Tasks.MISSION_POINTS, Tasks.missionPoints(0.2))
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
