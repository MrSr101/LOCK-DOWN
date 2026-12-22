// Meditação: no connect-client 1.1.0 o MindfulnessSessionRecord ainda é experimental.
@file:OptIn(androidx.health.connect.client.feature.ExperimentalMindfulnessSessionApi::class)

package pt.lockdown.app

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.MindfulnessSessionRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateGroupByDurationRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.Instant

/**
 * Lê os treinos que o Samsung Health, a app da Fitbit/Google Health ou outras apps guardam no
 * Health Connect e transforma as calorias em pontos: 1 kcal = 1 ponto, 10 pontos = 1 minuto.
 * Treinos escritos à mão (entrada manual) não contam.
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

    /** O que pedir ao ligar: treinos, fundo, sono e (se der) meditação. */
    fun requested(ctx: Context): Set<String> =
        PERMISSIONS + BACKGROUND + SLEEP + (if (mindfulnessSupported(ctx)) setOf(MINDFULNESS) else emptySet())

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

    /**
     * Minutos de sono da noite que acabou em [day] (das 18:00 da véspera às 14:00).
     * Se duas apps registarem a mesma noite (ex.: Fitbit e Samsung Health), não conta a dobrar.
     */
    suspend fun sleepMinutes(ctx: Context, day: java.time.LocalDate = java.time.LocalDate.now()): Int? {
        if (!hasSleep(ctx)) return null
        val zone = java.time.ZoneId.systemDefault()
        val from = day.minusDays(1).atTime(18, 0).atZone(zone).toInstant()
        val to = day.atTime(14, 0).atZone(zone).toInstant()
        val recs = HealthConnectClient.getOrCreate(ctx).readRecords(
            ReadRecordsRequest(SleepSessionRecord::class, TimeRangeFilter.between(from, to))
        ).records
        if (recs.isEmpty()) return null
        val spans = recs.map { it.startTime.toEpochMilli() to it.endTime.toEpochMilli() }.sortedBy { it.first }
        var total = 0L
        var curStart = spans[0].first
        var curEnd = spans[0].second
        for ((a, b) in spans.drop(1)) {
            if (a > curEnd) { total += curEnd - curStart; curStart = a; curEnd = b } else curEnd = maxOf(curEnd, b)
        }
        total += curEnd - curStart
        return (total / 60_000L).toInt()
    }

    /** Guarda o sono de hoje (vai atualizando até às 14:00, porque a Fitbit sincroniza tarde). */
    suspend fun storeSleep(ctx: Context) {
        val h = java.time.LocalTime.now().hour
        if (h < 5 || h >= 15) return
        val m = sleepMinutes(ctx) ?: return
        Prefs(ctx).setDay("sleep", java.time.LocalDate.now(), m.toLong())
    }

    /** Gasto em repouso aproximado, para quando só há calorias totais. */
    private const val REST_KCAL_PER_MIN = 1.2

    private const val PENDING_MAX_MS = 24 * 60 * 60_000L
    /** Até quantos dias para trás se vão buscar treinos e esforço (a Google Health às vezes atrasa-se dias). */
    const val LOOKBACK_DAYS = 7L

    /** Nome do treino quando a app não lhe deu título (ex.: a Google Health manda só o tipo). */
    fun typeName(type: Int): String = when (type) {
        ExerciseSessionRecord.EXERCISE_TYPE_SOCCER -> "Futebol"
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

    /**
     * O que chegou da Google Health / Health Connect nos últimos [LOOKBACK_DAYS] dias, dia a dia: calorias e treinos.
     * Para ver porque é que um treino não contou (pedido do David, 22 dez: "melhorar a ligação à Google Health").
     */
    suspend fun report(ctx: Context): String {
        val client = HealthConnectClient.getOrCreate(ctx)
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.now()
        val dayFmt = java.time.format.DateTimeFormatter.ofPattern("EEE d/M", java.util.Locale.forLanguageTag("pt-PT"))
        val hm = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        val out = StringBuilder()
        val bg = try { BACKGROUND in client.permissionController.getGrantedPermissions() } catch (_: Exception) { false }
        if (!bg) out.append("⚠️ Sem leitura em segundo plano: só atualiza com o LOCK Down aberto.\n\n")
        for (k in 0 until LOOKBACK_DAYS.toInt()) {
            val d = today.minusDays(k.toLong())
            val from = d.atStartOfDay(zone).toInstant(); val to = d.plusDays(1).atStartOfDay(zone).toInstant()
            val agg = client.aggregate(AggregateRequest(
                setOf(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL, TotalCaloriesBurnedRecord.ENERGY_TOTAL),
                TimeRangeFilter.between(from, to)))
            val total = agg[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories?.toInt()
            val active = agg[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories?.toInt()
            out.append(d.format(dayFmt)).append(": ")
                .append(if (total == null && active == null) "sem calorias" else
                    listOfNotNull(total?.let { "$it kcal no total" }, active?.let { "$it ativas" }).joinToString(" · "))
                .append('\n')
            val sessions = client.readRecords(ReadRecordsRequest(ExerciseSessionRecord::class, TimeRangeFilter.between(from, to))).records
            for (s in sessions.sortedBy { it.startTime }) {
                val min = Duration.between(s.startTime, s.endTime).toMinutes()
                val app = BlockScreen.appName(ctx, s.metadata.dataOrigin.packageName)
                val hand = if (s.metadata.recordingMethod == Metadata.RECORDING_METHOD_MANUAL_ENTRY) " · escrito à mão" else ""
                out.append("   ${s.startTime.atZone(zone).format(hm)} ${s.title ?: typeName(s.exerciseType)} · $min min · $app$hand\n")
            }
            if (sessions.isEmpty()) out.append("   sem treinos gravados\n")
        }
        return out.toString().trim()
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

    /** Procura treinos novos e soma os pontos ao saldo. Devolve os treinos que contaram. */
    suspend fun sync(ctx: Context): List<Workout> = try {
        syncNow(ctx).also { Prefs(ctx).healthError = null }
    } catch (e: Exception) {
        Prefs(ctx).healthError = (e.message ?: e.javaClass.simpleName).take(80)
        throw e
    }

    private suspend fun syncNow(ctx: Context): List<Workout> {
        if (!hasPermissions(ctx)) return emptyList()
        val prefs = Prefs(ctx)
        val client = HealthConnectClient.getOrCreate(ctx)
        val now = Instant.now()
        // Só contam treinos acabados depois de ligares o Health Connect (no máximo 7 dias para trás: a Google Health
        // às vezes só sincroniza dias depois).
        val since = maxOf(Instant.ofEpochMilli(prefs.healthSince), now.minus(Duration.ofDays(LOOKBACK_DAYS)))
        val sessions = client.readRecords(
            ReadRecordsRequest(ExerciseSessionRecord::class, TimeRangeFilter.between(since, now))
        ).records

        // Para o "Está tudo a funcionar?": o último treino que chegou do relógio (a Fitbit às vezes só manda calorias).
        sessions.filter { it.metadata.recordingMethod != Metadata.RECORDING_METHOD_MANUAL_ENTRY }
            .maxOfOrNull { it.endTime.toEpochMilli() }
            ?.let { if (it > prefs.lastHealthWorkout) prefs.lastHealthWorkout = it }
        val done = prefs.healthProcessed.toMutableSet()
        val result = mutableListOf<Workout>()
        var watch: Boolean? = null
        for (s in sessions) {
            val id = s.metadata.id
            if (id in done) continue
            if (s.endTime.isBefore(since)) continue
            val minutes = Duration.between(s.startTime, s.endTime).toMinutes().toInt()
            val app = BlockScreen.appName(ctx, s.metadata.dataOrigin.packageName).takeIf { it != "Esta app" }
            val title0 = s.title ?: typeName(s.exerciseType)
            if (s.metadata.recordingMethod == Metadata.RECORDING_METHOD_MANUAL_ENTRY) {
                // Escrito à mão (ex.: futebol registado depois do jogo): conta pelas calorias que o relógio mediu
                // nesse período, nunca pelo que foi escrito (David, 20 dez: 1 h de futebol, 1000 kcal e nada).
                if (Duration.between(s.endTime, now) < Duration.ofMillis(PENDING_MAX_MS) && !hasDataUntil(client, s.endTime)) continue
                done += id
                val measured = measuredKcal(client, s.startTime, s.endTime)
                val pts = (measured - prefs.creditedOverlapping(s.startTime.toEpochMilli(), s.endTime.toEpochMilli())).coerceAtLeast(0)
                if (pts > 0) { prefs.addPoints(pts); prefs.addCredit(s.startTime.toEpochMilli(), s.endTime.toEpochMilli(), pts) }
                if (measured > 0) prefs.markWorkout(s.endTime.toEpochMilli())
                prefs.addRecentWorkout(s.endTime.toEpochMilli(), title0, app, pts, minutes, if (measured > 0) "kcal" else "manual")
                if (pts > 0) result += Workout(title0, measured, pts, app, minutes, "kcal")
                continue
            }
            val kcal = kcalBetween(client, s.startTime, s.endTime)
            val earned: Int
            val how: String
            if (kcal <= 0) {
                // Com relógio (há calorias dos últimos dias), a Fitbit às vezes manda o treino antes das calorias:
                // tenta outra vez (até 24 h depois do fim). Sem relógio (só Strava, Hevy…), conta logo por minuto.
                val w = watch ?: hasRecentCalories(client, now).also { watch = it }
                val fresh = Duration.between(s.endTime, now) < Duration.ofMillis(PENDING_MAX_MS)
                if (w && fresh && !hasDataUntil(client, s.endTime)) continue
                done += id
                if (minutes < MIN_MINUTES) { prefs.addRecentWorkout(s.endTime.toEpochMilli(), title0, app, 0, minutes, "curto"); continue }
                earned = minutes.coerceAtMost(MAX_MINUTES) * POINTS_PER_MIN
                how = "min"
            } else {
                done += id
                earned = kcal
                how = "kcal"
            }

            // Se já recebeste pontos por esse período (ginásio, treino caseiro), só soma a diferença.
            val from = s.startTime.toEpochMilli(); val to = s.endTime.toEpochMilli()
            val already = prefs.creditedOverlapping(from, to)
            val points = (earned - already).coerceAtLeast(0)
            if (points > 0) { prefs.addPoints(points); prefs.addCredit(from, to, points) }
            prefs.markWorkout(to)
            val title = s.title ?: typeName(s.exerciseType)
            prefs.addRecentWorkout(to, title, app, points, minutes, how)
            result += Workout(title, kcal, points, app, minutes, how)
        }
        prefs.healthProcessed = done
        result += verifyPending(ctx, client)
        try { result += detectUntracked(ctx, client, since, now) } catch (_: Exception) {}
        try { result += syncMindfulness(ctx, client, since, now) } catch (_: Exception) {}
        prefs.lastHealthSync = System.currentTimeMillis()
        try { storeSleep(ctx) } catch (_: Exception) {}
        return result
    }

    /** Calorias gastas entre [start] e [end], tiradas do Health Connect (a Fitbit calcula-as pelos batimentos). */
    private suspend fun kcalBetween(client: HealthConnectClient, start: Instant, end: Instant): Int {
        val agg = client.aggregate(
            AggregateRequest(
                setOf(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL, TotalCaloriesBurnedRecord.ENERGY_TOTAL),
                TimeRangeFilter.between(start, end),
            )
        )
        val minutes = Duration.between(start, end).toMinutes()
        val active = agg[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories
        val total = agg[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories
        return (active?.takeIf { it > 0 } ?: total?.let { it - minutes * REST_KCAL_PER_MIN } ?: 0.0)
            .coerceAtLeast(0.0).toInt()
    }

    /** Calorias medidas pelo relógio (sem as escritas à mão) entre [start] e [end], já sem o gasto em repouso. */
    private suspend fun measuredKcal(client: HealthConnectClient, start: Instant, end: Instant): Int {
        val recs = client.readRecords(ReadRecordsRequest(TotalCaloriesBurnedRecord::class, TimeRangeFilter.between(start, end))).records
            .filter { it.metadata.recordingMethod != Metadata.RECORDING_METHOD_MANUAL_ENTRY }
        var kcal = 0.0
        for (r in recs) {
            val len = Duration.between(r.startTime, r.endTime).toMillis().coerceAtLeast(1)
            val inside = Duration.between(maxOf(r.startTime, start), minOf(r.endTime, end)).toMillis().coerceAtLeast(0)
            kcal += r.energy.inKilocalories * inside / len
        }
        val minutes = Duration.between(start, end).toMinutes()
        return (kcal - minutes * REST_KCAL_PER_MIN).coerceAtLeast(0.0).toInt()
    }

    /** Fatias de 15 min com pelo menos isto de calorias acima do repouso (≈ 6 kcal/min: correr, futebol, bicicleta). */
    private const val SLICE_MIN = 15L
    private const val SLICE_ACTIVE_KCAL = 75.0
    /** Pelo menos 2 fatias seguidas (30 min). */
    private const val RUN_SLICES = 2

    /**
     * Exercício sem treino registado (David, 20 dez: a Fitbit Air nem sempre grava o futebol como treino):
     * se o relógio mediu 30 min seguidos ou mais de esforço a sério, conta pelas calorias. O que já deu pontos nesse
     * período (treino, ginásio, treino caseiro) é descontado, por isso nunca conta duas vezes.
     */
    private suspend fun detectUntracked(ctx: Context, client: HealthConnectClient, since: Instant, now: Instant): List<Workout> {
        val prefs = Prefs(ctx)
        if (!hasRecentCalories(client, now)) return emptyList()
        val slice = Duration.ofMinutes(SLICE_MIN)
        fun align(t: Instant) = Instant.ofEpochMilli(t.toEpochMilli() / slice.toMillis() * slice.toMillis())
        val from = align(maxOf(since, Instant.ofEpochMilli(prefs.detectFrom)))
        // Só fatias com 3 h e já com dados do relógio depois delas (a Fitbit sincroniza aos bocados).
        val to = align(now.minus(Duration.ofHours(3)))
        if (!to.isAfter(from) || !hasDataUntil(client, to)) return emptyList()
        // Aos bocados de um dia (pedidos mais pequenos ao Health Connect).
        val all = mutableListOf<androidx.health.connect.client.aggregate.AggregationResultGroupedByDuration>()
        var a = from
        while (a.isBefore(to)) {
            val b = minOf(a.plus(Duration.ofDays(1)), to)
            all += client.aggregateGroupByDuration(AggregateGroupByDurationRequest(
                setOf(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL, TotalCaloriesBurnedRecord.ENERGY_TOTAL),
                TimeRangeFilter.between(a, b), slice))
            a = b
        }
        val groups = all.sortedBy { it.startTime }
        val active = groups.map { g ->
            val a = g.result[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories
            val t = g.result[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories
            g.startTime to (a?.takeIf { it > 0 } ?: t?.let { it - SLICE_MIN * REST_KCAL_PER_MIN } ?: 0.0)
        }
        val out = mutableListOf<Workout>()
        var next = to
        var i = 0
        while (i < active.size) {
            if (active[i].second < SLICE_ACTIVE_KCAL) { i++; continue }
            var j = i
            while (j + 1 < active.size && active[j + 1].second >= SLICE_ACTIVE_KCAL &&
                active[j + 1].first == active[j].first.plus(slice)) j++
            // Esforço que chega ao fim do que já se pode ver: fica para a próxima vez (pode continuar).
            if (j == active.size - 1) { next = active[i].first; break }
            if (j - i + 1 >= RUN_SLICES) {
                val start = active[i].first; val end = active[j].first.plus(slice)
                val kcal = (i..j).sumOf { active[it].second }.toInt()
                val pts = (kcal - prefs.creditedOverlapping(start.toEpochMilli(), end.toEpochMilli())).coerceAtLeast(0)
                val minutes = ((j - i + 1) * SLICE_MIN).toInt()
                if (pts > 0) {
                    prefs.addPoints(pts); prefs.addCredit(start.toEpochMilli(), end.toEpochMilli(), pts)
                    prefs.markWorkout(end.toEpochMilli())
                    prefs.addRecentWorkout(end.toEpochMilli(), "Exercício medido pelo relógio", null, pts, minutes, "kcal")
                    out += Workout("Exercício medido pelo relógio", kcal, pts, null, minutes, "kcal")
                }
            }
            i = j + 1
        }
        prefs.detectFrom = next.toEpochMilli()
        return out
    }

    /** Há calorias de algum relógio nos últimos 3 dias? (sem relógio, um treino sem calorias conta logo por minuto) */
    private suspend fun hasRecentCalories(client: HealthConnectClient, now: Instant): Boolean {
        val range = TimeRangeFilter.between(now.minus(Duration.ofDays(3)), now)
        return client.readRecords(ReadRecordsRequest(TotalCaloriesBurnedRecord::class, range, pageSize = 1)).records.isNotEmpty() ||
            client.readRecords(ReadRecordsRequest(ActiveCaloriesBurnedRecord::class, range, pageSize = 1)).records.isNotEmpty()
    }

    /**
     * Meditação (pedido do David, 18 dez): sessões do Headspace, Calm… no Health Connect dão pontos por minuto,
     * até [MIND_MAX_PER_DAY] min por dia. Sessões curtas ou escritas à mão não contam.
     */
    private suspend fun syncMindfulness(ctx: Context, client: HealthConnectClient, since: Instant, now: Instant): List<Workout> {
        if (!mindfulnessSupported(ctx)) return emptyList()
        if (MINDFULNESS !in client.permissionController.getGrantedPermissions()) return emptyList()
        val prefs = Prefs(ctx)
        val recs = client.readRecords(ReadRecordsRequest(MindfulnessSessionRecord::class, TimeRangeFilter.between(since, now))).records
        val done = prefs.mindProcessed.toMutableSet()
        val out = mutableListOf<Workout>()
        for (r in recs.sortedBy { it.endTime }) {
            val id = r.metadata.id
            if (id in done) continue
            done += id
            val origin = r.metadata.dataOrigin.packageName
            if (r.metadata.recordingMethod == Metadata.RECORDING_METHOD_MANUAL_ENTRY && origin in HAND_APPS) continue
            val min = Duration.between(r.startTime, r.endTime).toMinutes().toInt()
            if (min < MIND_MIN_MINUTES) continue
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

    /** Já chegaram ao telemóvel dados de calorias até ao fim do treino? (a Fitbit sincroniza com atraso) */
    private suspend fun hasDataUntil(client: HealthConnectClient, end: Instant): Boolean {
        val range = TimeRangeFilter.after(end.minus(Duration.ofMinutes(2)))
        val total = client.readRecords(ReadRecordsRequest(TotalCaloriesBurnedRecord::class, range, pageSize = 1)).records
        if (total.isNotEmpty()) return true
        return client.readRecords(ReadRecordsRequest(ActiveCaloriesBurnedRecord::class, range, pageSize = 1)).records.isNotEmpty()
    }

    /** Treinos caseiros à espera de confirmação: quando a Fitbit sincronizar, dá os pontos pelas calorias. */
    private suspend fun verifyPending(ctx: Context, client: HealthConnectClient): List<Workout> {
        val prefs = Prefs(ctx)
        val keep = mutableListOf<PendingWorkout>()
        val result = mutableListOf<Workout>()
        val now = System.currentTimeMillis()
        for (w in prefs.pendingWorkouts) {
            val start = Instant.ofEpochMilli(w.start)
            val end = Instant.ofEpochMilli(w.end)
            if (!hasDataUntil(client, end)) {
                if (now - w.end < PENDING_MAX_MS) keep += w
                else Notify.points(ctx, "Treino caseiro sem dados",
                    "A Fitbit não enviou calorias desse treino em 24 h, por isso não deu pontos.")
                continue
            }
            val kcal = kcalBetween(client, start, end)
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
