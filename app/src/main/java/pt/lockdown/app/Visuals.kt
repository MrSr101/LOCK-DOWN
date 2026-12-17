package pt.lockdown.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Path
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View

/**
 * Gráfico de barras simples (uma série): barras finas com o topo arredondado, grelha discreta,
 * rótulo só na última barra e na maior. Tocar numa barra mostra o valor dela.
 */
class BarChart(ctx: Context) : View(ctx) {
    var bars: List<Pair<String, Long>> = emptyList()
        set(v) { field = v; selected = -1; invalidate() }
    var format: (Long) -> String = { it.toString() }
    var color = Ui.ACCENT
    private var selected = -1

    private val d = ctx.resources.displayMetrics.density
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.CARD2; strokeWidth = d }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.MUTED; textSize = 11 * d }
    private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Ui.TEXT; textSize = 12 * d; typeface = Typeface.DEFAULT_BOLD
    }
    private val r = RectF()

    private val top = 22 * d
    private val bottom = 20 * d

    private fun slot() = if (bars.isEmpty()) 0f else width.toFloat() / bars.size

    override fun onDraw(canvas: Canvas) {
        if (bars.isEmpty()) return
        val h = height - top - bottom
        val max = bars.maxOf { it.second }.coerceAtLeast(1L).toFloat()
        // grelha: só a linha de base e a do meio
        canvas.drawLine(0f, top + h, width.toFloat(), top + h, grid)
        canvas.drawLine(0f, top + h / 2, width.toFloat(), top + h / 2, grid)
        val slot = slot()
        val gap = maxOf(2 * d, slot * 0.25f)
        val best = bars.indices.maxByOrNull { bars[it].second } ?: -1
        bars.forEachIndexed { i, (name, v) ->
            val x0 = i * slot + gap / 2
            val x1 = (i + 1) * slot - gap / 2
            val y = top + h - h * (v / max)
            barPaint.color = if (selected == -1 || selected == i) color else (color and 0x00FFFFFF) or 0x55000000
            val rad = minOf(4 * d, (x1 - x0) / 2)
            // topo arredondado, base direita (assente na linha de base)
            r.set(x0, y, x1, top + h)
            if (v > 0) {
                canvas.drawRoundRect(r, rad, rad, barPaint)
                canvas.drawRect(x0, minOf(y + rad, top + h), x1, top + h, barPaint)
            }
            val show = i == selected || (selected == -1 && (i == bars.lastIndex || i == best))
            if (show) {
                val t = format(v)
                val tw = value.measureText(t)
                val cx = ((x0 + x1) / 2 - tw / 2).coerceIn(0f, width - tw)
                canvas.drawText(t, cx, y - 6 * d, value)
            }
            // rótulos do eixo: a primeira, a última e a escolhida
            if (i == 0 || i == bars.lastIndex || i == selected) {
                val tw = label.measureText(name)
                val cx = ((x0 + x1) / 2 - tw / 2).coerceIn(0f, width - tw)
                canvas.drawText(name, cx, height - 4 * d, label)
            }
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (bars.isEmpty()) return false
        if (e.action == MotionEvent.ACTION_DOWN || e.action == MotionEvent.ACTION_MOVE) {
            val i = (e.x / slot()).toInt().coerceIn(0, bars.lastIndex)
            if (i != selected) { selected = i; invalidate() }
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
        if (e.action == MotionEvent.ACTION_UP) performClick()
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }
}

/**
 * Medalha desenhada: aro metálico (bronze, prata ou ouro), disco com brilho, fitas em baixo e o símbolo
 * ao meio. As que faltam ficam cinzentas com um cadeado.
 */
class MedalView(ctx: Context, private val emoji: String, private val tier: Medals.Tier, private val won: Boolean) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val ribbon = Path()

    private val metal: IntArray = when {
        !won -> intArrayOf(0xFF4A3A40.toInt(), 0xFF6E5C63.toInt(), 0xFF3A2C31.toInt(), 0xFF6E5C63.toInt(), 0xFF4A3A40.toInt())
        tier == Medals.Tier.GOLD -> intArrayOf(0xFFB8860B.toInt(), 0xFFFFE27A.toInt(), 0xFFC9952B.toInt(), 0xFFFFF2B0.toInt(), 0xFFB8860B.toInt())
        tier == Medals.Tier.SILVER -> intArrayOf(0xFF8E9AA6.toInt(), 0xFFF2F5F8.toInt(), 0xFFA7B1BB.toInt(), 0xFFFFFFFF.toInt(), 0xFF8E9AA6.toInt())
        else -> intArrayOf(0xFF8C4A22.toInt(), 0xFFE0A070.toInt(), 0xFF9C5A2E.toInt(), 0xFFF0B888.toInt(), 0xFF8C4A22.toInt())
    }
    private val ribbonColors = if (won) intArrayOf(Ui.ACCENT, 0xFFB3262B.toInt()) else intArrayOf(0xFF3A2C31.toInt(), 0xFF2E2328.toInt())

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2
        val rad = minOf(w, h * 0.82f) / 2 * 0.92f
        val cy = rad + 2 * d
        // fitas
        p.shader = null
        for ((i, dir) in listOf(-1, 1).withIndex()) {
            ribbon.reset()
            ribbon.moveTo(cx + dir * rad * 0.15f, cy + rad * 0.5f)
            ribbon.lineTo(cx + dir * rad * 0.62f, cy + rad * 0.5f)
            ribbon.lineTo(cx + dir * rad * 0.55f, h - 2 * d)
            ribbon.lineTo(cx + dir * rad * 0.36f, h - 10 * d)
            ribbon.lineTo(cx + dir * rad * 0.15f, h - 2 * d)
            ribbon.close()
            p.color = ribbonColors[i]
            c.drawPath(ribbon, p)
        }
        // aro metálico
        p.shader = SweepGradient(cx, cy, metal, null)
        c.drawCircle(cx, cy, rad, p)
        // disco interior com luz de cima
        val inner = rad * 0.8f
        p.shader = RadialGradient(cx - inner * 0.3f, cy - inner * 0.4f, inner * 1.4f,
            intArrayOf(metal[3], metal[1], metal[0]), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, inner, p)
        // brilho em arco
        if (won) {
            p.shader = LinearGradient(cx - inner, cy - inner, cx, cy, Color.argb(150, 255, 255, 255), Color.TRANSPARENT,
                Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, inner * 0.92f, p)
        }
        p.shader = null
        text.textSize = inner * 0.95f
        text.alpha = if (won) 255 else 140
        val t = if (won) emoji else "🔒"
        val y = cy - (text.descent() + text.ascent()) / 2
        c.drawText(t, cx, y, text)
    }
}
