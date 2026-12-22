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

/** Uma hora de uma missão: minuto do dia e dias da semana (1 = segunda … 7 = domingo; vazio = só no dia da missão). */
data class MTime(val days: Set<Int>, val minute: Int, val steps: List<String> = emptyList()) {
    val hour get() = minute / 60
    val min get() = minute % 60
}

/**
 * Uma missão (tarefa). Pode ter várias horas, cada uma nos seus dias
 * (ex.: levar os irmãos às 08:00 nos dias úteis e às 15:00 à quarta).
 * Horas sem dias são só para o dia [once] (aaaa-mm-dd).
 */
data class Mission(
    val id: Int,
    val name: String,
    val times: List<MTime>,
    val once: String = "",
    /** Passos pequenos dentro da missão (cada um dá pontos). */
    val steps: List<String> = emptyList(),
    /** Só conta como feita com uma foto aprovada pela IA (pedido do David, 17 dez). */
    val photo: Boolean = false,
    /** Tarefa urgente: se não estiver feita, o despertador toca 4 h mais cedo (pedido do David, 18 dez). */
    val urgent: Boolean = false,
    /** Só em casa (pedido do David, 18 dez): fora de casa, os avisos e o ecrã inteiro esperam que chegues. */
    val home: Boolean = false,
) {
    /** Horas (minuto do dia) em que esta missão conta no dia [d]. */
    fun timesOn(d: LocalDate): List<Int> {
        val deadline = due
        return times.filter {
            when {
                it.days.isNotEmpty() -> d.dayOfWeek.value in it.days
                // tarefa com prazo: conta no dia do prazo e em todos os dias a seguir até estar feita
                deadline != null -> d >= deadline
                // tarefa acabada: fica na lista de hoje (feita, conta para o "X de Y") e sai amanhã
                finishedOn != null -> d == finishedOn
                else -> once == d.toString()
            }
        }.map { it.minute }.distinct().sorted()
    }

    val isOnce get() = times.all { it.days.isEmpty() }

    /** Tarefa com prazo ([once] = "ate:aaaa-mm-dd"): desaparece quando está feita. */
    val due: LocalDate? get() = Deadline.decode(once)
    val isTodo get() = once.startsWith(Deadline.PREFIX)
    /** Dia em que a tarefa com prazo ficou feita (null = não é uma tarefa acabada). */
    val finishedOn: LocalDate? get() = Deadline.finishedOn(once)

    /**
     * Passos para a hora [minute] no dia [d]: cada horário pode ter os seus (pedido do David, 17 dez:
     * "não faço a mesma coisa 2x por dia"). Sem passos próprios, usa os da missão.
     */
    fun stepsFor(minute: Int, d: LocalDate = LocalDate.now()): List<String> {
        val at = times.filter { it.minute == minute && it.steps.isNotEmpty() }
        return (at.firstOrNull { d.dayOfWeek.value in it.days } ?: at.firstOrNull())?.steps ?: steps
    }

    /** Todos os passos (da missão e de cada hora), sem repetidos. */
    val allSteps get() = (steps + times.flatMap { it.steps }).distinct()

    fun encode() = listOf(id, clean(name),
        times.joinToString("/") { t -> t.days.sorted().joinToString(",") + "@" + t.minute +
            if (t.steps.isEmpty()) "" else "@" + t.steps.map { stepClean(it) }.filter { it.isNotEmpty() }.joinToString("^") }, once,
        steps.map { clean(it).replace("~", " ").trim() }.filter { it.isNotEmpty() }.joinToString("~"),
        listOfNotNull(if (photo) "foto" else null, if (urgent) "urgente" else null, if (home) "casa" else null)
            .joinToString(",")).joinToString("|")

    companion object {
        fun decode(s: String): Mission? {
            val f = s.split('|')
            fun days(x: String) = x.split(',').mapNotNull { it.toIntOrNull() }.toSet()
            return when {
                // formato antigo (0.3): id|nome|dias|hora|minuto|só-hoje (a 4.ª parte é a hora, um número)
                f.size >= 6 && f[3].toIntOrNull() != null -> Mission(f[0].toIntOrNull() ?: return null, f[1],
                    listOf(MTime(days(f[2]), (f[3].toIntOrNull() ?: return null) * 60 + (f[4].toIntOrNull() ?: return null))),
                    f[5])
                f.size in 4..6 -> Mission(f[0].toIntOrNull() ?: return null, f[1],
                    f[2].split('/').mapNotNull { t ->
                        val g = t.split('@')
                        if (g.size != 2 && g.size != 3) null else MTime(days(g[0]), g[1].toIntOrNull() ?: return@mapNotNull null,
                            g.getOrNull(2)?.split('^')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList())
                    }, f[3], f.getOrNull(4)?.split('~')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList(),
                    photo = f.getOrNull(5)?.split(',')?.contains("foto") == true,
                    urgent = f.getOrNull(5)?.split(',')?.contains("urgente") == true,
                    home = f.getOrNull(5)?.split(',')?.contains("casa") == true)
                else -> null
            }
        }

        private fun clean(s: String) = s.replace("|", " ").replace(";", " ").replace("/", " ")
        private fun stepClean(s: String) = clean(s).replace("~", " ").replace("@", " ").replace("^", " ").trim()

        private val WEEKDAYS = setOf(1, 2, 3, 4, 5)
        private val ALL = (1..7).toSet()

        /** Para o público começa vazio: cada pessoa cria as suas missões. */
        val DEFAULTS = emptyList<Mission>()

        /** As missões que o David pediu (ficam só na app dele: ver [Prefs.keepPersonalDefaults]). */
        val DAVID = listOf(
            Mission(1, "Levar os irmãos", listOf(MTime(WEEKDAYS, 8 * 60)),
                steps = listOf("Mochilas prontas", "Casacos e sapatos", "Sair de casa")),
            Mission(2, "Limpar a cozinha", listOf(MTime(ALL, 19 * 60)),
                steps = listOf("Loiça na máquina ou lavada", "Bancada e fogão limpos", "Varrer o chão")),
            Mission(3, "Levar o lixo", listOf(MTime(ALL, 21 * 60)),
                steps = listOf("Fechar os sacos", "Levar ao contentor")),
        )
    }
}

/** Uma vez concreta de uma missão num dia (a mesma missão pode aparecer a várias horas). */
data class Occ(val mission: Mission, val minute: Int) {
    val key get() = "${mission.id}:$minute"
    /** Os passos desta vez (cada horário pode ter os seus). */
    val steps get() = mission.stepsFor(minute)
    val time get() = "%02d:%02d".format(minute / 60, minute % 60)
}

/**
 * Uma recompensa da loja, definida por ti. Se tiver [pkg], dá [minutes] minutos nessa app
 * (ex.: um jogo) sem gastar o saldo normal.
 */
data class Reward(val id: Int, val name: String, val cost: Int, val pkg: String? = null, val minutes: Int = 0) {
    fun encode() = listOf(id, name.replace("|", " ").replace(";", " "), cost, pkg ?: "", minutes).joinToString("|")

