package pt.lockdown.app

/** Um sono gravado por uma app, já sem nada do Android (para dar para testar). [awake]: bocados acordado lá dentro. */
data class SleepSpan(
    val app: String,
    val start: Long,
    val end: Long,
    val awake: List<Pair<Long, Long>> = emptyList(),
    /** Tem fases do sono: foi um relógio a medir, não uma estimativa. */
    val stages: Boolean = false,
)

/** Uma noite: minutos a dormir e a hora a que acordou. */
data class SleepNight(val minutes: Int, val woke: Long) {
    fun encode() = "$minutes|$woke"

    /** Ainda é a "última noite"? Passadas [MAX_AGE_MS] já não diz nada sobre o cansaço de agora. */
    fun fresh(now: Long) = woke <= now && now - woke <= MAX_AGE_MS

    companion object {
        const val MAX_AGE_MS = 20 * 3_600_000L
        /** Uma sesta que acabou antes das 21:00 da véspera não é desta noite. */
        private const val EVENING_MS = 3 * 3_600_000L

        fun decode(s: String): SleepNight? {
            val f = s.split('|'); if (f.size != 2) return null
            return SleepNight(f[0].toIntOrNull() ?: return null, f[1].toLongOrNull() ?: return null)
        }

        /**
         * A noite que acabou no dia que começa em [midnight], ou null. Se várias apps a gravaram não se somam: fica a que
         * mediu fases do sono (a estimativa da outra costuma ser maior) e, entre iguais, a que contou mais.
         */
        fun of(spans: List<SleepSpan>, midnight: Long): SleepNight? =
            spans.filter { it.end > it.start && it.end > midnight - EVENING_MS }
                .groupBy { it.app }.values
                .mapNotNull { l -> night(l)?.takeIf { it.woke >= midnight }?.let { l.any { s -> s.stages } to it } }
                .maxWithOrNull(compareBy({ it.first }, { it.second.minutes }))?.second

        /** Uma app: o tempo dentro de algum sono e fora dos bocados acordado. */
        private fun night(l: List<SleepSpan>): SleepNight? {
            val awake = l.flatMap { it.awake }
            val asleep = (l.flatMap { listOf(it.start, it.end) } + awake.flatMap { listOf(it.first, it.second) })
                .distinct().sorted().zipWithNext()
                .filter { (a, b) -> l.any { a >= it.start && b <= it.end } && awake.none { a >= it.first && b <= it.second } }
            val minutes = (asleep.sumOf { it.second - it.first } / 60_000L).toInt()
            return if (minutes <= 0) null else SleepNight(minutes, asleep.last().second)
        }
    }
}
