package pt.lockdown.app

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import java.time.LocalDate
import java.time.LocalDateTime

/** Contas da hora de deitar e das missões (sem Android, para poder testar). */
object Plan {
    /** A noite acaba às 11:00, quando as apps voltam a poder abrir. */
    const val NIGHT_END = 11 * 60
    /** Durante quanto tempo depois da hora de deitar se insiste para pôr a carregar. */
    const val BED_NAG_MINUTES = 120
    const val BED_NAG_EVERY_MS = 10 * 60_000L
    /** Avisos de cada missão: à hora marcada e depois de 2 em 2 horas, até às 22:00 (no máximo 4). */
    const val MISSION_EVERY = 120
    const val MISSION_LAST = 22 * 60
    const val MISSION_MAX = 4
    const val MORNING = 11 * 60

    /** Minutos desde a hora de deitar, se estamos entre a hora de deitar e as 11:00; senão null. */
    fun minutesSinceBed(now: Int, bed: Int): Int? {
        val since = Math.floorMod(now - bed, 1440)
        val window = Math.floorMod(NIGHT_END - bed, 1440)
        return if (since < window) since else null
    }

    /** O dia em que começou a noite em curso (ex.: 01:30 de terça → segunda). */
    fun nightOf(now: LocalDateTime, bed: Int): LocalDate? {
        val since = minutesSinceBed(now.hour * 60 + now.minute, bed) ?: return null
        return now.minusMinutes(since.toLong()).toLocalDate()
    }

    /** Horas (minutos do dia) dos avisos de uma missão marcada para [start]. */
    fun missionSlots(start: Int): List<Int> {
        val out = mutableListOf(start)
        var t = start + MISSION_EVERY
        while (t < MISSION_LAST && out.size < MISSION_MAX) { out.add(t); t += MISSION_EVERY }
        return out
    }

    /** Quantos avisos já deviam ter saído até [now]. */
    fun slotsDue(start: Int, now: Int) = missionSlots(start).count { it <= now }

    /** Próximo aviso depois de [now], ou null. */
    fun nextSlot(start: Int, now: Int) = missionSlots(start).firstOrNull { it > now }
}

/** Hora de deitar: lembrar de pôr a carregar longe da cama e ligar o "Não incomodar". */
object Night {
    fun bedMinute(p: Prefs) = p.bedHour * 60 + p.bedMinute

    /** O telemóvel está ligado ao carregador? (com a proteção de bateria da Samsung pode não estar "a carregar") */
    fun plugged(ctx: Context): Boolean {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        return i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    fun hasDndAccess(ctx: Context) =
        ctx.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted

    fun dndOn(ctx: Context, night: LocalDate) {
        val p = Prefs(ctx)
        if (!p.dndOn || !hasDndAccess(ctx) || p.dndNight == night.toString()) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        p.dndNight = night.toString() // só uma vez por noite: se o desligares à mão, não volta a ligar
        if (nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL) {
            // "Prioridade": os alarmes tocam na mesma e as pessoas que escolheste no telemóvel continuam a passar.
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
            p.dndByUs = true
        }
    }

    /** Desliga o "Não incomodar" se fomos nós a ligá-lo. */
    fun dndOff(ctx: Context) {
        val p = Prefs(ctx)
        if (!p.dndByUs) return
        p.dndByUs = false
        if (!hasDndAccess(ctx)) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY) {
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        }
    }
}
