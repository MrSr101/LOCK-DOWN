package pt.lockdown.app

import android.app.Activity
import android.os.Bundle
import android.os.CountDownTimer
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Treino caseiro guiado. A app marca a hora de início e de fim; quando a Fitbit sincronizar,
 * vai buscar as calorias gastas nesse período ao Health Connect e dá os pontos (1 kcal = 1 ponto).
 */
class WorkoutActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var page: LinearLayout
    private val scope = MainScope()
    private var timer: CountDownTimer? = null

    private data class Step(val name: String, val target: String, val minutes: Int = 0, var done: Boolean = false)
    private var steps = listOf<Step>()
    private var startedAt = 0L
    /** Quando acaba o tempo do passo com minutos (0 = parado). */
    private var timerEnd = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        page = W.page(this)
        Ui.applyInsets(page, Ui.dp(this, 4))
        setContentView(ScrollView(this).apply { setBackgroundColor(Ui.BG); addView(page) })
        steps = buildList {
            if (prefs.boxingMinutes > 0) add(Step("Shadow boxing", "${prefs.boxingMinutes} min", minutes = prefs.boxingMinutes))
            if (prefs.pushUps > 0) add(Step("Flexões", "${prefs.pushUps}"))
            if (prefs.sitUps > 0) add(Step("Abdominais", "${prefs.sitUps}"))
            if (prefs.homeSquats > 0) add(Step("Agachamentos", "${prefs.homeSquats}"))
        }
        // O Android fechou este ecrã enquanto estavas na Fitbit: continua onde ias, com a hora de início certa.
        startedAt = savedInstanceState?.getLong("inicio") ?: 0L
        timerEnd = savedInstanceState?.getLong("fimTempo") ?: 0L
        savedInstanceState?.getBooleanArray("feitos")?.forEachIndexed { i, d -> steps.getOrNull(i)?.done = d }
        if (startedAt > 0L) showSteps() else showIntro()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putLong("inicio", startedAt)
        out.putLong("fimTempo", timerEnd)
        out.putBooleanArray("feitos", steps.map { it.done }.toBooleanArray())
    }

    private fun showIntro() {
        page.removeAllViews()
        page.addView(W.big(this, "Treino caseiro", size = 30f))
        page.addView(W.body(this, "Põe a Fitbit no pulso. Quando acabares, a app vai buscar as calorias que a pulseira " +
            "mediu durante o treino: 1 kcal = 1 ponto, 10 pontos = 1 minuto." +
            (if (Fitbit.installed(this)) "\n\nAo tocar em Começar abre-se a Google Health (Fitbit): começa lá o exercício e volta aqui." else ""),
            muted = true))
        page.addView(W.card(this) {
            for (s in steps) addView(Ui.row(context, 8).apply {
                addView(Ui.text(context, s.name, 17f), LinearLayout.LayoutParams(0, -2, 1f))
                addView(Ui.text(context, s.target, 17f, bold = true))
            })
        })
        if (!HealthSync.available(this)) {
            page.addView(W.body(this, "Atenção: sem o Health Connect os pontos não podem ser confirmados.", false)
                .apply { setTextColor(Ui.ACCENT) })
        }
        page.addView(W.button(this, "Começar", R.drawable.ic_fitness_center) {
            startedAt = System.currentTimeMillis()
            showSteps()
            if (Fitbit.installed(this)) Fitbit.open(this)
        })
        page.addView(W.button(this, "Agora não", outlined = true) { finish() })
    }

    private fun showSteps() {
        page.removeAllViews()
        val doneCount = steps.count { it.done }
        page.addView(W.big(this, "$doneCount de ${steps.size}", size = 30f))
        page.addView(LinearProgressIndicator(this).apply {
            max = steps.size; progress = doneCount; trackCornerRadius = Ui.dp(context, 4)
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        })
        val current = steps.firstOrNull { !it.done }
        for (s in steps) {
            page.addView(W.card(this, highlight = s == current) {
                addView(Ui.row(context, 8).apply {
                    addView(Ui.text(context, (if (s.done) "✓  " else "") + s.name, 19f, if (s.done) Ui.OK else Ui.TEXT, bold = true),
                        LinearLayout.LayoutParams(0, -2, 1f))
                    addView(Ui.text(context, s.target, 19f, bold = true))
                })
                if (s == current) {
                    if (s.minutes > 0) addView(timerButton(s)) else addView(W.button(context, "Feito", R.drawable.ic_check) {
                        s.done = true; showSteps()
                    })
                }
            })
        }
        if (Fitbit.installed(this)) page.addView(W.button(this, "Abrir a Fitbit", R.drawable.ic_fitness_center, outlined = true) {
            Fitbit.open(this)
        })
        if (current == null) {
            page.addView(W.button(this, "Terminei", R.drawable.ic_check) { finishWorkout() })
        } else {
            page.addView(W.button(this, "Desistir", outlined = true) { timer?.cancel(); finish() })
        }
    }

    private fun timerButton(s: Step): MaterialButton {
        val b = W.button(this, "Começar ${s.minutes}:00", R.drawable.ic_timer) {}
        fun run(ms: Long) {
            b.isEnabled = false
            timer?.cancel()
            timerEnd = System.currentTimeMillis() + ms
            timer = object : CountDownTimer(ms, 1000L) {
                override fun onTick(ms: Long) {
                    val sec = ms / 1000
                    b.text = "%d:%02d".format(sec / 60, sec % 60)
                }
                override fun onFinish() {
                    timerEnd = 0L
                    s.done = true
                    b.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                    showSteps()
                }
            }.start()
        }
        b.setOnClickListener { run(s.minutes * 60_000L) }
        if (timerEnd > 0L) run((timerEnd - System.currentTimeMillis()).coerceAtLeast(1L)) // já estava a contar
        return b
    }

    private fun finishWorkout() {
        val end = System.currentTimeMillis()
        prefs.pendingWorkouts = prefs.pendingWorkouts + PendingWorkout(startedAt, end)
        page.removeAllViews()
        page.addView(W.big(this, "Boa! 💪", size = 36f))
        val status = W.body(this, "A confirmar com a Fitbit…")
        page.addView(status)
        page.addView(W.body(this, "Os pontos chegam quando a pulseira sincronizar com o telemóvel. Para ser mais rápido, " +
            "abre a app da Google Health/Fitbit. O LOCK Down verifica sozinho de 15 em 15 minutos e avisa-te.", muted = true))
        page.addView(W.button(this, "Fechar", outlined = true) { finish() })
        scope.launch {
            val got = try { HealthSync.sync(this@WorkoutActivity) } catch (_: Exception) { emptyList() }
            val mine = got.firstOrNull { it.title == "Treino caseiro" }
            status.text = if (mine != null) "${mine.kcal} kcal → +${mine.points} pontos = +${mine.points / 10} min"
            else "Ainda sem dados da Fitbit. Os pontos aparecem mais tarde."
        }
    }

    override fun onDestroy() {
        timer?.cancel()
        scope.cancel()
        super.onDestroy()
    }
}
