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

    /** Um evento do Duolingo: hora, ecrã (atividade) e se abriu (true) ou fechou (false). */
    data class Ev(val t: Long, val screen: String, val opened: Boolean)

    /**
     * Tempo em primeiro plano a partir de eventos (hora, true = abriu, false = fechou).
     * Uma sessão ainda aberta conta até [now].
     */
    fun foregroundMs(events: List<Pair<Long, Boolean>>, start: Long, now: Long): Long =
        visibleMs(events.map { Ev(it.first, "", it.second) }, start, now)

    /**
     * Tempo com algum ecrã do Duolingo à frente. Cada ecrã conta à parte: o Duolingo passa do
     * ecrã inicial para o da lição, e o "fechou" do ecrã inicial chega depois do "abriu" da
     * lição. Antes contava isso como sair do Duolingo e perdia o tempo da lição toda.
     * Um ecrã que fecha sem ter aberto hoje já estava aberto à meia-noite: conta desde [start].
     */
    fun visibleMs(events: List<Ev>, start: Long, now: Long): Long {
        var total = 0L
        val open = mutableSetOf<String>()
        val seen = mutableSetOf<String>()
        var since = start
        for (e in events.sortedBy { it.t }) {
            val t = e.t.coerceIn(start, now)
            val first = seen.add(e.screen)
            if (e.opened) {
                if (open.isEmpty()) since = t
                open += e.screen
            } else if (e.screen in open) {
                open -= e.screen
                if (open.isEmpty()) total += t - since
            } else if (first && open.isEmpty() && total == 0L) {
                // Já estava aberto quando o dia começou.
                total += t - start
            }
        }
        if (open.isNotEmpty()) total += now - since
        return total.coerceAtLeast(0L)
    }

    /** Minutos de Duolingo hoje e a última vez que o Duolingo esteve à frente (null = hoje não). */
    data class Today(val minutes: Int, val lastSeen: Long?)

    fun today(ctx: Context): Today {
        if (!BlockService.hasUsageAccess(ctx)) return Today(0, null)
        val start = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        val usm = ctx.getSystemService(UsageStatsManager::class.java)
        val events = usm.queryEvents(start, now)
        val e = UsageEvents.Event()
        val list = mutableListOf<Ev>()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.packageName != PACKAGE) continue
            val screen = e.className ?: ""
            when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> list += Ev(e.timeStamp, screen, true)
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> list += Ev(e.timeStamp, screen, false)
            }
        }
        val ms = visibleMs(list, start, now)
        return Today((ms / 60_000L).toInt(), list.maxOfOrNull { it.t })
    }

    /** Minutos de Duolingo hoje. Depois de cumprido, nunca mostra menos do que o objetivo. */
    fun minutesToday(ctx: Context): Int {
        val m = today(ctx).minutes
        val p = Prefs(ctx)
        return if (LocalDate.now() in p.duolingoDays) maxOf(m, p.duolingoGoal) else m
    }

    /** Já cumpriste o Duolingo de hoje (ou está desligado)? */
    fun done(ctx: Context): Boolean {
        val p = Prefs(ctx)
        if (!p.duolingoOn || LocalDate.now() in p.duolingoDays) return true
        return (today(ctx).minutes >= p.duolingoGoal).also { if (it) p.markDuolingo() }
    }
}