    companion object {
        fun decode(s: String): Reward? {
            val f = s.split('|')
            if (f.size < 5) return null
            return Reward(f[0].toIntOrNull() ?: return null, f[1], f[2].toIntOrNull() ?: return null,
                f[3].ifBlank { null }, f[4].toIntOrNull() ?: 0)
        }

        val DEFAULTS = listOf(
            Reward(1, "📺 Um episódio de série", 300),
            Reward(2, "🎮 Noite de jogos", 1000),
            Reward(3, "🍕 Comer fora", 1500),
        )

        /** Ideias para a loja (o David junta as que quiser). */
        val IDEAS = listOf(
            "🎬 Ver um filme" to 1200,
            "🍿 Ir ao cinema" to 2500,
            "🍦 Um gelado ou um doce" to 400,
            "☕ Lanche fora" to 600,
            "😴 Sesta sem culpa" to 500,
            "🏍️ Volta de mota só por prazer" to 1500,
            "🎧 Comprar um álbum ou um jogo" to 4000,
            "🛍️ Uma coisa pequena para mim" to 3000,
            "📺 Um episódio de série" to 300,
            "🎮 Noite de jogos" to 1000,
            "🍕 Comer fora" to 1500,
        )
    }
}

/** Um período que já deu pontos (ginásio, treino caseiro, treino do relógio). */
data class Credit(val start: Long, val end: Long, val points: Int)

/** Treino caseiro acabado, à espera das calorias da Fitbit. */
data class PendingWorkout(val start: Long, val end: Long)

/** Definições guardadas no telemóvel. */
class Prefs(ctx: Context) {
    private val app: Context = ctx.applicationContext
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

    /** Desafio da foto: tirar foto a um objeto autorizado (fora do quarto). */
    var photoOn: Boolean
        get() = bool("photoOn", false)
        set(v) = put("photoOn", v)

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
        get() = p.getStringSet("blockedApps", null) ?: emptySet()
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
    fun addPoints(points: Int) = synchronized(BANK) {
        if (pointsFrozen) return@synchronized
        bankMs += points * 6_000L
        val today = today()
        val before = if (str("pointsDay") == today) int("pointsToday", 0) else 0
        put("pointsDay", today)
        put("pointsToday", before + points)
        put("totalPoints", totalPoints + points)
        addDay("pts", LocalDate.now(), points.toLong())
        if (points > 0) try { PointsNotice.post(app, points) } catch (_: Exception) {} // "avisa-me que recebi pontos"
    }
    /** Dá pontos e devolve os que contaram mesmo (0 de férias ou em modo anónimo), para as mensagens não mentirem. */
    fun grant(points: Int): Int = if (pointsFrozen) 0 else { addPoints(points); points }

    /** Presente (uma vez só): pontos para gastar, sem contar para o nível nem para os gráficos. */
    var giftTaken: Boolean
        get() = p.getBoolean("giftTaken", false)
        set(v) = put("giftTaken", v)

