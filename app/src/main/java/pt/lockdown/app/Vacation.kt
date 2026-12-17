package pt.lockdown.app

import java.time.LocalDate

/**
 * Modo férias (pedido do David, 17 dez): escolhes quantos dias e a app pára de contar pontos, missões,
 * Duolingo e avisos; as sequências não se perdem. Até 2 semanas por ano é grátis; cada dia a mais custa pontos.
 * De dia as apps abrem sem gastar minutos; das 22h às 11h ficam fechadas como sempre.
 */
object Vacation {
    const val FREE_DAYS = 14
    const val COST = 300
    const val MAX_DAYS = 30

    /** Dias de férias deste ano até [day] (inclusive). */
    fun usedUntil(days: Set<LocalDate>, day: LocalDate) = days.count { it.year == day.year && it <= day }

    /** Pontos que [day] custa: 0 dentro das 2 semanas do ano, [COST] a partir do 15.º dia. */
    fun costFor(days: Set<LocalDate>, day: LocalDate): Int =
        if (day in days && usedUntil(days, day) > FREE_DAYS) COST else 0

    /** Os dias de umas férias de [n] dias a começar em [start]. */
    fun plan(start: LocalDate, n: Int): Set<LocalDate> = (0 until n.coerceIn(1, MAX_DAYS)).map { start.plusDays(it.toLong()) }.toSet()

    /** Quanto custariam umas férias novas (soma dos dias a mais), sabendo os dias já usados. */
    fun costOf(existing: Set<LocalDate>, start: LocalDate, n: Int): Int {
        val all = existing + plan(start, n)
        return plan(start, n).sumOf { costFor(all, it) }
    }
}

/** Modo anónimo (pedido do David, 17 dez): 2 h com a app toda desligada, uma vez por semana (segunda a domingo). */
object Incognito {
    const val HOURS = 2
    fun usedThisWeek(days: Set<LocalDate>, today: LocalDate) = BadDay.usedThisWeek(days, today)
}
