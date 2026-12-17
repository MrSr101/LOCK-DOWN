package pt.lockdown.app

import java.time.LocalDate
import kotlin.math.roundToInt

/** Níveis: sobes com os pontos que ganhas (gastar na loja não te faz descer). */
object Levels {
    val NAMES = listOf("Iniciante", "Desperto", "Focado", "Disciplinado", "Imparável", "Máquina", "Lenda", "Mito")

    /** Pontos para passar do nível [level] ao seguinte. */
    fun need(level: Int) = 500 + 250 * (level - 1)

    data class Info(val level: Int, val name: String, val into: Int, val needed: Int) {
        val left get() = needed - into
    }

    fun of(points: Int): Info {
        var level = 1
        var rest = points.coerceAtLeast(0)
        while (rest >= need(level)) { rest -= need(level); level++ }
        return Info(level, NAMES[minOf(level - 1, NAMES.size - 1)], rest, need(level))
    }
}

/**
 * Desconto na loja ao subir de nível (pedido do David, 17 dez): depende do tempo que demoraste.
 * Tempo esperado = pontos do nível ÷ o teu ritmo (média por dia dos últimos 14 dias, entre 300 e 1500).
 * No tempo esperado: 10%. Mais depressa: até 25%. Mais devagar: menos, mas nunca zero.
 */
object LevelDiscount {
    const val ON_TIME = 10
    const val MIN_RATE = 300
    const val MAX_RATE = 1500
    private const val DAY_MS = 86_400_000.0

    data class Result(val percent: Int, val actualDays: Double, val expectedDays: Double)

    /** Pontos por dia esperados: a tua média dos 14 dias antes de hoje. */
    fun rate(daily: Map<LocalDate, Long>, today: LocalDate): Int {
        val sum = (1L..14L).sumOf { (daily[today.minusDays(it)] ?: 0L).coerceAtLeast(0L) }
        return (sum / 14).toInt().coerceIn(MIN_RATE, MAX_RATE)
    }

    /** Dias esperados para chegar a [level] (vindo do anterior). */
    fun expectedDays(level: Int, rate: Int): Double = Levels.need(level - 1).toDouble() / rate

    fun percent(actualDays: Double, expectedDays: Double): Int {
        val r = actualDays / expectedDays.coerceAtLeast(0.01)
        return when {
            r <= 0.5 -> 25
            r <= 0.75 -> 15
            r <= 1.0 -> ON_TIME
            r <= 1.5 -> 5
            else -> 2
        }
    }

    fun of(level: Int, startMs: Long, nowMs: Long, rate: Int): Result {
        val actual = ((nowMs - startMs) / DAY_MS).coerceAtLeast(0.0)
        val expected = expectedDays(level, rate)
        return Result(percent(actual, expected), actual, expected)
    }

    /** Preço com desconto (arredonda para cima). */
    fun price(cost: Int, percent: Int): Int = if (percent <= 0) cost else (cost * (100 - percent) + 99) / 100

    /** "2 dias", "5 h", "1,5 dias". */
    fun daysText(days: Double): String = when {
        days < 1.0 -> "${(days * 24).toInt().coerceAtLeast(1)} h"
        days < 10.0 && days % 1.0 >= 0.25 -> "%.1f dias".format(days).replace('.', ',')
        days < 1.5 -> "1 dia"
        else -> "${days.toInt()} dias"
    }
}

/** Números usados para ver as medalhas. */
data class Stats(
    val totalPoints: Int,
    val workouts: Int,
    val bestWorkout: Int,
    val bestWake: Int,
    val bestNight: Int,
    val duoDays: Int,
    val bonusDays: Int,
    val focusSessions: Int,
    val focusMinutes: Int,
    val squats: Int,
    val resisted: Int,
    val pages: Int = 0,
    val steps: Int = 0,
    val surprises: Int = 0,
) {
    val level get() = Levels.of(totalPoints).level
}

data class Medal(val id: String, val emoji: String, val name: String, val how: String, val test: (Stats) -> Boolean)

