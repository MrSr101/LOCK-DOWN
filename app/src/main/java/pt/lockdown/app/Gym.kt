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
 * Ginásio por localização: guardas o sítio uma vez (Definições › Treino). No Treino ligas "Estou no ginásio":
 * a app confirma onde estás e começa a contar. Pelo menos 20 minutos lá dão 5 pontos por minuto
 * (máximo 300 pontos = 30 min por visita). De 10 em 10 min confirma que ainda lá estás; ao saíres, acaba sozinha.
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

    /** Uma visita conta no máximo 3 horas (depois a contagem acaba sozinha). */
    const val MAX_MINUTES = 180
    /** De quanto em quanto tempo confirma que ainda estás no ginásio. */
    const val WATCH_MS = 10 * 60_000L

    fun points(minutes: Long): Int =
        if (minutes < MIN_MINUTES) 0
        else (minutes.coerceAtMost(MAX_MINUTES.toLong()) * POINTS_PER_MIN).toInt().coerceAtMost(MAX_POINTS)

    enum class Where { HERE, AWAY, NO_GYM, NO_LOCATION }

    /** Vê onde estás agora e se é no ginásio (com uma margem para o erro do GPS). [done] recebe também a distância em m. */
    fun locate(ctx: Context, precise: Boolean, done: (Where, Float) -> Unit) {
        val p = Prefs(ctx)
        if (!p.hasGym) { done(Where.NO_GYM, 0f); return }
        if (!hasForeground(ctx)) { done(Where.NO_LOCATION, 0f); return }
        try {
            LocationServices.getFusedLocationProviderClient(ctx)
                .getCurrentLocation(if (precise) Priority.PRIORITY_HIGH_ACCURACY else Priority.PRIORITY_BALANCED_POWER_ACCURACY, null)
                .addOnSuccessListener { loc ->
                    if (loc == null) { done(Where.NO_LOCATION, 0f); return@addOnSuccessListener }
                    val d = FloatArray(1)
                    android.location.Location.distanceBetween(loc.latitude, loc.longitude, p.gymLat, p.gymLon, d)
                    val margin = if (loc.hasAccuracy()) loc.accuracy.coerceAtMost(100f) else 50f
                    done(if (d[0] <= RADIUS_M + margin) Where.HERE else Where.AWAY, d[0])
                }
                .addOnFailureListener { done(Where.NO_LOCATION, 0f) }
        } catch (_: SecurityException) { done(Where.NO_LOCATION, 0f) }
    }

    /** "Estou no ginásio": confirma a localização e, se estiveres lá, começa a contar. */
    fun turnOn(ctx: Context, done: (Where, Float) -> Unit) {
        val p = Prefs(ctx)
        if (p.gymEnter > 0) { done(Where.HERE, 0f); return }
        locate(ctx, precise = true) { where, d ->
            if (where == Where.HERE) {
                val now = System.currentTimeMillis()
                p.gymEnter = now; p.gymSeen = now; p.gymCheckedAt = now
                ctx.getSystemService(NotificationManager::class.java).cancel(ARRIVED_ID)
            }
            done(where, d)
        }
    }

    /**
     * Desligar: se ainda estás lá, conta até agora; se já saíste, só até à última vez que confirmei que lá estavas.
     * [done] recebe os minutos e os pontos ganhos.
     */
    fun turnOff(ctx: Context, done: (Long, Int) -> Unit) {
        val p = Prefs(ctx)
        if (p.gymEnter == 0L) { done(0, 0); return }
        locate(ctx, precise = false) { where, _ ->
            val now = System.currentTimeMillis()
            val end = when (where) {
                Where.HERE -> now
                Where.NO_LOCATION -> if (now - p.gymSeen <= WATCH_MS + 5 * 60_000L) now else p.gymSeen
                else -> p.gymSeen
            }
            val r = finish(ctx, end)
            done(r.first, r.second)
        }
    }

    /** Acaba a visita em [end] e dá os pontos. Devolve (minutos, pontos). */
    fun finish(ctx: Context, end: Long): Pair<Long, Int> {
        val p = Prefs(ctx)
        val start = p.gymEnter
        p.gymEnter = 0L
        if (start == 0L || end <= start) return 0L to 0
        val minutes = (end - start) / 60_000L
        val pts = if (p.pointsFrozen) 0 else (points(minutes) - p.creditedOverlapping(start, end)).coerceAtLeast(0)
        if (pts > 0) {
            p.addCredit(start, end, pts)
            p.addPoints(pts)
            p.markWorkout(end)
        }
        return minutes to pts
    }

    /** De 10 em 10 min, enquanto "Estou no ginásio" está ligado: ainda lá estás? (chamado pelo serviço do bloqueio) */
    fun watch(ctx: Context) {
        val p = Prefs(ctx)
        if (p.gymEnter == 0L) return
        val now = System.currentTimeMillis()
        if (now - p.gymEnter >= MAX_MINUTES * 60_000L) {
            val (m, pts) = finish(ctx, p.gymEnter + MAX_MINUTES * 60_000L)
            Notify.points(ctx, "Ginásio: $m min", "Passaram 3 h: acabei a contagem. ${result(p, m, pts)}")
            return
        }
        if (now - p.gymCheckedAt < WATCH_MS || !hasBackground(ctx)) return
        p.gymCheckedAt = now
        locate(ctx, precise = false) { where, _ ->
            when (where) {
                Where.HERE -> p.gymSeen = System.currentTimeMillis()
                Where.AWAY -> left(ctx, p.gymSeen)
                else -> {}
            }
        }
    }

    /** Saíste do ginásio sem desligar: acaba sozinho e avisa. */
    fun left(ctx: Context, end: Long) {
        val p = Prefs(ctx)
        if (p.gymEnter == 0L) return // outro aviso já acabou esta visita (dizia "0 min, sem pontos")
        val (m, pts) = finish(ctx, end)
        Notify.points(ctx, "Saíste do ginásio: $m min", result(p, m, pts))
    }

    /** Os pontos da visita, ou porque é que não houve. */
    private fun result(p: Prefs, minutes: Long, pts: Int) = when {
        pts > 0 -> "+$pts pontos = +${pts / 10} min de apps. Boa!"
        p.pointsFrozen -> "Sem pontos: ${Prefs.FROZEN}."
        minutes < MIN_MINUTES -> "Menos de $MIN_MINUTES min: desta vez sem pontos."
        else -> "O treino do relógio já tinha dado estes pontos."
    }

    const val ACTION_ON = "pt.lockdown.app.GINASIO_ON"
    private const val ARRIVED_ID = 63
    private const val CHANNEL = "ginasio_v2"

    /** Ao chegar ao sítio do ginásio: pergunta se queres começar (não conta sozinho). */
    fun askArrived(ctx: Context) {
        val p = Prefs(ctx)
        val now = System.currentTimeMillis()
        if (p.gymEnter > 0 || now - p.gymAskedAt < 2 * 3600_000L) return
        p.gymAskedAt = now
        val nm = ctx.getSystemService(NotificationManager::class.java)
        Channels.make(nm, NotificationChannel(CHANNEL, "Ginásio", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 64, Intent(ctx, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_TREINO), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val on = PendingIntent.getBroadcast(ctx, 65, Intent(ctx, GymReceiver::class.java).setAction(ACTION_ON),
            PendingIntent.FLAG_IMMUTABLE)
        nm.notify(ARRIVED_ID, Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.star_on)
            .setContentTitle(Lang.t("Estás no ginásio?"))
            .setContentText(Lang.t("Liga \"Estou no ginásio\" para começar a contar pontos."))
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_fitness_center), Lang.t("Estou no ginásio"), on).build())
            .setAutoCancel(true)
            .build())
    }

    /** Aviso do resultado quando se liga pela notificação. */
    fun notifyResult(ctx: Context, where: Where, d: Float) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        Channels.make(nm, NotificationChannel(CHANNEL, "Ginásio", NotificationManager.IMPORTANCE_DEFAULT))
        val (title, text) = resultText(where, d)
        nm.notify(ARRIVED_ID, Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.star_on)
            .setContentTitle(Lang.t(title)).setContentText(Lang.t(text))
            .setStyle(Notification.BigTextStyle().bigText(Lang.t(text)))
            .setContentIntent(PendingIntent.getActivity(ctx, 64, Intent(ctx, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_TREINO), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .build())
    }

    fun resultText(where: Where, d: Float): Pair<String, String> = when (where) {
        Where.HERE -> "Confirmei: estás no ginásio ✓" to "Comecei a contar. Pelo menos $MIN_MINUTES min dão " +
            "$POINTS_PER_MIN pontos por minuto (até $MAX_POINTS). Quando saíres, eu vejo e acabo a contagem."
        Where.AWAY -> "Não estás no ginásio" to "Estás a ${distText(d)} do ginásio guardado. Liga quando lá chegares " +
            "(se o sítio estiver errado, muda-o em Definições › Treino)."
        Where.NO_GYM -> "Falta guardar o ginásio" to "Guarda o sítio em Definições › Treino quando lá estiveres."
        Where.NO_LOCATION -> "Não consegui ver onde estás" to "Liga a localização (GPS) e tenta outra vez."
    }

    fun distText(d: Float) = if (d >= 1000f) "%.1f km".format(d / 1000f).replace('.', ',') else "${d.toInt()} m"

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
        if (intent.action == Gym.ACTION_ON) {
            // "Estou no ginásio" carregado na notificação: confirma onde estás antes de contar.
            val pending = goAsync()
            Gym.turnOn(ctx) { where, d ->
                Gym.notifyResult(ctx, where, d)
                pending.finish()
            }
            return
        }
        val ev = GeofencingEvent.fromIntent(intent) ?: return
        if (ev.hasError()) return
        val p = Prefs(ctx)
        when (ev.geofenceTransition) {
            // Chegar não conta sozinho: só pergunta. Os pontos começam quando ligas "Estou no ginásio".
            Geofence.GEOFENCE_TRANSITION_ENTER -> Gym.askArrived(ctx)
            Geofence.GEOFENCE_TRANSITION_EXIT -> if (p.gymEnter > 0) Gym.left(ctx, System.currentTimeMillis())
        }
    }
}

