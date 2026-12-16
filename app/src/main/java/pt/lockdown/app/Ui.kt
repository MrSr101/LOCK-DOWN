package pt.lockdown.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Pequenas ajudas para construir o ecrã em código (sem ficheiros de layout). */
object Ui {
    val BG = Color.parseColor("#16090D")
    val CARD = Color.parseColor("#26121A")
    val CARD2 = Color.parseColor("#3A1C27")
    val ACCENT = Color.parseColor("#E5484D")
    val OK = Color.parseColor("#3DD68C")
    val TEXT = Color.parseColor("#F5E9EC")
    val MUTED = Color.parseColor("#B7A2A9")

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun round(color: Int, radiusPx: Float) = GradientDrawable().apply {
        setColor(color); cornerRadius = radiusPx
    }

    fun text(ctx: Context, s: CharSequence, size: Float = 16f, color: Int = TEXT, bold: Boolean = false) =
        TextView(ctx).apply {
            text = s
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    fun button(ctx: Context, label: String, primary: Boolean = true, onClick: () -> Unit) =
        Button(ctx).apply {
            text = label
            isAllCaps = false
            textSize = 16f
            setTextColor(if (primary) Color.WHITE else TEXT)
            background = round(if (primary) ACCENT else CARD2, dp(ctx, 12).toFloat())
            setPadding(dp(ctx, 16), dp(ctx, 10), dp(ctx, 16), dp(ctx, 10))
            setOnClickListener { onClick() }
        }

    fun column(ctx: Context, gapDp: Int = 10) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        dividerDrawable = GradientDrawable().apply { setSize(1, dp(ctx, gapDp)) }
    }

    fun row(ctx: Context, gapDp: Int = 8) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        dividerDrawable = GradientDrawable().apply { setSize(dp(ctx, gapDp), 1) }
    }

    fun card(ctx: Context) = column(ctx).apply {
        background = round(CARD, dp(ctx, 18).toFloat())
        val pad = dp(ctx, 16)
        setPadding(pad, pad, pad, pad)
    }

    fun weight(v: View, w: Float = 1f): View {
        v.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, w)
        return v
    }

    /** O Android 15+ desenha por baixo das barras do sistema: afasta o conteúdo delas e do teclado. */
    fun applyInsets(v: View, extraPx: Int = 0) {
        v.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            view.setPadding(bars.left + extraPx, bars.top + extraPx, bars.right + extraPx, bars.bottom + extraPx)
            insets
        }
    }
}
