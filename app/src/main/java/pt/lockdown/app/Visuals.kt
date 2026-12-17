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
                val nm = Lang.t(name)
                val tw = label.measureText(nm)
                val cx = ((x0 + x1) / 2 - tw / 2).coerceIn(0f, width - tw)
                canvas.drawText(nm, cx, height - 4 * d, label)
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
class MedalView(ctx: Context, private val emoji: String, private val tier: Int, private val won: Boolean) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val ribbon = Path()

    companion object {
        private fun c(vararg v: Long) = v.map { it.toInt() }.toIntArray()

        /** Aro de cada grau (Plástico … Godlike): escuro, claro, médio, brilho, escuro. */
        private val METALS = listOf(
            c(0xFF4E8FB0, 0xFFBDE6F7, 0xFF7FB8D4, 0xFFE8F8FF, 0xFF4E8FB0), // plástico
            c(0xFF5C3A1E, 0xFFB98552, 0xFF7A4E2A, 0xFFD9A877, 0xFF5C3A1E), // madeira
            c(0xFF8C4A22, 0xFFE0A070, 0xFF9C5A2E, 0xFFF0B888, 0xFF8C4A22), // bronze
            c(0xFF8E9AA6, 0xFFF2F5F8, 0xFFA7B1BB, 0xFFFFFFFF, 0xFF8E9AA6), // prata
            c(0xFFB8860B, 0xFFFFE27A, 0xFFC9952B, 0xFFFFF2B0, 0xFFB8860B), // ouro
            c(0xFF7D97A6, 0xFFE9F4FA, 0xFFAFC6D3, 0xFFFFFFFF, 0xFF7D97A6), // platina
            c(0xFF0B6B43, 0xFF5FE0A0, 0xFF16915C, 0xFFB8FFD9, 0xFF0B6B43), // esmeralda
            c(0xFF7A0A1E, 0xFFFF4D7A, 0xFFB0103A, 0xFFFFB3C6, 0xFF7A0A1E), // rubi
            c(0xFF3FA9D1, 0xFFE8FDFF, 0xFF8AD8F2, 0xFFFFFFFF, 0xFF3FA9D1), // diamante
            c(0xFF4B1F7A, 0xFFC08BFF, 0xFF6E35B0, 0xFFE6D0FF, 0xFF4B1F7A), // master
            c(0xFF2A0606, 0xFFE8C14A, 0xFF8E1010, 0xFFFFE9A6, 0xFF2A0606), // grandmaster
            c(0xFFFF4D4D, 0xFFFFD84D, 0xFF4DFF88, 0xFF4DC3FF, 0xFFC04DFF), // godlike (arco-íris)
        )

        /** Cor do texto do grau. */
        fun tierColor(tier: Int): Int = METALS[tier.coerceIn(0, METALS.size - 1)][1]
    }

    private val metal: IntArray = if (!won)
        intArrayOf(0xFF4A3A40.toInt(), 0xFF6E5C63.toInt(), 0xFF3A2C31.toInt(), 0xFF6E5C63.toInt(), 0xFF4A3A40.toInt())
    else METALS[tier.coerceIn(0, METALS.size - 1)].let { if (tier >= METALS.size - 1) it + it[0] else it }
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

/** Cores de cada nível: cada nível parece melhor do que o anterior (bronze, cobre, prata, ouro, esmeralda…). */
object LevelLook {
    private val TIERS = listOf(
        intArrayOf(0xFF8C4A22.toInt(), 0xFFE0A070.toInt()), // 1 bronze
        intArrayOf(0xFFB0521C.toInt(), 0xFFFFA45C.toInt()), // 2 cobre
        intArrayOf(0xFF8E9AA6.toInt(), 0xFFF2F5F8.toInt()), // 3 prata
        intArrayOf(0xFFC9952B.toInt(), 0xFFFFE27A.toInt()), // 4 ouro
        intArrayOf(0xFF0E8A5F.toInt(), 0xFF5CF2B0.toInt()), // 5 esmeralda
        intArrayOf(0xFF1F5FD1.toInt(), 0xFF7CC4FF.toInt()), // 6 safira
        intArrayOf(0xFF7B2FD0.toInt(), 0xFFD9A6FF.toInt()), // 7 ametista
        intArrayOf(0xFFD12F5B.toInt(), 0xFFFFB3C7.toInt()), // 8 rubi
    )

