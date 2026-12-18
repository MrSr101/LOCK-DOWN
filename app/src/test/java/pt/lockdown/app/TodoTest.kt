package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TodoTest {
    private val wed = LocalDate.of(2026, 12, 16) // quarta

    @Test
    fun prazos() {
        assertEquals(wed, Deadline.of(Deadline.Kind.TODAY, wed))
        assertEquals(LocalDate.of(2026, 12, 17), Deadline.of(Deadline.Kind.TOMORROW, wed))
        assertEquals(LocalDate.of(2026, 12, 20), Deadline.of(Deadline.Kind.WEEK, wed))
        assertEquals(LocalDate.of(2026, 12, 31), Deadline.of(Deadline.Kind.MONTH, wed))
        val sun = LocalDate.of(2026, 12, 20)
        assertEquals(sun, Deadline.of(Deadline.Kind.WEEK, sun))
    }

    @Test
    fun textos() {
        assertEquals("Hoje", Deadline.label(wed, wed))
        assertEquals("Amanhã", Deadline.label(wed.plusDays(1), wed))
        assertEquals("Até sexta", Deadline.label(wed.plusDays(2), wed))
        assertEquals("Até 31/12", Deadline.label(LocalDate.of(2026, 12, 31), wed))
        assertEquals("Atrasada (era 15/12)", Deadline.label(wed.minusDays(1), wed))
        assertEquals(LocalDate.of(2026, 12, 20), Deadline.parse("semana", wed))
        assertNull(Deadline.parse("2026-12-01", wed))
    }

    @Test
    fun contaNoDiaDoPrazoEDepois() {
        val m = Mission(9, "Marcar o dentista", listOf(MTime(emptySet(), 20 * 60)), Deadline.encode(wed.plusDays(2)))
        assertTrue(m.isTodo)
        assertTrue(m.timesOn(wed).isEmpty())
        assertEquals(listOf(20 * 60), m.timesOn(wed.plusDays(2)))
        assertEquals(listOf(20 * 60), m.timesOn(wed.plusDays(5))) // atrasada: continua até estar feita
        val back = Mission.decode(m.encode())!!
        assertEquals(m.due, back.due)
        // Missão "só hoje" antiga continua igual
        val once = Mission(3, "X", listOf(MTime(emptySet(), 600)), wed.toString())
        assertEquals(listOf(600), once.timesOn(wed))
        assertTrue(once.timesOn(wed.plusDays(1)).isEmpty())
    }

    @Test
    fun feitasEUrgentes() {
        // Tarefa feita: fica no dia em que foi feita (conta para o "X de Y") e guarda o prazo para poder desmarcar.
        val due = LocalDate.of(2026, 12, 20)
        val once = Deadline.finished(wed, due)
        assertEquals(wed, Deadline.finishedOn(once))
        assertEquals(due, Deadline.finishedDue(once))
        assertNull(Deadline.decode(once))
        val t = Mission(4, "Dentista", listOf(MTime(emptySet(), 20 * 60)), once, urgent = true)
        assertEquals(listOf(20 * 60), t.timesOn(wed))
        assertTrue(t.timesOn(wed.plusDays(1)).isEmpty())
        // urgente e foto sobrevivem a guardar e ler
        assertEquals(t, Mission.decode(t.encode()))
        val both = t.copy(once = Deadline.encode(due), photo = true)
        assertEquals(both, Mission.decode(both.encode()))
        assertTrue(Mission.decode(both.encode())!!.urgent)
        // acorda 4 h antes do despertador, só se ainda faltar
        val alarm = wed.plusDays(1).atTime(7, 30)
        assertEquals(wed.plusDays(1).atTime(3, 30), Urgent.wakeAt(alarm, wed.atTime(23, 0)))
        assertNull(Urgent.wakeAt(alarm, wed.plusDays(1).atTime(4, 0)))
    }
}
