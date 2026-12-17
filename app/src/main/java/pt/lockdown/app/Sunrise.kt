package pt.lockdown.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import java.time.LocalTime

/**
 * Luz ao acordar: 10 minutos antes do alarme o ecrã acende quase apagado, com um céu escuro,
 * e vai clareando até um "nascer do sol" quente à hora do alarme. Só se o ecrã estiver desligado
 * (não te tira o telemóvel se já estiveres a usá-lo).
 */
object Sunrise {
    private const val NOTIF_ID = 31

    fun start(ctx: Context, alarmAt: Long) {
        val pm = ctx.getSystemService(PowerManager::class.java)
        if (pm.isInteractive) return
        val open = Intent(ctx, SunriseActivity::class.java)
            .putExtra(SunriseActivity.EXTRA_AT, alarmAt)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        AlarmService.createChannel(ctx)
        val full = PendingIntent.getActivity(ctx, 31, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, AlarmService.CHANNEL_ALARM)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(Lang.t("Luz ao acordar"))
            .setContentText(Lang.t("O alarme toca daqui a ${Morning.SUNRISE_MIN} minutos."))
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .setOngoing(true)
            .build()
        try { ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n) } catch (_: Exception) {}
        // Com a permissão de sobreposição a app pode abrir o ecrã diretamente (mais fiável).
        try { ctx.startActivity(open) } catch (_: Exception) {}
    }

    fun stop(ctx: Context) {
        try { ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID) } catch (_: Exception) {}
    }
}

class SunriseActivity : Activity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var alarmAt = 0L
    private lateinit var sky: SkyView
    private lateinit var clock: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setDecorFitsSystemWindows(false)
        window.decorView.windowInsetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        alarmAt = intent.getLongExtra(EXTRA_AT, 0L)
        if (alarmAt == 0L) { finish(); return }
        sky = SkyView(this)
        clock = Ui.text(this, "", 64f, 0xFFFFFFFF.toInt()).apply {
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
        }
        val off = Ui.text(this, "Desligar a luz", 15f, 0xFFFFFFFF.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(context, 18), 0, Ui.dp(context, 18))
            setOnClickListener { finish() }
        }
        setContentView(FrameLayout(this).apply {
            addView(sky, FrameLayout.LayoutParams(-1, -1))
            addView(clock, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = Ui.dp(context, 120) })
            addView(off, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = Ui.dp(context, 40) })
        })
        mainHandler.post(tick)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getLongExtra(EXTRA_AT, 0L).takeIf { it > 0 }?.let { alarmAt = it }
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            // O alarme começou (ou já passou a hora): o nascer do sol acabou.
            if (AlarmService.currentMode != null || now > alarmAt + 60_000L) { finish(); return }
            val p = Morning.progress(now, alarmAt)
            window.attributes = window.attributes.apply { screenBrightness = Morning.brightness(p) }
            sky.progress = p
            val t = LocalTime.now()
            clock.text = "%02d:%02d".format(t.hour, t.minute)
            clock.alpha = 0.15f + 0.5f * p
            mainHandler.postDelayed(this, 1000)
        }
    }

    override fun onStop() {
        super.onStop()
        // Carregaste no botão de ligar ou saíste: a luz desliga-se.
        if (!isChangingConfigurations) finish()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(tick)
        Sunrise.stop(this)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_AT = "alarmAt"
    }
}

/** Céu que passa de noite a nascer do sol, com o sol a subir do fundo do ecrã. */
class SkyView(ctx: Context) : View(ctx) {
    private val skyPaint = Paint()
    private val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    var progress = 0f
        set(v) { field = v; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w == 0f || h == 0f) return
        val p = progress
        skyPaint.shader = LinearGradient(0f, 0f, 0f, h, Morning.sky(p * 0.55f), Morning.sky(p), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, skyPaint)
        // O sol: nasce abaixo do ecrã e sobe até 60% da altura.
        val r = w * 0.32f
        val cy = h + r - (h * 0.4f + r) * p
        val core = Morning.mix(0xFFFF5A1F.toInt(), 0xFFFFF4DC.toInt(), p)
        sunPaint.shader = RadialGradient(w / 2f, cy, r * 2.2f,
            intArrayOf(core, core and 0x00FFFFFF or (0x88 shl 24), core and 0x00FFFFFF),
            floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(w / 2f, cy, r * 2.2f, sunPaint)
    }
}
