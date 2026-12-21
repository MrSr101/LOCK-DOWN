package pt.lockdown.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Missões "só em casa" (pedido do David, 18 dez: "se estiver fora de casa não consigo fazer uma tarefa de casa").
 * Um geofence à volta da casa guardada diz quando entras e sais. Fora de casa, os avisos e o ecrã inteiro dessas
 * missões esperam; quando chegas, a missão começa a contar a partir dessa hora.
 * Sem casa guardada ou sem localização "sempre", as missões contam como sempre.
 */
object HomePresence {
    private const val ID = "casa-presenca"
    const val ACTION = "pt.lockdown.app.PRESENCA"

    private fun pending(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 9, Intent(ctx, HomeReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE // o Google Play preenche o evento
    )

    /** Pode saber se estás em casa (casa guardada e localização "sempre")? */
    fun canTrack(ctx: Context): Boolean {
        val p = Prefs(ctx)
        return p.hasHome && Gym.hasForeground(ctx) && Gym.hasBackground(ctx)
    }

    /** Liga (ou desliga) o geofence, conforme haja missões "só em casa". */
    fun register(ctx: Context) {
        val p = Prefs(ctx)
        val client = try { LocationServices.getGeofencingClient(ctx) } catch (_: Exception) { return }
        if (p.missions.none { it.home } || !canTrack(ctx)) {
            try { client.removeGeofences(pending(ctx)) } catch (_: Exception) {}
            p.homeState = ""
            return
        }
        val fence = Geofence.Builder()
            .setRequestId(ID)
            .setCircularRegion(p.homeLat, p.homeLon, Morning.HOME_RADIUS_M)
            .setExpirationDuration(Geofence.NEVER_EXPIRE)
            .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT)
            .build()
        // Aviso logo ao ligar: diz se já estás dentro ou fora.
        val req = GeofencingRequest.Builder()
            .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER or GeofencingRequest.INITIAL_TRIGGER_EXIT)
            .addGeofence(fence).build()
        try { client.addGeofences(req, pending(ctx)) } catch (_: SecurityException) {} catch (_: Exception) {}
    }

    /** Entraste ou saíste de casa. */
    fun changed(ctx: Context, inside: Boolean) {
        val p = Prefs(ctx)
        val state = if (inside) "in" else "out"
        if (p.homeState == state) return
        p.homeState = state
        p.homeSince = System.currentTimeMillis()
        BlockService.refreshOverdue()
        // Chegaste: os avisos que estavam à espera saem agora.
        if (inside) try { Reminders.tick(ctx) } catch (_: Exception) {}
    }

    /**
     * Estás fora de casa (e sabe-se)? Fora há mais de 18 h já não se confia (GPS desligado, aviso perdido):
     * as missões voltam a contar como sempre, para não ficarem esquecidas.
     */
    fun away(p: Prefs) = p.homeState == "out" && System.currentTimeMillis() - p.homeSince < 18 * 3_600_000L

    /**
     * Minuto a partir do qual a missão conta hoje: a hora dela ou, se for "só em casa", a hora a que chegaste
     * (se chegaste depois). null = estás fora de casa: espera.
     */
    fun startMinute(p: Prefs, o: Occ, today: LocalDate = LocalDate.now()): Int? {
        if (!o.mission.home || p.homeState == "") return o.minute
        if (away(p)) return null
        val since = Instant.ofEpochMilli(p.homeSince).atZone(ZoneId.systemDefault()).toLocalDateTime()
        val arrived = if (since.toLocalDate() == today) since.hour * 60 + since.minute else 0
        return maxOf(o.minute, arrived)
    }
}