    fun takeGift(points: Int): Boolean = synchronized(BANK) {
        if (giftTaken) return false
        giftTaken = true
        bankMs += points * 6_000L
        true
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
    /** Até onde já se procurou exercício sem treino registado (ver HealthSync.detectUntracked). */
    var detectFrom: Long
        get() = long("detetarDesde3") // (3: recomeça com as calorias em bruto de todas as apps)
        set(v) = put("detetarDesde3", v)
    /** Já voltou a ver os treinos com as regras novas (22 dez). */
    var healthV2: Boolean
        get() = bool("saudeV2", false)
        set(v) = put("saudeV2", v)
    /** Último dia em que avisou que os treinos do relógio não estão a chegar. */
    var healthNagDay: String?
        get() = str("saudeAviso")
        set(v) = put("saudeAviso", v)
    /** Fim das últimas calorias que chegaram ao Health Connect (0 = nenhuma ainda). */
    /** A última noite que chegou do relógio (minutos a dormir e hora de acordar). */
    var lastNight: SleepNight?
        get() = SleepNight.decode(p.getString("noite", "") ?: "")
        set(v) = p.edit().putString("noite", v?.encode() ?: "").apply()

    var lastHealthData: Long
        get() = long("ultimasCalorias")
        set(v) = put("ultimasCalorias", v)
    var lastHealthSync: Long
        get() = long("lastHealthSync")
        set(v) = put("lastHealthSync", v)
    var healthProcessed: Set<String>
        get() = p.getStringSet("healthProcessed", emptySet()) ?: emptySet()
        set(v) = p.edit().putStringSet("healthProcessed", v.toList().takeLast(300).toSet()).apply()
    /** Sessões de meditação do Health Connect já tratadas (ids). */
    var mindProcessed: Set<String>
        get() = p.getStringSet("meditaTratadas", emptySet()) ?: emptySet()
        set(v) = p.edit().putStringSet("meditaTratadas", v.toList().takeLast(300).toSet()).apply()

    /** Últimos treinos e meditações do Health Connect: "fim|título|app|pontos|minutos|como" (como: kcal, min, medita). */
    var recentWorkouts: List<String>
        get() = (str("treinosRecentes") ?: "").split('\n').filter { it.isNotEmpty() }
        set(v) = put("treinosRecentes", v.takeLast(10).joinToString("\n"))

    fun addRecentWorkout(end: Long, title: String, app: String?, points: Int, minutes: Int, how: String) {
        val clean = { s: String -> s.replace('|', ' ').replace('\n', ' ').take(40) }
        val t = clean(title)
        // O mesmo treino visto outra vez: não repete a linha; se agora deu (mais) pontos, soma-os.
        val old = recentWorkouts.firstOrNull { it.startsWith("$end|") }
        val before = old?.split('|')?.getOrNull(3)?.toIntOrNull() ?: 0
        if (old != null && points == 0) return
        recentWorkouts = (recentWorkouts - setOfNotNull(old)) + listOf(end, t, clean(app ?: ""), before + points, minutes, how).joinToString("|")
    }

    /** Apps boas: pacote → dia a partir do qual conta. */
    var goodApps: Map<String, LocalDate>
        get() = (str("appsBoas") ?: "").split('\n').mapNotNull { l ->
            val i = l.indexOf('|')
            if (i <= 0) null else runCatching { l.substring(0, i) to LocalDate.parse(l.substring(i + 1)) }.getOrNull()
        }.toMap()
        set(v) = put("appsBoas", v.entries.joinToString("\n") { "${it.key}|${it.value}" })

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
    /** Última vez que a localização confirmou que estavas no ginásio. */
    var gymSeen: Long
        get() = long("gymSeen")
        set(v) = put("gymSeen", v)
    /** Fim do último treino que chegou do relógio pelo Health Connect (0 = nenhum ainda). */
    var lastHealthWorkout: Long
        get() = long("lastHealthWorkout")
        set(v) = put("lastHealthWorkout", v)

    /** Último erro ao ler o Health Connect (null = a última leitura correu bem). */
    var healthError: String?
        get() = str("healthError")
        set(v) = put("healthError", v)

    var gymCheckedAt: Long
        get() = long("gymCheckedAt")
        set(v) = put("gymCheckedAt", v)
    /** Última vez que perguntou "Estás no ginásio?" ao chegar. */
    var gymAskedAt: Long
        get() = long("gymAskedAt")
        set(v) = put("gymAskedAt", v)

    // ---------- Pontos já dados (para não contar o mesmo treino duas vezes) ----------

    private var credits: List<Credit>
        get() = (str("credits") ?: "").split(';').mapNotNull {
            val f = it.split(':'); if (f.size != 3) null
            else Credit(f[0].toLongOrNull() ?: return@mapNotNull null, f[1].toLongOrNull() ?: return@mapNotNull null,
                f[2].toIntOrNull() ?: return@mapNotNull null)
        }
        set(v) = put("credits", v.takeLast(120).joinToString(";") { "${it.start}:${it.end}:${it.points}" })

    fun addCredit(start: Long, end: Long, points: Int) { credits = credits + Credit(start, end, points) }

    /** Pontos já dados por períodos que se sobrepõem a este intervalo (de cada um, só a parte que se sobrepõe). */
    fun creditedOverlapping(start: Long, end: Long): Int =
        credits.filter { it.start < end && it.end > start }.sumOf {
            it.points.toDouble() * (minOf(it.end, end) - maxOf(it.start, start)) / (it.end - it.start).coerceAtLeast(1)
        }.let { kotlin.math.ceil(it - 0.01).toInt() }

    // ---------- Emergência ----------

    var contactName: String?
        get() = str("contactName")
        set(v) = put("contactName", v)
    var contactNumber: String?
        get() = str("contactNumber")
        set(v) = put("contactNumber", v)
    /** Segredo do autenticador da pessoa de confiança (TOTP). Nunca é mostrado depois de configurado. */
    var totpSecret: String?
        get() = str("totpSecret")
        set(v) = put("totpSecret", v)
    /** Segredo a meio de configurar (o QR que está no ecrã). */
    var totpPending: String?
        get() = str("totpPending")
        set(v) = put("totpPending", v)
    /** Passo do último código usado (cada código só serve uma vez). */
    var totpLastUsed: Long
        get() = long("totpLastUsed", -1L)
        set(v) = put("totpLastUsed", v)
    /** Último SMS de aviso à pessoa de confiança. */
    var lastCodeSent: Long
        get() = long("lastCodeSent")
        set(v) = put("lastCodeSent", v)
    /** Códigos errados seguidos; ao 5.º fica bloqueado 15 min. */
    var codeTries: Int
        get() = int("codeTries", 0)
        set(v) = put("codeTries", v)
    var codeLockUntil: Long
        get() = long("codeLockUntil")
        set(v) = put("codeLockUntil", v)

    /**
     * Uma vez, no arranque, antes de qualquer outra escrita: numa app que já estava a ser usada, o que vinha
     * de origem (missões do David, apps bloqueadas) fica guardado como dele e a primeira abertura guiada
     * não aparece. Numa instalação nova tudo começa vazio (pedido do David, 17 dez: "deixa-me as minhas").
     */
    fun keepPersonalDefaults() {
        if (bool("publico1", false)) return
        val existing = p.all.isNotEmpty()
        val e = p.edit().putBoolean("publico1", true)
        if (existing) {
            e.putBoolean("onboarded", true)
            if (str("missions") == null) e.putString("missions", Mission.DAVID.joinToString(";") { it.encode() })
            if (p.getStringSet("blockedApps", null) == null) e.putStringSet("blockedApps", BlockRules.DEFAULT_PACKAGES)
        }
        e.commit()
    }

    /** Já viu a primeira abertura guiada (permissões e apps a bloquear). */
    var onboarded: Boolean
        get() = bool("onboarded", false)
        set(v) = put("onboarded", v)

    /** Usar o desconto de nível na próxima troca (o interruptor da loja). */
    var couponOn: Boolean
        get() = bool("couponOn", true)
        set(v) = put("couponOn", v)

    /** Saída sem código: quando pediste a pausa com espera de 24 h (0 = nenhum pedido). */
    var exitAskedAt: Long
        get() = long("saidaPedida")
        set(v) = put("saidaPedida", v)
    /** Dia (aaaa-mm-dd) da última pausa paga com pontos (1 por dia). */
    var paidExitDay: String?
        get() = str("saidaPaga")
        set(v) = put("saidaPaga", v)
    var exitReadyNotified: Long
        get() = long("saidaAvisada")
        set(v) = put("saidaAvisada", v)

    /** Até quando está tudo em pausa por emergência. */
    var pausedUntil: Long
        get() = long("pausedUntil")
        set(v) = put("pausedUntil", v)
    val paused get() = System.currentTimeMillis() < pausedUntil

    // ---------- Duolingo ----------
    // Mudar os minutos conta já (mínimo DUO_MIN); desligar só conta a partir de amanhã (para não fugires hoje).

    private fun effective(key: String, default: Int): Int {
        val changeDay = str("${key}Day")
        val next = p.getInt("${key}Next", Int.MIN_VALUE)
        if (changeDay != null && next != Int.MIN_VALUE && LocalDate.parse(changeDay) < LocalDate.now()) {
            p.edit().putInt(key, next).remove("${key}Next").remove("${key}Day").apply()
            return next
        }
        return int(key, default)
    }

    /** Mínimo de minutos de Duolingo por dia: cerca de uma lição. */
    val DUO_MIN get() = 3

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
        set(v) {
            // Baixar conta logo até DUO_MIN minutos (David, 22 dez: 10 min são quase 4 lições). Desligar só amanhã.
            val m = v.coerceIn(0, 60)
            if (m >= DUO_MIN) p.edit().putInt("duoMin", m).remove("duoMinNext").remove("duoMinDay").apply()
            else change("duoMin", 10, 0)
        }
    val duolingoOn get() = duolingoMinutes > 0
    /** Minutos de Duolingo que contam hoje (metade num dia mau). */
    val duolingoGoal get() = if (badToday) BadDay.half(duolingoMinutes) else duolingoMinutes

    // ---------- Dia mau ----------

    val badDays: Set<LocalDate> get() = dates("badDays")
    val badToday get() = LocalDate.now() in badDays

    // ---------- Férias e modo anónimo ----------

    val vacationDays: Set<LocalDate> get() = dates("ferias")
    val vacationToday get() = LocalDate.now() in vacationDays
    /** Último dia das férias marcadas (ou null se não há férias de hoje para a frente). */
    val vacationEnd: LocalDate? get() = vacationDays.filter { it >= LocalDate.now() }.maxOrNull()
    fun startVacation(days: Int) {
        saveDates("ferias", vacationDays + Vacation.plan(LocalDate.now(), days))
        chargeVacationToday()
    }
    /** Acabar as férias: hoje e os dias que faltavam deixam de contar. */
    fun endVacation() = saveDates("ferias", vacationDays.filter { it < LocalDate.now() }.toSet())
    /** Cobra o dia de hoje se já passaste as 2 semanas do ano (uma vez por dia). */
    fun chargeVacationToday() = synchronized(BANK) {
        val today = LocalDate.now()
        if (!vacationToday || str("feriasPaga") == today.toString()) return@synchronized
        put("feriasPaga", today.toString())
        val c = Vacation.costFor(vacationDays, today)
        if (c > 0) bankMs -= c * 6_000L
    }

    val incognitoDays: Set<LocalDate> get() = dates("anonimo")
    var incognitoUntil: Long
        get() = long("anonimoAte")
        set(v) = put("anonimoAte", v)
    val incognito get() = System.currentTimeMillis() < incognitoUntil
    fun canUseIncognito() = !Incognito.usedThisWeek(incognitoDays, LocalDate.now())
    /** 2 h com tudo desligado (usa a mesma pausa da emergência, sem código). */
    fun startIncognito() {
        addDate("anonimo", LocalDate.now())
        incognitoUntil = System.currentTimeMillis() + Incognito.HOURS * 3_600_000L
        pausedUntil = maxOf(pausedUntil, incognitoUntil)
    }
    fun endIncognito() {
        if (pausedUntil == incognitoUntil) pausedUntil = System.currentTimeMillis()
        incognitoUntil = 0L
    }
    /** Nas férias e no modo anónimo não se ganham nem perdem pontos. */
    val pointsFrozen get() = vacationToday || incognito
    /** O dia em que acabou uma atividade era de férias? (não dá pontos, mesmo que só chegue depois) */
    fun onVacation(endMs: Long) =
        java.time.Instant.ofEpochMilli(endMs).atZone(java.time.ZoneId.systemDefault()).toLocalDate() in vacationDays
    /** Dias que não quebram as sequências: dia mau e férias. */
    val streakSkip: Set<LocalDate> get() = badDays + vacationDays
    fun canUseBadDay() = !BadDay.usedThisWeek(badDays, LocalDate.now())
    fun useBadDay() = addDate("badDays", LocalDate.now())

    // ---------- Água ----------

    var waterOn: Boolean
        get() = bool("waterOn", true)
        set(v) = put("waterOn", v)
    val waterToday: Int get() = (dayLog("agua")[LocalDate.now()] ?: 0L).toInt()
    var lastDrinkAt: Long
        get() = long("lastDrinkAt")
        set(v) = put("lastDrinkAt", v)
    var lastWaterNag: Long
        get() = long("lastWaterNag")
        set(v) = put("lastWaterNag", v)

    /** Bebeste um copo: devolve os pontos ganhos (só até à meta do dia). */
    fun addWater(): Int {
        val counts = waterToday < Water.GOAL
        addDay("agua", LocalDate.now(), 1)
        lastDrinkAt = System.currentTimeMillis()
        return if (counts) grant(Water.POINTS) else 0
    }

    // ---------- As 3 de amanhã ----------

    /** Dia para que é o plano guardado (aaaa-mm-dd). */
    var plan3Day: String
        get() = str("plan3Day").orEmpty()
        set(v) = put("plan3Day", v)
    var plan3: List<String>
        get() = (str("plan3") ?: "").split('\n').map { it.trim() }.filter { it.isNotEmpty() }.take(3)
        set(v) = put("plan3", v.map { it.replace("\n", " ").trim() }.filter { it.isNotEmpty() }.take(3).joinToString("\n"))
    /** O plano de hoje, se houver. */
    fun plan3Today(): List<String> = if (plan3Day == LocalDate.now().toString()) plan3 else emptyList()
    fun plan3Done(i: Int) = "${plan3Day}#$i" in (p.getStringSet("plan3Done", emptySet()) ?: emptySet())
    fun setPlan3Done(i: Int, done: Boolean) {
        val cur = (p.getStringSet("plan3Done", emptySet()) ?: emptySet()).filter { it.startsWith(plan3Day) }.toMutableSet()
        if (done) cur += "${plan3Day}#$i" else cur -= "${plan3Day}#$i"
        p.edit().putStringSet("plan3Done", cur).apply()
    }
    var plan3Asked: String
        get() = str("plan3Asked").orEmpty()
        set(v) = put("plan3Asked", v)

    // ---------- Apetece-me comer ----------

    /** Fim da espera de 10 minutos (0 = nada a correr). */
    var cravingUntil: Long
        get() = long("cravingUntil")
        set(v) = put("cravingUntil", v)
    var cravingNotified: Long
        get() = long("cravingNotified")
        set(v) = put("cravingNotified", v)

    // ---------- Desafios da semana ----------

    /** Semanas (segunda-feira) cujos pontos já entraram. */
    val challengesPaid: Set<LocalDate> get() = dates("challengesPaid")
    fun markChallengesPaid(weekStart: LocalDate) = addDate("challengesPaid", weekStart)

    /** Mudança à espera de amanhã (uma definição que fica mais solta), se houver. */
    fun pending(key: String): Int? =
        p.getInt("${key}Next", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE && str("${key}Day") != null }

    /** Como [change], mas com a regra de "mais apertado" de cada definição. */
    private fun changeIf(key: String, default: Int, v: Int, stricter: (Int, Int) -> Boolean) {
        val old = effective(key, default)
        if (v == old || stricter(v, old)) p.edit().putInt(key, v).remove("${key}Next").remove("${key}Day").apply()
        else p.edit().putInt("${key}Next", v).putString("${key}Day", LocalDate.now().toString()).apply()
    }

    // ---------- Máximo seguido nas apps marcadas ----------

    /** Minutos seguidos nas apps marcadas antes da pausa obrigatória (0 = sem limite). */
    var sessionLimit: Int
        get() = effective("sesLimit", Session.LIMIT_DEFAULT)
        set(v) = changeIf("sesLimit", Session.LIMIT_DEFAULT, v.coerceIn(0, 120), Session::limitStricter)
    /** Minutos da pausa obrigatória. */
    var sessionBreak: Int
        get() = effective("sesBreak", Session.BREAK_DEFAULT)
        set(v) = changeIf("sesBreak", Session.BREAK_DEFAULT, v.coerceIn(1, 60), Session::breakStricter)
    var session: Session.State
        get() = Session.State(long("sesUsed"), long("sesLast"), long("sesBreakUntil"))
        set(v) = p.edit().putLong("sesUsed", v.used).putLong("sesLast", v.last).putLong("sesBreakUntil", v.breakUntil).apply()

    // ---------- Sites no navegador ----------

    /**
     * Fechar no navegador os sites das apps bloqueadas (VPN só no telemóvel). Desligar conta logo (David, 22 dez:
     * precisa de tirar a VPN para o Android Auto e o Tailscale).
     */
    var webBlock: Boolean
        get() = effective("webBlock", 0) == 1
        set(v) = p.edit().putInt("webBlock", if (v) 1 else 0).remove("webBlockNext").remove("webBlockDay").apply()

    // ---------- Ecrã inteiro das missões em atraso ----------

    /** Minutos depois da hora de uma missão por fazer até o ecrã tapar o telemóvel (-1 = desligado). */
    var coverDelay: Int
        get() = effective("coverDelay", Overdue.DELAY_DEFAULT)
        set(v) = changeIf("coverDelay", Overdue.DELAY_DEFAULT, v.coerceIn(-1, 240), Overdue::stricter)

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

    val workoutStreak get() = Streaks.current(workoutDays, skip = streakSkip)
    val wakeStreak get() = Streaks.current(wakeDays, skip = streakSkip)
    val bestWorkoutStreak get() = maxOf(Streaks.best(workoutDays, streakSkip), int("bestWorkoutStreak", 0))
    val bestWakeStreak get() = maxOf(Streaks.best(wakeDays, streakSkip), int("bestWakeStreak", 0))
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

    private fun addDate(key: String, d: LocalDate) { if (d !in dates(key)) saveDates(key, dates(key) + d) }

    // ---------- Registos por dia (resumo semanal) ----------

    /** Valores por dia (pontos, tempo nas apps bloqueadas…), guardados ~70 dias. */
    fun dayLog(key: String): Map<LocalDate, Long> =
        (str("log:$key") ?: "").split(',').mapNotNull {
            val f = it.split('=')
            if (f.size != 2) null else runCatching { LocalDate.parse(f[0]) to f[1].toLong() }.getOrNull()
        }.toMap()

    fun addDay(key: String, day: LocalDate, v: Long) {
        if (v == 0L) return
        val m = dayLog(key).toMutableMap()
        m[day] = (m[day] ?: 0L) + v
        // Pontos, tempo nas apps e minutos a acordar ficam 2 anos (gráfico do progresso desde o 1.º dia).
        val cut = LocalDate.now().minusDays(if (key in LONG_LOGS) 730 else 70)
        put("log:$key", m.filterKeys { it >= cut }.entries.joinToString(",") { "${it.key}=${it.value}" })
    }

    /** Dias em que o Duolingo ficou feito. */
    val duolingoDays: Set<LocalDate> get() = dates("duoDays")
    fun markDuolingo() = addDate("duoDays", LocalDate.now())

    /** Antes do LOCK Down: tempo médio por semana nas apps bloqueadas (-1 = ainda não calculado). */
    var baselineWeekMs: Long
        get() = long("baselineWeekMs", -1L)
        set(v) = put("baselineWeekMs", v)

    /** Valor de um dia (substitui, não soma): humor, energia, sono. */
    fun setDay(key: String, day: LocalDate, v: Long) {
        val m = dayLog(key).toMutableMap()
        m[day] = v
        val cut = LocalDate.now().minusDays(70)
        put("log:$key", m.filterKeys { it >= cut }.entries.joinToString(",") { "${it.key}=${it.value}" })
    }

    // ---------- Pontos como moeda (loja) ----------

    /** Pontos que tens para gastar: é o mesmo saldo dos minutos (10 pontos = 1 min). */
    val pointsBalance: Long get() = bankMs / 6_000L

    /** Gasta pontos do saldo. Devolve false se não chegarem. */
    fun spendPoints(points: Int): Boolean {
        synchronized(BANK) {
            val ms = points * 6_000L
            if (bankMs < ms) return false
            bankMs -= ms
            return true
        }
    }

    /** Gasta tempo do saldo (bloqueio). Devolve o saldo de antes. */
    fun spendBank(ms: Long): Long = synchronized(BANK) {
        val before = bankMs
        bankMs = before - ms
        before
    }

    var rewards: List<Reward>
        get() {
            val raw = str("rewards") ?: return Reward.DEFAULTS
            return if (raw.isBlank()) emptyList() else raw.split(';').mapNotNull { Reward.decode(it) }
        }
        set(v) = put("rewards", v.joinToString(";") { it.encode() })

    fun saveReward(r: Reward) {
        val list = rewards.toMutableList()
        val i = list.indexOfFirst { it.id == r.id }
        if (i >= 0) list[i] = r else list.add(r)
        rewards = list
    }

    fun deleteReward(id: Int) { rewards = rewards.filter { it.id != id } }
    fun newRewardId() = (rewards.maxOfOrNull { it.id } ?: 0) + 1

    /** Tempo comprado na loja para apps específicas (pacote → ms). */
    var passes: Map<String, Long>
        get() = (str("passes") ?: "").split(',').mapNotNull {
            val f = it.split('='); if (f.size == 2) f[0] to (f[1].toLongOrNull() ?: 0L) else null
        }.toMap().filterValues { it > 0 }
        set(v) = put("passes", v.filterValues { it > 0 }.entries.joinToString(",") { "${it.key}=${it.value}" })

    fun passMs(pkg: String) = passes[pkg] ?: 0L
    fun addPass(pkg: String, ms: Long) { passes = passes + (pkg to passMs(pkg) + ms) }
    fun usePass(pkg: String, ms: Long) { passes = passes + (pkg to (passMs(pkg) - ms).coerceAtLeast(0L)) }

    /** Últimas trocas na loja ("aaaa-mm-dd|nome"), mais recente primeiro. */
    var redeemed: List<String>
        get() = (str("redeemed") ?: "").split(';').filter { it.isNotBlank() }
        set(v) = put("redeemed", v.take(200).joinToString(";") { it.replace(";", " ") })

    // ---------- Modo foco ----------

    var focusMinutes: Int
        get() = int("focusMinutes", 25)
        set(v) = put("focusMinutes", v.coerceIn(10, 180))
    var focusStart: Long
        get() = long("focusStart")
        set(v) = put("focusStart", v)
    var focusUntil: Long
        get() = long("focusUntil")
        set(v) = put("focusUntil", v)
    val focusActive get() = focusStart > 0 && System.currentTimeMillis() < focusUntil

    /** Apps que podes usar durante o foco (ex.: para estudar). */
    var focusAllowed: Set<String>
        get() = p.getStringSet("focusAllowed", emptySet()) ?: emptySet()
        set(v) = p.edit().putStringSet("focusAllowed", v).apply()
    var focusSessions: Int
        get() = int("focusSessions", 0)
        set(v) = put("focusSessions", v)
    var focusTotalMin: Int
        get() = int("focusTotalMin", 0)
        set(v) = put("focusTotalMin", v)

    // ---------- Pausa consciente ----------

    var mindfulOn: Boolean
        get() = bool("mindfulOn", true)
        set(v) = put("mindfulOn", v)
    /** Temporizador discreto por cima das apps bloqueadas: quanto tempo te sobra (pedido do David, 18 dez). */
    var timerPill: Boolean
        get() = bool("temporizadorDiscreto", true)
        set(v) = put("temporizadorDiscreto", v)
    /** Quantas vezes desististe de abrir uma app na pausa consciente. */
    var resisted: Int
        get() = int("resisted", 0)
        set(v) = put("resisted", v)

    // ---------- Conquistas ----------

    /** Medalhas ganhas: id → data. */
    /** Medalhas que já foram festejadas no ecrã (null = ainda nunca vimos). */
    // ---------- Níveis e desconto na loja ----------

    /** Nível mais alto já registado (-1 = ainda não começou a contar; os níveis que já tinhas não dão desconto). */
    var levelReached: Int
        get() = int("levelReached", -1)
        set(v) = put("levelReached", v)
    /** Último nível que já teve festa no ecrã. */
    var levelCelebrated: Int
        get() = int("levelCelebrated", 0)
        set(v) = put("levelCelebrated", v)
    /** Quando chegaste a cada nível. */
    fun levelAt(level: Int): Long? = long("levelAt$level", 0L).takeIf { it > 0 }
    fun setLevelAt(level: Int, at: Long) = put("levelAt$level", at)
    /** Desconto que ganhaste ao chegar a [level] (para a festa mostrar porquê). "pct|dias|esperado" */
    fun levelReward(level: Int): String? = str("levelReward$level")
    fun setLevelReward(level: Int, v: String) = put("levelReward$level", v)
    /**
     * Cupões de desconto guardados (pedido do David, 18 dez: acumulam, cada um dá para uma troca).
     * Vêm dos níveis (até 25%) e da medalha "Sorte grande" (Master 50%, Grandmaster 75%, Godlike 100%).
     */
    var coupons: List<Int>
        get() {
            // Antes havia um só desconto ("couponPct"): passa a ser o primeiro cupão.
            val old = int("couponPct", 0)
            val list = (str("cupoes") ?: "").split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..100 }
            if (old > 0) { put("couponPct", 0); val l = (list + old).sortedDescending(); put("cupoes", l.joinToString(",")); return l }
            return list.sortedDescending()
        }
        set(v) = put("cupoes", v.filter { it in 1..100 }.sortedDescending().joinToString(","))
    fun addCoupon(pct: Int) { if (pct > 0) coupons = coupons + pct.coerceAtMost(100) }
    /** Gasta um cupão de [pct]%. */
    fun useCoupon(pct: Int) { val l = coupons.toMutableList(); if (l.remove(pct)) coupons = l }
    /** Cupão escolhido para a próxima troca (o maior, se não escolheste outro). 0 = nenhum. */
    val couponPct: Int
        get() { val l = coupons; val sel = int("cupaoEscolhido", 0); return if (sel in l) sel else l.firstOrNull() ?: 0 }
    fun chooseCoupon(pct: Int) = put("cupaoEscolhido", pct)
    /** Ordem da loja: 0 = a tua, 1 = mais barato primeiro, 2 = mais caro primeiro. */
    var shopSort: Int
        get() = int("lojaOrdem", 0)
        set(v) = put("lojaOrdem", v)

