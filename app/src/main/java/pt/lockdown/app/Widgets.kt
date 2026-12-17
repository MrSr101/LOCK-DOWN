package pt.lockdown.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ReplacementSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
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

    fun card(ctx: Context, highlight: Boolean = false, padV: Int = 18, body: LinearLayout.() -> Unit): MaterialCardView {
        val inner = Ui.column(ctx, 12).apply {
            val pad = dp(ctx, 18)
            setPadding(pad, dp(ctx, padV), pad, dp(ctx, padV))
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

    /**
     * Secção que abre e fecha (fechada só ocupa uma linha: título, resumo curto e a seta).
     * [onToggle] guarda o estado para a secção não fechar sozinha quando o ecrã é redesenhado.
     */
    fun section(ctx: Context, title: String, summary: String?, open: Boolean, help: String? = null,
                onToggle: (Boolean) -> Unit, body: LinearLayout.() -> Unit): MaterialCardView {
        val content = Ui.column(ctx, 12).apply {
            setPadding(0, dp(ctx, 4), 0, dp(ctx, 6))
            body()
            visibility = if (open) View.VISIBLE else View.GONE
        }
        val sum = summary?.let {
            Ui.text(ctx, it, 14f, Ui.MUTED).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.END
                visibility = if (open) View.INVISIBLE else View.VISIBLE
            }
        }
        val arrow = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_expand)
            setColorFilter(Ui.MUTED)
            rotation = if (open) 180f else 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val header = Ui.row(ctx, 10).apply {
            minimumHeight = dp(ctx, 36)
            addView(Ui.text(ctx, title, 18f, bold = true).apply { maxLines = 1 })
            if (help != null) addView(addHelp(Ui.text(ctx, "", 18f), title, help))
            if (sum != null) addView(sum, LinearLayout.LayoutParams(0, -2, 1f))
            else addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            addView(arrow, LinearLayout.LayoutParams(dp(ctx, 24), dp(ctx, 24)))
            val tv = TypedValue()
            ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            if (tv.resourceId != 0) setBackgroundResource(tv.resourceId)
            contentDescription = "$title. Toca para ${if (open) "fechar" else "abrir"}."
            setOnClickListener {
                val nowOpen = content.visibility != View.VISIBLE
                content.visibility = if (nowOpen) View.VISIBLE else View.GONE
                sum?.visibility = if (nowOpen) View.INVISIBLE else View.VISIBLE
                arrow.animate().rotation(if (nowOpen) 180f else 0f).setDuration(150).start()
                contentDescription = "$title. Toca para ${if (nowOpen) "fechar" else "abrir"}."
                onToggle(nowOpen)
            }
        }
        return card(ctx, padV = 12) {
            addView(header, lp())
            addView(content, lp())
        }
    }

    fun title(ctx: Context, s: String, help: String? = null) =
        Ui.text(ctx, s, 20f, bold = true).also { if (help != null) addHelp(it, s, help) }

    fun label(ctx: Context, s: String, help: String? = null) = Ui.text(ctx, s.uppercase(), 13f, Ui.MUTED).apply {
        letterSpacing = 0.08f
        typeface = Typeface.DEFAULT_BOLD
        if (help != null) addHelp(this, s, help)
    }

    /**
     * Junta um pequeno "?" no fim do texto. Tocar no texto (ou no "?") abre a explicação,
     * em vez de ter descrições compridas por baixo de cada opção.
     */
    fun <T : TextView> addHelp(tv: T, title: String, text: String): T {
        tv.text = SpannableStringBuilder(tv.text).append("\u00A0\u00A0").apply {
            val at = length
            append("?")
            setSpan(HelpBadge(Ui.MUTED, dp(tv.context, 1).toFloat().coerceAtLeast(1.5f)), at, at + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        tv.contentDescription = "$title. Toca para saber o que faz."
        tv.setOnClickListener { showHelp(tv.context, title, text) }
        return tv
    }

    fun showHelp(ctx: Context, title: String, text: String) {
        MaterialAlertDialogBuilder(ctx)
            .setTitle(title)
            .setMessage(text)
            .setPositiveButton("Percebi", null)
            .show()
    }

    /** Círculo pequeno com "?" desenhado ao lado do texto. */
    private class HelpBadge(private val color: Int, private val stroke: Float) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            if (fm != null) {
                val p = paint.fontMetricsInt
                fm.ascent = p.ascent; fm.descent = p.descent; fm.top = p.top; fm.bottom = p.bottom
            }
            return (paint.textSize * 1.2f).toInt()
        }

        override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float,
                          top: Int, y: Int, bottom: Int, paint: Paint) {
            val size = paint.textSize * 1.1f
            val fm = paint.fontMetrics
            val cx = x + paint.textSize * 0.6f
            val cy = y + (fm.ascent + fm.descent) / 2f
            val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = stroke; this.color = this@HelpBadge.color
            }
            canvas.drawCircle(cx, cy, size / 2f - stroke, ring)
            val q = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = this@HelpBadge.color
                textSize = paint.textSize * 0.7f
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
            }
            val qm = q.fontMetrics
            canvas.drawText("?", cx, cy - (qm.ascent + qm.descent) / 2f, q)
        }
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

    fun switchRow(ctx: Context, s: String, on: Boolean, sub: String? = null, help: String? = null,
                  set: (Boolean) -> Unit) = Ui.row(ctx, 12).apply {
        val texts = Ui.column(ctx, 2)
        texts.addView(Ui.text(ctx, s, 16f).also { if (help != null) addHelp(it, s, help) })
        if (sub != null) texts.addView(Ui.text(ctx, sub, 13f, Ui.MUTED))
        addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(MaterialSwitch(ctx).apply { isChecked = on; setOnCheckedChangeListener { _, v -> set(v) } })
    }

    fun stepper(ctx: Context, s: String, value: String, minus: () -> Unit, plus: () -> Unit, help: String? = null) =
        Ui.row(ctx, 8).apply {
        addView(Ui.text(ctx, s, 16f).also { if (help != null) addHelp(it, s, help) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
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

    fun statusDot(ctx: Context, ok: Boolean, s: String, help: String? = null): TextView =
        Ui.text(ctx, (if (ok) "●  " else "○  ") + s, 15f, if (ok) Ui.OK else Ui.ACCENT, bold = true)
            .also { if (help != null) addHelp(it, s, help) }
}
