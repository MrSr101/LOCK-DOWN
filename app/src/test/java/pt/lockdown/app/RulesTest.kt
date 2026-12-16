package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class RulesTest {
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
        assertEquals(BlockRules.Verdict.NIGHT, BlockRules.decide(ig, 23, 0, 30 * 60_000L))
        assertEquals(BlockRules.Verdict.NIGHT, BlockRules.decide("com.zhiliaoapp.musically", 7, 0, 30 * 60_000L))
        // dia: só com minutos
        assertEquals(BlockRules.Verdict.NO_TIME, BlockRules.decide(ig, 15, 0, 0L))
        assertEquals(BlockRules.Verdict.SPENDING, BlockRules.decide(ig, 15, 0, 60_000L))
        // outras apps nunca
        assertEquals(BlockRules.Verdict.ALLOWED, BlockRules.decide("com.whatsapp", 23, 0, 0L))
        assertEquals(BlockRules.Verdict.ALLOWED, BlockRules.decide(null, 23, 0, 0L))
        assertFalse(BlockRules.isWatched("com.android.chrome"))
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
}
