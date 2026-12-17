package pt.lockdown.app

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.LocalTime

/**
 * Vê qual é a app que está à frente (Acesso de utilização) e, se for Instagram, Facebook
 * ou TikTok entre as 22:00 e as 11:00, tapa-a com um ecrã e manda-te para o ecrã inicial.
 */
class BlockService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var lastQuery = 0L
    private var foreground: String? = null
    private var overlay: View? = null
    private var lastWatchdog = 0L
    private var lastSpend = 0L
    private var suppressUntil = 0L
    private var lastHealth = 0L
    private val scope = kotlinx.coroutines.MainScope()
    private var overlayVerdict: BlockRules.Verdict? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Sequências e bloqueio", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            }
        )
        nm.deleteNotificationChannel("bloqueio") // canal antigo
        // Primeiro uma notificação simples (não pode falhar); o painel desenhado vem logo a seguir.
        startForeground(NOTIF_ID, statusNotification(art = false), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        homePkg = try {
            packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        } catch (_: Exception) { null }
        lastQuery = System.currentTimeMillis() - 60_000
        handler.post(loop)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        refreshStatus(force = true)
        return START_STICKY
    }

    private var lastStatus: StatusData? = null
    /** O ecrã inicial que usas (nunca fica bloqueado, nem no modo foco). */
    private var homePkg: String? = null
    /** Se o Android recusar o painel desenhado, fica a notificação de texto. */
    private var artFailed = false

    /** Notificação permanente: um pequeno painel com as sequências, o treino de hoje e as missões. */
    private fun statusNotification(data: StatusData = StatusData.from(this, Prefs(this), duoDone),
                                   art: Boolean = !artFailed): Notification {
        val title = "🔥 ${data.workoutStreak} dias a treinar  ·  ☀️ ${data.wakeStreak} a acordar à primeira"
        val text = (if (data.trainedToday) "Hoje: treino feito" else "Hoje: ainda não treinaste") +
            (if (data.missionsTotal > 0) "  ·  missões ${data.missionsDone}/${data.missionsTotal}" else "") +
            "  ·  ${data.bankMin} min de apps" + if (data.paused) "  ·  pausa de emergência" else ""
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_local_fire_department)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
        if (!art) return b.setStyle(Notification.BigTextStyle().bigText("$text\n${data.nudge}")).build()
        try {
            // Largura útil de uma notificação: o ecrã menos as margens.
            val w = (resources.displayMetrics.widthPixels - 48 * resources.displayMetrics.density).toInt()
            val small = android.widget.RemoteViews(packageName, R.layout.notif_art).apply {
                setImageViewBitmap(R.id.art, StatusArt.small(this@BlockService, data, w))
                setContentDescription(R.id.art, "$title. $text")
            }
            val big = android.widget.RemoteViews(packageName, R.layout.notif_art).apply {
                setImageViewBitmap(R.id.art, StatusArt.big(this@BlockService, data, w))
                setContentDescription(R.id.art, "$title. $text. ${data.nudge}")
            }
            b.setStyle(Notification.DecoratedCustomViewStyle())
                .setCustomContentView(small)
                .setCustomBigContentView(big)
        } catch (_: Exception) {
            b.setStyle(Notification.BigTextStyle().bigText("$text\n${data.nudge}"))
        }
        return b.build()
    }

    /** Só redesenha quando alguma coisa mudou. */
    private fun refreshStatus(force: Boolean = false) {
        val data = StatusData.from(this, Prefs(this), duoDone)
        if (!force && data == lastStatus) return
        lastStatus = data
        val nm = getSystemService(NotificationManager::class.java)
        try {
            nm.notify(NOTIF_ID, statusNotification(data))
        } catch (_: Exception) {
            // ex.: imagem grande demais para este Android: passa a texto e não volta a tentar
            artFailed = true
            try { nm.notify(NOTIF_ID, statusNotification(data, art = false)) } catch (_: Exception) {}
        }
        try { LockWidget.update(this, data) } catch (_: Exception) {}
    }

    private val loop = object : Runnable {
        override fun run() {
            val on = getSystemService(PowerManager::class.java).isInteractive
            if (on) try { check() } catch (_: Exception) {}
            // Um erro aqui não pode parar o ciclo (nem fechar a app): cada parte tem o seu try.
            try {
                Prefs(this@BlockService).let { if (it.focusStart > 0 && !it.focusActive) Gamify.finishFocus(this@BlockService) }
            } catch (_: Exception) {}
            try { checkNightWarning(LocalTime.now(), Prefs(this@BlockService)) } catch (_: Exception) {}
            val now = System.currentTimeMillis()
            if (now - lastWatchdog > 30_000) {
                lastWatchdog = now
                // Com o ecrã desligado não há nada para bloquear: o vigia acorda o telemóvel muito menos vezes.
                try { Scheduler.scheduleWatchdog(this@BlockService, if (on) 90_000L else 10 * 60_000L) } catch (_: Exception) {}
                try {
                    val p = Prefs(this@BlockService)
                    if (p.duolingoOn && duolingoDoneCached(now)) p.markDuolingo()
                } catch (_: Exception) {}
                try { flushUsed() } catch (_: Exception) {}
                try { Reminders.tick(this@BlockService) } catch (_: Exception) {}
                try { Gamify.checkMedals(this@BlockService) } catch (_: Exception) {}
                try { refreshStatus() } catch (_: Exception) {}
                try { permissionNag(now) } catch (_: Exception) {}
            }
            if (now - lastHealth > 15 * 60_000L) {
                lastHealth = now
                syncHealth()
                scope.launch { try { Updater.check(this@BlockService, force = false) } catch (_: Exception) {} }
            }
            handler.postDelayed(this, if (on) 600L else 5000L)
        }
    }

    private fun check() {
        if (!hasUsageAccess(this)) return
        val usm = getSystemService(UsageStatsManager::class.java)
        val now = System.currentTimeMillis()
        val events = usm.queryEvents(lastQuery, now)
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) foreground = e.packageName
            if (e.timeStamp > lastQuery) lastQuery = e.timeStamp
        }
        // lastQuery avança só até ao último evento visto, para não perder eventos que chegam atrasados
        if (now - lastQuery > 120_000) lastQuery = now - 60_000

        val t = LocalTime.now()
        val prefs = Prefs(this)
        val blocked = prefs.effectiveBlocked(now)
        val duoDone = if (foreground in blocked) duolingoDoneCached(now) else true
        val fg = foreground?.takeIf { it != homePkg }
        var verdict = BlockRules.decide(fg, blocked, t.hour, t.minute, prefs.bankMs, prefs.paused, duoDone,
            focus = prefs.focusActive, focusAllowed = prefs.focusAllowed, passMs = fg?.let { prefs.passMs(it) } ?: 0L,
            clockOk = autoClock(now))
        // Pausa consciente: antes de gastar minutos, 10 segundos para pensar.
        if (verdict == BlockRules.Verdict.SPENDING && fg != null && prefs.mindfulOn) {
            val last = mindfulOk[fg]
            if (last == null || now - last > Mindful.GRACE_MS) verdict = BlockRules.Verdict.MINDFUL else mindfulOk[fg] = now
        }
        if (verdict == BlockRules.Verdict.PASS && fg != null) {
            // Tempo comprado na loja para esta app: gasta-se dele, não do saldo.
            val spent = (now - lastSpend).coerceIn(0L, 2_000L)
            prefs.usePass(fg, spent)
            pendingUsed += spent
        }
        if (verdict == BlockRules.Verdict.SPENDING) {
            // Estás a gastar minutos ganhos: desconta o tempo desde a última verificação.
            val spent = (now - lastSpend).coerceIn(0L, 2_000L)
            val before = prefs.bankMs
            prefs.bankMs = before - spent
            pendingUsed += spent
            Warnings.bankWarning(before, prefs.bankMs)?.let { m ->
                val msg = "Os teus minutos acabam daqui a ${Warnings.text(m)}"
                Warnings.notify(this, "⏳ $msg", "Depois as apps bloqueadas fecham. Treina para ganhar mais.")
                android.widget.Toast.makeText(this, "LOCK Down: $msg", android.widget.Toast.LENGTH_LONG).show()
            }
        }
        lastSpend = now
        if (now < suppressUntil) return
        when (verdict) {
            BlockRules.Verdict.NIGHT, BlockRules.Verdict.NO_TIME, BlockRules.Verdict.NEED_DUOLINGO,
            BlockRules.Verdict.FOCUS, BlockRules.Verdict.CLOCK -> showOverlay(fg!!, verdict)
            BlockRules.Verdict.MINDFUL -> showPause(fg!!)
            else -> hideOverlay()
        }
    }

    /** Apps em que já passaste a pausa consciente (e quando as usaste pela última vez). */
    private val mindfulOk = mutableMapOf<String, Long>()
    private var overlayPkg: String? = null

    /** Ecrã da pausa consciente: 10 s, quanto já gastaste hoje e uma frase para pensares. */
    private fun showPause(pkg: String) {
        if (overlay != null && overlayVerdict == BlockRules.Verdict.MINDFUL && overlayPkg == pkg) return
        hideOverlay()
        if (!Settings.canDrawOverlays(this)) return
        val ctx = this
        val p = Prefs(this)
        val name = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) { "esta app" }
        val today = java.time.LocalDate.now()
        val usedToday = (p.dayLog("used")[today] ?: 0L) + pendingUsed
        val occ = p.occurrencesOn(today)
        val duoLeft = if (p.duolingoOn) (p.duolingoMinutes - Duolingo.minutesToday(this)).coerceAtLeast(0) else 0
        val phrase = Mindful.phrases(p.trainedToday, occ.count { !p.isDone(it, today) }, duoLeft).first()
        lateinit var open: android.widget.Button
        val col = Ui.column(this, 20).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(Ui.BG)
            val pad = Ui.dp(ctx, 32); setPadding(pad, pad, pad, pad)
            addView(Ui.text(ctx, "🤔", 64f).apply { gravity = Gravity.CENTER })
            addView(Ui.text(ctx, phrase, 26f, bold = true).apply { gravity = Gravity.CENTER })
            addView(Ui.text(ctx, "Hoje já gastaste ${Summary.duration(usedToday)} nas apps bloqueadas. " +
                "Tens ${p.bankMs / 60_000L} min.", 17f, Ui.MUTED).apply { gravity = Gravity.CENTER })
            addView(Ui.button(ctx, "Desistir 💪") {
                p.resisted = p.resisted + 1
                hideOverlay()
                goHome()
                android.widget.Toast.makeText(ctx, "Boa! Já resististe ${p.resisted} vezes.", android.widget.Toast.LENGTH_SHORT).show()
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            open = Ui.button(ctx, "Abrir $name (${Mindful.SECONDS})", primary = false) {
                mindfulOk[pkg] = System.currentTimeMillis()
                lastSpend = System.currentTimeMillis()
                hideOverlay()
            }.apply { isEnabled = false; alpha = 0.5f }
            addView(open, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        if (!addOverlay(col, BlockRules.Verdict.MINDFUL)) return
        overlayPkg = pkg
        var left = Mindful.SECONDS
        val tick = object : Runnable {
            override fun run() {
                if (overlay !== col) return
                left--
                if (left > 0) { open.text = "Abrir $name ($left)"; handler.postDelayed(this, 1000) }
                else { open.text = "Abrir $name mesmo assim"; open.isEnabled = true; open.alpha = 1f }
            }
        }
        handler.postDelayed(tick, 1000)
    }

    private fun addOverlay(view: View, verdict: BlockRules.Verdict): Boolean {
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.OPAQUE
        )
        return try {
            getSystemService(WindowManager::class.java).addView(view, lp)
            overlay = view
            overlayVerdict = verdict
            true
        } catch (_: Exception) { goHome(); false }
    }

    private var pendingUsed = 0L

    /** Guarda o tempo gasto nas apps bloqueadas (para o resumo da semana). */
    private fun flushUsed() {
        if (pendingUsed <= 0L) return
        Prefs(this).addDay("used", java.time.LocalDate.now(), pendingUsed)
        pendingUsed = 0L
    }

    /** De 15 em 15 minutos vai ver se há treinos novos no Health Connect. */
    private fun syncHealth() {
        scope.launch {
            try {
                for (w in HealthSync.sync(this@BlockService)) {
                    Notify.points(this@BlockService, "${w.title}: ${w.kcal} kcal",
                        "+${w.points} pontos = +${w.points / 10} min de apps. Boa! 💪")
                }
            } catch (_: Exception) {}
        }
    }

    private var lastNightWarning = ""

    /** Às 21:00, 21:30, 21:50, 21:55 e 21:59 avisa que as apps vão fechar às 22:00. */
    private fun checkNightWarning(t: LocalTime, prefs: Prefs) {
        val m = Warnings.nightWarning(t.hour, t.minute) ?: return
        val key = "${java.time.LocalDate.now()}-$m"
        if (key == lastNightWarning || prefs.paused) return
        lastNightWarning = key
        val n = prefs.effectiveBlocked().size
        Warnings.notify(this, "🌙 As apps fecham daqui a ${Warnings.text(m)}",
            "Às 22:00 fecham $n apps até às 11:00, mesmo com minutos.")
    }

    private var lastNag = 0L

    /** Sem Acesso de utilização ou sem sobreposição o bloqueio não funciona: avisa de 30 em 30 min. */
    private fun permissionNag(now: Long) {
        val usage = hasUsageAccess(this)
        val over = Settings.canDrawOverlays(this)
        if ((usage && over) || Prefs(this).paused || now - lastNag < 30 * 60_000L) return
        lastNag = now
        Warnings.notify(this, "⚠️ O bloqueio está desligado",
            "Falta ${if (!usage) "o Acesso de utilização" else "a permissão de aparecer por cima"}. " +
                "Toca e devolve-a em Definições › Permissões.")
    }

    private var clockCheckedAt = 0L
    private var clockOk = true

    /** "Data e hora automáticas" e "fuso horário automático" ligados (visto no máximo de 10 em 10 s). */
    private fun autoClock(now: Long): Boolean {
        if (now - clockCheckedAt > 10_000L) {
            clockCheckedAt = now
            clockOk = Gamify.autoClock(this)
        }
        return clockOk
    }

    private var duoCheckedAt = 0L
    private var duoDone = false
    /** Dia e minutos já cumpridos: depois de feito, não volta a ler o histórico do dia todo. */
    private var duoDoneDay: java.time.LocalDate? = null
    private var duoDoneFor = 0

    /** Ver o tempo de Duolingo custa um pouco: no máximo uma vez a cada 20 s, e nada depois de feito. */
    private fun duolingoDoneCached(now: Long): Boolean {
        val p = Prefs(this)
        if (!p.duolingoOn) return true.also { duoDone = true }
        val today = java.time.LocalDate.now()
        if (duoDoneDay == today && duoDoneFor >= p.duolingoMinutes) return true.also { duoDone = true }
        if (now - duoCheckedAt > 20_000L) {
            duoCheckedAt = now
            duoDone = Duolingo.minutesToday(this) >= p.duolingoMinutes
            if (duoDone) { duoDoneDay = today; duoDoneFor = p.duolingoMinutes }
        }
        return duoDone
    }

    private fun goHome() {
        try {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {}
    }

    private fun showOverlay(pkg: String, verdict: BlockRules.Verdict) {
        if (overlay != null && overlayVerdict == verdict && overlayPkg == pkg) return
        hideOverlay()
        if (!Settings.canDrawOverlays(this)) { goHome(); return }
        val name = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) { "Esta app" }
        val p = Prefs(this)
        val ctx = this
        val col = Ui.column(this, 20).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(Ui.BG)
            val pad = Ui.dp(ctx, 32); setPadding(pad, pad, pad, pad)
            addView(Ui.text(ctx, "🔒", 64f).apply { gravity = Gravity.CENTER })
            if (verdict == BlockRules.Verdict.FOCUS) {
                val left = ((p.focusUntil - System.currentTimeMillis()) / 60_000L) + 1
                addView(Ui.text(ctx, "🎯 Modo foco", 26f, bold = true).apply { gravity = Gravity.CENTER })
                addView(Ui.text(ctx, "Faltam $left min. No fim ganhas ${Focus.points(p.focusMinutes)} pontos. " +
                    "Volta ao que estavas a fazer!", 18f, Ui.TEXT).apply { gravity = Gravity.CENTER })
                addView(Ui.button(ctx, "Voltar ao LOCK Down") {
                    hideOverlay()
                    suppressUntil = System.currentTimeMillis() + 2_000L
                    startActivity(Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_TREINO)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            } else if (verdict == BlockRules.Verdict.CLOCK) {
                addView(Ui.text(ctx, "A hora está em manual ⏰", 26f, bold = true).apply { gravity = Gravity.CENTER })
                addView(Ui.text(ctx, "Com a data e hora à mão, $name fica fechado. Liga \"Data e hora automáticas\" " +
                    "(e o fuso horário automático) e volta a abrir.", 18f, Ui.TEXT).apply { gravity = Gravity.CENTER })
                addView(Ui.button(ctx, "Abrir data e hora") {
                    hideOverlay()
                    suppressUntil = System.currentTimeMillis() + 4_000L
                    try {
                        startActivity(Intent(Settings.ACTION_DATE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) {}
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            } else if (verdict == BlockRules.Verdict.NIGHT) {
                addView(Ui.text(ctx, "$name está fechado", 26f, bold = true).apply { gravity = Gravity.CENTER })
                addView(Ui.text(ctx, "Das 22:00 às 11:00 não abre, nem com minutos. Vai descansar 🙂", 17f, Ui.MUTED)
                    .apply { gravity = Gravity.CENTER })
            } else if (verdict == BlockRules.Verdict.NEED_DUOLINGO) {
                addView(Ui.text(ctx, "Primeiro o Duolingo 🦉", 26f, bold = true).apply { gravity = Gravity.CENTER })
                addView(Ui.text(ctx, "Hoje já fizeste ${Duolingo.minutesToday(ctx)} de ${p.duolingoMinutes} min. " +
                    "Acaba e $name abre (se tiveres minutos).", 18f, Ui.TEXT).apply { gravity = Gravity.CENTER })
                addView(Ui.button(ctx, "Abrir Duolingo") {
                    hideOverlay()
                    suppressUntil = System.currentTimeMillis() + 4_000L
                    Duolingo.open(ctx)
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            } else {
                addView(Ui.text(ctx, "Sem minutos para $name", 26f, bold = true).apply { gravity = Gravity.CENTER })
                addView(Ui.text(ctx, "Faz o treino caseiro ou vai ao ginásio para ganhar minutos. Bora? 💪", 18f, Ui.TEXT)
                    .apply { gravity = Gravity.CENTER })
                addView(Ui.button(ctx, "Treinar agora") {
                    hideOverlay()
                    suppressUntil = System.currentTimeMillis() + 4_000L
                    startActivity(Intent(ctx, WorkoutActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            addView(Ui.button(ctx, "Sair", primary = false) { goHome() },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(Ui.text(ctx, "Emergência", 14f, Ui.MUTED).apply {
                gravity = Gravity.CENTER
                setPadding(0, Ui.dp(ctx, 16), 0, 0)
                setOnClickListener {
                    hideOverlay()
                    suppressUntil = System.currentTimeMillis() + 4_000L
                    startActivity(Intent(ctx, EmergencyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        if (addOverlay(col, verdict)) overlayPkg = pkg
        // À noite manda logo para o ecrã inicial; de dia deixa-te escolher treinar.
        if (verdict == BlockRules.Verdict.NIGHT) handler.postDelayed({ goHome() }, 1500)
    }

    private fun hideOverlay() {
        overlay?.let {
            try { getSystemService(WindowManager::class.java).removeView(it) } catch (_: Exception) {}
        }
        overlay = null
        overlayVerdict = null
        overlayPkg = null
    }

    override fun onDestroy() {
        flushUsed()
        handler.removeCallbacks(loop)
        scope.cancel()
        hideOverlay()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "estado"
        const val NOTIF_ID = 2

        fun start(ctx: Context) {
            try {
                ctx.startForegroundService(Intent(ctx, BlockService::class.java))
            } catch (_: Exception) {
                // O Android pode recusar arrancar em segundo plano; o vigia tenta de novo daqui a 15 min.
            }
        }

        fun hasUsageAccess(ctx: Context): Boolean {
            val ops = ctx.getSystemService(AppOpsManager::class.java)
            @Suppress("DEPRECATION")
            val mode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
            return mode == AppOpsManager.MODE_ALLOWED
        }
    }
}
