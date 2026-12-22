package pt.lockdown.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Avisos ao longo do dia: missões, hora de deitar e resumo da semana ao domingo.
 * Corre de 30 em 30 s no serviço e também com um alarme exato para a próxima hora marcada.
 */
object Reminders {
    private const val CH_MISSIONS = "missoes_v2"
    private const val CH_BED = "deitar_v2"
    private const val CH_SUMMARY = "resumo_v2"
    private const val CH_QUIET = "boanoite_v2"
    private const val ID_BED = 60
    private const val ID_MORNING = 61
    private const val ID_SUMMARY = 62

    private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    private fun channels(ctx: Context) {
        val nm = nm(ctx)
        if (nm.getNotificationChannel(CH_QUIET) != null) return
        Channels.make(nm, NotificationChannel(CH_MISSIONS, "Missões", NotificationManager.IMPORTANCE_HIGH))
        Channels.make(nm, NotificationChannel(CH_BED, "Hora de deitar", NotificationManager.IMPORTANCE_HIGH))
        Channels.make(nm, NotificationChannel(CH_SUMMARY, "Resumo da semana", NotificationManager.IMPORTANCE_DEFAULT))
        Channels.make(nm, NotificationChannel(CH_QUIET, "Boa noite (sem som)", NotificationManager.IMPORTANCE_LOW))
    }

    @Synchronized
    fun tick(ctx: Context) {
        channels(ctx)
        val p = Prefs(ctx)
        val now = LocalDateTime.now()
        // Pausa, modo anónimo e férias: sem avisos de missões, água nem hora de deitar.
        if (p.paused || p.vacationToday) {
            // As férias começaram com o "Não incomodar" ligado por nós: sem isto ficava ligado as férias todas.
            if (p.vacationToday) try { Night.dndOff(ctx) } catch (_: Exception) {}
            scheduleNext(ctx)
            return
        }
        try { bedtime(ctx, p, now) } catch (_: Exception) {}
        try { missions(ctx, p, now) } catch (_: Exception) {}
        try { Habits.tick(ctx, p, now) } catch (_: Exception) {}
        scheduleNext(ctx)
    }

    // ---------- Hora de deitar ----------

    private fun bedtime(ctx: Context, p: Prefs, now: LocalDateTime) {
        val bed = Night.bedMinute(p)
        val night = if (p.bedtimeOn) Plan.nightOf(now, bed) else null
        if (night == null) { Night.dndOff(ctx); return }
        val since = Plan.minutesSinceBed(now.hour * 60 + now.minute, bed) ?: return
        Night.dndOn(ctx, night)
        val nagging = since < Plan.BED_NAG_MINUTES
        if (nagging && night !in p.chargedNights) {
            if (Night.plugged(ctx)) {
                p.markCharged(night)
                val n = p.nightStreak
                val noNote = p.tomorrowNote.isBlank()
                notify(ctx, ID_BED, CH_BED, "🌙 Boa noite!",
                    "🔌 A carregar longe da cama." + (if (n > 1) " $n noites seguidas." else "") +
                        (if (noNote) "\n✍️ Toca para escreveres a frase para amanhã." else ""),
                    open(ctx, MainActivity.TAB_DESPERTAR, if (noNote) 0 else 2), silent = true, timeoutMs = 20 * 60_000L)
            } else if (System.currentTimeMillis() - p.lastBedReminder >= Plan.BED_NAG_EVERY_MS) {
                p.lastBedReminder = System.currentTimeMillis()
                notify(ctx, ID_BED, CH_BED, "🌙 Hora de deitar",
                    "Põe o telemóvel a carregar longe da cama 🔌. Volto a lembrar daqui a 10 min.",
                    open(ctx, MainActivity.TAB_DESPERTAR, 2))
            }
        }
        if (nagging && night.dayOfWeek == DayOfWeek.SUNDAY && p.summarySent != night.toString()) {
            p.summarySent = night.toString()
            weekly(ctx)
        }
    }

    fun weekly(ctx: Context) {
        channels(ctx)
        val s = Summary.compute(ctx)
        notify(ctx, ID_SUMMARY, CH_SUMMARY, "📊 Resumo da semana", s.lines().joinToString("\n"),
            open(ctx, MainActivity.TAB_DESPERTAR, 2))
    }

    // ---------- Missões ----------

    const val BONUS_POINTS = 1000

