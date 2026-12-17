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
    /** Avisos de cada missão: de hora a hora antes; de 30 em 30 min durante 2 h depois; depois de 5 em 5 min. */
    const val AFTER_EVERY = 30
    const val AFTER_WINDOW = 120
    const val LATE_EVERY = 5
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

    /** Fim dos avisos de uma missão: a hora de deitar (ou meia-noite, se a missão for depois dela). */
    fun missionEnd(start: Int, bed: Int) = if (bed > start) bed else 24 * 60

    /**
     * Horas (minutos do dia) dos avisos de uma missão marcada para [start]:
     * [preHours] avisos antes (de hora a hora), à hora certa, de 30 em 30 min durante 2 h
     * e depois de 5 em 5 min, até à hora de deitar.
     */
    fun missionSlots(start: Int, bed: Int, preHours: Int): List<Int> {
        val end = missionEnd(start, bed)
        val out = mutableListOf<Int>()
        for (k in preHours downTo 1) start.minus(60 * k).takeIf { it >= 0 }?.let { out += it }
        out += start
        var t = start + AFTER_EVERY
        while (t <= start + AFTER_WINDOW && t < end) { out += t; t += AFTER_EVERY }
        t = start + AFTER_WINDOW + LATE_EVERY
        while (t < end) { out += t; t += LATE_EVERY }
        return out
    }

    /** O último aviso que já devia ter saído até [now], ou null. */
    fun lastDue(slots: List<Int>, now: Int) = slots.lastOrNull { it <= now }

    /** Próximo aviso depois de [now], ou null. */
    fun nextSlot(slots: List<Int>, now: Int) = slots.firstOrNull { it > now }

    enum class Phase { BEFORE, NOW, AFTER, LATE }

    fun phase(slot: Int, start: Int) = when {
        slot < start -> Phase.BEFORE
        slot == start -> Phase.NOW
        slot <= start + AFTER_WINDOW -> Phase.AFTER
        else -> Phase.LATE
    }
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
            // "Prioridade": as pessoas que escolheste no telemóvel continuam a passar. Se a tua prioridade
            // não deixar passar alarmes, usa "Só alarmes" para o despertador tocar de certeza.
            nm.setInterruptionFilter(if (alarmsAllowed(nm)) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                else NotificationManager.INTERRUPTION_FILTER_ALARMS)
            p.dndByUs = true
        }
    }

    private fun alarmsAllowed(nm: NotificationManager) =
        nm.notificationPolicy.priorityCategories and NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS != 0

    /** Antes de o despertador tocar: se o "Não incomodar" estiver a calar os alarmes, passa a "Só alarmes". */
    fun letAlarmsRing(ctx: Context) {
        if (!hasDndAccess(ctx)) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val blocks = when (nm.currentInterruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_NONE -> true
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> !alarmsAllowed(nm)
            else -> false
        }
        if (blocks) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS)
    }

    /** Desliga o "Não incomodar" se fomos nós a ligá-lo. */
    fun dndOff(ctx: Context) {
        val p = Prefs(ctx)
        if (!p.dndByUs) return
        p.dndByUs = false
        if (!hasDndAccess(ctx)) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val f = nm.currentInterruptionFilter
        if (f == NotificationManager.INTERRUPTION_FILTER_PRIORITY || f == NotificationManager.INTERRUPTION_FILTER_ALARMS) {
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        }
    }
}
