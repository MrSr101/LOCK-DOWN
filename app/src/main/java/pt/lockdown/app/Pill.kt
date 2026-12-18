package pt.lockdown.app

/** Texto do temporizador discreto: "45:07" ou "1:02:30". */
object Pill {
    fun format(ms: Long): String {
        val s = (ms.coerceAtLeast(0L) + 999L) / 1000L
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }
}
