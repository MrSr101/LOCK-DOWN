package pt.lockdown.app

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Ligações: outras apps do David (a Rota Curva é a primeira) mandam atividades e o LOCK Down dá pontos.
 * A outra app só diz o que fez; quanto vale é o LOCK Down que decide (tabela [TYPES]).
 * Formato da ligação: docs/LIGACOES.md.
 */
data class LinkType(
    val id: String,
    val emoji: String,
    val name: String,
    val pointsPerMin: Int,
    /** Máximo de minutos que contam por dia (para uma viagem esquecida ligada não dar pontos sem fim). */
    val maxMinPerDay: Int,
    /** Velocidade média em andamento aceite, quando a app manda os km. */
    val minKmh: Double,
    val maxKmh: Double,
) {
    val perHour get() = pointsPerMin * 60
}

/** Uma atividade que chegou de outra app. [minutes] = minutos em andamento. */
data class LinkReport(
    val pkg: String,
    val id: String,
    val type: String,
    val start: Long,
    val end: Long,
    val minutes: Int,
    val km: Double?,
) {
    val key get() = "$pkg/$id"
}

/** Uma atividade já contada (para não contar duas vezes). */
data class LinkDone(val key: String, val type: String, val start: Long, val end: Long, val minutes: Int, val points: Int)

object Links {
    /** 300 pontos por hora de mota, até 6 h por dia. */
    val TYPES = listOf(
        LinkType("mota", "🏍️", "Andar de mota", pointsPerMin = 5, maxMinPerDay = 6 * 60, minKmh = 8.0, maxKmh = 250.0),
    )

    fun type(id: String?) = TYPES.firstOrNull { it.id == id }

    const val PROTOCOL = 1
    private const val MIN = 60_000L
    private const val DAY = 24 * 60 * MIN
    const val MAX_AGE_DAYS = 7L
    const val MAX_SPAN_MIN = 12 * 60

    /** Respostas para a outra app. */
    const val ACCEPTED = "aceite"
    const val PENDING = "pendente"
    const val REPEATED = "repetida"
    const val INVALID = "invalida"
    const val OFF = "desligada"
    const val LIMIT = "limite"

    /** null = está tudo bem; senão, o motivo (em português, a outra app pode mostrar). */
    fun problem(r: LinkReport, now: Long): String? {
        val t = type(r.type) ?: return "tipo desconhecido: ${r.type}"
        if (r.id.isBlank() || r.id.length > 100) return "falta o id"
        if (r.end <= r.start) return "o fim é antes do início"
        if (r.end > now + 5 * MIN) return "acaba no futuro"
        if (r.start < now - MAX_AGE_DAYS * DAY) return "tem mais de $MAX_AGE_DAYS dias"
        val span = (r.end - r.start) / MIN
        if (span > MAX_SPAN_MIN) return "mais de ${MAX_SPAN_MIN / 60} h seguidas"
        if (r.minutes <= 0) return "sem minutos em andamento"
        if (r.minutes > span + 1) return "mais minutos do que o tempo entre o início e o fim"
        if (r.km != null) {
            if (r.km < 0 || r.km.isNaN()) return "km errados"
            val kmh = r.km / (r.minutes / 60.0)
            if (kmh < t.minKmh || kmh > t.maxKmh) return "velocidade média impossível (${kmh.toInt()} km/h)"
        }
        return null
    }

    /**
     * Minutos ainda por contar: tira a parte da atividade que se sobrepõe a outras do mesmo tipo já contadas
     * (a mesma viagem mandada por duas apps, ou mandada outra vez com outro id).
     */
    fun newMinutes(r: LinkReport, done: List<LinkDone>): Int {
        val overl = done.filter { it.type == r.type && it.start < r.end && it.end > r.start }
            .map { maxOf(it.start, r.start) to minOf(it.end, r.end) }
            .sortedBy { it.first }
        var covered = 0L
        var curS = -1L
        var curE = -1L
        for ((s, e) in overl) {
            if (s > curE) { covered += (curE - curS).coerceAtLeast(0); curS = s; curE = e }
            else if (e > curE) curE = e
        }
        covered += (curE - curS).coerceAtLeast(0)
        val span = r.end - r.start
        val free = 1.0 - covered.toDouble() / span
        return (r.minutes * free).toInt().coerceIn(0, r.minutes)
    }

