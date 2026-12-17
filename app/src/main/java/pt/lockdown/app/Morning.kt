package pt.lockdown.app

/**
 * Regras da manhã (sem Android, para os testes): luz ao acordar, pontos perdidos por demorar
 * a acordar e o bónus do primeiro passo.
 */
object Morning {
    /** A luz começa 10 minutos antes do alarme. */
    const val SUNRISE_MIN = 10
    /** Pontos perdidos por cada minuto a mais até ficares acordado (desafios feitos). */
    const val PENALTY_PER_MIN = 10
    /** Minutos de folga por defeito (o tempo de fazer os desafios). */
    const val GRACE_DEFAULT = 3
    /** Mais do que isto não conta (o alarme ficou a tocar sem ninguém, ou a hora mudou). */
    const val PENALTY_MAX_MIN = 120
    /** Primeiro passo: até 30 minutos depois de desligares o alarme. */
    const val FIRST_STEP_MIN = 30
    /** A localização pode chegar uns minutos atrasada: dá esta folga à saída de casa. */
    const val LEAVE_LATE_MS = 5 * 60_000L
    const val LEAVE_HOME_PTS = 100
    const val DUOLINGO_PTS = 50
    const val HOME_RADIUS_M = 150f

    /** Pontos a perder por teres demorado [ringMs] a desligar o alarme. */
    fun penalty(ringMs: Long, graceMin: Int): Int {
        if (ringMs <= 0L) return 0
        val minutes = (ringMs / 60_000L).toInt().coerceAtMost(PENALTY_MAX_MIN) - graceMin.coerceAtLeast(0)
        return if (minutes > 0) minutes * PENALTY_PER_MIN else 0
    }

    /** Quanto já nasceu o sol: 0 = 10 min antes do alarme, 1 = hora do alarme. */
    fun progress(now: Long, alarmAt: Long): Float =
        (1f - (alarmAt - now) / (SUNRISE_MIN * 60_000f)).coerceIn(0f, 1f)

    /** Brilho do ecrã: começa quase apagado e sobe devagar no início, mais depressa no fim. */
    fun brightness(p: Float): Float {
        val x = p.coerceIn(0f, 1f)
        return 0.01f + 0.99f * x * x
    }

    private val STOPS = floatArrayOf(0f, 0.3f, 0.65f, 1f)
    private val SKY = longArrayOf(0xFF000000, 0xFF3D0A06, 0xFFE8622A, 0xFFFFE9C4)

    /** Cor do céu ao nascer do sol (ARGB). */
    fun sky(p: Float): Int {
        val x = p.coerceIn(0f, 1f)
        var i = 0
        while (i < STOPS.size - 2 && x > STOPS[i + 1]) i++
        val t = (x - STOPS[i]) / (STOPS[i + 1] - STOPS[i])
        return mix(SKY[i].toInt(), SKY[i + 1].toInt(), t)
    }

    fun mix(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun ch(shift: Int): Int {
            val x = (a shr shift) and 0xFF
            val y = (b shr shift) and 0xFF
            return (x + ((y - x) * k)).toInt().coerceIn(0, 255)
        }
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Ainda estás dentro dos 30 minutos do primeiro passo? */
    fun inFirstStep(wokeAt: Long, now: Long, lateMs: Long = 0L): Boolean =
        wokeAt > 0L && now >= wokeAt && now - wokeAt <= FIRST_STEP_MIN * 60_000L + lateMs
}
