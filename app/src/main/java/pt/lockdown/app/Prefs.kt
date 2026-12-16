package pt.lockdown.app

import android.content.Context
import android.content.SharedPreferences

/** Definições guardadas no telemóvel. */
class Prefs(ctx: Context) {
    private val p: SharedPreferences =
        ctx.applicationContext.getSharedPreferences("bloqueio", Context.MODE_PRIVATE)

    private fun bool(k: String, d: Boolean) = p.getBoolean(k, d)
    private fun int(k: String, d: Int) = p.getInt(k, d)
    private fun put(k: String, v: Boolean) = p.edit().putBoolean(k, v).apply()
    private fun put(k: String, v: Int) = p.edit().putInt(k, v).apply()
    private fun put(k: String, v: String?) = p.edit().putString(k, v).apply()

    var alarmEnabled: Boolean
        get() = bool("alarmEnabled", false)
        set(v) = put("alarmEnabled", v)
    var hour: Int
        get() = int("hour", 7)
        set(v) = put("hour", v)
    var minute: Int
        get() = int("minute", 0)
        set(v) = put("minute", v)

    /** Dias da semana, 1 = segunda … 7 = domingo. */
    var days: Set<Int>
        get() = (p.getString("days", "1,2,3,4,5") ?: "")
            .split(',').mapNotNull { it.trim().toIntOrNull() }.toSet()
        set(v) = put("days", v.sorted().joinToString(","))

    /** 0 = fácil, 1 = médio, 2 = difícil. */
    var difficulty: Int
        get() = int("difficulty", 1)
        set(v) = put("difficulty", v.coerceIn(0, 2))

    /** Quantos desafios de ecrã (além dos agachamentos). */
    var challengeCount: Int
        get() = int("challengeCount", 2)
        set(v) = put("challengeCount", v.coerceIn(0, 5))

    var types: Set<String>
        get() = (p.getString("types", DEFAULT_TYPES) ?: "")
            .split(',').filter { it in ALL_TYPES }.toSet()
        set(v) = put("types", v.joinToString(","))

    var squatsOn: Boolean
        get() = bool("squatsOn", true)
        set(v) = put("squatsOn", v)
    var squatReps: Int
        get() = int("squatReps", 15)
        set(v) = put("squatReps", v.coerceIn(3, 60))

    /** Quanto o telemóvel tem de descer em cada agachamento, em cm. */
    var squatDepthCm: Int
        get() = int("squatDepthCm", 25)
        set(v) = put("squatDepthCm", v.coerceIn(15, 45))

    /** Confirmação de que continuas acordado, X minutos depois de desligar. */
    var checkInOn: Boolean
        get() = bool("checkInOn", true)
        set(v) = put("checkInOn", v)
    var checkInMinutes: Int
        get() = int("checkInMinutes", 10)
        set(v) = put("checkInMinutes", v.coerceIn(3, 30))

    /** Verdadeiro enquanto um alarme está a tocar (sobrevive a reinícios). */
    var ringing: Boolean
        get() = bool("ringing", false)
        set(v) = put("ringing", v)
    var ringingMode: String?
        get() = p.getString("ringingMode", null)
        set(v) = put("ringingMode", v)

    // ---------- Tempo ganho com treinos ----------

    /** Minutos de Instagram/Facebook/TikTok ganhos e ainda não gastos (em milissegundos). */
    var bankMs: Long
        get() = p.getLong("bankMs", 0L)
        set(v) = p.edit().putLong("bankMs", v.coerceIn(0L, MAX_BANK_MS)).apply()

    /** Quantos agachamentos vale um treino e quantos minutos dá. */
    var earnReps: Int
        get() = int("earnReps", 20)
        set(v) = put("earnReps", v.coerceIn(5, 100))
    var earnMinutes: Int
        get() = int("earnMinutes", 15)
        set(v) = put("earnMinutes", v.coerceIn(5, 30))

    /** 10 pontos = 1 minuto. */
    fun addPoints(points: Int) {
        bankMs += points * 6_000L
        pointsDay = today()
        put("pointsToday", pointsToday + points)
    }
    private var pointsDay: String?
        get() = p.getString("pointsDay", null)
        set(v) = put("pointsDay", v)
    val pointsToday: Int
        get() = if (pointsDay == today()) int("pointsToday", 0) else 0

    // ---------- Health Connect ----------

