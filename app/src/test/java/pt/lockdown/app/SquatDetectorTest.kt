package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pt.lockdown.app.desafios.SquatDetector
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Simula o acelerómetro a 50 Hz com movimentos verdadeiros e com batota. */
class SquatDetectorTest {
    private val rnd = Random(42)
    private fun noise() = (rnd.nextDouble() - 0.5) * 0.6

    /** Corre o detetor sobre uma aceleração vertical a(t). */
    private fun run(seconds: Double, bias: Double = 0.08, ah: Double = 0.3, gyro: Double = 0.2, a: (Double) -> Double): Int {
        val d = SquatDetector(minDepthM = 0.25)
        var t = 0.0
        while (t < seconds) {
            d.add(t, a(t) + bias + noise(), ah + noise().coerceAtLeast(0.0), gyro)
            t += 0.02
        }
        return d.reps
    }

    /** Agachamentos contínuos: altura = -D/2·(1-cos(2πt/T)). */
    private fun squats(depth: Double, period: Double, n: Int) =
        run(n * period + 1.0) { t ->
            if (t > n * period) 0.0
            else { val w = 2 * PI / period; -depth / 2 * w * w * cos(w * t) }
        }

    @Test fun contaAgachamentosNormais() {
        val reps = squats(depth = 0.40, period = 2.0, n = 15)
        assertTrue("contou $reps", reps in 14..15)
    }

    @Test fun contaAgachamentosLentos() {
        val reps = squats(depth = 0.40, period = 3.5, n = 10)
        assertTrue("contou $reps", reps in 9..10)
    }

    @Test fun contaComPausaNoFundo() {
        // desce 1 s, fica 1,5 s em baixo, sobe 1 s, descansa 0,8 s
        val cycle = 4.3
        val depth = 0.40
        val half = { t: Double -> val w = PI; -depth / 2 * w * w * cos(w * t) } // meio ciclo de 1 s
        val reps = run(8 * cycle + 1) { t ->
            if (t > 8 * cycle) 0.0 else {
                val x = t % cycle
                when {
                    x < 1.0 -> half(x)
                    x < 2.5 -> 0.0
                    x < 3.5 -> half(x - 2.5 + 1.0)
                    else -> 0.0
                }
            }
        }
        assertTrue("contou $reps", reps in 7..8)
    }

    @Test fun abanarNaoConta() {
        val reps = run(20.0, gyro = 2.5) { t -> 15 * sin(2 * PI * 6 * t) }
        assertEquals(0, reps)
    }

    @Test fun abanarDevagarComForcaNaoConta() {
        val reps = run(20.0) { t -> 12 * sin(2 * PI * 3 * t) }
        assertEquals(0, reps)
    }

    @Test fun movimentoCurtoNaoConta() {
        val reps = squats(depth = 0.10, period = 1.5, n = 15)
        assertEquals(0, reps)
    }

    @Test fun demasiadoRapidoNaoConta() {
        val reps = squats(depth = 0.30, period = 0.6, n = 20)
        assertEquals(0, reps)
    }

    @Test fun parado() {
        assertEquals(0, run(30.0) { 0.0 })
    }
}
