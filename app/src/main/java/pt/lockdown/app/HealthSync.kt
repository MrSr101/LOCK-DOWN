package pt.lockdown.app

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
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

    /** Gasto em repouso aproximado, para quando só há calorias totais. */
    private const val REST_KCAL_PER_MIN = 1.2

    data class Workout(val title: String, val kcal: Int, val points: Int)

    fun available(ctx: Context) =
        HealthConnectClient.getSdkStatus(ctx) == HealthConnectClient.SDK_AVAILABLE

    suspend fun hasPermissions(ctx: Context): Boolean {
        if (!available(ctx)) return false
        val granted = HealthConnectClient.getOrCreate(ctx).permissionController.getGrantedPermissions()
        return granted.containsAll(PERMISSIONS)
    }

    /** Procura treinos novos e soma os pontos ao saldo. Devolve os treinos que contaram. */
    suspend fun sync(ctx: Context): List<Workout> {
        if (!hasPermissions(ctx)) return emptyList()
        val prefs = Prefs(ctx)
        val client = HealthConnectClient.getOrCreate(ctx)
        val now = Instant.now()
        // Só contam treinos acabados depois de ligares o Health Connect (no máximo 3 dias para trás).
        val since = maxOf(Instant.ofEpochMilli(prefs.healthSince), now.minus(Duration.ofDays(3)))
        val sessions = client.readRecords(
            ReadRecordsRequest(ExerciseSessionRecord::class, TimeRangeFilter.between(since, now))
        ).records

        val done = prefs.healthProcessed.toMutableSet()
        val result = mutableListOf<Workout>()
        for (s in sessions) {
            val id = s.metadata.id
            if (id in done) continue
            if (s.endTime.isBefore(since)) continue
            done += id
            if (s.metadata.recordingMethod == Metadata.RECORDING_METHOD_MANUAL_ENTRY) continue

            val agg = client.aggregate(
                AggregateRequest(
                    setOf(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL, TotalCaloriesBurnedRecord.ENERGY_TOTAL),
                    TimeRangeFilter.between(s.startTime, s.endTime),
                )
            )
            val minutes = Duration.between(s.startTime, s.endTime).toMinutes()
            val active = agg[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories
            val total = agg[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories
            val kcal = (active?.takeIf { it > 0 } ?: total?.let { it - minutes * REST_KCAL_PER_MIN } ?: 0.0)
                .coerceAtLeast(0.0).toInt()
            if (kcal <= 0) continue

            // Se já recebeste pontos por estar no ginásio a essa hora, só soma a diferença.
            val already = prefs.gymPointsOverlapping(s.startTime.toEpochMilli(), s.endTime.toEpochMilli())
            val points = (kcal - already).coerceAtLeast(0)
            if (points > 0) prefs.addPoints(points)
            prefs.workoutsToday = prefs.workoutsToday + 1
            result += Workout(s.title ?: "Treino", kcal, points)
        }
        prefs.healthProcessed = done
        prefs.lastHealthSync = System.currentTimeMillis()
        return result
    }
}
