package pt.lockdown.app

import android.app.usage.StorageStatsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Process
import android.os.storage.StorageManager

/** Uma app instalada: quando foi usada pela última vez e quanto ocupa. */
data class AppUse(
    val pkg: String,
    val name: String,
    val lastUsed: Long,
    val installed: Long,
    val bytes: Long,
)

/**
 * Limpeza: apps que não abres há mais de 30 dias (e que não acabaste de instalar),
 * da que ocupa mais para a que ocupa menos.
 */
object Cleanup {
    const val DAYS = 30

    fun unused(apps: List<AppUse>, now: Long, days: Int = DAYS): List<AppUse> {
        val cut = now - days * 24 * 60 * 60_000L
        return apps.filter { it.lastUsed < cut && it.installed < cut }.sortedByDescending { it.bytes }
    }

    /** Há quantos dias (texto curto). */
    fun ago(lastUsed: Long, now: Long): String {
        if (lastUsed <= 0L) return "sem uso registado"
        val d = (now - lastUsed) / (24 * 60 * 60_000L)
        return if (d >= 60) "há ${d / 30} meses" else "há $d dias"
    }

    fun size(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> "%.1f GB".format(bytes / 1e9)
        bytes >= 1_000_000L -> "${bytes / 1_000_000L} MB"
        else -> "${(bytes / 1000L).coerceAtLeast(1)} kB"
    }

    /** Lê as apps instaladas por ti (precisa do Acesso de utilização). Demora: chamar fora da linha principal. */
    fun load(ctx: Context): List<AppUse> {
        val pm = ctx.packageManager
        val now = System.currentTimeMillis()
        val usm = ctx.getSystemService(UsageStatsManager::class.java)
        // O Android só guarda alguns meses de uso; mais antigo que isso = sem uso registado.
        val usage = try {
            usm.queryAndAggregateUsageStats(now - 180L * 24 * 60 * 60_000L, now)
        } catch (_: Exception) { emptyMap() }
        val storage = ctx.getSystemService(StorageStatsManager::class.java)
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val pkgs = pm.queryIntentActivities(launcher, 0).map { it.activityInfo.packageName }.toSet()
        return pkgs.mapNotNull { pkg ->
            if (pkg == ctx.packageName || pkg in BlockRules.NEVER_BLOCK) return@mapNotNull null
            try {
                val info = pm.getApplicationInfo(pkg, 0)
                // Só apps que instalaste (as do sistema não se podem desinstalar).
                if (info.flags and ApplicationInfo.FLAG_SYSTEM != 0) return@mapNotNull null
                val bytes = try {
                    val s = storage.queryStatsForPackage(StorageManager.UUID_DEFAULT, pkg, Process.myUserHandle())
                    s.appBytes + s.dataBytes + s.cacheBytes
                } catch (_: Exception) { 0L }
                AppUse(pkg, pm.getApplicationLabel(info).toString(), usage[pkg]?.lastTimeUsed ?: 0L,
                    pm.getPackageInfo(pkg, 0).firstInstallTime, bytes)
            } catch (_: Exception) { null }
        }
    }
}
