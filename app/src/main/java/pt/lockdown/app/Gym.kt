package pt.lockdown.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

/**
 * Ginásio por localização: guardas o sítio uma vez e, sempre que lá ficas pelo menos 20 minutos,
 * ganhas 5 pontos por minuto (máximo 300 pontos = 30 min por visita). Visitas com mais de 3 h não contam.
 * Se o relógio também registar o treino, conta o maior dos dois (não soma duas vezes).
 */
object Gym {
    const val RADIUS_M = 150f
    const val MIN_MINUTES = 20
    const val POINTS_PER_MIN = 5
    const val MAX_POINTS = 300

    fun hasForeground(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasBackground(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun pending(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 7, Intent(ctx, GymReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE // o Google Play preenche o evento
    )

    /** Guarda a localização atual como ginásio. */
    fun setHere(ctx: Context, done: (Boolean) -> Unit) {
        if (!hasForeground(ctx)) { done(false); return }
        try {
            LocationServices.getFusedLocationProviderClient(ctx)
                .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                .addOnSuccessListener { loc ->
                    if (loc == null) { done(false); return@addOnSuccessListener }
                    val p = Prefs(ctx)
                    p.gymLat = loc.latitude; p.gymLon = loc.longitude
                    register(ctx)
                    done(true)
                }
                .addOnFailureListener { done(false) }
        } catch (_: SecurityException) { done(false) }
    }

    /** (Re)regista a zona do ginásio. Chamado ao abrir a app e ao ligar o telemóvel. */
    fun register(ctx: Context) {
        val p = Prefs(ctx)
        if (!p.hasGym || !hasForeground(ctx) || !hasBackground(ctx)) return
        val fence = Geofence.Builder()
            .setRequestId("ginasio")
            .setCircularRegion(p.gymLat, p.gymLon, RADIUS_M)
            .setExpirationDuration(Geofence.NEVER_EXPIRE)
            .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT)
            .build()
        val req = GeofencingRequest.Builder()
            .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER)
            .addGeofence(fence)
            .build()
        try {
            LocationServices.getGeofencingClient(ctx).addGeofences(req, pending(ctx))
        } catch (_: SecurityException) {}
    }

    /** Mais de 3 horas seguidas "no ginásio" não é treino (é casa ou trabalho): não conta. */
    const val MAX_MINUTES = 180

    fun points(minutes: Long): Int =
        if (minutes < MIN_MINUTES || minutes > MAX_MINUTES) 0
        else (minutes * POINTS_PER_MIN).toInt().coerceAtMost(MAX_POINTS)

    /** Apaga o ginásio guardado (e a visita em curso, sem dar pontos). */
    fun clear(ctx: Context) {
        try { LocationServices.getGeofencingClient(ctx).removeGeofences(pending(ctx)) } catch (_: Exception) {}
        val p = Prefs(ctx)
        p.gymLat = Double.NaN
        p.gymLon = Double.NaN
        p.gymEnter = 0L
    }
}

class GymReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val ev = GeofencingEvent.fromIntent(intent) ?: return
        if (ev.hasError()) return
        val p = Prefs(ctx)
        val now = System.currentTimeMillis()
        when (ev.geofenceTransition) {
            Geofence.GEOFENCE_TRANSITION_ENTER -> if (p.gymEnter == 0L) p.gymEnter = now
            Geofence.GEOFENCE_TRANSITION_EXIT -> {
                val start = p.gymEnter
                p.gymEnter = 0L
                if (start == 0L) return
                val minutes = (now - start) / 60_000L
                val pts = (Gym.points(minutes) - p.creditedOverlapping(start, now)).coerceAtLeast(0)
                if (pts > 0) {
                    p.addCredit(start, now, pts)
                    p.addPoints(pts)
                    p.workoutsToday = p.workoutsToday + 1
                    Notify.points(ctx, "Ginásio: $minutes min", "+$pts pontos = +${pts / 10} min de apps. Boa! 💪")
                }
            }
        }
    }
}

object Notify {
    private const val CHANNEL = "pontos"

    fun points(ctx: Context, title: String, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Pontos ganhos", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.star_on)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm.notify((System.currentTimeMillis() % 100000).toInt() + 100, n)
    }
}
