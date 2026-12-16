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
        bankMs += earnMinutes * 60_000L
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
