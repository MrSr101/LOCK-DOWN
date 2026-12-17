package pt.lockdown.app

import android.app.usage.UsageStatsManager
import android.content.Context
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** Resumo de uma semana (segunda a domingo, até hoje). */
data class WeekSummary(
    val start: LocalDate,
    val days: Int,
    val trained: Int,
    val woke: Int,
    val nights: Int,
    val duolingo: Int?,
    val missionsDone: Int,
    val missionsDue: Int,
    val points: Long,
    val usedMs: Long,
    val lastWeekUsedMs: Long?,
    val baselineWeekMs: Long?,
) {
    /** Tempo poupado nas apps bloqueadas em comparação com antes do LOCK Down (só se for positivo). */
    val savedMs: Long? get() = baselineWeekMs?.let { it * days / 7 - usedMs }?.takeIf { it >= 60_000L }

    fun lines(): List<String> = listOfNotNull(
        "🔥 Treinaste $trained de $days ${if (days == 1) "dia" else "dias"}",
        "☀️ Acordaste à primeira $woke ${if (woke == 1) "vez" else "vezes"}",
        "🌙 Telemóvel a carregar longe da cama: $nights ${if (nights == 1) "noite" else "noites"}",
        if (missionsDue > 0) "✅ Missões feitas: $missionsDone de $missionsDue" else null,
        duolingo?.let { "🦉 Duolingo feito em $it ${if (it == 1) "dia" else "dias"}" },
        "⭐ $points pontos ganhos",
        "📱 Nas apps bloqueadas: ${Summary.duration(usedMs)}" +
            (lastWeekUsedMs?.let { " (semana passada: ${Summary.duration(it)})" } ?: ""),
        savedMs?.let { "🎉 Poupaste cerca de ${Summary.duration(it)} em comparação com antes do LOCK Down" },
    )
}

object Summary {
    fun weekStart(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    fun duration(ms: Long): String {
        val m = ms / 60_000L
        return when {
            m >= 60 -> "${m / 60} h" + if (m % 60 > 0) " ${m % 60} min" else ""
            else -> "$m min"
        }
    }

    /** Soma os valores de [log] entre [from] e [to] (inclusive). */
    fun sum(log: Map<LocalDate, Long>, from: LocalDate, to: LocalDate) =
        log.filterKeys { !it.isBefore(from) && !it.isAfter(to) }.values.sum()

    fun compute(ctx: Context, today: LocalDate = LocalDate.now()): WeekSummary {
        val p = Prefs(ctx)
        val start = weekStart(today)
        val days = (today.toEpochDay() - start.toEpochDay() + 1).toInt()
        fun count(set: Set<LocalDate>) = set.count { !it.isBefore(start) && !it.isAfter(today) }
        var due = 0
        var done = 0
        var d = start
        while (!d.isAfter(today)) {
            for (m in p.missionsOn(d)) { due++; if (p.isDone(m.id, d)) done++ }
            d = d.plusDays(1)
        }
        val used = p.dayLog("used")
        val lastStart = start.minusDays(7)
        val lastWeek = if (used.keys.any { it.isBefore(start) && !it.isBefore(lastStart) })
            sum(used, lastStart, start.minusDays(1)) else null
        return WeekSummary(
            start = start,
            days = days,
            trained = count(p.workoutDays),
            woke = count(p.wakeDays),
            nights = count(p.chargedNights),
            duolingo = if (p.duolingoOn) count(p.duolingoDays) else null,
            missionsDone = done,
            missionsDue = due,
            points = sum(p.dayLog("pts"), start, today),
            usedMs = sum(used, start, today),
            lastWeekUsedMs = lastWeek,
            baselineWeekMs = baseline(ctx),
        )
    }

    /**
     * Quanto tempo por semana passavas nas apps bloqueadas antes de instalares o LOCK Down.
     * O Android guarda o uso diário dos últimos dias: calcula-se uma vez e fica guardado.
     */
    fun baseline(ctx: Context): Long? {
        val p = Prefs(ctx)
        if (p.baselineWeekMs >= 0) return p.baselineWeekMs
        if (!BlockService.hasUsageAccess(ctx)) return null
        return try {
            val install = ctx.packageManager.getPackageInfo(ctx.packageName, 0).firstInstallTime
            val usm = ctx.getSystemService(UsageStatsManager::class.java)
            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, install - 8 * 86_400_000L, install)
            val zone = ZoneId.systemDefault()
            val days = stats.map { Instant.ofEpochMilli(it.firstTimeStamp).atZone(zone).toLocalDate() }.toSet().size
            if (days < 3) return null
            val blocked = p.effectiveBlocked()
            val total = stats.filter { it.packageName in blocked }.sumOf { it.totalTimeInForeground }
            val week = total * 7 / days
            p.baselineWeekMs = week
            week
        } catch (_: Exception) { null }
    }
}
