package pt.lockdown.app.desafios

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import pt.lockdown.app.AlarmState
import pt.lockdown.app.CameraFeed
import pt.lockdown.app.PhotoMatch
import pt.lockdown.app.PhotoObject
import pt.lockdown.app.Ui
import kotlin.math.sqrt

/**
 * Ir até um objeto autorizado (ex.: lavatório, cafeteira) e tirar-lhe uma foto.
 * A foto só existe na memória enquanto é comparada: não fica guardada.
 */
class PhotoChallenge(ctx: Context, difficulty: Int, private val obj: PhotoObject) :
    Challenge(ctx, difficulty), SensorEventListener {
    override val title = "Foto"

    private var feed: CameraFeed? = null
    private val sm = ctx.getSystemService(SensorManager::class.java)
    private var finished = false
    private var busy = false
    private var fails = 0
    private var blind = 0

    /** Se a câmara não funcionar de todo, não há forma honesta de fazer o desafio: passa à frente. */
    private fun skip(status: android.widget.TextView, why: String) {
        if (finished) return
        finished = true
        status.text = "$why Passa ao seguinte."
        status.postDelayed({ onDone() }, 3000)
    }

    override fun createView(): View {
        val col = Ui.column(ctx, 14)
        col.addView(Ui.text(ctx, "Vai até: ${obj.name}", 28f, bold = true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-1, -2))
        col.addView(Ui.text(ctx, "Aponta a câmara e tira a foto. A foto não fica guardada.", 15f, Ui.MUTED)
            .apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
        val f = CameraFeed(ctx, null)
        feed = f
        val frame = FrameLayout(ctx).apply {
            background = Ui.round(Ui.CARD2, Ui.dp(ctx, 20).toFloat())
            clipToOutline = true
            addView(f.view, FrameLayout.LayoutParams(-1, -1))
        }
        col.addView(frame, LinearLayout.LayoutParams(-1, Ui.dp(ctx, 340)))
        val status = Ui.text(ctx, "", 17f).apply { gravity = Gravity.CENTER }
        col.addView(status, LinearLayout.LayoutParams(-1, -2))
        val shoot = Ui.button(ctx, "📸  Tirar foto") {}
        shoot.setOnClickListener {
            if (busy || finished) return@setOnClickListener
            busy = true
            status.text = "A ver…"
            f.capture { emb ->
                busy = false
                if (emb == null) {
                    if (++blind >= 5) skip(status, "A câmara não está a dar imagem.")
                    else status.text = "Não deu para ver bem. Tenta outra vez."
                    return@capture
                }
                val sim = PhotoMatch.best(emb, obj.refs)
                if (sim >= obj.threshold) {
                    finished = true
                    status.text = "✅ É mesmo: ${obj.name}!"
                    status.postDelayed({ onDone() }, 800)
                } else {
                    fails++
                    onMistake()
                    status.text = "Não parece ${obj.name} (${(sim * 100).toInt()}%). " +
                        if (fails >= 3) "Tenta do mesmo sítio e ângulo das fotos que guardaste." else "Chega mais perto."
                }
            }
        }
        col.addView(shoot, LinearLayout.LayoutParams(-1, Ui.dp(ctx, 60)))
        f.onError = { skip(status, "Não consegui abrir a câmara.") }
        f.start()
        // Andar com o telemóvel na mão conta como "estar a fazer o desafio" (o alarme fica calado).
        sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        return col
    }

    override fun onSensorChanged(e: SensorEvent) {
        val a = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
        if (a > 0.8f) AlarmState.lastInteraction = System.currentTimeMillis()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun dispose() {
        sm.unregisterListener(this)
        feed?.stop()
        feed = null
    }
}
