package pt.lockdown.app

/**
 * Máximo de minutos seguidos nas apps marcadas (pedido do David, 17 dez): chegando ao limite,
 * as apps fecham e há uma pausa obrigatória, mesmo que ainda haja minutos no banco.
 * "Seguidos" acaba só quando estás o tempo da pausa fora das apps marcadas (sair 1 minuto não recomeça a conta).
 */
object Session {
    const val LIMIT_DEFAULT = 30
    const val BREAK_DEFAULT = 30
    /** Opções do limite (0 = sem limite) e da pausa, em minutos. */
    val LIMITS = listOf(15, 20, 30, 45, 60, 0)
    val BREAKS = listOf(10, 15, 20, 30, 45, 60)
    /** Avisos antes da pausa (minutos que faltam). */
    val WARN_AT = listOf(5, 1)

    /** [used]: ms seguidos; [last]: último instante nas apps; [breakUntil]: fim da pausa obrigatória. */
    data class State(val used: Long = 0L, val last: Long = 0L, val breakUntil: Long = 0L)

    /** Resultado de somar uso: o estado novo, o aviso a dar (minutos que faltam) e se a pausa começou agora. */
    data class Step(val state: State, val warn: Int?, val breakStarted: Boolean)

    fun onBreak(s: State, now: Long) = now < s.breakUntil

    /** Minutos seguidos que contam agora (0 se já estiveste o tempo da pausa fora). */
    fun current(s: State, now: Long, breakMin: Int): Long =
        if (now - s.last >= breakMin * 60_000L) 0L else s.used

    /** Soma [spent] ms passados numa app marcada. */
    fun use(s: State, now: Long, spent: Long, limitMin: Int, breakMin: Int): Step {
        if (limitMin <= 0) return Step(State(0L, now, s.breakUntil), null, false)
        val limit = limitMin * 60_000L
        val before = current(s, now, breakMin)
        val after = before + spent.coerceAtLeast(0L)
        val warn = WARN_AT.lastOrNull { m -> limit - after <= m * 60_000L && limit - before > m * 60_000L && after < limit }
        if (after >= limit) return Step(State(0L, now, now + breakMin * 60_000L), null, true)
        return Step(State(after, now, s.breakUntil), warn, false)
    }

    /** Mais apertado conta já; mais solto (ou desligar) só amanhã. */
    fun limitStricter(new: Int, old: Int) = new > 0 && (old <= 0 || new <= old)
    fun breakStricter(new: Int, old: Int) = new >= old
}

/**
 * Ecrã inteiro quando uma missão fica por fazer (extra dos lembretes, pedido do David, 17 dez):
 * tapa o telemóvel até ele a marcar como feita. Nunca de noite nem antes de desligar o alarme,
 * e deixa sempre passar chamadas, mapas e a emergência.
 */
object Overdue {
    const val DELAY_DEFAULT = 30
    /** Minutos depois da hora da missão (-1 = desligado). */
    val DELAYS = listOf(0, 15, 30, 60, 120, -1)
    /** Tempo a carregar em "Já fiz" (um toque por engano não conta). */
    const val HOLD_MS = 1_500L

    /** Apps que o ecrã nunca tapa: chamadas, emergência, navegação (anda de mota) e o próprio LOCK Down. */
    val SAFE = BlockRules.NEVER_BLOCK - "com.sec.android.app.launcher" + setOf(
        "com.samsung.android.app.contacts",
        "com.google.android.contacts",
        "com.samsung.android.app.telephonyui",
        "com.samsung.android.emergency",
        "com.android.emergency",
        "com.google.android.apps.safetyhub",
        "com.google.android.apps.maps",
        "com.waze",
        "pt.rotacurva.app",
    )

    /** Pode tapar agora? Só entre acordar (alarme desligado ou 11:00) e a hora de deitar. */
    fun allowedNow(nowMin: Int, bed: Int, morningDone: Boolean): Boolean {
        val since = Plan.minutesSinceBed(nowMin, bed)
        return since == null || (morningDone && nowMin < Plan.NIGHT_END)
    }

    /** A missão das [start] já devia estar feita (passaram [delay] min) e ainda não é hora de deitar. */
    fun due(start: Int, nowMin: Int, bed: Int, delay: Int): Boolean =
        delay >= 0 && nowMin >= start + delay && nowMin < Plan.missionEnd(start, bed)

    fun stricter(new: Int, old: Int) = new >= 0 && (old < 0 || new <= old)

    fun delayText(d: Int) = when {
        d < 0 -> "Desligado"
        d == 0 -> "À hora"
        d < 60 -> "$d min depois"
        else -> "${d / 60} h depois"
    }
}
