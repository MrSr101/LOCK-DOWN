package pt.lockdown.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.time.LocalDate
import java.util.Locale

/**
 * "Estou a fazer": escolhes quanto tempo tens para acabar uma tarefa, vês o tempo a encolher num
 * círculo e (se quiseres) a app lembra-te em voz alta de 5 em 5 minutos, mesmo com o ecrã desligado.
 */
class DoService : Service(), TextToSpeech.OnInitListener {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val queue = ArrayDeque<String>()
    private var wake: PowerManager.WakeLock? = null
    private var nextVoice = 0L
    private var endedSaid = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val p = Prefs(this)
        channels(this)
        when (intent?.action) {
            ACTION_DONE -> {
                // Aviso antigo de uma missão que agora pede foto: a foto é que acaba o temporizador.
                if (p.doRunning && proofNeeded(this)) { Proof.open(this, p.doKey, doDay(p)); return START_STICKY }
                complete(this)?.let { Notify.points(this, "✅ ${p.doName.ifBlank { "Tarefa" }}", it) }
                return START_NOT_STICKY
            }
            ACTION_STOP -> { clear(this); return START_NOT_STICKY }
            ACTION_MORE -> {
                more(this)
                endedSaid = false
                say("Mais cinco minutos.")
            }
        }
        // (sempre, mesmo que já tenha parado: o Android fecha a app se um serviço destes não mostrar a notificação)
        startForeground(NOTIF_ID, notification(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (!p.doRunning) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        alive = true
        // A voz tem de chegar mesmo com o ecrã desligado: o telemóvel não adormece até ao fim (máx. 4 h).
        if (wake == null) wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lockdown:fazer").apply { acquire(4 * 60 * 60_000L) }
        if (intent?.getBooleanExtra(EXTRA_FRESH, false) == true) {
            endedSaid = false
            nextVoice = System.currentTimeMillis() + VOICE_EVERY_MS
            if (p.doVoice) say("Vamos lá: ${p.doName}. Tens ${minutes(p.doUntil - System.currentTimeMillis())}.")
        }
        if (nextVoice == 0L) nextVoice = System.currentTimeMillis() + VOICE_EVERY_MS
        mainHandler.removeCallbacks(loop)
        mainHandler.post(loop)
        return START_STICKY
    }

    private val loop = object : Runnable {
        override fun run() {
            val p = Prefs(this@DoService)
            if (!p.doRunning) { stopSelf(); return }
            val now = System.currentTimeMillis()
            val left = p.doUntil - now
            if (left <= 0 && !endedSaid) {
                endedSaid = true
                p.doEnded = p.doUntil
                nextVoice = now + VOICE_EVERY_MS
                say("O tempo acabou. Já acabaste: ${p.doName}?")
                endNotification(this@DoService)
            } else if (p.doVoice && now >= nextVoice) {
                nextVoice = now + VOICE_EVERY_MS
                if (left > 30_000L) say("Ainda estás a fazer: ${p.doName}? Faltam ${minutes(left)}.")
                else if (left <= 0) say("Já acabaste: ${p.doName}? Carrega em Feito.")
            }
            // Meia hora depois do fim sem resposta: pára sozinho.
            if (left < -END_WAIT_MS) { clear(this@DoService); return }
            mainHandler.postDelayed(this, 5_000L)
        }
    }

    private fun say(text: String) {
        if (Prefs(this).paused) return // pausa de emergência ou modo anónimo: calado
        if (tts == null) tts = TextToSpeech(this, this)
        if (ttsReady) speak(text) else queue.add(text)
    }

    private fun speak(text: String) {
        tts?.speak(Lang.t(text), TextToSpeech.QUEUE_ADD, null, "fazer-${System.nanoTime()}")
    }

    override fun onInit(status: Int) {
        val t = tts ?: return
        if (status != TextToSpeech.SUCCESS) return
        val pt = t.setLanguage(Lang.locale())
        if ((pt == TextToSpeech.LANG_MISSING_DATA || pt == TextToSpeech.LANG_NOT_SUPPORTED) && Lang.code == "pt") t.setLanguage(Locale("pt", "BR"))
        t.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        ttsReady = true
        while (queue.isNotEmpty()) speak(queue.removeFirst())
    }

    override fun onDestroy() {
        alive = false
        mainHandler.removeCallbacks(loop)
        // deixa acabar a última frase antes de desligar a voz
        val t = tts
        if (t != null) mainHandler.postDelayed({ try { t.shutdown() } catch (_: Exception) {} }, 4_000L)
        wake?.let { if (it.isHeld) it.release() }
        wake = null
        super.onDestroy()
    }

    companion object {
        private const val CH = "fazer_v2"
        private const val CH_END = "fazer-fim_v2"
        const val NOTIF_ID = 41
        private const val NOTIF_END = 42
        private const val ACTION_DONE = "feito"
        private const val ACTION_STOP = "parar"
        private const val ACTION_MORE = "mais"
        private const val EXTRA_FRESH = "novo"
        const val VOICE_EVERY_MS = 5 * 60_000L
        /** Sem resposta este tempo depois do fim, o temporizador pára sozinho. */
        private const val END_WAIT_MS = 30 * 60_000L
        /** O serviço está mesmo a correr? */
        @Volatile private var alive = false

        /**
         * Depois de reiniciar o telemóvel, atualizar a app ou o Android a fechar: o temporizador continua. Se já passou
         * da hora (ou o relógio andou para trás), acaba: antes ficava preso e tapava o telemóvel para sempre.
         */
        fun resume(ctx: Context) {
            val p = Prefs(ctx)
            if (!p.doRunning) return
            val now = System.currentTimeMillis()
            if (now < p.doStart - 5 * 60_000L || now > p.doUntil + END_WAIT_MS) { clear(ctx); return }
            if (!alive) try { ctx.startForegroundService(Intent(ctx, DoService::class.java)) } catch (_: Exception) {}
        }

        private fun doDay(p: Prefs) = runCatching { LocalDate.parse(p.doDay) }.getOrDefault(LocalDate.now())
        private fun proofNeeded(ctx: Context) = Prefs(ctx).doKey.let { it.isNotBlank() && Proof.needed(ctx, it) }

        fun minutes(ms: Long): String {
            val m = ((ms + 59_999L) / 60_000L).coerceAtLeast(1)
            return if (m == 1L) "1 minuto" else "$m minutos"
        }

        private fun channels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            Channels.make(nm, NotificationChannel(CH, "Estou a fazer", NotificationManager.IMPORTANCE_LOW))
            Channels.make(nm, NotificationChannel(CH_END, "Tempo da tarefa acabou", NotificationManager.IMPORTANCE_HIGH))
        }

        /** Começa o tempo de uma tarefa (de uma missão, se [key] não for vazio). */
        fun start(ctx: Context, name: String, key: String, day: LocalDate, minutes: Int, voice: Boolean) {
            val p = Prefs(ctx)
            val now = System.currentTimeMillis()
            p.doName = name
            p.doKey = key
            p.doDay = day.toString()
            p.doStart = now
            p.doUntil = now + minutes * 60_000L
            p.doEnded = 0L
            p.doVoice = voice
            p.doMinutes = minutes
            p.doExtended = false
            ctx.startForegroundService(Intent(ctx, DoService::class.java).putExtra(EXTRA_FRESH, true))
        }

        fun more(ctx: Context) {
            val p = Prefs(ctx)
            if (!p.doRunning) return
            p.doUntil = maxOf(p.doUntil, System.currentTimeMillis()) + 5 * 60_000L
            p.doEnded = 0L
            // Pedir mais tempo custa (pedido do David).
            p.doExtended = true
            p.losePoints(DoPoints.MORE_PENALTY)
            ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_END)
            try { ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(ctx)) } catch (_: Exception) {}
        }

        /** Acabaste: marca a missão, dá os pontos (e o "a tempo") e pára. Devolve o texto dos pontos. */
        fun complete(ctx: Context): String? {
            val p = Prefs(ctx)
            if (!p.doRunning) return null
            val now = System.currentTimeMillis()
            val key = p.doKey
            val day = doDay(p)
            val onTime = now <= p.doUntil
            val actual = ((now - p.doStart + 30_000L) / 60_000L).toInt().coerceAtLeast(1)
            var text: String? = null
            if (key.isNotBlank()) {
                val r = Tasks.setMissionDone(ctx, key, day, true)
                val res = DoPoints.of(p.doMinutes, actual, p.doExtended, DoPoints.typical(p.doHistory(key)))
                val got = Tasks.timed(ctx, key, day, res.total)
                p.addDoHistory(key, actual)
                text = listOfNotNull(r.text(), if (got > 0) "⏱️ ${if (res.speed > 0) "Mais depressa do que o costume"
                    else "Dentro do tempo"}: +$got" else null).joinToString("\n").ifBlank { null }
            } else if (onTime) text = "⏱️ Acabaste dentro do tempo. Boa!"
            clear(ctx)
            try { BlockService.start(ctx) } catch (_: Exception) {}
            return text
        }

        fun stop(ctx: Context) = clear(ctx)

        private fun clear(ctx: Context) {
            val p = Prefs(ctx)
            p.doStart = 0L
            p.doUntil = 0L
            p.doEnded = 0L
            p.doKey = ""
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.cancel(NOTIF_END)
            nm.cancel(NOTIF_ID)
            ctx.stopService(Intent(ctx, DoService::class.java))
        }

        private fun action(ctx: Context, action: String, req: Int) = PendingIntent.getService(ctx, req,
            Intent(ctx, DoService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        private fun open(ctx: Context) = PendingIntent.getActivity(ctx, 43,
            Intent(ctx, DoActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        /** "Feito" (numa missão com prova abre a câmara: antes marcava-a sem foto) e "+5 min". */
        private fun Notification.Builder.actions(ctx: Context) = this
            .addAction(Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_check), Lang.t("Feito"),
                if (proofNeeded(ctx)) Prefs(ctx).let { p -> PendingIntent.getActivity(ctx, 44, Proof.intent(ctx, p.doKey, doDay(p)),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
                else action(ctx, ACTION_DONE, 44)).build())
            .addAction(Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_add), Lang.t("+5 min (−${DoPoints.MORE_PENALTY})"),
                action(ctx, ACTION_MORE, 45)).build())

        fun notification(ctx: Context): Notification {
            val p = Prefs(ctx)
            return Notification.Builder(ctx, CH)
                .setSmallIcon(R.drawable.ic_timer)
                .setContentTitle(Lang.t("▶ ${p.doName}"))
                .setContentText(Lang.t(if (p.doVoice) "Lembro-te em voz alta de 5 em 5 min." else "Carrega em Feito quando acabares."))
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setWhen(p.doUntil)
                .setShowWhen(true)
                .setOngoing(true)
                .setDeleteIntent(Sticky.onDelete(ctx, Sticky.DO))
                .setContentIntent(open(ctx))
                .actions(ctx)
                .addAction(Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_delete), Lang.t("Parar"),
                    action(ctx, ACTION_STOP, 46)).build())
                .build()
        }

        private fun endNotification(ctx: Context) {
            val p = Prefs(ctx)
            val n = Notification.Builder(ctx, CH_END)
                .setSmallIcon(R.drawable.ic_timer)
                .setContentTitle(Lang.t("⏰ Tempo acabado: ${p.doName}"))
                .setContentText(Lang.t("Já está? Carrega em Feito, ou dá mais 5 minutos."))
                .setContentIntent(open(ctx))
                .actions(ctx)
                .setAutoCancel(true)
                .build()
            try { ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_END, n) } catch (_: Exception) {}
        }
    }
}

