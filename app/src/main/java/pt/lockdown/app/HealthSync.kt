package pt.lockdown.app

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.metadata.Metadata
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

    data class Workout(val title: String, val kcal: Int, val points: Int)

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
        // Só contam treinos acabados depois de ligares o Health Connect (no máximo 3 dias para trás).
        val since = maxOf(Instant.ofEpochMilli(prefs.healthSince), now.minus(Duration.ofDays(3)))
        val sessions = client.readRecords(
            ReadRecordsRequest(ExerciseSessionRecord::class, TimeRangeFilter.between(since, now))
        ).records

        // Para o "Está tudo a funcionar?": o último treino que chegou do relógio (a Fitbit às vezes só manda calorias).
        sessions.filter { it.metadata.recordingMethod != Metadata.RECORDING_METHOD_MANUAL_ENTRY }
            .maxOfOrNull { it.endTime.toEpochMilli() }
            ?.let { if (it > prefs.lastHealthWorkout) prefs.lastHealthWorkout = it }
        val done = prefs.healthProcessed.toMutableSet()
        val result = mutableListOf<Workout>()
        for (s in sessions) {
            val id = s.metadata.id
            if (id in done) continue
            if (s.endTime.isBefore(since)) continue
            if (s.metadata.recordingMethod == Metadata.RECORDING_METHOD_MANUAL_ENTRY) { done += id; continue }

            val kcal = kcalBetween(client, s.startTime, s.endTime)
            if (kcal <= 0) {
                // A Fitbit manda às vezes o treino antes das calorias: tenta outra vez (até 24 h depois do fim).
                val fresh = Duration.between(s.endTime, now) < Duration.ofMillis(PENDING_MAX_MS)
                if (fresh && !hasDataUntil(client, s.endTime)) continue
                done += id
                continue
            }
            done += id

            // Se já recebeste pontos por esse período (ginásio, treino caseiro), só soma a diferença.
            val from = s.startTime.toEpochMilli(); val to = s.endTime.toEpochMilli()
            val already = prefs.creditedOverlapping(from, to)
            val points = (kcal - already).coerceAtLeast(0)
            if (points > 0) { prefs.addPoints(points); prefs.addCredit(from, to, points) }
            prefs.markWorkout(to)
            result += Workout(s.title ?: "Treino", kcal, points)
        }
        prefs.healthProcessed = done
        result += verifyPending(ctx, client)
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