object Medals {
    val ALL = listOf(
        Medal("treino1", "💪", "Primeiro treino", "Faz o teu primeiro treino.") { it.workouts >= 1 },
        Medal("fogo7", "🔥", "Semana a arder", "7 dias seguidos a treinar.") { it.bestWorkout >= 7 },
        Medal("fogo30", "🌋", "Mês de fogo", "30 dias seguidos a treinar.") { it.bestWorkout >= 30 },
        Medal("acordar3", "☀️", "Madrugador", "3 dias seguidos a acordar à primeira.") { it.bestWake >= 3 },
        Medal("acordar7", "🏆", "Semana sem adiar", "7 dias seguidos a acordar à primeira.") { it.bestWake >= 7 },
        Medal("acordar30", "🌅", "Mês desperto", "30 dias seguidos a acordar à primeira.") { it.bestWake >= 30 },
        Medal("noite7", "🌙", "Sono a sério", "7 noites seguidas com o telemóvel a carregar longe da cama.") { it.bestNight >= 7 },
        Medal("missoes1", "✅", "Dia completo", "Faz todas as missões de um dia.") { it.bonusDays >= 1 },
        Medal("missoes7", "📋", "Semana de missões", "7 dias com todas as missões feitas.") { it.bonusDays >= 7 },
        Medal("foco1", "🎯", "Primeiro foco", "Acaba uma sessão de foco.") { it.focusSessions >= 1 },
        Medal("foco600", "🧠", "Mestre do foco", "10 horas de foco no total.") { it.focusMinutes >= 600 },
        Medal("duo7", "🦉", "Coruja aplicada", "Duolingo feito em 7 dias.") { it.duoDays >= 7 },
        Medal("agach1000", "🦵", "Pernas de aço", "1000 agachamentos no total.") { it.squats >= 1000 },
        Medal("resistir10", "🛡️", "Resistente", "Desiste 10 vezes de abrir uma app na pausa consciente.") { it.resisted >= 10 },
        Medal("pts1000", "⭐", "1000 pontos", "Ganha 1000 pontos no total.") { it.totalPoints >= 1000 },
        Medal("pts10000", "🌟", "10 000 pontos", "Ganha 10 000 pontos no total.") { it.totalPoints >= 10_000 },
        Medal("nivel5", "👑", "Nível 5", "Chega ao nível 5.") { it.level >= 5 },
        Medal("livro100", "📚", "Leitor", "Lê 100 páginas (com resumo).") { it.pages >= 100 },
        Medal("livro1000", "🏛️", "Biblioteca", "Lê 1000 páginas (com resumo).") { it.pages >= 1000 },
        Medal("passos50", "🪜", "Passo a passo", "Faz 50 passos de missões.") { it.steps >= 50 },
        Medal("surpresa1", "🎁", "Sorte grande", "Apanha uma recompensa surpresa.") { it.surprises >= 1 },
    )

    /** Bronze, prata ou ouro: quanto custa ganhar a medalha. */
    enum class Tier { BRONZE, SILVER, GOLD }

    private val SILVER = setOf("fogo7", "acordar7", "noite7", "missoes7", "duo7", "resistir10", "livro100", "passos50", "pts10000")
    private val GOLD = setOf("fogo30", "acordar30", "foco600", "agach1000", "nivel5", "livro1000")
    fun tier(id: String) = when (id) { in GOLD -> Tier.GOLD; in SILVER -> Tier.SILVER; else -> Tier.BRONZE }

    /** Medalhas que passaram a estar ganhas (e ainda não estavam em [have]). */
    fun newlyWon(s: Stats, have: Set<String>) = ALL.filter { it.id !in have && it.test(s) }
}

/** Modo foco: 3 pontos por minuto, só se acabares. */
object Focus {
    const val POINTS_PER_MIN = 3
    val PRESETS = listOf(15, 25, 45, 60, 90)
    fun points(minutes: Int) = minutes * POINTS_PER_MIN
}

/** Pausa consciente: 10 s e uma frase para pensares duas vezes. */
object Mindful {
    const val SECONDS = 10
    /** Depois de passares a pausa, não volta a aparecer enquanto não saíres da app mais de 3 min. */
    const val GRACE_MS = 3 * 60_000L