/** O ecrã do "Estou a fazer": escolher o tempo, e depois o círculo a encolher. */
class DoActivity : Activity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private var disk: TimerDisk? = null
    private var timeText: android.widget.TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        show()
    }

    private fun page(build: LinearLayout.() -> Unit) {
        val col = Ui.column(this, 18).apply {
            setBackgroundColor(Ui.BG)
            gravity = Gravity.CENTER_HORIZONTAL
            build()
        }
        Ui.applyInsets(col, Ui.dp(this, 24))
        setContentView(ScrollView(this).apply { isFillViewport = true; setBackgroundColor(Ui.BG); addView(col) })
    }

    private fun show() {
        mainHandler.removeCallbacks(tick)
        if (prefs.doRunning) running() else setup()
    }

    private fun setup() {
        val name0 = intent.getStringExtra(EXTRA_NAME).orEmpty()
        val key = intent.getStringExtra(EXTRA_KEY).orEmpty()
        val day = intent.getStringExtra(EXTRA_DAY)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now()
        var minutes = prefs.doMinutes
        page {
            addView(Ui.text(context, "Estou a fazer", 15f, Ui.MUTED).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(-1, -2))
            val til = TextInputLayout(context).apply { hint = "O que vais fazer?" }
            val name = TextInputEditText(til.context).apply {
                setText(name0); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                textSize = 22f
            }
            til.addView(name)
            if (key.isBlank()) addView(til, LinearLayout.LayoutParams(-1, -2))
            else addView(Ui.text(context, name0, 28f, bold = true).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(-1, -2))
            addView(Ui.text(context, "Quanto tempo tens para acabar?", 18f).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(-1, -2))
            addView(ChipGroup(context).apply {
                isSingleSelection = true
                isSelectionRequired = true
                for (m in PRESETS) addView(Chip(context).apply {
                    text = "$m min"; isCheckable = true; isChecked = m == minutes
                    setOnClickListener { minutes = m }
                })
                if (minutes !in PRESETS) minutes = 15.also { (getChildAt(PRESETS.indexOf(15)) as Chip).isChecked = true }
            })
            val voice = com.google.android.material.materialswitch.MaterialSwitch(context).apply {
                text = "Lembrar em voz alta de 5 em 5 min"; isChecked = prefs.doVoice; textSize = 16f
            }
            addView(voice, LinearLayout.LayoutParams(-1, -2))
            if (key.isNotBlank()) addView(Ui.text(context, DoPoints.hint(DoPoints.typical(prefs.doHistory(key))),
                14f, Ui.MUTED).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
            addView(Ui.button(context, "Começar") {
                val n = if (key.isBlank()) name.text?.toString()?.trim().orEmpty() else name0
                if (n.isEmpty()) { Lang.toast(context, "Escreve o que vais fazer.", Toast.LENGTH_SHORT).show(); return@button }
                DoService.start(this@DoActivity, n, key, day, minutes, voice.isChecked)
                show()
            }, LinearLayout.LayoutParams(-1, Ui.dp(context, 56)))
        }
    }

    private fun running() {
        val key = prefs.doKey
        val day = runCatching { LocalDate.parse(prefs.doDay) }.getOrDefault(LocalDate.now())
        val occ = if (key.isBlank()) null else prefs.occurrencesOn(day).firstOrNull { it.key == key }
        page {
            addView(Ui.text(context, prefs.doName, 26f, bold = true).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(-1, -2))
            val d = TimerDisk(context)
            disk = d
            val size = Ui.dp(context, 260)
            addView(d, LinearLayout.LayoutParams(size, size).apply { gravity = Gravity.CENTER_HORIZONTAL })
            val t = Ui.text(context, "", 40f, bold = true).apply { gravity = Gravity.CENTER }
            timeText = t
            addView(t, LinearLayout.LayoutParams(-1, -2))
            // Passos da missão, para ires marcando.
            val occSteps = occ?.mission?.stepsFor(occ.minute, day).orEmpty()
            if (occSteps.isNotEmpty()) addView(Ui.card(context).apply {
                occSteps.forEachIndexed { i, s ->
                    addView(com.google.android.material.checkbox.MaterialCheckBox(context).apply {
                        text = s; textSize = 17f; isChecked = prefs.isStepDone(key, i, day)
                        setOnCheckedChangeListener { _, v ->
                            val pts = Tasks.setStepDone(context, key, i, day, v)
                            if (pts > 0) Lang.toast(context, "+$pts pontos", Toast.LENGTH_SHORT).show()
                        }
                    })
                }
            }, LinearLayout.LayoutParams(-1, -2))
            // Enquanto o tempo corre, o resto do telemóvel fica tapado: só estas apps abrem (pedido do David).
            val cuts = DoLock.shortcuts(context)
            if (cuts.isNotEmpty()) addView(Ui.row(context, 8).apply {
                for ((label, open) in cuts) addView(Ui.button(context, label, primary = false) {
                    try { startActivity(open) } catch (_: Exception) {}
                }.apply { textSize = 13f }, LinearLayout.LayoutParams(0, Ui.dp(context, 48), 1f))
            }, LinearLayout.LayoutParams(-1, -2))
            addView(Ui.button(context, "Feito ✓") {
                // Missão com prova: a foto aprovada é que acaba o temporizador (com os pontos do tempo).
                val k = Prefs(this@DoActivity).doKey
                if (k.isNotBlank() && Proof.needed(this@DoActivity, k)) {
                    Proof.open(this@DoActivity, k, runCatching { java.time.LocalDate.parse(Prefs(this@DoActivity).doDay) }
                        .getOrDefault(java.time.LocalDate.now()))
                    return@button
                }
                val msg = DoService.complete(this@DoActivity)
                mainHandler.removeCallbacks(tick)
                page {
                    addView(View(context), LinearLayout.LayoutParams(1, Ui.dp(context, 120)))
                    addView(Ui.text(context, "🎉", 72f).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
                    addView(Ui.text(context, msg ?: "Feito!", 24f, bold = true).apply { gravity = Gravity.CENTER },
                        LinearLayout.LayoutParams(-1, -2))
                }
                mainHandler.postDelayed({ finish() }, 2_500L)
            }, LinearLayout.LayoutParams(-1, Ui.dp(context, 56)))
            addView(Ui.row(context, 10).apply {
                addView(Ui.button(context, "+5 min (−${DoPoints.MORE_PENALTY})", primary = false) { DoService.more(this@DoActivity); show() },
                    LinearLayout.LayoutParams(0, Ui.dp(context, 52), 1f))
                addView(Ui.button(context, "Parar", primary = false) {
                    TDialog(this@DoActivity)
                        .setTitle("Parar sem acabar?")
                        .setMessage("Não ganhas pontos por esta tarefa.")
                        .setPositiveButton("Parar") { _, _ -> DoService.stop(this@DoActivity); finish() }
                        .setNegativeButton("Continuar", null)
                        .show()
                },
                    LinearLayout.LayoutParams(0, Ui.dp(context, 52), 1f))
            }, LinearLayout.LayoutParams(-1, -2))
        }
        mainHandler.post(tick)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!prefs.doRunning) { finish(); return }
            val now = System.currentTimeMillis()
            val total = (prefs.doUntil - prefs.doStart).coerceAtLeast(1L)
            val rest = prefs.doUntil - now
            disk?.fraction = (rest.toFloat() / total).coerceIn(0f, 1f)
            val s = kotlin.math.abs(rest) / 1000L
            timeText?.text = (if (rest < 0) "+" else "") + "%d:%02d".format(s / 60, s % 60)
            timeText?.setTextColor(if (rest < 0) Ui.ACCENT else Ui.TEXT)
            mainHandler.postDelayed(this, 1_000L)
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(tick)
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_NAME = "nome"
        private const val EXTRA_KEY = "chave"
        private const val EXTRA_DAY = "dia"
        val PRESETS = listOf(5, 10, 15, 20, 30, 45, 60)

        fun intent(ctx: Context, name: String, key: String = "", day: LocalDate = LocalDate.now()): Intent =
            Intent(ctx, DoActivity::class.java)
                .putExtra(EXTRA_NAME, name).putExtra(EXTRA_KEY, key).putExtra(EXTRA_DAY, day.toString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}

/** Círculo vermelho que vai encolhendo como um relógio de cozinha: a fatia é o tempo que falta. */
class TimerDisk(ctx: Context) : View(ctx) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.CARD2 }
    private val wedge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.ACCENT }
    private val ticks = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.MUTED; strokeWidth = 3f }
    private val box = RectF()
    var fraction = 1f
        set(v) { field = v; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val r = minOf(width, height) / 2f
        val cx = width / 2f
        val cy = height / 2f
        canvas.drawCircle(cx, cy, r, track)
        val inner = r * 0.9f
        box.set(cx - inner, cy - inner, cx + inner, cy + inner)
        // do meio-dia para a esquerda: a fatia encolhe no sentido dos ponteiros
        canvas.drawArc(box, -90f, -360f * fraction, true, wedge)
        for (i in 0 until 12) {
            val a = Math.toRadians(i * 30.0)
            val x1 = cx + (r * 0.92f) * Math.sin(a).toFloat()
            val y1 = cy - (r * 0.92f) * Math.cos(a).toFloat()
            val x2 = cx + r * Math.sin(a).toFloat()
            val y2 = cy - r * Math.cos(a).toFloat()
            canvas.drawLine(x1, y1, x2, y2, ticks)
        }
        canvas.drawCircle(cx, cy, r * 0.06f, ticks)
    }
}

