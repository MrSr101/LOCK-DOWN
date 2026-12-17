package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class RulesTest {
    private val blocked = BlockRules.DEFAULT_PACKAGES + "com.whatsapp"

    @Test fun horasDeBloqueio() {
        assertTrue(BlockRules.isBlockedTime(22, 0))
        assertTrue(BlockRules.isBlockedTime(23, 59))
        assertTrue(BlockRules.isBlockedTime(0, 0))
        assertTrue(BlockRules.isBlockedTime(10, 59))
        assertFalse(BlockRules.isBlockedTime(11, 0))
        assertFalse(BlockRules.isBlockedTime(21, 59))
    }

    @Test fun appsBloqueadas() {
        val ig = "com.instagram.android"
        // noite: fechado mesmo com minutos
        assertEquals(BlockRules.Verdict.NIGHT, BlockRules.decide(ig, blocked, 23, 0, 30 * 60_000L))
        assertEquals(BlockRules.Verdict.NIGHT, BlockRules.decide("com.whatsapp", blocked, 7, 0, 30 * 60_000L))
        // dia: só com minutos
        assertEquals(BlockRules.Verdict.NO_TIME, BlockRules.decide(ig, blocked, 15, 0, 0L))
        assertEquals(BlockRules.Verdict.SPENDING, BlockRules.decide(ig, blocked, 15, 0, 60_000L))
        // apps fora da lista
        assertEquals(BlockRules.Verdict.ALLOWED, BlockRules.decide("com.spotify.music", blocked, 23, 0, 0L))
        assertEquals(BlockRules.Verdict.ALLOWED, BlockRules.decide(null, blocked, 23, 0, 0L))
        // Duolingo por fazer: de dia não abre, mesmo com minutos; à noite continua "noite"
        assertEquals(BlockRules.Verdict.NEED_DUOLINGO, BlockRules.decide(ig, blocked, 15, 0, 60_000L, duolingoDone = false))
        assertEquals(BlockRules.Verdict.NIGHT, BlockRules.decide(ig, blocked, 23, 0, 60_000L, duolingoDone = false))
        // emergência
        assertEquals(BlockRules.Verdict.ALLOWED, BlockRules.decide(ig, blocked, 23, 0, 0L, paused = true))
        // definições e telefone nunca
        assertEquals(BlockRules.Verdict.ALLOWED,
            BlockRules.decide("com.android.settings", blocked + "com.android.settings", 23, 0, 0L))
    }

    @Test fun proximoAlarme() {
        // quarta-feira, 16 dez 2026, 23:00
        val now = LocalDateTime.of(2026, 12, 16, 23, 0)
        assertEquals(LocalDateTime.of(2026, 12, 17, 7, 0), Scheduler.nextAlarm(now, 7, 0, setOf(1, 2, 3, 4, 5)))
        // só ao fim de semana: sábado
        assertEquals(LocalDateTime.of(2026, 12, 19, 9, 30), Scheduler.nextAlarm(now, 9, 30, setOf(6, 7)))
        // mais tarde no mesmo dia
        assertEquals(LocalDateTime.of(2026, 12, 16, 23, 30), Scheduler.nextAlarm(now, 23, 30, setOf(3)))
        // à mesma hora exata: passa para a semana seguinte
        assertEquals(LocalDateTime.of(2026, 12, 23, 23, 0), Scheduler.nextAlarm(now, 23, 0, setOf(3)))
        assertNull(Scheduler.nextAlarm(now, 7, 0, emptySet()))
    }

    @Test fun guardarDespertador() {
        val a = AlarmDef(3, 6, 45, setOf(1, 3, 5), true, "Ginásio")
        assertEquals(a, AlarmDef.decode(a.encode()))
        val b = AlarmDef(4, 8, 0, emptySet(), false, "a|b;c")
        assertEquals("a b c", AlarmDef.decode(b.encode())!!.label)
    }

    @Test fun codigoDeEmergencia() {
        val code = Emergency.newCode()
        assertEquals(6, code.length)
        assertTrue(code.all { it.isDigit() })
        assertEquals(Emergency.hash(code), Emergency.hash(code))
        assertFalse(Emergency.hash(code) == Emergency.hash("000000x"))
    }
}
