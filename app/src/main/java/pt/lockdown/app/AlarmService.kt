package pt.lockdown.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/** Estado partilhado entre o serviço que toca e o ecrã dos desafios. */
object AlarmState {
    @Volatile var activityVisible = false
    @Volatile var lastInteraction = 0L
    @Volatile var emergencyOpen = false
    /** Carregaste em "Silenciar": fica calado enquanto mexeres no ecrã (ou fizeres agachamentos). */
    @Volatile var silenced = false
    /** Chamado (na linha principal) quando o alarme volta a tocar depois do silêncio: o botão muda de sítio. */
    var onRingAgain: (() -> Unit)? = null

    /** Desafios desta vez e quantos já fizeste (sobrevive a o ecrã ser recriado). */
    var queue: List<String> = emptyList()
    var done = 0
    /** Objeto escolhido para o desafio da foto deste alarme. */
    var photoId = -1

    /** Chamado (na linha principal) quando a confirmação de acordado passa a alarme a sério. */
    var onModeChanged: (() -> Unit)? = null
}

/**
 * Serviço em primeiro plano que toca o som, vibra e volta a abrir o ecrã dos desafios
 * se saíres dele. Só pára quando o AlarmActivity diz que os desafios foram feitos.
 */
class AlarmService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var tone: ToneGenerator? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var startedAt = 0L
    private var checkInDeadline = 0L
    private var lastLaunch = 0L
    private var tick = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running = this
        val prefs = Prefs(this)
        if (intent?.action == ACTION_STOP) {
            finishRinging()
            return START_NOT_STICKY
        }
        // intent nulo = o sistema reiniciou o serviço; só volta a tocar se estava mesmo a tocar um alarme
        if (intent == null && !prefs.ringing) { stopSelf(); return START_NOT_STICKY }
        val mode = intent?.getStringExtra(EXTRA_MODE) ?: prefs.ringingMode ?: MODE_ALARM
        if ((currentMode == MODE_ALARM || currentMode == MODE_URGENT) && mode == MODE_CHECKIN) return START_STICKY
        if (currentMode == mode) { launchActivity(); return START_STICKY }

        val fresh = currentMode == null
        currentMode = mode
        if (mode != MODE_TEST) {
            prefs.ringing = true
            prefs.ringingMode = mode
        }
        if (mode == MODE_ALARM) {
            // Começa a contar o tempo até acordares (se o alarme recomeçar depois de a app ser parada, continua).
            val since = prefs.ringSince
            if (since == 0L || System.currentTimeMillis() - since > 6 * 60 * 60_000L) prefs.ringSince = System.currentTimeMillis()
            Sunrise.stop(this)
        }
        if (fresh || intent != null) {
            AlarmState.queue = emptyList()
            AlarmState.done = 0
        }

        createChannel(this)
        startForeground(NOTIF_ID, notification(mode), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)

        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lockdown:alarme")
                .apply { setReferenceCounted(false); acquire(30 * 60_000L) }
        }
        startedAt = SystemClock.elapsedRealtime()
        silent = false
        AlarmState.silenced = false
        AlarmState.lastInteraction = 0L
        if (mode == MODE_CHECKIN) {
            checkInDeadline = startedAt + CHECKIN_SECONDS * 1000L
            vibrate(gentle = true)
        } else {
            startSound()
            vibrate(gentle = false)
        }
        launchActivity()
        tick = 0
        mainHandler.removeCallbacks(loop)
        mainHandler.post(loop)
        return START_STICKY
    }

    private val loop = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (currentMode == MODE_CHECKIN && now > checkInDeadline) escalate()
            if (currentMode != MODE_CHECKIN) updateVolume(now)
            if (!AlarmState.activityVisible && !AlarmState.emergencyOpen && now - lastLaunch > 1500) launchActivity()
            // Rede de segurança: se alguém parar a app (Apps ativas, forçar paragem do processo…),
            // este alarme de reserva volta a tocar daqui a 1 minuto. Enquanto tudo corre bem, vai sendo adiado.
            if (tick % 40 == 0 && currentMode != MODE_TEST) Scheduler.scheduleRetry(this@AlarmService, 60_000L)
            // Ainda a tocar: o telemóvel não pode adormecer ao fim de 30 min.
            if (tick % 40 == 0) try { wakeLock?.acquire(30 * 60_000L) } catch (_: Exception) {}
            tick++
            mainHandler.postDelayed(this, 500)
        }
    }

    /** Não respondeste à confirmação a tempo: passa a alarme completo. */
    private fun escalate() {
        currentMode = MODE_ALARM
        Prefs(this).ringingMode = MODE_ALARM
        Prefs(this).loseWakeToday() // voltaste a adormecer: hoje não conta para a sequência
        Prefs(this).let { if (it.ringSince == 0L) it.ringSince = System.currentTimeMillis() }
        AlarmState.queue = emptyList()
        AlarmState.done = 0
        startedAt = SystemClock.elapsedRealtime()
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(MODE_ALARM))
        startSound()
        vibrate(gentle = false)
        launchActivity()
        AlarmState.onModeChanged?.invoke()
    }

    private var silent = false

    /**
     * Só o botão "Silenciar" cala o alarme (abanar o telemóvel não). Fica calado enquanto mexes no ecrã ou
     * fazes agachamentos; ao fim de 10 segundos sem nada volta a tocar, o volume sobe outra vez e o botão muda de sítio.
     */
    private fun updateVolume(now: Long) {
        val idleMs = System.currentTimeMillis() - AlarmState.lastInteraction
        if (AlarmState.silenced && idleMs >= SILENCE_MS) {
            AlarmState.silenced = false
            AlarmState.onRingAgain?.invoke()
        }
        val shouldBeSilent = AlarmState.silenced
        if (shouldBeSilent != silent) {
            silent = shouldBeSilent
            if (silent) vibrator?.cancel() else { vibrate(gentle = false); startedAt = now }
        }
        val ramp = (0.3f + (now - startedAt) / 20_000f).coerceAtMost(1f)
        val v = if (silent) 0f else ramp
        player?.setVolume(v, v)
        tone?.let { if (tick % 2 == 0 && !silent) it.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 400) }
    }

    private fun startSound() {
        if (player != null || tone != null) return
        val am = getSystemService(AudioManager::class.java)
        // O alarme ignora o volume que deixaste baixo à noite (e volta ao que estava no fim).
        try {
            if (savedVolume < 0) savedVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        } catch (_: Exception) {}
        // Se o "Não incomodar" estiver a calar os alarmes, deixa este tocar.
        try { Night.letAlarmsRing(this) } catch (_: Exception) {}
        val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        try {
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(this@AlarmService, uri)
                isLooping = true
                prepare()
                setVolume(0.15f, 0.15f)
                start()
            }
        } catch (e: Exception) {
            player?.release()
            player = null
            tone = ToneGenerator(AudioManager.STREAM_ALARM, 100) // som de reserva
        }
    }

    /** Volume do alarme antes de tocar (-1 = não mexemos). */
    private var savedVolume = -1

    private fun restoreVolume() {
        if (savedVolume < 0) return
        try { getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, savedVolume, 0) } catch (_: Exception) {}
        savedVolume = -1
    }

    private fun vibrate(gentle: Boolean) {
        val v = vibrator ?: getSystemService(VibratorManager::class.java).defaultVibrator.also { vibrator = it }
        val pattern = if (gentle) longArrayOf(0, 300, 1700) else longArrayOf(0, 800, 600)
        val effect = VibrationEffect.createWaveform(pattern, 0)
        v.cancel()
        if (Build.VERSION.SDK_INT >= 33) {
            v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(effect)
        }
    }

    private fun launchActivity() {
        lastLaunch = SystemClock.elapsedRealtime()
        try {
            startActivity(
                Intent(this, AlarmActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            )
        } catch (_: Exception) {
            // Sem a permissão de sobreposição o Android pode recusar; fica a notificação de ecrã cheio.
        }
    }

    private fun finishRinging() {
        // (sem modo mas "a tocar": a app tinha sido fechada a meio; o alarme de reserva também tem de sair)
        val wasReal = if (currentMode == null) Prefs(this).ringing else currentMode != MODE_TEST
        Prefs(this).apply { ringing = false; ringingMode = null; ringSince = 0L }
        if (wasReal) {
            Scheduler.cancelRetry(this) // já não é preciso o alarme de reserva
            Scheduler.scheduleAlarm(this)
        }
        currentMode = null
        AlarmState.queue = emptyList()
        AlarmState.done = 0
        mainHandler.removeCallbacks(loop)
        player?.run { try { stop() } catch (_: Exception) {}; release() }
        player = null
        tone?.release()
        tone = null
        restoreVolume()
        vibrator?.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (running === this) running = null
        mainHandler.removeCallbacks(loop)
        player?.release()
        tone?.release()
        vibrator?.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun notification(mode: String): Notification {
        val full = PendingIntent.getActivity(
            this, 10, Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = when (mode) {
            MODE_CHECKIN -> "Ainda estás acordado?"
            MODE_URGENT -> "Tarefa urgente por fazer"
            else -> "Hora de acordar"
        }
        val text = when (mode) {
            MODE_CHECKIN -> "Responde em $CHECKIN_SECONDS segundos ou o alarme volta."
            MODE_URGENT -> "Faz os desafios para desligar e depois faz a tarefa."
            else -> "Faz os desafios para desligar."
        }
        return Notification.Builder(this, CHANNEL_ALARM)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(Lang.t(title))
            .setContentText(Lang.t(text))
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setDeleteIntent(Sticky.onDelete(this, Sticky.ALARM))
            .setContentIntent(full)
            .setFullScreenIntent(full, true)
            .build()
    }

    companion object {
        const val MODE_ALARM = "alarm"
        const val MODE_CHECKIN = "checkin"
        const val MODE_TEST = "test"
        /** Tarefa urgente por fazer: toca 4 h antes do despertador (ver [Urgent]). */
        const val MODE_URGENT = "urgente"
        const val EXTRA_MODE = "mode"
        const val ACTION_STOP = "pt.lockdown.app.PARAR_ALARME"
        const val CHANNEL_ALARM = "alarme_v2"
        const val NOTIF_ID = 1
        const val CHECKIN_SECONDS = 60
        const val SILENCE_MS = 10_000L

        /** Modo que está a tocar agora, ou null. */
        @Volatile var currentMode: String? = null
        @Volatile private var running: AlarmService? = null

        /** Tiraram a notificação do alarme enquanto toca: volta a pô-la. */
        fun repost() {
            val s = running ?: return
            val m = currentMode ?: return
            try { s.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, s.notification(m)) } catch (_: Exception) {}
        }

        fun start(ctx: Context, mode: String) {
            ctx.startForegroundService(Intent(ctx, AlarmService::class.java).putExtra(EXTRA_MODE, mode))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, AlarmService::class.java).setAction(ACTION_STOP))
        }

        fun createChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(CHANNEL_ALARM, "Despertador", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null) // o som é tocado pelo serviço
                enableVibration(false)
                setBypassDnd(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            Channels.make(nm, ch)
        }
    }
}
