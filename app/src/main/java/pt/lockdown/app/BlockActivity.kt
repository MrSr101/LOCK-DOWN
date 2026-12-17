package pt.lockdown.app

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.ViewTreeObserver
import android.view.WindowInsetsController
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher

/**
 * O ecrã de bloqueio a sério: abre por cima da app fechada, que fica em pausa
 * (o vídeo e o som param) e aparece como um ecrã normal do telemóvel.
 * A camada rápida do [BlockService] tapa a app enquanto este ecrã abre.
 */
class BlockActivity : Activity() {
    private var pkg = ""
    private var verdict = BlockRules.Verdict.NO_TIME
    private var backCallback: OnBackInvokedCallback? = null

    private val host = object : BlockScreen.Host {
        override fun dismiss() = finish()
        override fun reveal(pkg: String) {
            // Volta à app tal como estava.
            BlockService.suppress(1_500L)
            try {
                packageManager.getLaunchIntentForPackage(pkg)?.let {
                    startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            } catch (_: Exception) {}
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pal = BlockScreen.Palette(this)
        window.setBackgroundDrawable(ColorDrawable(pal.bg))
        window.setDecorFitsSystemWindows(false)
        val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        // decorView primeiro: sem ela, o Android 14+ fecha a app (insetsController sem janela).
        window.decorView.windowInsetsController?.setSystemBarsAppearance(if (pal.dark) 0 else light, light)
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = OnBackInvokedCallback { leave() }.also {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
            }
        }
        show(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        show(intent)
    }

    private fun show(i: Intent) {
        val p = i.getStringExtra(EXTRA_PKG)
        val v = i.getStringExtra(EXTRA_VERDICT)?.let { runCatching { BlockRules.Verdict.valueOf(it) }.getOrNull() }
        if (p == null || v == null) { finish(); return }
        // Mesmo ecrã que já está à vista? Não o refaz (a contagem da pausa continuaria a saltar).
        if (p == pkg && v == verdict && drawn) return
        pkg = p
        verdict = v
        drawn = false
        val view = BlockScreen.view(this, pkg, verdict, host, animate = !BlockService.coverUp())
        setContentView(view)
        // Logo que este ecrã estiver desenhado, a camada rápida sai (sem piscar).
        view.viewTreeObserver.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
            override fun onDraw() {
                if (drawn) return
                drawn = true
                view.postDelayed({ BlockService.coverReady() }, 60)
                view.post { view.viewTreeObserver.removeOnDrawListener(this) }
            }
        })
    }

    private fun leave() {
        BlockScreen.goHome(this)
        finish()
    }

    @Deprecated("Android 12 e anteriores")
    @Suppress("DEPRECATION")
    override fun onBackPressed() = leave()

    override fun onResume() {
        super.onResume()
        visible = true
    }

    override fun onPause() {
        visible = false
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        // Saíste para outro sítio: este ecrã não fica guardado em lado nenhum.
        if (!isChangingConfigurations) finish()
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= 33) backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_PKG = "pkg"
        private const val EXTRA_VERDICT = "verdict"

        /** O ecrã está à frente. */
        @Volatile var visible = false
        /** O ecrã já foi desenhado pelo menos uma vez. */
        @Volatile var drawn = false

        fun open(ctx: Context, pkg: String, verdict: BlockRules.Verdict) {
            try {
                ctx.startActivity(
                    Intent(ctx, BlockActivity::class.java)
                        .putExtra(EXTRA_PKG, pkg)
                        .putExtra(EXTRA_VERDICT, verdict.name)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                    ActivityOptions.makeCustomAnimation(ctx, 0, 0).toBundle()
                )
            } catch (_: Exception) {
                // Se o Android não deixar, a camada rápida continua a tapar a app.
            }
        }
    }
}