    /** Ideias da loja dadas pela IA: "nome|pontos" por linha. */
    var aiIdeas: List<Pair<String, Int>>
        get() = (str("aiIdeas") ?: "").lines().mapNotNull { l ->
            val f = l.split('|'); f.getOrNull(1)?.toIntOrNull()?.let { f[0] to it }
        }
        set(v) = put("aiIdeas", v.joinToString("\n") { "${it.first.replace('|', '/')}|${it.second}" })

    var medalsSeen: Set<String>?
        get() = if (p.contains("medalsSeen")) p.getStringSet("medalsSeen", emptySet()) else null
        set(v) = p.edit().putStringSet("medalsSeen", v ?: emptySet()).apply()

    /** Medalhas com graus: id → (grau 0–11, dia em que lá chegou). null = ainda no sistema antigo. */
    var medalTiers: Map<String, Pair<Int, String>>?
        get() = str("medalhas3")?.split(',')?.mapNotNull {
            val f = it.split('='); val tier = f.getOrNull(1)?.toIntOrNull()
            if (f.size == 3 && tier != null) f[0] to (tier to f[2]) else null
        }?.toMap()
        set(v) = put("medalhas3", v?.entries?.joinToString(",") { "${it.key}=${it.value.first}=${it.value.second}" })

    /** Graus já festejados no ecrã (id → grau). */
    var medalTiersSeen: Map<String, Int>?
        get() = str("medalhas3Vistas")?.split(',')?.mapNotNull {
            val f = it.split('='); val tier = f.getOrNull(1)?.toIntOrNull()
            if (f.size == 2 && tier != null) f[0] to tier else null
        }?.toMap()
        set(v) = put("medalhas3Vistas", v?.entries?.joinToString(",") { "${it.key}=${it.value}" })

