package pt.lockdown.app

import android.content.Context
import android.content.SharedPreferences
import java.time.LocalDate

/** Um despertador. Dias: 1 = segunda … 7 = domingo. */
data class AlarmDef(
    val id: Int,
    val hour: Int,
    val minute: Int,
    val days: Set<Int>,
    val enabled: Boolean,
    val label: String,
) {
    fun encode() = listOf(id, hour, minute, days.sorted().joinToString(","), if (enabled) 1 else 0,
        label.replace("|", " ").replace(";", " ")).joinToString("|")

    companion object {
        fun decode(s: String): AlarmDef? {
            val f = s.split('|')
            if (f.size < 6) return null
            return AlarmDef(
                f[0].toIntOrNull() ?: return null, f[1].toIntOrNull() ?: return null, f[2].toIntOrNull() ?: return null,
                f[3].split(',').mapNotNull { it.toIntOrNull() }.toSet(), f[4] == "1", f[5],
            )
        }
    }
}

/** Um período que já deu pontos (ginásio, treino caseiro, treino do relógio). */
data class Credit(val start: Long, val end: Long, val points: Int)

/** Treino caseiro acabado, à espera das calorias da Fitbit. */
data class PendingWorkout(val start: Long, val end: Long)

/** Definições guardadas no telemóvel. */
class Prefs(ctx: Context) {
    private val p: SharedPreferences =
        ctx.applicationContext.getSharedPreferences("bloqueio", Context.MODE_PRIVATE)

    private fun bool(k: String, d: Boolean) = p.getBoolean(k, d)
    private fun int(k: String, d: Int) = p.getInt(k, d)
    private fun long(k: String, d: Long = 0L) = p.getLong(k, d)
    private fun str(k: String) = p.getString(k, null)
    private fun put(k: String, v: Boolean) = p.edit().putBoolean(k, v).apply()
    private fun put(k: String, v: Int) = p.edit().putInt(k, v).apply()
    private fun put(k: String, v: Long) = p.edit().putLong(k, v).apply()
    private fun put(k: String, v: String?) = p.edit().putString(k, v).apply()

    // ---------- Despertadores ----------

    var alarms: List<AlarmDef>
        get() {
            val raw = str("alarms")
            if (raw == null) {
                // primeira versão tinha um só alarme
                val old = AlarmDef(1, int("hour", 7), int("minute", 0),
                    (str("days") ?: "1,2,3,4,5").split(',').mapNotNull { it.toIntOrNull() }.toSet(),
                    bool("alarmEnabled", false), "")
                return listOf(old)
            }
            return raw.split(';').mapNotNull { AlarmDef.decode(it) }
        }
        set(v) = put("alarms", v.joinToString(";") { it.encode() })

    fun saveAlarm(a: AlarmDef) {
        val list = alarms.toMutableList()
        val i = list.indexOfFirst { it.id == a.id }
        if (i >= 0) list[i] = a else list.add(a)
        alarms = list.sortedWith(compareBy({ it.hour }, { it.minute }))
    }

    fun deleteAlarm(id: Int) { alarms = alarms.filter { it.id != id } }

    fun newAlarmId() = (alarms.maxOfOrNull { it.id } ?: 0) + 1

    // ---------- Desafios ----------

    /** 0 = fácil, 1 = médio, 2 = difícil. */
    var difficulty: Int
        get() = int("difficulty", 1)
        set(v) = put("difficulty", v.coerceIn(0, 2))

    /** Quantos desafios de ecrã (além dos agachamentos). */
    var challengeCount: Int
        get() = int("challengeCount", 2)
        set(v) = put("challengeCount", v.coerceIn(0, 5))

    var types: Set<String>
        get() = (str("types") ?: DEFAULT_TYPES).split(',').filter { it in ALL_TYPES }.toSet()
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
        get() = str("ringingMode")
        set(v) = put("ringingMode", v)

    // ---------- Apps bloqueadas ----------

    var blockedApps: Set<String>
        get() = p.getStringSet("blockedApps", null) ?: BlockRules.DEFAULT_PACKAGES
        set(v) = p.edit().putStringSet("blockedApps", v).apply()

    /** Apps tiradas da lista: continuam bloqueadas até esta hora. */
    var pendingRemovals: Map<String, Long>
        get() = (str("pendingRemovals") ?: "").split(';').mapNotNull {
            val f = it.split('='); if (f.size == 2) f[0] to (f[1].toLongOrNull() ?: 0L) else null
        }.toMap()
        set(v) = put("pendingRemovals", v.entries.joinToString(";") { "${it.key}=${it.value}" })

    /** Apps bloqueadas agora (inclui as que ainda estão nas 24 h de espera). */
    fun effectiveBlocked(now: Long = System.currentTimeMillis()): Set<String> {
        val pending = pendingRemovals
        val still = pending.filterValues { it > now }
        if (still.size != pending.size) pendingRemovals = still
        return blockedApps + still.keys
    }

