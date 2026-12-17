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
import androidx.health.connect.client.PermissionController
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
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
    private val pt = Locale.forLanguageTag("pt-PT")
    private val scope = MainScope()
    private var tab = TAB_TREINO
    private var healthConnected = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        tab = savedInstanceState?.getInt("tab") ?: intent.getIntExtra(EXTRA_TAB, TAB_TREINO)

        header = Ui.text(this, "", 28f, bold = true).apply {
            setPadding(Ui.dp(context, 20), Ui.dp(context, 12), Ui.dp(context, 20), Ui.dp(context, 4))
        }
        container = FrameLayout(this)
        nav = BottomNavigationView(this).apply {
            labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
            menu.add(Menu.NONE, TAB_DESPERTAR, 0, "Despertar").setIcon(R.drawable.ic_alarm)
            menu.add(Menu.NONE, TAB_BLOQUEAR, 1, "Bloquear").setIcon(R.drawable.ic_lock)
            menu.add(Menu.NONE, TAB_TREINO, 2, "Treino").setIcon(R.drawable.ic_fitness_center)
            menu.add(Menu.NONE, TAB_DEFINICOES, 3, "Definições").setIcon(R.drawable.ic_settings)
            selectedItemId = tab
            setOnItemSelectedListener { item -> tab = item.itemId; render(); true }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            addView(header, LinearLayout.LayoutParams(-1, -2))
            addView(container, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(nav, LinearLayout.LayoutParams(-1, -2))
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(bars.left, bars.top, bars.right, 0)
                insets
            }
        }
        setContentView(root)
        AlarmService.createChannel(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
    }

    override fun onResume() {
        super.onResume()
        // Enquanto o alarme toca, abrir a app leva-te aos desafios (não dá para o desligar aqui).
        if (AlarmService.currentMode != null && AlarmService.currentMode != AlarmService.MODE_TEST) {
            startActivity(Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        BlockService.start(this)
        Scheduler.scheduleWatchdog(this)
        Scheduler.scheduleAlarm(this)
        Gym.register(this)
        render()
        refreshHealthState()
        scope.launch { if (Updater.check(this@MainActivity, force = false) is Updater.Result.Installing) toast("A atualizar o LOCK Down…") }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun render() {
        val scrollY = (container.getChildAt(0) as? ScrollView)?.scrollY ?: 0
        container.removeAllViews()
        val (title, content) = when (tab) {
            TAB_DESPERTAR -> "Despertar" to alarmTab()
            TAB_BLOQUEAR -> "Bloquear" to blockTab()
            TAB_DEFINICOES -> "Definições" to settingsTab()
            else -> "LOCK Down" to trainingTab()
        }
        header.text = title
        val scroll = ScrollView(this).apply { addView(content); isFillViewport = true }
        container.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        scroll.post { scroll.scrollTo(0, scrollY) }
        if (tab == TAB_DESPERTAR) {
            container.addView(ExtendedFloatingActionButton(this).apply {
                text = "Novo despertador"
                setIconResource(R.drawable.ic_add)
                setOnClickListener { editAlarm(null) }
            }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                val m = Ui.dp(this@MainActivity, 16); setMargins(m, m, m, m)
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

    private fun trainingTab(): View {
        val page = W.page(this)
        val t = LocalTime.now()
        val night = BlockRules.isBlockedTime(t.hour, t.minute)

        page.addView(W.card(this, highlight = true) {
            addView(W.label(context, "Tempo de apps"))
            addView(W.big(context, minutesText(prefs.bankMs), if (prefs.bankMs > 0) Ui.OK else Ui.TEXT))
            addView(W.body(context,
                when {
                    prefs.paused -> "Pausa de emergência ativa."
                    night -> "Agora é noite: as apps bloqueadas só abrem depois das 11:00."
                    prefs.bankMs > 0 -> "Gasta-se só enquanto usas as apps bloqueadas."
                    else -> "Treina para ganhar minutos. 10 pontos = 1 minuto."
                }, muted = true))
            addView(Ui.row(context, 4).apply {
                addView(W.stat(context, "${prefs.pointsToday}", "pontos hoje"))
                addView(W.stat(context, "${prefs.workoutsToday}", "treinos hoje"))
                addView(W.stat(context, "${prefs.totalPoints}", "pontos no total"))
            })
        })

        page.addView(streaksCard())

        if (prefs.duolingoOn) page.addView(W.card(this) {
            val mins = Duolingo.minutesToday(context)
            val need = prefs.duolingoMinutes
            val ok = mins >= need
            addView(W.title(context, "🦉 Duolingo"))
            addView(W.statusDot(context, ok, if (ok) "Feito hoje ($mins min)" else "$mins de $need min hoje"))
            addView(com.google.android.material.progressindicator.LinearProgressIndicator(context).apply {
                max = need; progress = mins.coerceAtMost(need); trackCornerRadius = Ui.dp(context, 4)
                trackThickness = Ui.dp(context, 8)
                layoutParams = LinearLayout.LayoutParams(-1, -2)
            })
            if (!ok) {
                addView(W.body(context, "Enquanto não fizeres o Duolingo, as apps bloqueadas não abrem, mesmo com minutos.",
                    muted = true))
                if (Duolingo.isInstalled(context)) addView(W.button(context, "Abrir Duolingo") { Duolingo.open(context) })
                else addView(W.body(context, "O Duolingo não está instalado."))
            }
        })

        // Treino caseiro
        val pending = prefs.pendingWorkouts.size
        page.addView(W.card(this) {
            addView(W.title(context, "Treino caseiro"))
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
            addView(W.body(context, "Os pontos são as calorias que a Fitbit mediu durante o treino (1 kcal = 1 ponto).",
                muted = true).apply { textSize = 13f })
        })

        // Relógio e ginásio
        page.addView(W.card(this) {
            addView(W.title(context, "Ganhar automaticamente"))
            if (!HealthSync.available(context)) {
                addView(W.body(context, "O Health Connect não está disponível neste telemóvel."))
            } else if (healthConnected) {
                addView(W.statusDot(context, true, "Samsung Health / Fitbit ligados"))
                addView(W.body(context, "Treinos com calorias contam sozinhos, de 15 em 15 min. Treinos escritos à mão não contam.",
                    muted = true))
                addView(W.button(context, "Atualizar agora", outlined = true) { syncHealth(true) })
            } else {
                addView(W.statusDot(context, false, "Samsung Health / Fitbit"))
                addView(W.body(context, "Liga o Health Connect para os treinos do relógio darem pontos " +
                    "(300 kcal = 300 pontos = 30 min).", muted = true))
                addView(W.button(context, "Ligar") { requestHealth() })
            }
            addView(View(context), LinearLayout.LayoutParams(-1, Ui.dp(context, 4)))
            val gymText = when {
                !prefs.hasGym -> "Ginásio"
                prefs.gymEnter > 0 -> "Ginásio guardado · estás lá agora"
                else -> "Ginásio guardado"
            }
            addView(W.statusDot(context, prefs.hasGym && Gym.hasBackground(context), gymText))
            addView(W.body(context, "Ficar 20 min a 3 h no ginásio dá 5 pontos por minuto (até 300 por visita). " +
                "Se o relógio também registar o treino, conta o maior dos dois.", muted = true))
            if (prefs.hasGym && !Gym.hasBackground(context)) {
                addView(W.button(context, "Permitir localização \"sempre\"") {
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_BG_LOCATION)
                })
            }
            addView(W.button(context, if (prefs.hasGym) "Estou no ginásio: mudar para aqui" else "Estou no ginásio agora",
                outlined = prefs.hasGym) {
                if (!Gym.hasForeground(context)) {
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION)
                } else saveGym()
            })
            if (prefs.hasGym) addView(W.button(context, "Apagar ginásio", R.drawable.ic_delete, outlined = true) {
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("Apagar o ginásio guardado?")
                    .setMessage("A visita em curso não dá pontos. Depois guardas o sítio certo quando lá estiveres.")
                    .setPositiveButton("Apagar") { _, _ -> Gym.clear(this@MainActivity); render() }
                    .setNegativeButton("Cancelar", null)
                    .show()
            })
        })

        return page
    }

    // ---------- Sequências ----------

    private var streakView = 0 // 0 = treino, 1 = acordar

    private fun streaksCard(): View = W.card(this) {
        addView(W.title(context, "Sequências"))
        // escolher qual ver
        addView(MaterialButtonToggleGroup(context).apply {
            isSingleSelection = true; isSelectionRequired = true
            listOf("🔥 Treino", "☀️ Acordar à primeira").forEachIndexed { i, s ->
                addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    id = 700 + i; text = s; isAllCaps = false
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
        addView(com.google.android.material.progressindicator.LinearProgressIndicator(context).apply {
            max = next; progress = cur; trackCornerRadius = Ui.dp(context, 4)
            trackThickness = Ui.dp(context, 8)
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        })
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
                    Toast.makeText(context, d.format(DateTimeFormatter.ofPattern("d MMM", pt)) +
                        if (on) (if (training) ": treinaste 💪" else ": acordaste à primeira ☀️") else ": nada", Toast.LENGTH_SHORT).show()
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        addView(strip, LinearLayout.LayoutParams(-1, -2))
    }

    private fun refreshHealthState() {
        if (!HealthSync.available(this)) return
        scope.launch {
            val ok = try { HealthSync.hasPermissions(this@MainActivity) } catch (_: Exception) { false }
            if (ok && prefs.healthSince == 0L) prefs.healthSince = System.currentTimeMillis()
            if (ok != healthConnected) { healthConnected = ok; render() }
            if (ok) syncHealth(showResult = false)
        }
    }

    private fun requestHealth() {
        val contract = PermissionController.createRequestPermissionResultContract()
        tryStart { startActivityForResult(contract.createIntent(this, HealthSync.PERMISSIONS + HealthSync.BACKGROUND), REQ_HEALTH) }
    }

    private fun syncHealth(showResult: Boolean) {
        scope.launch {
            val list = try { HealthSync.sync(this@MainActivity) } catch (_: Exception) { emptyList() }
            if (showResult || list.isNotEmpty()) {
                val pts = list.sumOf { it.points }
                Toast.makeText(this@MainActivity,
                    if (list.isEmpty()) "Sem treinos novos" else "+$pts pontos = +${pts / 10} min 💪",
                    Toast.LENGTH_LONG).show()
            }
            if (list.isNotEmpty()) render()
        }
    }

    private fun saveGym() {
        Toast.makeText(this, "A procurar a tua localização…", Toast.LENGTH_SHORT).show()
        Gym.setHere(this) { ok ->
            Toast.makeText(this, if (ok) "Ginásio guardado ✓" else "Não consegui a localização. Liga o GPS e tenta outra vez.",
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

    private fun alarmTab(): View {
        val page = W.page(this)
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

        for (a in Prefs(this).alarms) page.addView(alarmCard(a))

        page.addView(W.label(this, "Desafios para desligar"))
        page.addView(W.card(this) {
            addView(W.body(context, "Dificuldade"))
            addView(MaterialButtonToggleGroup(context).apply {
                isSingleSelection = true
                isSelectionRequired = true
                listOf("Fácil", "Médio", "Difícil").forEachIndexed { i, s ->
                    addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                        id = 500 + i; text = s; isAllCaps = false
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                }
                check(500 + prefs.difficulty)
                addOnButtonCheckedListener { _, id, checked -> if (checked) prefs.difficulty = id - 500 }
                layoutParams = LinearLayout.LayoutParams(-1, -2)
            })
            addView(W.body(context, "Fácil: somas, 3 casas de memória, números até 9. Médio: multiplicações, 5 casas, " +
                "até 16. Difícil: contas maiores, 7 casas, até 25 e frases com acentos exatos.", muted = true)
                .apply { textSize = 13f })

            addView(W.switchRow(context, "Agachamentos primeiro", prefs.squatsOn, "contados pelo acelerómetro") {
                prefs.squatsOn = it; render()
            })
            if (prefs.squatsOn) {
                addView(W.stepper(context, "Quantos", "${prefs.squatReps}", { prefs.squatReps -= 1; render() },
                    { prefs.squatReps += 1; render() }))
            }
            addView(W.stepper(context, "Outros desafios", "${prefs.challengeCount}",
                { prefs.challengeCount -= 1; render() }, { prefs.challengeCount += 1; render() }))
            addView(ChipGroup(context).apply {
                val names = mapOf(Prefs.CONTAS to "Contas", Prefs.MEMORIA to "Memória", Prefs.FRASE to "Frase",
                    Prefs.ORDEM to "Números por ordem")
                for ((k, label) in names) addView(Chip(context).apply {
                    text = label; isCheckable = true; isChecked = k in prefs.types
                    setOnCheckedChangeListener { _, v -> prefs.types = if (v) prefs.types + k else prefs.types - k }
                })
            })
            addView(W.switchRow(context, "Confirmar que continuo acordado", prefs.checkInOn,
                "${prefs.checkInMinutes} min depois: uma conta rápida em ${AlarmService.CHECKIN_SECONDS} s, " +
                    "ou o alarme volta") { prefs.checkInOn = it; render() })
            if (prefs.checkInOn) {
                addView(W.stepper(context, "Minutos depois", "${prefs.checkInMinutes}",
                    { prefs.checkInMinutes -= 1; render() }, { prefs.checkInMinutes += 1; render() }))
            }
            addView(W.body(context, "Enquanto resolves, o alarme fica em silêncio. Se parares 10 segundos, volta a tocar.",
                muted = true).apply { textSize = 13f })
        })
        page.addView(W.button(this, "Testar o alarme agora", R.drawable.ic_alarm, outlined = true) {
            AlarmService.start(this, AlarmService.MODE_TEST)
        })
        page.addView(W.button(this, "Testar agachamentos", outlined = true) {
            startActivity(Intent(this, AlarmActivity::class.java)
                .putExtra(AlarmActivity.EXTRA_SQUAT_TEST, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        })
        return page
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
            if (tab == TAB_DESPERTAR) render()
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
            texts.addView(Ui.text(context, listOf(a.label, daysText(a.days)).filter { it.isNotBlank() }.joinToString(" · "),
                14f, Ui.MUTED))
            val at = Scheduler.next(a)
            if (at != null) texts.addView(Ui.text(context, "⏰ Toca daqui a ${untilText(at)}", 14f, Ui.OK, bold = true))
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

        val b = MaterialAlertDialogBuilder(this)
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

    private fun blockTab(): View {
        val page = W.page(this)
        val t = LocalTime.now()
        val night = BlockRules.isBlockedTime(t.hour, t.minute)
        val ready = BlockService.hasUsageAccess(this) && Settings.canDrawOverlays(this)
        page.addView(W.card(this, highlight = true) {
            addView(W.label(context, "Agora"))
            addView(W.big(context, when {
                !ready -> "Desligado"
                prefs.paused -> "Em pausa"
                night -> "Noite"
                else -> "Dia"
            }, if (ready) Ui.TEXT else Ui.ACCENT, 34f))
            addView(W.body(context, when {
                !ready -> "Faltam permissões: vai a Definições e ativa as que estão a vermelho."
                prefs.paused -> "Pausa de emergência. Volta ao normal sozinho."
                night -> "Até às 11:00 as apps escolhidas não abrem, nem com minutos."
                else -> "As apps escolhidas só abrem enquanto tiveres minutos (tens ${minutesText(prefs.bankMs)})."
            }, muted = true))
        })
        page.addView(W.body(this, "Escolhe as apps a bloquear. Juntar é imediato. Tirar uma app da lista só conta " +
            "passadas 24 horas, para não dar para desbloquear por impulso.", muted = true))

        val til = TextInputLayout(this).apply { hint = "Procurar app" }
        val search = TextInputEditText(til.context).apply { setText(filter); setSingleLine() }
        til.addView(search)
        page.addView(til, LinearLayout.LayoutParams(-1, -2))
        val list = Ui.column(this, 4)
        page.addView(list)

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
                    MaterialAlertDialogBuilder(this@MainActivity)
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

    private var settingsSection = 0

    private fun settingsTab(): View {
        val page = W.page(this)
        page.addView(com.google.android.material.tabs.TabLayout(this).apply {
            tabMode = com.google.android.material.tabs.TabLayout.MODE_SCROLLABLE
            setBackgroundColor(Ui.BG)
            for (t in listOf("Permissões", "Emergência", "Treino", "Atualizações")) addTab(newTab().setText(t))
            getTabAt(settingsSection)?.select()
            addOnTabSelectedListener(object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab) {
                    if (tab.position != settingsSection) { settingsSection = tab.position; render() }
                }
                override fun onTabUnselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}
                override fun onTabReselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}
            })
        }, LinearLayout.LayoutParams(-1, -2))
        when (settingsSection) {
            0 -> {
                page.addView(permissionsCard())

            }
            1 -> {
                page.addView(W.card(this) {
                    val has = !prefs.contactNumber.isNullOrBlank()
                    addView(W.statusDot(context, has && Emergency.hasSmsPermission(context),
                        if (has) "Pessoa de confiança: ${prefs.contactName ?: prefs.contactNumber}" else "Sem pessoa de confiança"))
                    addView(W.body(context, "Para desligar o alarme ou o bloqueio numa emergência, a app envia um código por SMS " +
                        "a esta pessoa. Só com o código fica tudo em pausa durante 1 hora.", muted = true))
                    addView(W.button(context, if (has) "Mudar pessoa (precisa de código)" else "Escolher pessoa",
                        outlined = has) {
                        startActivity(Intent(context, EmergencyActivity::class.java).putExtra(EmergencyActivity.EXTRA_CHANGE_CONTACT, true))
                    })
                    if (has) addView(W.button(context, "Pedir pausa de emergência", R.drawable.ic_sos, outlined = true) {
                        startActivity(Intent(context, EmergencyActivity::class.java))
                    })
                })

            }
            2 -> {
                page.addView(W.card(this) {
                    addView(W.body(context, "Treino caseiro"))
                    addView(W.stepper(context, "Shadow boxing (min)", "${prefs.boxingMinutes}",
                        { prefs.boxingMinutes -= 1; render() }, { prefs.boxingMinutes += 1; render() }))
                    addView(W.stepper(context, "Flexões", "${prefs.pushUps}", { prefs.pushUps -= 10; render() }, { prefs.pushUps += 10; render() }))
                    addView(W.stepper(context, "Abdominais", "${prefs.sitUps}", { prefs.sitUps -= 10; render() }, { prefs.sitUps += 10; render() }))
                    addView(W.stepper(context, "Agachamentos", "${prefs.homeSquats}",
                        { prefs.homeSquats -= 10; render() }, { prefs.homeSquats += 10; render() }))
                    addView(W.body(context, "Duolingo obrigatório"))
                    addView(W.stepper(context, "Minutos por dia", if (prefs.duolingoOn) "${prefs.duolingoMinutes}" else "não",
                        { prefs.duolingoMinutes = prefs.duolingoMinutes - 5; render() },
                        { prefs.duolingoMinutes = prefs.duolingoMinutes + 5; render() }))
                    prefs.pendingDuolingo()?.let {
                        addView(W.body(context, "A partir de amanhã: ${if (it == 0) "desligado" else "$it min"}. " +
                            "Baixar ou desligar só conta no dia seguinte.", muted = true).apply { textSize = 13f })
                    }
                    addView(W.body(context, "Agachamentos do alarme"))
                    addView(W.stepper(context, "Profundidade mínima", "${prefs.squatDepthCm} cm",
                        { prefs.squatDepthCm -= 5; render() }, { prefs.squatDepthCm += 5; render() }))
                    addView(W.body(context, "Se os agachamentos não contarem bem, baixa a profundidade e usa \"Testar agachamentos\" " +
                        "no separador Despertar.", muted = true).apply { textSize = 13f })
                })

            }
            else -> {
                page.addView(W.card(this) {
                    val v = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "?" }
                    addView(W.body(context, "LOCK Down $v (${Updater.currentVersion(context)})"))
                    if (!Updater.canInstall(context)) {
                        addView(W.statusDot(context, false, "Atualizar sozinha"))
                        addView(W.body(context, "Permite que o LOCK Down instale apps para se atualizar sozinho.", muted = true))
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

    private fun permissionsCard(): View = W.card(this) {
        val nm = getSystemService(NotificationManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        val rows = listOf(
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
        )
        for ((label, ok, fix) in rows) {
            addView(Ui.row(context, 10).apply {
                addView(W.statusDot(context, ok, label), LinearLayout.LayoutParams(0, -2, 1f))
                if (!ok) addView(MaterialButton(context).apply {
                    text = "Ativar"; isAllCaps = false; setOnClickListener { tryStart(fix) }
                })
            })
        }
        addView(W.body(context, "Se aparecer \"Definição restrita\": Definições › Aplicações › LOCK Down › ⋮ › " +
            "Permitir definições restritas.", muted = true).apply { textSize = 13f })
        addView(W.body(context, "Samsung: Definições › Bateria › Limites de utilização em segundo plano › " +
            "Apps que nunca entram em suspensão › adiciona o LOCK Down.", muted = true).apply { textSize = 13f })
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
            REQ_BG_LOCATION -> { Gym.register(this); render() }
        }
    }

    companion object {
        const val EXTRA_TAB = "tab"
        const val TAB_DESPERTAR = 1
        const val TAB_BLOQUEAR = 2
        const val TAB_TREINO = 3
        const val TAB_DEFINICOES = 4
        private const val REQ_NOTIF = 10
        private const val REQ_HEALTH = 11
        private const val REQ_LOCATION = 12
        private const val REQ_BG_LOCATION = 13
        const val RELEASE_URL = "https://github.com/MrSr101/LOCK-DOWN/releases/tag/ultima"
    }
}
