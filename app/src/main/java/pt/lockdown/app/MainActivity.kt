package pt.lockdown.app

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Ecrã principal com 4 separadores: Despertar, Bloquear, Treino e Definições. */
class MainActivity : AppCompatActivity() {
    private lateinit var prefs: Prefs
    private lateinit var header: TextView
    private lateinit var container: FrameLayout
    private lateinit var nav: BottomNavigationView
    private val pt get() = Lang.locale()
    private val scope = MainScope()
    private var tab = TAB_TREINO
    private var healthConnected = false
    /** Estado do Health Connect para o "Está tudo a funcionar?" (null = ainda a ver). */
    private var healthInfo: Checkup.HealthInfo? = null
    private var heartConnected: Boolean? = null
    /** Secções que abriste ou fechaste (fechadas por defeito); assim não fecham ao redesenhar. */
    private val sectionOpen = mutableMapOf<String, Boolean>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        tab = savedInstanceState?.getInt("tab") ?: intent.getIntExtra(EXTRA_TAB, TAB_TREINO)
        savedInstanceState?.getStringArray("abertas")?.forEach { sectionOpen[it] = true }
        if (savedInstanceState == null) openSection(intent)

        header = Ui.text(this, "", 28f, bold = true).apply {
            setPadding(Ui.dp(context, 20), Ui.dp(context, 12), Ui.dp(context, 20), Ui.dp(context, 4))
        }
        container = FrameLayout(this)
        nav = BottomNavigationView(this).apply {
            labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
            menu.add(Menu.NONE, TAB_DESPERTAR, 0, "Despertar").setIcon(R.drawable.ic_alarm)
            menu.add(Menu.NONE, TAB_BLOQUEAR, 1, "Bloquear").setIcon(R.drawable.ic_lock)
            menu.add(Menu.NONE, TAB_MISSOES, 2, "Missões").setIcon(R.drawable.ic_task_alt)
            menu.add(Menu.NONE, TAB_TREINO, 3, "Treino").setIcon(R.drawable.ic_fitness_center)
            menu.add(Menu.NONE, TAB_DEFINICOES, 4, "Definições").setIcon(R.drawable.ic_settings)
            selectedItemId = tab
            setOnItemSelectedListener { item ->
                if (item.itemId != tab) settingsSection = -1 // Definições abre sempre na lista
                tab = item.itemId; render(); true
            }
        }
        // Em cima: o título do separador (o assistente é o botão redondo em baixo, em todos os separadores).
        val top = Ui.row(this, 0).apply { addView(header, LinearLayout.LayoutParams(0, -2, 1f)) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            addView(top, LinearLayout.LayoutParams(-1, -2))
            addView(container, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(nav, LinearLayout.LayoutParams(-1, -2))
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(bars.left, bars.top, bars.right, 0)
                insets
            }
        }
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!prefs.onboarded && onboardStep > 0) { onboardStep--; render(); return }
                if (tab == TAB_DEFINICOES && settingsSection >= 0) { settingsSection = -1; render(); return }
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        })
        AlarmService.createChannel(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
        }
    }

    /** Uma notificação pode abrir um separador (e sub-separador) certo. */
    private fun openSection(i: Intent) {
        val section = i.getIntExtra(EXTRA_SECTION, -1)
        if (section >= 0 && i.getIntExtra(EXTRA_TAB, 0) == TAB_DESPERTAR) alarmSection = section
        if (section >= 0 && i.getIntExtra(EXTRA_TAB, 0) == TAB_DEFINICOES) settingsSection = section
        if (section >= 0 && i.getIntExtra(EXTRA_TAB, 0) == TAB_TREINO) trainingSection = section
        // O assistente leva-te a uma secção: abre-a, desce até ela e pisca (pedido do David, 18 dez).
        i.getStringExtra(EXTRA_FOCUS)?.let { sectionOpen[it] = true; focusKey = it }
        i.removeExtra(EXTRA_FOCUS)
    }

    /** Secção para onde descer e piscar no próximo desenho (ver [openSection]). */
    private var focusKey: String? = null

    /** Desce até à secção [key] (marcada em [section]) e pisca-a um bocadinho. */
    private fun scrollToFocus(scroll: ScrollView, content: View) {
        val key = focusKey ?: return
        focusKey = null
        scroll.postDelayed({
            val v = content.findViewWithTag<View>("sec:$key") ?: return@postDelayed
            var y = 0
            var cur: View? = v
            while (cur != null && cur !== content) { y += cur.top; cur = cur.parent as? View }
            scroll.smoothScrollTo(0, (y - Ui.dp(this, 12)).coerceAtLeast(0))
            val glow = Ui.round(Ui.ACCENT, Ui.dp(this, 20).toFloat())
            val before = v.foreground
            v.foreground = glow
            android.animation.ValueAnimator.ofInt(110, 0).apply {
                duration = 1800
                startDelay = 250
                addUpdateListener { glow.alpha = it.animatedValue as Int }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) { v.foreground = before }
                })
                start()
            }
        }, 150)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val t = intent.getIntExtra(EXTRA_TAB, 0)
        openSection(intent)
        if (t != 0) { tab = t; nav.selectedItemId = t }
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
        outState.putStringArray("abertas", sectionOpen.filterValues { it }.keys.toTypedArray())
    }

    override fun onPause() {
        super.onPause()
        Lang.unlisten(langListener)
    }

    override fun onResume() {
        super.onResume()
        Lang.listen(langListener)
        // Enquanto o alarme toca, abrir a app leva-te aos desafios (não dá para o desligar aqui).
        if (AlarmService.currentMode != null && AlarmService.currentMode != AlarmService.MODE_TEST) {
            startActivity(Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        BlockService.start(this)
        Scheduler.scheduleWatchdog(this)
        Scheduler.scheduleAlarm(this)
        Gym.register(this)
        prefs.seedDefaultSteps()
        Gamify.checkLevel(this)
        render()
        refreshHealthState()
        val crash = Crash.takeNew(this)
        if (crash != null) showCrash(crash) else if (!celebrateLevel()) celebrateMedals()
        scope.launch { if (Updater.check(this@MainActivity, force = false) is Updater.Result.Installing) toast("A atualizar o LOCK Down…") }
        if (RelayHub.pairing(this) != null) scope.launch {
            val pts = withContext(Dispatchers.IO) { RelayHub.poll(this@MainActivity) }
            if (pts > 0) render()
        }
    }

    private fun toast(s: String) = Lang.toast(this, s, Toast.LENGTH_LONG).show()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private var onboardStep = 0

    /** Redes sociais que sugerimos bloquear na primeira abertura (só as que estão instaladas). */
    private val SUGGESTED = BlockRules.DEFAULT_PACKAGES + setOf("com.google.android.youtube", "com.twitter.android",
        "com.snapchat.android", "com.reddit.frontpage", "com.pinterest")

    /**
     * Primeira abertura guiada (só numa instalação nova): o que é a app, cada permissão e porque é precisa,
     * e que apps bloquear. Quem já usava a app não a vê ([Prefs.keepPersonalDefaults]).
     */
    private fun renderOnboarding() {
        nav.visibility = View.GONE
        container.removeAllViews()
        val page = W.page(this)
        val rows = permissionRows()
        fun perm(label: String, why: String, ok: Boolean, fix: () -> Unit) = page.addView(W.card(this, padV = 12) {
            addView(Ui.row(context, 10).apply {
                addView(W.statusDot(context, ok, label), LinearLayout.LayoutParams(0, -2, 1f))
                if (!ok) addView(MaterialButton(context).apply {
                    text = "Ativar"; isAllCaps = false; setOnClickListener { tryStart(fix) }
                })
            })
            addView(W.body(context, why, muted = true))
        })
        fun row(prefix: String, label: String, why: String) =
            rows.firstOrNull { it.first.startsWith(prefix) }?.let { perm(label, why, it.second, it.third) }
        val last = 4
        page.addView(Ui.text(this, "${onboardStep + 1} de ${last + 1}", 13f, Ui.MUTED))
        when (onboardStep) {
            0 -> {
                header.text = "LOCK Down"
                page.addView(W.big(this, "Olá 👋", size = 32f))
                page.addView(W.body(this, "O LOCK Down ajuda-te a acordar à primeira, a largar as redes sociais e a " +
                    "começar o que tens de fazer.\n\nGanhas tempo de apps com treino, missões e leitura. À noite fica tudo fechado." +
                    "\n\nPara funcionar precisa de algumas permissões. Explico cada uma. O que a app vê fica no telemóvel."))
            }
            1 -> {
                header.text = "Para bloquear apps"
                row("Acesso de utilização", "Ver que app está aberta",
                    "Para saber quando abres uma app bloqueada. Não vê o que fazes dentro dela.")
                row("Sobrepor", "Mostrar por cima de outras apps", "Para tapar a app bloqueada com o ecrã do LOCK Down.")
            }
            2 -> {
                header.text = "Despertador e avisos"
                row("Notificações", "Notificações", "Avisos das missões, do tempo que falta e dos pontos.")
                row("Alarmes exatos", "Alarmes à hora certa", "Para o despertador tocar ao minuto.")
                row("Alarme em ecrã inteiro", "Alarme em ecrã inteiro", "Para o despertador aparecer com o ecrã bloqueado.")
                row("Bateria", "Bateria sem restrições", "Para o Android não adormecer o LOCK Down.")
            }
            3 -> {
                header.text = "Opcional"
                page.addView(W.body(this, "Podes ligar agora ou mais tarde em Definições › Permissões.", muted = true))
                perm("Treinos do relógio", "Pontos pelas calorias dos treinos (Health Connect).", healthConnected) { requestHealth() }
                perm("Localização", "Para o ginásio e para \"sair de casa\" de manhã.", Gym.hasForeground(this)) {
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION_CHECK)
                }
                row("Proteção", "Proteção contra desinstalar", "Sem \"Forçar paragem\" nem desinstalar enquanto não " +
                    "fizeres uma pausa em Emergência (código, pontos ou pedido com 24 h de espera).")
            }
            else -> {
                header.text = "Que apps bloquear?"
                page.addView(W.body(this, "À noite ficam fechadas. De dia abrem com o tempo que ganhas. " +
                    "Mudas depois em Bloquear.", muted = true))
                val found = SUGGESTED.filter { packageManager.getLaunchIntentForPackage(it) != null }
                    .distinctBy { appName(it) }.sortedBy { appName(it) }
                if (found.isEmpty()) page.addView(W.body(this, "Não encontrei redes sociais instaladas. Escolhe em Bloquear."))
                else page.addView(W.card(this) {
                    for (pkg in found) addView(W.switchRow(context, appName(pkg), pkg in prefs.blockedApps) { v ->
                        if (v) prefs.setBlocked(pkg, true) else prefs.blockedApps = prefs.blockedApps - pkg
                    })
                })
            }
        }
        page.addView(Ui.row(this, 10).apply {
            if (onboardStep > 0) addView(W.button(context, "Voltar", outlined = true) { onboardStep--; render() },
                LinearLayout.LayoutParams(0, -2, 1f))
            addView(W.button(context, when (onboardStep) { 0 -> "Começar"; last -> "Pronto"; else -> "Seguinte" }) {
                if (onboardStep < last) { onboardStep++; render(); return@button }
                prefs.onboarded = true
                nav.visibility = View.VISIBLE
                tab = TAB_BLOQUEAR
                nav.selectedItemId = tab
                render()
            }, LinearLayout.LayoutParams(0, -2, 1f))
        })
        container.addView(ScrollView(this).apply { addView(page); isFillViewport = true }, FrameLayout.LayoutParams(-1, -1))
    }

    private fun render() {
        if (!prefs.onboarded) { renderOnboarding(); return }
        // Subiste de nível com o que acabaste de fazer? Festa logo a seguir.
        if (Gamify.checkLevel(this)) container.post { celebrateLevel() }
        val scrollY = (container.getChildAt(0) as? ScrollView)?.scrollY ?: 0
        container.removeAllViews()
        val (title, content) = when (tab) {
            TAB_DESPERTAR -> "Despertar" to alarmTab()
            TAB_BLOQUEAR -> "Bloquear" to blockTab()
            TAB_MISSOES -> "Missões" to missionsTab()
            TAB_DEFINICOES -> "Definições" to settingsTab()
            else -> "LOCK Down" to trainingTab()
        }
        header.text = title
        val scroll = ScrollView(this).apply { addView(content); isFillViewport = true }
        container.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        scroll.post { scroll.scrollTo(0, scrollY) }
        scrollToFocus(scroll, content)
        val fab: Pair<String, () -> Unit>? = when {
            tab == TAB_DESPERTAR && alarmSection == 0 -> "Novo despertador" to { editAlarm(null) }
            tab == TAB_MISSOES -> "Nova missão" to { editMission(null) }
            tab == TAB_TREINO && trainingSection == 1 -> "Nova recompensa" to { editReward(null) }
            else -> null
        }
        // Assistente: botão redondo sempre no mesmo sítio (canto de baixo), só com a chave Gemini guardada.
        val chat = Gemini.ready(this)
        if (chat) container.addView(FloatingActionButton(this).apply {
            setImageResource(R.drawable.ic_chat)
            contentDescription = "Assistente"
            setOnClickListener { startActivity(Intent(context, AssistantActivity::class.java)) }
        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
            val m = Ui.dp(this@MainActivity, 16); setMargins(m, m, m, m)
        })
        if (fab != null) {
            container.addView(ExtendedFloatingActionButton(this).apply {
                text = fab.first
                setIconResource(R.drawable.ic_add)
                setOnClickListener { fab.second() }
            }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                val m = Ui.dp(this@MainActivity, 16)
                // ao lado do botão do assistente, sem o tapar
                setMargins(m, m, if (chat) m + Ui.dp(this@MainActivity, 68) else m, m)
            })
        }
    }

    private fun minutesText(ms: Long): String {
        val m = ms / 60_000L
        return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
    }

    // =====================================================================
    // Treino (separador principal: saldo, sequências e formas de ganhar minutos)
    // =====================================================================

    private var trainingSection = 0 // 0 = pontos, 1 = loja, 2 = progresso

    private fun trainingTab(): View {
        val page = W.page(this)
        page.addView(subTabs(listOf("Pontos", "Loja", "Progresso"), trainingSection) { trainingSection = it },
            LinearLayout.LayoutParams(-1, -2))
        when (trainingSection) {
            0 -> pointsSection(page)
            1 -> shopSection(page)
            else -> progressSection(page)
        }
        return page
    }

    private fun pointsSection(page: LinearLayout) {
        val t = LocalTime.now()
        val night = BlockRules.isBlockedTime(t.hour, t.minute)

        page.addView(W.card(this, highlight = true) {
            addView(W.label(context, "Tempo de apps", HELP_BANK))
            addView(W.big(context, minutesText(prefs.bankMs), if (prefs.bankMs > 0) Ui.OK else Ui.TEXT))
            when {
                prefs.incognito -> addView(W.body(context, "Modo anónimo: os pontos não contam.", muted = true))
                prefs.paused -> addView(W.body(context, "Pausa de emergência ativa.", muted = true))
                prefs.vacationToday -> addView(W.body(context, "De férias: os pontos não contam.", muted = true))
                night -> addView(W.body(context, "Agora é noite: as apps bloqueadas só abrem depois das 11:00.", muted = true))
            }
            addView(Ui.row(context, 4).apply {
                addView(W.stat(context, "${prefs.pointsToday}", "pontos hoje"))
                addView(W.stat(context, "${prefs.workoutsToday}", "treinos hoje"))
                addView(W.stat(context, "${prefs.totalPoints}", "pontos no total"))
            })
        })

        page.addView(streaksCard())

        if (prefs.duolingoOn) page.addView(W.card(this) {
            val mins = Duolingo.minutesToday(context)
            val need = prefs.duolingoGoal
            val ok = mins >= need
            addView(W.title(context, "🦉 Duolingo", "Todos os dias tens de fazer $need min de Duolingo antes de as " +
                "apps bloqueadas abrirem, mesmo que tenhas minutos. Conta o tempo com o Duolingo aberto.\n\n" +
                "Mudas os minutos em Definições › Treino: conta logo (mínimo ${prefs.DUO_MIN} min). Desligar só no dia seguinte."))
            addView(W.statusDot(context, ok, if (ok) "Feito hoje ($mins min)" else "$mins de $need min hoje"))
            addView(bar("duo", mins, need, colors = intArrayOf(0xFF3E8E1F.toInt(), 0xFF8EE04A.toInt())))
            if (!ok) {
                if (Duolingo.isInstalled(context)) addView(W.button(context, "Abrir Duolingo") { Duolingo.open(context) })
                else addView(W.body(context, "O Duolingo não está instalado."))
            }
        })

        // Apps boas: minutos de hoje (os pontos entram de 5 em 5 min; aqui também, ao abrir).
        if (prefs.goodApps.isNotEmpty()) page.addView(W.card(this) {
            try { GoodApps.credit(context) } catch (_: Exception) {}
            val mins = GoodApps.creditedToday(prefs)
            val max = GoodApps.MAX_MIN_PER_DAY
            addView(W.title(context, "📚 Apps boas", HELP_GOOD))
            addView(W.statusDot(context, mins >= max, "$mins de $max min hoje · +${mins * GoodApps.POINTS_PER_MIN} pontos"))
            addView(bar("boas", mins, max))
        })

        // Leitura: páginas + resumo verificado
        page.addView(W.card(this) {
            val books = BookStore(context).books
            addView(W.title(context, "📖 Leitura", "Lê e ganha ${Reading.POINTS_PER_PAGE} pontos por página (até " +
                "${Reading.MAX_PAGES_DAY} páginas por dia).\n\nDepois de leres, dizes até que página chegaste e resumes essa " +
                "parte. O resumo tem de ser a sério: português, com o tamanho certo para as páginas, sem repetições, sem " +
                "copiar a sinopse e a falar do livro. Com a chave Gemini (Definições › Assistente), a IA também confirma, " +
                "sabendo o livro, a edição e as páginas.\n\nPodes ler vários livros ao mesmo tempo."))
            addView(W.body(context, if (books.isEmpty()) "Ainda sem livro." else books.take(3).joinToString("\n") {
                "${it.title} · página ${it.page}" + if (it.pages > 0) " de ${it.pages}" else "" } +
                if (books.size > 3) "\n+${books.size - 3} livros" else "", muted = books.isEmpty()))
            addView(W.button(context, if (books.isEmpty()) "Escolher livro" else "Registar leitura", R.drawable.ic_check) {
                startActivity(Intent(context, ReadingActivity::class.java))
            })
        })

        // Treino caseiro
        val pending = prefs.pendingWorkouts.size
        page.addView(W.card(this) {
            addView(W.title(context, "Treino caseiro", "Faz os exercícios com a Fitbit no pulso. Os pontos são as " +
                "calorias que a Fitbit mediu durante o treino: 1 kcal = 1 ponto e 10 pontos = 1 minuto.\n\n" +
                "Os pontos chegam quando a Fitbit sincronizar com o telemóvel. Mudas os exercícios em Definições › Treino."))
            addView(W.body(context, listOfNotNull(
                if (prefs.boxingMinutes > 0) "${prefs.boxingMinutes} min shadow boxing" else null,
                if (prefs.pushUps > 0) "${prefs.pushUps} flexões" else null,
                if (prefs.sitUps > 0) "${prefs.sitUps} abdominais" else null,
                if (prefs.homeSquats > 0) "${prefs.homeSquats} agachamentos" else null,
            ).joinToString(" · "), muted = true))
            addView(W.button(context, "Começar treino", R.drawable.ic_fitness_center) {
                startActivity(Intent(context, WorkoutActivity::class.java))
            })
            if (pending > 0) {
                addView(W.body(context, "⏳ $pending treino(s) à espera das calorias da Fitbit."))
                if (healthConnected) addView(W.button(context, "Verificar agora", outlined = true) { syncHealth(true) })
            }
        })

        page.addView(gymCard())
    }

    /** Desligar o Duolingo só com um sim: o cartão desaparece do Treino no dia seguinte. */
    private fun confirmDuolingoOff() {
        TDialog(this)
            .setTitle("Desligar o Duolingo?")
            .setMessage("${prefs.DUO_MIN} min é o mínimo. Se desligares, a partir de amanhã o cartão do Duolingo sai do " +
                "separador Treino e as apps bloqueadas deixam de esperar por ele.")
            .setPositiveButton("Desligar amanhã") { _, _ -> prefs.duolingoMinutes = 0; render() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** Definições › Treino: relógio (Health Connect) e apps ligadas, e o sítio do ginásio, cada um numa secção. */
    private fun autoSections(page: LinearLayout) {
        val apps = LinkHub.apps(this).filter { !it.waiting }
        page.addView(section("def:relogio", "Relógio e apps",
            if (healthConnected) "Ligado" else "Desligado", HELP_AUTO) {
            if (!HealthSync.available(context)) {
                addView(W.body(context, "O Health Connect não está disponível neste telemóvel."))
            } else if (healthConnected) {
                val err = prefs.healthError
                addView(W.statusDot(context, err == null, when {
                    err != null -> "Parado: $err."
                    prefs.lastHealthData > 0 -> "Ligado · últimas calorias: " + java.time.Instant.ofEpochMilli(prefs.lastHealthData)
                        .atZone(java.time.ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d/M HH:mm"))
                    else -> "Ligado"
                }))
                if (HealthSync.mindfulnessSupported(context)) {
                    if (mindConnected) addView(W.statusDot(context, true,
                        "Meditação: ${HealthSync.mindToday(prefs)} de ${HealthSync.MIND_MAX_PER_DAY} min hoje"))
                    else addView(W.button(context, "Ligar a meditação (Headspace, Calm)", outlined = true) { requestHealth() })
                }
                if (healthInfo?.background == false) {
                    addView(W.statusDot(context, false, "Ler em segundo plano (sem isto só atualiza com a app aberta)"))
                    addView(W.button(context, "Permitir ler em segundo plano") { requestHealth() })
                }
                if (heartConnected == false) addView(W.button(context, "Autorizar batimentos (provam o esforço)", outlined = true) { requestHealth() })
                addView(W.button(context, "Atualizar agora", outlined = true) { syncHealth(true) })
                addView(W.button(context, "Falta um treino?", outlined = true) { claimWorkout() })
                // O que a Google Health mandou, dia a dia (para ver porque é que um treino não contou).
                addView(W.button(context, "Ver o que chegou (7 dias)", outlined = true) {
                    toast("A ler… pode demorar uns segundos.")
                    scope.launch {
                        val text = try { HealthSync.report(this@MainActivity) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (e: Exception) { "❌ Não consegui ler: ${HealthSync.explain(e)}." }
                        TDialog(this@MainActivity).setTitle("O que chegou · 7 dias").setMessage(text)
                            .setPositiveButton("OK", null)
                            .setNeutralButton("Copiar") { _, _ ->
                                getSystemService(android.content.ClipboardManager::class.java)
                                    .setPrimaryClip(android.content.ClipData.newPlainText("Google Health", text))
                                toast("Copiado.")
                            }.show()
                    }
                })
                // De que app veio cada treino (pedido do David, 18 dez).
                val recent = prefs.recentWorkouts.reversed().take(5).mapNotNull { l ->
                    val f = l.split('|'); if (f.size < 6) return@mapNotNull null
                    val day = runCatching { java.time.Instant.ofEpochMilli(f[0].toLong()).atZone(java.time.ZoneId.systemDefault())
                        .format(DateTimeFormatter.ofPattern("d/M HH:mm")) }.getOrDefault("")
                    val what = when (f[5]) { "medita" -> "🧘 ${f[1]}"; else -> f[1] }
                    val how = if (f[5] == "kcal") "" else " · ${f[4]} min"
                    // Os que não contaram também aparecem, com o porquê.
                    val why = when (f[5]) { "manual" -> " · escrito à mão, o relógio não mediu esforço"; "curto" -> " · menos de ${HealthSync.MIN_MINUTES} min"
                        "ferias" -> " · de férias não conta"
                        "fraco" -> " · pouco esforço para um treino sem tipo"
                        else -> if (f[3] == "0") " · já tinha contado" else "" }
                    "$day · $what" + (if (f[2].isNotBlank()) " · ${f[2]}" else "") + how + " · +${f[3]}" + why
                }
                if (recent.isNotEmpty()) {
                    addView(W.label(context, "Últimos"))
                    addView(W.body(context, recent.joinToString("\n"), muted = true))
                }
            } else {
                addView(W.statusDot(context, false, "Samsung Health / Fitbit"))
                addView(W.button(context, "Ligar") { requestHealth() })
            }
            for (a in apps) {
                val types = a.types.mapNotNull { Links.type(it) }
                addView(W.statusDot(context, a.on, "${a.name}: " + types.joinToString(" · ") {
                    "${it.perHour} pontos/hora"
                }.ifEmpty { "ligada" }).apply {
                    setOnClickListener { openSettings(SETTINGS_LINKS) }
                })
            }
        })
        page.addView(section("def:ginasio", "Sítio do ginásio", when {
            !prefs.hasGym -> "Por guardar"
            !Gym.hasBackground(this) -> "Falta \"sempre\""
            else -> "Guardado"
        }) {
            addView(W.statusDot(context, prefs.hasGym && Gym.hasBackground(context),
                if (prefs.hasGym) "Ginásio guardado" else "Ainda sem ginásio"))
            if (prefs.hasGym && !Gym.hasBackground(context)) {
                addView(W.button(context, "Permitir localização \"sempre\"") {
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_BG_LOCATION)
                })
            }
            addView(W.button(context, if (prefs.hasGym) "Mudar o ginásio para aqui" else "Guardar o ginásio (estou lá agora)",
                outlined = prefs.hasGym) {
                if (!Gym.hasForeground(context)) {
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION)
                } else saveGym()
            })
            if (prefs.hasGym) addView(W.button(context, "Apagar ginásio", R.drawable.ic_delete, outlined = true) {
                TDialog(this@MainActivity)
                    .setTitle("Apagar o ginásio guardado?")
                    .setMessage("A visita em curso não dá pontos. Depois guardas o sítio certo quando lá estiveres.")
                    .setPositiveButton("Apagar") { _, _ -> Gym.clear(this@MainActivity); render() }
                    .setNegativeButton("Cancelar", null)
                    .show()
            })
        })
    }

    // ---------- Ginásio ----------

    /** Treino: só "Estou no ginásio". Ligar confirma a localização; os pontos contam enquanto lá estiveres. */
    private fun gymCard(): View = W.card(this, padV = 12) {
        val active = prefs.gymEnter > 0
        if (!prefs.hasGym) {
            addView(W.title(context, "Ginásio"))
            addView(W.body(context, "Primeiro guarda o sítio do ginásio em Definições › Treino (quando lá estiveres).", muted = true))
            addView(W.button(context, "Abrir Definições › Treino", outlined = true) { openSettings(2) })
            return@card
        }
        addView(W.switchRow(context, "Estou no ginásio", active, help = HELP_GYM) { v ->
            if (v) gymOn() else gymOff()
        })
        if (active) {
            val min = (System.currentTimeMillis() - prefs.gymEnter) / 60_000L
            val pts = Gym.points(min)
            addView(W.body(context, "Confirmei às ${BlockService.clock(prefs.gymEnter)}. Já vais em $min min" +
                if (min < Gym.MIN_MINUTES) " (pontos a partir dos ${Gym.MIN_MINUTES})." else ": +$pts pontos.", muted = true))
        } else if (!Gym.hasBackground(context)) {
            addView(W.body(context, "Para eu ver quando sais, a localização tem de estar em \"Permitir sempre\".", muted = true))
        }
    }

    private fun gymOn() {
        if (!Gym.hasForeground(this)) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION_GYM_ON)
            render(); return
        }
        if (!Gym.hasBackground(this)) {
            toast("Escolhe \"Permitir sempre\" e depois liga outra vez.")
            requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_BG_LOCATION)
            render(); return
        }
        Lang.toast(this, "A confirmar onde estás…", Toast.LENGTH_SHORT).show()
        Gym.turnOn(this) { where, d ->
            val (title, text) = Gym.resultText(where, d)
            TDialog(this).setTitle(title).setMessage(text).setPositiveButton("Ok", null).show()
            render()
        }
    }

    private fun gymOff() {
        val min = (System.currentTimeMillis() - prefs.gymEnter) / 60_000L
        fun stop() = Gym.turnOff(this) { m, pts ->
            toast(if (pts > 0) "Ginásio: $m min · +$pts pontos = +${pts / 10} min. Boa!" else "Ginásio: $m min · sem pontos.")
            render()
        }
        if (min < Gym.MIN_MINUTES) {
            TDialog(this)
                .setTitle("Sair do ginásio?")
                .setMessage("Só passaram $min min. Com menos de ${Gym.MIN_MINUTES} min não ganhas pontos.")
                .setPositiveButton("Sair") { _, _ -> stop() }
                .setNegativeButton("Ainda cá estou") { _, _ -> render() }
                .setOnCancelListener { render() }
                .show()
        } else stop()
    }

    /** Barra de progresso animada (enche desde o valor da última vez). */
    private fun bar(key: String, value: Int, max: Int, height: Int = 10, colors: IntArray? = null, segments: Int = 0): View =
        ProgressBarView(this, key).apply {
            fraction = if (max <= 0) 0f else value.toFloat() / max
            colors?.let { this.colors = it }
            this.segments = if (segments in 2..12) segments else 0
            layoutParams = LinearLayout.LayoutParams(-1, Ui.dp(this@MainActivity, height))
        }

    // ---------- Nível ----------

    private fun levelCard(): View = W.card(this, highlight = true) {
        val lv = Levels.of(prefs.totalPoints)
        val next = Levels.of(prefs.totalPoints + lv.left)
        addView(Ui.row(context, 14).apply {
            addView(LevelBadge(context, lv.level), LinearLayout.LayoutParams(Ui.dp(context, 84), Ui.dp(context, 92)))
            addView(Ui.column(context, 4).apply {
                addView(W.label(context, "Nível ${lv.level}", HELP_LEVEL))
                addView(Ui.text(context, lv.name, 30f, LevelLook.main(lv.level), bold = true))
                addView(Ui.text(context, "${lv.into} de ${lv.needed} pontos", 14f, Ui.MUTED))
            }, LinearLayout.LayoutParams(0, -2, 1f))
        })
        addView(bar("nivel${lv.level}", lv.into, lv.needed, height = 14, colors = LevelLook.colors(lv.level)))
        addView(Ui.row(context, 8).apply {
            addView(W.body(context, "Faltam ${lv.left} para", muted = true))
            addView(LevelBadge(context, next.level), LinearLayout.LayoutParams(Ui.dp(context, 22), Ui.dp(context, 24)))
            addView(Ui.text(context, next.name, 15f, LevelLook.main(next.level), bold = true))
        })
        val cs = prefs.coupons
        if (cs.isNotEmpty()) addView(Ui.text(context, if (cs.size == 1) "Desconto na loja: ${cs[0]}% na próxima troca"
            else "🎟️ Cupões na loja: " + cs.joinToString(" · ") { "$it%" }, 15f, Ui.OK, bold = true))
    }

    private var levelDialogOpen = false


    /** Festa de subir de nível: o emblema novo aparece a rodar e diz o desconto que ganhaste. */
    private fun celebrateLevel(): Boolean {
        if (levelDialogOpen) return true
        val target = prefs.levelReached
        if (prefs.levelCelebrated >= target || target <= 0) return false
        val level = target
        prefs.levelCelebrated = target
        val name = Levels.NAMES[minOf(level - 1, Levels.NAMES.size - 1)]
        val info = prefs.levelReward(level)?.split('|')
        val pct = info?.getOrNull(0)?.toIntOrNull()
        val took = info?.getOrNull(1)?.toDoubleOrNull()
        val expected = info?.getOrNull(2)?.toDoubleOrNull()
        val badge = LevelBadge(this, level)
        val col = Ui.column(this, 10).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(Ui.dp(context, 20), Ui.dp(context, 28), Ui.dp(context, 20), 0)
            addView(badge, LinearLayout.LayoutParams(Ui.dp(context, 170), Ui.dp(context, 180)))
            addView(Ui.text(context, "Nível $level", 16f, Ui.MUTED).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
            addView(Ui.text(context, name, 32f, LevelLook.main(level), bold = true).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(-1, -2))
            if (pct != null) {
                addView(Ui.text(context, "-$pct% na loja", 26f, Ui.OK, bold = true).apply {
                    gravity = Gravity.CENTER; alpha = 0f; translationY = Ui.dp(context, 16).toFloat()
                    animate().alpha(1f).translationY(0f).setStartDelay(800).setDuration(500).start()
                }, LinearLayout.LayoutParams(-1, -2))
                if (took != null && expected != null) addView(Ui.text(context,
                    "Demoraste ${LevelDiscount.daysText(took)} (o esperado era ${LevelDiscount.daysText(expected)}). " +
                        "O desconto fica para a próxima troca.", 14f, Ui.MUTED).apply { gravity = Gravity.CENTER },
                    LinearLayout.LayoutParams(-1, -2))
            }
        }
        badge.scaleX = 0.1f; badge.scaleY = 0.1f; badge.rotation = -180f; badge.alpha = 0f
        badge.animate().scaleX(1f).scaleY(1f).rotation(0f).alpha(1f).setStartDelay(150).setDuration(900)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()
        levelDialogOpen = true
        TDialog(this)
            .setView(col)
            .setPositiveButton("Boa!", null)
            .setOnDismissListener { levelDialogOpen = false; render(); celebrateLevel() || run { celebrateMedals(); true } }
            .show()
        return true
    }

    // ---------- Sequências ----------

    private var streakView = 0 // 0 = treino, 1 = acordar

    private fun streaksCard(): View = W.card(this) {
        addView(W.title(context, "Sequências", "🔥 Treino: dias seguidos com pelo menos um treino que deu pontos.\n\n" +
            "☀️ Acordar à primeira: dias em que desligaste o alarme e passaste a confirmação de que continuavas acordado.\n\n" +
            "Toca num dia da fila de baixo para ver o que fizeste."))
        // escolher qual ver
        addView(MaterialButtonToggleGroup(context).apply {
            isSingleSelection = true; isSelectionRequired = true
            listOf("🔥 Treino", "☀️ Acordar").forEachIndexed { i, s ->
                addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    id = 700 + i; text = s; isAllCaps = false; compact(this)
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            check(700 + streakView)
            addOnButtonCheckedListener { _, id, checked -> if (checked && id - 700 != streakView) { streakView = id - 700; render() } }
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        })
        val training = streakView == 0
        val days = if (training) prefs.workoutDays else prefs.wakeDays
        val cur = if (training) prefs.workoutStreak else prefs.wakeStreak
        val best = if (training) prefs.bestWorkoutStreak else prefs.bestWakeStreak
        val today = java.time.LocalDate.now()
        val doneToday = today in days

        addView(Ui.row(context, 12).apply {
            addView(Ui.text(context, if (training) "🔥" else "☀️", 44f))
            val col = Ui.column(context, 0)
            col.addView(Ui.text(context, "$cur ${if (cur == 1) "dia" else "dias"}", 36f, bold = true))
            col.addView(Ui.text(context, "Recorde: $best", 14f, Ui.MUTED))
            addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        })
        val next = Streaks.nextMilestone(cur)
        addView(bar("streak$training", cur, next, colors = intArrayOf(0xFFE0561B.toInt(), 0xFFFFB347.toInt())))
        addView(W.body(context, when {
            training && doneToday -> "Hoje já está ✅. Faltam ${next - cur} dias para a meta de $next 🏅"
            training && cur > 0 -> "Treina hoje para não perder os $cur dias! Meta: $next"
            training -> "Faz um treino hoje para começar a sequência."
            doneToday -> "Acordaste à primeira hoje ✅. Faltam ${next - cur} para a meta de $next 🏅"
            cur > 0 -> "Amanhã, levanta-te à primeira para chegar a ${cur + 1}."
            else -> "Desliga o alarme e passa a confirmação para começar."
        }, muted = true))

        // últimos 14 dias
        val strip = Ui.row(context, 4)
        for (i in 13 downTo 0) {
            val d = today.minusDays(i.toLong())
            val on = d in days
            strip.addView(Ui.column(context, 2).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                addView(View(context).apply {
                    background = Ui.round(if (on) (if (training) Ui.ACCENT else Ui.OK) else Ui.CARD2, Ui.dp(context, 10).toFloat())
                    if (d == today) foreground = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = Ui.dp(context, 10).toFloat(); setStroke(Ui.dp(context, 2), Ui.TEXT)
                    }
                }, LinearLayout.LayoutParams(-1, Ui.dp(context, 22)))
                addView(Ui.text(context, d.dayOfWeek.getDisplayName(TextStyle.NARROW, pt), 11f, Ui.MUTED)
                    .apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
                setOnClickListener {
                    Lang.toast(context, d.format(DateTimeFormatter.ofPattern("d MMM", pt)) +
                        if (on) (if (training) ": treinaste 💪" else ": acordaste à primeira ☀️") else ": nada", Toast.LENGTH_SHORT).show()
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        addView(strip, LinearLayout.LayoutParams(-1, -2))
    }

    private fun refreshHealthState() {
        if (!HealthSync.available(this)) { healthInfo = Checkup.HealthInfo(false, false, false); return }
        scope.launch {
            val ok = try { HealthSync.hasPermissions(this@MainActivity) } catch (_: Exception) { false }
            val bg = try {
                HealthSync.BACKGROUND in HealthConnectClient.getOrCreate(this@MainActivity).permissionController.getGrantedPermissions()
            } catch (_: Exception) { false }
            val info = Checkup.HealthInfo(true, ok, bg)
            if (info != healthInfo) { healthInfo = info; if (tab == TAB_DEFINICOES) render() }
            val sleepOk = try { HealthSync.hasSleep(this@MainActivity) } catch (_: Exception) { false }
            val heartOk = try { HealthSync.hasHeart(this@MainActivity) } catch (_: Exception) { false }
            if (heartOk != heartConnected) { heartConnected = heartOk; if (tab == TAB_DEFINICOES) render() }
            if (sleepOk != sleepConnected) { sleepConnected = sleepOk; render() }
            val mindOk = try { HealthSync.hasMindfulness(this@MainActivity) } catch (_: Exception) { false }
            if (mindOk != mindConnected) { mindConnected = mindOk; render() }
            if (ok && prefs.healthSince == 0L) prefs.healthSince = System.currentTimeMillis()
            if (ok != healthConnected) { healthConnected = ok; render() }
            if (ok) syncHealth(showResult = false)
        }
    }

    private fun requestHealth() {
        val contract = PermissionController.createRequestPermissionResultContract()
        tryStart {
            startActivityForResult(contract.createIntent(this,
                HealthSync.requested(this)), REQ_HEALTH)
        }
    }

    private fun syncHealth(showResult: Boolean) {
        scope.launch {
            val list = try { HealthSync.sync(this@MainActivity) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { emptyList() }
            val err = prefs.healthError
            if (showResult || list.isNotEmpty()) {
                val pts = list.sumOf { it.points }
                Lang.toast(this@MainActivity, when {
                    list.isNotEmpty() -> "+$pts pontos = +${pts / 10} min 💪"
                    prefs.pointsFrozen -> "Agora não conta: ${Prefs.FROZEN}."
                    err != null -> "Não consegui ler: $err."
                    else -> "Sem treinos novos"
                }, Toast.LENGTH_LONG).show()
            }
            if (list.isNotEmpty() || showResult) render()
        }
    }

    /** "Falta um treino?": diz quando foi; conta o que o relógio mediu nesse período. */
    private fun claimWorkout() {
        val today = java.time.LocalDate.now()
        var day = today
        var at = java.time.LocalTime.now().minusHours(1).withMinute(0).withSecond(0).withNano(0)
        var minutes = 60
        val view = Ui.column(this, 14).apply {
            val pad = Ui.dp(context, 24); setPadding(pad, Ui.dp(context, 8), pad, 0)
        }
        view.addView(W.body(this, "Diz quando foi. Conta o que o relógio mediu nesse período e ainda não deu pontos. Caminhadas não contam.", muted = true))
        view.addView(ChipGroup(this).apply {
            isSingleSelection = true; isSelectionRequired = true
            for (k in 0 until HealthSync.LOOKBACK_DAYS) {
                val d = today.minusDays(k)
                addView(Chip(context).apply {
                    text = when (k) { 0L -> "Hoje"; 1L -> "Ontem"; else -> d.format(DateTimeFormatter.ofPattern("EEE d/M", pt)) }
                    isCheckable = true; isChecked = k == 0L
                    setOnClickListener { day = d }
                })
            }
        })
        view.addView(Ui.text(this, "Começou às %02d:%02d".format(at.hour, at.minute), 22f, bold = true).apply {
            setOnClickListener {
                val picker = MaterialTimePicker.Builder().setTimeFormat(TimeFormat.CLOCK_24H).setHour(at.hour).setMinute(at.minute)
                    .setTitleText("A que horas começou?").build()
                picker.addOnPositiveButtonClickListener {
                    at = java.time.LocalTime.of(picker.hour, picker.minute)
                    text = "Começou às %02d:%02d".format(at.hour, at.minute)
                }
                picker.show(supportFragmentManager, "treino")
            }
        })
        val box = FrameLayout(this)
        fun draw() {
            box.removeAllViews()
            box.addView(W.stepper(this, "Minutos", "$minutes",
                { minutes = (minutes - 15).coerceAtLeast(15); draw() }, { minutes = (minutes + 15).coerceAtMost(240); draw() }))
        }
        draw()
        view.addView(box)
        TDialog(this).setTitle("Falta um treino?").setView(view)
            .setPositiveButton("Ver o que o relógio mediu") { _, _ ->
                toast("A ler… pode demorar uns segundos.")
                val start = day.atTime(at).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                scope.launch {
                    val (pts, text) = try { HealthSync.claim(this@MainActivity, start, minutes) }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) { 0 to "Não consegui ler: ${HealthSync.explain(e)}." }
                    TDialog(this@MainActivity).setTitle(if (pts > 0) "Contou 💪" else "Não contou").setMessage(text)
                        .setPositiveButton("OK", null).show()
                    render()
                }
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun saveGym() {
        Lang.toast(this, "A procurar a tua localização…", Toast.LENGTH_SHORT).show()
        Gym.setHere(this) { ok ->
            Lang.toast(this, if (ok) "Ginásio guardado ✓" else "Não consegui a localização. Liga o GPS e tenta outra vez.",
                Toast.LENGTH_LONG).show()
            if (ok && !Gym.hasBackground(this)) {
                requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_BG_LOCATION)
            }
            render()
        }
    }

    // =====================================================================
    // Despertar
    // =====================================================================

    private var alarmSection = 0 // 0 = despertadores, 1 = desafios, 2 = final do dia

    private fun alarmTab(): View {
        val page = W.page(this)
        page.addView(subTabs(listOf("Despertadores", "Desafios", "Final do dia"), alarmSection) { alarmSection = it },
            LinearLayout.LayoutParams(-1, -2))
        when (alarmSection) {
            0 -> alarmsSection(page)
            1 -> challengesSection(page)
            else -> nightSection(page)
        }
        return page
    }

    /** Pequenos separadores dentro de um separador (Despertar e Definições). */
    /** Botão de um grupo (Fácil/Médio/Difícil…): pouca margem dos lados e uma linha só, para o texto caber. */
    private fun compact(b: MaterialButton) {
        b.setPadding(Ui.dp(this, 4), b.paddingTop, Ui.dp(this, 4), b.paddingBottom)
        b.minWidth = 0; b.minimumWidth = 0
        b.maxLines = 1
        b.ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private fun subTabs(names: List<String>, selected: Int, onSelect: (Int) -> Unit) =
        com.google.android.material.tabs.TabLayout(this).apply {
            tabMode = if (names.size > 3) com.google.android.material.tabs.TabLayout.MODE_SCROLLABLE
            else com.google.android.material.tabs.TabLayout.MODE_FIXED
            setBackgroundColor(Ui.BG)
            for (t in names) addTab(newTab().setText(t))
            // Menos margem em cada separador: "Despertadores" cabia partido em duas linhas.
            for (i in 0 until tabCount) getTabAt(i)?.view?.setPadding(Ui.dp(context, 2), 0, Ui.dp(context, 2), 0)
            getTabAt(selected)?.select()
            addOnTabSelectedListener(object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab) {
                    if (tab.position != selected) { onSelect(tab.position); render() }
                }
                override fun onTabUnselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}
                override fun onTabReselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}
            })
        }

    private fun alarmsSection(page: LinearLayout) {
        val next = Scheduler.nextOverall(this)
        page.addView(W.card(this, highlight = true) {
            addView(W.label(context, "Próximo alarme"))
            if (next == null) {
                addView(W.big(context, "—"))
                addView(W.body(context, "Nenhum despertador ligado.", muted = true))
            } else {
                val (_, at) = next
                addView(W.big(context, at.format(DateTimeFormatter.ofPattern("HH:mm"))))
                addView(W.body(context, "${dayName(at)} · daqui a ${untilText(at)}", muted = true))
            }
        })
        page.addView(noteCard())
        for (a in prefs.alarms) page.addView(alarmCard(a))
        page.addView(W.button(this, "Testar o alarme agora", R.drawable.ic_alarm, outlined = true) {
            AlarmService.start(this, AlarmService.MODE_TEST)
        })
        page.addView(morningCard())
    }

    /** Amanhã: as 3 coisas mais importantes e a frase para o alarme (escreve-se à noite). */
    private fun noteCard(): View = W.card(this) {
        val now = java.time.LocalDateTime.now()
        val target = Plan3.target(now.toLocalDate(), now.hour)
        addView(W.title(context, "Amanhã", "À noite (às 22:00 a app lembra-te) escolhes as 3 coisas mais importantes de " +
            "amanhã e, se quiseres, uma frase para ti. Aparecem quando o alarme tocar.\n\n" +
            "Cada uma das 3, feita, dá +${Plan3.POINTS} pontos. O que ficar por fazer passa para o dia seguinte."))
        val plan = if (prefs.plan3Day == target.toString()) prefs.plan3 else emptyList()
        addView(W.body(context, if (plan.isEmpty()) "Ainda por planear." else plan.mapIndexed { k, t -> "${k + 1}. $t" }
            .joinToString("\n"), muted = plan.isEmpty()))
        if (prefs.tomorrowNote.isNotBlank()) addView(W.body(context, "“${prefs.tomorrowNote}”", muted = true))
        addView(W.button(context, if (plan.isEmpty()) "Planear amanhã" else "Mudar", outlined = true) {
            startActivity(Intent(context, NightPlanActivity::class.java))
        })
    }

    /** Luz ao acordar, pontos perdidos por demorar e primeiro passo. */
    private fun morningCard(): View = section("manha", "Definições matinais",
        listOfNotNull("Luz".takeIf { prefs.sunriseOn }, "Pontos".takeIf { prefs.penaltyOn },
            "1.º passo".takeIf { prefs.firstStepOn }).joinToString(" · ").ifEmpty { "Desligadas" },
        "Luz ao acordar, pontos perdidos se demorares a acordar e o primeiro passo depois do alarme.") {
        addView(W.switchRow(context, "Luz ao acordar", prefs.sunriseOn, help = "${Morning.SUNRISE_MIN} minutos antes do " +
            "alarme o ecrã acende quase apagado e vai clareando, como um nascer do sol.\n\nSó acontece com o ecrã " +
            "desligado. \"Desligar a luz\" apaga-a (o alarme toca na mesma).") {
            prefs.sunriseOn = it; Scheduler.scheduleAlarm(context); render()
        })
        addView(W.switchRow(context, "Perder pontos se demorar", prefs.penaltyOn, help = "Cada minuto a mais até " +
            "desligares o alarme (com os desafios feitos) custa ${Morning.PENALTY_PER_MIN} pontos = 1 min de apps.\n\n" +
            "Os minutos de folga não contam: é o tempo de fazer os desafios.") {
            prefs.penaltyOn = it; render()
        })
        if (prefs.penaltyOn) addView(W.stepper(context, "Minutos de folga", "${prefs.penaltyGrace}",
            { prefs.penaltyGrace -= 1; render() }, { prefs.penaltyGrace += 1; render() }))
        addView(W.switchRow(context, "Primeiro passo", prefs.firstStepOn, help = "Até ${Morning.FIRST_STEP_MIN} minutos " +
            "depois de desligares o alarme: sair de casa dá +${Morning.LEAVE_HOME_PTS} pontos e abrir o Duolingo dá " +
            "+${Morning.DUOLINGO_PTS}. Cada um conta uma vez por dia.\n\nPara a saída de casa contar, guarda a casa " +
            "(precisa da localização \"sempre\", como o ginásio).") {
            prefs.firstStepOn = it; render()
        })
        if (prefs.firstStepOn) {
            addView(W.statusDot(context, prefs.hasHome && Gym.hasBackground(context),
                if (prefs.hasHome) "Casa guardada" else "Casa por guardar"))
            if (prefs.hasHome && !Gym.hasBackground(context)) addView(W.button(context, "Permitir localização \"sempre\"") {
                requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_BG_LOCATION)
            })
            addView(W.button(context, if (prefs.hasHome) "Estou em casa: mudar para aqui" else "Estou em casa agora",
                outlined = prefs.hasHome) {
                if (!Gym.hasForeground(context)) {
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION_HOME)
                } else saveHome()
            })
        }
    }

    /** Missão "só em casa" guardada: liga o aviso de entrar/sair e pede a localização "sempre" se faltar. */
    private fun homeMissionSaved(home: Boolean) {
        HomePresence.register(this)
        if (!home) return
        if (!prefs.hasHome) Lang.toast(this, "Guarda a casa em Despertar › Definições matinais para isto funcionar.", Toast.LENGTH_LONG).show()
        else if (!Gym.hasBackground(this)) requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_BG_LOCATION)
    }

    private fun saveHome() {
        Lang.toast(this, "A procurar a tua localização…", Toast.LENGTH_SHORT).show()
        FirstStep.setHome(this) { ok ->
            Lang.toast(this, if (ok) "Casa guardada ✓" else "Não consegui a localização. Liga o GPS e tenta outra vez.",
                Toast.LENGTH_LONG).show()
            if (ok && !Gym.hasBackground(this)) {
                requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_BG_LOCATION)
            }
            if (ok) HomePresence.register(this) // missões "só em casa"
            render()
        }
    }

    private fun challengesSection(page: LinearLayout) {
        page.addView(W.card(this) {
            addView(W.title(context, "Para desligar o alarme", "O alarme só pára depois de fazeres todos os desafios.\n\n" +
                "Para o calar, carrega em \"Silenciar\" (o botão aparece num sítio diferente de cada vez). Fica calado " +
                "enquanto resolves ou fazes agachamentos; se parares 10 segundos, volta a tocar. Abanar o telemóvel não o cala."))
            addView(W.body(context, "Dificuldade").also {
                W.addHelp(it, "Dificuldade", "Fácil: somas, 3 casas de memória, números até 9.\n\n" +
                    "Médio: multiplicações, 5 casas de memória, números até 16.\n\n" +
                    "Difícil: contas maiores, 7 casas de memória, números até 25 e frases com os acentos certos.")
            })
            addView(MaterialButtonToggleGroup(context).apply {
                isSingleSelection = true
                isSelectionRequired = true
                listOf("Fácil", "Médio", "Difícil").forEachIndexed { i, s ->
                    addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                        id = 500 + i; text = s; isAllCaps = false; compact(this)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                }
                check(500 + prefs.difficulty)
                addOnButtonCheckedListener { _, id, checked -> if (checked) prefs.difficulty = id - 500 }
                layoutParams = LinearLayout.LayoutParams(-1, -2)
            })

            addView(W.switchRow(context, "Agachamentos primeiro", prefs.squatsOn, help = "Antes dos outros desafios tens " +
                "de fazer agachamentos com o telemóvel na mão. O acelerómetro conta-os e não aceita só abanar o telemóvel.\n\n" +
                "Se não contarem bem, baixa a profundidade em Definições › Treino.") {
                prefs.squatsOn = it; render()
            })
            if (prefs.squatsOn) {
                addView(W.stepper(context, "Quantos", "${prefs.squatReps}", { prefs.squatReps -= 1; render() },
                    { prefs.squatReps += 1; render() }))
            }
            addView(W.stepper(context, "Outros desafios", "${prefs.challengeCount}",
                { prefs.challengeCount -= 1; render() }, { prefs.challengeCount += 1; render() },
                help = "Quantos desafios no ecrã aparecem depois dos agachamentos. Cada um é escolhido ao calhas " +
                    "entre os tipos marcados em baixo."))
            addView(ChipGroup(context).apply {
                val names = mapOf(Prefs.CONTAS to "Contas", Prefs.MEMORIA to "Memória", Prefs.FRASE to "Frase",
                    Prefs.ORDEM to "Números por ordem")
                for ((k, label) in names) addView(Chip(context).apply {
                    text = label; isCheckable = true; isChecked = k in prefs.types
                    setOnCheckedChangeListener { _, v -> prefs.types = if (v) prefs.types + k else prefs.types - k }
                })
            })
            val nObj = PhotoStore(context).objects.size
            addView(W.switchRow(context, "Foto de um objeto fora do quarto", prefs.photoOn, help = HELP_PHOTO) { v ->
                prefs.photoOn = v
                if (v && nObj == 0) startActivity(Intent(context, PhotoObjectsActivity::class.java))
                render()
            })
            if (prefs.photoOn) {
                if (!PhotoStore.hasCamera(context)) addView(W.statusDot(context, false, "Falta autorizar a câmara"))
                else if (nObj == 0) addView(W.statusDot(context, false, "Ainda não escolheste objetos"))
                addView(W.button(context, "Objetos autorizados ($nObj)", outlined = true) {
                    startActivity(Intent(context, PhotoObjectsActivity::class.java))
                })
            }
            addView(W.switchRow(context, "Confirmar que continuo acordado", prefs.checkInOn,
                help = "${prefs.checkInMinutes} min depois de desligares o alarme, aparece uma conta rápida. " +
                    "Tens ${AlarmService.CHECKIN_SECONDS} segundos para responder. Se não respondes, o alarme volta a " +
                    "tocar e esse dia não conta para a sequência ☀️.") { prefs.checkInOn = it; render() })
            if (prefs.checkInOn) {
                addView(W.stepper(context, "Minutos depois", "${prefs.checkInMinutes}",
                    { prefs.checkInMinutes -= 1; render() }, { prefs.checkInMinutes += 1; render() }))
            }
        })
        page.addView(W.button(this, "Testar agachamentos", outlined = true) {
            startActivity(Intent(this, AlarmActivity::class.java)
                .putExtra(AlarmActivity.EXTRA_SQUAT_TEST, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        })
    }

    // ---------- Final do dia ----------

    private fun nightSection(page: LinearLayout) {
        val bed = "%02d:%02d".format(prefs.bedHour, prefs.bedMinute)
        val night = Plan.nightOf(LocalDateTime.now(), Night.bedMinute(prefs))
        page.addView(W.card(this, highlight = true) {
            addView(W.label(context, "Hora de deitar", HELP_BED))
            addView(W.big(context, bed, if (prefs.bedtimeOn) Ui.TEXT else Ui.MUTED).apply { setOnClickListener { pickBedtime() } })
            addView(W.body(context, when {
                !prefs.bedtimeOn -> "Lembrete desligado."
                night != null && night in prefs.chargedNights -> "🔌 Esta noite já está a carregar. Boa noite!"
                night != null -> "🌙 Já é hora: põe o telemóvel a carregar longe da cama."
                else -> "Às $bed: telemóvel a carregar longe da cama 🔌"
            }, muted = true))
            addView(Ui.row(context, 4).apply {
                addView(W.stat(context, "🌙 ${prefs.nightStreak}", "noites seguidas"))
                addView(W.stat(context, "${prefs.bestNightStreak}", "recorde"))
            })
        })
        page.addView(W.card(this) {
            addView(W.switchRow(context, "Lembrar de pôr a carregar", prefs.bedtimeOn, help = HELP_BED) {
                prefs.bedtimeOn = it; Reminders.scheduleNext(context); render()
            })
            addView(W.button(context, "Mudar hora de deitar", R.drawable.ic_timer, outlined = true) { pickBedtime() })
            addView(W.switchRow(context, "Não incomodar durante a noite", prefs.dndOn, help = HELP_DND) { v ->
                prefs.dndOn = v
                if (v && !Night.hasDndAccess(context)) tryStart { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
                render()
            })
            if (prefs.dndOn && !Night.hasDndAccess(context)) {
                addView(W.statusDot(context, false, "Falta autorizar o Não incomodar"))
                addView(W.button(context, "Permitir") {
                    tryStart { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
                })
            }
        })
        val s = Summary.compute(this)
        page.addView(W.card(this) {
            addView(W.title(context, "Resumo da semana", "De segunda-feira até hoje. Ao domingo, à hora de deitar, " +
                "recebes este resumo numa notificação.\n\n\"Poupaste\" compara com o tempo que passavas nas apps " +
                "bloqueadas nos dias antes de instalares o LOCK Down."))
            addView(W.body(context, "Desde segunda, ${s.start.format(DateTimeFormatter.ofPattern("d MMM", pt))}", muted = true))
            for (line in s.lines()) addView(W.body(context, line))
        })
    }

    private fun pickBedtime() {
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(TimeFormat.CLOCK_24H).setHour(prefs.bedHour).setMinute(prefs.bedMinute)
            .setTitleText("Hora de deitar").build()
        picker.addOnPositiveButtonClickListener {
            prefs.bedHour = picker.hour; prefs.bedMinute = picker.minute
            Reminders.scheduleNext(this); render()
        }
        picker.show(supportFragmentManager, "deitar")
    }

    /** Secção que abre e fecha (fechada é só uma linha). */
    private fun section(key: String, title: String, summary: String?, help: String? = null,
                        openByDefault: Boolean = false, body: LinearLayout.() -> Unit): View =
        W.section(this, title, summary, sectionOpen[key] ?: openByDefault, help, { sectionOpen[key] = it }, body)
            .apply { tag = "sec:$key" } // o assistente encontra-a para te levar lá

    // ---------- Modo foco ----------

    private fun focusCard(): View = section("foco", "Modo foco",
        if (prefs.focusActive) "Até às ${BlockService.clock(prefs.focusUntil)}" else "${prefs.focusMinutes} min",
        HELP_FOCUS, openByDefault = prefs.focusActive) {
        if (prefs.focusActive) {
            addView(android.widget.Chronometer(context).apply {
                isCountDown = true
                base = android.os.SystemClock.elapsedRealtime() + (prefs.focusUntil - System.currentTimeMillis())
                textSize = 48f; setTextColor(Ui.OK); typeface = android.graphics.Typeface.DEFAULT_BOLD
                setOnChronometerTickListener {
                    if (android.os.SystemClock.elapsedRealtime() >= base) { stop(); post { Gamify.finishFocus(context); render() } }
                }
                start()
            })
            addView(W.body(context, "No fim: +${Focus.points(prefs.focusMinutes)} pontos. Só as apps permitidas abrem.",
                muted = true))
            addView(W.button(context, "Desistir (sem pontos)", outlined = true) {
                TDialog(this@MainActivity)
                    .setTitle("Desistir do foco?")
                    .setMessage("Perdes os ${Focus.points(prefs.focusMinutes)} pontos desta sessão.")
                    .setPositiveButton("Desistir") { _, _ -> Gamify.giveUpFocus(this@MainActivity); render() }
                    .setNegativeButton("Continuar a focar", null)
                    .show()
            })
        } else {
            addView(ChipGroup(context).apply {
                isSingleSelection = true
                for (m in Focus.PRESETS) addView(Chip(context).apply {
                    text = "$m min"; isCheckable = true; isChecked = m == prefs.focusMinutes
                    setOnClickListener { prefs.focusMinutes = m; render() }
                })
            })
            addView(W.stepper(context, "Minutos", "${prefs.focusMinutes}",
                { prefs.focusMinutes -= 5; render() }, { prefs.focusMinutes += 5; render() }))
            val pts = Focus.points(prefs.focusMinutes)
            addView(W.body(context, "No fim: +$pts pontos = +${pts / 10} min de apps", muted = true))
            addView(W.button(context, "Apps permitidas (${prefs.focusAllowed.size})", R.drawable.ic_apps, outlined = true) {
                chooseFocusApps()
            })
            addView(W.button(context, "Começar foco", R.drawable.ic_timer) {
                Gamify.startFocus(this@MainActivity, prefs.focusMinutes); render()
            })
        }
    }

    /** Carrega a lista de apps (uma vez) e chama [then]. */
    private fun withApps(then: (List<AppInfo>) -> Unit) {
        appsCache?.let { then(it); return }
        toast("A carregar apps…")
        scope.launch {
            val apps = withContext(Dispatchers.Default) { loadApps() }.sortedBy { it.name.lowercase() }
            appsCache = apps
            then(apps)
        }
    }

    /** Definições › Treino › Apps boas: as apps escolhidas e o botão para mudar. */
    private fun goodAppsSection(): View {
        val good = prefs.goodApps
        val today = java.time.LocalDate.now()
        return section("def:boas", "Apps boas",
            if (good.isEmpty()) "Nenhuma" else "${good.size} · ${GoodApps.creditedToday(prefs)} de ${GoodApps.MAX_MIN_PER_DAY} min hoje",
            HELP_GOOD) {
            val blocked = prefs.blockedApps + prefs.effectiveBlocked()
            for ((pkg, from) in good.entries.sortedBy { appName(it.key).lowercase() }) {
                addView(W.statusDot(context, from <= today && pkg !in blocked, appName(pkg) + when {
                    pkg in blocked -> " · bloqueada, não conta"
                    from > today -> " · conta a partir de amanhã"
                    else -> ""
                }))
            }
            addView(W.button(context, if (good.isEmpty()) "Escolher apps" else "Mudar apps", R.drawable.ic_apps,
                outlined = good.isNotEmpty()) { chooseGoodApps() })
        }
    }

    private fun chooseGoodApps() = withApps { apps ->
        val blocked = prefs.blockedApps + prefs.effectiveBlocked()
        val sorted = apps.filter { it.pkg !in blocked && it.pkg != packageName }
            .sortedWith(compareBy({ it.pkg !in GoodApps.SUGGESTED }, { it.name.lowercase() }))
        val before = prefs.goodApps.keys
        val chosen = before.toMutableSet()
        TDialog(this)
            .setTitle("Apps boas")
            .setMultiChoiceItems(sorted.map { it.name }.toTypedArray(), sorted.map { it.pkg in chosen }.toBooleanArray()) { _, i, v ->
                if (v) chosen += sorted[i].pkg else chosen -= sorted[i].pkg
            }
            .setPositiveButton("Guardar") { _, _ ->
                for (pkg in chosen - before) GoodApps.add(prefs, pkg)
                for (pkg in before - chosen) GoodApps.remove(prefs, pkg)
                if ((chosen - before).isNotEmpty()) toast("As apps novas contam a partir de amanhã.")
                render()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun chooseFocusApps() = withApps { apps ->
        val sorted = apps.sortedBy { it.name.lowercase() }
        val chosen = prefs.focusAllowed.toMutableSet()
        TDialog(this)
            .setTitle("Apps que podes usar no foco")
            .setMultiChoiceItems(sorted.map { it.name }.toTypedArray(), sorted.map { it.pkg in chosen }.toBooleanArray()) { _, i, v ->
                if (v) chosen += sorted[i].pkg else chosen -= sorted[i].pkg
            }
            .setPositiveButton("Guardar") { _, _ -> prefs.focusAllowed = chosen; render() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------- Loja ----------

    private fun appName(pkg: String) = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) { pkg }

    private fun shopSection(page: LinearLayout) {
        val balance = prefs.pointsBalance
        page.addView(W.card(this, highlight = true) {
            addView(W.label(context, "Pontos para gastar", HELP_SHOP))
            addView(W.big(context, "$balance", if (balance > 0) Ui.OK else Ui.TEXT))
            addView(W.body(context, "= ${prefs.bankMs / 60_000L} min de apps", muted = true))
        })
        val passes = prefs.passes
        if (passes.isNotEmpty()) page.addView(W.card(this) {
            addView(W.title(context, "🎟️ Tempo comprado"))
            for ((pkg, ms) in passes) addView(W.body(context, "${appName(pkg)}: ${Summary.duration(ms)}"))
        })
        val coupons = prefs.coupons
        val coupon = prefs.couponPct
        if (coupon > 0) page.addView(W.card(this, padV = 12) {
            // Interruptor (pedido do David, 17 dez): ligado = os preços já vêm com o desconto; desligado = fica guardado.
            addView(W.switchRow(context, "Usar o desconto de $coupon%", prefs.couponOn) { v -> prefs.couponOn = v; render() })
            // Cupões acumulam (pedido do David, 18 dez): escolhe qual usar; cada um dá para uma troca.
            if (coupons.size > 1) addView(ChipGroup(context).apply {
                isSingleSelection = true
                for ((pct, n) in coupons.groupingBy { it }.eachCount().toSortedMap(compareByDescending { it })) addView(Chip(context).apply {
                    text = if (n > 1) "$pct% ×$n" else "$pct%"; isCheckable = true; isChecked = pct == coupon
                    setOnClickListener { prefs.chooseCoupon(pct); prefs.couponOn = true; render() }
                })
            })
            addView(W.body(context, when {
                !prefs.couponOn -> "Guardado para depois. Liga quando quiseres usar."
                coupons.size > 1 -> "Tens ${coupons.size} cupões. Os preços em baixo já têm o de $coupon%; cada cupão dá para uma troca."
                else -> "Os preços em baixo já têm o desconto. Só dá para uma troca."
            }, muted = true))
        })
        page.addView(W.label(this, "Recompensas"))
        // Ordenar por preço (pedido do David, 18 dez): toca outra vez para voltar à tua ordem.
        if (prefs.rewards.size > 1) page.addView(ChipGroup(this).apply {
            isSingleSelection = true
            listOf(1 to "Mais barato primeiro", 2 to "Mais caro primeiro").forEach { (k, t) ->
                addView(Chip(context).apply {
                    text = t; isCheckable = true; isChecked = prefs.shopSort == k
                    setOnClickListener { prefs.shopSort = if (prefs.shopSort == k) 0 else k; render() }
                })
            }
        })
        val list = prefs.rewards.let { l ->
            when (prefs.shopSort) { 1 -> l.sortedBy { it.cost }; 2 -> l.sortedByDescending { it.cost }; else -> l }
        }
        if (list.isEmpty()) page.addView(W.body(this, "Ainda não tens recompensas. Carrega em \"Nova recompensa\".", muted = true))
        // Em cubos, 2 por linha (pedido do David, 18 dez), cada um com o seu emoji.
        for (pair in list.chunked(2)) page.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            pair.forEachIndexed { i, r ->
                addView(rewardCube(r, balance), LinearLayout.LayoutParams(0, -1, 1f).apply {
                    if (i == 0) marginEnd = Ui.dp(context, 6) else marginStart = Ui.dp(context, 6)
                })
            }
            if (pair.size == 1) addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = Ui.dp(context, 6) })
        }, LinearLayout.LayoutParams(-1, -2))
        fillEmojis(list)
        page.addView(ideasCard(list))
        val history = prefs.redeemed
        if (history.isNotEmpty()) {
            val spent = history.sumOf { it.split('|').getOrNull(2)?.toIntOrNull() ?: 0 }
            page.addView(section("loja:historico", "Histórico de trocas",
                "${history.size} ${if (history.size == 1) "troca" else "trocas"}" + if (spent > 0) " · $spent pontos" else "") {
                for (h in history) {
                    val f = h.split('|')
                    val date = runCatching { java.time.LocalDate.parse(f[0]).format(DateTimeFormatter.ofPattern("d MMM", pt)) }
                        .getOrDefault(f[0])
                    addView(Ui.row(context, 8).apply {
                        setPadding(0, Ui.dp(context, 6), 0, Ui.dp(context, 6))
                        addView(Ui.column(context, 0).apply {
                            addView(Ui.text(context, f.getOrElse(1) { "" }, 16f))
                            addView(Ui.text(context, date + (f.getOrNull(3)?.toIntOrNull()?.takeIf { it > 0 }
                                ?.let { " · com desconto de $it%" } ?: ""), 13f, Ui.MUTED))
                        }, LinearLayout.LayoutParams(0, -2, 1f))
                        f.getOrNull(2)?.toIntOrNull()?.let { addView(Ui.text(context, "−$it", 16f, Ui.ACCENT, bold = true)) }
                    })
                }
            })
        }
    }

    /** Um cubo da loja: emoji grande, nome, preço e "Trocar" (ou quanto falta). Tocar no cubo muda a recompensa. */
    private fun rewardCube(r: Reward, balance: Long): View = W.card(this, padV = 14) {
        val price = Gamify.price(prefs, r)
        val name = r.name.trim()
        // O emoji pode ter várias partes (🏍️, 🧑‍🤝‍🧑): fica tudo até à primeira letra.
        var end = 0
        if (Emoji.has(name)) while (end < name.length) {
            val cp = name.codePointAt(end)
            if (Character.isLetterOrDigit(cp) || cp == ' '.code) break
            end += Character.charCount(cp)
        }
        val emoji = if (end > 0) name.substring(0, end) else "🎁"
        val title = name.substring(end).trim().ifEmpty { name }
        addView(Ui.text(context, emoji, 34f))
        addView(Ui.text(context, title, 16f, bold = true).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
        val extra = if (r.pkg != null) "\n${r.minutes} min em ${appName(r.pkg)}" else ""
        addView(Ui.text(context, if (price < r.cost) android.text.SpannableStringBuilder().apply {
            append("${r.cost}", android.text.style.StrikethroughSpan(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append("  ")
            append("$price pontos", android.text.style.ForegroundColorSpan(Ui.OK), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append(extra)
        } else "${r.cost} pontos$extra", 13f, Ui.MUTED))
        // Empurra o botão para baixo: os dois cubos da linha ficam alinhados.
        addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
        if (balance < price) addView(bar("loja:${r.id}", balance.toInt(), price, height = 6))
        addView(MaterialButton(context).apply {
            text = "Trocar"; isAllCaps = false; isEnabled = balance >= price
            setOnClickListener { buyReward(r) }
        }, LinearLayout.LayoutParams(-1, -2))
    }.apply {
        (getChildAt(0) as? LinearLayout)?.layoutParams = android.widget.FrameLayout.LayoutParams(-1, -1)
        setOnClickListener { editReward(r) }
    }

    private var emojiTried = mutableSetOf<String>()

    /** Recompensas sem emoji: a IA escolhe (com a chave Gemini); sem chave, pelas palavras do nome. */
    private fun fillEmojis(list: List<Reward>) {
        val bare = list.filter { !Emoji.has(it.name) && it.name !in emojiTried }
        if (bare.isEmpty()) return
        emojiTried += bare.map { it.name }
        fun save(map: Map<String, String>) {
            for (r in prefs.rewards) if (!Emoji.has(r.name)) {
                val e = map[r.name] ?: Emoji.guess(r.name)
                prefs.saveReward(r.copy(name = "$e ${r.name.trim()}"))
            }
            render()
        }
        if (!Gemini.ready(this)) { save(emptyMap()); return }
        val names = bare.map { it.name }
        scope.launch {
            val r = withContext(Dispatchers.IO) { Gemini.call(this@MainActivity, Emoji.request(names)) }
            save(r.content?.let { Emoji.parse(Gemini.text(it), names) }.orEmpty())
        }
    }

    /** Ideias para a loja: as da app ou, com a chave Gemini, ideias novas da IA (botão "Outras ideias"). */
    private fun ideasCard(list: List<Reward>): View = W.card(this) {
        val have = list.map { it.name.lowercase() }.toSet()
        val ai = prefs.aiIdeas
        val ideas = (ai.ifEmpty { Reward.IDEAS }).filter { it.first.lowercase() !in have }
        addView(W.title(context, "Ideias", "Toca numa ideia para a pores na loja. Depois podes mudar o nome ou o " +
            "preço tocando na recompensa." + if (Gemini.ready(context)) "\n\n\"Outras ideias\" pede ideias novas à IA " +
            "(Gemini), a partir das recompensas que já tens." else ""))
        if (ideas.isEmpty()) addView(W.body(context, "Já puseste todas na loja.", muted = true))
        addView(ChipGroup(context).apply {
            for ((raw, cost) in ideas) addView(Chip(context).apply {
                val name = if (Emoji.has(raw)) raw else "${Emoji.guess(raw)} $raw"
                text = "$name · $cost"
                setOnClickListener {
                    prefs.saveReward(Reward(prefs.newRewardId(), name, cost))
                    toast("Na loja: $name"); render()
                }
            })
        })
        if (Gemini.ready(context)) addView(W.button(context, "Outras ideias", outlined = true) { refreshIdeas() })
    }

    private var ideasBusy = false

    private fun refreshIdeas() {
        if (ideasBusy) return
        ideasBusy = true
        toast("A pensar em ideias…")
        val have = prefs.rewards.map { "${it.name} (${it.cost})" }
        val bought = prefs.redeemed.take(10).map { it.split('|').getOrElse(1) { "" } }
        val shown = (prefs.aiIdeas.ifEmpty { Reward.IDEAS }).map { it.first }
        scope.launch {
            val r = withContext(Dispatchers.IO) { Gemini.call(this@MainActivity, Ideas.request(have, bought, shown)) }
            ideasBusy = false
            val got = r.content?.let { Ideas.parse(Gemini.text(it)) }.orEmpty()
            if (got.isEmpty()) toast(r.error ?: "Não consegui ideias novas. Tenta outra vez.")
            else { prefs.aiIdeas = got; toast("${got.size} ideias novas"); render() }
        }
    }

    private fun buyReward(r: Reward) {
        val use = prefs.couponOn && prefs.couponPct > 0
        val price = Gamify.price(prefs, r)
        val extra = if (r.pkg != null) "\n\n${r.minutes} min em ${appName(r.pkg)}, sem gastar o saldo normal." else ""
        val coupon = when {
            prefs.couponPct <= 0 -> ""
            use && price < r.cost -> "\n\nCom o desconto de ${prefs.couponPct}% (em vez de ${r.cost})."
            else -> "\n\nO desconto de ${prefs.couponPct}% fica guardado."
        }
        TDialog(this)
            .setTitle("Trocar")
            .setMessage("${r.name}\n$price pontos" + coupon + extra)
            .setPositiveButton("Trocar") { _, _ ->
                if (Gamify.buy(this, r, use)) toast("🎉 Aproveita: ${r.name}")
                else toast("Faltam ${price - prefs.pointsBalance} pontos.")
                render()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun editReward(existing: Reward?) {
        var pkg = existing?.pkg
        val view = Ui.column(this, 14).apply {
            val pad = Ui.dp(context, 24); setPadding(pad, Ui.dp(context, 8), pad, Ui.dp(context, 8))
        }
        fun field(hint: String, value: String, type: Int): TextInputEditText {
            val til = TextInputLayout(this).apply { this.hint = hint }
            val f = TextInputEditText(til.context).apply { setText(value); inputType = type }
            til.addView(f)
            view.addView(til, LinearLayout.LayoutParams(-1, -2))
            return f
        }
        val name = field("Recompensa (ex.: 📺 Um episódio)", existing?.name.orEmpty(),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        val cost = field("Custa (pontos)", "${existing?.cost ?: 300}", InputType.TYPE_CLASS_NUMBER)
        // Preço justo pela IA (pedido do David, 20 dez): avalia o valor (ex.: equipamento de mota > 100 €) e explica.
        if (Gemini.ready(this)) {
            val why = Ui.text(this, "", 13f, Ui.MUTED).apply { visibility = View.GONE }
            val ask = W.button(this, "🤖 Quanto deve custar?", outlined = true) {}
            ask.setOnClickListener {
                val n = name.text?.toString()?.trim().orEmpty()
                if (n.isEmpty()) { toast("Escreve primeiro a recompensa."); return@setOnClickListener }
                ask.isEnabled = false; why.visibility = View.VISIBLE; why.text = "A avaliar…"
                scope.launch {
                    val r = withContext(Dispatchers.IO) { Gemini.call(this@MainActivity, Ideas.priceRequest(n)) }
                    ask.isEnabled = true
                    val got = r.content?.let { Ideas.parsePrice(Gemini.text(it)) }
                    if (got == null) { why.text = r.error ?: "Não consegui avaliar. Tenta outra vez."; return@launch }
                    cost.setText("${got.first}")
                    why.text = "Sugestão: ${got.first} pontos. ${got.second}"
                }
            }
            view.addView(ask)
            view.addView(why)
        }
        val appBox = Ui.column(this, 10)
        val appButton = W.button(this, "", R.drawable.ic_apps, outlined = true) {}
        val minutes = TextInputEditText(this).apply {
            setText("${existing?.minutes?.takeIf { it > 0 } ?: 30}"); inputType = InputType.TYPE_CLASS_NUMBER
        }
        val minutesBox = TextInputLayout(this).apply { hint = "Minutos nessa app" }
        (minutes.parent as? android.view.ViewGroup)?.removeView(minutes)
        minutesBox.addView(minutes)
        fun showApp() { appButton.text = pkg?.let { "App: ${appName(it)}" } ?: "Escolher app (ex.: um jogo)" }
        showApp()
        appButton.setOnClickListener {
            withApps { apps ->
                val sorted = apps.sortedBy { it.name.lowercase() }
                TDialog(this).setTitle("Que app?")
                    .setItems(sorted.map { it.name }.toTypedArray()) { _, i -> pkg = sorted[i].pkg; showApp() }
                    .show()
            }
        }
        appBox.addView(appButton)
        appBox.addView(minutesBox, LinearLayout.LayoutParams(-1, -2))
        appBox.addView(Ui.text(this, "A app passa a estar bloqueada: só abre com minutos ou com esta recompensa.", 13f, Ui.MUTED))
        view.addView(MaterialButtonToggleGroup(this).apply {
            isSingleSelection = true; isSelectionRequired = true
            listOf("Coisa minha", "Tempo numa app").forEachIndexed { i, t ->
                addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    id = 800 + i; text = t; isAllCaps = false; compact(this)
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            check(if (existing?.pkg != null) 801 else 800)
            appBox.visibility = if (existing?.pkg != null) View.VISIBLE else View.GONE
            addOnButtonCheckedListener { _, id, checked ->
                if (checked) appBox.visibility = if (id == 801) View.VISIBLE else View.GONE
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        })
        view.addView(appBox, LinearLayout.LayoutParams(-1, -2))

        val b = TDialog(this)
            .setTitle(if (existing == null) "Nova recompensa" else "Recompensa")
            .setView(ScrollView(this).apply { addView(view) })
            .setPositiveButton("Guardar") { _, _ ->
                val n = name.text?.toString()?.trim().orEmpty()
                val c0 = cost.text?.toString()?.toIntOrNull() ?: 0
                if (n.isEmpty() || c0 <= 0) { toast("Escreve o nome e quantos pontos custa."); return@setPositiveButton }
                val isApp = appBox.visibility == View.VISIBLE && pkg != null
                val mins = (minutes.text?.toString()?.toIntOrNull() ?: 0).coerceIn(1, 600)
                // Tempo numa app nunca sai mais barato do que o saldo normal (10 pontos = 1 min).
                val c = if (isApp && c0 < mins * 10) mins * 10 else c0
                if (c != c0) toast("Tempo numa app custa pelo menos 10 pontos por minuto: ficou $c pontos.")
                prefs.saveReward(Reward(existing?.id ?: prefs.newRewardId(), n, c, if (isApp) pkg else null,
                    if (isApp) mins else 0))
                render()
            }
            .setNegativeButton("Cancelar", null)
        if (existing != null) b.setNeutralButton("Apagar") { _, _ -> prefs.deleteReward(existing.id); render() }
        b.show()
    }

    // ---------- Progresso: nível, medalhas, como acordas ----------

    /** Medalha nova desde a última vez: mostra-a grande, a crescer e a rodar um pouco. */
    /** A app fechou com um erro: mostra-o para o David copiar e mandar. */
    private fun showCrash(text: String) {
        TDialog(this)
            .setTitle("A app fechou com um erro")
            .setMessage("Desculpa! Copia o erro e manda-mo na conversa, para eu corrigir.\n\n" + text.lines().take(8).joinToString("\n"))
            .setPositiveButton("Copiar o erro") { _, _ -> Crash.copy(this, text); toast("Erro copiado. Cola-o na conversa.") }
            .setNegativeButton("Fechar", null)
            .show()
    }

    private fun celebrateMedals() {
        val have = prefs.medalTiers ?: return
        val seen = prefs.medalTiersSeen
        if (seen == null) { prefs.medalTiersSeen = have.mapValues { it.value.first }; return } // as que já tinhas não fazem festa
        val (m, tier) = Medals.ALL.firstNotNullOfOrNull { m ->
            have[m.id]?.first?.takeIf { it > (seen[m.id] ?: -1) }?.let { m to it }
        } ?: return
        prefs.medalTiersSeen = seen + (m.id to tier)
        val medal = MedalView(this, m.emoji, tier, true)
        val col = Ui.column(this, 12).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, Ui.dp(context, 24), 0, 0)
            addView(medal, LinearLayout.LayoutParams(Ui.dp(context, 140), Ui.dp(context, 168)))
            addView(Ui.text(context, m.name, 24f, bold = true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
            addView(Ui.text(context, Medals.TIERS[tier], 18f, MedalView.tierColor(tier), bold = true).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(-1, -2))
            addView(Ui.text(context, m.how(m.goals[tier]), 15f, Ui.MUTED).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
        }
        medal.scaleX = 0.2f; medal.scaleY = 0.2f; medal.rotation = -25f
        medal.animate().scaleX(1f).scaleY(1f).rotation(0f).setStartDelay(150).setDuration(700)
            .setInterpolator(android.view.animation.OvershootInterpolator(2f)).start()
        TDialog(this)
            .setTitle("🏅 Medalha nova!")
            .setView(col)
            .setPositiveButton("Boa!") { _, _ -> celebrateMedals() } // se houver mais, mostra a seguinte
            .show()
    }

    /** Gráficos desde o primeiro dia: pontos por semana e tempo nas apps bloqueadas por semana. */
    private fun progressChartsCard(): View = W.card(this) {
        addView(W.title(context, "📈 Desde o primeiro dia", "Cada barra é uma semana (de segunda a domingo). " +
            "Toca numa barra para ver o valor.\n\nPontos: tudo o que ganhaste nessa semana (menos o que perdeste). " +
            "Apps bloqueadas: o tempo que lá passaste (menos é melhor)."))
        val today = java.time.LocalDate.now()
        val fmt = DateTimeFormatter.ofPattern("d/M")
        val pts = Weekly.of(prefs.dayLog("pts"), today)
        if (pts.size < 2) {
            addView(W.body(context, "Daqui a uma semana aparece aqui o gráfico de como estás a melhorar.", muted = true))
            return@card
        }
        addView(W.body(context, "Pontos por semana"))
        addView(BarChart(context).apply {
            bars = pts.takeLast(26).map { it.first.format(fmt) to it.second.coerceAtLeast(0L) }
            format = { "$it" }
            color = Ui.OK
        }, LinearLayout.LayoutParams(-1, Ui.dp(context, 150)))
        val first = pts.first().second
        val now = pts.last().second
        addView(W.body(context, "1.ª semana: $first · esta semana: $now", muted = true).apply { textSize = 13f })
        val used = Weekly.of(prefs.dayLog("used"), today)
        if (used.size >= 2) {
            addView(W.body(context, "Tempo nas apps bloqueadas por semana"))
            addView(BarChart(context).apply {
                bars = used.takeLast(26).map { it.first.format(fmt) to it.second / 60_000L }
                format = { if (it >= 60) "${it / 60} h ${it % 60}" else "$it min" }
                color = Ui.ACCENT
            }, LinearLayout.LayoutParams(-1, Ui.dp(context, 150)))
        }
        val wake = prefs.dayLog("wake").toSortedMap().values.map { it - 1 }
        if (wake.size >= 3) {
            val firstAvg = wake.take(7).average()
            val lastAvg = wake.takeLast(7).average()
            addView(W.body(context, "⏰ A desligar o alarme: %.0f min em média nos primeiros dias, %.0f min nos últimos."
                .format(firstAvg, lastAvg)))
        }
    }

    private var sleepConnected = false
    private var mindConnected = false

    /** Desafios da semana: 3 de cada vez, os pontos entram ao domingo à noite. */
    private fun challengesCard(): View = W.card(this) {
        val week = BadDay.weekStart(java.time.LocalDate.now())
        addView(W.label(context, "Desafios da semana", "3 desafios por semana (de segunda a domingo). Os que " +
            "completares dão pontos extra no domingo às ${Challenges.PAY_MINUTE / 60}:00. Na semana seguinte há outros."))
        for ((c, n) in Habits.progress(context, prefs, week)) {
            val done = n >= c.target
            addView(Ui.row(context, 8).apply {
                addView(Ui.text(context, (if (done) "✓ " else "") + c.title, 16f, if (done) Ui.OK else Ui.TEXT),
                    LinearLayout.LayoutParams(0, -2, 1f))
                addView(Ui.text(context, "${n.coerceAtMost(c.target)}/${c.target} · +${c.points}", 14f, Ui.MUTED))
            })
            addView(bar("desafio:${c.id}", n, c.target, height = 8, segments = if (c.target <= 7) c.target else 0))
        }
    }

    private fun progressSection(page: LinearLayout) {
        page.addView(challengesCard())
        page.addView(levelCard())

        val have = prefs.medalTiers ?: emptyMap()
        val stats = Gamify.stats(this)
        page.addView(W.card(this) {
            val grades = have.values.sumOf { it.first + 1 }
            addView(W.title(context, "🏅 Medalhas", "Cada medalha tem 12 graus: " + Medals.TIERS.joinToString(", ") +
                ". Toca numa medalha para ver o que falta para o grau seguinte."))
            addView(W.body(context, "$grades de ${Medals.ALL.size * Medals.TIERS.size} graus", muted = true))
            val grid = android.widget.GridLayout(context).apply { columnCount = 3 }
            for (m in Medals.ALL) {
                val tier = have[m.id]?.first ?: -1
                val won = tier >= 0
                grid.addView(Ui.column(context, 2).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(Ui.dp(context, 4), Ui.dp(context, 10), Ui.dp(context, 4), Ui.dp(context, 10))
                    addView(MedalView(context, m.emoji, tier.coerceAtLeast(0), won),
                        LinearLayout.LayoutParams(Ui.dp(context, 64), Ui.dp(context, 76)).apply { gravity = Gravity.CENTER_HORIZONTAL })
                    addView(Ui.text(context, m.name, 12f, if (won) Ui.TEXT else Ui.MUTED).apply { gravity = Gravity.CENTER },
                        LinearLayout.LayoutParams(-1, -2))
                    if (won) addView(Ui.text(context, Medals.TIERS[tier], 11f, MedalView.tierColor(tier), bold = true)
                        .apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
                    setOnClickListener {
                        val next = Medals.progress(m, stats)
                        val msg = buildString {
                            if (won) append("Grau: ${Medals.TIERS[tier]}. ${m.how(m.goals[tier])}")
                            have[m.id]?.second?.let { d ->
                                append(" (" + runCatching { java.time.LocalDate.parse(d)
                                    .format(DateTimeFormatter.ofPattern("d 'de' MMMM", pt)) }.getOrDefault(d) + ")")
                            }
                            if (next != null) {
                                if (won) append("\n\n")
                                append("Próximo grau, ${Medals.TIERS[tier + 1]}: ${m.how(next.second)}\nTens ${next.first} de ${next.second}.")
                            } else append("\n\nChegaste ao grau máximo!")
                        }
                        TDialog(this@MainActivity)
                            .setTitle("${m.emoji} ${m.name}")
                            .setMessage(msg)
                            .setPositiveButton("OK", null).show()
                    }
                }, android.widget.GridLayout.LayoutParams(android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED),
                    android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)).apply { width = 0 })
            }
            addView(grid, LinearLayout.LayoutParams(-1, -2))
            addView(W.body(context, "Bronze, prata e ouro: quanto mais difícil, mais brilha.", muted = true).apply { textSize = 13f })
        })

        page.addView(progressChartsCard())

        page.addView(W.card(this) {
            addView(W.title(context, "☀️ Como acordas", HELP_MOOD))
            val energy = prefs.dayLog("energy")
            val mood = prefs.dayLog("mood")
            val sleep = prefs.dayLog("sleep")
            val today = java.time.LocalDate.now()
            val moods = listOf("😫", "😕", "😐", "🙂", "😄")
            val shown = (0L..6L).map { today.minusDays(it) }.filter { it in energy || it in sleep }
            if (shown.isEmpty()) addView(W.body(context, "Ainda sem manhãs registadas. Depois do alarme, escolhe como acordaste.",
                muted = true))
            for (d in shown) {
                val parts = listOfNotNull(
                    mood[d]?.let { moods.getOrElse(it.toInt() - 1) { "" } },
                    energy[d]?.let { "energia ${it}/5" },
                    sleep[d]?.let { "😴 ${it / 60} h ${it % 60}" },
                )
                addView(W.body(context, d.dayOfWeek.getDisplayName(TextStyle.SHORT, pt).replaceFirstChar { it.uppercase() } +
                    " ${d.dayOfMonth} · " + parts.joinToString(" · ")))
            }
            val findings = Insights.findings(energy, mapOf(
                "Depois de treinar" to prefs.workoutDays,
                "Telemóvel a carregar longe da cama" to prefs.chargedNights,
                "Depois de fazeres o Duolingo" to prefs.duolingoDays,
                "Depois de um dia com as missões todas" to prefs.bonusDays,
            )) + listOfNotNull(Insights.sleepFinding(energy, sleep))
            addView(View(context), LinearLayout.LayoutParams(-1, Ui.dp(context, 4)))
            if (findings.isEmpty()) {
                addView(W.body(context, "Com umas ${Insights.MIN_EACH * 2} manhãs registadas mostro o que te faz acordar melhor.",
                    muted = true))
            } else {
                addView(W.body(context, "O que te dá mais energia:"))
                for (f in findings.sortedByDescending { it.diff }.take(4)) {
                    val up = f.diff >= 0
                    addView(W.body(context, (if (up) "⬆️ " else "⬇️ ") + "${f.label}: energia ${Insights.fmt(f.with)} " +
                        "(sem: ${Insights.fmt(f.without)})"))
                }
            }
            if (HealthSync.available(context) && !sleepConnected) {
                addView(W.button(context, "Ler o sono da Fitbit", outlined = true) { requestHealth() })
            }
        })
    }

    // =====================================================================
    // Missões
    // =====================================================================

    private fun missionsTab(): View {
        val page = W.page(this)
        val today = java.time.LocalDate.now()
        val todays = prefs.occurrencesOn(today)
        val doneN = todays.count { prefs.isDone(it, today) }
        // As 3 coisas mais importantes de hoje (escolhidas ontem à noite).
        val plan = prefs.plan3Today()
        if (plan.isNotEmpty()) page.addView(W.card(this) {
            addView(W.label(context, "O mais importante hoje"))
            plan.forEachIndexed { i, s ->
                addView(com.google.android.material.checkbox.MaterialCheckBox(context).apply {
                    text = s; textSize = 17f; isChecked = prefs.plan3Done(i)
                    setTextColor(if (isChecked) Ui.MUTED else Ui.TEXT)
                    setOnCheckedChangeListener { _, v ->
                        val pts = Habits.setPlanDone(context, i, v)
                        if (pts > 0) toast("⭐ +$pts pontos")
                        render()
                    }
                })
            }
        })
        page.addView(W.card(this, highlight = true) {
            addView(W.label(context, "Hoje", HELP_MISSIONS))
            if (prefs.badToday) addView(W.body(context, "Dia mau: hoje as metas estão a metade. Faz o que conseguires.", muted = true))
            if (todays.isEmpty()) {
                addView(W.big(context, "Dia livre 🎉", size = 34f))
            } else {
                val all = doneN == todays.size
                addView(W.big(context, "$doneN de ${todays.size}", if (all) Ui.OK else Ui.TEXT, 40f))
                addView(bar("hoje", doneN, todays.size, height = 12, segments = todays.size))
                addView(W.body(context, if (prefs.missionBonusDay == today.toString())
                    "🎉 +${Reminders.BONUS_POINTS} pontos ganhos hoje!" else
                    "🎁 Todas feitas = +${Reminders.BONUS_POINTS} pontos (${Reminders.BONUS_POINTS / 10} min)",
                    muted = !all).apply { if (all) setTextColor(Ui.OK) })
                // Cada missão só uma vez: a próxima hora por fazer (a das 21:00 só aparece depois de feita a das 15:00).
                for ((o, later) in nextPerMission(todays, today)) addView(missionCheckRow(o, today, later))
            }
            addView(W.button(context, "Estou a fazer outra coisa", R.drawable.ic_timer, outlined = true) {
                startActivity(DoActivity.intent(context, ""))
            })
            if (!prefs.badToday && prefs.canUseBadDay()) addView(Ui.text(context, "Dia mau?", 14f, Ui.MUTED).apply {
                setPadding(0, Ui.dp(context, 6), 0, Ui.dp(context, 2))
                setOnClickListener { badDayDialog() }
            })
        })
        // Água: uma linha só, com um botão pequeno.
        if (prefs.waterOn) page.addView(W.card(this, padV = 4) {
            addView(Ui.row(context, 10).apply {
                val drank = prefs.waterToday
                addView(Ui.text(context, "Água", 16f, bold = true))
                addView(Ui.text(context, "$drank/${Water.GOAL} copos", 15f, if (drank >= Water.GOAL) Ui.OK else Ui.MUTED)
                    .apply { maxLines = 1 }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(W.button(context, "+1 copo", outlined = true) {
                    val pts = prefs.addWater()
                    Habits.cancelWater(context)
                    if (pts > 0) toast("+$pts pontos")
                    render()
                }.apply {
                    minHeight = Ui.dp(context, 36); minimumHeight = Ui.dp(context, 36)
                    insetTop = 0; insetBottom = 0
                    setPadding(Ui.dp(context, 14), 0, Ui.dp(context, 14), 0)
                }, LinearLayout.LayoutParams(-2, Ui.dp(context, 36)))
            })
        })
        // Tarefas com prazo (uma vez só). As de hoje e as atrasadas já estão na lista de cima.
        page.addView(W.label(this, "Tarefas com prazo", HELP_TODO))
        val ahead = Reminders.todosAhead(prefs, today)
        val dueNow = todays.count { it.mission.isTodo }
        if (ahead.isEmpty() && dueNow == 0) page.addView(W.body(this,
            "Coisas para fazer uma vez: hoje, amanhã, esta semana ou este mês. Desaparecem quando as acabas.", muted = true))
        if (dueNow > 0) page.addView(W.body(this, "$dueNow para hoje (ou atrasadas) na lista de cima.", muted = true))
        for (o in ahead) page.addView(todoCard(o, today))
        page.addView(W.button(this, "Nova tarefa com prazo", R.drawable.ic_add, outlined = true) { editTodo(null) })

        val all = prefs.missions.filter { !it.isTodo }
        page.addView(section("todas", "Todas as missões", if (all.size == 1) "1 missão" else "${all.size} missões") {
            if (all.isEmpty()) addView(W.body(context, "Ainda não tens missões. Carrega em \"Nova missão\".", muted = true))
            for (m in all) addView(missionRow(m))
        })
        return page
    }

    /** Dia mau: uma vez por semana, sem justificar. */
    private fun badDayDialog() {
        TDialog(this)
            .setTitle("Hoje é um dia mau?")
            .setMessage("Podes usar uma vez por semana, sem explicar porquê. Só hoje:\n\n" +
                "• Duolingo: metade dos minutos\n" +
                "• Missões: metade chega para o prémio, e o ecrã inteiro não aparece\n" +
                "• As sequências não se perdem\n\n" +
                "O bloqueio das apps fica igual.")
            .setPositiveButton("Sim, hoje é dia mau") { _, _ ->
                prefs.useBadDay()
                BlockService.refreshOverdue()
                toast("Ok. Hoje vai com calma. 💛")
                render()
            }
            .setNegativeButton("Afinal não", null)
            .show()
    }

    /** Uma tarefa com prazo que ainda não chegou: acabar já, começar com tempo, ou tocar para mudar. */
    private fun todoCard(o: Occ, today: java.time.LocalDate) = W.card(this) {
        addView(Ui.row(context, 8).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(com.google.android.material.checkbox.MaterialCheckBox(context).apply {
                setOnCheckedChangeListener { _, v ->
                    if (!v) return@setOnCheckedChangeListener
                    if (Proof.needed(context, o.key)) { render(); Proof.open(context, o.key, today); return@setOnCheckedChangeListener }
                    toast("✅ ${o.mission.name}: feita. ${Tasks.finish(context, o.key, today).orEmpty()}".trim())
                    BlockService.start(context)
                    render()
                }
            })
            addView(Ui.column(context, 0).apply {
                addView(Ui.text(context, (if (o.mission.urgent) "⚠️ " else "") + o.mission.name, 17f, bold = true))
                addView(Ui.text(context, "${Deadline.label(o.mission.due!!, today)} · aviso às ${o.time}" +
                    if (o.mission.urgent) " · urgente" else "", 14f, Ui.MUTED))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_timer)
                setColorFilter(if (prefs.doKey == o.key && prefs.doRunning) Ui.OK else Ui.ACCENT)
                contentDescription = "Estou a fazer"
                val p = Ui.dp(context, 8); setPadding(p, p, p, p)
                setOnClickListener { startActivity(DoActivity.intent(context, o.mission.name, o.key, today)) }
            }, LinearLayout.LayoutParams(Ui.dp(context, 40), Ui.dp(context, 40)))
            // Apagar sem a marcar como feita (pedido do David, 18 dez): não dá pontos.
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_delete)
                setColorFilter(Ui.MUTED)
                contentDescription = "Apagar"
                val p = Ui.dp(context, 8); setPadding(p, p, p, p)
                setOnClickListener { confirmDelete(o.mission) }
            }, LinearLayout.LayoutParams(Ui.dp(context, 40), Ui.dp(context, 40)))
        })
        if (o.steps.isNotEmpty()) addView(Ui.text(context, o.steps.joinToString(" → "), 14f, Ui.MUTED))
    }.apply { setOnClickListener { editTodo(o.mission) } }

    private fun confirmDelete(m: Mission) {
        val today = java.time.LocalDate.now()
        val open = m.timesOn(today).any { !prefs.isDone(Occ(m, it), today) }
        TDialog(this)
            .setTitle(if (m.isTodo) "Apagar a tarefa?" else "Apagar a missão?")
            .setMessage("\"${m.name}\" sai da lista sem contar como feita (não dá pontos)." +
                if (open && prefs.missionBonusDay != today.toString())
                    "\n\nÉ de hoje e ainda não está feita: perdes o prémio de todas feitas de hoje." else "")
            .setPositiveButton("Apagar") { _, _ ->
                Tasks.delete(this, m.id)
                toast("🗑️ Apagada.")
                render()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** Criar ou mudar uma tarefa com prazo: nome, prazo (hoje, amanhã, semana, mês ou um dia), hora do aviso e passos. */
    private fun editTodo(existing: Mission?) {
        val today = java.time.LocalDate.now()
        val now = LocalTime.now()
        var due = existing?.due ?: today
        // Para hoje, o aviso fica pelo menos 1 h à frente (senão tapava o ecrã logo).
        var minute = existing?.times?.firstOrNull()?.minute
            ?: maxOf(Deadline.DEFAULT_MINUTE, ((now.hour * 60 + now.minute + 60 + 14) / 15 * 15).coerceAtMost(23 * 60 + 45))
        val view = Ui.column(this, 12).apply {
            val pad = Ui.dp(context, 24); setPadding(pad, Ui.dp(context, 8), pad, Ui.dp(context, 8))
        }
        val til = TextInputLayout(this).apply { hint = "O que tens de fazer" }
        val name = TextInputEditText(til.context).apply {
            setText(existing?.name.orEmpty()); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        til.addView(name)
        view.addView(til, LinearLayout.LayoutParams(-1, -2))
        view.addView(W.label(this, "Prazo"))
        val dueText = W.body(this, "", muted = true)
        val other = Chip(this).apply { isCheckable = true }
        val chips = ChipGroup(this).apply { isSingleSelection = true }
        fun refresh() {
            dueText.text = "${Deadline.label(due, today)} (${due.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM"))}). " +
                "Até lá, um aviso por dia às %02d:%02d; no dia do prazo, todos os avisos.".format(minute / 60, minute % 60)
            val preset = Deadline.Kind.values().firstOrNull { Deadline.of(it, today) == due }
            other.text = if (preset == null) "Dia ${due.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM"))}" else "Escolher dia"
        }
        for (k in Deadline.Kind.values()) chips.addView(Chip(this).apply {
            text = k.label; isCheckable = true; isChecked = Deadline.of(k, today) == due
            setOnClickListener { due = Deadline.of(k, today); isChecked = true; refresh() }
        })
        other.isChecked = Deadline.Kind.values().none { Deadline.of(it, today) == due }
        other.setOnClickListener {
            val picker = com.google.android.material.datepicker.MaterialDatePicker.Builder.datePicker()
                .setTitleText("Até que dia?")
                .setSelection(due.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli())
                .setCalendarConstraints(com.google.android.material.datepicker.CalendarConstraints.Builder()
                    .setValidator(com.google.android.material.datepicker.DateValidatorPointForward.now()).build())
                .build()
            picker.addOnPositiveButtonClickListener { ms ->
                due = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneOffset.UTC).toLocalDate().coerceAtLeast(today)
            }
            // Escolheu ou desistiu: os chips mostram o prazo que ficou.
            picker.addOnDismissListener {
                val preset = Deadline.Kind.values().firstOrNull { Deadline.of(it, today) == due }
                for (i in 0 until chips.childCount) (chips.getChildAt(i) as? Chip)?.let { c ->
                    c.isChecked = if (c === other) preset == null else preset?.label == c.text
                }
                refresh()
            }
            picker.show(supportFragmentManager, "prazo")
        }
        chips.addView(other)
        view.addView(chips)
        view.addView(dueText)
        val timeBtn = W.button(this, "", R.drawable.ic_alarm, outlined = true) {}
        fun timeLabel() { timeBtn.text = "Aviso às %02d:%02d".format(minute / 60, minute % 60) }
        timeLabel()
        timeBtn.setOnClickListener {
            val picker = MaterialTimePicker.Builder().setTimeFormat(TimeFormat.CLOCK_24H)
                .setHour(minute / 60).setMinute(minute % 60).setTitleText("Hora do aviso").build()
            picker.addOnPositiveButtonClickListener { minute = picker.hour * 60 + picker.minute; timeLabel(); refresh() }
            picker.show(supportFragmentManager, "tarefa")
        }
        view.addView(timeBtn)
        val stepsBox = TextInputLayout(this).apply { hint = "Passos pequenos (opcional, um por linha)" }
        val steps = TextInputEditText(stepsBox.context).apply {
            setText(existing?.steps.orEmpty().joinToString("\n"))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 2
        }
        stepsBox.addView(steps)
        view.addView(stepsBox, LinearLayout.LayoutParams(-1, -2))
        // Urgente (pedido do David, 18 dez): se não estiver feita, acorda-o 4 h antes do despertador.
        var urgent = existing?.urgent == true
        view.addView(W.switchRow(this, "Urgente", urgent,
            sub = "Se não estiver feita até ao prazo, o despertador toca ${Urgent.HOURS_BEFORE} h mais cedo para a fazeres.") { urgent = it })
        // Prova com foto também nas tarefas com prazo (pedido do David, 20 dez).
        var photo = existing?.photo == true
        view.addView(W.switchRow(this, "Comprovar com foto (IA)", photo,
            sub = if (Gemini.ready(this)) "Só fica feita com uma foto tirada na hora e aprovada pela IA."
                else "Precisa da chave Gemini (Definições › Assistente). Sem ela, conta como sempre.") { photo = it })
        var home = existing?.home == true
        view.addView(W.switchRow(this, "Só em casa", home, sub = "Fora de casa, os avisos e o ecrã inteiro esperam que chegues e contam a partir daí." +
                if (prefs.hasHome) "" else " Guarda primeiro a casa em Despertar › Definições matinais.") { home = it })
        refresh()

        val b = TDialog(this)
            .setTitle(if (existing == null) "Nova tarefa com prazo" else "Tarefa com prazo")
            .setView(ScrollView(this).apply { addView(view) })
            .setPositiveButton("Guardar") { _, _ ->
                val n = name.text?.toString()?.trim().orEmpty()
                if (n.isEmpty()) { toast("Escreve o que tens de fazer."); return@setPositiveButton }
                val stepList = steps.text?.toString().orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }.take(12)
                Tasks.save(this, Mission(existing?.id ?: prefs.newMissionId(), n, listOf(MTime(emptySet(), minute)),
                    Deadline.encode(due), stepList, photo = photo, urgent = urgent, home = home))
                homeMissionSaved(home)
                render()
            }
            .setNegativeButton("Cancelar", null)
        if (existing != null) b.setNeutralButton("Apagar") { _, _ -> confirmDelete(existing) }
        b.show()
    }

    /** Para cada missão, a primeira hora ainda por fazer (ou a última, se já fizeste todas) e quantas faltam depois. */
    private fun nextPerMission(todays: List<Occ>, day: java.time.LocalDate): List<Pair<Occ, Int>> =
        todays.groupBy { it.mission.id }.values.map { occ ->
            val open = occ.filter { !prefs.isDone(it, day) }
            (open.firstOrNull() ?: occ.last()) to (open.size - 1).coerceAtLeast(0)
        }.sortedBy { it.first.minute }

    private fun missionCheckRow(o: Occ, day: java.time.LocalDate, later: Int = 0): View = Ui.column(this, 2).apply {
        val done = prefs.isDone(o, day)
        val steps = o.mission.stepsFor(o.minute, day)
        val stepsKey = "passos:${o.key}@$day"
        val stepsBox = Ui.column(context, 2)
        val arrow = ImageView(context).apply {
            setImageResource(R.drawable.ic_expand)
            setColorFilter(Ui.MUTED)
            rotation = if (sectionOpen[stepsKey] == true) 180f else 0f
            contentDescription = "Ver os passos"
            val p = Ui.dp(context, 8); setPadding(p, p, p, p)
        }
        addView(Ui.row(context, 8).apply {
            val box = com.google.android.material.checkbox.MaterialCheckBox(context).apply {
                isChecked = done
                setOnCheckedChangeListener { _, v ->
                    // Missão com prova: só fica feita com a foto aprovada (abre a câmara).
                    if (v && Proof.needed(context, o.key)) { render(); Proof.open(context, o.key, day); return@setOnCheckedChangeListener }
                    (if (v) Tasks.finish(context, o.key, day) else Tasks.setMissionDone(context, o.key, day, false).text())?.let { toast(it) }
                    BlockService.start(context)
                    render()
                }
            }
            addView(box)
            // Nome em cima e, por baixo, a hora e os passos (assim o nome tem a largura toda).
            val late = o.mission.due?.let { it < day } == true
            addView(Ui.column(context, 0).apply {
                addView(Ui.text(context, o.mission.name, 17f, if (done) Ui.MUTED else Ui.TEXT, bold = !done).apply {
                    if (done) paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
                })
                val sub = listOfNotNull(
                    if (late) null else o.time,
                    if (!done && steps.isNotEmpty()) "${steps.indices.count { prefs.isStepDone(o.key, it, day) }}/${steps.size} passos" else null,
                    if (later > 0) "+$later mais tarde" else null,
                ).joinToString(" · ")
                if (late) addView(Ui.text(context, "Atrasada" + if (sub.isNotEmpty()) " · $sub" else "", 13f, Ui.ACCENT))
                else if (sub.isNotEmpty()) addView(Ui.text(context, sub, 13f, Ui.MUTED))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            // ▶ "Estou a fazer": tempo à escolha, círculo a encolher e lembretes em voz alta.
            if (!done) addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_timer)
                setColorFilter(if (prefs.doKey == o.key && prefs.doRunning) Ui.OK else Ui.ACCENT)
                contentDescription = "Estou a fazer"
                val p = Ui.dp(context, 8); setPadding(p, p, p, p)
                setOnClickListener { startActivity(DoActivity.intent(context, o.mission.name, o.key, day)) }
            }, LinearLayout.LayoutParams(Ui.dp(context, 40), Ui.dp(context, 40)))
            // A seta abre os passos; fechados por defeito para a lista ficar curta.
            if (!done && steps.isNotEmpty()) {
                arrow.setOnClickListener {
                    val open = stepsBox.visibility != View.VISIBLE
                    stepsBox.visibility = if (open) View.VISIBLE else View.GONE
                    arrow.animate().rotation(if (open) 180f else 0f).setDuration(150).start()
                    sectionOpen[stepsKey] = open
                }
                addView(arrow, LinearLayout.LayoutParams(Ui.dp(context, 40), Ui.dp(context, 40)))
            }
            // Tocar na linha abre a missão para mudar ou apagar. Só a caixa marca como feita
            // (pedido do David, 18 dez: tocar no nome marcava sem querer e dava os pontos).
            setOnClickListener {
                when {
                    o.mission.finishedOn != null -> toast("Feita ✓ Sai da lista amanhã.")
                    o.mission.isTodo -> editTodo(o.mission)
                    else -> editMission(o.mission)
                }
            }
        })
        stepsBox.visibility = if (sectionOpen[stepsKey] == true) View.VISIBLE else View.GONE
        addView(stepsBox)
        // Passos pequenos (cada um dá pontos).
        if (!done) steps.forEachIndexed { i, s ->
            val stepDone = prefs.isStepDone(o.key, i, day)
            stepsBox.addView(com.google.android.material.checkbox.MaterialCheckBox(context).apply {
                text = s; textSize = 15f; isChecked = stepDone
                setTextColor(if (stepDone) Ui.MUTED else Ui.TEXT)
                setOnCheckedChangeListener { _, v ->
                    val pts = Tasks.setStepDone(context, o.key, i, day, v)
                    if (pts > 0) toast("+$pts pontos")
                    render()
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { marginStart = Ui.dp(context, 36) })
        }
    }

    /** Uma missão na lista "Todas as missões": nome e horas; tocar abre para mudar. */
    private fun missionRow(m: Mission) = Ui.column(this, 2).apply {
        setPadding(0, Ui.dp(context, 8), 0, Ui.dp(context, 8))
        addView(Ui.text(context, m.name, 17f, bold = true))
        addView(Ui.text(context, m.times.sortedBy { it.minute }.joinToString("  ·  ") { "%02d:%02d".format(it.hour, it.min) } +
            if (m.allSteps.isNotEmpty()) "  ·  ${m.allSteps.size} passos" else "", 14f, Ui.MUTED))
        setOnClickListener { editMission(m) }
    }

    private fun editMission(existing: Mission?) {
        val times = (existing?.times ?: listOf(MTime((1..7).toSet(), 18 * 60))).toMutableList()
        val view = Ui.column(this, 14).apply {
            val pad = Ui.dp(context, 24); setPadding(pad, Ui.dp(context, 8), pad, Ui.dp(context, 8))
        }
        val til = TextInputLayout(this).apply { hint = "O que é preciso fazer" }
        val name = TextInputEditText(til.context).apply {
            setText(existing?.name.orEmpty()); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        til.addView(name)
        view.addView(til, LinearLayout.LayoutParams(-1, -2))
        // Prova com foto (pedido do David, 17 dez): a missão só fica feita com uma foto aprovada pela IA.
        var photo = existing?.photo == true
        view.addView(W.switchRow(this, "Comprovar com foto (IA)", photo,
            sub = if (Gemini.ready(this)) "Só fica feita com uma foto tirada na hora e aprovada pela IA. A foto não fica guardada."
                else "Precisa da chave Gemini (Definições › Assistente). Sem ela, conta como sempre.") { photo = it })
        // Onde se faz (pedido do David, 18 dez): uma tarefa de casa não se faz fora de casa.
        var home = existing?.home == true
        view.addView(W.switchRow(this, "Só em casa", home, sub = "Fora de casa, os avisos e o ecrã inteiro esperam que chegues e contam a partir daí." +
                if (prefs.hasHome) "" else " Guarda primeiro a casa em Despertar › Definições matinais.") { home = it })
        // Passos de cada hora (pedido do David: não faz a mesma coisa duas vezes por dia).
        val timeSteps = times.map { it.steps.ifEmpty { existing?.steps.orEmpty() }.joinToString("\n") }.toMutableList()
        view.addView(Ui.text(this, "Cada hora tem os seus dias e os seus passos. Sem dias escolhidos, é só para hoje. " +
            "Cada passo feito dá +${Tasks.STEP_POINTS} pontos e a missão +${Tasks.MISSION_POINTS}.", 13f, Ui.MUTED))
        val list = Ui.column(this, 12)
        view.addView(list, LinearLayout.LayoutParams(-1, -2))

        fun fill() {
            list.removeAllViews()
            times.forEachIndexed { i, t ->
                list.addView(Ui.column(this, 6).apply {
                    background = Ui.round(Ui.CARD2, Ui.dp(context, 16).toFloat())
                    val pad = Ui.dp(context, 12); setPadding(pad, pad, pad, pad)
                    addView(Ui.row(context, 8).apply {
                        addView(Ui.text(context, "⏰ %02d:%02d".format(t.hour, t.min), 28f, bold = true).apply {
                            setOnClickListener {
                                val picker = MaterialTimePicker.Builder()
                                    .setTimeFormat(TimeFormat.CLOCK_24H).setHour(t.hour).setMinute(t.min)
                                    .setTitleText("Hora do aviso").build()
                                picker.addOnPositiveButtonClickListener {
                                    times[i] = times[i].copy(minute = picker.hour * 60 + picker.minute); fill()
                                }
                                picker.show(supportFragmentManager, "missao")
                            }
                        }, LinearLayout.LayoutParams(0, -2, 1f))
                        if (times.size > 1) addView(ImageView(context).apply {
                            setImageResource(R.drawable.ic_delete)
                            setColorFilter(Ui.MUTED)
                            contentDescription = "Tirar esta hora"
                            val p = Ui.dp(context, 8); setPadding(p, p, p, p)
                            setOnClickListener { times.removeAt(i); timeSteps.removeAt(i); fill() }
                        }, LinearLayout.LayoutParams(Ui.dp(context, 40), Ui.dp(context, 40)))
                    })
                    addView(ChipGroup(context).apply {
                        for (d in 1..7) addView(Chip(context).apply {
                            text = java.time.DayOfWeek.of(d).getDisplayName(TextStyle.SHORT, pt).take(3)
                            isCheckable = true; isChecked = d in times[i].days
                            setOnCheckedChangeListener { _, v ->
                                val cur = times[i].days
                                times[i] = times[i].copy(days = if (v) cur + d else cur - d)
                            }
                        })
                    })
                    val box = TextInputLayout(context).apply { hint = "Passos a esta hora (um por linha)" }
                    box.addView(TextInputEditText(box.context).apply {
                        setText(timeSteps[i])
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                        minLines = 2
                        addTextChangedListener(object : TextWatcher {
                            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                            override fun afterTextChanged(s: Editable?) { if (i < timeSteps.size) timeSteps[i] = s?.toString().orEmpty() }
                        })
                    })
                    addView(box, LinearLayout.LayoutParams(-1, -2))
                }, LinearLayout.LayoutParams(-1, -2))
            }
        }
        fill()
        view.addView(W.button(this, "Adicionar outra hora", R.drawable.ic_add, outlined = true) {
            times.add(MTime((1..7).toSet(), (times.lastOrNull()?.minute ?: 17 * 60) + 60)); timeSteps.add(""); fill()
        })

        val b = TDialog(this)
            .setTitle(if (existing == null) "Nova missão" else "Missão")
            .setView(ScrollView(this).apply { addView(view) })
            .setPositiveButton("Guardar") { _, _ ->
                val n = name.text?.toString()?.trim().orEmpty()
                if (n.isEmpty()) { toast("Escreve o nome da missão."); return@setPositiveButton }
                val lists = timeSteps.map { s -> s.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(12) }
                // Todas iguais: ficam como passos da missão. Diferentes: cada hora guarda os seus.
                val same = lists.distinct().size <= 1
                val clean = times.mapIndexed { i, it ->
                    it.copy(minute = it.minute.coerceIn(0, 24 * 60 - 1), steps = if (same) emptyList() else lists.getOrElse(i) { emptyList() })
                }.distinct()
                val once = if (clean.any { it.days.isEmpty() }) java.time.LocalDate.now().toString() else ""
                Tasks.save(this, Mission(existing?.id ?: prefs.newMissionId(), n, clean, once,
                    if (same) lists.firstOrNull().orEmpty() else emptyList(), photo = photo, urgent = existing?.urgent == true,
                    home = home))
                homeMissionSaved(home)
                render()
            }
            .setNegativeButton("Cancelar", null)
        if (existing != null) b.setNeutralButton("Apagar") { _, _ -> confirmDelete(existing) }
        b.show()
    }

    /** "7 h 32 min", "45 min" ou "2 dias e 3 h". */
    private fun untilText(at: LocalDateTime): String {
        val total = Duration.between(LocalDateTime.now(), at).toMinutes().coerceAtLeast(0) + 1
        val d = total / 1440; val h = (total % 1440) / 60; val m = total % 60
        return when {
            d > 0 -> "$d ${if (d == 1L) "dia" else "dias"}" + if (h > 0) " e $h h" else ""
            h > 0 -> "$h h $m min"
            else -> "$m min"
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (tab == TAB_DESPERTAR && alarmSection == 0) render()
            header.postDelayed(this, 60_000L)
        }
    }

    override fun onStart() {
        super.onStart()
        header.removeCallbacks(ticker)
        header.postDelayed(ticker, 60_000L)
    }

    override fun onStop() {
        header.removeCallbacks(ticker)
        super.onStop()
    }

    private fun dayName(at: LocalDateTime): String {
        val today = LocalDateTime.now().toLocalDate()
        return when (at.toLocalDate()) {
            today -> "Hoje"
            today.plusDays(1) -> "Amanhã"
            else -> at.dayOfWeek.getDisplayName(TextStyle.FULL, pt).replaceFirstChar { it.uppercase() }
        }
    }

    private fun daysText(days: Set<Int>): String = when {
        days.isEmpty() -> "Nenhum dia"
        days.size == 7 -> "Todos os dias"
        days == setOf(1, 2, 3, 4, 5) -> "Dias úteis"
        days == setOf(6, 7) -> "Fim de semana"
        else -> days.sorted().joinToString(" ") { java.time.DayOfWeek.of(it).getDisplayName(TextStyle.SHORT, pt).take(3) }
    }

    private fun alarmCard(a: AlarmDef) = W.card(this) {
        addView(Ui.row(context, 12).apply {
            val texts = Ui.column(context, 0)
            texts.addView(Ui.text(context, "%02d:%02d".format(a.hour, a.minute), 40f,
                if (a.enabled) Ui.TEXT else Ui.MUTED, bold = true))
            val at = Scheduler.next(a)
            if (at != null) texts.addView(Ui.text(context, "⏰ Toca daqui a ${untilText(at)}", 14f, Ui.OK, bold = true))
            texts.addView(Ui.text(context, listOf(a.label, daysText(a.days)).filter { it.isNotBlank() }.joinToString(" · "),
                14f, Ui.MUTED))
            addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            addView(MaterialSwitch(context).apply {
                isChecked = a.enabled
                setOnCheckedChangeListener { _, v -> prefs.saveAlarm(a.copy(enabled = v)); Scheduler.scheduleAlarm(context); render() }
            })
        })
    }.apply { setOnClickListener { editAlarm(a) } }

    private fun editAlarm(existing: AlarmDef?) {
        var a = existing ?: AlarmDef(prefs.newAlarmId(), 7, 0, setOf(1, 2, 3, 4, 5), true, "")
        val view = Ui.column(this, 14).apply {
            val pad = Ui.dp(context, 24); setPadding(pad, Ui.dp(context, 8), pad, 0)
        }
        val time = Ui.text(this, "%02d:%02d".format(a.hour, a.minute), 52f, bold = true).apply {
            gravity = Gravity.CENTER
            setOnClickListener {
                val picker = MaterialTimePicker.Builder()
                    .setTimeFormat(TimeFormat.CLOCK_24H).setHour(a.hour).setMinute(a.minute)
                    .setTitleText("Hora do alarme").build()
                picker.addOnPositiveButtonClickListener {
                    a = a.copy(hour = picker.hour, minute = picker.minute)
                    text = "%02d:%02d".format(a.hour, a.minute)
                }
                picker.show(supportFragmentManager, "hora")
            }
        }
        view.addView(time, LinearLayout.LayoutParams(-1, -2))
        view.addView(Ui.text(this, "Toca na hora para mudar", 13f, Ui.MUTED).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-1, -2))
        view.addView(ChipGroup(this).apply {
            for (d in 1..7) addView(Chip(context).apply {
                text = java.time.DayOfWeek.of(d).getDisplayName(TextStyle.SHORT, pt).take(3)
                isCheckable = true; isChecked = d in a.days
                setOnCheckedChangeListener { _, v -> a = a.copy(days = if (v) a.days + d else a.days - d) }
            })
        })
        val til = TextInputLayout(this).apply { hint = "Nome (opcional)" }
        val label = TextInputEditText(til.context).apply {
            setText(a.label); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        til.addView(label)
        view.addView(til, LinearLayout.LayoutParams(-1, -2))

        val b = TDialog(this)
            .setTitle(if (existing == null) "Novo despertador" else "Despertador")
            .setView(view)
            .setPositiveButton("Guardar") { _, _ ->
                prefs.saveAlarm(a.copy(label = label.text?.toString()?.trim().orEmpty(), enabled = true))
                Scheduler.scheduleAlarm(this); render()
            }
            .setNegativeButton("Cancelar", null)
        if (existing != null) b.setNeutralButton("Apagar") { _, _ ->
            prefs.deleteAlarm(existing.id); Scheduler.scheduleAlarm(this); render()
        }
        b.show()
    }

    // =====================================================================
    // Bloquear
    // =====================================================================

    private data class AppInfo(val pkg: String, val name: String, val icon: Drawable)
    private var appsCache: List<AppInfo>? = null
    private var filter = ""

    /** Chips de escolha única (usados nos limites). */
    private fun choices(options: List<Int>, selected: Int, label: (Int) -> String, pick: (Int) -> Unit) =
        ChipGroup(this).apply {
            isSingleSelection = true
            for (v in options) addView(Chip(context).apply {
                text = label(v); isCheckable = true; isChecked = v == selected
                setOnClickListener { pick(v); render() }
            })
        }

    /** Texto de uma mudança mais solta à espera de amanhã. */
    private fun tomorrowNote(key: String, label: (Int) -> String): String? =
        prefs.pending(key)?.let { "Amanhã passa a: ${label(it)}" }

    /** A VPN que fecha os sites das apps bloqueadas no navegador: um só interruptor (pedido do David, 22 dez). */
    private fun webCard(): View {
        val on = prefs.webBlock
        val dns = if (on) WebBlock.privateDnsName(this) else null
        return W.card(this) {
            tag = "sec:web"
            addView(W.switchRow(context, "VPN dos sites", on, sub = when {
                !on -> "Desligada. O Android Auto e o Tailscale ficam livres."
                dns != null -> "Ligada, mas o DNS privado (\"$dns\") não deixa fechar os sites: põe-o em Automático."
                else -> "Ligada: os sites das apps bloqueadas não abrem no navegador."
            }, help = HELP_WEB) { v ->
                if (v) startActivity(Intent(context, WebBlockActivity::class.java))
                else { prefs.webBlock = false; WebBlock.stop(context); render() }
            })
        }
    }

    /** Pausa obrigatória: no máximo X minutos seguidos nas apps marcadas, depois uma pausa. */
    private fun sessionCard(): View {
        val limit = prefs.sessionLimit
        val brk = prefs.sessionBreak
        val st = prefs.session
        val now = System.currentTimeMillis()
        val onBreak = limit > 0 && Session.onBreak(st, now)
        val summary = when {
            limit <= 0 -> "Desligada"
            onBreak -> "Até às ${BlockService.clock(st.breakUntil)}"
            else -> "Ao fim de $limit min"
        }
        return section("pausa", "Pausa obrigatória", summary, HELP_SESSION) { sessionBody(limit, brk, st, now) }
    }

    private fun LinearLayout.sessionBody(limit: Int, brk: Int, st: Session.State, now: Long) {
        addView(W.body(context, when {
            limit <= 0 -> "Desligada: podes ficar nas apps enquanto tiveres minutos."
            Session.onBreak(st, now) -> "Em pausa até às ${BlockService.clock(st.breakUntil)}."
            else -> "Agora: ${Session.current(st, now, brk) / 60_000L} de $limit min seguidos. Depois, pausa de $brk min."
        }, muted = true))
        addView(W.label(context, "Tempo seguido nas apps"))
        val lim = { v: Int -> if (v <= 0) "Desligada" else "$v min" }
        addView(choices(Session.LIMITS, limit, lim) { prefs.sessionLimit = it })
        tomorrowNote("sesLimit", lim)?.let { addView(W.body(context, it, muted = true).apply { textSize = 13f }) }
        if (limit > 0) {
            addView(W.label(context, "Pausa"))
            val b = { v: Int -> "$v min" }
            addView(choices(Session.BREAKS, brk, b) { prefs.sessionBreak = it })
            tomorrowNote("sesBreak", b)?.let { addView(W.body(context, it, muted = true).apply { textSize = 13f }) }
        }
    }

    private fun blockTab(): View {
        val page = W.page(this)
        page.addView(focusCard())
        val t = LocalTime.now()
        val night = BlockRules.isBlockedTime(t.hour, t.minute)
        val ready = BlockService.hasUsageAccess(this) && Settings.canDrawOverlays(this)
        page.addView(W.card(this, highlight = true) {
            val lockDown = ready && !prefs.incognito && !prefs.paused && !prefs.vacationToday && night
            addView(W.big(context, when {
                !ready -> "Desligado"
                prefs.incognito -> "Anónimo"
                prefs.paused -> "Em pausa"
                prefs.vacationToday -> "Férias"
                night -> "Lock Down"
                else -> "Livre"
            }, if (!ready || lockDown) Ui.ACCENT else Ui.TEXT, 34f).also { if (lockDown) Lang.keep(it) })
            addView(W.body(context, when {
                !ready -> "Faltam permissões: vai a Definições e ativa as que estão a vermelho."
                prefs.incognito -> "Modo anónimo: tudo desligado até às ${BlockService.clock(prefs.incognitoUntil)}."
                prefs.paused -> "Pausa de emergência. Volta ao normal sozinho."
                prefs.vacationToday -> if (night) "De férias: à noite as apps abrem, mas gastam minutos como num dia normal."
                    else "De férias: de dia as apps abrem sem gastar minutos."
                night -> "Até às 11:00 as apps escolhidas não abrem, nem com minutos."
                else -> "As apps escolhidas só abrem enquanto tiveres minutos (tens ${minutesText(prefs.bankMs)})."
            }, muted = true))
        })
        page.addView(W.card(this, padV = 12) {
            addView(W.switchRow(context, "Pausa consciente (10 s)", prefs.mindfulOn, help = HELP_MINDFUL) {
                prefs.mindfulOn = it; render()
            })
            if (prefs.resisted > 0) addView(W.body(context, "🛡️ Já resististe ${prefs.resisted} vezes", muted = true))
            addView(W.switchRow(context, "Temporizador discreto", prefs.timerPill, help = HELP_PILL) {
                prefs.timerPill = it; render()
            })
        })
        page.addView(sessionCard())
        page.addView(webCard())

        val til = TextInputLayout(this).apply { hint = "Procurar app" }
        val search = TextInputEditText(til.context).apply { setText(filter); setSingleLine() }
        til.addView(search)
        val list = Ui.column(this, 4)
        val n = prefs.blockedApps.size
        page.addView(section("apps", "Apps bloqueadas", if (n == 1) "1 app" else "$n apps",
            "Escolhe as apps a bloquear. Juntar uma app é imediato.\n\n" +
            "Tirar uma app da lista só conta passadas 24 horas, para não dar para desbloquear por impulso.\n\n" +
            "Das 11:00 às 22:00 abrem enquanto tiveres minutos (e o Duolingo feito). Das 22:00 às 11:00 ficam sempre fechadas.") {
            addView(til, LinearLayout.LayoutParams(-1, -2))
            addView(list)
        })

        fun fill(apps: List<AppInfo>) {
            list.removeAllViews()
            val blocked = prefs.blockedApps
            val pending = prefs.pendingRemovals.filterValues { it > System.currentTimeMillis() }
            val shown = apps.filter { filter.isBlank() || it.name.contains(filter, ignoreCase = true) }
                .sortedWith(compareBy({ it.pkg !in blocked && it.pkg !in pending }, { it.name.lowercase() }))
            for (app in shown) list.addView(appRow(app, app.pkg in blocked, pending[app.pkg]))
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { filter = s?.toString().orEmpty(); appsCache?.let { fill(it) } }
        })
        val cached = appsCache
        if (cached != null) fill(cached) else {
            list.addView(W.body(this, "A carregar apps…", muted = true))
            scope.launch {
                val apps = withContext(Dispatchers.Default) { loadApps() }
                appsCache = apps
                if (tab == TAB_BLOQUEAR) fill(apps)
            }
        }
        return page
    }

    private fun loadApps(): List<AppInfo> {
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { it !in BlockRules.NEVER_BLOCK }
            .mapNotNull { pkg ->
                try {
                    val info = pm.getApplicationInfo(pkg, 0)
                    AppInfo(pkg, pm.getApplicationLabel(info).toString(), pm.getApplicationIcon(info))
                } catch (_: Exception) { null }
            }
    }

    private fun appRow(app: AppInfo, on: Boolean, pendingUntil: Long?): View = Ui.row(this, 14).apply {
        setPadding(Ui.dp(context, 4), Ui.dp(context, 6), Ui.dp(context, 4), Ui.dp(context, 6))
        addView(ImageView(context).apply { setImageDrawable(app.icon) },
            LinearLayout.LayoutParams(Ui.dp(context, 40), Ui.dp(context, 40)))
        val texts = Ui.column(context, 0)
        texts.addView(Ui.text(context, app.name, 16f))
        when {
            pendingUntil != null -> {
                val h = ((pendingUntil - System.currentTimeMillis()) / 3_600_000L) + 1
                texts.addView(Ui.text(context, "Sai da lista daqui a $h h", 13f, Ui.ACCENT))
            }
            on -> texts.addView(Ui.text(context, "Bloqueada", 13f, Ui.OK))
        }
        addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        addView(MaterialSwitch(context).apply {
            isChecked = on || pendingUntil != null
            setOnCheckedChangeListener { _, v ->
                if (!v && on) {
                    TDialog(this@MainActivity)
                        .setTitle("Tirar ${app.name}?")
                        .setMessage("Continua bloqueada durante mais 24 horas. Depois disso fica livre.")
                        .setPositiveButton("Tirar") { _, _ -> prefs.setBlocked(app.pkg, false); render() }
                        .setNegativeButton("Manter") { _, _ -> render() }
                        .setOnCancelListener { render() }
                        .show()
                } else {
                    prefs.setBlocked(app.pkg, v); render()
                }
            }
        })
    }

    // =====================================================================
    // Definições
    // =====================================================================

    /** -1 = lista de categorias; 0… = a categoria aberta. */
    private var settingsSection = -1

    private data class Category(val icon: Int, val title: String, val summary: String, val warn: Boolean)

    private fun categories(): List<Category> {
        val missing = permissionRows().count { !it.second }
        val contact = prefs.contactNumber
        val v = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "?" }
        return listOf(
            Category(R.drawable.ic_lock, "Permissões",
                if (missing == 0) "Tudo ativo ✓" else "$missing por ativar", missing > 0),
            Category(R.drawable.ic_sos, "Emergência", when {
                contact.isNullOrBlank() -> "Sem pessoa de confiança"
                !Emergency.ready(prefs) -> "Falta o autenticador de ${prefs.contactName ?: contact}"
                else -> "Pessoa: ${prefs.contactName ?: contact}"
            }, !Emergency.ready(prefs)),
            Category(R.drawable.ic_fitness_center, "Treino",
                "Treino caseiro, Duolingo e agachamentos", false),
            Category(R.drawable.ic_task_alt, "Missões",
                if (prefs.missionPreHours == 0) "Sem avisos antes" else "Avisos a partir de ${prefs.missionPreHours} h antes", false),
            Category(R.drawable.ic_settings, "Atualizações",
                "LOCK Down $v (${Updater.currentVersion(this)})" + if (Updater.canInstall(this)) "" else " · falta permitir",
                !Updater.canInstall(this)),
            LinkHub.apps(this).let { apps ->
                val waiting = apps.count { it.waiting }
                Category(R.drawable.ic_link, "Ligações", when {
                    waiting > 0 -> "$waiting à espera de aceitares"
                    apps.none { it.on } -> "Nenhuma app ligada"
                    else -> apps.filter { it.on }.joinToString(", ") { it.name } + " ✓"
                }, waiting > 0)
            },
            Category(R.drawable.ic_delete, "Limpeza", "Apps que já não usas", false),
            Category(R.drawable.ic_chat, "Assistente", if (Gemini.ready(this)) "Chave Gemini guardada ✓"
                else "Falta a chave Gemini (grátis)", false),
            Checkup.summary(Checkup.items(this, healthInfo)).let { (s, bad) ->
                Category(R.drawable.ic_check, "Está tudo a funcionar?", s, bad)
            },
            Category(R.drawable.ic_timer, "Férias e modo anónimo", when {
                prefs.incognito -> "Anónimo até às ${BlockService.clock(prefs.incognitoUntil)}"
                prefs.vacationToday -> "De férias até ${prefs.vacationEnd?.let { "${it.dayOfMonth}/${it.monthValue}" } ?: "hoje"}"
                else -> "Férias: ${Vacation.usedUntil(prefs.vacationDays, java.time.LocalDate.now())} de ${Vacation.FREE_DAYS} dias usados"
            }, false),
            Category(R.drawable.ic_language, "Idioma · Language", Lang.name() + when (Lang.status) {
                Lang.Status.DOWNLOADING -> " · a transferir…"
                Lang.Status.ERROR -> " · falta transferir"
                else -> ""
            }, Lang.status == Lang.Status.ERROR),
        )
    }

    /** Chave do Gemini: o assistente e a verificação dos resumos da leitura usam-na. */
    private fun aiPage(page: LinearLayout) {
        page.addView(W.card(this) {
            val on = Gemini.ready(context)
            addView(W.statusDot(context, on, if (on) "Chave Gemini guardada" else "Sem chave Gemini",
                help = "O assistente (💬 lá em cima) e a verificação dos resumos da leitura usam o Gemini da Google.\n\n" +
                    "A chave é grátis: no Google AI Studio entra com a tua conta Google, carrega em \"Create API key\" e " +
                    "copia-a para aqui. Fica só neste telemóvel. O que escreves ao assistente e os resumos vão para a " +
                    "Google para ter resposta."))
            addView(W.button(context, "Abrir o Google AI Studio", outlined = true) {
                tryStart { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Gemini.KEY_URL))) }
            })
            val til = TextInputLayout(context).apply { hint = if (on) "Nova chave (para trocar)" else "Cola aqui a chave" }
            val k = TextInputEditText(til.context).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            til.addView(k)
            addView(til, LinearLayout.LayoutParams(-1, -2))
            addView(W.button(context, "Guardar chave") {
                val key = k.text?.toString()?.trim().orEmpty()
                if (key.length < 20) { toast("Isto não parece uma chave."); return@button }
                prefs.geminiKey = key; prefs.geminiModel = null
                toast("Chave guardada ✓"); render()
            })
            if (on) addView(W.button(context, "Apagar a chave", R.drawable.ic_delete, outlined = true) {
                prefs.geminiKey = ""; prefs.geminiModel = null; render()
            })
            addView(W.button(context, "Abrir o assistente", R.drawable.ic_chat, outlined = true) {
                startActivity(Intent(context, AssistantActivity::class.java))
            })
        })
    }

    private var cleanupCache: List<AppUse>? = null

    /** Apps que não abres há mais de 30 dias: tocar abre a página da app para a desinstalares. */
    private fun cleanupPage(page: LinearLayout) {
        val card = W.card(this) {}
        page.addView(card)
        val inner = card.getChildAt(0) as? LinearLayout ?: return
        val cached = cleanupCache
        if (cached == null) {
            inner.addView(W.body(this, "A ver as tuas apps…", muted = true))
            scope.launch {
                val apps = withContext(Dispatchers.Default) { try { Cleanup.load(this@MainActivity) } catch (_: Exception) { emptyList() } }
                cleanupCache = apps
                if (tab == TAB_DEFINICOES && settingsSection == SETTINGS_CLEAN) render()
            }
            return
        }
        val now = System.currentTimeMillis()
        val unused = Cleanup.unused(cached, now)
        if (unused.isEmpty()) {
            inner.addView(W.statusDot(this, true, "Usaste todas as tuas apps no último mês ✓"))
            return
        }
        inner.addView(W.body(this, "${unused.size} apps sem uso há mais de ${Cleanup.DAYS} dias · " +
            "${Cleanup.size(unused.sumOf { it.bytes })} no total. Toca numa para a desinstalar.", muted = true))
        for (a in unused) inner.addView(Ui.row(this, 12).apply {
            setPadding(0, Ui.dp(context, 8), 0, Ui.dp(context, 8))
            addView(ImageView(context).apply {
                try { setImageDrawable(packageManager.getApplicationIcon(a.pkg)) } catch (_: Exception) {}
            }, LinearLayout.LayoutParams(Ui.dp(context, 36), Ui.dp(context, 36)))
            val texts = Ui.column(context, 2)
            texts.addView(Ui.text(context, a.name, 16f, bold = true))
            texts.addView(Ui.text(context, "${Cleanup.ago(a.lastUsed, now)} · ${Cleanup.size(a.bytes)}", 13f, Ui.MUTED))
            addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            setOnClickListener {
                cleanupCache = null // ao voltar, volta a ver
                tryStart { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.pkg}"))) }
            }
        })
    }

    private fun openSettings(section: Int) {
        settingsSection = section
        tab = TAB_DEFINICOES
        nav.selectedItemId = TAB_DEFINICOES
        render()
    }

    private fun linksPage(page: LinearLayout) {
        devicesSection(page)
        val apps = LinkHub.apps(this).sortedBy { if (it.waiting) 0 else if (it.on) 1 else 2 }
        if (apps.isEmpty()) page.addView(W.card(this) {
            addView(W.body(context, "Ainda nenhuma app está ligada."))
            addView(W.body(context, "Quando a Rota Curva (ou outra app tua) mandar uma viagem, aparece aqui para aceitares.",
                muted = true).apply { textSize = 13f })
        })
        val fmt = java.time.format.DateTimeFormatter.ofPattern("d/M HH:mm")
        for (a in apps) page.addView(W.card(this, highlight = a.waiting) {
            val types = a.types.mapNotNull { Links.type(it) }
            addView(Ui.text(context, "${types.firstOrNull()?.emoji ?: "🔗"} ${a.name}", 18f, bold = true))
            addView(W.statusDot(context, a.on, when {
                a.waiting -> "À espera que aceites"
                a.on -> "Ligada"
                else -> "Desligada"
            }))
            if (types.isNotEmpty()) addView(W.body(context, types.joinToString("\n") {
                "${it.name}: ${it.perHour} pontos por hora"
            }, muted = true).apply { textSize = 13f })
            if (a.points > 0) addView(W.body(context, "Já te deu ${a.points} pontos" + if (a.last > 0) " · última: " +
                java.time.Instant.ofEpochMilli(a.last).atZone(java.time.ZoneId.systemDefault()).format(fmt) else "",
                muted = true).apply { textSize = 13f })
            // Os dispositivos do relé só mandam viagens: o sono nunca sai do telemóvel.
            if (!a.pkg.startsWith(RelayHub.PKG_PREFIX)) {
                addView(W.body(context, if (a.waiting) "Se aceitares, também pode saber quantas horas dormiste na última noite."
                    else "Enquanto estiver ligada, também pode saber quantas horas dormiste na última noite.", muted = true)
                    .apply { textSize = 13f })
                if (a.on && HealthSync.available(context) && !sleepConnected)
                    addView(W.button(context, "Ler o sono da Fitbit", outlined = true) { requestHealth() })
            }
            if (a.waiting) {
                val n = LinkHub.waitingReports(context, a.pkg).size
                val pts = LinkHub.waitingPoints(context, a.pkg)
                if (n > 0) addView(W.body(context, "$n à espera: +$pts pontos quando aceitares."))
                addView(W.button(context, "Aceitar", R.drawable.ic_check) {
                    val got = LinkHub.accept(context, a.pkg)
                    toast(if (got > 0) "${a.name} ligada: +$got pontos" else "${a.name} ligada")
                    render()
                })
                addView(W.button(context, "Recusar", outlined = true) { LinkHub.remove(context, a.pkg); render() })
            } else {
                addView(W.switchRow(context, "Dar pontos", a.on) { on -> LinkHub.setOn(context, a.pkg, on); render() })
                addView(W.button(context, "Remover", R.drawable.ic_delete, outlined = true) {
                    TDialog(this@MainActivity)
                        .setTitle("Remover ${a.name}?")
                        .setMessage("Os pontos que já te deu ficam. Se voltar a mandar alguma coisa, aparece aqui para aceitares outra vez.")
                        .setPositiveButton("Remover") { _, _ -> LinkHub.remove(this@MainActivity, a.pkg); render() }
                        .setNegativeButton("Cancelar", null)
                        .show()
                })
            }
        })
        page.addView(W.card(this) {
            addView(W.label(context, "O que conta"))
            for (t in Links.TYPES) addView(W.body(context, "${t.emoji} ${t.name}: ${t.pointsPerMin} pontos por minuto em andamento " +
                "(${t.perHour} por hora), até ${t.maxMinPerDay / 60} h por dia."))
        })
    }

    /** Outros dispositivos teus (ex.: a Rota Curva num tablet): código ld1 com QR, lista e "Desligar todos". */
    private fun devicesSection(page: LinearLayout) {
        val pair = RelayHub.pairing(this)
        val devs = RelayHub.devices(this)
        page.addView(section("def:dispositivos", "Outros dispositivos teus",
            if (pair == null) "Nenhum" else if (devs.isEmpty()) "À espera" else "${devs.size}", HELP_DEVICES) {
            if (pair == null) {
                addView(W.body(context, "Para a Rota Curva noutro telemóvel ou num tablet também dar pontos aqui.", muted = true))
                addView(W.button(context, "Ligar outro dispositivo", R.drawable.ic_link) {
                    showPairing(RelayHub.pairing(this@MainActivity, create = true)!!); render()
                })
                return@section
            }
            val fmt = java.time.format.DateTimeFormatter.ofPattern("d/M HH:mm")
            if (devs.isEmpty()) addView(W.body(context, "Ainda nenhum mandou nada. Lê o código no outro dispositivo.", muted = true))
            for ((name, last) in devs) addView(W.statusDot(context, !LinkHub.remoteOff(context, RelayHub.PKG_PREFIX + name),
                "$name · " + java.time.Instant.ofEpochMilli(last).atZone(java.time.ZoneId.systemDefault()).format(fmt)))
            // Diagnóstico do relé (pedido do David, 17 dez): o que veio do ntfy.sh na última vez.
            val diag = W.body(context, RelayHub.lastCheck(context)?.text() ?: "Ainda não verifiquei.", muted = true)
            addView(diag)
            addView(W.button(context, "Verificar agora", R.drawable.ic_check, outlined = true) {
                diag.text = "A verificar…"
                scope.launch {
                    val r = withContext(Dispatchers.IO) { RelayHub.check(this@MainActivity) }
                    if (r == null) { diag.text = "Já estou a verificar. Tenta daqui a uns segundos."; return@launch }
                    toast(r.result())
                    render()
                }
            })
            addView(W.button(context, "Mostrar o código", R.drawable.ic_link, outlined = true) { showPairing(pair) })
            addView(W.button(context, "Desligar todos", R.drawable.ic_delete, outlined = true) {
                TDialog(this@MainActivity)
                    .setTitle("Desligar todos os dispositivos?")
                    .setMessage("Faço um código novo: os dispositivos que estavam ligados deixam logo de conseguir dar pontos. " +
                        "Os pontos que já deram ficam.")
                    .setPositiveButton("Desligar todos") { _, _ -> RelayHub.reset(this@MainActivity); toast("Feito. Código novo pronto."); render() }
                    .setNegativeButton("Cancelar", null)
                    .show()
            })
        })
    }

    /** QR e texto do código (sem capturas de ecrã: quem o tiver pode dar-te pontos). */
    private fun showPairing(pair: Relay.Pairing) {
        val size = Ui.dp(this, 240)
        val col = Ui.column(this, 12).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(Ui.dp(context, 24), Ui.dp(context, 12), Ui.dp(context, 24), 0)
            addView(ImageView(context).apply { setImageBitmap(Emergency.qr(pair.code, size)) }, LinearLayout.LayoutParams(size, size))
            addView(Ui.text(context, pair.code, 12f, Ui.MUTED).apply { setTextIsSelectable(true) }, LinearLayout.LayoutParams(-1, -2))
            addView(Ui.text(context, "Na Rota Curva: Definições › Ligações › ler o QR ou colar o código. " +
                "Não mostres este código a mais ninguém.", 14f), LinearLayout.LayoutParams(-1, -2))
        }
        val d = TDialog(this)
            .setTitle("Ligar outro dispositivo")
            .setView(col)
            .setPositiveButton("Copiar o código") { _, _ ->
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Código LOCK Down", pair.code))
                toast("Código copiado")
            }
            .setNegativeButton("Fechar", null)
            .create()
        d.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        d.show()
    }

    /** Definições › Está tudo a funcionar?: cada fonte a verde, amarelo, vermelho ou cinzento. */
    private fun checkPage(page: LinearLayout) {
        val items = Checkup.items(this, healthInfo)
        val (summary, bad) = Checkup.summary(items)
        page.addView(W.statusDot(this, !bad, summary))
        page.addView(W.card(this) {
            items.forEach { item ->
                addView(Ui.row(context, 12).apply {
                    gravity = android.view.Gravity.TOP
                    setPadding(0, Ui.dp(context, 6), 0, Ui.dp(context, 6))
                    addView(Ui.text(context, "●", 18f, when (item.state) {
                        Checkup.State.OK -> Ui.OK
                        Checkup.State.WARN -> WARN
                        Checkup.State.BAD -> Ui.ACCENT
                        Checkup.State.OFF -> Ui.MUTED
                    }))
                    addView(Ui.column(context, 2).apply {
                        addView(Ui.text(context, item.title, 16f, bold = true))
                        addView(Ui.text(context, item.detail, 13f, Ui.MUTED))
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    val fix = item.fix
                    if (fix != null && item.state != Checkup.State.OK) {
                        addView(W.button(context, item.fixLabel, outlined = true) { applyFix(fix) }.apply {
                            minHeight = Ui.dp(context, 36); minimumHeight = Ui.dp(context, 36)
                            insetTop = 0; insetBottom = 0
                        }, LinearLayout.LayoutParams(-2, -2))
                    }
                })
            }
        })
        page.addView(W.button(this, "Ver outra vez", outlined = true) {
            refreshHealthState()
            render()
            toast("Verificado agora")
        })
    }

    /** Dias escolhidos para as próximas férias (antes de carregar em Começar). */
    private var vacationPick = 7

    /** Definições › Férias e modo anónimo (pedido do David, 17 dez). */
    private var langStatus: TextView? = null
    private val langListener: () -> Unit = {
        langStatus?.let { if (it.isAttachedToWindow) it.text = langStatusText() }
    }

    private fun langStatusText(): String = when (Lang.status) {
        Lang.Status.OFF -> "A app está no original, em português."
        Lang.Status.DOWNLOADING -> "A transferir ${Lang.name()} (cerca de 30 MB, só uma vez)…"
        Lang.Status.ERROR -> "Não consegui transferir ${Lang.name()}. Liga a internet e toca em Tentar outra vez."
        Lang.Status.READY -> Lang.progress().let { (done, all) ->
            if (done < all) "A traduzir a app: $done de $all frases…" else "Pronto ✓ A tradução é feita no telemóvel, sem internet."
        }
    }

    /** Escolher a língua da app. Os nomes das línguas ficam sempre na própria língua. */
    private fun languagePage(page: LinearLayout) {
        page.addView(W.card(this) {
            for (o in Lang.OPTIONS) {
                val on = o.code == Lang.code
                addView(Lang.keep(W.button(context, (if (on) "✓  " else "") + o.name, outlined = !on) {
                    if (o.code == Lang.code) return@button
                    Lang.set(this@MainActivity, o.code)
                    recreate()
                }))
            }
        })
        page.addView(W.card(this) {
            addView(W.body(context, langStatusText(), muted = true).also { langStatus = it })
            if (Lang.status == Lang.Status.ERROR) addView(W.button(context, "Tentar outra vez", outlined = true) {
                Lang.retry(); render()
            })
            if (Lang.code != "pt") addView(W.body(context, "A tradução é automática: algumas frases podem ficar estranhas. " +
                "O assistente responde nesta língua.", muted = true))
        })
    }

    private fun vacationPage(page: LinearLayout) {
        val today = java.time.LocalDate.now()
        val used = Vacation.usedUntil(prefs.vacationDays, today)
        page.addView(W.card(this) {
            addView(W.title(context, "Modo férias", "Escolhes quantos dias. Nas férias não ganhas nem perdes pontos, não há " +
                "missões, Duolingo nem avisos, e as sequências não se perdem. De dia as apps abrem sem gastar minutos; das " +
                "22h às 11h também abrem, mas gastam minutos. Os despertadores continuam (desliga-os se quiseres).\n\n" +
                "Até ${Vacation.FREE_DAYS} dias por ano é grátis. Cada dia a mais custa ${Vacation.COST} pontos."))
            if (prefs.vacationToday) {
                val end = prefs.vacationEnd
                addView(W.statusDot(context, true, "De férias até " + (end?.let { "${it.dayOfMonth}/${it.monthValue}" } ?: "hoje")))
                addView(W.body(context, "$used de ${Vacation.FREE_DAYS} dias grátis usados este ano.", muted = true))
                addView(W.button(context, "Acabar as férias", outlined = true) {
                    TDialog(this@MainActivity).setTitle("Acabar as férias agora?")
                        .setMessage("Tudo volta ao normal já. Hoje e os dias que faltavam não contam.")
                        .setPositiveButton("Acabar") { _, _ -> prefs.endVacation(); render() }
                        .setNegativeButton("Cancelar", null).show()
                })
            } else {
                val days = vacationPick
                val cost0 = Vacation.costOf(prefs.vacationDays, today, days)
                addView(W.stepper(context, "Dias", "$days",
                    { vacationPick = (days - 1).coerceAtLeast(1); render() },
                    { vacationPick = (days + 1).coerceAtMost(Vacation.MAX_DAYS); render() }))
                addView(W.body(context, "$used de ${Vacation.FREE_DAYS} dias grátis usados este ano." +
                    if (cost0 > 0) " Estas custam $cost0 pontos." else "", muted = true))
                addView(W.button(context, "Começar férias hoje") {
                    val cost = Vacation.costOf(prefs.vacationDays, today, days)
                    TDialog(this@MainActivity).setTitle("Férias de $days dias?")
                        .setMessage("A partir de hoje." + if (cost > 0) " Custa $cost pontos (passas as 2 semanas do ano)." else "")
                        .setPositiveButton("Começar") { _, _ -> prefs.startVacation(days); render() }
                        .setNegativeButton("Cancelar", null).show()
                })
            }
        })
        page.addView(W.card(this) {
            addView(W.title(context, "Modo anónimo", "${Incognito.HOURS} h com a app toda desligada: nada bloqueia, nada " +
                "avisa, nada toca (nem o despertador) e os pontos não contam. Uma vez por semana (segunda a domingo)."))
            when {
                prefs.incognito -> {
                    addView(W.statusDot(context, true, "Ligado até às ${BlockService.clock(prefs.incognitoUntil)}"))
                    addView(W.button(context, "Acabar já", outlined = true) { prefs.endIncognito(); render() })
                }
                !prefs.canUseIncognito() -> addView(W.body(context, "Já usaste esta semana. Volta a dar na segunda.", muted = true))
                else -> addView(W.button(context, "Ligar ${Incognito.HOURS} h") {
                    TDialog(this@MainActivity).setTitle("Modo anónimo durante ${Incognito.HOURS} h?")
                        .setMessage("Só dá uma vez por semana. Mesmo que acabes antes, conta como usado.")
                        .setPositiveButton("Ligar") { _, _ -> prefs.startIncognito(); render() }
                        .setNegativeButton("Cancelar", null).show()
                })
            }
        })
    }

    private fun applyFix(fix: Checkup.Fix) = tryStart {
        val pkg = Uri.parse("package:$packageName")
        when (fix) {
            Checkup.Fix.USAGE -> startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, pkg))
            Checkup.Fix.OVERLAY -> startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg))
            Checkup.Fix.NOTIFS -> startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            Checkup.Fix.EXACT -> startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg))
            Checkup.Fix.FULLSCREEN -> if (Build.VERSION.SDK_INT >= 34)
                startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg))
            Checkup.Fix.BATTERY -> {
                @Suppress("BatteryLife")
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg))
            }
            Checkup.Fix.LOCATION -> requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION_CHECK)
            Checkup.Fix.BG_LOCATION -> requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_BG_LOCATION)
            Checkup.Fix.LOCATION_ON -> startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            Checkup.Fix.HEALTH -> requestHealth()
            Checkup.Fix.HEALTH_INSTALL -> startActivity(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS))
            Checkup.Fix.GYM_PLACE -> { sectionOpen["def:ginasio"] = true; openSettings(2) }
            Checkup.Fix.GEMINI -> openSettings(SETTINGS_AI)
            Checkup.Fix.INSTALL_UPDATES -> startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkg))
            Checkup.Fix.DUOLINGO_INSTALL -> startActivity(Intent(Intent.ACTION_VIEW,
                Uri.parse("market://details?id=${Duolingo.PACKAGE}")))
            Checkup.Fix.LINKS -> openSettings(SETTINGS_LINKS)
        }
    }

    private fun settingsTab(): View {
        val page = W.page(this)
        if (settingsSection < 0) {
            // Presente de boas-vindas (pedido do David): resgata-se uma vez e desaparece.
            if (!prefs.giftTaken) page.addView(W.card(this, highlight = true) {
                addView(Ui.row(context, 12).apply {
                    addView(Ui.column(context, 2).apply {
                        addView(Ui.text(context, "Presente", 18f, bold = true))
                        addView(Ui.text(context, "$GIFT_POINTS pontos = ${GIFT_POINTS / 10} min, uma vez só", 14f, Ui.MUTED))
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(W.button(context, "Resgatar") {
                        if (prefs.takeGift(GIFT_POINTS)) toast("+$GIFT_POINTS pontos. Bom proveito!")
                        render()
                    }, LinearLayout.LayoutParams(-2, -2))
                })
            })
            val cats = categories()
            // Verificação geral por cima de tudo (pedido do David: saber se cada fonte de pontos funciona).
            cats[SETTINGS_CHECK].let { c ->
                page.addView(W.card(this, highlight = c.warn) {
                    addView(Ui.row(context, 14).apply {
                        addView(ImageView(context).apply {
                            setImageResource(c.icon)
                            setColorFilter(if (c.warn) Ui.ACCENT else Ui.OK)
                        }, LinearLayout.LayoutParams(Ui.dp(context, 26), Ui.dp(context, 26)))
                        val texts = Ui.column(context, 2)
                        texts.addView(Ui.text(context, c.title, 18f, bold = true))
                        texts.addView(Ui.text(context, c.summary, 14f, if (c.warn) Ui.ACCENT else Ui.OK))
                        addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
                        addView(Ui.text(context, "›", 26f, Ui.MUTED))
                        setOnClickListener { settingsSection = SETTINGS_CHECK; render() }
                    })
                })
            }
            page.addView(W.card(this) {
                cats.forEachIndexed { i, c ->
                    if (i == SETTINGS_CHECK) return@forEachIndexed
                    addView(Ui.row(context, 14).apply {
                        setPadding(0, Ui.dp(context, 8), 0, Ui.dp(context, 8))
                        addView(ImageView(context).apply {
                            setImageResource(c.icon)
                            setColorFilter(if (c.warn) Ui.ACCENT else Ui.TEXT)
                        }, LinearLayout.LayoutParams(Ui.dp(context, 26), Ui.dp(context, 26)))
                        val texts = Ui.column(context, 2)
                        texts.addView(Ui.text(context, c.title, 18f, bold = true))
                        texts.addView(Ui.text(context, c.summary, 14f, if (c.warn) Ui.ACCENT else Ui.MUTED))
                        addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
                        addView(Ui.text(context, "›", 26f, Ui.MUTED))
                        setOnClickListener { settingsSection = i; render() }
                    })
                }
            })
            return page
        }
        page.addView(Ui.text(this, "‹  Definições", 16f, Ui.ACCENT, bold = true).apply {
            setPadding(0, Ui.dp(context, 4), 0, Ui.dp(context, 4))
            setOnClickListener { settingsSection = -1; render() }
        })
        page.addView(W.title(this, categories()[settingsSection].title, when (settingsSection) {
            0 -> HELP_PERMS
            SETTINGS_LINKS -> HELP_LINKS
            SETTINGS_CHECK -> HELP_CHECK
            else -> null
        }))
        when (settingsSection) {
            SETTINGS_CHECK -> checkPage(page)
            SETTINGS_VACATION -> vacationPage(page)
            SETTINGS_LANG -> languagePage(page)
            SETTINGS_LINKS -> linksPage(page)
            SETTINGS_CLEAN -> cleanupPage(page)
            SETTINGS_AI -> aiPage(page)
            3 -> {
                page.addView(section("def:avisos", "Avisos antes",
                    if (prefs.missionPreHours == 0) "Desligados" else "${prefs.missionPreHours} h antes") {
                    addView(W.stepper(context, "Avisar antes (horas)", "${prefs.missionPreHours}",
                        { prefs.missionPreHours -= 1; Reminders.scheduleNext(context); render() },
                        { prefs.missionPreHours += 1; Reminders.scheduleNext(context); render() },
                        help = "Quantas horas antes de cada missão começam os avisos, de hora a hora. " +
                            "Ex.: 3 = avisos 3 h, 2 h e 1 h antes. 0 = sem avisos antes."))
                    addView(W.body(context, "Depois da hora: de 30 em 30 min durante 2 h, depois de 5 em 5 min até " +
                        "carregares em Feito (ou até à hora de deitar).", muted = true).apply { textSize = 13f })
                })
                page.addView(section("def:agua", "Água", if (prefs.waterOn) "Ligada" else "Desligada") {
                    addView(W.switchRow(context, "Lembretes de água", prefs.waterOn, help = "De ${Water.EVERY_MIN} em " +
                        "${Water.EVERY_MIN} minutos, desde que acordas até 1 h antes de deitar, até chegares a ${Water.GOAL} " +
                        "copos. Cada copo dá +${Water.POINTS} pontos (\"Bebi\" no aviso ou \"+1 copo\" nas Missões).") {
                        prefs.waterOn = it; if (!it) Habits.cancelWater(context); render()
                    })
                })
                page.addView(section("def:ecra", "Ecrã inteiro", Overdue.delayText(prefs.coverDelay), HELP_COVER) {
                    addView(W.body(context, if (prefs.coverDelay < 0) "Desligado." else
                        "Uma missão por fazer tapa o telemóvel ${Overdue.delayText(prefs.coverDelay).lowercase()} " +
                            "da hora dela, até a marcares como feita.", muted = true))
                    addView(choices(Overdue.DELAYS, prefs.coverDelay, Overdue::delayText) { prefs.coverDelay = it })
                    tomorrowNote("coverDelay", Overdue::delayText)?.let {
                        addView(W.body(context, it, muted = true).apply { textSize = 13f })
                    }
                })
            }
            0 -> permissionsSections(page)
            1 -> {
                page.addView(section("def:pessoa", "Pessoa de confiança",
                    if (Emergency.ready(prefs)) prefs.contactName ?: prefs.contactNumber else "Por ligar",
                    openByDefault = !Emergency.ready(prefs)) {
                    val has = !prefs.contactNumber.isNullOrBlank()
                    val ready = Emergency.ready(prefs)
                    val who = prefs.contactName ?: prefs.contactNumber
                    addView(W.statusDot(context, ready,
                        when {
                            ready -> "Pessoa de confiança: $who"
                            has -> "Falta ligar o autenticador de $who"
                            else -> "Sem pessoa de confiança"
                        },
                        help = "A tua pessoa de confiança tem os códigos de emergência no autenticador dela " +
                            "(Google Authenticator ou outro), ligado uma vez com um QR. Tu nunca os vês.\n\n" +
                            "Com um código, o alarme e o bloqueio ficam em pausa durante 1 hora. O botão de SMS só " +
                            "a avisa de que precisas.\n\nPara mudar de pessoa também precisas de um código."))
                    addView(W.button(context, when {
                        ready -> "Mudar pessoa (precisa de código)"
                        has -> "Ligar autenticador"
                        else -> "Escolher pessoa"
                    }, outlined = ready) {
                        startActivity(Intent(context, EmergencyActivity::class.java).putExtra(EmergencyActivity.EXTRA_CHANGE_CONTACT, true))
                    })
                    if (ready) addView(W.button(context, "Pedir pausa de emergência", R.drawable.ic_sos, outlined = true) {
                        startActivity(Intent(context, EmergencyActivity::class.java))
                    })
                })

            }
            2 -> {
                page.addView(W.card(this, padV = 8) {
                    addView(W.switchRow(context, "Avisar quando recebo pontos", prefs.pointsNoticeOn,
                        help = "Uma notificação com os pontos que entraram e o saldo. Vai-se atualizando (não enche a " +
                            "barra) e não aparece com o LOCK Down aberto.") { prefs.pointsNoticeOn = it })
                })
                autoSections(page)
                page.addView(goodAppsSection())
                page.addView(section("def:caseiro", "Treino caseiro", "${prefs.boxingMinutes} min · ${prefs.pushUps} flexões",
                    "Os exercícios que aparecem no botão \"Começar treino\" do separador Treino. Mais exercício = mais " +
                        "calorias = mais pontos.") {
                    addView(W.stepper(context, "Shadow boxing (min)", "${prefs.boxingMinutes}",
                        { prefs.boxingMinutes -= 1; render() }, { prefs.boxingMinutes += 1; render() }))
                    addView(W.stepper(context, "Flexões", "${prefs.pushUps}", { prefs.pushUps -= 10; render() }, { prefs.pushUps += 10; render() }))
                    addView(W.stepper(context, "Abdominais", "${prefs.sitUps}", { prefs.sitUps -= 10; render() }, { prefs.sitUps += 10; render() }))
                    addView(W.stepper(context, "Agachamentos", "${prefs.homeSquats}",
                        { prefs.homeSquats -= 10; render() }, { prefs.homeSquats += 10; render() }))
                })
                page.addView(section("def:duo", "Duolingo", if (prefs.duolingoOn) "${prefs.duolingoMinutes} min por dia" else "Desligado",
                    "Minutos de Duolingo por dia antes de as apps bloqueadas abrirem. Uma lição são cerca de 2 a 3 minutos.\n\n" +
                        "Mudar os minutos conta logo, até um mínimo de ${prefs.DUO_MIN}. Abaixo disso pergunta se queres desligar, e desligar só conta amanhã.") {
                    addView(W.stepper(context, "Minutos por dia", if (prefs.duolingoOn) "${prefs.duolingoMinutes}" else "não",
                        {
                            // Um "−" a mais no mínimo desligava o Duolingo sem dar por isso: agora pergunta.
                            if (prefs.duolingoMinutes > prefs.DUO_MIN) { prefs.duolingoMinutes -= 1; render() }
                            else if (prefs.duolingoOn) confirmDuolingoOff()
                        },
                        { prefs.duolingoMinutes = if (prefs.duolingoOn) prefs.duolingoMinutes + 1 else 10; render() }))
                    prefs.pendingDuolingo()?.let {
                        addView(W.body(context, "A partir de amanhã: ${if (it == 0) "desligado" else "$it min"}. Carrega no + para manter.",
                            muted = true).apply { textSize = 13f })
                    }
                })
                page.addView(section("def:agach", "Agachamentos do alarme", "${prefs.squatDepthCm} cm") {
                    addView(W.stepper(context, "Profundidade mínima", "${prefs.squatDepthCm} cm",
                        { prefs.squatDepthCm -= 5; render() }, { prefs.squatDepthCm += 5; render() },
                        help = "Quanto tens de descer em cada agachamento para contar. Se não contarem bem, baixa a " +
                            "profundidade e experimenta em Despertar › Desafios › Testar agachamentos."))
                })

            }
            else -> {
                Crash.last(this)?.let { err ->
                    page.addView(section("def:erro", "Último erro", err.lines().getOrNull(1)?.take(16)) {
                        addView(W.body(context, err.lines().take(4).joinToString("\n"), muted = true))
                        addView(W.button(context, "Copiar o erro", outlined = true) { Crash.copy(context, err); toast("Erro copiado.") })
                    })
                }
                page.addView(W.card(this) {
                    val v = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "?" }
                    addView(W.body(context, "LOCK Down $v (${Updater.currentVersion(context)})"))
                    if (!Updater.canInstall(context)) {
                        addView(W.statusDot(context, false, "Atualizar sozinha",
                            help = "Permite que o LOCK Down instale apps, para se atualizar sozinho com a versão nova " +
                                "do GitHub. Verifica de 6 em 6 horas."))
                        addView(W.button(context, "Permitir") {
                            tryStart { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }
                        })
                    } else {
                        addView(W.statusDot(context, true, "Atualiza sozinha (verifica de 6 em 6 h)"))
                    }
                    addView(W.button(context, "Procurar atualização agora", outlined = true) {
                        toast("A procurar…")
                        scope.launch {
                            toast(when (val r = Updater.check(this@MainActivity, force = true)) {
                                Updater.Result.UpToDate -> "Já tens a versão mais recente."
                                Updater.Result.NoPermission -> "Falta permitir instalar apps (botão acima)."
                                is Updater.Result.Installing -> "A instalar a versão ${r.version}…"
                                is Updater.Result.Failed -> "Não consegui: ${r.why}"
                                Updater.Result.Skipped -> "Agora não (há um alarme a tocar)."
                            })
                        }
                    })
                })
            }
        }
        return page
    }

    private fun permissionRows(): List<Triple<String, Boolean, () -> Unit>> {
        val context = this
        val nm = getSystemService(NotificationManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        return listOf(
            Triple("Proteção: sem \"Forçar paragem\" nem desinstalar", Protection.isActive(context)) {
                startActivity(Protection.enableIntent(context))
            },
            Triple("Notificações", nm.areNotificationsEnabled()) {
                startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            },
            Triple("Acesso de utilização", BlockService.hasUsageAccess(context)) {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName")))
            },
            Triple("Sobrepor a outras apps", Settings.canDrawOverlays(context)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            },
            Triple("Alarmes exatos", Scheduler.canScheduleExact(context)) {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            },
            Triple("Alarme em ecrã inteiro", Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent()) {
                if (Build.VERSION.SDK_INT >= 34) startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
            },
            Triple("Instalar atualizações", Updater.canInstall(context)) {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            },
            Triple("Bateria sem restrições", pm.isIgnoringBatteryOptimizations(packageName)) {
                @Suppress("BatteryLife")
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            },
        ) + listOfNotNull(
            if (prefs.photoOn) Triple("Câmara (desafio da foto)", PhotoStore.hasCamera(context)) {
                requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            } else null,
            if (prefs.dndOn) Triple("Não incomodar à noite", Night.hasDndAccess(context)) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            } else null,
        )
    }

    /** Permissões: as que faltam abertas por cima; as que já estão ativas numa secção fechada. */
    private fun permissionsSections(page: LinearLayout) {
        val rows = permissionRows()
        val missing = rows.filter { !it.second }
        val ok = rows.filter { it.second }
        if (missing.isNotEmpty()) page.addView(section("def:perm-falta", "Por ativar", "${missing.size}", openByDefault = true) {
            for ((label, _, fix) in missing) addView(Ui.row(context, 10).apply {
                addView(W.statusDot(context, false, label), LinearLayout.LayoutParams(0, -2, 1f))
                addView(MaterialButton(context).apply {
                    text = "Ativar"; isAllCaps = false; setOnClickListener { tryStart(fix) }
                })
            })
        })
        page.addView(section("def:perm-ok", "Ativas", "${ok.size} de ${rows.size}") {
            for ((label, _, _) in ok) addView(W.statusDot(context, true, label))
        })
    }

    private fun tryStart(fix: () -> Unit) {
        try { fix() } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_HEALTH) refreshHealthState()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_LOCATION -> if (Gym.hasForeground(this)) saveGym()
            REQ_LOCATION_GYM_ON -> if (Gym.hasForeground(this)) gymOn()
            REQ_LOCATION_CHECK -> render()
            REQ_LOCATION_HOME -> if (Gym.hasForeground(this)) saveHome()
            REQ_BG_LOCATION -> { Gym.register(this); HomePresence.register(this); render() }
            REQ_CAMERA -> render()
        }
    }

    companion object {
        const val EXTRA_TAB = "tab"
        const val TAB_DESPERTAR = 1
        const val TAB_BLOQUEAR = 2
        const val TAB_TREINO = 3
        const val TAB_DEFINICOES = 4
        const val TAB_MISSOES = 5
        const val EXTRA_SECTION = "section"
        /** Secção (chave de [section]) a abrir e mostrar: o assistente leva-te lá. */
        const val EXTRA_FOCUS = "focar"
        /** Definições › Ligações (a 6.ª categoria). */
        const val SETTINGS_LINKS = 5
        private const val GIFT_POINTS = 2000
        const val SETTINGS_CLEAN = 6
        const val SETTINGS_AI = 7
        const val SETTINGS_CHECK = 8
        const val SETTINGS_VACATION = 9
        const val SETTINGS_LANG = 10
        private const val REQ_LOCATION_CHECK = 18
        private val WARN = android.graphics.Color.parseColor("#F5B544")
        private const val HELP_CHECK = "Cada forma de ganhar ou gastar pontos, e se está a funcionar agora:\n\n" +
            "● verde: funciona\n● amarelo: funciona, com um limite\n● vermelho: não funciona, toca em Corrigir\n" +
            "● cinzento: desligado ou por configurar\n\nSe algo estiver verde e mesmo assim não contar, " +
            "copia o \"Último erro\" em Atualizações e manda-mo."
        private const val REQ_CAMERA = 14
        private const val REQ_NOTIF = 10
        private const val REQ_HEALTH = 11
        private const val REQ_LOCATION = 12
        private const val REQ_BG_LOCATION = 13
        private const val REQ_LOCATION_HOME = 16
        private const val REQ_LOCATION_GYM_ON = 17
        private const val HELP_PERMS = "Tudo a verde = o alarme e o bloqueio funcionam a sério. Toca em " +
            "\"Ativar\" nas que estão a vermelho.\n\n" +
            "Se aparecer \"Definição restrita\": Definições › Aplicações › LOCK Down › ⋮ › Permitir definições restritas.\n\n" +
            "Samsung: Definições › Bateria › Limites de utilização em segundo plano › Apps que nunca entram em " +
            "suspensão › adiciona o LOCK Down."
        private const val HELP_FOCUS = "Escolhes quanto tempo vais estudar ou trabalhar e carregas em Começar. " +
            "Até acabar, todas as apps ficam bloqueadas, menos as que escolheres em \"Apps permitidas\" (e o telefone).\n\n" +
            "No fim ganhas 3 pontos por minuto (1 hora = 180 pontos = 18 min de apps). Se desistires, não ganhas nada."
        private const val HELP_SHOP = "Os pontos que tens para gastar são o teu saldo de minutos (10 pontos = 1 min).\n\n" +
            "Crias as tuas recompensas: uma coisa tua (ex.: um episódio, uma noite de jogos) ou tempo numa app " +
            "(ex.: 30 min num jogo do telemóvel). Gastar pontos não te faz descer de nível."
        private const val HELP_LEVEL = "Sobes de nível com todos os pontos que ganhas (treinos, ginásio, foco, missões). " +
            "Gastar na loja não te faz descer. Cada nível pede bastante mais do que o anterior: o nível 10 leva meses."
        private const val HELP_MOOD = "Depois de desligares o alarme, escolhes como acordaste (humor e energia). " +
            "Com o sono da Fitbit e os teus hábitos (treino, Duolingo, telemóvel longe da cama, missões), " +
            "a app mostra o que te faz acordar com mais energia no dia seguinte."
        private const val HELP_SESSION = "Mesmo com minutos no banco, não dá para ficar mais do que este tempo seguido nas apps " +
            "bloqueadas. Ao chegar ao limite fecham e há uma pausa obrigatória.\n\n" +
            "Avisa 5 min e 1 min antes. A conta só recomeça depois de estares o tempo da pausa fora das apps " +
            "(sair 1 minuto e voltar não conta).\n\n" +
            "Apertar (menos minutos, pausa maior) conta já. Aliviar ou tirar o limite só conta amanhã."
        const val HELP_COVER = "Extra dos lembretes: se uma missão ficar por fazer, um ecrã inteiro tapa o telemóvel " +
            "até carregares em \"Já fiz\" (mantém carregado) ou em Feito na app.\n\n" +
            "\"Estou a fazer\" tira o ecrã enquanto o tempo que escolheste corre; se acabar e não estiver feita, volta.\n\n" +
            "Nunca tapa: chamadas, contactos, SOS, Google Maps, Waze, Rota Curva e o LOCK Down. " +
            "Não aparece de noite (depois da hora de deitar e antes de desligares o alarme), " +
            "no modo foco nem na pausa de emergência.\n\n" +
            "Mais cedo conta já. Mais tarde ou desligar só conta amanhã."
        const val HELP_MINDFUL = "Antes de abrir uma app bloqueada com os teus minutos, esperas 10 segundos, vês " +
            "quanto já gastaste hoje e uma frase para pensares duas vezes. Se desistires, conta para a medalha Resistente. " +
            "Depois de entrares, só volta a aparecer se saíres da app mais de 3 minutos."
        private const val HELP_WEB = "Fecha no navegador (Chrome, Samsung Internet…) os sites das apps que tens bloqueadas: " +
            "instagram.com, facebook.com, tiktok.com. No navegador ficam sempre fechados; para usar, abre a app, que conta os minutos.\n\n" +
            "Como funciona: uma VPN que fica só dentro do telemóvel e só vê os nomes dos sites (o DNS). O resto da internet " +
            "não passa pela app e nada é enviado para lado nenhum. O Android pede autorização uma vez.\n\n" +
            "O Android só deixa uma VPN de cada vez: se ligares outra (ex.: Tailscale), esta desliga-se. Ligar e desligar conta logo."
        private const val HELP_TODO = "Tarefas para fazer uma vez, com prazo: hoje, amanhã, esta semana (até domingo), " +
            "este mês ou um dia à escolha.\n\n" +
            "Até ao prazo: um aviso por dia, à hora que escolheste (\"Fazes hoje?\"). No dia do prazo (e depois, se " +
            "ficar atrasada) conta como uma missão: todos os avisos e o ecrã inteiro se a tiveres ligado.\n\n" +
            "Quando a marcas como feita ganhas os pontos de uma missão; fica hoje na lista como feita e sai amanhã.\n\n" +
            "Urgente: se não estiver feita até ao prazo, o despertador toca 4 h mais cedo para a fazeres. " +
            "Toca na tarefa para a editar ou apagar."
        private const val HELP_MISSIONS = "As tuas tarefas. Cada missão pode ter várias horas, cada uma nos seus dias.\n\n" +
            "Avisos: de hora a hora antes (3 h antes, muda em Definições › Missões), à hora certa com o botão Feito, " +
            "de 30 em 30 min durante 2 h e depois de 5 em 5 min até fazeres (ou até à hora de deitar).\n\n" +
            "Pontos: cada missão feita +50 (às vezes a dobrar, sem avisar 🎁), cada passo +20, acabar dentro do tempo " +
            "que escolheste em ▶ +30. Todas as missões do dia feitas = +1000 pontos (100 min de apps).\n\n" +
            "▶ (Estou a fazer): escolhes quanto tempo tens, vês o tempo a encolher e a app lembra-te em voz alta de " +
            "5 em 5 minutos.\n\n" +
            "Toca numa missão para mudar o nome, as horas ou os dias."
        private const val HELP_BED = "À hora de deitar peço para pores o telemóvel a carregar longe da cama e volto a " +
            "lembrar de 10 em 10 minutos (durante 2 horas) até o ligares ao carregador. Cada noite a carregar conta " +
            "para a sequência 🌙.\n\nAo domingo, à mesma hora, chega o resumo da semana."
        private const val HELP_DND = "Liga o \"Não incomodar\" à hora de deitar e desliga-o quando desligas o alarme " +
            "de manhã (ou às 11:00). Os alarmes tocam na mesma, e as pessoas que marcaste como prioritárias no " +
            "telemóvel continuam a conseguir ligar.\n\nPrecisa de autorização (uma vez)."
        private const val HELP_PHOTO = "No fim dos desafios tens de ir até um dos objetos que autorizaste (ex.: " +
            "lavatório, cafeteira) e tirar-lhe uma foto. Assim tens mesmo de sair do quarto.\n\n" +
            "A foto não fica guardada, nem na galeria: a app compara-a e esquece-a. Dos objetos só guarda uns " +
            "números que os descrevem, nunca as fotos."
        private const val HELP_BANK = "Ganhas minutos a treinar: 1 kcal = 1 ponto e 10 pontos = 1 minuto. Não há máximo.\n\n" +
            "Os minutos só se gastam enquanto usas as apps bloqueadas. Das 22:00 às 11:00 ficam sempre fechadas, " +
            "mesmo com minutos."
        private const val HELP_LINKS = "Outras apps tuas podem dar-te pontos. A Rota Curva dá 300 pontos por " +
            "hora de mota (5 por minuto em andamento, até 6 h por dia).\n\n" +
            "Uma app nova só conta depois de a aceitares aqui. O que mandar antes fica à espera e conta quando aceitas.\n\n" +
            "O LOCK Down confirma cada viagem: velocidade média possível, nada no futuro, e a mesma viagem nunca conta " +
            "duas vezes.\n\nUma app ligada neste telemóvel também pode saber quantas horas dormiste na última noite: a Rota Curva usa " +
            "isso para te lembrar mais pausas. Nunca vai pela internet.\n\nPara ligar outra app: docs/LIGACOES.md no GitHub do LOCK Down."
        private const val HELP_AUTO = "Samsung Health / Fitbit: os treinos que o relógio regista dão pontos sozinhos " +
            "(300 kcal = 300 pontos = 30 min). A app verifica de 15 em 15 min.\n\n" +
            "Contam: ${Sport.WHAT}. Caminhada, bicicleta, ioga e outras atividades não contam.\n\n" +
            "Se a Google Health não mandar o treino, contam na mesma 30 min ou mais de esforço a sério, pelas calorias e pelos batimentos. Um treino escrito " +
            "à mão conta só pelo que o relógio mediu.\n\n" +
            "Treinos de outras apps (MetaboPulse, Strava, Hevy…) também contam, com a mesma regra. Sem calorias, dão ${HealthSync.POINTS_PER_MIN} " +
            "pontos por minuto (de ${HealthSync.MIN_MINUTES} a ${HealthSync.MAX_MINUTES} min).\n\n" +
            "Meditação (Headspace, Calm…): ${HealthSync.MIND_POINTS_PER_MIN} pontos por minuto, até " +
            "${HealthSync.MIND_MAX_PER_DAY} min por dia.\n\n" +
            "Ginásio: guarda aqui o sítio quando lá estiveres. Depois, no Treino, ligas \"Estou no ginásio\" ao chegar."
        private const val HELP_PILL = "Enquanto usas uma app bloqueada com minutos (ou com um passe da loja), aparece um " +
            "relógio pequeno no canto com o tempo que te sobra.\n\nSó gastas enquanto a app está à frente: se saíres mais " +
            "cedo, o que sobra fica para a próxima vez."
        private const val HELP_GOOD = "Escolhe apps que te fazem bem (ler, línguas, estudar). Cada minuto com uma delas " +
            "aberta dá ${GoodApps.POINTS_PER_MIN} pontos, até ${GoodApps.MAX_MIN_PER_DAY} min por dia.\n\n" +
            "Uma app nova só conta a partir de amanhã. Uma app bloqueada não conta."
        private const val HELP_GYM = "Liga quando chegares: confirmo pela localização que estás no ginásio e começo a contar.\n\n" +
            "Pelo menos 20 min dão 5 pontos por minuto (até 300 por visita). De 10 em 10 min confirmo que ainda lá estás; " +
            "se saíres sem desligar, acabo a contagem sozinho.\n\nSe o relógio também registar o treino, conta só o maior dos dois."
        private const val HELP_DEVICES = "Liga outros dispositivos teus (ex.: a Rota Curva noutro telemóvel ou num tablet " +
            "na mota) para as viagens deles também darem pontos aqui. Só dão pontos os que lerem o teu código.\n\n" +
            "As viagens passam pelo relé grátis ntfy.sh, cifradas com uma chave que só este telemóvel e os teus " +
            "dispositivos têm. Só contam viagens depois de ligar, até 7 dias, como na ligação no mesmo telemóvel.\n\n" +
            "\"Desligar todos\" faz um código novo e os antigos deixam de funcionar."
        const val RELEASE_URL = "https://github.com/MrSr101/LOCK-DOWN/releases/tag/ultima"
    }
}