    /** Já mudou para os níveis mais difíceis (17 dez)? */
    var levels2: Boolean
        get() = bool("niveis2", false)
        set(v) = put("niveis2", v)
    var levels3: Boolean
        get() = bool("niveis3", false)
        set(v) = put("niveis3", v)

    var medals: Map<String, String>
        get() = (str("medals") ?: "").split(',').mapNotNull {
            val f = it.split('='); if (f.size == 2) f[0] to f[1] else null
        }.toMap()
        set(v) = put("medals", v.entries.joinToString(",") { "${it.key}=${it.value}" })

    /** Dias com todas as missões feitas. */
    val bonusDays: Set<LocalDate> get() = dates("bonusDays")
    fun markBonusDay(d: LocalDate) = addDate("bonusDays", d)

    // ---------- Humor e energia ----------

    /** Dia em que já se perguntou como acordaste. */
    var moodAsked: String?
        get() = str("moodAsked")
        set(v) = put("moodAsked", v)

    // ---------- Missões ----------

    var missions: List<Mission>
        get() {
            val raw = str("missions") ?: return Mission.DEFAULTS
            // Tarefas acabadas noutro dia já não aparecem.
            return if (raw.isBlank()) emptyList() else raw.split(';').mapNotNull { Mission.decode(it) }
                .filter { m -> m.finishedOn?.let { !it.isBefore(LocalDate.now()) } ?: true }
        }
        set(v) = put("missions", v.joinToString(";") { it.encode() })

