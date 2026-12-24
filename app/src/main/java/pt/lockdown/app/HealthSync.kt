// Meditação: no connect-client 1.1.0 o MindfulnessSessionRecord ainda é experimental.
@file:OptIn(androidx.health.connect.client.feature.ExperimentalMindfulnessSessionApi::class)

package pt.lockdown.app

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.MindfulnessSessionRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant

/**
 * Lê os treinos que o Samsung Health, a app da Fitbit/Google Health ou outras apps guardam no
 * Health Connect e transforma as calorias em pontos: 1 kcal = 1 ponto, 10 pontos = 1 minuto.
 * As calorias são lidas em bruto e contadas por [Effort] (ver lá porquê). Treinos escritos à mão contam só pelo que o
 * relógio mediu nesse período.
 */
object HealthSync {
    val PERMISSIONS = setOf(
        HealthPermission.getReadPermission(ExerciseSessionRecord::class),
        HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class),
    )
    const val BACKGROUND = HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND
    /** Sono (Fitbit / Samsung Health), para o "como acordaste". Pedido à parte: os treinos funcionam sem ele. */
    val SLEEP = HealthPermission.getReadPermission(SleepSessionRecord::class)
    /** Meditação (Headspace, Calm…). Também à parte, e só onde o Health Connect já a suporta. */
    val MINDFULNESS = HealthPermission.getReadPermission(MindfulnessSessionRecord::class)

    fun mindfulnessSupported(ctx: Context): Boolean = available(ctx) && try {
        HealthConnectClient.getOrCreate(ctx).features.getFeatureStatus(HealthConnectFeatures.FEATURE_MINDFULNESS_SESSION) ==
            HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
    } catch (_: Exception) { false }

    suspend fun hasMindfulness(ctx: Context): Boolean {
        if (!mindfulnessSupported(ctx)) return false
        return MINDFULNESS in HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions()
    }

    /** Batimentos: prova de esforço quando o treino foi escrito à mão. À parte, como o sono. */
    val HEART = HealthPermission.getReadPermission(HeartRateRecord::class)

    suspend fun hasHeart(ctx: Context): Boolean =
        available(ctx) && HEART in HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions()

    /** O que pedir ao ligar: treinos, fundo, sono, batimentos e (se der) meditação. */
    fun requested(ctx: Context): Set<String> =
        PERMISSIONS + BACKGROUND + SLEEP + HEART + (if (mindfulnessSupported(ctx)) setOf(MINDFULNESS) else emptySet())

    // Treinos sem calorias (de apps como Strava ou Hevy, sem relógio): pontos por minuto, como o ginásio.
    const val MIN_MINUTES = 10
    const val POINTS_PER_MIN = 5
    const val MAX_MINUTES = 60

    // Meditação: pontos por minuto, até um máximo por dia.
    const val MIND_MIN_MINUTES = 3
    const val MIND_POINTS_PER_MIN = 5
    const val MIND_MAX_PER_DAY = 30
    /** Apps onde se escreve uma sessão à mão: essas entradas manuais não contam. */
    private val HAND_APPS = setOf("com.google.android.apps.healthdata", "com.google.android.healthconnect.controller",
        "com.android.healthconnect.controller", "com.sec.android.app.shealth", "com.google.android.apps.fitness")

    suspend fun hasSleep(ctx: Context): Boolean {
        if (!available(ctx)) return false
        return SLEEP in HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions()
    }

    private val AWAKE = setOf(SleepSessionRecord.STAGE_TYPE_AWAKE, SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED,
        SleepSessionRecord.STAGE_TYPE_OUT_OF_BED)

    /** A noite que acabou em [day] (sonos que começaram das 18:00 da véspera às 14:00), sem o tempo acordado na cama. */
    private suspend fun readNight(ctx: Context, day: java.time.LocalDate): SleepNight? {
        if (!hasSleep(ctx)) return null
        val zone = java.time.ZoneId.systemDefault()
        val from = day.minusDays(1).atTime(18, 0).atZone(zone).toInstant()
        val to = day.atTime(14, 0).atZone(zone).toInstant()
        val spans = readAll<SleepSessionRecord>(HealthConnectClient.getOrCreate(ctx), from, to).map { r ->
            SleepSpan(r.metadata.dataOrigin.packageName, r.startTime.toEpochMilli(), r.endTime.toEpochMilli(),
                r.stages.filter { it.stage in AWAKE }.map { it.startTime.toEpochMilli() to it.endTime.toEpochMilli() },
                r.stages.isNotEmpty())
        }
        return SleepNight.of(spans, day.atStartOfDay(zone).toInstant().toEpochMilli())
    }

    /** Guarda o sono de hoje (vai atualizando até às 15:00; depois só se ainda não chegou: a Fitbit sincroniza tarde). */
    suspend fun storeSleep(ctx: Context) {
        val p = Prefs(ctx)
        val today = java.time.LocalDate.now()
        val h = java.time.LocalTime.now().hour
        if (h < 5 || (h >= 15 && today in p.dayLog("sleep"))) return
        val n = readNight(ctx, today) ?: return
        p.setDay("sleep", today, n.minutes.toLong())
        p.lastNight = n
    }

    /**
     * A última noite, para as apps ligadas (Rota Curva). Normalmente já está guardada; se a de hoje ainda não chegou,
     * tenta ler, mas sem fazer esperar a outra app.
     */
    suspend fun lastNight(ctx: Context): SleepNight? {
        val p = Prefs(ctx)
        val today = java.time.LocalDate.now()
        val midnight = today.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        if ((p.lastNight?.woke ?: 0L) < midnight) try {
            kotlinx.coroutines.withTimeoutOrNull(NIGHT_WAIT_MS) { readNight(ctx, today) }?.let { p.lastNight = it }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {
            // Sem leitura em segundo plano ou com o Health Connect bloqueado: fica o que está guardado.
        }
        return p.lastNight?.takeIf { it.fresh(System.currentTimeMillis()) }
    }

    private const val NIGHT_WAIT_MS = 1_500L
    private const val PENDING_MAX_MS = 24 * 60 * 60_000L
    /** Até quantos dias para trás se vão buscar treinos e esforço (a Google Health às vezes atrasa-se dias). */
    const val LOOKBACK_DAYS = 7L

    /** Nome do treino quando a app não lhe deu título (ex.: a Google Health manda só o tipo). */
    fun typeName(type: Int): String = when (type) {
        ExerciseSessionRecord.EXERCISE_TYPE_SOCCER -> "Futebol"
        ExerciseSessionRecord.EXERCISE_TYPE_BOXING -> "Boxe"
        ExerciseSessionRecord.EXERCISE_TYPE_MARTIAL_ARTS -> "Artes marciais"
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING, ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> "Corrida"
        ExerciseSessionRecord.EXERCISE_TYPE_WALKING -> "Caminhada"
        ExerciseSessionRecord.EXERCISE_TYPE_HIKING -> "Caminhada na natureza"
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING, ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> "Bicicleta"
        ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING, ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING -> "Musculação"
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL, ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER -> "Natação"
        ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING -> "HIIT"
        ExerciseSessionRecord.EXERCISE_TYPE_BASKETBALL -> "Basquetebol"
        ExerciseSessionRecord.EXERCISE_TYPE_TENNIS -> "Ténis"
        ExerciseSessionRecord.EXERCISE_TYPE_YOGA -> "Ioga"
        else -> "Treino"
    }

    private val SOURCES = mapOf("com.fitbit.FitbitMobile" to "Google Health", "com.sec.android.app.shealth" to "Samsung Health",
        "com.google.android.apps.fitness" to "Google Fit", "android" to "Telemóvel")
    /** Apps que mandam dados ao Health Connect quando se abrem: ao sair delas, vale a pena ler logo. */
    val HEALTH_APPS = setOf("com.fitbit.FitbitMobile", "com.sec.android.app.shealth", "com.google.android.apps.fitness")

    private fun source(ctx: Context, pkg: String): String =
        SOURCES[pkg] ?: BlockScreen.appName(ctx, pkg).takeIf { it != "Esta app" } ?: pkg

    private val HM = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
    private fun hm(ms: Long) = Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).format(HM)
    private fun dayHm(ms: Long) = Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("d/M HH:mm"))

    /**
     * O que chegou ao Health Connect nos últimos [LOOKBACK_DAYS] dias: primeiro uma frase com o que se passa, depois dia
     * a dia as calorias de cada app, os treinos e os esforços vistos pelas calorias.
     */
    suspend fun report(ctx: Context): String {
        if (!available(ctx)) return "O Health Connect não está disponível neste telemóvel."
        if (!hasPermissions(ctx)) return "❌ Falta autorizar o LOCK Down a ler treinos e calorias no Health Connect."
        val client = HealthConnectClient.getOrCreate(ctx)
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.now()
        val now = Instant.now()
        val first = today.minusDays(LOOKBACK_DAYS - 1).atStartOfDay(zone).toInstant()
        val cal = spans(client, first.minus(Duration.ofHours(2)), now)
        val sessions = readAll<ExerciseSessionRecord>(client, first, now)
        val last = cal.filter { !it.manual }.maxOfOrNull { it.end } ?: 0L
        val out = StringBuilder()
        out.append(when {
            last == 0L -> "❌ Não chegou nenhuma caloria em $LOOKBACK_DAYS dias. $HOW_TO_FIX"
            now.toEpochMilli() - last > 24 * 3_600_000L -> "❌ As calorias pararam de chegar em ${dayHm(last)}. $HOW_TO_FIX"
            sessions.isEmpty() -> "⚠️ Chegam calorias (última: ${dayHm(last)}), mas nenhum treino em $LOOKBACK_DAYS dias. É uma falha " +
                "conhecida da Google Health. O LOCK Down conta na mesma o esforço, pelas calorias."
            else -> "✅ A chegar. Últimas calorias: ${dayHm(last)}."
        }).append('\n')
        if (BACKGROUND !in client.permissionController.getGrantedPermissions())
            out.append("⚠️ Sem leitura em segundo plano: só atualiza com o LOCK Down aberto.\n")
        Prefs(ctx).healthError?.let { out.append("⚠️ Último erro: $it\n") }
        val dayFmt = java.time.format.DateTimeFormatter.ofPattern("EEE d/M", java.util.Locale.forLanguageTag("pt-PT"))
        for (k in 0 until LOOKBACK_DAYS) {
            val d = today.minusDays(k)
            val a = d.atStartOfDay(zone).toInstant().toEpochMilli(); val b = d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            out.append("\n${d.format(dayFmt)}\n")
            val day = cal.filter { it.start in a until b }
            if (day.isEmpty()) out.append("  sem calorias\n")
            for ((key, l) in day.groupBy { it.app to it.active })
                out.append("  ${source(ctx, key.first)}: ${l.sumOf { it.kcal }.toInt()} kcal ${if (key.second) "ativas" else "no total"}\n")
            for (s in sessions.filter { it.startTime.toEpochMilli() in a until b }.sortedBy { it.startTime }) {
                val x = s.startTime.toEpochMilli(); val y = s.endTime.toEpochMilli()
                out.append("  🏃 ${hm(x)} ${s.title ?: typeName(s.exerciseType)} · ${(y - x) / 60_000L} min · " +
                    "${Effort.kcal(cal, x, y).toInt()} kcal · ${source(ctx, s.metadata.dataOrigin.packageName)}" +
                    (if (s.metadata.recordingMethod == Metadata.RECORDING_METHOD_MANUAL_ENTRY) " · escrito à mão" else "") +
                    (if (counts(s) == Sport.Counts.NO) " · não conta" else "") + "\n")
            }
            for (r in withContext(Dispatchers.Default) { Effort.runs(cal, align(a), align(b)) })
                out.append("  🔥 esforço ${hm(r.start)}–${hm(r.end)} · ${r.kcal} kcal\n")
        }
        return out.toString().trim()
    }

    private const val HOW_TO_FIX = "Abre a Google Health, vai às Ligações (Connections) › Apps parceiras › Health Connect, " +
        "confirma que pode escrever Exercício e Calorias, e toca em sincronizar."

    /**
     * "Falta um treino?": dizes quando foi e a app vê o que o relógio mediu nesse período. Só dá pontos pelo que foi
     * medido e ainda não contou. Devolve os pontos dados e a explicação.
     */
    suspend fun claim(ctx: Context, start: Long, minutes: Int): Pair<Int, String> = lock.withLock {
        if (!hasPermissions(ctx)) return@withLock 0 to "Falta autorizar o LOCK Down a ler o Health Connect."
        val prefs = Prefs(ctx)
        val end = start + minutes * 60_000L
        if (end > System.currentTimeMillis()) return@withLock 0 to "Esse treino ainda não acabou."
        if (prefs.pointsFrozen) return@withLock 0 to "Agora não conta: ${Prefs.FROZEN}. Tenta outra vez quando acabar."
        if (prefs.onVacation(end)) return@withLock 0 to "Nesse dia estavas de férias: não conta."
        if (start < prefs.healthSince) return@withLock 0 to "Isso foi antes de ligares o relógio ao LOCK Down."
        val client = HealthConnectClient.getOrCreate(ctx)
        val a = Instant.ofEpochMilli(start); val b = Instant.ofEpochMilli(end)
        readAll<ExerciseSessionRecord>(client, a.minus(Duration.ofHours(12)), b)
            .firstOrNull { counts(it) == Sport.Counts.NO && overlap(it, start, end) * 2 >= end - start }
            ?.let { return@withLock 0 to "A essa hora o relógio gravou \"${it.title ?: typeName(it.exerciseType)}\". Só contam ${Sport.WHAT}." }
        val cal = spans(client, a.minus(Duration.ofHours(2)), Instant.now())
        val kcal = measured(client, cal, start, end)
        if (Effort.covered(cal, start, end) == 0)
            return@withLock 0 to "A Google Health não mandou calorias desse período. $HOW_TO_FIX"
        if (kcal < minutes * CLAIM_KCAL_PER_MIN)
            return@withLock 0 to "O relógio só mediu $kcal kcal acima do repouso nesses $minutes min. Confirma a hora."
        val points = (kcal - prefs.creditedOverlapping(start, end)).coerceAtLeast(0)
        if (points < MIN_EXTRA) return@withLock 0 to "Esse treino já tinha contado."
        prefs.addPoints(points); prefs.addCredit(start, end, points); prefs.markWorkout(end)
        prefs.addRecentWorkout(end, "Treino que faltava", null, points, minutes, "kcal")
        points to "O relógio mediu $kcal kcal: +$points pontos."
    }

    /** how: "kcal" (pelas calorias), "min" (por minuto, sem calorias) ou "medita". */
    data class Workout(val title: String, val kcal: Int, val points: Int, val app: String? = null,
                       val minutes: Int = 0, val how: String = "kcal") {
        /** Título e texto da notificação. */
        fun notice(): Pair<String, String> {
            val from = app?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
            return when (how) {
                "medita" -> "🧘 $title: $minutes min$from" to "+$points pontos = +${points / 10} min de apps."
                "min" -> "$title$from: $minutes min" to "+$points pontos ($POINTS_PER_MIN por minuto, sem calorias)."
                else -> "$title$from: $kcal kcal" to "+$points pontos = +${points / 10} min de apps. Boa! 💪"
            }
        }
    }

    fun available(ctx: Context) =
        HealthConnectClient.getSdkStatus(ctx) == HealthConnectClient.SDK_AVAILABLE

    suspend fun hasPermissions(ctx: Context): Boolean {
        if (!available(ctx)) return false
        val granted = HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions()
        return granted.containsAll(PERMISSIONS)
    }

    /** Uma leitura de cada vez (a app aberta e o serviço podiam ler ao mesmo tempo e contar a dobrar). */
    private val lock = Mutex()

    /** Procura treinos novos e soma os pontos ao saldo. Devolve os treinos que contaram. */
    suspend fun sync(ctx: Context): List<Workout> = lock.withLock {
        try {
            syncNow(ctx)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e // (o ecrã fechou-se a meio: não é um erro do relógio)
        } catch (e: Exception) {
            Prefs(ctx).healthError = explain(e)
            throw e
        }
    }

    /** O Health Connect está bloqueado por dentro ("database is locked", captura do David de 22 dez)? */
    fun busy(e: Throwable?): Boolean = generateSequence(e) { it.cause }.take(6).any { t ->
        (t.message ?: "").let { "database is locked" in it || "SQLITE_BUSY" in it || "SQLiteDatabaseLocked" in it }
    }

    /** O erro em palavras que se percebem (e o que fazer). */
    fun explain(e: Throwable?): String = when {
        busy(e) -> "o Health Connect está bloqueado (erro do Android). Reinicia o telemóvel"
        else -> (e?.message ?: e?.javaClass?.simpleName ?: "erro").take(120)
    }

    /**
     * Um pedido ao Health Connect. Se a base de dados dele estiver ocupada (ex.: a Google Health a gravar dias de dados),
     * espera e tenta outra vez, até 4 vezes em cerca de 15 s.
     */
    private suspend fun <T> hc(f: suspend () -> T): T {
        for (wait in longArrayOf(1_500, 4_000, 9_000)) try { return f() } catch (e: Exception) {
            if (!busy(e)) throw e
            kotlinx.coroutines.delay(wait)
        }
        return f()
    }

    private fun align(ms: Long) = ms / Effort.SLICE_MS * Effort.SLICE_MS

    /** Lê todos os registos (o Health Connect dá no máximo 1000 de cada vez). Procura pela hora de início. */
    private suspend inline fun <reified T : Record> readAll(client: HealthConnectClient, from: Instant, to: Instant): List<T> {
        val out = mutableListOf<T>()
        var token: String? = null
        do {
            val req = ReadRecordsRequest(T::class, TimeRangeFilter.between(from, to), pageToken = token)
            val r = hc { client.readRecords(req) }
            out += r.records
            token = r.pageToken?.takeIf { it.isNotEmpty() }
        } while (token != null && out.size < 30_000)
        return out
    }

    /** Todas as calorias (totais e ativas, de todas as apps) que começam entre [from] e [to]. */
    private suspend fun spans(client: HealthConnectClient, from: Instant, to: Instant): List<CalSpan> =
        readAll<TotalCaloriesBurnedRecord>(client, from, to).map {
            CalSpan(it.startTime.toEpochMilli(), it.endTime.toEpochMilli(), it.energy.inKilocalories,
                it.metadata.dataOrigin.packageName, false, it.metadata.recordingMethod == Metadata.RECORDING_METHOD_MANUAL_ENTRY)
        } + readAll<ActiveCaloriesBurnedRecord>(client, from, to).map {
            CalSpan(it.startTime.toEpochMilli(), it.endTime.toEpochMilli(), it.energy.inKilocalories,
                it.metadata.dataOrigin.packageName, true, it.metadata.recordingMethod == Metadata.RECORDING_METHOD_MANUAL_ENTRY)
        }

    private fun counts(s: ExerciseSessionRecord) = Sport.counts(s.exerciseType, s.title)

    /** Quanto do treino [s] cai entre [a] e [b] (ms). */
    private fun overlap(s: ExerciseSessionRecord, a: Long, b: Long): Long =
        (minOf(s.endTime.toEpochMilli(), b) - maxOf(s.startTime.toEpochMilli(), a)).coerceAtLeast(0)

    /** Batimentos altos entre [a] e [b]? Prova que houve esforço, mesmo que as calorias tenham sido escritas à mão. */
    private suspend fun heartProof(client: HealthConnectClient, a: Long, b: Long): Boolean =
        (heartAvg(client, a, b) ?: 0.0) >= EFFORT_BPM

    /** Batimentos médios medidos entre [a] e [b], ou null (sem autorização ou sem medições que cheguem). */
    private suspend fun heartAvg(client: HealthConnectClient, a: Long, b: Long): Double? {
        if (HEART !in client.permissionController.getGrantedPermissions()) return null
        val bpm = readAll<HeartRateRecord>(client, Instant.ofEpochMilli(a).minus(Duration.ofHours(1)), Instant.ofEpochMilli(b))
            .filter { it.metadata.recordingMethod != Metadata.RECORDING_METHOD_MANUAL_ENTRY }
            .flatMap { it.samples }.filter { it.time.toEpochMilli() in a..b }.map { it.beatsPerMinute }
        return if (bpm.size >= 5) bpm.average() else null
    }

    /** Calorias em que se pode confiar: as medidas ou, com batimentos altos a provar, também as escritas à mão. */
    private suspend fun measured(client: HealthConnectClient, cal: List<CalSpan>, a: Long, b: Long): Int {
        val real = Effort.kcal(cal.filter { !it.manual }, a, b)
        val minutes = (b - a) / 60_000L
        if (real >= minutes * CLAIM_KCAL_PER_MIN || cal.none { it.manual } || !heartProof(client, a, b)) return real.toInt()
        return maxOf(real, Effort.kcal(cal, a, b)).toInt()
    }

    private suspend fun syncNow(ctx: Context): List<Workout> {
        val prefs = Prefs(ctx)
        if (!hasPermissions(ctx)) {
            if (prefs.healthSince > 0L) prefs.healthError = "falta a autorização do Health Connect"
            return emptyList()
        }
        // De férias ou em modo anónimo os pontos não entram: espera, senão um treino de antes ficava visto sem dar nada.
        if (prefs.pointsFrozen) return emptyList()
        val client = HealthConnectClient.getOrCreate(ctx)
        val now = Instant.now()
        val nowMs = now.toEpochMilli()
        // Só contam treinos acabados depois de ligares o Health Connect (no máximo 7 dias para trás: a Google Health
        // às vezes só sincroniza dias depois).
        val since = maxOf(Instant.ofEpochMilli(prefs.healthSince), now.minus(Duration.ofDays(LOOKBACK_DAYS)))
        // As versões antigas davam os treinos escritos à mão como vistos sem dar pontos: volta a ver tudo uma vez
        // (o que já deu pontos está nos créditos e não conta outra vez).
        if (!prefs.healthV2) { prefs.healthProcessed = emptySet(); prefs.healthV2 = true }
        val done = prefs.healthProcessed.toMutableSet()
        val sessions = readAll<ExerciseSessionRecord>(client, since, now)
        // As caminhadas e afins não ficam como vistas: se corrigires o tipo na Google Health, passam a contar.
        val open = sessions.filter { it.metadata.id !in done && !it.endTime.isBefore(since) && counts(it) != Sport.Counts.NO }
            .sortedBy { it.startTime }
        val detectAt = align(maxOf(since.toEpochMilli(), prefs.detectFrom))
        val first = listOfNotNull(detectAt, open.minOfOrNull { it.startTime.toEpochMilli() },
            prefs.pendingWorkouts.minOfOrNull { it.start }).min()
        val cal = spans(client, Instant.ofEpochMilli(first).minus(Duration.ofHours(2)), now)
        cal.filter { !it.manual }.maxOfOrNull { it.end }?.let { if (it > prefs.lastHealthData) prefs.lastHealthData = it }

        // Para o "Está tudo a funcionar?": o último treino que chegou do relógio (a Fitbit às vezes só manda calorias).
        sessions.filter { it.metadata.recordingMethod != Metadata.RECORDING_METHOD_MANUAL_ENTRY }
            .maxOfOrNull { it.endTime.toEpochMilli() }
            ?.let { if (it > prefs.lastHealthWorkout) prefs.lastHealthWorkout = it }
        val result = mutableListOf<Workout>()
        var watch: Boolean? = null
        for (s in open) {
            val a = s.startTime.toEpochMilli(); val b = s.endTime.toEpochMilli()
            val minutes = ((b - a) / 60_000L).toInt()
            val title = s.title?.takeIf { it.isNotBlank() } ?: typeName(s.exerciseType)
            val app = source(ctx, s.metadata.dataOrigin.packageName)
            if (prefs.onVacation(b)) { done += s.metadata.id; prefs.addRecentWorkout(b, title, app, 0, minutes, "ferias"); continue }
            val manual = s.metadata.recordingMethod == Metadata.RECORDING_METHOD_MANUAL_ENTRY
            // Com relógio, espera pelas calorias até ao fim do treino (no máximo 24 h). Sem relógio (só Strava,
            // Hevy…) conta logo.
            if (nowMs - b < PENDING_MAX_MS && !Effort.complete(cal, a, b, nowMs) &&
                (watch ?: hasRecentCalories(client, now).also { watch = it })) continue
            val earned: Int
            val how: String
            if (manual) {
                // Escrito à mão (ex.: futebol registado depois do jogo): conta pelo que o relógio mediu, nunca pelo que
                // foi escrito. Sem medição fica por tratar: se as calorias chegarem nos próximos dias, conta.
                earned = measured(client, cal, a, b)
                how = if (earned > 0) "kcal" else "manual"
            } else if (Effort.covered(cal, a, b) * 2 < minutes) {
                if (minutes < MIN_MINUTES) { done += s.metadata.id; prefs.addRecentWorkout(b, title, app, 0, minutes, "curto"); continue }
                earned = minutes.coerceAtMost(MAX_MINUTES) * POINTS_PER_MIN
                how = "min"
            } else {
                earned = Effort.kcal(cal, a, b).toInt()
                how = "kcal"
            }
            if (how != "manual" && counts(s) == Sport.Counts.IF_HARD &&
                (how == "min" || !Sport.hard(earned, minutes, heartAvg(client, a, b)))) {
                done += s.metadata.id; prefs.addRecentWorkout(b, title, app, 0, minutes, "fraco"); continue
            }
            if (earned > 0 || !manual) done += s.metadata.id
            // Se já recebeste pontos por esse período (ginásio, treino caseiro), só soma a diferença.
            val points = (earned - prefs.creditedOverlapping(a, b)).coerceAtLeast(0)
            if (points > 0) { prefs.addPoints(points); prefs.addCredit(a, b, points) }
            if (points > 0) prefs.markWorkout(b)
            prefs.addRecentWorkout(b, title, app, points, minutes, how)
            if (points > 0) result += Workout(title, earned, points, app, minutes, how)
        }
        prefs.healthProcessed = done
        // Cada parte tem o seu try: um erro numa não pode parar as outras (nem ficar escondido).
        var error: String? = null
        suspend fun part(name: String, f: suspend () -> Unit) = try { f() } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { error = "$name: ${explain(e)}" }
        part("treino caseiro") { result += verifyPending(ctx, cal) }
        part("esforço") { result += detectUntracked(client, prefs, cal, sessions, detectAt, nowMs) }
        part("meditação") { result += syncMindfulness(ctx, client, since, now) }
        part("sono") { storeSleep(ctx) }
        prefs.lastHealthSync = System.currentTimeMillis()
        prefs.healthError = error
        return result
    }

    /** Batimentos médios a partir dos quais houve mesmo esforço. */
    private const val EFFORT_BPM = 110.0
    /** Calorias por minuto (acima do repouso) para um treino escrito à mão ou reclamado contar. */
    private const val CLAIM_KCAL_PER_MIN = 2
    /** Diferenças mais pequenas do que isto são arredondamentos: não dão pontos. */
    private const val MIN_EXTRA = 10

    /**
     * Exercício sem treino registado (David, 20 dez): a Google Health manda as calorias mas muitas vezes não manda o
     * treino. Se o relógio mediu 30 min ou mais de esforço a sério, conta pelas calorias. O que já deu pontos nesse
     * período (treino, ginásio, treino caseiro) é descontado, por isso nunca conta duas vezes.
     */
    private suspend fun detectUntracked(client: HealthConnectClient, prefs: Prefs, cal: List<CalSpan>,
                                        sessions: List<ExerciseSessionRecord>, from: Long, now: Long): List<Workout> {
        val last = cal.filter { !it.manual }.maxOfOrNull { it.end } ?: return emptyList()
        // Até onde já há dados, menos 1 h (o treino gravado pode chegar logo a seguir e fica com o nome certo).
        val to = align(minOf(now - 60 * 60_000L, last))
        if (to <= from) return emptyList()
        val out = mutableListOf<Workout>()
        // Volta sempre a ver os últimos 45 min: um esforço pode ter começado mesmo no fim.
        var next = maxOf(from, to - 3 * Effort.SLICE_MS)
        for (r in withContext(Dispatchers.Default) { Effort.runs(cal, from, to) }) {
            // Esforço que chega ao fim do que já se pode ver: fica para a próxima vez (pode continuar).
            if (r.end >= to - Effort.SLICE_MS && now - r.end < 3 * 3_600_000L) { next = r.start; break }
            next = maxOf(next, r.end)
            // Já há um treino gravado (e contado) para a maior parte deste tempo.
            if (prefs.onVacation(r.end) || sessions.any { s ->
                    val x = maxOf(s.startTime.toEpochMilli(), r.start); val y = minOf(s.endTime.toEpochMilli(), r.end)
                    (y - x) * 2 >= r.end - r.start && prefs.creditedOverlapping(x, y) > 0
                }) continue
            // Caminhada gravada nesse tempo: se for quase tudo, não conta; se for um bocado, desconta-se esse bocado.
            val walks = sessions.filter { counts(it) == Sport.Counts.NO && overlap(it, r.start, r.end) > 0 }
            if (walks.any { overlap(it, r.start, r.end) * 2 >= r.end - r.start }) continue
            val walked = walks.sumOf { Effort.kcal(cal, maxOf(it.startTime.toEpochMilli(), r.start), minOf(it.endTime.toEpochMilli(), r.end)) }
            val pts = r.kcal - walked.toInt() - prefs.creditedOverlapping(r.start, r.end)
            if (pts < MIN_EXTRA) continue
            val minutes = ((r.end - r.start) / 60_000L).toInt()
            // A Google Health muitas vezes não manda a caminhada, só as calorias: andar depressa não é treino.
            if (!Sport.hard(r.kcal, minutes, heartAvg(client, r.start, r.end))) continue
            prefs.addPoints(pts); prefs.addCredit(r.start, r.end, pts)
            prefs.markWorkout(r.end)
            prefs.addRecentWorkout(r.end, "Exercício medido pelo relógio", null, pts, minutes, "kcal")
            out += Workout("Exercício medido pelo relógio", r.kcal, pts, null, minutes, "kcal")
        }
        prefs.detectFrom = next
        return out
    }

    /** Há calorias de algum relógio nos últimos 3 dias? (sem relógio, um treino sem calorias conta logo por minuto) */
    private suspend fun hasRecentCalories(client: HealthConnectClient, now: Instant): Boolean {
        val range = TimeRangeFilter.between(now.minus(Duration.ofDays(3)), now)
        return hc { client.readRecords(ReadRecordsRequest(TotalCaloriesBurnedRecord::class, range, pageSize = 1)) }.records.isNotEmpty() ||
            hc { client.readRecords(ReadRecordsRequest(ActiveCaloriesBurnedRecord::class, range, pageSize = 1)) }.records.isNotEmpty()
    }

    /**
     * Meditação (pedido do David, 18 dez): sessões do Headspace, Calm… no Health Connect dão pontos por minuto,
     * até [MIND_MAX_PER_DAY] min por dia. Sessões curtas ou escritas à mão não contam.
     */
    private suspend fun syncMindfulness(ctx: Context, client: HealthConnectClient, since: Instant, now: Instant): List<Workout> {
        if (!mindfulnessSupported(ctx)) return emptyList()
        if (MINDFULNESS !in client.permissionController.getGrantedPermissions()) return emptyList()
        val prefs = Prefs(ctx)
        val recs = readAll<MindfulnessSessionRecord>(client, since, now)
        val done = prefs.mindProcessed.toMutableSet()
        val out = mutableListOf<Workout>()
        for (r in recs.sortedBy { it.endTime }) {
            val id = r.metadata.id
            if (id in done) continue
            done += id
            val origin = r.metadata.dataOrigin.packageName
            if (r.metadata.recordingMethod == Metadata.RECORDING_METHOD_MANUAL_ENTRY && origin in HAND_APPS) continue
            val min = Duration.between(r.startTime, r.endTime).toMinutes().toInt()
            if (min < MIND_MIN_MINUTES || prefs.onVacation(r.endTime.toEpochMilli())) continue
            val day = r.endTime.atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            val used = (prefs.dayLog("medita")[day] ?: 0L).toInt()
            val count = min.coerceAtMost(MIND_MAX_PER_DAY - used)
            if (count <= 0) continue
            prefs.setDay("medita", day, (used + count).toLong())
            val pts = count * MIND_POINTS_PER_MIN
            prefs.addPoints(pts)
            val app = BlockScreen.appName(ctx, origin).takeIf { it != "Esta app" }
            prefs.addRecentWorkout(r.endTime.toEpochMilli(), r.title ?: "Meditação", app, pts, count, "medita")
            out += Workout(r.title ?: "Meditação", 0, pts, app, count, "medita")
        }
        prefs.mindProcessed = done
        return out
    }

    /** Minutos de meditação que já deram pontos hoje. */
    fun mindToday(p: Prefs): Int = (p.dayLog("medita")[java.time.LocalDate.now()] ?: 0L).toInt()

    /** Treinos caseiros à espera de confirmação: quando a Fitbit sincronizar, dá os pontos pelas calorias. */
    private fun verifyPending(ctx: Context, cal: List<CalSpan>): List<Workout> {
        val prefs = Prefs(ctx)
        val keep = mutableListOf<PendingWorkout>()
        val result = mutableListOf<Workout>()
        val now = System.currentTimeMillis()
        val real = cal.filter { !it.manual }
        for (w in prefs.pendingWorkouts) {
            if (prefs.onVacation(w.end)) continue
            if (!Effort.complete(real, w.start, w.end, now)) {
                if (now - w.end < PENDING_MAX_MS) keep += w
                else Notify.points(ctx, "Treino caseiro sem dados",
                    "A Fitbit não enviou calorias desse treino em 24 h, por isso não deu pontos.")
                continue
            }
            val kcal = Effort.kcal(real, w.start, w.end).toInt()
            val points = (kcal - prefs.creditedOverlapping(w.start, w.end)).coerceAtLeast(0)
            if (points > 0) { prefs.addPoints(points); prefs.addCredit(w.start, w.end, points) }
            prefs.markWorkout(w.end)
            prefs.totalSquats += prefs.homeSquats
            result += Workout("Treino caseiro", kcal, points)
        }
        prefs.pendingWorkouts = keep
        return result
    }
}
