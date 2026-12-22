package pt.lockdown.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import java.time.LocalDate

/** Medalhas, modo foco e loja (a parte que mexe no Android). */
object Gamify {
    private const val CH_FOCUS = "foco_v2"
    private const val ID_FOCUS = 70

    fun stats(ctx: Context): Stats {
        val p = Prefs(ctx)
        return Stats(
            totalPoints = p.totalPoints,
            workouts = p.workoutDays.size,
            bestWorkout = p.bestWorkoutStreak,
            bestWake = p.bestWakeStreak,
            bestNight = p.bestNightStreak,
            duoDays = p.duolingoDays.size,
            bonusDays = p.bonusDays.size,
            focusSessions = p.focusSessions,
            focusMinutes = p.focusTotalMin,
            squats = p.totalSquats,
            resisted = p.resisted,
            pages = BookStore(ctx).total,
            steps = p.stepsTotal,
            surprises = p.surprises,
        )
    }

    /** Vê se ganhaste medalhas novas e avisa. */
    /**
     * Subiste de nível? Guarda quando, calcula o desconto pelo tempo que demoraste e avisa.
     * Devolve true se houve nível novo.
     */
    fun checkLevel(ctx: Context): Boolean {
        val p = Prefs(ctx)
        val lv = Levels.of(p.totalPoints).level
        val now = System.currentTimeMillis()
        // Níveis mais difíceis (17 dez): o nível baixa; conta a partir do nível novo, sem festa nem desconto.
        if (!p.levels2) { p.levels2 = true; if (p.levelReached >= 0) { p.levelReached = lv; p.levelCelebrated = lv; p.setLevelAt(lv, now) } }
        // Ainda mais difíceis (18 dez): igual, recomeça no nível novo. Os cupões que já tens ficam.
        if (!p.levels3) { p.levels3 = true; if (p.levelReached >= 0) { p.levelReached = lv; p.levelCelebrated = lv; p.setLevelAt(lv, now) } }
        val reached = p.levelReached
        if (reached < 0) {
            // Primeira vez: o nível atual conta a partir de agora, sem desconto retroativo.
            p.levelReached = lv; p.levelCelebrated = lv; p.setLevelAt(lv, now)
            return false
        }
        if (lv <= reached) return false
        val rate = LevelDiscount.rate(p.dayLog("pts"), LocalDate.now())
        var last: LevelDiscount.Result? = null
        for (l in reached + 1..lv) {
            val start = p.levelAt(l - 1) ?: now
            val r = LevelDiscount.of(l, start, now, rate)
            p.setLevelAt(l, now)
            p.setLevelReward(l, "${r.percent}|${r.actualDays}|${r.expectedDays}")
            p.addCoupon(r.percent) // cada nível dá o seu cupão (acumulam)
            last = r
        }
        p.levelReached = lv
        val name = Levels.of(p.totalPoints).name
        Notify.points(ctx, "Nível $lv · $name!", "Ganhaste ${last?.percent ?: 0}% de desconto na próxima troca da loja.")
        return true
    }

    fun checkMedals(ctx: Context) {
        checkLevel(ctx)
        val p = Prefs(ctx)
        val s = stats(ctx)
        val today = LocalDate.now().toString()
        val have = p.medalTiers
        if (have == null) {
            // Primeira vez com graus: as que já tens ficam ganhas, sem avisos.
            val now = Medals.ALL.mapNotNull { m -> m.tier(s).takeIf { it >= 0 }?.let { m.id to (it to today) } }.toMap()
            p.medalTiers = now
            p.medalTiersSeen = now.mapValues { it.value.first }
            return
        }
        val ups = Medals.upgrades(s, have.mapValues { it.value.first })
        if (ups.isEmpty()) return
        p.medalTiers = have + ups.associate { (m, tier) -> m.id to (tier to today) }
        for ((m, tier) in ups) {
            // Medalha "Sorte grande" (pedido do David, 18 dez): Master = cupão de 50%, Grandmaster 75%, Godlike 100%.
            val gifts = if (m.id == Medals.LUCK) (((have[m.id]?.first ?: -1) + 1)..tier).mapNotNull { Medals.luckCoupon(it) } else emptyList()
            gifts.forEach { p.addCoupon(it) }
            Notify.points(ctx, "🏅 ${m.emoji} ${m.name}: ${Medals.TIERS[tier]}!", m.how(m.goals[tier]) +
                if (gifts.isEmpty()) "" else " 🎟️ Cupão de ${gifts.joinToString(" e ") { "$it%" }} na loja!")
        }
    }

    /** "Data e hora automáticas" e "fuso horário automático" ligados? (com a hora à mão dava para fazer batota) */
    fun autoClock(ctx: Context): Boolean = try {
        android.provider.Settings.Global.getInt(ctx.contentResolver, android.provider.Settings.Global.AUTO_TIME, 1) == 1 &&
            android.provider.Settings.Global.getInt(ctx.contentResolver, android.provider.Settings.Global.AUTO_TIME_ZONE, 1) == 1
    } catch (_: Exception) { true }

    // ---------- Modo foco ----------