    fun setBlocked(pkg: String, on: Boolean) {
        if (on) {
            blockedApps = blockedApps + pkg
            pendingRemovals = pendingRemovals - pkg
        } else if (pkg in blockedApps) {
            blockedApps = blockedApps - pkg
            pendingRemovals = pendingRemovals + (pkg to System.currentTimeMillis() + REMOVAL_DELAY_MS)
        }
    }

    // ---------- Pontos e minutos ----------

    /** Minutos ganhos e ainda não gastos (em milissegundos). Sem máximo. */
    var bankMs: Long
        get() = long("bankMs")
        set(v) = put("bankMs", v.coerceAtLeast(0L))

    /** 10 pontos = 1 minuto. */
    fun addPoints(points: Int) {
        bankMs += points * 6_000L
        val today = today()
        val before = if (str("pointsDay") == today) int("pointsToday", 0) else 0
        put("pointsDay", today)
        put("pointsToday", before + points)
        put("totalPoints", totalPoints + points)
    }
    val pointsToday: Int
        get() = if (str("pointsDay") == today()) int("pointsToday", 0) else 0
    val totalPoints: Int
        get() = int("totalPoints", 0)

    // ---------- Treino caseiro ----------

    var boxingMinutes: Int
        get() = int("boxingMinutes", 10)
        set(v) = put("boxingMinutes", v.coerceIn(0, 60))
    var pushUps: Int
        get() = int("pushUps", 100)
        set(v) = put("pushUps", v.coerceIn(0, 500))
    var sitUps: Int
        get() = int("sitUps", 50)
        set(v) = put("sitUps", v.coerceIn(0, 500))
    var homeSquats: Int
        get() = int("homeSquats", 100)
        set(v) = put("homeSquats", v.coerceIn(0, 500))

    var pendingWorkouts: List<PendingWorkout>
        get() = (str("pendingWorkouts") ?: "").split(';').mapNotNull {
            val f = it.split(':')
            if (f.size == 2) PendingWorkout(f[0].toLongOrNull() ?: return@mapNotNull null, f[1].toLongOrNull() ?: return@mapNotNull null)
            else null
        }
        set(v) = put("pendingWorkouts", v.joinToString(";") { "${it.start}:${it.end}" })

    // ---------- Health Connect ----------

    /** Quando ligaste o Health Connect: treinos anteriores não contam. */
    var healthSince: Long
        get() = long("healthSince")
        set(v) = put("healthSince", v)
    var lastHealthSync: Long
        get() = long("lastHealthSync")
        set(v) = put("lastHealthSync", v)
    var healthProcessed: Set<String>
        get() = p.getStringSet("healthProcessed", emptySet()) ?: emptySet()
        set(v) = p.edit().putStringSet("healthProcessed", v.toList().takeLast(300).toSet()).apply()

    // ---------- Ginásio ----------

    var gymLat: Double
        get() = java.lang.Double.longBitsToDouble(long("gymLat", java.lang.Double.doubleToLongBits(Double.NaN)))
        set(v) = put("gymLat", java.lang.Double.doubleToLongBits(v))
    var gymLon: Double
        get() = java.lang.Double.longBitsToDouble(long("gymLon", java.lang.Double.doubleToLongBits(Double.NaN)))
        set(v) = put("gymLon", java.lang.Double.doubleToLongBits(v))
    val hasGym get() = !gymLat.isNaN() && !gymLon.isNaN()

    /** Hora a que entraste no ginásio (0 = não estás lá). */
    var gymEnter: Long
        get() = long("gymEnter")
        set(v) = put("gymEnter", v)

    // ---------- Pontos já dados (para não contar o mesmo treino duas vezes) ----------

    private var credits: List<Credit>
        get() = (str("credits") ?: "").split(';').mapNotNull {
            val f = it.split(':'); if (f.size != 3) null
            else Credit(f[0].toLongOrNull() ?: return@mapNotNull null, f[1].toLongOrNull() ?: return@mapNotNull null,
                f[2].toIntOrNull() ?: return@mapNotNull null)
        }
        set(v) = put("credits", v.takeLast(30).joinToString(";") { "${it.start}:${it.end}:${it.points}" })

    fun addCredit(start: Long, end: Long, points: Int) { credits = credits + Credit(start, end, points) }

    /** Pontos já dados por períodos que se sobrepõem a este intervalo. */
    fun creditedOverlapping(start: Long, end: Long): Int =
        credits.filter { it.start < end && it.end > start }.sumOf { it.points }

    // ---------- Emergência ----------

