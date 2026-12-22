package pt.lockdown.app

/** Um registo de calorias do Health Connect, já sem nada do Android (para dar para testar). */
data class CalSpan(
    val start: Long,
    val end: Long,
    val kcal: Double,
    /** App que o escreveu (Google Health, Samsung Health…). */
    val app: String,
    /** true = calorias ativas; false = totais (com o gasto em repouso lá dentro). */
    val active: Boolean,
    /** Escrito à mão (não foi medido). */
    val manual: Boolean = false,
)

/**
 * Contas do esforço a partir dos registos em bruto. Não se usa a soma do próprio Health Connect porque ela só olha
 * para a app que estiver em primeiro lugar na lista de prioridades: com a Samsung Health à frente, as 1000 kcal da
 * Fitbit desapareciam (David, 22 dez: "continua sem funcionar").
 */
object Effort {
    /** Gasto em repouso aproximado (kcal por minuto), para quando só há calorias totais. */
    const val REST = 1.2
    const val SLICE_MS = 15 * 60_000L
    /** Fatia de esforço a sério: ≈ 5 kcal/min acima do repouso (correr, futebol, bicicleta). */
    const val STRONG_KCAL = 75.0
    /** Fatia ao lado de um esforço que ainda conta (o começo e o fim do jogo). */
    private const val EDGE_KCAL = 20.0
    /** Pelo menos 2 fatias fortes (30 min). */
    private const val MIN_STRONG = 2

    data class Run(val start: Long, val end: Long, val kcal: Int)

    /** Calorias acima do repouso entre [a] e [b]. Se várias apps mediram, fica a que mediu mais (nunca se somam). */
    fun kcal(spans: List<CalSpan>, a: Long, b: Long): Double =
        spans.filter { it.start < b && it.end > a && it.end > it.start }
            .groupBy { it.app to it.active }
            .maxOfOrNull { (k, l) -> group(l, a, b, k.second) } ?: 0.0

    /** Uma app e um tipo: onde dois registos se sobrepõem conta o mais alto, não os dois. */
    private fun group(l: List<CalSpan>, a: Long, b: Long, active: Boolean): Double {
        val cuts = (l.flatMap { listOf(it.start, it.end) } + a + b).map { it.coerceIn(a, b) }.distinct().sorted()
        var sum = 0.0
        for (i in 0 until cuts.size - 1) {
            val x = cuts[i]; val y = cuts[i + 1]
            val rate = l.filter { it.start <= x && it.end >= y }.maxOfOrNull { it.kcal / (it.end - it.start) } ?: continue
            sum += rate * (y - x) - (if (active) 0.0 else REST * (y - x) / 60_000.0)
        }
        return sum.coerceAtLeast(0.0)
    }

    /** Minutos entre [a] e [b] com calorias de alguma app. */
    fun covered(spans: List<CalSpan>, a: Long, b: Long): Int {
        var at = a
        var ms = 0L
        for (s in spans.filter { it.start < b && it.end > a }.sortedBy { it.start }) {
            val x = maxOf(s.start, at); val y = minOf(s.end, b)
            if (y > x) { ms += y - x; at = y }
        }
        return (ms / 60_000L).toInt()
    }

    /** Já chegaram as calorias até ao fim ([b]) de um treino que começou em [a]? (a Fitbit manda-as aos bocados) */
    fun complete(spans: List<CalSpan>, a: Long, b: Long, now: Long): Boolean =
        spans.any { it.start >= b - 2 * 60_000L } ||                                      // já há dados de depois
            spans.any { kotlin.math.abs(it.start - a) < 60_000L && it.end >= b - 60_000L } || // as calorias do próprio treino
            (now - b > 60 * 60_000L && spans.any { it.end >= b })

    /**
     * Esforços a sério entre [from] e [to] (alinhados a 15 min), sem precisar de treino gravado. Aceita uma fatia fraca
     * pelo meio (o intervalo do jogo) e junta a fatia de cada ponta.
     */
    fun runs(spans: List<CalSpan>, from: Long, to: Long): List<Run> {
        val n = ((to - from) / SLICE_MS).toInt()
        if (n <= 0) return emptyList()
        val real = spans.filter { !it.manual }.sortedBy { it.start }
        val longest = real.maxOfOrNull { it.end - it.start } ?: return emptyList()
        // Só os registos à volta de cada fatia (sem isto, 7 dias minuto a minuto demoravam).
        val starts = LongArray(real.size) { real[it].start }
        val v = DoubleArray(n) { i ->
            val a = from + i * SLICE_MS; val b = a + SLICE_MS
            var lo = starts.binarySearch(a - longest).let { if (it < 0) -it - 1 else it }
            while (lo > 0 && starts[lo - 1] >= a - longest) lo--
            var hi = lo
            while (hi < real.size && starts[hi] < b) hi++
            if (hi > lo) kcal(real.subList(lo, hi), a, b) else 0.0
        }
        val out = mutableListOf<Run>()
        var i = 0
        while (i < n) {
            if (v[i] < STRONG_KCAL) { i++; continue }
            var last = i
            var strong = 1
            var k = i + 1
            while (k < n && k - last <= 2) { if (v[k] >= STRONG_KCAL) { last = k; strong++ }; k++ }
            var x = i; var y = last
            if (x > 0 && v[x - 1] >= EDGE_KCAL && (out.lastOrNull()?.end ?: 0L) <= from + (x - 1) * SLICE_MS) x--
            if (y < n - 1 && v[y + 1] >= EDGE_KCAL) y++
            if (strong >= MIN_STRONG) out += Run(from + x * SLICE_MS, from + (y + 1) * SLICE_MS, (x..y).sumOf { v[it] }.toInt())
            i = maxOf(last, y) + 1
        }
        return out
    }
}
