package pt.lockdown.app

/**
 * Regras fixas do bloqueio. Não há botão para desligar.
 *  - Das 22:00 às 11:00: sempre fechado, mesmo com minutos ganhos.
 *  - Das 11:00 às 22:00: fechado, a não ser que tenhas minutos ganhos com treinos.
 */
object BlockRules {
    /** Começa às 22:00. */
    const val START_MINUTE = 22 * 60

    /** Acaba às 11:00. */
    const val END_MINUTE = 11 * 60

    val PACKAGES = setOf(
        "com.instagram.android",
        "com.instagram.lite",
        "com.facebook.katana",
        "com.facebook.lite",
        "com.zhiliaoapp.musically",      // TikTok
        "com.zhiliaoapp.musically.go",   // TikTok Lite
        "com.ss.android.ugc.trill",      // TikTok (outras regiões)
    )

    fun isBlockedTime(hour: Int, minute: Int): Boolean {
        val m = hour * 60 + minute
        return m >= START_MINUTE || m < END_MINUTE
    }

    fun isWatched(pkg: String?) = pkg != null && pkg in PACKAGES

    enum class Verdict { ALLOWED, NIGHT, NO_TIME, SPENDING }

    fun decide(pkg: String?, hour: Int, minute: Int, bankMs: Long): Verdict = when {
        !isWatched(pkg) -> Verdict.ALLOWED
        isBlockedTime(hour, minute) -> Verdict.NIGHT
        bankMs <= 0L -> Verdict.NO_TIME
        else -> Verdict.SPENDING
    }
}
