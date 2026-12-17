package pt.lockdown.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.time.LocalDate

/** O que aparece na notificação permanente. */
data class StatusData(
    val workoutStreak: Int,
    val wakeStreak: Int,
    val nightStreak: Int,
    val trainedToday: Boolean,
    /** Últimos 7 dias (o último é hoje): treinaste? */
    val week: List<Boolean>,
    val weekLabels: List<String>,
    val nextMilestone: Int,
    val missionsDone: Int,
    val missionsTotal: Int,
    val duoMinutes: Int?,
    val duoNeed: Int,
    val bankMin: Long,
    val paused: Boolean,
    val level: Int = 1,
    val focusLeftMin: Long = 0,
) {
    /** Frase de incentivo para hoje. */
    val nudge: String get() = when {
        paused -> "Pausa de emergência ativa"
        focusLeftMin > 0 -> "🎯 Modo foco: faltam $focusLeftMin min"
        trainedToday && workoutStreak in Streaks.MILESTONES -> "Meta de $workoutStreak dias batida! 🏅"
        trainedToday -> "Faltam ${nextMilestone - workoutStreak} dias para a meta de $nextMilestone 🏅"
        workoutStreak > 0 -> "Treina hoje para não perder os $workoutStreak dias!"
        else -> "Um treino hoje começa a sequência 💪"
    }

    companion object {
        fun from(ctx: Context, p: Prefs, duoDone: Boolean): StatusData {
            val today = LocalDate.now()
            val days = p.workoutDays
            val week = (6 downTo 0).map { today.minusDays(it.toLong()) }
            val pt = Lang.locale()
            val occ = p.occurrencesOn(today)
            val duo = if (p.duolingoOn) (if (duoDone) p.duolingoGoal else Duolingo.minutesToday(ctx)) else null
            return StatusData(
                workoutStreak = p.workoutStreak,
                wakeStreak = p.wakeStreak,
                nightStreak = p.nightStreak,
                trainedToday = p.trainedToday,
                week = week.map { it in days },
                weekLabels = week.map { it.dayOfWeek.getDisplayName(java.time.format.TextStyle.NARROW, pt) },
                nextMilestone = Streaks.nextMilestone(p.workoutStreak),
                missionsDone = occ.count { p.isDone(it, today) },
                missionsTotal = occ.size,
                duoMinutes = duo,
                duoNeed = p.duolingoGoal,
                bankMin = p.bankMs / 60_000L,
                paused = p.paused,
                level = Levels.of(p.totalPoints).level,
                focusLeftMin = if (p.focusActive) (p.focusUntil - System.currentTimeMillis() + 59_999L) / 60_000L else 0L,
            )
        }
    }
}

/**
 * Desenha a notificação permanente como um pequeno painel colorido
 * (em vez de só texto e emojis), mais fácil de ler de relance.
 */
object StatusArt {
    private val FLAME = Color.parseColor("#FF8A4C")
    private val SUN = Color.parseColor("#FFD166")
    private val MOON = Color.parseColor("#9B8CFF")
    private val GREEN = Color.parseColor("#3DD68C")
    private val RED = Color.parseColor("#FF5C63")
    private val WHITE = Color.parseColor("#FFF5F7")
    private val MUTED = Color.parseColor("#C9B3BA")
    private val TILE = Color.parseColor("#33FFFFFF")

    private class Pen(val d: Float) {
        fun text(size: Float, color: Int, bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size * d; this.color = color
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; this.color = color }
        fun stroke(color: Int, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = w * d; this.color = color
        }
    }