    /** [escuro, claro] do nível. Depois do 8 continua a rodar, sempre com mais estrelas. */
    fun colors(level: Int): IntArray = TIERS[(level - 1).coerceAtLeast(0) % TIERS.size]
    fun main(level: Int): Int = colors(level)[1]
    /** Estrelas por baixo do número: 1 a 3, e voltam a 1 a cada volta das cores (com um anel a mais). */
    fun stars(level: Int) = ((level - 1) / 3) % 3 + 1
    fun laps(level: Int) = (level - 1) / TIERS.size
}

/**
 * Barra de progresso animada: enche desde o valor que mostrou da última vez, com cor em degradé
 * e um brilho que passa de vez em quando. Cheia, fica verde. [key] lembra o último valor entre ecrãs.
 */
class ProgressBarView(ctx: Context, private val key: String) : View(ctx) {
    var fraction = 0f
        set(v) { field = v.coerceIn(0f, 1f) }
    var colors: IntArray = intArrayOf(0xFFB3262B.toInt(), Ui.ACCENT)
    /** Marcas entre partes (ex.: 5 missões = 5 partes). 0 = sem marcas. */
    var segments = 0

    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private var shown = LAST[key] ?: 0f
    private var shine = -1f
    private var fill: android.animation.ValueAnimator? = null
    private var sweep: android.animation.ValueAnimator? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val from = shown
        fill = android.animation.ValueAnimator.ofFloat(from, fraction).apply {
            duration = if (from == fraction) 0L else 900L
            startDelay = 120L
            interpolator = android.view.animation.DecelerateInterpolator(1.6f)
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
        LAST[key] = fraction
        sweep = android.animation.ValueAnimator.ofFloat(-0.3f, 1.6f).apply {
            duration = 2600L
            startDelay = 1000L
            repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { shine = it.animatedValue as Float; if (shown > 0f) invalidate() }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        fill?.cancel(); sweep?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val rad = h / 2
        p.shader = null
        p.color = 0xFF1C0D13.toInt()
        r.set(0f, 0f, w, h)
        c.drawRoundRect(r, rad, rad, p)
        val full = shown >= 0.999f
        val fw = (w * shown).coerceAtLeast(if (shown > 0f) h else 0f)
        if (fw > 0f) {
            val cols = if (full) intArrayOf(0xFF1FA463.toInt(), Ui.OK) else colors
            p.shader = LinearGradient(0f, 0f, fw, 0f, cols[0], cols[1], Shader.TileMode.CLAMP)
            r.set(0f, 0f, fw, h)
            c.drawRoundRect(r, rad, rad, p)
            // brilho de cima (dá volume)
            p.shader = LinearGradient(0f, 0f, 0f, h, Color.argb(70, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            r.set(0f, 0f, fw, h * 0.55f)
            c.drawRoundRect(r, rad, rad, p)
            // faixa de luz que passa
            if (shine in 0f..1.3f) {
                val x = shine * w
                val band = h * 3
                p.shader = LinearGradient(x - band, 0f, x, 0f, intArrayOf(Color.TRANSPARENT, Color.argb(90, 255, 255, 255),
                    Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
                c.save()
                r.set(0f, 0f, fw, h)
                val clip = Path().apply { addRoundRect(r, rad, rad, Path.Direction.CW) }
                c.clipPath(clip)
                c.drawRect(x - band, 0f, x, h, p)
                c.restore()
            }
        }
        p.shader = null
        if (segments in 2..20) {
            p.color = 0xFF26121A.toInt()
            for (i in 1 until segments) {
                val x = w * i / segments
                c.drawRect(x - d, 0f, x + d, h, p)
            }
        }
    }

    companion object {
        private val LAST = HashMap<String, Float>()
    }
}

/**
 * Emblema do nível: hexágono metálico com a cor do nível, o número ao meio e estrelas por baixo.
 * Do nível 4 para cima tem raios de luz atrás; do 6 para cima os raios rodam devagar.
 */
class LevelBadge(ctx: Context, private val level: Int) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val num = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD; color = Color.WHITE
        setShadowLayer(3f, 0f, 1.5f, 0x88000000.toInt())
    }
    private val hex = Path()
    private val star = Path()
    private var spin = 0f
    private var anim: android.animation.ValueAnimator? = null
    private val cols = LevelLook.colors(level)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (level >= 6) anim = android.animation.ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 24_000L; repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { spin = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDetachedFromWindow() { anim?.cancel(); super.onDetachedFromWindow() }

    private fun hexagon(cx: Float, cy: Float, rad: Float) {
        hex.reset()
        for (i in 0 until 6) {
            val a = Math.toRadians(60.0 * i - 90.0)
            val x = cx + rad * Math.cos(a).toFloat()
            val y = cy + rad * Math.sin(a).toFloat()
            if (i == 0) hex.moveTo(x, y) else hex.lineTo(x, y)
        }
        hex.close()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2
        val cy = h * 0.46f
        val rad = minOf(w, h) * 0.38f
        // raios de luz (nível 4+)
        if (level >= 4) {
            c.save()
            c.rotate(spin, cx, cy)
            p.shader = RadialGradient(cx, cy, rad * 1.6f, intArrayOf((cols[1] and 0x00FFFFFF) or 0x66000000, Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP)
            val rays = 12
            for (i in 0 until rays) {
                val a0 = Math.toRadians(360.0 / rays * i)
                val a1 = Math.toRadians(360.0 / rays * i + 12)
                star.reset()
                star.moveTo(cx, cy)
                star.lineTo(cx + rad * 1.6f * Math.cos(a0).toFloat(), cy + rad * 1.6f * Math.sin(a0).toFloat())
                star.lineTo(cx + rad * 1.6f * Math.cos(a1).toFloat(), cy + rad * 1.6f * Math.sin(a1).toFloat())
                star.close()
                c.drawPath(star, p)
            }
            c.restore()
        }
        // anéis extra por cada volta às cores (nível 9+)
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2 * d
        p.color = cols[1]
        for (i in 1..LevelLook.laps(level).coerceAtMost(3)) {
            hexagon(cx, cy, rad + (3 + 4 * i) * d)
            c.drawPath(hex, p)
        }
        p.style = Paint.Style.FILL
        // aro metálico
        hexagon(cx, cy, rad)
        p.shader = SweepGradient(cx, cy, intArrayOf(cols[0], cols[1], cols[0], cols[1], cols[0]), null)
        c.drawPath(hex, p)
        // centro com luz de cima
        hexagon(cx, cy, rad * 0.82f)
        p.shader = RadialGradient(cx - rad * 0.25f, cy - rad * 0.35f, rad * 1.3f,
            intArrayOf(cols[1], cols[0], (cols[0] and 0x00FFFFFF) or 0xFF000000.toInt()), floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP)
        c.drawPath(hex, p)
        // reflexo
        p.shader = LinearGradient(cx - rad, cy - rad, cx, cy, Color.argb(110, 255, 255, 255), Color.TRANSPARENT,
            Shader.TileMode.CLAMP)
        c.drawPath(hex, p)
        p.shader = null
        // número
        num.textSize = rad * (if (level >= 10) 0.75f else 0.95f)
        c.drawText("$level", cx, cy - (num.descent() + num.ascent()) / 2, num)
        // estrelas por baixo
        val n = LevelLook.stars(level)
        val sr = rad * 0.16f
        val sy = cy + rad + sr * 1.8f
        p.color = cols[1]
        for (i in 0 until n) {
            val sx = cx + (i - (n - 1) / 2f) * sr * 2.6f
            drawStar(c, sx, sy, sr)
        }
    }

    private fun drawStar(c: Canvas, x: Float, y: Float, r: Float) {
        star.reset()
        for (i in 0 until 10) {
            val a = Math.toRadians(36.0 * i - 90.0)
            val rr = if (i % 2 == 0) r else r * 0.45f
            val px = x + rr * Math.cos(a).toFloat()
            val py = y + rr * Math.sin(a).toFloat()
            if (i == 0) star.moveTo(px, py) else star.lineTo(px, py)
        }
        star.close()
        c.drawPath(star, p)
    }
}
