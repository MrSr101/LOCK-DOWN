package pt.lockdown.app

/**
 * Regras do bloqueio. Não há botão para desligar (só a emergência, com código de outra pessoa).
 *  - Das 22:00 às 11:00: sempre fechado, mesmo com minutos ganhos.
 *  - Das 11:00 às 22:00: fechado, a não ser que tenhas minutos ganhos com treinos.
 */
object BlockRules {
    /** Começa às 22:00. */
    const val START_MINUTE = 22 * 60

    /** Acaba às 11:00. */
    const val END_MINUTE = 11 * 60

    val DEFAULT_PACKAGES = setOf(
        "com.instagram.android",
        "com.instagram.lite",
        "com.facebook.katana",
        "com.facebook.lite",
        "com.zhiliaoapp.musically",      // TikTok
        "com.zhiliaoapp.musically.go",   // TikTok Lite
        "com.ss.android.ugc.trill",      // TikTok (outras regiões)
    )

    /** Nunca se podem bloquear: precisas delas para emergências e para gerir o telemóvel. */
    val NEVER_BLOCK = setOf(
        "pt.lockdown.app",
        "com.android.settings",
        "com.android.systemui",
        "com.samsung.android.dialer",
        "com.google.android.dialer",
        "com.android.dialer",
        "com.samsung.android.incallui",
        "com.android.phone",
        "com.sec.android.app.launcher",
        // ecrãs do sistema para instalar a atualização e dar permissões (também no modo foco)
        "com.google.android.packageinstaller",
        "com.android.packageinstaller",
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.google.android.apps.healthdata",
    )

    fun isBlockedTime(hour: Int, minute: Int): Boolean {
        val m = hour * 60 + minute
        return m >= START_MINUTE || m < END_MINUTE
    }

    /**
     * PASS = a usar tempo comprado na loja para esta app; FOCUS = modo foco (só apps permitidas);
     * CLOCK = a data/hora do telemóvel está em manual (as apps bloqueadas ficam fechadas até voltar a automática).
     * MINDFUL não sai de [decide]: é o serviço a mostrar a pausa consciente antes de SPENDING.
     * BREAK (pausa obrigatória depois de X min seguidos) e MISSION (missão em atraso tapa tudo) também vêm do serviço.
     * WEB: navegador fechado porque o bloqueio de sites está ligado mas não está a funcionar (VPN desligada ou DNS privado).
     */
    enum class Verdict { ALLOWED, NIGHT, NO_TIME, NEED_DUOLINGO, SPENDING, PASS, FOCUS, MINDFUL, CLOCK, BREAK, MISSION, WEB, HOLIDAY }

    fun decide(
        pkg: String?,
        blocked: Set<String>,
        hour: Int,
        minute: Int,
        bankMs: Long,
        paused: Boolean = false,
        duolingoDone: Boolean = true,
        focus: Boolean = false,
        focusAllowed: Set<String> = emptySet(),
        passMs: Long = 0L,
        /** Data e hora automáticas ligadas? Com a hora à mão dava para "passar" para de dia. */
        clockOk: Boolean = true,
    ): Verdict = when {
        pkg == null || pkg in NEVER_BLOCK || paused -> Verdict.ALLOWED
        // no foco, uma app permitida continua a seguir as regras normais (o Instagram não abre à noite)
        focus && pkg !in focusAllowed -> Verdict.FOCUS
        pkg !in blocked -> Verdict.ALLOWED
        !clockOk -> Verdict.CLOCK
        isBlockedTime(hour, minute) -> Verdict.NIGHT
        !duolingoDone -> Verdict.NEED_DUOLINGO
        passMs > 0L -> Verdict.PASS
        bankMs <= 0L -> Verdict.NO_TIME
        else -> Verdict.SPENDING
    }

    /**
     * Férias: de dia as apps abrem sem gastar minutos; à noite abrem, mas gastam minutos como num
     * dia normal (pedido do David, 17 dez). [accepted]: já viu o aviso da noite há pouco.
     */
    fun holiday(v: Verdict, bankMs: Long, passMs: Long, night: Boolean, accepted: Boolean): Verdict = when {
        !night && v in setOf(Verdict.NO_TIME, Verdict.NEED_DUOLINGO, Verdict.SPENDING, Verdict.PASS) -> Verdict.ALLOWED
        night && v == Verdict.NIGHT -> when {
            passMs > 0L -> if (accepted) Verdict.PASS else Verdict.HOLIDAY
            bankMs <= 0L -> Verdict.NO_TIME
            accepted -> Verdict.SPENDING
            else -> Verdict.HOLIDAY
        }
        else -> v
    }
}
