package pt.lockdown.app

import java.time.LocalDate
import kotlin.math.roundToInt

/** Níveis: sobes com os pontos que ganhas (gastar na loja não te faz descer). */
object Levels {
    val NAMES = listOf("Iniciante", "Desperto", "Focado", "Disciplinado", "Imparável", "Máquina", "Lenda", "Mito",
        "Titã", "Imortal")

    /**
     * Pontos para passar do nível [level] ao seguinte: 15 000 × nível^1,5 (arredondado a 1000).
     * David, 18 dez: "8500 para subir é muito pouco, em 2 dias estou no nível 2". Agora: nível 2 = 15 mil,
     * nível 3 = mais 42 mil, nível 5 ≈ 255 mil no total, nível 10 ≈ 1,7 milhões (mais de um ano).
     */
    fun need(level: Int): Int {
        val l = level.coerceAtLeast(1).toDouble()
        return ((15_000 * Math.pow(l, 1.5) / 1000).roundToInt() * 1000).coerceAtLeast(15_000)
    }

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
 * Tempo esperado = pontos do nível ÷ o teu ritmo (média por dia desde que usas a app, até 14 dias; pelo menos 1000,
 * o mínimo de um dia com as missões feitas). No tempo esperado: 10%. Duas vezes mais depressa: 25%. Mais devagar:
 * menos, mas nunca zero. Antes os dias sem a app contavam como 0 e davam esperas de 22 dias (David, 18 dez).
 */
object LevelDiscount {
    const val ON_TIME = 10
    const val MIN_RATE = 1000
    const val MAX_RATE = 50_000
    private const val DAY_MS = 86_400_000.0

    data class Result(val percent: Int, val actualDays: Double, val expectedDays: Double)

