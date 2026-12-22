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
import android.view.View
import android.view.WindowManager
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.LocalTime

/**
 * Vê qual é a app que está à frente (Acesso de utilização) e, se for Instagram, Facebook
 * ou TikTok entre as 22:00 e as 11:00, tapa-a com um ecrã e manda-te para o ecrã inicial.
 */
class BlockService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastQuery = 0L
    private var foreground: String? = null
    private var overlay: View? = null
    /** Temporizador discreto: um comprimido pequeno no canto com o tempo que sobra. */
    private var pill: android.widget.TextView? = null
    private var lastWatchdog = 0L
    private var lastSpend = 0L
    private var lastHealth = 0L
    private var lastGood = 0L
    private val scope = kotlinx.coroutines.MainScope()
    private var overlayVerdict: BlockRules.Verdict? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        Channels.make(nm, 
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
        instance = this
        mainHandler.post(loop)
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
            .setContentTitle(Lang.t(title))
            .setContentText(Lang.t(text))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setDeleteIntent(Sticky.onDelete(this, Sticky.STATUS)) // tiraste-a? volta daqui a 5 s
            // Um botão pequeno, sempre à mão: "Apetece-me comer" abre logo o ecrã da pausa.
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_timer),
                Lang.t("Apetece-me comer"), PendingIntent.getActivity(this, 77, Intent(this, CravingActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
        if (!art) return b.setStyle(Notification.BigTextStyle().bigText(Lang.t("$text\n${data.nudge}"))).build()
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
            b.setStyle(Notification.BigTextStyle().bigText(Lang.t("$text\n${data.nudge}")))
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
            lastLoop = System.currentTimeMillis()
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
                try { webWatch() } catch (_: Exception) {}
                try { Gym.watch(this@BlockService) } catch (_: Exception) {}
                try { Prefs(this@BlockService).chargeVacationToday() } catch (_: Exception) {}
                try { Gamify.checkMedals(this@BlockService) } catch (_: Exception) {}
                try { refreshStatus() } catch (_: Exception) {}
                try { permissionNag(now) } catch (_: Exception) {}
            }
            // Apps boas: de 5 em 5 min dá os pontos dos minutos novos (e uma última vez antes da meia-noite).
            if (now - lastGood > 5 * 60_000L || (LocalTime.now().let { it.hour == 23 && it.minute >= 58 } && now - lastGood > 60_000L)) {
                lastGood = now
                scope.launch {
                    try { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { GoodApps.credit(this@BlockService) } }
                    catch (_: Exception) {}
                }
            }
            if (now - lastHealth > 15 * 60_000L) {
                lastHealth = now
                syncHealth()
                // (com o LOCK Down aberto não: a atualização fechava-o a meio do que estás a fazer)
                if (foreground != packageName) scope.launch {
                    try { Updater.check(this@BlockService, force = false) } catch (_: Exception) {}
                }
                try { Emergency.notifyIfReady(this@BlockService) } catch (_: Exception) {}
                // Outros dispositivos teus (relé ntfy.sh, cifrado): de 15 em 15 min.
                scope.launch {
                    try { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { RelayHub.poll(this@BlockService) } }
                    catch (_: Exception) {}
                }
            }
            // 0,3 s com o ecrã ligado: a app fechada quase não chega a aparecer.
            mainHandler.postDelayed(this, if (on) 300L else 5000L)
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
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                // Saíste da Google Health (que acabou de sincronizar o relógio): lê os treinos daqui a 30 s.
                if (foreground in HealthSync.HEALTH_APPS && e.packageName != foreground)
                    lastHealth = minOf(lastHealth, now - 15 * 60_000L + 30_000L)
                foreground = e.packageName
            }
            if (e.timeStamp > lastQuery) lastQuery = e.timeStamp
        }
        // lastQuery avança só até ao último evento visto, para não perder eventos que chegam atrasados
        if (now - lastQuery > 120_000) lastQuery = now - 60_000

        val t = LocalTime.now()
        val prefs = Prefs(this)
        // Primeiro passo: abrir o Duolingo logo depois de acordar dá pontos.
        if (foreground == Duolingo.PACKAGE && Morning.inFirstStep(prefs.wokeAt, now)) FirstStep.duolingoOpened(this)
        val blocked = prefs.effectiveBlocked(now)
        val duoDone = if (foreground in blocked) duolingoDoneCached(now) else true
        currentForeground = foreground
        val fg = foreground?.takeIf { it != homePkg }
        var verdict = BlockRules.decide(fg, blocked, t.hour, t.minute, prefs.bankMs, prefs.paused, duoDone,
            focus = prefs.focusActive, focusAllowed = prefs.focusAllowed, passMs = fg?.let { prefs.passMs(it) } ?: 0L,
            clockOk = autoClock(now))
        // Férias: de dia as apps abrem sem gastar minutos nem pedir o Duolingo; à noite abrem, mas gastam
        // minutos como num dia normal (com um aviso antes, de 30 em 30 min por app).
        if (prefs.vacationToday && !prefs.paused && fg != null) {
            val ok = holidayOk[fg]?.let { now - it < HOLIDAY_GRACE_MS } == true
            verdict = BlockRules.holiday(verdict, prefs.bankMs, prefs.passMs(fg), BlockRules.isBlockedTime(t.hour, t.minute), ok)
            if (ok && verdict == BlockRules.Verdict.SPENDING) { holidayOk[fg] = now; mindfulOk[fg] = now }
        }
        var target = fg
        // "Estou a fazer" a correr: o telemóvel todo fica tapado pelo temporizador, menos as apps permitidas.
        val front = foreground
        if (prefs.doRunning && now - lastDoCheck > 10_000L) { lastDoCheck = now; DoService.resume(this) }
        if (prefs.doRunning && !prefs.paused && front != null && front != packageName && !DoLock.allowed(this, front) && !inCall()) {
            if (now - lastDoPull > 1_500L) {
                lastDoPull = now
                try {
                    startActivity(Intent(this, DoActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                } catch (_: Exception) {}
            }
            hideOverlay()
            hidePill()
            return
        }
        // Missão em atraso: tapa tudo (também o ecrã inicial) até estar feita, menos chamadas, mapas e o LOCK Down.
        if (foreground != null && foreground !in Overdue.SAFE && overdue(prefs, now) != null && !inCall()) {
            verdict = BlockRules.Verdict.MISSION
            target = foreground
        }
        // Pausa obrigatória depois de X minutos seguidos nas apps marcadas (mesmo com minutos no banco).
        if ((verdict == BlockRules.Verdict.SPENDING || verdict == BlockRules.Verdict.PASS) &&
            prefs.sessionLimit > 0 && Session.onBreak(prefs.session, now)) verdict = BlockRules.Verdict.BREAK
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
        if (verdict == BlockRules.Verdict.PASS || verdict == BlockRules.Verdict.SPENDING) {
            countSession(prefs, now, (now - lastSpend).coerceIn(0L, 2_000L))
        }
        if (verdict == BlockRules.Verdict.SPENDING) {
            // Estás a gastar minutos ganhos: desconta o tempo desde a última verificação.
            val spent = (now - lastSpend).coerceIn(0L, 2_000L)
            val before = prefs.spendBank(spent)
            pendingUsed += spent
            Warnings.bankWarning(before, prefs.bankMs)?.let { m ->
                val msg = "Os teus minutos acabam daqui a ${Warnings.text(m)}"
                Warnings.notify(this, "⏳ $msg", "Depois as apps bloqueadas fecham. Treina para ganhar mais.")
                Lang.toast(this, "LOCK Down: $msg", android.widget.Toast.LENGTH_LONG).show()
            }
        }
        lastSpend = now
        // Temporizador discreto: enquanto gastas minutos (ou um passe da loja), mostra quanto te sobra.
        // O que não gastares fica para a próxima vez: só desconta o tempo com a app à frente.
        if (prefs.timerPill && fg != null && (verdict == BlockRules.Verdict.SPENDING || verdict == BlockRules.Verdict.PASS))
            showPill(if (verdict == BlockRules.Verdict.PASS) "🎟 " + Pill.format(prefs.passMs(fg)) else "⏱ " + Pill.format(prefs.bankMs))
        else hidePill()
        if (now < suppressUntil) return
        when (verdict) {
            BlockRules.Verdict.NIGHT, BlockRules.Verdict.NO_TIME, BlockRules.Verdict.NEED_DUOLINGO,
            BlockRules.Verdict.FOCUS, BlockRules.Verdict.CLOCK, BlockRules.Verdict.MINDFUL,
            BlockRules.Verdict.BREAK, BlockRules.Verdict.MISSION,
            BlockRules.Verdict.HOLIDAY -> cover(target!!, verdict, now)
            else -> {
                // O ecrã de bloqueio acabou de abrir mas ainda não se desenhou: a camada fica mais um pouco.
                val opening = foreground == packageName && !BlockActivity.drawn && now - lastLaunch < 2_000L
                if (!opening) hideOverlay()
            }
        }
    }

    /** Soma o tempo seguido nas apps marcadas; avisa 5 e 1 min antes e começa a pausa no limite. */
    private fun countSession(prefs: Prefs, now: Long, spent: Long) {
        val limit = prefs.sessionLimit
        if (limit <= 0) return
        val step = Session.use(prefs.session, now, spent, limit, prefs.sessionBreak)
        prefs.session = step.state
        step.warn?.let { m ->
            val msg = "Pausa de ${prefs.sessionBreak} min daqui a ${Warnings.text(m)}"
            Warnings.notify(this, "⏸️ $msg", "Já estás quase $limit min seguidos nas apps. Acaba o que estás a ver.")
            Lang.toast(this, "LOCK Down: $msg", android.widget.Toast.LENGTH_LONG).show()
        }
        if (step.breakStarted) {
            Warnings.notify(this, "⏸️ Pausa de ${prefs.sessionBreak} min",
                "Estiveste $limit min seguidos nas apps. Voltam a abrir às ${clock(step.state.breakUntil)}.")
        }
    }

    private var lastWebStart = 0L

    /** A VPN está como o interruptor diz (David, 22 dez: "apenas uma forma de ligar e desligar"). */
    private fun webWatch() {
        val p = Prefs(this)
        // Outra VPN tomou o lugar (ex.: Tailscale): o Android já não deixa ligar a nossa, por isso o interruptor desliga.
        if (p.webBlock && !WebBlockVpn.running && WebBlock.needsConsent(this)) p.webBlock = false
        val on = p.webBlock
        // (de 10 em 10 min também, para apanhar navegadores novos)
        if (on && (!WebBlockVpn.running || System.currentTimeMillis() - lastWebStart > 10 * 60_000L)) {
            lastWebStart = System.currentTimeMillis(); WebBlock.start(this)
        }
        if (!on && WebBlockVpn.running) WebBlock.stop(this)
    }

    private var overdueAt = 0L
    private var overdueOcc: Occ? = null

    /** A missão em atraso que tapa o ecrã (vista de segundo a segundo, para não ler tudo a cada 0,3 s). */
    private fun overdue(prefs: Prefs, now: Long): Occ? {
        if (now - overdueAt > 1_000L || now < overdueAt) {
            overdueAt = now
            overdueOcc = try { overdueNow(prefs) } catch (_: Exception) { null }
        }
        return overdueOcc
    }

    /** Numa chamada (normal, WhatsApp, Meet…) nunca se tapa nada. */
    private fun inCall(): Boolean = try {
        val mode = getSystemService(android.media.AudioManager::class.java).mode
        mode == android.media.AudioManager.MODE_IN_CALL || mode == android.media.AudioManager.MODE_IN_COMMUNICATION ||
            mode == android.media.AudioManager.MODE_RINGTONE
    } catch (_: Exception) { false }

    private var overlayPkg: String? = null
    private var lastDoPull = 0L
    private var lastDoCheck = 0L
    private var lastLaunch = 0L
    private var lastLaunchKey = ""

    /** A camada rápida: tira-se a si própria (a app fica por baixo). */
    private val overlayHost = object : BlockScreen.Host {
        override fun dismiss() = hideOverlay()
        override fun reveal(pkg: String) {
            lastSpend = System.currentTimeMillis()
            hideOverlay()
        }
    }

    /**
     * Tapa a app fechada. Primeiro a camada rápida (aparece logo), depois o ecrã a sério
     * ([BlockActivity]): a app fica em pausa e o ecrã parece do próprio telemóvel.
     */
    private fun cover(pkg: String, verdict: BlockRules.Verdict, now: Long) {
        if (!Settings.canDrawOverlays(this)) { goHome(); return }
        if (BlockActivity.visible) return
        if (!(overlay != null && overlayVerdict == verdict && overlayPkg == pkg)) {
            hideOverlay()
            if (verdict == BlockRules.Verdict.MINDFUL) {
                // Nova pausa: os 10 segundos contam a partir de agora.
                val st = pauseStart[pkg]
                if (st == null || now - st > 30_000L) pauseStart[pkg] = now
            }
            val view = try { BlockScreen.view(this, pkg, verdict, overlayHost) } catch (_: Exception) { null }
            if (view != null && addOverlay(view, verdict)) overlayPkg = pkg
        }
        val key = "$pkg/$verdict"
        if (key != lastLaunchKey || now - lastLaunch > 3_000L) {
            lastLaunch = now
            lastLaunchKey = key
            BlockActivity.open(this, pkg, verdict)
        }
    }

    private fun addOverlay(view: View, verdict: BlockRules.Verdict): Boolean {
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.OPAQUE
        ).apply {
            // Tapa o ecrã todo, também por baixo das barras de cima e de baixo.
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        return try {
            getSystemService(WindowManager::class.java).addView(view, lp)
            Lang.watch(view)
            overlay = view
            overlayVerdict = verdict
            true
        } catch (_: Exception) { goHome(); false }
    }

    @Volatile private var pendingUsed = 0L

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
                    val (title, text) = w.notice()
                    Notify.points(this@BlockService, title, text)
                }
            } catch (e: Exception) {
                // Health Connect ocupado: tenta outra vez daqui a 3 min, não a 15.
                if (HealthSync.busy(e)) lastHealth = System.currentTimeMillis() - 12 * 60_000L
            }
            try { healthNag() } catch (_: Exception) {}
        }
    }

    /**
     * A ligação ao relógio está parada há mais de 12 h: avisa uma vez por dia (de 18 a 22 dez esteve parada e a app
     * não disse nada).
     */
    private fun healthNag() {
        val p = Prefs(this)
        val err = p.healthError ?: return
        val now = System.currentTimeMillis()
        val since = maxOf(p.lastHealthSync, p.healthSince)
        if (p.healthSince == 0L || now - since < 12 * 3_600_000L) return
        val today = java.time.LocalDate.now().toString()
        if (p.healthNagDay == today || LocalTime.now().hour !in 9..21) return
        p.healthNagDay = today
        Warnings.notify(this, "⌚ Os treinos do relógio não estão a chegar", "Motivo: $err. O que falta conta assim que voltar (até 7 dias).")
    }

    private var lastNightWarning = ""

    /** Às 21:00, 21:30, 21:50, 21:55 e 21:59 avisa que as apps vão fechar às 22:00. */
    private fun checkNightWarning(t: LocalTime, prefs: Prefs) {
        val m = Warnings.nightWarning(t.hour, t.minute) ?: return
        val key = "${java.time.LocalDate.now()}-$m"
        // (nas férias as apps também abrem à noite: o aviso mentia)
        if (key == lastNightWarning || prefs.paused || prefs.vacationToday) return
        lastNightWarning = key
        val n = prefs.effectiveBlocked().size
        if (n == 0) return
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
        if (duoDoneDay == today && duoDoneFor >= p.duolingoGoal) return true.also { duoDone = true }
        if (now - duoCheckedAt > 20_000L) {
            duoCheckedAt = now
            duoDone = Duolingo.done(this)
            if (duoDone) { duoDoneDay = today; duoDoneFor = p.duolingoGoal }
        }
        return duoDone
    }

    private fun goHome() = BlockScreen.goHome(this)

    private fun showPill(text: String) {
        pill?.let { if (it.text != text) it.text = text; return }
        val v = android.widget.TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(android.graphics.Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            val h = Ui.dp(context, 10); val vtc = Ui.dp(context, 4)
            setPadding(h, vtc, h, vtc)
            background = Ui.round(0x99000000.toInt(), Ui.dp(context, 12).toFloat())
            alpha = 0.85f
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = android.view.Gravity.TOP or android.view.Gravity.END
            alpha = 0.8f // até 0,8 o Android deixa os toques passar para a app por baixo
            x = Ui.dp(this@BlockService, 12)
            y = Ui.dp(this@BlockService, 44)
        }
        try { getSystemService(WindowManager::class.java).addView(v, lp); pill = v } catch (_: Exception) {}
    }

    private fun hidePill() {
        pill?.let { try { getSystemService(WindowManager::class.java).removeView(it) } catch (_: Exception) {} }
        pill = null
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
        if (instance === this) instance = null
        flushUsed()
        mainHandler.removeCallbacks(loop)
        scope.cancel()
        hideOverlay()
        hidePill()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "estado_v2"
        const val NOTIF_ID = 2

        @Volatile private var instance: BlockService? = null
        /** Férias à noite: já disse "abrir e gastar minutos" nesta app (vale 30 min sem usar). */
        val holidayOk = java.util.concurrent.ConcurrentHashMap<String, Long>()
        private const val HOLIDAY_GRACE_MS = 30 * 60_000L
        /** O vigia está a correr (para o "Está tudo a funcionar?"). */
        val isRunning get() = instance != null
        /** Última volta do ciclo do vigia. */
        @Volatile var lastLoop = 0L
        /** A app que está à frente agora (para o bloqueio de sites saber se é um navegador). */
        @Volatile var currentForeground: String? = null
        @Volatile private var suppressUntil = 0L

        /** Apps em que já passaste a pausa consciente (e quando as usaste pela última vez). */
        val mindfulOk = java.util.concurrent.ConcurrentHashMap<String, Long>()
        /** Quando começou a pausa consciente de cada app (a contagem não recomeça ao trocar de ecrã). */
        val pauseStart = java.util.concurrent.ConcurrentHashMap<String, Long>()

        /** Não tapa nada durante [ms] (a caminho do treino, do Duolingo, das definições…). */
        fun suppress(ms: Long) { suppressUntil = System.currentTimeMillis() + ms }

        /** A camada rápida está à vista. */
        fun coverUp() = instance?.overlay != null

        /** O ecrã de bloqueio já se desenhou: a camada rápida pode sair. */
        fun coverReady() {
            val s = instance ?: return
            s.mainHandler.post { s.hideOverlay() }
        }

        /** Tempo gasto hoje nas apps bloqueadas (inclui o que ainda não foi guardado). */
        /** A notificação permanente foi tirada à mão: volta a pô-la. */
        fun repost(ctx: Context) {
            val s = instance
            if (s != null) s.refreshStatus(force = true) else start(ctx)
        }

        fun clock(ms: Long): String = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
            .toLocalTime().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))

        /** A missão mais antiga por fazer que já devia tapar o ecrã (ou null). */
        fun overdueNow(p: Prefs): Occ? {
            val delay = p.coverDelay
            if (delay < 0 || p.paused || p.focusActive || p.badToday || p.vacationToday) return null
            val dt = java.time.LocalDateTime.now()
            val today = dt.toLocalDate()
            val nowMin = dt.hour * 60 + dt.minute
            val bed = Night.bedMinute(p)
            if (!Overdue.allowedNow(nowMin, bed, p.morningSent == today.toString())) return null
            val ms = System.currentTimeMillis()
            return p.occurrencesOn(today).filter { o ->
                // "Só em casa": fora de casa espera; conta a partir da hora a que chegaste.
                val start = HomePresence.startMinute(p, o, today) ?: return@filter false
                Overdue.due(start, nowMin, bed, delay) && !p.isDone(o, today) &&
                    !(p.doKey == o.key && p.doUntil > ms) // a fazer com o temporizador
            }.minByOrNull { it.minute }
        }

        /** Esquece a missão guardada (ex.: acabou de ser marcada como feita). */
        fun refreshOverdue() { instance?.overdueAt = 0L }

        fun usedToday(ctx: Context): Long =
            (Prefs(ctx).dayLog("used")[java.time.LocalDate.now()] ?: 0L) + (instance?.pendingUsed ?: 0L)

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
