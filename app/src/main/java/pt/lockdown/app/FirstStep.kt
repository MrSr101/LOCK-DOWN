package pt.lockdown.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

/**
 * Primeiro passo do dia: até 30 minutos depois de desligares o alarme, sair de casa dá 100 pontos
 * e abrir o Duolingo dá 50 (cada um uma vez por dia).
 */
object FirstStep {
    const val HOME = "casa"
    const val DUO = "duo"

    private fun pending(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 8, Intent(ctx, HomeReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE // o Google Play preenche o evento
    )

    /** Acabaste de acordar: começa a contar e fica atento à saída de casa. */
    fun start(ctx: Context) {
        val p = Prefs(ctx)
        p.wokeAt = System.currentTimeMillis()
        if (!p.firstStepOn || !p.hasHome || !Gym.hasForeground(ctx) || !Gym.hasBackground(ctx)) return
        val fence = Geofence.Builder()
            .setRequestId("casa")
            .setCircularRegion(p.homeLat, p.homeLon, Morning.HOME_RADIUS_M)
            .setExpirationDuration(Morning.FIRST_STEP_MIN * 60_000L + Morning.LEAVE_LATE_MS)
            .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_EXIT)
            .build()
        // Sem aviso inicial: se já estiveres fora de casa ao acordar, não conta (tens de sair).
        val req = GeofencingRequest.Builder().setInitialTrigger(0).addGeofence(fence).build()
        try {
            LocationServices.getGeofencingClient(ctx).addGeofences(req, pending(ctx))
        } catch (_: Exception) {}
    }

    /** Até que horas contam os pontos de hoje (texto para o ecrã do alarme), ou null. */
    fun untilText(ctx: Context): String? {
        val p = Prefs(ctx)
        if (!p.firstStepOn || p.wokeAt == 0L) return null
        val end = java.time.Instant.ofEpochMilli(p.wokeAt + Morning.FIRST_STEP_MIN * 60_000L)
            .atZone(java.time.ZoneId.systemDefault()).toLocalTime()
        val parts = buildList {
            if (p.hasHome && FirstStep.HOME !in p.firstStepGot) add("sair de casa +${Morning.LEAVE_HOME_PTS}")
            if (DUO !in p.firstStepGot) add("Duolingo +${Morning.DUOLINGO_PTS}")
        }
        if (parts.isEmpty()) return null
        return "Até às %02d:%02d: %s".format(end.hour, end.minute, parts.joinToString(" · "))
    }

    /** Abriste o Duolingo (chamado pelo bloqueio, que vê a app que está à frente). */
    fun duolingoOpened(ctx: Context) {
        val p = Prefs(ctx)
        if (!p.firstStepOn || DUO in p.firstStepGot) return
        if (!Morning.inFirstStep(p.wokeAt, System.currentTimeMillis())) return
        give(ctx, DUO, Morning.DUOLINGO_PTS, "Duolingo logo de manhã")
    }

    fun leftHome(ctx: Context) {
        val p = Prefs(ctx)
        if (!p.firstStepOn || HOME in p.firstStepGot) return
        if (!Morning.inFirstStep(p.wokeAt, System.currentTimeMillis(), Morning.LEAVE_LATE_MS)) return
        give(ctx, HOME, Morning.LEAVE_HOME_PTS, "Saíste de casa")
    }

    private fun give(ctx: Context, key: String, pts: Int, title: String) {
        val p = Prefs(ctx)
        if (p.pointsFrozen || !p.markFirstStep(key)) return
        p.addPoints(pts)
        Notify.points(ctx, "$title: +$pts pontos", "Primeiro passo feito = +${pts / 10} min de apps. Boa! 🚀")
    }

    /** Guarda a localização atual como casa. */
    fun setHome(ctx: Context, done: (Boolean) -> Unit) {
        if (!Gym.hasForeground(ctx)) { done(false); return }
        try {
            LocationServices.getFusedLocationProviderClient(ctx)
                .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                .addOnSuccessListener { loc ->
                    if (loc == null) { done(false); return@addOnSuccessListener }
                    val p = Prefs(ctx)
                    p.homeLat = loc.latitude; p.homeLon = loc.longitude
                    done(true)
                }
                .addOnFailureListener { done(false) }
        } catch (_: SecurityException) { done(false) }
    }

    fun clearHome(ctx: Context) {
        try { LocationServices.getGeofencingClient(ctx).removeGeofences(pending(ctx)) } catch (_: Exception) {}
        val p = Prefs(ctx)
        p.homeLat = Double.NaN
        p.homeLon = Double.NaN
    }
}

class HomeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val ev = GeofencingEvent.fromIntent(intent) ?: return
        if (ev.hasError()) return
        // Missões "só em casa": entrar e sair (ver HomePresence).
        if (intent.action == HomePresence.ACTION) {
            when (ev.geofenceTransition) {
                Geofence.GEOFENCE_TRANSITION_ENTER -> HomePresence.changed(ctx, true)
                Geofence.GEOFENCE_TRANSITION_EXIT -> HomePresence.changed(ctx, false)
            }
            return
        }
        if (ev.geofenceTransition == Geofence.GEOFENCE_TRANSITION_EXIT) FirstStep.leftHome(ctx)
    }
}
