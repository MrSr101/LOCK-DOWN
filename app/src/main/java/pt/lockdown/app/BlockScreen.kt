package pt.lockdown.app

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import android.widget.Toast

/**
 * O ecrã que aparece quando uma app está fechada. Usa as cores do próprio telemóvel
 * (as do papel de parede, claro ou escuro como o sistema), sem emojis, para parecer
 * parte do Android e não uma janela à parte.
 */
object BlockScreen {

    /** Quem mostra o ecrã: a camada rápida por cima de tudo ou o ecrã a sério (Activity). */
    interface Host {
        /** Tira o ecrã. */
        fun dismiss()
        /** Deixa ver a app outra vez (pausa consciente cumprida). */
        fun reveal(pkg: String)
    }

    /** Cores do sistema (Material You). O S25 FE tira-as do papel de parede. */
    class Palette(ctx: Context) {
        val dark = (Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        private val app = ctx.applicationContext
        private fun c(id: Int) = app.getColor(id)

        val bg = c(if (dark) android.R.color.system_neutral1_900 else android.R.color.system_neutral1_50)
        val surface = c(if (dark) android.R.color.system_neutral1_800 else android.R.color.system_neutral1_10)
        val text = c(if (dark) android.R.color.system_neutral1_50 else android.R.color.system_neutral1_900)
        val muted = c(if (dark) android.R.color.system_neutral2_200 else android.R.color.system_neutral2_700)
        val accent = c(if (dark) android.R.color.system_accent1_200 else android.R.color.system_accent1_600)
        val onAccent = c(if (dark) android.R.color.system_accent1_800 else android.R.color.system_accent1_0)
        val tonal = c(if (dark) android.R.color.system_accent2_700 else android.R.color.system_accent2_100)
        val onTonal = c(if (dark) android.R.color.system_accent2_100 else android.R.color.system_accent2_900)
    }

    /** O que se escreve no ecrã para cada motivo. */
    private class Content(
        val badge: String,
        val title: String,
        val message: String,
        val info: List<Pair<String, String>>,
        val primary: String?,
        val secondary: String,
    )

    fun appName(ctx: Context, pkg: String): String = try {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) { "Esta app" }

    private fun minutes(ms: Long) = "${ms / 60_000L} min"

