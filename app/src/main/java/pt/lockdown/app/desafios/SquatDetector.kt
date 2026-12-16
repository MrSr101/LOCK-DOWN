package pt.lockdown.app.desafios

import kotlin.math.PI
import kotlin.math.abs

/**
 * Conta agachamentos a partir da aceleração vertical do telemóvel (seguro junto ao peito).
 *
 * Como funciona: a aceleração vertical é integrada duas vezes para estimar a altura do
 * telemóvel. Para a deriva não crescer, os integradores "esquecem" devagar (filtro passa-alto
 * a ~0,1 Hz), o que quase não afeta movimentos de 1–3 s como um agachamento.
 * Uma repetição conta quando a altura desce pelo menos [minDepthM] e volta a subir.
 *
 * Proteção contra batota:
 *  - abanar o telemóvel dá acelerações fortes mas deslocamentos de 1–2 cm: não chega à profundidade;
 *  - repetições com menos de [minRepSeconds] não contam ("demasiado rápido");
 *  - muitas inversões de aceleração numa repetição = abanar;
 *  - movimento mais lateral do que vertical, ou o telemóvel a rodar muito, não conta.
 * Não consegue distinguir um agachamento de baixar e subir o braço 25+ cm devagar.
 */
class SquatDetector(
    private val minDepthM: Double = 0.25,
    private val minRepSeconds: Double = 0.9,
) {
    enum class Feedback { REP, TOO_FAST, TOO_SHALLOW, SHAKING, SIDEWAYS, ROTATING }

    var reps = 0
        private set

    /** Altura estimada (m), útil para mostrar uma barra. */
    var height = 0.0
        private set

    private val rc = 1.0 / (2 * PI * 0.1)
    private var lastT = Double.NaN
    private var vel = 0.0
    private var avSmooth = 0.0

    // máquina de estados
    private var descending = false
    private var peak = 0.0
    private var peakT = 0.0
    private var valley = 0.0

    // estatísticas desde o último pico
    private var sumAv = 0.0
    private var sumAh = 0.0
    private var sumGyro = 0.0
    private var samples = 0
    private var signChanges = 0
    private var lastSign = 0

    private var lastShallowT = -10.0

    /**
     * @param t tempo em segundos
     * @param av aceleração vertical sem gravidade (m/s², positiva para cima)
     * @param ah módulo da aceleração horizontal (m/s²)
     * @param gyro velocidade de rotação (rad/s), 0 se não houver giroscópio
     */
    fun add(t: Double, av: Double, ah: Double, gyro: Double): Feedback? {
        if (lastT.isNaN()) { lastT = t; return null }
        val dt = (t - lastT).coerceIn(0.0, 0.1)
        lastT = t
        if (dt <= 0.0) return null

        avSmooth += 0.3 * (av - avSmooth)
        val alpha = rc / (rc + dt)
        vel = alpha * (vel + av * dt)
        height = alpha * (height + vel * dt)

        sumAv += abs(avSmooth); sumAh += ah; sumGyro += gyro; samples++
        val sign = if (avSmooth > 1.0) 1 else if (avSmooth < -1.0) -1 else 0
        if (sign != 0) {
            if (lastSign != 0 && sign != lastSign) signChanges++
            lastSign = sign
        }

        if (!descending) {
            if (height > peak) {
                peak = height; peakT = t; valley = height; resetStats()
            } else if (height < valley) {
                valley = height
            }
            if (peak - height >= minDepthM) {
                descending = true
            } else if (peak - valley > 0.07 && height > valley + 0.05) {
                // desceu um pouco e voltou a subir sem chegar à profundidade
                peak = height; peakT = t; valley = height; resetStats()
                if (t - lastShallowT > 2.5) { lastShallowT = t; return Feedback.TOO_SHALLOW }
            }
            return null
        }

        // a descer / no fundo
        if (height < valley) valley = height
        if (height > valley + 0.75 * minDepthM) {
            val verdict = judge(t)
            descending = false
            peak = height; peakT = t; valley = height
            resetStats()
            if (verdict == Feedback.REP) reps++
            return verdict
        }
        return null
    }

    private fun judge(t: Double): Feedback {
        val n = samples.coerceAtLeast(1)
        val meanAv = sumAv / n
        val meanAh = sumAh / n
        val meanGyro = sumGyro / n
        return when {
            signChanges > 6 -> Feedback.SHAKING
            t - peakT < minRepSeconds -> Feedback.TOO_FAST
            meanGyro > 1.5 -> Feedback.ROTATING
            meanAh > 1.5 * meanAv + 0.3 -> Feedback.SIDEWAYS
            else -> Feedback.REP
        }
    }

    private fun resetStats() {
        sumAv = 0.0; sumAh = 0.0; sumGyro = 0.0; samples = 0; signChanges = 0; lastSign = 0
    }
}