    /** Notificação de cada vez de uma missão (a mesma missão pode ter várias horas). */
    fun missionNotifId(o: Occ) = missionNotifId(o.mission.id, o.minute)
    fun missionNotifId(id: Int, minute: Int) = 10_000 + id * 1440 + minute

    private fun missions(ctx: Context, p: Prefs, now: LocalDateTime) {
        val today = now.toLocalDate()
        val nowMin = now.hour * 60 + now.minute
        val bed = Night.bedMinute(p)
        if (nowMin >= Plan.MORNING && p.morningSent != today.toString()) morning(ctx)
        // Antes de desligares o alarme (de madrugada), não há avisos de missões.
        val awake = p.morningSent == today.toString() || Plan.minutesSinceBed(nowMin, bed) == null
        for (o in p.occurrencesOn(today)) {
            if (p.isDone(o, today)) { nm(ctx).cancel(missionNotifId(o)); continue }
            // Acabou o dia da missão (hora de deitar) ou ainda não chegou o primeiro aviso de hoje (é a de ontem):
            // a notificação, que não se tira à mão, sai.
            if (nowMin >= Plan.missionEnd(o.minute, bed)) { nm(ctx).cancel(missionNotifId(o)); continue }
            if (p.doKey == o.key && p.doUntil > System.currentTimeMillis()) continue // já estás a fazer
            if (o.mission.home && HomePresence.away(p)) continue // só em casa: avisa quando chegares
            val slot = Plan.lastDue(Plan.missionSlots(o.minute, bed, p.missionPreHours), nowMin)
                ?: run { nm(ctx).cancel(missionNotifId(o)); null } ?: continue
            if (slot <= p.lastReminder(o.key)) continue
            p.setLastReminder(o.key, slot)
            if (awake) missionNotification(ctx, o, today, Plan.phase(slot, o.minute), o.minute - nowMin)
        }
        // Tarefas com prazo que ainda não chegou: um aviso por dia, à hora delas ("fazes hoje?").
        for (o in todosAhead(p, today)) {
            if (nowMin < o.minute || nowMin >= Plan.missionEnd(o.minute, bed) || p.lastReminder(o.key) >= o.minute) continue
            if (p.doKey == o.key && p.doUntil > System.currentTimeMillis()) continue
            if (o.mission.home && HomePresence.away(p)) continue
            p.setLastReminder(o.key, o.minute)
            if (awake) missionNotification(ctx, o, today, Plan.Phase.BEFORE, 0)
        }
    }

    /** De manhã (ao desligar o alarme, ou às 11:00): a lista de missões de hoje. */
    fun morning(ctx: Context) {
        channels(ctx)
        val p = Prefs(ctx)
        val today = LocalDate.now()
        p.morningSent = today.toString()
        val list = p.occurrencesOn(today).filter { !p.isDone(it, today) }
        val ahead = todosAhead(p, today)
        val plan = p.plan3Today()
        if (list.isEmpty() && ahead.isEmpty() && plan.isEmpty()) return
        notify(ctx, ID_MORNING, CH_MISSIONS, "📋 Missões de hoje (${list.size})",
            (if (plan.isEmpty()) "" else "⭐ O mais importante: " + plan.joinToString(" · ") + "\n") +
            list.joinToString("\n") { "• ${it.time}  ${it.mission.name}" } +
                ahead.joinToString("") { "\n📌 ${Deadline.label(it.mission.due!!, today)}: ${it.mission.name}" } +
                "\nTodas feitas = +$BONUS_POINTS pontos 🎁",
            open(ctx, MainActivity.TAB_MISSOES, 0))
    }

    /** Tarefas com prazo depois de [day] (ainda não contam como missões do dia). */
    fun todosAhead(p: Prefs, day: LocalDate): List<Occ> = p.missions.mapNotNull { m ->
        val due = m.due ?: return@mapNotNull null
        val t = m.times.firstOrNull()?.minute ?: return@mapNotNull null
        if (due > day) Occ(m, t) else null
    }.sortedBy { it.mission.due }

