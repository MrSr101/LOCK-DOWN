package pt.lockdown.app

import java.time.LocalDate

/** Contas das sequências de dias (sem dependências do Android, para dar para testar). */
object Streaks {
    /** Dias seguidos até hoje. Se hoje ainda não conta, a sequência de ontem continua viva. */
    fun current(days: Set<LocalDate>, today: LocalDate = LocalDate.now(), skip: Set<LocalDate> = emptySet()): Int {
        // [skip]: dias maus (não contam, mas também não partem a sequência)
        var d = if (today in days || today in skip) today else today.minusDays(1)
        var n = 0
        while (d in days || d in skip) { if (d in days) n++; d = d.minusDays(1) }
        return n
    }

    fun best(days: Set<LocalDate>): Int {
        var best = 0
        for (d in days) {
            if (d.minusDays(1) in days) continue // só começa a contar no início de cada sequência
            var n = 0
            var x = d
            while (x in days) { n++; x = x.plusDays(1) }
            if (n > best) best = n
        }
        return best
    }

    val MILESTONES = listOf(3, 7, 14, 21, 30, 50, 75, 100, 150, 200, 365)

    fun nextMilestone(n: Int): Int = MILESTONES.firstOrNull { it > n } ?: (n / 100 + 1) * 100
}
