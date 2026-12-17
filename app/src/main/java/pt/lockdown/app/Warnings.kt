package pt.lockdown.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/** Avisos antes de as apps fecharem: 1 h, 30, 10, 5 e 1 minuto antes. */
object Warnings {
    val THRESHOLDS_MIN = listOf(60, 30, 10, 5, 1)
    private const val CHANNEL = "avisos_v2"

    /** Minutos que faltam para as 22:00, se for um dos momentos de aviso. */
    fun nightWarning(hour: Int, minute: Int): Int? {
        val left = BlockRules.START_MINUTE - (hour * 60 + minute)
        return left.takeIf { it in THRESHOLDS_MIN }
    }

    /** Aviso a dar quando o saldo passa de [beforeMs] para [afterMs] (o maior limite ultrapassado). */
    fun bankWarning(beforeMs: Long, afterMs: Long): Int? =
        THRESHOLDS_MIN.lastOrNull { afterMs <= it * 60_000L && beforeMs > it * 60_000L }

    fun text(min: Int) = if (min >= 60) "1 hora" else if (min == 1) "1 minuto" else "$min minutos"

    fun notify(ctx: Context, title: String, body: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        Channels.make(nm, NotificationChannel(CHANNEL, "Avisos antes de fechar", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(50, Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle(Lang.t(title))
            .setContentText(Lang.t(body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(5 * 60_000L)
            .build())
    }
}
