package pt.lockdown.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Água, "as 3 de amanhã", "apetece-me comer" e desafios da semana: os avisos (vistos a cada volta dos lembretes)
 * e os pontos. Tudo pequeno e com poucas opções, a pedido do David.
 */
object Habits {
    private const val CH_WATER = "agua_v2"
    private const val CH_HABITS = "habitos_v2"
    private const val ID_WATER = 60
    private const val ID_PLAN = 61
    private const val ID_CRAVING = 62

    private fun ms(t: LocalDateTime) = t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        Channels.make(nm, NotificationChannel(CH_WATER, "Água", NotificationManager.IMPORTANCE_DEFAULT))
        Channels.make(nm, NotificationChannel(CH_HABITS, "Planear e comer", NotificationManager.IMPORTANCE_HIGH))
    }

    /** Acordado e longe da hora de deitar (água só até 1 h antes de deitar). */
    private fun awakeAt(p: Prefs, now: LocalDateTime): Long? {
        val today = now.toLocalDate()
        if (p.morningSent != today.toString()) return null
        val nowMin = now.hour * 60 + now.minute
        val bed = Night.bedMinute(p)
        if (Plan.minutesSinceBed(nowMin, bed) != null || Math.floorMod(bed - nowMin, 1440) <= 60) return null
        val start = ms(today.atStartOfDay())
        return if (p.wokeAt >= start) p.wokeAt else ms(today.atTime(11, 0))
    }

    fun tick(ctx: Context, p: Prefs, now: LocalDateTime) {
        channels(ctx)
        val nowMs = ms(now)
        // Água
        val awake = awakeAt(p, now)
        if (p.waterOn && awake != null && p.waterToday < Water.GOAL && nowMs >= Water.next(awake, p.lastDrinkAt, p.lastWaterNag)) {
            p.lastWaterNag = nowMs
            waterNotification(ctx, p)
        }
        // As 3 de amanhã, às 22:00 (uma vez)
        val today = now.toLocalDate()
        val nowMin = now.hour * 60 + now.minute
        if (nowMin >= Plan3.ASK_MINUTE && p.plan3Asked != today.toString()) {
            p.plan3Asked = today.toString()
            if (p.plan3Day != today.plusDays(1).toString() || p.plan3.isEmpty()) notify(ctx, ID_PLAN,
                "🌙 As 3 de amanhã", "Escolhe as 3 coisas mais importantes para amanhã. Aparecem quando o alarme tocar.",
                PendingIntent.getActivity(ctx, ID_PLAN, Intent(ctx, NightPlanActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        // Apetece-me comer: acabaram os 10 minutos
        val until = p.cravingUntil
        if (until > 0 && nowMs - until > 2 * 3_600_000L) p.cravingUntil = 0
        else if (until > 0 && nowMs >= until && p.cravingNotified != until) {
            p.cravingNotified = until
            notify(ctx, ID_CRAVING, "⏱️ Já passaram ${Craving.WAIT_MIN} minutos", "É fome ou é tédio? Toca para responder.",
                PendingIntent.getActivity(ctx, ID_CRAVING, Intent(ctx, CravingActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        // Desafios da semana: os pontos entram ao domingo à noite (ou depois, se o telemóvel estava desligado).
        val week = BadDay.weekStart(today)
        val payNow = today.dayOfWeek == DayOfWeek.SUNDAY && nowMin >= Challenges.PAY_MINUTE
        if (payNow && week !in p.challengesPaid) pay(ctx, p, week)
        val last = week.minusDays(7)
        if (last !in p.challengesPaid && firstWeekDone(p, last)) pay(ctx, p, last)
    }

    /** Semana passada já existia na app? (não paga semanas de antes de instalar) */
    private fun firstWeekDone(p: Prefs, week: LocalDate): Boolean = p.dayLog("pts").keys.any { Challenges.inWeek(it, week) }

    /** Próximas horas a que há alguma coisa para avisar (para o despertador dos lembretes). */
    fun nextTimes(p: Prefs, now: LocalDateTime): List<LocalDateTime> {
        val out = mutableListOf<LocalDateTime>()
        val zone = ZoneId.systemDefault()
        fun at(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDateTime()
        val awake = awakeAt(p, now)
        if (p.waterOn && awake != null && p.waterToday < Water.GOAL) out += at(Water.next(awake, p.lastDrinkAt, p.lastWaterNag))
        val today = now.toLocalDate()
        if (p.plan3Asked != today.toString()) out += today.atTime(Plan3.ASK_MINUTE / 60, Plan3.ASK_MINUTE % 60)
        if (p.cravingUntil > 0 && p.cravingNotified != p.cravingUntil) out += at(p.cravingUntil)
        if (today.dayOfWeek == DayOfWeek.SUNDAY && BadDay.weekStart(today) !in p.challengesPaid)
            out += today.atTime(Challenges.PAY_MINUTE / 60, Challenges.PAY_MINUTE % 60)
        return out
    }

    private fun notify(ctx: Context, id: Int, title: String, text: String, open: PendingIntent) {
        val n = Notification.Builder(ctx, CH_HABITS)
            .setSmallIcon(R.drawable.ic_check)
            .setContentTitle(Lang.t(title))
            .setContentText(Lang.t(text))
            .setStyle(Notification.BigTextStyle().bigText(Lang.t(text)))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try { ctx.getSystemService(NotificationManager::class.java).notify(id, n) } catch (_: SecurityException) {}
    }

    private fun waterNotification(ctx: Context, p: Prefs) {
        val drank = PendingIntent.getBroadcast(ctx, ID_WATER, Intent(ctx, WaterReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(ctx, ID_WATER, Intent(ctx, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_MISSOES), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, CH_WATER)
            .setSmallIcon(R.drawable.ic_check)
            .setContentTitle(Lang.t("💧 Bebe um copo de água"))
            .setContentText(Lang.t("Hoje: ${p.waterToday} de ${Water.GOAL} copos. Cada copo dá +${Water.POINTS} pontos."))
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_check), Lang.t("Bebi"), drank).build())
            .setAutoCancel(true)
            .setTimeoutAfter(Water.EVERY_MIN * 60_000L)
            .build()
        try { ctx.getSystemService(NotificationManager::class.java).notify(ID_WATER, n) } catch (_: SecurityException) {}
    }

    fun cancelWater(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(ID_WATER)

    /** Marca (ou desmarca) uma das 3 de hoje; devolve os pontos ganhos ou tirados. */
    fun setPlanDone(ctx: Context, i: Int, done: Boolean): Int {
        val p = Prefs(ctx)
        p.setPlan3Done(i, done)
        val id = "p3:${p.plan3Day}#$i"
        return if (done && p.givenFor(id) == null) {
            p.setGiven(id, Plan3.POINTS); p.addPoints(Plan3.POINTS); Plan3.POINTS
        } else if (!done) {
            val g = p.givenFor(id) ?: return 0
            p.losePoints(g, penalty = false); p.setGiven(id, null); -g
        } else 0
    }

    // ---------- Desafios da semana ----------

    fun available(p: Prefs): Set<String> = Challenges.POOL.map { it.id }.toSet() - if (p.duolingoOn) emptySet() else setOf("duo")

    /** Os desafios desta semana e quanto já fizeste de cada. */
    fun progress(ctx: Context, p: Prefs, week: LocalDate): List<Pair<Challenges.Challenge, Int>> =
        Challenges.pick(week, available(p)).map { c ->
            fun days(s: Set<LocalDate>) = s.count { Challenges.inWeek(it, week) }
            c to when (c.id) {
                "duo" -> days(p.duolingoDays)
                "treino" -> days(p.workoutDays)
                "acordar" -> days(p.wakeDays)
                "missoes" -> days(p.bonusDays)
                "agua" -> p.dayLog("agua").count { Challenges.inWeek(it.key, week) && it.value >= Water.GOAL }
                "ler" -> BookStore(ctx).log().filter {
                    runCatching { Challenges.inWeek(LocalDate.parse(it.optString("dia")), week) }.getOrDefault(false)
                }.sumOf { it.optInt("n") }
                "noite" -> days(p.chargedNights)
                else -> 0
            }
        }

    private fun pay(ctx: Context, p: Prefs, week: LocalDate) {
        p.markChallengesPaid(week)
        val won = progress(ctx, p, week).filter { it.second >= it.first.target }.map { it.first }
        if (won.isEmpty()) return
        val pts = won.sumOf { it.points }
        p.addPoints(pts)
        Notify.points(ctx, "🏆 Desafios da semana: +$pts pontos", won.joinToString(" · ") { it.title })
    }
}

/** Botão "Bebi" do aviso da água. */
class WaterReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pts = Prefs(ctx).addWater()
        Habits.cancelWater(ctx)
        if (pts > 0) Lang.toast(ctx, "💧 +$pts pontos", Toast.LENGTH_SHORT).show()
    }
}

/** "Apetece-me comer": copo de água → 10 minutos → "é fome ou é tédio?". Não proíbe nada. */
class CravingActivity : Activity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var p: Prefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = Prefs(this)
        show()
    }

    override fun onResume() {
        super.onResume()
        show()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun page(build: LinearLayout.() -> Unit) {
        mainHandler.removeCallbacksAndMessages(null)
        val col = Ui.column(this, 18).apply { setBackgroundColor(Ui.BG); gravity = Gravity.CENTER_HORIZONTAL; build() }
        Ui.applyInsets(col, Ui.dp(this, 24))
        setContentView(ScrollView(this).apply { isFillViewport = true; setBackgroundColor(Ui.BG); addView(col) })
    }

    private fun show() {
        val until = p.cravingUntil
        val now = System.currentTimeMillis()
        when {
            until == 0L -> water()
            now < until -> waiting(until)
            else -> ask()
        }
    }

    private fun water() = page {
        addView(Ui.text(context, "🍽️ Apetece-te comer?", 26f, bold = true))
        addView(Ui.text(context, "Tudo bem. Primeiro, bebe um copo de água. Depois esperas ${Craving.WAIT_MIN} minutos.", 17f, Ui.MUTED))
        addView(Ui.button(context, "Bebi o copo") {
            p.addWater()
            p.cravingUntil = System.currentTimeMillis() + Craving.WAIT_MIN * 60_000L
            Reminders.scheduleNext(context)
            show()
        }, LinearLayout.LayoutParams(-1, Ui.dp(context, 56)))
        addView(Ui.button(context, "Agora não", primary = false) { finish() }, LinearLayout.LayoutParams(-1, Ui.dp(context, 52)))
    }

    private fun waiting(until: Long) = page {
        addView(Ui.text(context, "Espera um bocadinho", 26f, bold = true))
        val disk = TimerDisk(context)
        addView(disk, LinearLayout.LayoutParams(Ui.dp(context, 220), Ui.dp(context, 220)))
        val left = Ui.text(context, "", 34f, bold = true).apply { gravity = Gravity.CENTER }
        addView(left)
        addView(Ui.text(context, "Faz outra coisa entretanto: anda um bocado, arruma uma coisa, fala com alguém. " +
            "Eu aviso-te quando acabar.", 16f, Ui.MUTED).apply { gravity = Gravity.CENTER })
        addView(Ui.button(context, "Já não me apetece") { answer(boredom = true) }, LinearLayout.LayoutParams(-1, Ui.dp(context, 56)))
        val total = Craving.WAIT_MIN * 60_000L
        val tick = object : Runnable {
            override fun run() {
                val ms = until - System.currentTimeMillis()
                if (ms <= 0) { show(); return }
                disk.fraction = (ms.toFloat() / total).coerceIn(0f, 1f)
                left.text = "%d:%02d".format(ms / 60_000L, (ms / 1000L) % 60)
                mainHandler.postDelayed(this, 500)
            }
        }
        tick.run()
    }

    private fun ask() = page {
        addView(Ui.text(context, "É fome ou é tédio?", 28f, bold = true))
        addView(Ui.text(context, "Pensa 5 segundos. Com a PHDA, muitas vezes é tédio, e isso é normal.", 16f, Ui.MUTED))
        addView(Ui.button(context, "Fome") { answer(boredom = false) }, LinearLayout.LayoutParams(-1, Ui.dp(context, 56)))
        addView(Ui.button(context, "Tédio") { answer(boredom = true) }, LinearLayout.LayoutParams(-1, Ui.dp(context, 56)))
    }

    private fun answer(boredom: Boolean) {
        val today = LocalDate.now()
        val count = (p.dayLog("pausaComer")[today] ?: 0L).toInt()
        p.addDay("pausaComer", today, 1)
        p.addDay(if (boredom) "tedio" else "fome", today, 1)
        p.cravingUntil = 0
        val pts = if (count < Craving.MAX_PER_DAY) Craving.POINTS else 0
        if (pts > 0) p.addPoints(pts)
        val extra = if (pts > 0) " +$pts pontos por teres feito a pausa." else ""
        page {
            addView(Ui.text(context, if (boredom) "Boa, reparaste! 👏" else "Então come com calma 🙂", 26f, bold = true))
            addView(Ui.text(context, (if (boredom) "Ideias: dá uma volta, faz 10 agachamentos, bebe mais água, faz um passo de uma missão."
                else "Senta-te, põe a comida num prato e come sem o telemóvel. Assim sabes quando estás cheio.") + extra,
                17f, Ui.MUTED))
            addView(Ui.button(context, "Fechar") { finish() }, LinearLayout.LayoutParams(-1, Ui.dp(context, 56)))
        }
    }
}

/** À noite: as 3 coisas mais importantes de amanhã e a frase para o alarme. */
class NightPlanActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = Prefs(this)
        val now = LocalDateTime.now()
        val target = Plan3.target(now.toLocalDate(), now.hour)
        val existing = if (p.plan3Day == target.toString()) p.plan3 else
            p.plan3Today().filterIndexed { i, _ -> !p.plan3Done(i) } // o que ficou por fazer hoje passa para amanhã
        val col = Ui.column(this, 14).apply { setBackgroundColor(Ui.BG) }
        Ui.applyInsets(col, Ui.dp(this, 24))
        col.addView(Ui.text(this, "🌙 Amanhã", 26f, bold = true))
        col.addView(Ui.text(this, "Quais são as 3 coisas mais importantes? Aparecem quando o alarme tocar. " +
            "Cada uma feita dá +${Plan3.POINTS} pontos.", 16f, Ui.MUTED))
        val fields = (0 until 3).map { i ->
            val til = TextInputLayout(this).apply { hint = "${i + 1}." }
            val f = TextInputEditText(til.context).apply {
                setText(existing.getOrNull(i).orEmpty())
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            }
            til.addView(f)
            col.addView(til, LinearLayout.LayoutParams(-1, -2))
            f
        }
        val noteBox = TextInputLayout(this).apply { hint = "Uma frase para ti (opcional)" }
        val note = TextInputEditText(noteBox.context).apply {
            setText(p.tomorrowNote)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 3
        }
        noteBox.addView(note)
        col.addView(noteBox, LinearLayout.LayoutParams(-1, -2))
        col.addView(Ui.button(this, "Guardar") {
            val items = fields.map { it.text?.toString()?.trim().orEmpty() }.filter { it.isNotEmpty() }
            if (p.plan3Day != target.toString()) {
                p.plan3Day = target.toString()
            }
            p.plan3 = items
            p.tomorrowNote = note.text?.toString()?.trim().orEmpty()
            Lang.toast(this, if (items.isEmpty()) "Guardado." else "Amanhã, quando o alarme tocar, mostro-te isto. Boa noite 🌙",
                Toast.LENGTH_LONG).show()
            finish()
        }, LinearLayout.LayoutParams(-1, Ui.dp(this, 56)))
        setContentView(ScrollView(this).apply { isFillViewport = true; setBackgroundColor(Ui.BG); addView(col) })
    }
}