    /** Quando ligaste o Health Connect: treinos anteriores não contam. */
    var healthSince: Long
        get() = p.getLong("healthSince", 0L)
        set(v) = p.edit().putLong("healthSince", v).apply()
    var lastHealthSync: Long
        get() = p.getLong("lastHealthSync", 0L)
        set(v) = p.edit().putLong("lastHealthSync", v).apply()
    var healthProcessed: Set<String>
        get() = p.getStringSet("healthProcessed", emptySet()) ?: emptySet()
        set(v) = p.edit().putStringSet("healthProcessed", v.toList().takeLast(300).toSet()).apply()

    // ---------- Ginásio ----------

    var gymLat: Double
        get() = java.lang.Double.longBitsToDouble(p.getLong("gymLat", java.lang.Double.doubleToLongBits(Double.NaN)))
        set(v) = p.edit().putLong("gymLat", java.lang.Double.doubleToLongBits(v)).apply()
    var gymLon: Double
        get() = java.lang.Double.longBitsToDouble(p.getLong("gymLon", java.lang.Double.doubleToLongBits(Double.NaN)))
        set(v) = p.edit().putLong("gymLon", java.lang.Double.doubleToLongBits(v)).apply()
    val hasGym get() = !gymLat.isNaN() && !gymLon.isNaN()

    /** Hora a que entraste no ginásio (0 = não estás lá). */
    var gymEnter: Long
        get() = p.getLong("gymEnter", 0L)
        set(v) = p.edit().putLong("gymEnter", v).apply()

    /** Últimas idas ao ginásio, "início:fim:pontos" separadas por ";". */
    private var gymVisits: List<Triple<Long, Long, Int>>
        get() = (p.getString("gymVisits", "") ?: "").split(';').mapNotNull {
            val f = it.split(':'); if (f.size != 3) null
            else Triple(f[0].toLongOrNull() ?: return@mapNotNull null, f[1].toLongOrNull() ?: return@mapNotNull null,
                f[2].toIntOrNull() ?: return@mapNotNull null)
        }
        set(v) = put("gymVisits", v.takeLast(10).joinToString(";") { "${it.first}:${it.second}:${it.third}" })

    fun addGymVisit(start: Long, end: Long, points: Int) { gymVisits = gymVisits + Triple(start, end, points) }

    /** Pontos já dados por idas ao ginásio que se sobrepõem a este intervalo. */
    fun gymPointsOverlapping(start: Long, end: Long): Int =
        gymVisits.filter { it.first < end && it.second > start }.sumOf { it.third }

    // ---------- Sequências (motivação) ----------

    var workoutsDay: String?
        get() = p.getString("workoutsDay", null)
        set(v) = put("workoutsDay", v)
    var workoutsToday: Int
        get() = if (workoutsDay == today()) int("workoutsToday", 0) else 0
        set(v) { workoutsDay = today(); put("workoutsToday", v) }
    var totalSquats: Int
        get() = int("totalSquats", 0)
        set(v) = put("totalSquats", v)

    var wakeStreak: Int
        get() {
            val last = p.getString("lastWakeDay", null) ?: return 0
            val d = java.time.LocalDate.parse(last)
            return if (d >= java.time.LocalDate.now().minusDays(1)) int("wakeStreak", 0) else 0
        }
        private set(v) = put("wakeStreak", v)

    /** Regista que acordaste com o alarme hoje e devolve a sequência de dias. */
    fun recordWake(): Int {
        val today = java.time.LocalDate.now()
        val last = p.getString("lastWakeDay", null)?.let { java.time.LocalDate.parse(it) }
        val streak = when (last) {
            today -> wakeStreak
            today.minusDays(1) -> wakeStreak + 1
            else -> 1
        }
        put("lastWakeDay", today.toString())
        wakeStreak = streak
        return streak
    }

    /** Regista um treino e devolve o novo saldo, em minutos. */
    fun recordWorkout(reps: Int): Int {
        workoutsToday = workoutsToday + 1
        totalSquats += reps
        addPoints(earnMinutes * 10)
        return (bankMs / 60_000L).toInt()
    }

    private fun today() = java.time.LocalDate.now().toString()

    companion object {
        /** No máximo 1 hora guardada, para não dar para juntar uma tarde inteira. */
        const val MAX_BANK_MS = 60 * 60_000L

        const val CONTAS = "contas"
        const val MEMORIA = "memoria"
        const val FRASE = "frase"
        const val ORDEM = "ordem"
        val ALL_TYPES = listOf(CONTAS, MEMORIA, FRASE, ORDEM)
        const val DEFAULT_TYPES = "contas,memoria,frase,ordem"
    }
}