object Notify {
    private const val CHANNEL = "pontos_v2"

    fun points(ctx: Context, title: String, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        Channels.make(nm, NotificationChannel(CHANNEL, "Pontos ganhos", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.star_on)
            .setContentTitle(Lang.t(title))
            .setContentText(Lang.t(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // (com etiqueta: sem ela, o número podia calhar igual ao do aviso de uma missão e tapava-o)
        nm.notify("pontos", (System.currentTimeMillis() % 100000).toInt() + 100, n)
        // Este aviso já diz o que ganhaste: o aviso geral de pontos não sai (senão vinham dois para a mesma coisa).
        PointsNotice.lastExplicit = System.currentTimeMillis()
    }
}

/**
 * Aviso de pontos (pedido do David, 18 dez: "avisa-me que recebi pontos"): uma notificação só, que se vai
 * atualizando, com o que entrou e o saldo. Com o LOCK Down aberto não aparece (já se vê no ecrã).
 */
object PointsNotice {
    const val ID = 4242
    private const val CHANNEL = "pontos_v2"
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    /** Pontos à espera de aviso (vários seguidos saem num só: "+150 pontos" em vez de três avisos). */
    @Volatile private var pending = 0
    /** Última vez que saiu um aviso que já diz os pontos (treino, ginásio, outros dispositivos…). */
    @Volatile var lastExplicit = 0L

    fun post(ctx: Context, points: Int) {
        val app = ctx.applicationContext
        if (!Prefs(app).pointsNoticeOn || BlockService.currentForeground == app.packageName) return
        synchronized(this) { pending += points }
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ show(app) }, 2_000)
    }

    private fun show(ctx: Context) {
        val points = synchronized(this) { pending.also { pending = 0 } }
        // Já saiu um aviso com estes pontos: não vem um segundo para a mesma coisa.
        if (points <= 0 || System.currentTimeMillis() - lastExplicit < 6_000) return
        val p = Prefs(ctx)
        if (BlockService.currentForeground == ctx.packageName) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        Channels.make(nm, NotificationChannel(CHANNEL, "Pontos ganhos", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 43, Intent(ctx, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_TREINO), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.star_on)
            .setContentTitle(Lang.t("+$points pontos"))
            .setContentText(Lang.t("Hoje: +${p.pointsToday} · Para gastar: ${p.pointsBalance} (${p.bankMs / 60_000L} min)"))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try { nm.notify(ID, n) } catch (_: SecurityException) {}
    }
}