    fun startFocus(ctx: Context, minutes: Int) {
        val p = Prefs(ctx)
        val now = System.currentTimeMillis()
        p.focusMinutes = minutes
        p.focusStart = now
        p.focusUntil = now + minutes * 60_000L
        Scheduler.scheduleFocusEnd(ctx, p.focusUntil)
        focusNotification(ctx)
        try { BlockService.start(ctx) } catch (_: Exception) {}
    }

    /** Acabou o tempo: dá os pontos (só uma vez). */
    fun finishFocus(ctx: Context) {
        val p = Prefs(ctx)
        if (p.focusStart == 0L || System.currentTimeMillis() < p.focusUntil) return
        val minutes = ((p.focusUntil - p.focusStart) / 60_000L).toInt()
        p.focusStart = 0L
        p.focusUntil = 0L
        ctx.getSystemService(NotificationManager::class.java).cancel(ID_FOCUS)
        if (!autoClock(ctx)) {
            Notify.points(ctx, "🎯 Foco sem pontos", "A hora do telemóvel está em manual. Liga a data e hora automáticas para o foco contar.")
            return
        }
        val pts = p.grant(Focus.points(minutes))
        p.focusSessions = p.focusSessions + 1
        p.focusTotalMin = p.focusTotalMin + minutes
        Notify.points(ctx, "🎯 Foco terminado: $minutes min", if (pts == 0) "Muito bem! 🧠 Sem pontos: ${Prefs.FROZEN}."
            else "+$pts pontos = +${pts / 10} min de apps. Muito bem! 🧠")
        checkMedals(ctx)
    }

    /** Desistir: acaba já, sem pontos. */
    fun giveUpFocus(ctx: Context) {
        val p = Prefs(ctx)
        p.focusStart = 0L
        p.focusUntil = 0L
        ctx.getSystemService(NotificationManager::class.java).cancel(ID_FOCUS)
    }

    fun focusNotification(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        Channels.make(nm, NotificationChannel(CH_FOCUS, "Modo foco", NotificationManager.IMPORTANCE_LOW))
        val p = Prefs(ctx)
        val open = PendingIntent.getActivity(ctx, 71, Intent(ctx, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_BLOQUEAR), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, CH_FOCUS)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle(Lang.t("🎯 Modo foco · +${Focus.points(p.focusMinutes)} pontos no fim"))
            .setContentText(Lang.t("Só as apps permitidas abrem até acabar."))
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setWhen(p.focusUntil)
            .setShowWhen(true)
            .setOngoing(true)
            .setDeleteIntent(Sticky.onDelete(ctx, Sticky.FOCUS))
            .setContentIntent(open)
            .build()
        try { nm.notify(ID_FOCUS, n) } catch (_: SecurityException) {}
    }

    // ---------- Loja ----------

    /** Troca pontos por uma recompensa. Devolve false se não chegarem os pontos. */
    /** Preço de [r] agora (com o desconto de nível, se houver). */
    fun price(p: Prefs, r: Reward) = LevelDiscount.price(r.cost, if (p.couponOn) p.couponPct else 0)

    /**
     * Troca [r]. Com [useCoupon] = false paga o preço normal e o desconto de nível fica guardado
     * para outra troca (pedido do David, 17 dez). Fica no histórico: dia|nome|preço|desconto usado.
     */
    fun buy(ctx: Context, r: Reward, useCoupon: Boolean = Prefs(ctx).couponOn): Boolean {
        val p = Prefs(ctx)
        val pct = if (useCoupon) p.couponPct else 0
        val price = LevelDiscount.price(r.cost, pct)
        if (!p.spendPoints(price)) return false
        if (pct > 0) { p.useCoupon(pct); p.couponOn = true } // cada cupão é para uma troca (os outros ficam)
        if (r.pkg != null && r.minutes > 0) {
            p.addPass(r.pkg, r.minutes * 60_000L)
            if (r.pkg !in p.blockedApps) p.setBlocked(r.pkg, true) // fora da loja, a app fica bloqueada
        }
        p.redeemed = listOf("${LocalDate.now()}|${r.name.replace("|", " ")}|$price|$pct") + p.redeemed
        return true
    }
}

/** Widget do ecrã inicial: o mesmo painel da notificação (sequência, treino de hoje, minutos). */
class LockWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) = update(ctx)

    companion object {
        fun update(ctx: Context, data: StatusData? = null) {
            val manager = AppWidgetManager.getInstance(ctx)
            val ids = manager.getAppWidgetIds(ComponentName(ctx, LockWidget::class.java))
            if (ids.isEmpty()) return
            val d = data ?: StatusData.from(ctx, Prefs(ctx), Duolingo.done(ctx))
            val w = (ctx.resources.displayMetrics.widthPixels - 32 * ctx.resources.displayMetrics.density).toInt()
            val open = PendingIntent.getActivity(ctx, 72, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val rv = RemoteViews(ctx.packageName, R.layout.widget_art).apply {
                setImageViewBitmap(R.id.art, StatusArt.big(ctx, d, w))
                setContentDescription(R.id.art, "${d.workoutStreak} dias a treinar. ${d.nudge}. ${d.bankMin} minutos de apps.")
                setOnClickPendingIntent(R.id.root, open)
            }
            try { manager.updateAppWidget(ids, rv) } catch (_: Exception) {}
        }
    }
}
