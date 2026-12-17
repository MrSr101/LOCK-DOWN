package pt.lockdown.app

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper

/**
 * Notificações que não se tiram (pedido do David, 17 dez). No Android 14 dá para deslizar até as notificações
 * permanentes; quando isso acontece, voltam 5 segundos depois. Só deixam de aparecer quando já não fazem sentido
 * (ex.: missão feita, temporizador parado).
 */
object Sticky {
    const val BACK_MS = 5_000L
    const val STATUS = "estado"
    const val DO = "fazer"
    const val FOCUS = "foco"
    const val ALARM = "alarme"
    const val MISSION = "missao"
    internal const val EXTRA_WHAT = "o_que"
    internal const val EXTRA_KEY = "chave"
    internal const val EXTRA_DAY = "dia"

    /** Para pôr em setDeleteIntent: avisa a app quando a notificação é tirada à mão. */
    fun onDelete(ctx: Context, what: String, key: String = "", day: String = ""): PendingIntent =
        PendingIntent.getBroadcast(ctx, 0,
            Intent(ctx, StickyReceiver::class.java)
                .setData(Uri.parse("lockdown://volta/$what/${Uri.encode(key)}/$day")) // uma por notificação
                .putExtra(EXTRA_WHAT, what).putExtra(EXTRA_KEY, key).putExtra(EXTRA_DAY, day),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Volta a mostrar a notificação, se ainda fizer sentido. */
    fun repost(ctx: Context, what: String, key: String, day: String) {
        val p = Prefs(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        when (what) {
            STATUS -> BlockService.repost(ctx)
            DO -> if (p.doRunning) nm.notify(DoService.NOTIF_ID, DoService.notification(ctx))
            FOCUS -> if (p.focusActive) Gamify.focusNotification(ctx)
            ALARM -> AlarmService.repost()
            MISSION -> Reminders.repost(ctx, key, day)
        }
    }
}

class StickyReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext
        val what = intent.getStringExtra(Sticky.EXTRA_WHAT) ?: return
        val key = intent.getStringExtra(Sticky.EXTRA_KEY).orEmpty()
        val day = intent.getStringExtra(Sticky.EXTRA_DAY).orEmpty()
        val done = goAsync()
        Handler(Looper.getMainLooper()).postDelayed({
            try { Sticky.repost(app, what, key, day) } catch (_: Exception) {} finally { done.finish() }
        }, Sticky.BACK_MS)
    }
}
