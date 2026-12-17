package pt.lockdown.app

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import java.io.File

/**
 * Guarda o erro quando a app fecha sozinha, para o David o poder copiar e mandar
 * (aparece ao abrir a app e em Definições › Atualizações).
 */
class LockApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Antes de tudo: numa app que já estava em uso, as missões e apps de origem ficam como estavam.
        try { Prefs(this).keepPersonalDefaults() } catch (_: Throwable) {}
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { Crash.save(this, t, e) } catch (_: Throwable) {}
            previous?.uncaughtException(t, e)
        }
        // Sem número no ícone: apaga os canais antigos (os novos são criados sem número).
        try { Channels.cleanup(getSystemService(android.app.NotificationManager::class.java)) } catch (_: Exception) {}
        // Idioma: traduz cada ecrã que abre.
        try { Lang.init(this) } catch (_: Throwable) {}
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityPostCreated(a: android.app.Activity, b: android.os.Bundle?) = Lang.watch(a.window?.decorView)
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityStarted(a: android.app.Activity) {}
            override fun onActivityResumed(a: android.app.Activity) = Lang.watch(a.window?.decorView)
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivityStopped(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
    }
}

object Crash {
    private fun file(ctx: Context) = File(ctx.filesDir, "ultimo-erro.txt")

    fun save(ctx: Context, t: Thread, e: Throwable) {
        val v = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Exception) { "?" }
        val text = buildString {
            append("LOCK Down ").append(v).append(" (").append(Updater.currentVersion(ctx)).append(")\n")
            append(java.time.LocalDateTime.now().withNano(0)).append(" · ").append(t.name).append("\n\n")
            append(android.util.Log.getStackTraceString(e).lines().take(60).joinToString("\n"))
        }
        file(ctx).writeText(text)
        ctx.getSharedPreferences("erro", Context.MODE_PRIVATE).edit().putBoolean("novo", true).commit()
    }

    /** O último erro guardado (ou null). */
    fun last(ctx: Context): String? = file(ctx).takeIf { it.exists() }?.readText()

    /** Há um erro que ainda não mostrámos? (marca-o como visto) */
    fun takeNew(ctx: Context): String? {
        val p = ctx.getSharedPreferences("erro", Context.MODE_PRIVATE)
        if (!p.getBoolean("novo", false)) return null
        p.edit().putBoolean("novo", false).apply()
        return last(ctx)
    }

    fun copy(ctx: Context, text: String) {
        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Erro do LOCK Down", text))
    }
}
