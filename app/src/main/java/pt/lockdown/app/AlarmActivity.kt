package pt.lockdown.app

import android.app.Activity
import android.view.View
import kotlinx.coroutines.launch
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import pt.lockdown.app.desafios.Challenge
import pt.lockdown.app.desafios.MathChallenge
import pt.lockdown.app.desafios.MemoryChallenge
import pt.lockdown.app.desafios.OrderChallenge
import pt.lockdown.app.desafios.PhotoChallenge
import pt.lockdown.app.desafios.PhraseChallenge
import pt.lockdown.app.desafios.SquatChallenge
import pt.lockdown.app.desafios.quickCheck
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Ecrã do alarme. Aparece por cima do ecrã de bloqueio, não sai com o botão "voltar"
 * e, se fores para outra app, o serviço volta a abri-lo em 1–2 segundos.
 */
class AlarmActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var header: TextView
    private lateinit var clock: TextView
    private lateinit var body: FrameLayout
    private lateinit var frame: FrameLayout
    private lateinit var silence: android.widget.Button
    private var current: Challenge? = null
    /** Teste dos agachamentos: não há alarme a tocar e podes sair quando quiseres. */
    private var squatTest = false
    private val practice get() = squatTest
    private val backBlocker = OnBackInvokedCallback { /* sem saída */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        squatTest = intent.getBooleanExtra(EXTRA_SQUAT_TEST, false)
        if (AlarmService.currentMode != null && AlarmService.currentMode != AlarmService.MODE_TEST) {
            squatTest = false // se o alarme está a tocar, o alarme manda
        }
        if (Build.VERSION.SDK_INT >= 33 && !practice) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, backBlocker)
        }

        val root = Ui.column(this, 18)
        root.setBackgroundColor(Ui.BG)
        Ui.applyInsets(root, Ui.dp(this, 20))
        clock = Ui.text(this, "", 56f, bold = true).apply { gravity = Gravity.CENTER }
        header = Ui.text(this, "", 18f, Ui.MUTED).apply { gravity = Gravity.CENTER }
        body = FrameLayout(this)
        root.addView(clock, LinearLayout.LayoutParams(-1, -2))
        // A frase que escreveste ontem à noite para ti.
        val note = prefs.tomorrowNote.trim()
        if (note.isNotEmpty() && !practice && AlarmService.currentMode == AlarmService.MODE_ALARM) {
            root.addView(Ui.card(this).apply {
                addView(Ui.text(context, "De ti, ontem à noite", 13f, Ui.MUTED))
                addView(Ui.text(context, "“$note”", 20f, Ui.TEXT).apply {
                    setTypeface(typeface, android.graphics.Typeface.ITALIC)
                })
            }, LinearLayout.LayoutParams(-1, -2))
        }
        // As 3 coisas mais importantes de hoje (escolhidas ontem à noite).
        val plan = prefs.plan3Today()
        if (plan.isNotEmpty() && !practice && AlarmService.currentMode == AlarmService.MODE_ALARM) {
            root.addView(Ui.card(this).apply {
                addView(Ui.text(context, "Hoje, o mais importante", 13f, Ui.MUTED))
                plan.forEachIndexed { i, s -> addView(Ui.text(context, "${i + 1}. $s", 18f, Ui.TEXT)) }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        // Tarefa urgente: acordou-te 4 h antes para a fazeres.
        if (!practice && AlarmService.currentMode == AlarmService.MODE_URGENT) {
            val list = urgentTasks()
            if (list.isNotEmpty()) root.addView(Ui.card(this).apply {
                addView(Ui.text(context, "⚠️ Urgente por fazer", 15f, Ui.ACCENT, bold = true))
                list.forEach { addView(Ui.text(context, "• ${it.name}", 20f, Ui.TEXT)) }
                addView(Ui.text(context, "Acordei-te ${Urgent.HOURS_BEFORE} h antes do despertador para a fazeres.", 13f, Ui.MUTED))
            }, LinearLayout.LayoutParams(-1, -2))
        }
        root.addView(header, LinearLayout.LayoutParams(-1, -2))
        root.addView(body, LinearLayout.LayoutParams(-1, -2))
        if (!intent.getBooleanExtra(EXTRA_SQUAT_TEST, false)) {
            root.addView(Ui.text(this, "Emergência", 14f, Ui.MUTED).apply {
                gravity = Gravity.CENTER
                setPadding(0, Ui.dp(context, 24), 0, Ui.dp(context, 8))
                setOnClickListener { startActivity(android.content.Intent(context, EmergencyActivity::class.java)) }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        frame = FrameLayout(this)
        frame.addView(ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Ui.BG)
            addView(root)
        }, FrameLayout.LayoutParams(-1, -1))
        // Botão "Silenciar": a única maneira de calar o alarme; muda de sítio sempre que volta a tocar.
        silence = Ui.button(this, "🔇  Silenciar") {
            AlarmState.silenced = true
            AlarmState.lastInteraction = System.currentTimeMillis()
            placeSilence()
        }.apply { textSize = 18f; elevation = Ui.dp(context, 8).toFloat(); visibility = View.GONE }
        frame.addView(silence, FrameLayout.LayoutParams(-2, Ui.dp(this, 64), Gravity.TOP or Gravity.START))
        setContentView(frame)
        tickClock()

        if (practice) {
            AlarmState.queue = listOf(Challenge.SQUATS)
            AlarmState.done = 0
        } else if (AlarmService.currentMode == null) {
            finish(); return // nada a tocar
        }
        AlarmState.onModeChanged = { AlarmState.queue = emptyList(); AlarmState.done = 0; showNext(); placeSilence() }
        AlarmState.onRingAgain = { placeSilence() }
        showNext()
        placeSilence()
    }

    /** Mostra o botão "Silenciar" num sítio ao calhas (enquanto o alarme toca), ou esconde-o. */
    private fun placeSilence() {
        val ringing = !practice && !AlarmState.silenced &&
            (AlarmService.currentMode == AlarmService.MODE_ALARM || AlarmService.currentMode == AlarmService.MODE_URGENT)
        silence.visibility = if (ringing) View.VISIBLE else View.GONE
        if (!ringing) return
        if (frame.width == 0) { frame.post { placeSilence() }; return }
        silence.measure(View.MeasureSpec.UNSPECIFIED,
            View.MeasureSpec.makeMeasureSpec(Ui.dp(this, 64), View.MeasureSpec.EXACTLY))
        val bars = frame.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.systemBars())
        val pad = Ui.dp(this, 12)
        val minX = pad + (bars?.left ?: 0)
        val maxX = frame.width - silence.measuredWidth - pad - (bars?.right ?: 0)
        val minY = pad + (bars?.top ?: 0)
        val maxY = frame.height - silence.measuredHeight - pad - (bars?.bottom ?: 0)
        val r = java.util.Random()
        silence.translationX = (minX + r.nextInt((maxX - minX).coerceAtLeast(0) + 1)).toFloat()
        silence.translationY = (minY + r.nextInt((maxY - minY).coerceAtLeast(0) + 1)).toFloat()
    }

    private fun tickClock() {
        clock.text = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
        clock.postDelayed({ tickClock() }, 10_000)
    }

    private fun buildQueue(): List<String> {
        if (AlarmService.currentMode == AlarmService.MODE_CHECKIN) return listOf("check")
        val q = mutableListOf<String>()
        if (prefs.squatsOn) q.add(Challenge.SQUATS) // primeiro sair da cama
        val types = prefs.types.ifEmpty { setOf(Prefs.CONTAS) }.toList()
        var bag = mutableListOf<String>()
        repeat(prefs.challengeCount) {
            if (bag.isEmpty()) bag = types.shuffled().toMutableList()
            q.add(bag.removeAt(0))
        }
        // A foto fica para o fim: obriga a sair do quarto já acordado.
        if (PhotoStore.ready(this) && AlarmService.currentMode != AlarmService.MODE_URGENT) q.add(PHOTO) // urgente: vai já fazer a tarefa
        if (q.isEmpty()) q.add(Prefs.CONTAS)
        return q
    }

    private fun showNext() {
        current?.dispose()
        current = null
        if (AlarmState.queue.isEmpty()) { AlarmState.queue = buildQueue(); AlarmState.done = 0; AlarmState.photoId = -1 }
        val q = AlarmState.queue
        if (AlarmState.done >= q.size) { allDone(); return }
        val kind = q[AlarmState.done]
        val d = prefs.difficulty
        val c: Challenge = when (kind) {
            Challenge.SQUATS -> SquatChallenge(this, d, reps(), prefs.squatDepthCm)
            Prefs.MEMORIA -> MemoryChallenge(this, d)
            Prefs.FRASE -> PhraseChallenge(this, d)
            Prefs.ORDEM -> OrderChallenge(this, d)
            "check" -> quickCheck(this)
            PHOTO -> photoObject()?.let { PhotoChallenge(this, d, it) } ?: MathChallenge(this, d)
            else -> MathChallenge(this, d)
        }
        c.onDone = {
            AlarmState.done++
            // Acabaste um desafio (ex.: 20 agachamentos): mais 20 s de folga antes de poder voltar a tocar.
            AlarmState.lastInteraction = System.currentTimeMillis() + 20_000L
            showNext()
        }
        c.onMistake = { body.performHapticFeedback(HapticFeedbackConstants.REJECT) }
        current = c
        header.text = when {
            squatTest -> "Teste: 5 agachamentos"
            kind == "check" -> "Ainda estás acordado? Resolve isto em ${AlarmService.CHECKIN_SECONDS} s"
            else -> "Desafio ${AlarmState.done + 1} de ${q.size} · ${c.title}"
        }
        body.removeAllViews()
        body.addView(c.createView().also { watchTyping(it) })
    }

    /**
     * Escrever no teclado também conta como mexer no ecrã: o teclado é outra janela e os toques nele não
     * passam pelo dispatchTouchEvent, por isso o alarme voltava a tocar a meio da frase.
     */
    private fun watchTyping(v: View) {
        if (v is android.widget.EditText) v.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                AlarmState.lastInteraction = maxOf(AlarmState.lastInteraction, System.currentTimeMillis())
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) watchTyping(v.getChildAt(i))
    }

    /** O mesmo objeto até acabares (mesmo que o ecrã seja recriado). */
    private fun photoObject(): PhotoObject? {
        if (!PhotoStore.hasCamera(this)) return null
        val list = PhotoStore(this).objects.filter { it.refs.isNotEmpty() }
        if (list.isEmpty()) return null
        return list.firstOrNull { it.id == AlarmState.photoId } ?: list.random().also { AlarmState.photoId = it.id }
    }

    private fun reps() = when {
        squatTest -> 5
        else -> prefs.squatReps
    }

    /** Tarefas urgentes por fazer até ao dia do próximo despertador. */
    private fun urgentTasks(): List<Mission> {
        val day = Scheduler.nextOverall(this)?.second?.toLocalDate() ?: java.time.LocalDate.now()
        return Urgent.open(prefs, day)
    }

    private fun allDone() {
        val mode = AlarmService.currentMode
        if (mode == AlarmService.MODE_URGENT && !practice) { urgentDone(); return }
        var streak = 0
        var lost = 0
        var lostMin = 0
        if (!practice) {
            // só conta agachamentos se os fizeste (a confirmação de acordado não tem)
            if (Challenge.SQUATS in AlarmState.queue) prefs.totalSquats += prefs.squatReps
            if (mode == AlarmService.MODE_ALARM) {
                // Cada minuto a mais até ficares acordado custa pontos (depois da folga).
                val since = prefs.ringSince
                prefs.ringSince = 0L
                if (since > 0L) prefs.addDay("wake", java.time.LocalDate.now(),
                    ((System.currentTimeMillis() - since) / 60_000L).coerceIn(0L, 120L) + 1L) // +1: 0 min também conta
                if (prefs.penaltyOn && since > 0L) {
                    lost = Morning.penalty(System.currentTimeMillis() - since, prefs.penaltyGrace)
                    lostMin = ((System.currentTimeMillis() - since) / 60_000L).toInt()
                    if (lost > 0) prefs.losePoints(lost)
                }
                prefs.tomorrowNote = "" // a frase já foi lida
                FirstStep.start(this)
                streak = prefs.recordWake()
                Night.dndOff(this) // bom dia: o "Não incomodar" da noite desliga-se
                Reminders.morning(this) // lista das missões de hoje
            }
            AlarmService.stop(this)
            if (mode == AlarmService.MODE_ALARM) Scheduler.scheduleCheckIn(this)
        }
        AlarmState.queue = emptyList()
        AlarmState.done = 0
        AlarmState.silenced = false
        silence.visibility = View.GONE
        body.removeAllViews()
        header.text = ""
        val streakText = if (streak > 1) "\n🔥 $streak dias seguidos a acordar à primeira." else ""
        val msg = when {
            squatTest -> "Teste feito. Se contou mal, ajusta a profundidade nas definições."
            mode == AlarmService.MODE_CHECKIN -> "Boa, estás acordado."
            mode == AlarmService.MODE_ALARM && prefs.checkInOn ->
                "Bom dia! Daqui a ${prefs.checkInMinutes} minutos pergunto se continuas acordado.$streakText"
            else -> "Bom dia!$streakText"
        } + (if (lost > 0) "\nDemoraste $lostMin min a acordar: −$lost pontos." else "") +
            (if (mode == AlarmService.MODE_ALARM && !practice) FirstStep.untilText(this)?.let { "\n$it" } ?: "" else "")
        val today = java.time.LocalDate.now().toString()
        if (mode == AlarmService.MODE_ALARM && prefs.moodAsked != today) { askMood(msg); return }
        body.addView(Ui.text(this, msg, 24f, bold = true).apply { gravity = Gravity.CENTER })
        body.postDelayed({ finish() }, 2500)
    }

    /** Acordaste para a tarefa urgente: o alarme cala-se e abre o "Estou a fazer" dessa tarefa. */
    private fun urgentDone() {
        val list = urgentTasks()
        if (Challenge.SQUATS in AlarmState.queue) prefs.totalSquats += prefs.squatReps
        AlarmService.stop(this)
        AlarmState.queue = emptyList()
        AlarmState.done = 0
        AlarmState.silenced = false
        silence.visibility = View.GONE
        body.removeAllViews()
        header.text = ""
        val first = list.firstOrNull()
        val msg = if (first == null) "Já não há tarefas urgentes. Volta a dormir." else "Agora faz: ${first.name}"
        body.addView(Ui.text(this, msg, 24f, bold = true).apply { gravity = Gravity.CENTER })
        body.postDelayed({
            if (first != null) {
                val minute = first.times.firstOrNull()?.minute ?: Deadline.DEFAULT_MINUTE
                try { startActivity(DoActivity.intent(this, first.name, "${first.id}:$minute", java.time.LocalDate.now())) } catch (_: Exception) {}
            }
            finish()
        }, 2000)
    }

    /** Como acordaste? Humor e energia (1 a 5), para ver que hábitos te deixam melhor. */
    private fun askMood(msg: String) {
        val today = java.time.LocalDate.now()
        prefs.moodAsked = today.toString()
        val col = Ui.column(this, 16)
        col.addView(Ui.text(this, msg, 20f, bold = true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
        col.addView(Ui.text(this, "Como acordaste?", 24f, bold = true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-1, -2))
        var mood = 0
        var energy = 0
        val done = Ui.text(this, "", 18f, Ui.OK, bold = true).apply { gravity = Gravity.CENTER }
        fun check() {
            if (mood == 0 || energy == 0) return
            prefs.setDay("mood", today, mood.toLong())
            prefs.setDay("energy", today, energy.toLong())
            kotlinx.coroutines.MainScope().launch { try { HealthSync.storeSleep(applicationContext) } catch (_: Exception) {} }
            done.text = "Guardado ✓ Bom dia!"
            done.postDelayed({ finish() }, 1500)
        }
        fun scale(label: String, emojis: List<String>, set: (Int) -> Unit): View = Ui.column(this, 8).apply {
            addView(Ui.text(context, label, 16f, Ui.MUTED))
            val row = Ui.row(context, 6)
            val buttons = mutableListOf<android.widget.Button>()
            emojis.forEachIndexed { i, e ->
                val b = Ui.button(context, e, primary = false) {}
                b.textSize = 26f
                b.setOnClickListener {
                    set(i + 1)
                    buttons.forEachIndexed { j, o -> o.background = Ui.round(if (j == i) Ui.ACCENT else Ui.CARD2, Ui.dp(context, 12).toFloat()) }
                    check()
                }
                buttons += b
                row.addView(b, LinearLayout.LayoutParams(0, Ui.dp(context, 60), 1f))
            }
            addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        col.addView(scale("Humor", listOf("😫", "😕", "😐", "🙂", "😄")) { mood = it }, LinearLayout.LayoutParams(-1, -2))
        col.addView(scale("Energia", listOf("🪫", "😴", "😐", "⚡", "🚀")) { energy = it }, LinearLayout.LayoutParams(-1, -2))
        col.addView(done, LinearLayout.LayoutParams(-1, -2))
        col.addView(Ui.text(this, "Agora não", 15f, Ui.MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(context, 12), 0, Ui.dp(context, 12))
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(-1, -2))
        body.addView(col)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        // Um alarme a sério chegou enquanto testavas os agachamentos.
        if (practice && !intent.getBooleanExtra(EXTRA_SQUAT_TEST, false)) {
            setIntent(intent)
            AlarmState.queue = emptyList()
            recreate()
        }
    }

    override fun onResume() {
        super.onResume()
        AlarmState.activityVisible = true
    }

    override fun onPause() {
        AlarmState.activityVisible = false
        super.onPause()
    }

    override fun onDestroy() {
        current?.dispose()
        AlarmState.onModeChanged = null
        AlarmState.onRingAgain = null
        if (Build.VERSION.SDK_INT >= 33 && !practice) onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backBlocker)
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        AlarmState.lastInteraction = maxOf(AlarmState.lastInteraction, System.currentTimeMillis())
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        AlarmState.lastInteraction = maxOf(AlarmState.lastInteraction, System.currentTimeMillis())
        // Os botões de volume não baixam o alarme.
        if (!practice && (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                event.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE)) return true
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (practice) super.onBackPressed()
    }

    companion object {
        const val EXTRA_SQUAT_TEST = "squatTest"
        const val PHOTO = "foto"
    }
}
