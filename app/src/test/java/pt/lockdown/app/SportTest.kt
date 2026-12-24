package pt.lockdown.app

import androidx.health.connect.client.records.ExerciseSessionRecord as E
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SportTest {
    private val yes = Sport.Counts.YES
    private val no = Sport.Counts.NO

    @Test fun contaCombateForcaCorridaEFutebol() {
        for (t in listOf(E.EXERCISE_TYPE_BOXING, E.EXERCISE_TYPE_MARTIAL_ARTS, E.EXERCISE_TYPE_STRENGTH_TRAINING,
            E.EXERCISE_TYPE_WEIGHTLIFTING, E.EXERCISE_TYPE_RUNNING, E.EXERCISE_TYPE_RUNNING_TREADMILL, E.EXERCISE_TYPE_SOCCER))
            assertEquals(yes, Sport.counts(t, null))
        assertEquals(yes, Sport.counts(E.EXERCISE_TYPE_STRENGTH_TRAINING, "MetaboPulse · Peito e ombros"))
    }

    @Test fun caminhadaEAfinsNao() {
        for (t in listOf(E.EXERCISE_TYPE_WALKING, E.EXERCISE_TYPE_HIKING, E.EXERCISE_TYPE_BIKING, E.EXERCISE_TYPE_YOGA,
            E.EXERCISE_TYPE_STRETCHING, E.EXERCISE_TYPE_ELLIPTICAL))
            assertEquals(no, Sport.counts(t, null))
        assertEquals(no, Sport.counts(E.EXERCISE_TYPE_WALKING, "Corrida leve"))
        assertEquals(no, Sport.counts(E.EXERCISE_TYPE_OTHER_WORKOUT, "Caminhada da tarde"))
    }

    @Test fun oNomeSalvaOKickboxing() {
        for (n in listOf("Kickboxing", "Aula de Muay Thai", "Treino de força", "Afternoon run", "Boxe"))
            assertEquals(n, yes, Sport.counts(E.EXERCISE_TYPE_OTHER_WORKOUT, n))
        for (n in listOf(null, "Treino", "Brunch"))
            assertEquals(Sport.Counts.IF_HARD, Sport.counts(E.EXERCISE_TYPE_OTHER_WORKOUT, n))
    }

    @Test fun andarDepressaNaoEEsforco() {
        assertFalse(Sport.hard(kcal = 300, minutes = 60, bpm = null))  // 5 kcal/min: passo rápido
        assertTrue(Sport.hard(kcal = 1096, minutes = 105, bpm = null)) // o futebol de 19 de dezembro
        assertFalse(Sport.hard(kcal = 500, minutes = 60, bpm = 108.0)) // mandam os batimentos
        assertTrue(Sport.hard(kcal = 300, minutes = 60, bpm = 140.0))
    }
}
