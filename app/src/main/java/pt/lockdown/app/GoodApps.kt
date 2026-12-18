package pt.lockdown.app

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import java.time.LocalDate
import java.time.ZoneId

/**
 * Apps boas (pedido do David, 18 dez): escolhes apps que te fazem bem (ler, línguas, estudar) e cada
 * minuto com elas à frente dá pontos, até um máximo por dia. Conta como o Duolingo (Acesso ao uso).
 * Uma app nova só conta a partir do dia seguinte e uma app bloqueada nunca conta.
 */
object GoodApps {
    const val POINTS_PER_MIN = 3
    const val MAX_MIN_PER_DAY = 60
    private const val LOG = "boas"

    /** Sugestões: aparecem primeiro na lista, se estiverem instaladas. */
    val SUGGESTED = listOf(
        "com.amazon.kindle", "com.google.android.apps.books", "com.audible.application",
        "com.babbel.mobile.android.en", "com.busuu.android.enc", "com.memrise.android.memrisecompanion",
        "com.ichi2.anki", "com.quizlet.quizletandroid", "org.khanacademy.android", "org.brilliant.android",
        "org.coursera.android",
    )

    fun add(p: Prefs, pkg: String) { p.goodApps = p.goodApps + (pkg to LocalDate.now().plusDays(1)) }
    fun remove(p: Prefs, pkg: String) { p.goodApps = p.goodApps - pkg }

    /** Apps que contam em [day]: escolhidas antes desse dia e fora da lista das bloqueadas. */
    fun active(p: Prefs, day: LocalDate = LocalDate.now()): Set<String> {
        val blocked = p.blockedApps + p.effectiveBlocked()
        return p.goodApps.filter { (pkg, from) -> !from.isAfter(day) && pkg !in blocked }.keys
    }

    /** Minutos de hoje em cada app boa que conta (tempo com a app à frente). */
    fun minutesToday(ctx: Context): Map<String, Int> {
        if (!BlockService.hasUsageAccess(ctx)) return emptyMap()
        val apps = active(Prefs(ctx))
        if (apps.isEmpty()) return emptyMap()
        val start = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        val events = ctx.getSystemService(UsageStatsManager::class.java).queryEvents(start, now)
        val e = UsageEvents.Event()
        val byApp = mutableMapOf<String, MutableList<Duolingo.Ev>>()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.packageName !in apps) continue
            val opened = when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> true
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> false
                else -> continue
            }
            byApp.getOrPut(e.packageName) { mutableListOf() } += Duolingo.Ev(e.timeStamp, e.className ?: "", opened)
        }
        return byApp.mapValues { (_, list) -> (Duolingo.visibleMs(list, start, now) / 60_000L).toInt() }
    }

    /** Minutos que já deram pontos hoje. */
    fun creditedToday(p: Prefs): Int = (p.dayLog(LOG)[LocalDate.now()] ?: 0L).toInt()

    /** Dá os pontos dos minutos novos (até ao máximo do dia). Devolve os pontos dados. */
    @Synchronized fun credit(ctx: Context): Int {
        val p = Prefs(ctx)
        if (p.goodApps.isEmpty()) return 0
        val total = minutesToday(ctx).values.sum().coerceAtMost(MAX_MIN_PER_DAY)
        val done = creditedToday(p)
        if (total <= done) return 0
        val pts = (total - done) * POINTS_PER_MIN
        p.setDay(LOG, LocalDate.now(), total.toLong())
        p.addPoints(pts)
        return pts
    }
}