    var contactName: String?
        get() = str("contactName")
        set(v) = put("contactName", v)
    var contactNumber: String?
        get() = str("contactNumber")
        set(v) = put("contactNumber", v)
    var codeHash: String?
        get() = str("codeHash")
        set(v) = put("codeHash", v)
    var codeExpires: Long
        get() = long("codeExpires")
        set(v) = put("codeExpires", v)
    var lastCodeSent: Long
        get() = long("lastCodeSent")
        set(v) = put("lastCodeSent", v)

    /** Até quando está tudo em pausa por emergência. */
    var pausedUntil: Long
        get() = long("pausedUntil")
        set(v) = put("pausedUntil", v)
    val paused get() = System.currentTimeMillis() < pausedUntil

    // ---------- Duolingo ----------
    // Ligar ou subir conta já; desligar ou baixar só conta a partir de amanhã (para não fugires hoje).

    private fun effective(key: String, default: Int): Int {
        val changeDay = str("${key}Day")
        val next = p.getInt("${key}Next", Int.MIN_VALUE)
        if (changeDay != null && next != Int.MIN_VALUE && LocalDate.parse(changeDay) < LocalDate.now()) {
            p.edit().putInt(key, next).remove("${key}Next").remove("${key}Day").apply()
            return next
        }
        return int(key, default)
    }

    private fun change(key: String, default: Int, v: Int) {
        if (v >= effective(key, default)) {
            p.edit().putInt(key, v).remove("${key}Next").remove("${key}Day").apply()
        } else {
            p.edit().putInt("${key}Next", v).putString("${key}Day", LocalDate.now().toString()).apply()
        }
    }

    /** Alteração à espera de amanhã, se houver. */
    fun pendingDuolingo(): Int? = p.getInt("duoMinNext", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE && str("duoMinDay") != null }

    var duolingoMinutes: Int
        get() = effective("duoMin", 10)
        set(v) = change("duoMin", 10, v.coerceIn(0, 60))
    val duolingoOn get() = duolingoMinutes > 0

    var lastUpdateCheck: Long
        get() = long("lastUpdateCheck")
        set(v) = put("lastUpdateCheck", v)

    // ---------- Sequências (motivação) ----------

    var workoutsToday: Int
        get() = if (str("workoutsDay") == today()) int("workoutsToday", 0) else 0
        set(v) { put("workoutsDay", today()); put("workoutsToday", v) }
    var totalSquats: Int
        get() = int("totalSquats", 0)
        set(v) = put("totalSquats", v)

    private fun dates(key: String): Set<LocalDate> =
        (p.getStringSet(key, emptySet()) ?: emptySet()).mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.toSet()

    private fun saveDates(key: String, v: Set<LocalDate>) {
        val keep = v.filter { it >= LocalDate.now().minusDays(400) }.map { it.toString() }.toSet()
        p.edit().putStringSet(key, keep).apply()
    }

    /** Dias em que treinaste (treino caseiro, relógio ou ginásio). */
    val workoutDays: Set<LocalDate> get() = dates("workoutDays")

    /** Dias em que acordaste à primeira (desligaste o alarme e passaste a confirmação). */
    val wakeDays: Set<LocalDate> get() = dates("wakeDays")

    val workoutStreak get() = Streaks.current(workoutDays)
    val wakeStreak get() = Streaks.current(wakeDays)
    val bestWorkoutStreak get() = maxOf(Streaks.best(workoutDays), int("bestWorkoutStreak", 0))
    val bestWakeStreak get() = maxOf(Streaks.best(wakeDays), int("bestWakeStreak", 0))
    val trainedToday get() = LocalDate.now() in workoutDays

    /** Regista um treino acabado a [endMillis]. */
    fun markWorkout(endMillis: Long) {
        val day = java.time.Instant.ofEpochMilli(endMillis).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        if (day == LocalDate.now()) workoutsToday = workoutsToday + 1
        saveDates("workoutDays", workoutDays + day)
        put("bestWorkoutStreak", bestWorkoutStreak)
    }

    /** Regista que acordaste com o alarme hoje e devolve a sequência de dias. */
    fun recordWake(): Int {
        saveDates("wakeDays", wakeDays + LocalDate.now())
        put("bestWakeStreak", bestWakeStreak)
        return wakeStreak
    }

    /** Voltaste a adormecer (não respondeste à confirmação): hoje já não conta como "à primeira". */
    fun loseWakeToday() = saveDates("wakeDays", wakeDays - LocalDate.now())

    private fun today() = LocalDate.now().toString()

    companion object {
        const val CONTAS = "contas"
        const val MEMORIA = "memoria"
        const val FRASE = "frase"
        const val ORDEM = "ordem"
        val ALL_TYPES = listOf(CONTAS, MEMORIA, FRASE, ORDEM)
        const val DEFAULT_TYPES = "contas,memoria,frase,ordem"
        const val REMOVAL_DELAY_MS = 24 * 60 * 60_000L
    }
}
