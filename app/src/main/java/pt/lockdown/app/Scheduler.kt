package pt.lockdown.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.time.LocalDateTime
import java.time.ZoneId

/** Marca os despertadores, a confirmação de acordado e o "vigia" do bloqueio. */
object Scheduler {
    private const val REQ_RETRY = 1
    private const val REQ_CHECKIN = 2
    private const val REQ_WATCHDOG = 3
    private const val REQ_REMINDERS = 4
    private const val REQ_FOCUS = 5
    private const val REQ_URGENT = 6
    private const val REQ_ALARM_BASE = 1000
    private const val REQ_SUNRISE_BASE = 3000

    /** Próxima hora de alarme depois de [now], ou null se não houver dias escolhidos. */
    fun nextAlarm(now: LocalDateTime, hour: Int, minute: Int, days: Set<Int>): LocalDateTime? {
        if (days.isEmpty()) return null
        for (i in 0..7) {
            val date = now.toLocalDate().plusDays(i.toLong())
            val t = date.atTime(hour, minute)
            if (t.isAfter(now) && date.dayOfWeek.value in days) return t
        }
        return null
    }

    fun next(a: AlarmDef, now: LocalDateTime = LocalDateTime.now()): LocalDateTime? =
        if (a.enabled) nextAlarm(now, a.hour, a.minute, a.days) else null

    /** O próximo de todos os despertadores. */
    fun nextOverall(ctx: Context): Pair<AlarmDef, LocalDateTime>? =
        Prefs(ctx).alarms.mapNotNull { a -> next(a)?.let { a to it } }.minByOrNull { it.second }

    private fun pending(ctx: Context, req: Int, mode: String, alarmId: Int = 0, create: Boolean = true): PendingIntent? {
        val i = Intent(ctx, AlarmReceiver::class.java)
            .putExtra(AlarmReceiver.EXTRA_MODE, mode)
            .putExtra(AlarmReceiver.EXTRA_ALARM_ID, alarmId)
        val flags = PendingIntent.FLAG_IMMUTABLE or
            if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE
        return PendingIntent.getBroadcast(ctx, req, i, flags)
    }

    private fun am(ctx: Context) = ctx.getSystemService(AlarmManager::class.java)

    private fun toMillis(t: LocalDateTime) = t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** Marca todos os despertadores ligados e desmarca os outros. */
    fun scheduleAlarm(ctx: Context) {
        val alarms = Prefs(ctx).alarms
        // desmarca ids antigos (até 200 despertadores apagados)
        for (id in 1..200) {
            if (alarms.none { it.id == id && it.enabled }) {
                pending(ctx, REQ_ALARM_BASE + id, AlarmService.MODE_ALARM, id, create = false)?.let { am(ctx).cancel(it) }
                pending(ctx, REQ_SUNRISE_BASE + id, AlarmReceiver.MODE_SUNRISE, id, create = false)?.let { am(ctx).cancel(it) }
            }
        }
        for (a in alarms) scheduleOne(ctx, a)
        scheduleUrgent(ctx)
    }

    /**
     * Tarefa urgente por fazer: toca 4 h antes do próximo despertador (pedido do David, 18 dez).
     * Volta a ser calculado sempre que os despertadores ou as missões mudam.
     */
    fun scheduleUrgent(ctx: Context) {
        val op = pending(ctx, REQ_URGENT, AlarmService.MODE_URGENT)!!
        am(ctx).cancel(op)
        val now = LocalDateTime.now()
        val next = nextOverall(ctx)?.second ?: return
        val at = Urgent.wakeAt(next, now) ?: return
        if (Urgent.open(Prefs(ctx), next.toLocalDate()).isEmpty()) return
        setAlarmClock(ctx, toMillis(at), op)
    }

    fun scheduleOne(ctx: Context, a: AlarmDef) {
        val op = pending(ctx, REQ_ALARM_BASE + a.id, AlarmService.MODE_ALARM, a.id)!!
        am(ctx).cancel(op)
        val sun = pending(ctx, REQ_SUNRISE_BASE + a.id, AlarmReceiver.MODE_SUNRISE, a.id)!!
        am(ctx).cancel(sun)
        val t = next(a) ?: return
        val at = toMillis(t)
        setAlarmClock(ctx, at, op)
        // Luz ao acordar: 10 minutos antes (se ainda faltar tanto).
        val sunAt = at - Morning.SUNRISE_MIN * 60_000L
        if (Prefs(ctx).sunriseOn && sunAt > System.currentTimeMillis() + 5_000L) exact(ctx, sunAt, sun)
    }

    /** Alarme de reserva: volta a tocar daqui a [delayMs] se a app for parada a meio do alarme. */
    fun scheduleRetry(ctx: Context, delayMs: Long) {
        val op = pending(ctx, REQ_RETRY, Prefs(ctx).ringingMode ?: AlarmService.MODE_ALARM)!!
        setAlarmClock(ctx, System.currentTimeMillis() + delayMs, op)
    }

    fun cancelRetry(ctx: Context) {
        pending(ctx, REQ_RETRY, AlarmService.MODE_ALARM, create = false)?.let { am(ctx).cancel(it) }
    }

    private fun setAlarmClock(ctx: Context, millis: Long, op: PendingIntent) {
        val show = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        try {
            am(ctx).setAlarmClock(AlarmManager.AlarmClockInfo(millis, show), op)
        } catch (e: SecurityException) {
            am(ctx).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, op)
        }
    }

    fun scheduleCheckIn(ctx: Context) {
        val p = Prefs(ctx)
        val op = pending(ctx, REQ_CHECKIN, AlarmService.MODE_CHECKIN)!!
        am(ctx).cancel(op)
        if (!p.checkInOn) return
        exact(ctx, System.currentTimeMillis() + p.checkInMinutes * 60_000L, op)
    }

    /**
     * Volta a arrancar o serviço de bloqueio se alguém (ou o sistema) o parar.
     * O serviço vai adiando este alarme enquanto está vivo; se morrer, volta em ~1,5 min.
     */
    fun scheduleWatchdog(ctx: Context, delayMs: Long = 90_000L) {
        val op = pending(ctx, REQ_WATCHDOG, AlarmReceiver.MODE_WATCHDOG)!!
        exact(ctx, System.currentTimeMillis() + delayMs, op)
    }

    /** Próximo aviso de missões / hora de deitar (ver [Reminders]). */
    fun scheduleReminders(ctx: Context, at: Long) {
        exact(ctx, at, pending(ctx, REQ_REMINDERS, AlarmReceiver.MODE_REMINDERS)!!)
    }

    /** Fim do modo foco: dá os pontos mesmo com o ecrã desligado. */
    fun scheduleFocusEnd(ctx: Context, at: Long) {
        exact(ctx, at, pending(ctx, REQ_FOCUS, AlarmReceiver.MODE_FOCUS_END)!!)
    }

    private fun exact(ctx: Context, at: Long, op: PendingIntent) {
        try {
            am(ctx).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, op)
        } catch (e: SecurityException) {
            am(ctx).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, op)
        }
    }

    fun canScheduleExact(ctx: Context) = am(ctx).canScheduleExactAlarms()
}