    private fun content(ctx: Context, p: Prefs, name: String, verdict: BlockRules.Verdict, usedToday: Long) =
        when (verdict) {
            BlockRules.Verdict.NIGHT -> Content(
                "Fechado à noite", "$name está em pausa",
                "Das 22:00 às 11:00 não abre, nem com minutos. Vai descansar.",
                listOf("Abre às" to "11:00"), null, "Fechar")
            BlockRules.Verdict.NEED_DUOLINGO -> Content(
                "Primeiro o Duolingo", "Faz o Duolingo de hoje",
                "Quando acabares, $name abre (se tiveres minutos).",
                listOf("Duolingo hoje" to "${Duolingo.minutesToday(ctx)} de ${p.duolingoGoal} min",
                    "Os teus minutos" to minutes(p.bankMs)),
                "Abrir Duolingo", "Fechar")
            BlockRules.Verdict.FOCUS -> Content(
                "Modo foco", "Estás em modo foco",
                "$name fica fechado até o foco acabar. Volta ao que estavas a fazer.",
                listOf("Falta" to "${((p.focusUntil - System.currentTimeMillis()) / 60_000L) + 1} min",
                    "No fim ganhas" to "+${Focus.points(p.focusMinutes)} pontos"),
                "Voltar ao foco", "Fechar")
            BlockRules.Verdict.CLOCK -> Content(
                "Hora em manual", "Liga a hora automática",
                "Com a data e a hora à mão, $name fica fechado. Liga \"Data e hora automáticas\" e o fuso horário automático.",
                emptyList(), "Abrir data e hora", "Fechar")
            BlockRules.Verdict.MINDFUL -> {
                val today = java.time.LocalDate.now()
                val occ = p.occurrencesOn(today)
                val duoLeft = if (p.duolingoOn) (p.duolingoGoal - Duolingo.minutesToday(ctx)).coerceAtLeast(0) else 0
                val phrase = Mindful.phrases(p.trainedToday, occ.count { !p.isDone(it, today) }, duoLeft).first()
                Content("Pausa consciente", phrase,
                    "Hoje já gastaste ${Summary.duration(usedToday)} nas apps bloqueadas.",
                    listOf("Os teus minutos" to minutes(p.bankMs)),
                    "Desistir", "Abrir $name")
            }
            BlockRules.Verdict.HOLIDAY -> Content(
                "Férias", "$name à noite",
                "Estás de férias, por isso abre. Mas à noite gasta os teus minutos como num dia normal (10 pontos = 1 minuto).",
                listOf("Os teus minutos" to minutes(p.bankMs)),
                "Não abrir", "Abrir e gastar minutos")
            BlockRules.Verdict.WEB -> {
                val dns = WebBlock.privateDnsName(ctx)
                if (WebBlockVpn.running && dns != null) Content("Sites", "Muda o DNS privado",
                    "Com o DNS privado em \"$dns\", os sites das apps bloqueadas não fecham. Põe em Automático: " +
                        "Definições › Ligações › Mais definições de ligação › DNS privado.",
                    emptyList(), "Abrir definições", "Fechar")
                else Content("Sites", "Liga o bloqueio de sites",
                    "Enquanto o bloqueio de sites estiver desligado, o navegador fica fechado. É só um toque.",
                    emptyList(), "Ligar", "Fechar")
            }
            BlockRules.Verdict.BREAK -> {
                val until = p.session.breakUntil
                Content("Pausa obrigatória", "Pausa de ${p.sessionBreak} min",
                    "Estiveste ${p.sessionLimit} min seguidos nas apps. Levanta-te, bebe água, mexe-te um bocado.",
                    listOf("Volta a abrir às" to BlockService.clock(until),
                        "Falta" to "${((until - System.currentTimeMillis()) / 60_000L + 1).coerceAtLeast(1)} min",
                        "Os teus minutos" to minutes(p.bankMs)),
                    "Ver as missões", "Fechar")
            }
            BlockRules.Verdict.MISSION -> {
                val o = BlockService.overdueNow(p)
                val today = java.time.LocalDate.now()
                val next = o?.steps?.withIndex()?.firstOrNull { !p.isStepDone(o.key, it.index, today) }?.value
                Content("Missão por fazer", o?.mission?.name ?: "Missão por fazer",
                    if (o != null) "Era às ${o.time}. O telemóvel fica assim até a fazeres." else "Já está feita.",
                    listOfNotNull(next?.let { "Próximo passo" to it },
                        "Ao acabar ganhas" to "+${Tasks.MISSION_POINTS} pontos"),
                    "Estou a fazer", "Já fiz (mantém carregado)")
            }
            else -> Content(
                "Sem minutos", "Sem minutos para $name",
                "Treina para ganhar minutos. 10 pontos dão 1 minuto.",
                listOf("Os teus minutos" to minutes(p.bankMs), "Pontos hoje" to "${p.pointsToday}"),
                "Treinar agora", "Fechar")
        }

    /** Constrói o ecrã. [animate]: o texto entra suavemente (o fundo tapa logo a app). */
    fun view(ctx: Context, pkg: String, verdict: BlockRules.Verdict, host: Host, animate: Boolean = true): View {
        val pal = Palette(ctx)
        val p = Prefs(ctx)
        val name = appName(ctx, pkg)
        val c = content(ctx, p, name, verdict, BlockService.usedToday(ctx))
        val dp = { v: Int -> Ui.dp(ctx, v) }

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
        }
        Ui.applyInsets(root, dp(24))