/**
 * Enquanto o "Estou a fazer" corre, o telemóvel fica tapado como num bloqueio total (pedido do David, 17 dez).
 * Só abrem: Spotify, mensagens, contactos, WhatsApp, chamadas, emergência, navegação e o LOCK Down.
 */
object DoLock {
    val ALLOWED = Overdue.SAFE - "com.android.settings" + setOf(
        "com.spotify.music",
        Fitbit.PACKAGE, // começar/ver o treino na Google Health (Fitbit)
        "com.whatsapp", "com.whatsapp.w4b",
        "com.samsung.android.messaging", "com.google.android.apps.messaging", "com.android.mms",
        "com.android.contacts", "com.android.server.telecom",
        "com.google.android.permissioncontroller", "com.android.permissioncontroller",
    )

    fun allowed(ctx: Context, pkg: String): Boolean = pkg in ALLOWED ||
        pkg == runCatching { android.provider.Telephony.Sms.getDefaultSmsPackage(ctx) }.getOrNull() ||
        pkg == runCatching { ctx.getSystemService(android.telecom.TelecomManager::class.java).defaultDialerPackage }.getOrNull()

    /** Atalhos do ecrã do temporizador: só os que existem neste telemóvel. */
    fun shortcuts(ctx: Context): List<Pair<String, Intent>> {
        val pm = ctx.packageManager
        fun app(pkg: String) = pm.getLaunchIntentForPackage(pkg)
        fun kind(category: String) = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, category)
            .takeIf { it.resolveActivity(pm) != null }
        return listOfNotNull(
            app("com.spotify.music")?.let { "Spotify" to it },
            kind(Intent.CATEGORY_APP_MESSAGING)?.let { "Mensagens" to it },
            kind(Intent.CATEGORY_APP_CONTACTS)?.let { "Contactos" to it },
            (app("com.whatsapp") ?: app("com.whatsapp.w4b"))?.let { "WhatsApp" to it },
        ).map { (l, i) -> l to i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    }
}