    private val GENERIC = listOf(
        "Não tens nada melhor para fazer?",
        "Daqui a 10 minutos nem te lembras do que viste.",
        "Scroll infinito, tempo finito.",
        "Isto é mesmo o mais importante agora?",
        "O teu eu de amanhã agradecia outra escolha.",
        "Ninguém no fim da vida pediu mais tempo no Instagram.",
        "Vais só ver uma coisa… como da última vez?",
        "Já viste isto tudo ontem. Nada mudou.",
        "Cada minuto aqui é um minuto que tiveste de suar para ganhar.",
        "Larga o telemóvel e faz uma coisa de que te orgulhes.",
    )

    /** Frases para agora: as mais importantes primeiro (treino, missões, Duolingo). */
    fun phrases(trainedToday: Boolean, missionsLeft: Int, duolingoLeft: Int): List<String> = listOfNotNull(
        if (!trainedToday) "Ainda não treinaste hoje. Vai treinar 💪 e ganhas mais minutos." else null,
        if (missionsLeft > 0) "Tens $missionsLeft ${if (missionsLeft == 1) "missão" else "missões"} por fazer. Faz uma primeiro." else null,
        if (duolingoLeft > 0) "Faltam $duolingoLeft min de Duolingo. Faz isso primeiro 🦉" else null,
    ) + GENERIC.shuffled()
}

/** Como acordaste: procura hábitos que te deixam com mais energia de manhã. */
object Insights {
    data class Finding(val label: String, val with: Double, val without: Double, val n: Int) {
        val diff get() = with - without
    }

    /** Precisa de pelo menos [MIN_EACH] manhãs com e sem cada hábito. */
    const val MIN_EACH = 3

    /**
     * [energy]: energia de 1 a 5 em cada manhã. [habits]: para cada hábito, os dias em que o fizeste.
     * Um hábito conta para a manhã seguinte (ex.: treinar na segunda → energia na terça).
     */
    fun findings(energy: Map<LocalDate, Long>, habits: Map<String, Set<LocalDate>>): List<Finding> =
        habits.mapNotNull { (label, days) ->
            val with = energy.filterKeys { it.minusDays(1) in days }.values
            val without = energy.filterKeys { it.minusDays(1) !in days }.values
            if (with.size < MIN_EACH || without.size < MIN_EACH) null
            else Finding(label, with.average(), without.average(), with.size + without.size)
        }.sortedByDescending { it.diff }

    /** Sono: manhãs com 7 h ou mais vs. menos. */
    fun sleepFinding(energy: Map<LocalDate, Long>, sleepMin: Map<LocalDate, Long>): Finding? {
        val both = energy.filterKeys { it in sleepMin }
        val with = both.filterKeys { (sleepMin[it] ?: 0) >= 7 * 60 }.values
        val without = both.filterKeys { (sleepMin[it] ?: 0) < 7 * 60 }.values
        if (with.size < MIN_EACH || without.size < MIN_EACH) return null
        return Finding("Dormir 7 h ou mais", with.average(), without.average(), both.size)
    }

    fun fmt(v: Double) = ((v * 10).roundToInt() / 10.0).toString().replace('.', ',')
}

/** Valores por semana (segunda a domingo), da primeira semana com dados até esta, com zeros pelo meio. */
object Weekly {
    fun of(log: Map<LocalDate, Long>, today: LocalDate): List<Pair<LocalDate, Long>> {
        if (log.isEmpty()) return emptyList()
        fun monday(d: LocalDate) = d.minusDays((d.dayOfWeek.value - 1).toLong())
        val sums = log.entries.groupBy({ monday(it.key) }, { it.value }).mapValues { it.value.sum() }
        val out = mutableListOf<Pair<LocalDate, Long>>()
        var w = sums.keys.minOrNull() ?: return emptyList()
        val last = monday(today)
        while (!w.isAfter(last)) { out += w to (sums[w] ?: 0L); w = w.plusWeeks(1) }
        return out
    }
}