    /** Pontos por dia esperados: a tua média dos 14 dias antes de hoje. */
    fun rate(daily: Map<LocalDate, Long>, today: LocalDate): Int {
        // Só os dias desde o primeiro com pontos (os dias antes de teres a app não contam como zero).
        val first = daily.filter { it.value > 0 }.keys.minOrNull() ?: return MIN_RATE
        val days = (1L..14L).map { today.minusDays(it) }.filter { !it.isBefore(first) }
        if (days.isEmpty()) return MIN_RATE
        val sum = days.sumOf { (daily[it] ?: 0L).coerceAtLeast(0L) }
        return (sum / days.size).toInt().coerceIn(MIN_RATE, MAX_RATE)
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

/**
 * Uma medalha com 12 graus (pedido do David, 17 dez): de Plástico a Godlike.
 * [goals]: o valor a atingir em cada grau. [how]: frase para um objetivo.
 */
class Medal(
    val id: String, val emoji: String, val name: String, val goals: List<Int>,
    val how: (Int) -> String, val value: (Stats) -> Int,
) {
    /** Grau atual: -1 = nenhum, 0 = Plástico … 11 = Godlike. */
    fun tier(s: Stats): Int = goals.indexOfLast { value(s) >= it }
}

object Medals {
    val TIERS = listOf("Plástico", "Madeira", "Bronze", "Prata", "Ouro", "Platina", "Esmeralda", "Rubi", "Diamante",
        "Master", "Grandmaster", "Godlike")
    val MAX = TIERS.size - 1
    const val LUCK = "surpresa"
    /** Cupão da medalha "Sorte grande" em cada grau: Master 50%, Grandmaster 75%, Godlike 100% (null = nenhum). */
    fun luckCoupon(tier: Int): Int? = when (tier) { 9 -> 50; 10 -> 75; 11 -> 100; else -> null }

    /** Com 1 surpresa em cada 100 missões, 15 dão o mesmo trabalho que 300 davam com 1 em cada 5. */
    private val LUCK_GOALS = listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 12, 15)
    private val LUCK_OLD = listOf(2, 5, 10, 15, 25, 40, 60, 80, 100, 150, 200, 300)
    /** Surpresas do tempo de 1 em 5 na conta nova: fica no grau que já tinha, sem ganhar graus nem cupões. */
    fun luckFromOld(n: Int): Int = LUCK_GOALS.getOrElse(LUCK_OLD.indexOfLast { n >= it }) { 0 }

    private val STREAK = listOf(3, 7, 14, 21, 30, 45, 60, 90, 120, 180, 270, 365)

    private fun n(v: Int) = String.format(java.util.Locale.forLanguageTag("pt-PT"), "%,d", v)

    val ALL = listOf(
        Medal("treinos", "💪", "Treinos", listOf(5, 15, 30, 60, 100, 175, 250, 365, 500, 750, 1000, 1500),
            { if (it == 1) "Faz o teu primeiro treino." else "${n(it)} treinos no total." }) { it.workouts },
        Medal("fogo", "🔥", "Sequência de treino", STREAK,
            { "$it dias seguidos a treinar." }) { it.bestWorkout },
        Medal("acordar", "☀️", "Acordar à primeira", STREAK,
            { if (it == 1) "Acorda à primeira, sem adiar." else "$it dias seguidos a acordar à primeira." }) { it.bestWake },
        Medal("noite", "🌙", "Sono a sério", STREAK,
            { if (it == 1) "Uma noite com o telemóvel a carregar longe da cama."
              else "$it noites seguidas com o telemóvel a carregar longe da cama." }) { it.bestNight },
        Medal("missoes", "✅", "Dias completos", listOf(3, 10, 21, 40, 60, 100, 150, 200, 300, 400, 550, 730),
            { if (it == 1) "Faz todas as missões de um dia." else "$it dias com todas as missões feitas." }) { it.bonusDays },
        Medal("foco", "🎯", "Foco", listOf(120, 300, 600, 1200, 2400, 4800, 7200, 12000, 18000, 30000, 45000, 60000),
            { if (it < 60) "$it min de foco no total." else "${n(it / 60)} h de foco no total." }) { it.focusMinutes },
        Medal("duo", "🦉", "Duolingo", listOf(7, 30, 60, 100, 150, 200, 300, 400, 500, 750, 1000, 1500),
            { if (it == 1) "Faz o Duolingo de um dia." else "Duolingo feito em $it dias." }) { it.duoDays },
        Medal("agach", "🦵", "Agachamentos", listOf(100, 500, 1000, 2500, 5000, 10000, 20000, 35000, 50000, 75000, 100000, 200000),
            { "${n(it)} agachamentos no total." }) { it.squats },
        Medal("resistir", "🛡️", "Resistente", listOf(5, 15, 30, 60, 100, 200, 350, 500, 750, 1000, 1500, 2500),
            { if (it == 1) "Desiste uma vez de abrir uma app na pausa consciente."
              else "Desiste ${n(it)} vezes de abrir uma app na pausa consciente." }) { it.resisted },
        Medal("pontos", "⭐", "Pontos", listOf(5000, 15000, 30000, 60000, 100000, 200000, 350000, 500000, 750000, 1000000,
            1500000, 3000000), { "${n(it)} pontos ganhos no total." }) { it.totalPoints },
        Medal("nivel", "👑", "Nível", listOf(3, 4, 5, 6, 8, 10, 12, 14, 16, 18, 20, 25),
            { "Chega ao nível $it." }) { it.level },
        Medal("leitura", "📚", "Leitura", listOf(50, 150, 300, 600, 1000, 2000, 3500, 5000, 7500, 10000, 15000, 25000),
            { "${n(it)} páginas lidas (com resumo)." }) { it.pages },
        Medal("passos", "🪜", "Passo a passo", listOf(25, 75, 150, 300, 600, 1000, 1750, 2500, 4000, 6000, 9000, 15000),
            { "${n(it)} passos de missões feitos." }) { it.steps },
        Medal("surpresa", "🎁", "Sorte grande", LUCK_GOALS,
            { if (it == 1) "Apanha uma recompensa surpresa." else "Apanha $it recompensas surpresa." }) { it.surprises },
    )

    /** Graus que subiram: (medalha, grau novo) para cada medalha acima do que está em [have]. */
    fun upgrades(s: Stats, have: Map<String, Int>): List<Pair<Medal, Int>> =
        ALL.mapNotNull { m -> m.tier(s).takeIf { it > (have[m.id] ?: -1) }?.let { m to it } }

    /** "12 de 14 dias": quanto falta para o grau seguinte. */
    fun progress(m: Medal, s: Stats): Pair<Int, Int>? {
        val t = m.tier(s)
        return if (t >= MAX) null else m.value(s) to m.goals[t + 1]
    }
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