    fun day(ms: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    /** Minutos deste tipo já contados no dia em que a atividade acabou. */
    fun minutesOnDay(type: String, day: LocalDate, done: List<LinkDone>, zone: ZoneId = ZoneId.systemDefault()) =
        done.filter { it.type == type && day(it.end, zone) == day }.sumOf { it.minutes }

    data class Credit(val minutes: Int, val points: Int, val status: String)

    /** Quanto dar a uma atividade válida de uma app aceite. */
    fun credit(r: LinkReport, done: List<LinkDone>, zone: ZoneId = ZoneId.systemDefault()): Credit {
        val t = type(r.type) ?: return Credit(0, 0, INVALID)
        if (done.any { it.key == r.key }) return Credit(0, 0, REPEATED)
        val fresh = newMinutes(r, done)
        if (fresh == 0) return Credit(0, 0, REPEATED)
        val left = (t.maxMinPerDay - minutesOnDay(r.type, day(r.end, zone), done, zone)).coerceAtLeast(0)
        val min = minOf(fresh, left)
        return if (min == 0) Credit(0, 0, LIMIT) else Credit(min, min * t.pointsPerMin, ACCEPTED)
    }

    /** Só guarda o que interessa (últimos dias) para as preferências não crescerem. */
    fun prune(done: List<LinkDone>, now: Long) = done.filter { it.end > now - (MAX_AGE_DAYS + 2) * DAY }.takeLast(200)

    // ---------- guardar em texto (sem org.json para os testes correrem fora do Android) ----------

    private fun clean(s: String) = s.replace('|', ' ').replace(';', ' ').replace('\n', ' ')

    fun encode(d: LinkDone) = listOf(clean(d.key), d.type, d.start, d.end, d.minutes, d.points).joinToString("|")
    fun decodeDone(s: String): LinkDone? {
        val f = s.split('|'); if (f.size != 6) return null
        return LinkDone(f[0], f[1], f[2].toLongOrNull() ?: return null, f[3].toLongOrNull() ?: return null,
            f[4].toIntOrNull() ?: return null, f[5].toIntOrNull() ?: return null)
    }

    fun encode(r: LinkReport) = listOf(clean(r.pkg), clean(r.id), r.type, r.start, r.end, r.minutes, r.km ?: "").joinToString("|")
    fun decodeReport(s: String): LinkReport? {
        val f = s.split('|'); if (f.size != 7) return null
        return LinkReport(f[0], f[1], f[2], f[3].toLongOrNull() ?: return null, f[4].toLongOrNull() ?: return null,
            f[5].toIntOrNull() ?: return null, f[6].toDoubleOrNull())
    }
}

/** Uma app ligada. state: "pendente" (à espera que aceites), "ligada" ou "desligada". */
data class LinkApp(val pkg: String, val name: String, val state: String, val points: Int, val last: Long, val types: Set<String>) {
    val on get() = state == ON
    val waiting get() = state == WAITING

    fun encode() = listOf(pkg, name.replace('|', ' ').replace(';', ' '), state, points, last, types.joinToString(",")).joinToString("|")

    companion object {
        const val WAITING = "pendente"
        const val ON = "ligada"
        const val OFF = "desligada"

        fun decode(s: String): LinkApp? {
            val f = s.split('|'); if (f.size != 6) return null
            return LinkApp(f[0], f[1], f[2], f[3].toIntOrNull() ?: 0, f[4].toLongOrNull() ?: 0L,
                f[5].split(',').filter { it.isNotBlank() }.toSet())
        }
    }
}
