package pt.lockdown.app

/**
 * Pontos do "Estou a fazer" (pedido do David, 17 dez): acabar mais depressa dá mais pontos, mas só com tempos
 * razoáveis. O "costume" é o tempo que costumas demorar nessa missão (mediana das últimas 5 vezes), por isso
 * escolher 60 min para meter a louça na máquina e acabar em 30 não dá nada a mais.
 */
object DoPoints {
    /** Acabar dentro do tempo escolhido (se o tempo for razoável). */
    const val ON_TIME = 30
    /** Máximo por acabar mais depressa do que o costume. */
    const val MAX_SPEED = 60
    /** Cada "+5 min" tira estes pontos. */
    const val MORE_PENALTY = 10
    const val HISTORY = 5
    /** Mais depressa do que isto (fração do costume) não conta: não deve ter ficado bem feito. */
    const val TOO_FAST = 0.4

    /** Minutos que costumas demorar (mediana das últimas vezes); null se ainda não há histórico. */
    fun typical(history: List<Int>): Int? {
        val h = history.takeLast(HISTORY).filter { it > 0 }.sorted()
        return if (h.isEmpty()) null else h[h.size / 2]
    }

    /** O tempo escolhido é razoável? Até 1,5× o costume (ou mais 5 min, para tarefas curtas). */
    fun reasonable(chosen: Int, typical: Int?): Boolean =
        typical == null || chosen <= maxOf(typical * 3 / 2, typical + 5)

    data class Result(val onTime: Int, val speed: Int) {
        val total get() = onTime + speed
    }

    /** [chosen]: minutos escolhidos; [actual]: minutos que demoraste; [extended]: pediste "+5 min". */
    fun of(chosen: Int, actual: Int, extended: Boolean, typical: Int?): Result {
        val fair = reasonable(chosen, typical)
        val onTime = if (!extended && actual <= chosen && fair) ON_TIME else 0
        val speed = if (typical != null && actual < typical && actual >= Math.ceil(typical * TOO_FAST))
            (MAX_SPEED * (typical - actual) / typical.toDouble()).toInt().coerceIn(0, MAX_SPEED) else 0
        return Result(onTime, speed)
    }

    /** Texto curto do que vale, para o ecrã de escolher o tempo. */
    fun hint(typical: Int?): String =
        if (typical == null) "Dentro do tempo: +$ON_TIME. Cada +5 min: −$MORE_PENALTY."
        else "Costumas demorar $typical min. Dentro do tempo: +$ON_TIME; mais depressa: até +$MAX_SPEED. Cada +5 min: −$MORE_PENALTY."
}
