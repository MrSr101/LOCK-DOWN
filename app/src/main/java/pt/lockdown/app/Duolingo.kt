package pt.lockdown.app

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import java.time.LocalDate
import java.time.ZoneId

/**
 * Duolingo obrigatório: enquanto não usares o Duolingo X minutos hoje, as apps bloqueadas
 * não abrem (nem com minutos ganhos). Conta o tempo com o Duolingo aberto no ecrã;
 * o Android não diz à app se a lição foi mesmo feita.
 */
object Duolingo {
    const val PACKAGE = "com.duolingo"

    fun isInstalled(ctx: Context) = try { ctx.packageManager.getApplicationInfo(PACKAGE, 0); true } catch (_: Exception) { false }

    fun open(ctx: Context) {
        ctx.packageManager.getLaunchIntentForPackage(PACKAGE)?.let {
            ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /**
     * Tempo em primeiro plano a partir de eventos (hora, true = abriu, false = fechou).
     * Uma sessão ainda aberta conta até [now].
     */
    fun foregroundMs(events: List<Pair<Long, Boolean>>, start: Long, now: Long): Long {
        var total = 0L
        var openedAt: Long? = null
        for ((t, opened) in events.sortedBy { it.first }) {
            if (opened) { if (openedAt == null) openedAt = maxOf(t, start) }
            else { openedAt?.let { total += t - it }; openedAt = null }
        }
        openedAt?.let { total += now - it }
        return total.coerceAtLeast(0L)
    }

    /** Minutos de Duolingo hoje. */
    fun minutesToday(ctx: Context): Int {
        if (!BlockService.hasUsageAccess(ctx)) return 0
        val start = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        val usm = ctx.getSystemService(UsageStatsManager::class.java)
        val events = usm.queryEvents(start, now)
        val e = UsageEvents.Event()
        val list = mutableListOf<Pair<Long, Boolean>>()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.packageName != PACKAGE) continue
            when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> list += e.timeStamp to true
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> list += e.timeStamp to false
            }
        }
        return (foregroundMs(list, start, now) / 60_000L).toInt()
    }

    /** Já cumpriste o Duolingo de hoje (ou está desligado)? */
    fun done(ctx: Context): Boolean {
        val p = Prefs(ctx)
        return !p.duolingoOn || minutesToday(ctx) >= p.duolingoMinutes
    }
}