    fun saveMission(m: Mission) {
        val before = occurrencesOn(LocalDate.now())
        val list = missions.toMutableList()
        val i = list.indexOfFirst { it.id == m.id }
        if (i >= 0) list[i] = m else { list.add(m); markCreated(m.id) }
        // missões "só hoje" de dias que já passaram saem da lista
        val today = LocalDate.now().toString()
        missions = list.filter { !it.isOnce || it.isTodo || it.finishedOn?.let { f -> f.toString() >= today } ?: (it.once >= today) }.sortedBy { it.times.minOfOrNull { t -> t.minute } ?: 0 }
        guardBonus(before)
    }

    fun deleteMission(id: Int) {
        val before = occurrencesOn(LocalDate.now())
        missions = missions.filter { it.id != id }
        guardBonus(before)
    }

    /**
     * Tirar (ou mudar) uma missão de hoje que ainda não estava feita faz perder o prémio de "todas feitas" de hoje
     * (David, 21 dez: tirar e pôr tarefas dava pontos sem fim).
     */
    private fun guardBonus(before: List<Occ>) {
        val today = LocalDate.now()
        if (missionBonusDay == today.toString()) return
        // Mudar a hora para mais tarde hoje não conta: a missão continua hoje.
        val after = occurrencesOn(today).map { it.mission.id }.toSet()
        // (uma tarefa acabada que voltas a desmarcar não conta: só estava hoje por estar feita)
        if (before.any { !isDone(it, today) && it.mission.id !in after && it.mission.finishedOn == null }) put("bonusPerdido", today.toString())
    }
    val bonusLostToday: Boolean get() = str("bonusPerdido") == LocalDate.now().toString()

