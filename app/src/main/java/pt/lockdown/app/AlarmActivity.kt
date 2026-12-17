package pt.lockdown.app

import android.app.Activity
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
    private var current: Challenge? = null
    private var squatTest = false
    private var workout = false
    /** Teste ou treino: não há alarme a tocar e podes sair quando quiseres. */
    private val practice get() = squatTest || workout
    private val backBlocker = OnBackInvokedCallback { /* sem saída */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        squatTest = intent.getBooleanExtra(EXTRA_SQUAT_TEST, false)
        workout = intent.getBooleanExtra(EXTRA_WORKOUT, false)
        if (AlarmService.currentMode != null && AlarmService.currentMode != AlarmService.MODE_TEST) {
            squatTest = false; workout = false // se o alarme está a tocar, o alarme manda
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
        root.addView(header, LinearLayout.LayoutParams(-1, -2))
        root.addView(body, LinearLayout.LayoutParams(-1, -2))
        if (!intent.getBooleanExtra(EXTRA_SQUAT_TEST, false) && !intent.getBooleanExtra(EXTRA_WORKOUT, false)) {
            root.addView(Ui.text(this, "Emergência", 14f, Ui.MUTED).apply {
                gravity = Gravity.CENTER
                setPadding(0, Ui.dp(context, 24), 0, Ui.dp(context, 8))
                setOnClickListener { startActivity(android.content.Intent(context, EmergencyActivity::class.java)) }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Ui.BG)
            addView(root)
        })
        tickClock()

        if (practice) {
            AlarmState.queue = listOf(Challenge.SQUATS)
            AlarmState.done = 0
        } else if (AlarmService.currentMode == null) {
            finish(); return // nada a tocar
        }
        AlarmState.onModeChanged = { AlarmState.queue = emptyList(); AlarmState.done = 0; showNext() }
        showNext()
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
        if (PhotoStore.ready(this)) q.add(PHOTO)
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
        c.onDone = { AlarmState.done++; showNext() }
        c.onMistake = { body.performHapticFeedback(HapticFeedbackConstants.REJECT) }
        current = c
        header.text = when {
            squatTest -> "Teste: 5 agachamentos"
            kind == "check" -> "Ainda estás acordado? Resolve isto em ${AlarmService.CHECKIN_SECONDS} s"
            else -> "Desafio ${AlarmState.done + 1} de ${q.size} · ${c.title}"
        }
        body.removeAllViews()
        body.addView(c.createView())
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

    private fun allDone() {
        val mode = AlarmService.currentMode
        var streak = 0
        if (!practice) {
            if (prefs.squatsOn) prefs.totalSquats += prefs.squatReps
            if (mode == AlarmService.MODE_ALARM) {
                streak = prefs.recordWake()
                Night.dndOff(this) // bom dia: o "Não incomodar" da noite desliga-se
                Reminders.morning(this) // lista das missões de hoje
            }
            AlarmService.stop(this)
            if (mode == AlarmService.MODE_ALARM) Scheduler.scheduleCheckIn(this)
        }
        AlarmState.queue = emptyList()
        AlarmState.done = 0
        body.removeAllViews()
        header.text = ""
        val streakText = if (streak > 1) "\n🔥 $streak dias seguidos a acordar à primeira." else ""
        val msg = when {
            squatTest -> "Teste feito. Se contou mal, ajusta a profundidade nas definições."
            mode == AlarmService.MODE_CHECKIN -> "Boa, estás acordado."
            mode == AlarmService.MODE_ALARM && prefs.checkInOn ->
                "Bom dia! Daqui a ${prefs.checkInMinutes} minutos pergunto se continuas acordado.$streakText"
            else -> "Bom dia!$streakText"
        }
        body.addView(Ui.text(this, msg, 24f, bold = true).apply { gravity = Gravity.CENTER })
        body.postDelayed({ finish() }, 2500)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        // Um alarme a sério chegou enquanto testavas os agachamentos.
        if (practice && !intent.getBooleanExtra(EXTRA_SQUAT_TEST, false) && !intent.getBooleanExtra(EXTRA_WORKOUT, false)) {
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
        if (Build.VERSION.SDK_INT >= 33 && !practice) onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backBlocker)
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        AlarmState.lastInteraction = System.currentTimeMillis()
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        AlarmState.lastInteraction = System.currentTimeMillis()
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
        const val EXTRA_WORKOUT = "workout"
        const val PHOTO = "foto"
    }
}
