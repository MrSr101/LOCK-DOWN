package pt.lockdown.app.desafios

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import pt.lockdown.app.AlarmState
import pt.lockdown.app.Ui
import kotlin.math.sqrt

/**
 * Agachamentos contados pelo acelerómetro. Segura o telemóvel junto ao peito, com as duas mãos.
 */
class SquatChallenge(
    ctx: Context,
    difficulty: Int,
    private val target: Int,
    depthCm: Int,
) : Challenge(ctx, difficulty), SensorEventListener {
    override val title = "Agachamentos"

    private val sm = ctx.getSystemService(SensorManager::class.java)
    private val detector = SquatDetector(minDepthM = depthCm / 100.0)
    private val gravity = FloatArray(3)
    private var hasGravity = false
    private var gyro = 0.0
    private lateinit var count: android.widget.TextView
    private lateinit var status: android.widget.TextView
    private lateinit var bar: ProgressBar
    private var finished = false

    override fun createView(): View {
        val col = Ui.column(ctx, 16)
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.addView(Ui.text(ctx,
            "Segura o telemóvel junto ao peito com as duas mãos e faz agachamentos até as coxas ficarem paralelas ao chão.",
            16f, Ui.MUTED))
        count = Ui.text(ctx, "0 / $target", 64f, bold = true).apply { gravity = Gravity.CENTER }
        status = Ui.text(ctx, "À espera do primeiro…", 18f).apply { gravity = Gravity.CENTER }
        bar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(ctx, 14))
        }
        col.addView(count, LinearLayout.LayoutParams(-1, -2))
        col.addView(status, LinearLayout.LayoutParams(-1, -2))
        col.addView(Ui.text(ctx, "Profundidade", 13f, Ui.MUTED))
        col.addView(bar)

        val lin = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        val grav = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
        if (lin == null || grav == null) {
            // Sem sensores: não há forma honesta de contar, por isso o desafio dá-se por feito.
            status.text = "Este telemóvel não tem os sensores necessários."
            count.postDelayed({ onDone() }, 2000)
            return col
        }
        sm.registerListener(this, grav, SensorManager.SENSOR_DELAY_GAME)
        sm.registerListener(this, lin, SensorManager.SENSOR_DELAY_GAME)
        sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        return col
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_GRAVITY -> { e.values.copyInto(gravity, 0, 0, 3); hasGravity = true }
            Sensor.TYPE_GYROSCOPE -> {
                val (x, y, z) = Triple(e.values[0], e.values[1], e.values[2])
                gyro = sqrt((x * x + y * y + z * z).toDouble())
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> if (hasGravity && !finished) handleLinear(e)
        }
    }

    private fun handleLinear(e: SensorEvent) {
        val g = sqrt((gravity[0] * gravity[0] + gravity[1] * gravity[1] + gravity[2] * gravity[2]).toDouble())
        if (g < 1.0) return
        val ux = gravity[0] / g; val uy = gravity[1] / g; val uz = gravity[2] / g
        val ax = e.values[0]; val ay = e.values[1]; val az = e.values[2]
        // O sensor de gravidade aponta para cima quando o telemóvel está parado: av > 0 = a subir.
        val av = ax * ux + ay * uy + az * uz
        val hx = ax - av * ux; val hy = ay - av * uy; val hz = az - av * uz
        val ah = sqrt(hx * hx + hy * hy + hz * hz)
        val fb = detector.add(e.timestamp / 1e9, av, ah, gyro)
        bar.progress = ((-detector.height) / 0.5 * 100).toInt().coerceIn(0, 100)
        if (fb != null) show(fb)
    }

    private fun show(fb: SquatDetector.Feedback) {
        status.setTextColor(if (fb == SquatDetector.Feedback.REP) Ui.OK else Ui.ACCENT)
        status.text = when (fb) {
            SquatDetector.Feedback.REP -> "Boa!"
            SquatDetector.Feedback.TOO_FAST -> "Demasiado rápido, não contou"
            SquatDetector.Feedback.TOO_SHALLOW -> "Desce mais"
            SquatDetector.Feedback.SHAKING -> "Abanar o telemóvel não conta"
            SquatDetector.Feedback.SIDEWAYS -> "Movimento de lado não conta"
            SquatDetector.Feedback.ROTATING -> "Segura o telemóvel firme, sem o rodar"
        }
        // Só um agachamento que conta mantém o silêncio (se carregaste em "Silenciar"); abanar não cala o alarme.
        if (fb == SquatDetector.Feedback.REP) AlarmState.lastInteraction = maxOf(AlarmState.lastInteraction, System.currentTimeMillis()) else onMistake()
        count.text = "${detector.reps} / $target"
        if (detector.reps >= target && !finished) {
            finished = true
            dispose()
            count.postDelayed({ onDone() }, 400)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun dispose() = sm.unregisterListener(this)
}