    /** Dia em que cada missão foi criada ("id=aaaa-mm-dd"; só os últimos dias). */
    fun createdOn(id: Int): LocalDate? = (p.getStringSet("criadas", emptySet()) ?: emptySet())
        .firstOrNull { it.substringBefore('=') == id.toString() }?.let { runCatching { LocalDate.parse(it.substringAfter('=')) }.getOrNull() }
    private fun markCreated(id: Int) {
        val cut = LocalDate.now().minusDays(7).toString()
        val keep = (p.getStringSet("criadas", emptySet()) ?: emptySet()).filter { it.substringAfter('=') >= cut }.toMutableSet()
        keep.add("$id=${LocalDate.now()}")
        p.edit().putStringSet("criadas", keep).apply()
    }

    /** Tarefas com prazo acabadas (para as estatísticas). */
    var todosDone: Int
        get() = int("todosDone", 0)
        set(v) = put("todosDone", v)

    /** Uma vez: as missões que vieram de origem recebem os passos sugeridos. */
    fun seedDefaultSteps() {
        if (bool("stepsSeeded", false)) return
        put("stepsSeeded", true)
        if (str("missions") == null) return
        missions = missions.map { m ->
            val d = Mission.DAVID.firstOrNull { it.id == m.id && it.name == m.name }
            if (d != null && m.steps.isEmpty()) m.copy(steps = d.steps) else m
        }
    }

    private val stepsDone: Set<String> get() = p.getStringSet("stepsDone", emptySet()) ?: emptySet()
    fun isStepDone(key: String, i: Int, d: LocalDate) = "$key#$i@$d" in stepsDone
    fun setStepDone(key: String, i: Int, d: LocalDate, done: Boolean) {
        val cut = LocalDate.now().minusDays(70).toString()
        val keep = stepsDone.filter { it.substringAfter('@') >= cut }.toMutableSet()
        if (done) keep.add("$key#$i@$d") else keep.remove("$key#$i@$d")
        p.edit().putStringSet("stepsDone", keep).apply()
    }

    /** Pontos já dados por cada coisa (missão, passo, a tempo), para os tirar se desmarcares. */
    private val given: Set<String> get() = p.getStringSet("ptsGiven", emptySet()) ?: emptySet()
    /** Quantos registos de pontos começam por [prefix] e acabam em [suffix] (ex.: missões novas de hoje). */
    fun givenCount(prefix: String, suffix: String): Int = given.count { val k = it.substringBeforeLast('='); k.startsWith(prefix) && k.endsWith(suffix) }
    fun givenFor(id: String): Int? = given.firstOrNull { it.substringBeforeLast('=') == id }?.substringAfterLast('=')?.toIntOrNull()
    fun setGiven(id: String, pts: Int?) {
        val cut = LocalDate.now().minusDays(70).toString()
        val keep = given.filter { it.substringBeforeLast('=') != id && it.substringBeforeLast('=').substringAfterLast('@') >= cut }
            .toMutableSet()
        if (pts != null) keep.add("$id=$pts")
        p.edit().putStringSet("ptsGiven", keep).apply()
    }
    /** Quantas vezes já calhou a recompensa surpresa. */
    var surprises: Int
        get() = int("surpresas100", Medals.luckFromOld(int("surprises", 0)))
        set(v) = put("surpresas100", v)
    var stepsTotal: Int
        get() = int("stepsTotal", 0)
        set(v) = put("stepsTotal", v)
    /** Número novo, nunca reutilizado (um número de uma missão apagada trazia o "feito" e os pontos dela). */
    fun newMissionId(): Int {
        val id = maxOf(missions.maxOfOrNull { it.id } ?: 0, int("missaoSeq", 0)) + 1
        put("missaoSeq", id)
        return id
    }

    /** Todas as vezes de todas as missões no dia [d], por hora. */
    fun occurrencesOn(d: LocalDate = LocalDate.now()): List<Occ> =
        missions.flatMap { m -> m.timesOn(d).map { Occ(m, it) } }.sortedBy { it.minute }

    private val doneSet: Set<String> get() = p.getStringSet("missionsDone", emptySet()) ?: emptySet()

    fun isDone(o: Occ, d: LocalDate = LocalDate.now()) = "${o.key}@$d" in doneSet

    fun setDone(key: String, d: LocalDate, done: Boolean) {
        val cut = LocalDate.now().minusDays(70).toString()
        val keep = doneSet.filter { it.substringAfter('@') >= cut }.toMutableSet()
        if (done) keep.add("$key@$d") else keep.remove("$key@$d")
        p.edit().putStringSet("missionsDone", keep).apply()
    }

    /** Último aviso (minuto do dia) que já saiu hoje para cada vez de uma missão; -1 = nenhum. */
    fun lastReminder(key: String): Int =
        if (str("mFiredDay") == today()) (str("mFired") ?: "").split(',')
            .firstOrNull { it.startsWith("$key=") }?.substringAfter('=')?.toIntOrNull() ?: -1 else -1

    fun setLastReminder(key: String, minute: Int) {
        val cur = if (str("mFiredDay") == today()) (str("mFired") ?: "").split(',').filter { it.isNotBlank() } else emptyList()
        put("mFiredDay", today())
        put("mFired", (cur.filterNot { it.startsWith("$key=") } + "$key=$minute").joinToString(","))
    }

    /** Quantas horas antes da missão começam os avisos (de hora a hora). */
    var missionPreHours: Int
        get() = int("missionPreHours", 3)
        set(v) = put("missionPreHours", v.coerceIn(0, 12))

    /** Dia em que já se ganhou o prémio de todas as missões feitas. */
    var missionBonusDay: String?
        get() = str("missionBonusDay")
        set(v) = put("missionBonusDay", v)

    /** Dia em que já saiu o aviso da manhã com as missões. */
    var morningSent: String?
        get() = str("morningSent")
        set(v) = put("morningSent", v)

    // ---------- Final do dia (hora de deitar) ----------

    var bedtimeOn: Boolean
        get() = bool("bedtimeOn", true)
        set(v) = put("bedtimeOn", v)
    var bedHour: Int
        get() = int("bedHour", 23)
        set(v) = put("bedHour", v)
    var bedMinute: Int
        get() = int("bedMinute", 0)
        set(v) = put("bedMinute", v)

    /** Ligar o "Não incomodar" à hora de deitar (até desligares o alarme). */
    var dndOn: Boolean
        get() = bool("dndOn", false)
        set(v) = put("dndOn", v)
    var dndByUs: Boolean
        get() = bool("dndByUs", false)
        set(v) = put("dndByUs", v)
    var dndNight: String?
        get() = str("dndNight")
        set(v) = put("dndNight", v)

    var lastBedReminder: Long
        get() = long("lastBedReminder")
        set(v) = put("lastBedReminder", v)
    var summarySent: String?
        get() = str("summarySent")
        set(v) = put("summarySent", v)

    /** Noites em que o telemóvel ficou a carregar à hora de deitar (dia em que começou a noite). */
    val chargedNights: Set<LocalDate> get() = dates("chargedNights")
    fun markCharged(night: LocalDate) {
        addDate("chargedNights", night)
        put("bestNightStreak", bestNightStreak)
    }
    val nightStreak get() = Streaks.current(chargedNights, skip = streakSkip)
    val bestNightStreak get() = maxOf(Streaks.best(chargedNights, streakSkip), int("bestNightStreak", 0))

