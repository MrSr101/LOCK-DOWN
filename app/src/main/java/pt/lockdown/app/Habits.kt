package pt.lockdown.app

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** Lembretes de água (o David esquece-se de beber): um copo dá alguns pontos. */
object Water {
    const val GOAL = 8
    const val EVERY_MIN = 90
    const val POINTS = 5

    /** Hora do próximo aviso: [EVERY_MIN] depois do último copo, do último aviso ou de acordar. */
    fun next(awakeAt: Long, lastDrink: Long, lastNag: Long) = maxOf(awakeAt, lastDrink, lastNag) + EVERY_MIN * 60_000L
}

/** "As 3 de amanhã": às 22:00 escolhes as 3 coisas mais importantes; aparecem quando o alarme toca. */
object Plan3 {
    const val ASK_MINUTE = 22 * 60
    const val POINTS = 30

    /** Para que dia é o plano escrito agora (de madrugada ainda é para hoje). */
    fun target(today: LocalDate, hour: Int): LocalDate = if (hour < 5) today else today.plusDays(1)
}

/** "Apetece-me comer": copo de água, 10 minutos, e depois "é fome ou é tédio?". Não proíbe nada. */
object Craving {
    const val WAIT_MIN = 10
    const val POINTS = 20
    const val MAX_PER_DAY = 3
}

/** Dia mau: uma vez por semana, metas a metade e as sequências não se perdem nesse dia. */
object BadDay {
    fun weekStart(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    fun usedThisWeek(days: Set<LocalDate>, today: LocalDate) = days.any { it >= weekStart(today) && it <= today }
    fun half(x: Int) = (x + 1) / 2
}

/** Desafios da semana (segunda a domingo); os pontos chegam ao domingo à noite. */
object Challenges {
    data class Challenge(val id: String, val title: String, val target: Int, val points: Int)

    val POOL = listOf(
        Challenge("duo", "Duolingo em 5 dias", 5, 300),
        Challenge("treino", "Treinar em 3 dias", 3, 300),
        Challenge("acordar", "Acordar à primeira em 5 dias", 5, 300),
        Challenge("missoes", "Todas as missões em 4 dias", 4, 300),
        Challenge("agua", "${Water.GOAL} copos de água em 5 dias", 5, 200),
        Challenge("ler", "Ler 50 páginas", 50, 300),
        Challenge("noite", "Telemóvel longe da cama 5 noites", 5, 300),
    )
    /** Domingo a partir desta hora: os pontos da semana entram. */
    const val PAY_MINUTE = 20 * 60

    /** 3 desafios por semana, sempre os mesmos durante a semana, a rodar de semana para semana. */
    fun pick(weekStart: LocalDate, available: Set<String>): List<Challenge> {
        val list = POOL.filter { it.id in available }
        if (list.size <= 3) return list
        val k = (weekStart.toEpochDay() / 7).toInt()
        return (0 until 3).map { list[Math.floorMod(k * 3 + it, list.size)] }
    }

    fun inWeek(d: LocalDate, weekStart: LocalDate) = d >= weekStart && d < weekStart.plusDays(7)
}
