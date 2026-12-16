package pt.lockdown.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.time.LocalDateTime
import java.time.ZoneId

/** Marca o despertador, a confirmação de acordado e o "vigia" do bloqueio. */
object Scheduler {
    private const val REQ_ALARM = 1
    private const val REQ_CHECKIN = 2
    private const val REQ_WATCHDOG = 3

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

    fun nextAlarm(ctx: Context): LocalDateTime? {
        val p = Prefs(ctx)
        if (!p.alarmEnabled) return null
        return nextAlarm(LocalDateTime.now(), p.hour, p.minute, p.days)
    }

    private fun pending(ctx: Context, req: Int, mode: String): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java).putExtra(AlarmReceiver.EXTRA_MODE, mode)
        return PendingIntent.getBroadcast(
            ctx, req, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun am(ctx: Context) = ctx.getSystemService(AlarmManager::class.java)

    private fun toMillis(t: LocalDateTime) = t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** Marca (ou desmarca) o próximo alarme conforme as definições. */
    fun scheduleAlarm(ctx: Context) {
        val am = am(ctx)
        val op = pending(ctx, REQ_ALARM, AlarmService.MODE_ALARM)
        am.cancel(op)
        val next = nextAlarm(ctx) ?: return
        setAlarmClock(ctx, toMillis(next), op)
    }

    /** Toca outra vez daqui a [delayMs] (usado depois de um reinício a meio do alarme). */
    fun scheduleRetry(ctx: Context, delayMs: Long) {
        val op = pending(ctx, REQ_ALARM, AlarmService.MODE_ALARM)
        setAlarmClock(ctx, System.currentTimeMillis() + delayMs, op)
    }

    private fun setAlarmClock(ctx: Context, millis: Long, op: PendingIntent) {
        val show = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        try {
            am(ctx).setAlarmClock(AlarmManager.AlarmClockInfo(millis, show), op)
        } catch (e: SecurityException) {
            // Sem permissão de alarmes exatos: usa o melhor possível.
            am(ctx).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, op)
        }
    }

    fun scheduleCheckIn(ctx: Context) {
        val p = Prefs(ctx)
        val op = pending(ctx, REQ_CHECKIN, AlarmService.MODE_CHECKIN)
        am(ctx).cancel(op)
        if (!p.checkInOn) return
        val at = System.currentTimeMillis() + p.checkInMinutes * 60_000L
        exact(ctx, at, op)
    }

    /**
     * Volta a arrancar o serviço de bloqueio se alguém (ou o sistema) o parar.
     * O serviço vai adiando este alarme enquanto está vivo; se morrer, volta em ~1,5 min.
     */
    fun scheduleWatchdog(ctx: Context, delayMs: Long = 90_000L) {
        val op = pending(ctx, REQ_WATCHDOG, AlarmReceiver.MODE_WATCHDOG)
        exact(ctx, System.currentTimeMillis() + delayMs, op)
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