    // ---------- Idioma ----------

    /** Língua da app: pt (original), en, es, fr, de ou ru. */
    var language: String
        get() = str("idioma") ?: "pt"
        set(v) = put("idioma", v)

    // ---------- Gemini (assistente e leitura) ----------

    /** Chave grátis do Google AI Studio, só neste telemóvel. */
    var geminiKey: String
        get() = str("geminiKey").orEmpty()
        // Sem espaços, mudanças de linha nem aspas que venham agarradas ao colar.
        set(v) = put("geminiKey", v.filterNot { it.isWhitespace() }.trim('"', '\''))
    var geminiModel: String?
        get() = str("geminiModel")
        set(v) = put("geminiModel", v)

    // ---------- "Estou a fazer" (temporizador de tarefa) ----------

    /** Missão (chave da vez) a ser feita agora; "" = tarefa livre. */
    var doKey: String
        get() = str("doKey").orEmpty()
        set(v) = put("doKey", v)
    var doDay: String
        get() = str("doDay").orEmpty()
        set(v) = put("doDay", v)
    var doName: String
        get() = str("doName").orEmpty()
        set(v) = put("doName", v)
    var doStart: Long
        get() = long("doStart")
        set(v) = put("doStart", v)
    /** Quando acaba o tempo escolhido (0 = nada a correr). */
    var doUntil: Long
        get() = long("doUntil")
        set(v) = put("doUntil", v)
    /** Hora a que o tempo acabou mesmo (para o "a tempo"), 0 = ainda não. */
    var doEnded: Long
        get() = long("doEnded")
        set(v) = put("doEnded", v)
    var doVoice: Boolean
        get() = bool("doVoice", true)
        set(v) = put("doVoice", v)
    var doMinutes: Int
        get() = int("doMinutes", 15)
        set(v) = put("doMinutes", v.coerceIn(1, 180))
    val doRunning get() = doStart > 0L
    /** Pediste "+5 min" nesta tarefa (perde o "dentro do tempo"). */
    var doExtended: Boolean
        get() = p.getBoolean("doExtended", false)
        set(v) = put("doExtended", v)
    /** Minutos que demoraste nas últimas vezes desta missão (para o "costume"). */
    fun doHistory(key: String): List<Int> = (str("doHist:$key") ?: "").split(',').mapNotNull { it.toIntOrNull() }
    fun addDoHistory(key: String, minutes: Int) =
        put("doHist:$key", (doHistory(key) + minutes).takeLast(DoPoints.HISTORY).joinToString(","))

    // ---------- Manhã ----------

    /** Luz ao acordar: o ecrã clareia devagar nos 10 minutos antes do alarme. */
    var sunriseOn: Boolean
        get() = bool("sunriseOn", true)
        set(v) = put("sunriseOn", v)

    /** Frase que escreveste para ti; aparece quando o alarme toca e apaga-se depois. */
    var tomorrowNote: String
        get() = str("tomorrowNote").orEmpty()
        set(v) = put("tomorrowNote", v.take(200))

    /** Perder pontos por cada minuto que demoras a ficar acordado. */
    var penaltyOn: Boolean
        get() = bool("penaltyOn", true)
        set(v) = put("penaltyOn", v)
    var penaltyGrace: Int
        get() = int("penaltyGrace", Morning.GRACE_DEFAULT)
        set(v) = put("penaltyGrace", v.coerceIn(0, 15))
    /** Quando o alarme começou a tocar (0 = não está a tocar). */
    var ringSince: Long
        get() = long("ringSince")
        set(v) = put("ringSince", v)

    /** Tira pontos (e os minutos que valem). Os "pontos hoje" podem ficar negativos. */
    fun losePoints(points: Int, penalty: Boolean = true) = synchronized(BANK) {
        if (points <= 0 || pointsFrozen) return@synchronized
        bankMs -= points * 6_000L
        val today = today()
        val before = if (str("pointsDay") == today) int("pointsToday", 0) else 0
        put("pointsDay", today)
        put("pointsToday", before - points)
        addDay("pts", LocalDate.now(), -points.toLong())
        if (penalty) addDay("lost", LocalDate.now(), points.toLong())
        // desmarcar o que deu pontos também os tira do total (não dá para ganhar duas vezes)
        else put("totalPoints", (totalPoints - points).coerceAtLeast(0))
    }

    /** Primeiro passo: sair de casa e abrir o Duolingo logo depois de acordar dão pontos. */
    var firstStepOn: Boolean
        get() = bool("firstStepOn", true)
        set(v) = put("firstStepOn", v)
    /** Quando desligaste o último alarme (começa a contar o primeiro passo). */
    var wokeAt: Long
        get() = long("wokeAt")
        set(v) = put("wokeAt", v)
    /** O que já ganhaste hoje no primeiro passo ("casa", "duo"). */
    val firstStepGot: Set<String>
        get() = if (str("firstStepDay") == today()) p.getStringSet("firstStepGot", emptySet()) ?: emptySet() else emptySet()
    fun markFirstStep(key: String): Boolean {
        val got = firstStepGot
        if (key in got) return false
        p.edit().putString("firstStepDay", today()).putStringSet("firstStepGot", got + key).apply()
        return true
    }
    var homeLat: Double
        get() = java.lang.Double.longBitsToDouble(long("homeLat", java.lang.Double.doubleToLongBits(Double.NaN)))
        set(v) = put("homeLat", java.lang.Double.doubleToLongBits(v))
    var homeLon: Double
        get() = java.lang.Double.longBitsToDouble(long("homeLon", java.lang.Double.doubleToLongBits(Double.NaN)))
        set(v) = put("homeLon", java.lang.Double.doubleToLongBits(v))
    val hasHome get() = !homeLat.isNaN() && !homeLon.isNaN()
    /** Em casa? "in", "out" ou "" (não se sabe: as missões "só em casa" contam como sempre). */
    var homeState: String
        get() = str("casaEstado") ?: ""
        set(v) = put("casaEstado", v)
    /** Quando entraste ou saíste de casa pela última vez. */
    var homeSince: Long
        get() = long("casaDesde")
        set(v) = put("casaDesde", v)
    /** Avisar com uma notificação sempre que recebes pontos (pedido do David, 18 dez). */
    var pointsNoticeOn: Boolean
        get() = bool("avisoPontos", true)
        set(v) = put("avisoPontos", v)

    companion object {
        const val CONTAS = "contas"
        const val MEMORIA = "memoria"
        const val FRASE = "frase"
        const val ORDEM = "ordem"
        val ALL_TYPES = listOf(CONTAS, MEMORIA, FRASE, ORDEM)
        const val DEFAULT_TYPES = "contas,memoria,frase,ordem"
        const val REMOVAL_DELAY_MS = 24 * 60 * 60_000L
        val LONG_LOGS = setOf("pts", "used", "wake")
        const val FROZEN = "de férias ou em modo anónimo os pontos não contam"
        /** O saldo muda em várias linhas (bloqueio, Ligações, Health Connect): uma de cada vez. */
        private val BANK = Any()
    }
}