    private fun background(c: Canvas, w: Float, h: Float, d: Float, glow: Int) {
        val r = 18 * d
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, w, h, Color.parseColor("#3B1230"), Color.parseColor("#1A0A12"), Shader.TileMode.CLAMP)
        }
        c.drawRoundRect(RectF(0f, 0f, w, h), r, r, bg)
        val g = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(w * 0.12f, h * 0.2f, h * 0.9f, glow, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        }
        c.save()
        c.clipRect(0f, 0f, w, h)
        c.drawRoundRect(RectF(0f, 0f, w, h), r, r, g)
        c.restore()
    }

    /** Linha compacta (notificação fechada): pastilhas coloridas. */
    fun small(ctx: Context, s: StatusData, widthPx: Int): Bitmap {
        val d = ctx.resources.displayMetrics.density
        val h = (44 * d).toInt()
        val bmp = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val pen = Pen(d)
        background(c, widthPx.toFloat(), h.toFloat(), d, Color.parseColor("#55FF8A4C"))
        data class Pill(val raw: String, val fg: Int, val bg: Int) { val text = Lang.t(raw) }
        val pills = listOfNotNull(
            Pill("🔥 ${s.workoutStreak}", FLAME, TILE),
            if (s.trainedToday) Pill("✓ Treino", Color.parseColor("#0F2A1C"), GREEN)
            else Pill("Treino por fazer", WHITE, RED),
            Pill("☀️ ${s.wakeStreak}", SUN, TILE),
            if (s.missionsTotal > 0) Pill("📋 ${s.missionsDone}/${s.missionsTotal}",
                if (s.missionsDone == s.missionsTotal) GREEN else WHITE, TILE) else null,
            Pill("⏳ ${s.bankMin} min", WHITE, TILE),
        )
        val padX = 10 * d
        val gap = 6 * d
        var x = 8 * d
        val top = 8 * d
        val bottom = h - 8 * d
        for (pl in pills) {
            val tp = pen.text(14f, pl.fg, bold = true)
            val tw = tp.measureText(pl.text)
            if (x + tw + 2 * padX > widthPx - 8 * d) break // não cabe: fica de fora
            c.drawRoundRect(RectF(x, top, x + tw + 2 * padX, bottom), 14 * d, 14 * d, pen.fill(pl.bg))
            c.drawText(pl.text, x + padX, (top + bottom) / 2 - (tp.ascent() + tp.descent()) / 2, tp)
            x += tw + 2 * padX + gap
        }
        return bmp
    }

    /** Painel grande (notificação aberta). */
    fun big(ctx: Context, s: StatusData, widthPx: Int): Bitmap {
        val d = ctx.resources.displayMetrics.density
        val w = widthPx.toFloat()
        val h = 190 * d
        val bmp = Bitmap.createBitmap(widthPx, h.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val pen = Pen(d)
        background(c, w, h, d, Color.parseColor("#66FF8A4C"))
        val m = 14 * d

        // --- Sequência de treino (esquerda) ---
        val left = m
        val tileL = w * 0.56f
        c.drawText("🔥", left, m + 34 * d, pen.text(30f, FLAME))
        val num = s.workoutStreak.toString()
        val numPaint = pen.text(40f, WHITE, bold = true)
        c.drawText(num, left + 44 * d, m + 38 * d, numPaint)
        val numW = numPaint.measureText(num)
        drawFit(c, if (s.workoutStreak == 1) "dia a treinar" else "dias a treinar",
            left + 50 * d + numW, m + 36 * d, tileL - (left + 58 * d + numW), pen.text(13f, MUTED))

        // 7 dias
        val dot = 15 * d
        val dotGap = 7 * d
        val dotsY = m + 62 * d
        for (i in 0 until 7) {
            val cx = left + dot / 2 + i * (dot + dotGap)
            val on = s.week.getOrElse(i) { false }
            if (on) c.drawCircle(cx, dotsY, dot / 2, pen.fill(FLAME))
            else c.drawCircle(cx, dotsY, dot / 2 - 1.5f * d, pen.stroke(Color.parseColor("#66FFFFFF"), 1.5f))
            if (i == 6) c.drawCircle(cx, dotsY, dot / 2 + 3 * d, pen.stroke(WHITE, 1.5f))
            val lp = pen.text(10f, MUTED)
            val lbl = s.weekLabels.getOrElse(i) { "" }
            c.drawText(lbl, cx - lp.measureText(lbl) / 2, dotsY + dot / 2 + 13 * d, lp)
        }

        // --- Hoje (direita) ---
        val tile = RectF(tileL, m, w - m, m + 84 * d)
        val ok = s.trainedToday
        c.drawRoundRect(tile, 16 * d, 16 * d, pen.fill(if (s.paused) TILE else if (ok) Color.parseColor("#2A3DD68C")
            else Color.parseColor("#33FF5C63")))
        c.drawRoundRect(tile, 16 * d, 16 * d, pen.stroke(if (ok) GREEN else RED, 1.5f))
        val tx = tile.left + 12 * d
        val tw = tile.width() - 24 * d
        c.drawText(Lang.t("HOJE"), tx, tile.top + 18 * d, pen.text(11f, MUTED, bold = true))
        val lv = Lang.t("⭐ Nível ${s.level}")
        val lvp = pen.text(11f, SUN, bold = true)
        c.drawText(lv, tile.right - 12 * d - lvp.measureText(lv), tile.top + 18 * d, lvp)
        drawFit(c, if (ok) "✓ Treino feito" else "Ainda não treinaste", tx, tile.top + 40 * d, tw,
            pen.text(16f, if (ok) GREEN else RED, bold = true))
        drawFit(c, s.nudge, tx, tile.top + 58 * d, tw, pen.text(12f, WHITE))
        drawFit(c, "⏳ ${s.bankMin} min de apps", tx, tile.top + 76 * d, tw, pen.text(12f, MUTED))

        // --- Fila de baixo: mini-cartões ---
        data class Mini(val icon: String, val value: String, val label: String, val color: Int, val progress: Float?)
        val minis = listOfNotNull(
            Mini("☀️", "${s.wakeStreak}", "acordar à 1.ª", SUN, null),
            Mini("🌙", "${s.nightStreak}", "noites a carregar", MOON, null),
            if (s.missionsTotal > 0) Mini("📋", "${s.missionsDone}/${s.missionsTotal}", "missões",
                if (s.missionsDone == s.missionsTotal) GREEN else WHITE, s.missionsDone / s.missionsTotal.toFloat()) else null,
            s.duoMinutes?.let { Mini("🦉", "${minOf(it, s.duoNeed)}/${s.duoNeed}", "Duolingo",
                if (it >= s.duoNeed) GREEN else WHITE, (it / s.duoNeed.toFloat()).coerceAtMost(1f)) },
        )
        val rowTop = m + 98 * d
        val rowBottom = h - m
        val gap = 8 * d
        val miniW = (w - 2 * m - gap * (minis.size - 1)) / minis.size
        minis.forEachIndexed { i, mi ->
            val l = m + i * (miniW + gap)
            val r = RectF(l, rowTop, l + miniW, rowBottom)
            c.drawRoundRect(r, 14 * d, 14 * d, pen.fill(TILE))
            val ix = r.left + 10 * d
            c.drawText(mi.icon, ix, r.top + 24 * d, pen.text(15f, WHITE))
            drawFit(c, mi.value, ix + 24 * d, r.top + 24 * d, r.width() - 34 * d, pen.text(17f, mi.color, bold = true))
            drawFit(c, mi.label, ix, r.top + 42 * d, r.width() - 20 * d, pen.text(10.5f, MUTED))
            if (mi.progress != null) {
                val by = r.bottom - 9 * d
                c.drawRoundRect(RectF(ix, by - 4 * d, r.right - 10 * d, by), 2 * d, 2 * d, pen.fill(Color.parseColor("#33FFFFFF")))
                c.drawRoundRect(RectF(ix, by - 4 * d, ix + (r.right - 10 * d - ix) * mi.progress, by), 2 * d, 2 * d,
                    pen.fill(mi.color))
            }
        }
        return bmp
    }

    /** Escreve o texto, encolhendo-o se não couber em [maxW]. */
    private fun drawFit(c: Canvas, raw: String, x: Float, y: Float, maxW: Float, p: Paint) {
        val s = Lang.t(raw)
        var size = p.textSize
        while (p.measureText(s) > maxW && size > 8f) { size -= 1f; p.textSize = size }
        c.drawText(s, x, y, p)
    }
}
