package pt.lockdown.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (val mode = intent.getStringExtra(EXTRA_MODE)) {
            AlarmService.MODE_ALARM -> {
                if (!Prefs(ctx).paused) AlarmService.start(ctx, mode)
                Scheduler.scheduleAlarm(ctx) // marca já o próximo
            }
            AlarmService.MODE_CHECKIN -> if (!Prefs(ctx).paused) AlarmService.start(ctx, mode)
            MODE_WATCHDOG -> {
                BlockService.start(ctx)
                Scheduler.scheduleWatchdog(ctx)
            }
            MODE_REMINDERS -> Reminders.tick(ctx)
            MODE_FOCUS_END -> Gamify.finishFocus(ctx)
        }
    }

    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_ALARM_ID = "alarmId"
        const val MODE_WATCHDOG = "watchdog"
        const val MODE_REMINDERS = "avisos"
        const val MODE_FOCUS_END = "foco"
    }
}

/** Depois de ligar o telemóvel, atualizar a app ou mudar a hora: volta a marcar tudo. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val p = Prefs(ctx)
        Scheduler.scheduleAlarm(ctx)
        Scheduler.scheduleWatchdog(ctx)
        BlockService.start(ctx)
        Gym.register(ctx)
        Reminders.scheduleNext(ctx)
        if (p.focusActive) Scheduler.scheduleFocusEnd(ctx, p.focusUntil) else Gamify.finishFocus(ctx)
        // Desligar o telemóvel não desliga o alarme: se estava a tocar, volta a tocar.
        if (p.ringing) Scheduler.scheduleRetry(ctx, 5_000L)
    }
}