        // Marca discreta no topo, como o nome de um ecrã do sistema.
        root.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_lock)
                imageTintList = ColorStateList.valueOf(pal.muted)
            }, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(8) })
            addView(text(ctx, "LOCK Down · ${c.badge}", 14f, pal.muted))
        })

        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        root.addView(Space(ctx), LinearLayout.LayoutParams(1, 0, 1f))
        root.addView(body)
        root.addView(Space(ctx), LinearLayout.LayoutParams(1, 0, 1f))

        // Ícone da app a cinzento, como o Bem-estar digital faz com as apps em pausa.
        // Missão em atraso: o ícone das missões (pode estar a tapar o ecrã inicial, não uma app).
        body.addView(ImageView(ctx).apply {
            if (verdict == BlockRules.Verdict.MISSION) {
                setImageResource(R.drawable.ic_task_alt); imageTintList = ColorStateList.valueOf(pal.accent)
            } else {
                try { setImageDrawable(ctx.packageManager.getApplicationIcon(pkg).mutate()) } catch (_: Exception) {
                    setImageResource(R.drawable.ic_lock); imageTintList = ColorStateList.valueOf(pal.muted)
                }
                colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
                imageAlpha = 170
            }
        }, LinearLayout.LayoutParams(dp(84), dp(84)).apply { bottomMargin = dp(24) })
        body.addView(text(ctx, c.title, 28f, pal.text, medium = true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        body.addView(text(ctx, c.message, 16f, pal.muted).apply {
            gravity = Gravity.CENTER; setLineSpacing(0f, 1.15f)
        }, LinearLayout.LayoutParams(-1, -2))

        if (c.info.isNotEmpty()) body.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(pal.surface); cornerRadius = dp(26).toFloat() }
            setPadding(dp(20), dp(8), dp(20), dp(8))
            for ((label, value) in c.info) addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
                addView(text(ctx, label, 16f, pal.muted), LinearLayout.LayoutParams(0, -2, 1f))
                addView(text(ctx, value, 16f, pal.text, medium = true))
            })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(28) })

        // Botões em baixo, onde o polegar chega.
        val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(buttons)
        if (c.primary != null) buttons.addView(pill(ctx, c.primary, pal.accent, pal.onAccent) {
            primary(ctx, p, pkg, verdict, host)
        }, LinearLayout.LayoutParams(-1, dp(56)).apply { bottomMargin = dp(10) })
        val second = pill(ctx, c.secondary, pal.tonal, pal.onTonal) {
            if (verdict == BlockRules.Verdict.MINDFUL) {
                BlockService.mindfulOk[pkg] = System.currentTimeMillis()
                BlockService.pauseStart.remove(pkg)
                host.reveal(pkg)
            } else if (verdict == BlockRules.Verdict.HOLIDAY) {
                BlockService.holidayOk[pkg] = System.currentTimeMillis()
                BlockService.mindfulOk[pkg] = System.currentTimeMillis()
                host.reveal(pkg)
            } else {
                goHome(ctx); host.dismiss()
            }
        }
        buttons.addView(second, LinearLayout.LayoutParams(-1, dp(56)))
        // Missão: "Já fiz" só conta carregando 1,5 s (um toque por engano não a dá como feita).
        if (verdict == BlockRules.Verdict.MISSION) holdToConfirm(second, c.secondary) { finishMission(ctx, host) }
        buttons.addView(text(ctx, "Emergência", 14f, pal.muted).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(4))
            setOnClickListener {
                BlockService.suppress(1_500L)
                ctx.startActivity(Intent(ctx, EmergencyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                host.dismiss()
            }
        }, LinearLayout.LayoutParams(-1, -2))

        // Pausa consciente: o botão de abrir só acorda passados 10 s (contados desde que apareceu).
        if (verdict == BlockRules.Verdict.MINDFUL) {
            val start = BlockService.pauseStart.getOrPut(pkg) { System.currentTimeMillis() }
            val label = c.secondary
            val btn = second
            val tick = object : Runnable {
                override fun run() {
                    val left = Mindful.SECONDS - ((System.currentTimeMillis() - start) / 1000L).toInt()
                    if (left > 0) {
                        btn.text = "$label ($left)"; btn.isEnabled = false; btn.alpha = 0.45f
                        btn.postDelayed(this, 250)
                    } else {
                        btn.text = "$label mesmo assim"; btn.isEnabled = true; btn.alpha = 1f
                    }
                }
            }
            tick.run()
        }

        if (animate) {
            for (v in listOf(body, buttons)) {
                v.alpha = 0f; v.translationY = dp(16).toFloat()
                v.animate().alpha(1f).translationY(0f).setDuration(220).start()
            }
        }
        return root
    }

    private fun primary(ctx: Context, p: Prefs, pkg: String, verdict: BlockRules.Verdict, host: Host) {
        // Um instante sem tapar nada, enquanto o próximo ecrã abre (curto, para não dar para fugir).
        if (verdict != BlockRules.Verdict.MINDFUL) BlockService.suppress(1_500L)
        when (verdict) {
            BlockRules.Verdict.MINDFUL -> {
                p.resisted = p.resisted + 1
                BlockService.pauseStart.remove(pkg)
                goHome(ctx)
                Lang.toast(ctx, "Boa! Já resististe ${p.resisted} vezes.", Toast.LENGTH_SHORT).show()
            }
            BlockRules.Verdict.NEED_DUOLINGO -> Duolingo.open(ctx)
            BlockRules.Verdict.HOLIDAY -> goHome(ctx)
            BlockRules.Verdict.WEB -> try {
                if (WebBlockVpn.running) ctx.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                else ctx.startActivity(Intent(ctx, WebBlockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {}
            BlockRules.Verdict.BREAK -> ctx.startActivity(Intent(ctx, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_MISSOES).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            BlockRules.Verdict.MISSION -> {
                val o = BlockService.overdueNow(p)
                if (o != null) ctx.startActivity(DoActivity.intent(ctx, o.mission.name, o.key, java.time.LocalDate.now()))
            }
            BlockRules.Verdict.FOCUS -> ctx.startActivity(Intent(ctx, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_BLOQUEAR).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            BlockRules.Verdict.CLOCK -> try {
                ctx.startActivity(Intent(Settings.ACTION_DATE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {}
            else -> ctx.startActivity(Intent(ctx, WorkoutActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        host.dismiss()
    }

    private fun holdToConfirm(btn: TextView, label: String, done: () -> Unit) {
        var pending: Runnable? = null
        btn.setOnClickListener(null)
        btn.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    btn.text = "Continua a carregar…"
                    v.isPressed = true
                    pending = Runnable { pending = null; done() }.also { v.postDelayed(it, Overdue.HOLD_MS) }
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    pending?.let { v.removeCallbacks(it) }
                    pending = null
                    btn.text = label
                    v.isPressed = false
                    if (ev.actionMasked == android.view.MotionEvent.ACTION_UP) v.performClick()
                }
            }
            true
        }
    }

    /** "Já fiz": marca a missão (com os pontos) e tira o ecrã. */
    private fun finishMission(ctx: Context, host: Host) {
        val p = Prefs(ctx)
        val o = BlockService.overdueNow(p)
        if (o != null && Proof.needed(ctx, o.key)) {
            // Missão com prova: abre a câmara; o ecrã sai enquanto tiras a foto.
            Proof.open(ctx, o.key, java.time.LocalDate.now())
            BlockService.suppress(60_000L)
            host.dismiss()
            return
        }
        if (o != null) {
            val today = java.time.LocalDate.now()
            val msg = if (p.doRunning && p.doKey == o.key) DoService.complete(ctx)
                else Tasks.setMissionDone(ctx, o.key, today, true).text()
            Lang.toast(ctx, "Boa! ${o.mission.name} feita. ${msg.orEmpty()}".trim(), Toast.LENGTH_LONG).show()
        }
        BlockService.refreshOverdue()
        BlockService.suppress(1_500L)
        host.dismiss()
    }

    fun goHome(ctx: Context) {
        try {
            ctx.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {}
    }

    private fun text(ctx: Context, s: String, size: Float, color: Int, medium: Boolean = false) = TextView(ctx).apply {
        text = s
        textSize = size
        setTextColor(color)
        typeface = if (medium) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.create("sans-serif", Typeface.NORMAL)
    }

    /** Botão em forma de comprimido, como os da One UI. */
    private fun pill(ctx: Context, label: String, bg: Int, fg: Int, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        textSize = 17f
        setTextColor(fg)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(Ui.dp(ctx, 20), 0, Ui.dp(ctx, 20), 0)
        val shape = GradientDrawable().apply { setColor(bg); cornerRadius = Ui.dp(ctx, 100).toFloat() }
        background = RippleDrawable(ColorStateList.valueOf((fg and 0x00FFFFFF) or 0x33000000), shape, null)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }
}