    private fun missionNotification(ctx: Context, o: Occ, day: LocalDate, phase: Plan.Phase, minutesLeft: Int) {
        // Missão com prova: o "Feito" abre a câmara em vez de marcar logo.
        val done = if (Proof.needed(ctx, o.key)) PendingIntent.getActivity(ctx, missionNotifId(o),
            Proof.intent(ctx, o.key, day), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        else PendingIntent.getBroadcast(ctx, missionNotifId(o),
            Intent(ctx, MissionReceiver::class.java).putExtra(MissionReceiver.EXTRA_KEY, o.key)
                .putExtra(MissionReceiver.EXTRA_DAY, day.toString()),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val name = o.mission.name
        val due = o.mission.due
        val ahead = due != null && due > day
        val (title, text) = when {
            ahead -> "📌 $name" to "Prazo: ${Deadline.label(due!!, day).lowercase()}. Fazes hoje? Ficas livre dela."
            else -> when (phase) {
            Plan.Phase.BEFORE -> {
                val h = (minutesLeft + 59) / 60
                "⏳ Daqui a $h h: $name" to "Às ${o.time}. Já te vais preparando."
            }
            Plan.Phase.NOW -> "✅ $name" to "Está na hora (${o.time}). Carrega em Feito quando acabares."
            Plan.Phase.AFTER -> "⏰ $name" to "Ainda por fazer (era às ${o.time}). Já está?"
            Plan.Phase.LATE -> "🚨 $name" to "Já passaram mais de 2 h. Faz agora e carrega em Feito. " +
                "Todas feitas = +$BONUS_POINTS pontos."
            }
        }
        val n = Notification.Builder(ctx, CH_MISSIONS)
            .setSmallIcon(R.drawable.ic_check)
            .setContentTitle(Lang.t(title))
            .setContentText(Lang.t(text))
            .setStyle(Notification.BigTextStyle().bigText(Lang.t(text)))
            .setContentIntent(open(ctx, MainActivity.TAB_MISSOES, 0))
            .addAction(Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_check), Lang.t("Feito"), done).build())
            .setAutoCancel(phase == Plan.Phase.BEFORE || ahead)
        // Na hora (ou depois): "Estou a fazer" abre o temporizador com tempo à escolha, e o aviso não se tira
        // (deslizar faz com que volte 5 s depois); sai com Feito. Tarefas antes do prazo: aviso normal.
        if (phase != Plan.Phase.BEFORE && !ahead) n.setOngoing(true)
            .setDeleteIntent(Sticky.onDelete(ctx, Sticky.MISSION, o.key, day.toString()))
        if (phase != Plan.Phase.BEFORE || ahead) {
            val doing = PendingIntent.getActivity(ctx, missionNotifId(o) + 500_000,
                DoActivity.intent(ctx, o.mission.name, o.key, day), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            n.addAction(Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_timer), Lang.t("Estou a fazer"), doing).build())
        }
        try { nm(ctx).notify(missionNotifId(o), n.build()) } catch (_: SecurityException) {}
    }

    /** Tiraste o aviso de uma missão por fazer: volta (só se ainda for hoje, antes de deitar e por fazer). */
    fun repost(ctx: Context, key: String, day: String) {
        val p = Prefs(ctx)
        val now = LocalDateTime.now()
        val today = now.toLocalDate()
        if (day != today.toString()) return
        val o = p.occurrencesOn(today).firstOrNull { it.key == key } ?: return
        if (p.isDone(o, today) || (p.doKey == o.key && p.doUntil > System.currentTimeMillis())) return
        if (p.paused || p.vacationToday || o.mission.home && HomePresence.away(p)) return
        val nowMin = now.hour * 60 + now.minute
        if (nowMin < o.minute || nowMin >= Plan.missionEnd(o.minute, Night.bedMinute(p))) return
        missionNotification(ctx, o, today, Plan.phase(nowMin, o.minute), o.minute - nowMin)
    }

    /**
     * Marca uma vez de uma missão como feita (ou por fazer). Se ficarem todas as de hoje feitas,
     * dá o prémio (uma vez por dia). Devolve true se deu o prémio agora.
     */
    fun setDone(ctx: Context, key: String, day: LocalDate, done: Boolean): Boolean {
        val p = Prefs(ctx)
        p.setDone(key, day, done)
        p.occurrencesOn(day).firstOrNull { it.key == key }?.let { nm(ctx).cancel(missionNotifId(it)) }
        val today = LocalDate.now()
        if (!done || day != today || p.pointsFrozen || p.missionBonusDay == today.toString() || p.bonusLostToday) return false
        val all = p.occurrencesOn(today)
        val doneN = all.count { p.isDone(it, today) }
        // Num dia mau chega metade.
        if (all.isEmpty() || doneN < (if (p.badToday) BadDay.half(all.size) else all.size)) return false
        p.missionBonusDay = today.toString()
        p.markBonusDay(today)
        p.addPoints(BONUS_POINTS)
        Notify.points(ctx, "🎉 Missões de hoje todas feitas!",
            "+$BONUS_POINTS pontos = +${BONUS_POINTS / 10} min de apps. Grande dia! 💪")
        return true
    }

    // ---------- Comum ----------

    private fun open(ctx: Context, tab: Int, section: Int): PendingIntent =
        PendingIntent.getActivity(ctx, 20 + tab * 10 + section,
            Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, tab)
                .putExtra(MainActivity.EXTRA_SECTION, section)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notify(ctx: Context, id: Int, channel: String, title: String, text: String, open: PendingIntent,
                       silent: Boolean = false, timeoutMs: Long = 0L) {
        val b = Notification.Builder(ctx, if (silent) CH_QUIET else channel)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(Lang.t(title))
            .setContentText(Lang.t(text.lineSequence().first()))
            .setStyle(Notification.BigTextStyle().bigText(Lang.t(text)))
            .setContentIntent(open)
            .setAutoCancel(true)
        if (timeoutMs > 0) b.setTimeoutAfter(timeoutMs)
        try { nm(ctx).notify(id, b.build()) } catch (_: SecurityException) {}
    }

    /** Marca um alarme exato para o próximo aviso (missão, hora de deitar ou 11:00). */
    fun scheduleNext(ctx: Context) {
        try { Scheduler.scheduleUrgent(ctx) } catch (_: Exception) {} // tarefas urgentes: 4 h antes do despertador
        val p = Prefs(ctx)
        val now = LocalDateTime.now()
        val today = now.toLocalDate()
        val nowMin = now.hour * 60 + now.minute
        val c = mutableListOf<LocalDateTime>()
        if (p.bedtimeOn) {
            var bed = today.atTime(p.bedHour, p.bedMinute)
            if (!bed.isAfter(now)) bed = bed.plusDays(1)
            c += bed
            val since = Plan.minutesSinceBed(nowMin, Night.bedMinute(p))
            val night = Plan.nightOf(now, Night.bedMinute(p))
            if (since != null && since < Plan.BED_NAG_MINUTES && night !in p.chargedNights) {
                c += Instant.ofEpochMilli(p.lastBedReminder + Plan.BED_NAG_EVERY_MS)
                    .atZone(ZoneId.systemDefault()).toLocalDateTime().coerceAtLeast(now.plusMinutes(1))
            }
        }
        val bed = Night.bedMinute(p)
        for (o in p.occurrencesOn(today)) {
            if (p.isDone(o, today)) continue
            Plan.nextSlot(Plan.missionSlots(o.minute, bed, p.missionPreHours), nowMin)
                ?.let { c += today.atTime(it / 60, it % 60) }
        }
        for (o in todosAhead(p, today)) if (o.minute > nowMin && p.lastReminder(o.key) < o.minute) c += today.atTime(o.minute / 60, o.minute % 60)
        val tomorrow = today.plusDays(1)
        for (o in todosAhead(p, tomorrow)) c += tomorrow.atTime(o.minute / 60, o.minute % 60)
        for (o in p.occurrencesOn(tomorrow)) {
            val first = Plan.missionSlots(o.minute, bed, p.missionPreHours).first()
            c += tomorrow.atTime(first / 60, first % 60)
        }
        c += if (nowMin < Plan.MORNING) today.atTime(11, 0) else today.plusDays(1).atTime(11, 0)
        try { c += Habits.nextTimes(p, now) } catch (_: Exception) {}
        val at = c.filter { it.isAfter(now) }.minOrNull() ?: return
        Scheduler.scheduleReminders(ctx, at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
    }
}

/** Botão "Feito" nas notificações das missões. */
class MissionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val key = intent.getStringExtra(EXTRA_KEY) ?: return
        val day = intent.getStringExtra(EXTRA_DAY)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now()
        // Aviso antigo, de antes de a missão pedir foto: abre a câmara em vez de marcar logo.
        if (Proof.needed(ctx, key)) { Proof.open(ctx, key, day); return }
        Tasks.finish(ctx, key, day)?.let { Notify.points(ctx, "✅ Missão feita", it) }
        try { BlockService.start(ctx) } catch (_: Exception) {} // atualiza a notificação permanente
    }

    companion object {
        const val EXTRA_KEY = "key"
        const val EXTRA_DAY = "day"
    }
}
