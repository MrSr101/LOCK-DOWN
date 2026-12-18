package pt.lockdown.app

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

/**
 * Tarefas com prazo (pedido do David, 17 dez): coisas para fazer uma vez, hoje, amanhã, esta semana, este mês ou
 * até um dia à escolha. Até ao prazo há um aviso por dia ("fazes hoje?"); no dia do prazo e depois (atrasada)
 * contam como as missões, com todos os avisos. Desaparecem quando ele diz que acabou.
 */
object Deadline {
    /** Prefixo guardado em [Mission.once]. */
    const val PREFIX = "ate:"
    const val DEFAULT_MINUTE = 20 * 60

    enum class Kind(val label: String) { TODAY("Hoje"), TOMORROW("Amanhã"), WEEK("Esta semana"), MONTH("Este mês") }

    fun of(kind: Kind, today: LocalDate): LocalDate = when (kind) {
        Kind.TODAY -> today
        Kind.TOMORROW -> today.plusDays(1)
        Kind.WEEK -> today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
        Kind.MONTH -> today.with(TemporalAdjusters.lastDayOfMonth())
    }

    fun encode(due: LocalDate) = PREFIX + due

    /** Tarefa acabada no dia [day]: "feita:dia:prazo" (o prazo fica guardado para poder desmarcar). */
    const val FINISHED = "feita:"
    fun finished(day: LocalDate, due: LocalDate?) = "$FINISHED$day:${due ?: day}"
    fun finishedOn(once: String): LocalDate? =
        if (once.startsWith(FINISHED)) runCatching { LocalDate.parse(once.removePrefix(FINISHED).substringBefore(':')) }.getOrNull() else null
    fun finishedDue(once: String): LocalDate? =
        if (once.startsWith(FINISHED)) runCatching { LocalDate.parse(once.removePrefix(FINISHED).substringAfter(':')) }.getOrNull() else null

    fun decode(once: String): LocalDate? =
        if (once.startsWith(PREFIX)) runCatching { LocalDate.parse(once.removePrefix(PREFIX)) }.getOrNull() else null

    private val WEEKDAY = listOf("segunda", "terça", "quarta", "quinta", "sexta", "sábado", "domingo")
    private val DM = DateTimeFormatter.ofPattern("dd/MM")

    /** "Hoje", "Amanhã", "Até sexta", "Até 31/12" ou "Atrasada (era 15/12)". */
    fun label(due: LocalDate, today: LocalDate): String = when {
        due < today -> "Atrasada (era ${due.format(DM)})"
        due == today -> "Hoje"
        due == today.plusDays(1) -> "Amanhã"
        due <= today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)) -> "Até ${WEEKDAY[due.dayOfWeek.value - 1]}"
        else -> "Até ${due.format(DM)}"
    }

    /** Prazo pedido por texto (assistente): hoje, amanha, semana, mes ou uma data aaaa-mm-dd. */
    fun parse(s: String, today: LocalDate): LocalDate? = when (s.trim().lowercase()) {
        "hoje" -> today
        "amanha", "amanhã" -> today.plusDays(1)
        "semana", "esta semana" -> of(Kind.WEEK, today)
        "mes", "mês", "este mes", "este mês" -> of(Kind.MONTH, today)
        else -> runCatching { LocalDate.parse(s.trim()) }.getOrNull()?.takeIf { it >= today }
    }
}

/**
 * Tarefas urgentes (pedido do David, 18 dez): se uma tarefa urgente com prazo até ao dia do próximo despertador
 * não estiver feita, o telemóvel acorda-o 4 h antes desse despertador para a fazer.
 */
object Urgent {
    const val HOURS_BEFORE = 4L

    /** Tarefas urgentes por fazer cujo prazo chega até ao dia [day] (inclui as atrasadas). */
    fun open(p: Prefs, day: LocalDate): List<Mission> =
        p.missions.filter { it.urgent && it.isTodo && it.due?.let { d -> !d.isAfter(day) } == true }

    /** Hora a que toca: 4 h antes de [alarmAt], só se ainda faltar mais de 1 minuto. */
    fun wakeAt(alarmAt: java.time.LocalDateTime, now: java.time.LocalDateTime): java.time.LocalDateTime? =
        alarmAt.minusHours(HOURS_BEFORE).takeIf { it.isAfter(now.plusMinutes(1)) }
}
