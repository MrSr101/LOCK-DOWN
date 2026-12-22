package pt.lockdown.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Atualização automática: de 6 em 6 horas (e ao abrir a app) vê se há versão nova no GitHub.
 * Se houver, descarrega e instala. Na primeira vez o Android pede um toque em "Atualizar";
 * depois disso, como foi o LOCK Down a instalar-se, as atualizações seguintes podem ser silenciosas.
 */
object Updater {
    private const val BASE = "https://github.com/MrSr101/LOCK-DOWN/releases/download/ultima/"
    private const val CHECK_EVERY_MS = 6 * 60 * 60_000L

    sealed class Result {
        data object Skipped : Result()
        data object UpToDate : Result()
        data object NoPermission : Result()
        data class Installing(val version: Long) : Result()
        data class Failed(val why: String) : Result()
    }

    fun currentVersion(ctx: Context): Long = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    fun canInstall(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()

    private fun open(url: String): HttpURLConnection {
        var u = URL(url)
        repeat(5) {
            val c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            val code = c.responseCode
            if (code in 300..399) {
                u = URL(u, c.getHeaderField("Location"))
                c.disconnect()
            } else if (code == 200) {
                return c
            } else {
                c.disconnect()
                throw IllegalStateException("HTTP $code")
            }
        }
        throw IllegalStateException("demasiados redirecionamentos")
    }

    suspend fun check(ctx: Context, force: Boolean): Result = withContext(Dispatchers.IO) {
        val p = Prefs(ctx)
        val now = System.currentTimeMillis()
        if (!force && now - p.lastUpdateCheck < CHECK_EVERY_MS) return@withContext Result.Skipped
        // Nunca a meio de um alarme nem de uma tarefa com tempo (a não ser que carregues em "Procurar").
        if (AlarmService.currentMode != null || !force && p.doRunning) return@withContext Result.Skipped
        p.lastUpdateCheck = now
        try {
            val remote = open(BASE + "versao.txt").inputStream.bufferedReader().use { it.readText() }.trim().toLong()
            if (remote <= currentVersion(ctx)) return@withContext Result.UpToDate
            if (!canInstall(ctx)) return@withContext Result.NoPermission
            val apk = File(ctx.cacheDir, "atualizacao.apk")
            open(BASE + "LOCK-Down.apk").inputStream.use { input -> apk.outputStream().use { input.copyTo(it) } }
            try { install(ctx, apk) } finally { apk.delete() } // a sessão já tem uma cópia: não ocupa 17 MB à toa
            Result.Installing(remote)
        } catch (e: Exception) {
            Result.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun install(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("lockdown.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val status = PendingIntent.getBroadcast(
                ctx, 9, Intent(ctx, UpdateReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE // o sistema junta o estado
            )
            session.commit(status.intentSender)
        }
    }
}

/** Recebe o estado da instalação. Se o Android pedir confirmação, mostra-a. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try { if (confirm != null) ctx.startActivity(confirm) } catch (_: Exception) {
                    Notify.points(ctx, "Atualização do LOCK Down", "Abre a app para acabar de atualizar.")
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> Notify.points(ctx, "Atualização do LOCK Down falhou",
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Tenta outra vez em Definições.")
        }
    }
}
