package pt.lockdown.app

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch

/** Peças de interface Material 3 construídas em código. */
object W {
    fun dp(ctx: Context, v: Int) = Ui.dp(ctx, v)

    private fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(w, h)

    fun page(ctx: Context) = Ui.column(ctx, 14).apply {
        val pad = dp(ctx, 16)
        setPadding(pad, pad, pad, dp(ctx, 96))
    }

    fun card(ctx: Context, highlight: Boolean = false, body: LinearLayout.() -> Unit): MaterialCardView {
        val inner = Ui.column(ctx, 12).apply {
            val pad = dp(ctx, 18)
            setPadding(pad, pad, pad, pad)
            body()
        }
        return MaterialCardView(ctx).apply {
            radius = dp(ctx, 24).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(if (highlight) Ui.CARD2 else Ui.CARD)
            addView(inner)
            layoutParams = lp()
        }
    }

    fun title(ctx: Context, s: String) = Ui.text(ctx, s, 20f, bold = true)

    fun label(ctx: Context, s: String) = Ui.text(ctx, s, 13f, Ui.MUTED).apply {
        isAllCaps = true
        letterSpacing = 0.08f
        typeface = Typeface.DEFAULT_BOLD
    }

    fun body(ctx: Context, s: CharSequence, muted: Boolean = false) =
        Ui.text(ctx, s, 15f, if (muted) Ui.MUTED else Ui.TEXT).apply { setLineSpacing(0f, 1.15f) }

    fun big(ctx: Context, s: String, color: Int = Ui.TEXT, size: Float = 44f) =
        Ui.text(ctx, s, size, color, bold = true)

    fun button(ctx: Context, s: String, icon: Int? = null, outlined: Boolean = false, onClick: () -> Unit): MaterialButton {
        val b = if (outlined) MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        else MaterialButton(ctx)
        return b.apply {
            text = s
            isAllCaps = false
            textSize = 15f
            if (icon != null) setIconResource(icon)
            minHeight = dp(ctx, 52)
            cornerRadius = dp(ctx, 16)
            setOnClickListener { onClick() }
            layoutParams = lp()
        }
    }

    fun switchRow(ctx: Context, s: String, on: Boolean, sub: String? = null, set: (Boolean) -> Unit) = Ui.row(ctx, 12).apply {
        val texts = Ui.column(ctx, 2)
        texts.addView(Ui.text(ctx, s, 16f))
        if (sub != null) texts.addView(Ui.text(ctx, sub, 13f, Ui.MUTED))
        addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(MaterialSwitch(ctx).apply { isChecked = on; setOnCheckedChangeListener { _, v -> set(v) } })
    }

    fun stepper(ctx: Context, s: String, value: String, minus: () -> Unit, plus: () -> Unit) = Ui.row(ctx, 8).apply {
        addView(Ui.text(ctx, s, 16f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fun small(t: String, f: () -> Unit) =
            MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = t; textSize = 18f; minWidth = dp(ctx, 48); minimumWidth = dp(ctx, 48)
                setPadding(0, 0, 0, 0); insetTop = 0; insetBottom = 0
                cornerRadius = dp(ctx, 14)
                setOnClickListener { f() }
            }
        addView(small("−", minus))
        addView(Ui.text(ctx, value, 17f, bold = true).apply { gravity = Gravity.CENTER; minWidth = dp(ctx, 56) })
        addView(small("+", plus))
    }

    /** Linha de estatística: número grande por cima, legenda por baixo. */
    fun stat(ctx: Context, value: String, caption: String): View = Ui.column(ctx, 0).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        addView(Ui.text(ctx, value, 24f, bold = true).apply { gravity = Gravity.CENTER })
        addView(Ui.text(ctx, caption, 12f, Ui.MUTED).apply { gravity = Gravity.CENTER })
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }

    fun statusDot(ctx: Context, ok: Boolean, s: String): TextView =
        Ui.text(ctx, (if (ok) "●  " else "○  ") + s, 15f, if (ok) Ui.OK else Ui.ACCENT, bold = true)
}
