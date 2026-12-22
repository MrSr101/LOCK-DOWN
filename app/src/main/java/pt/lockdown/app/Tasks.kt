package pt.lockdown.app

import android.content.Context
import java.time.LocalDate

/**
 * Pontos das missões: cada missão feita dá 50, cada passo 20, acabar dentro do tempo que escolheste
 * mais 30. Muito de vez em quando (1 em 100) uma missão dá pontos a dobrar, sem avisar.
 * Desmarcar tira os pontos outra vez (não dá para ganhar duas vezes).
 */
object Tasks {
    const val MISSION_POINTS = 50
    const val STEP_POINTS = 20
    const val ON_TIME_POINTS = 30
    /** 1 em 100 (pedido do David, 22 dez; antes era 1 em 5). */
    const val SURPRISE_CHANCE = 0.01

    /** Pontos de uma missão feita: [roll] é um número ao calhas entre 0 e 1. */
    fun missionPoints(roll: Double) = if (roll < SURPRISE_CHANCE) MISSION_POINTS * 2 else MISSION_POINTS

    /** Missões e tarefas criadas hoje: só as primeiras [FRESH_MAX] por dia dão pontos (criar e marcar dava pontos sem fim). */
    const val FRESH_MAX = 5

    data class Result(val points: Int, val surprise: Boolean, val bonus: Boolean, val note: String? = null) {
        /** Texto curto para mostrar (ou null se não houve pontos). */
        fun text(): String? = when {
            points <= 0 && !bonus -> note
            surprise -> "🎁 Surpresa! Pontos a dobrar: +$points" + if (bonus) " e +${Reminders.BONUS_POINTS} (todas feitas)" else ""
            bonus -> "🎉 Todas feitas! +$points e +${Reminders.BONUS_POINTS} pontos"
            else -> "+$points pontos"
        }
    }

    private fun missionId(key: String, day: LocalDate) = "m:$key@$day"
    private fun stepId(key: String, i: Int, day: LocalDate) = "s:$key#$i@$day"
    private fun onTimeId(key: String, day: LocalDate) = "t:$key@$day"
    /** O sorteio (50 ou 100) de cada vez fica guardado: desmarcar e marcar não volta a sortear. */
    private fun rollId(key: String, day: LocalDate) = "r:$key@$day"
    /** A mesma tarefa (mesmo nome e hora) só dá pontos uma vez por dia, mesmo apagada e criada outra vez. */
    private fun nameId(m: Mission, key: String, day: LocalDate) =
        "n:${m.name.trim().lowercase().replace('=', ' ').replace('@', ' ')}:${key.substringAfter(':')}@$day"
    /** Uma hora posta hoje numa missão antiga (mudar 15:00 para 15:01 dava pontos outra vez). */
    private fun movedId(key: String, day: LocalDate) = "h:$key@$day"

    /**
     * Pode dar pontos a esta missão hoje? As criadas antes de hoje sim; das criadas hoje (ou com a hora mudada hoje),
     * só as primeiras [FRESH_MAX] (a vaga fica guardada à primeira vez que dá pontos).
     */
    private fun freshOk(p: Prefs, key: String, day: LocalDate): Boolean {
        val id = key.substringBefore(':')
        val slot = when {
            id.toIntOrNull()?.let { p.createdOn(it) } == day -> "f:$id@$day"
            p.givenFor(movedId(key, day)) != null -> "f:$key@$day"
            else -> return true
        }
        if (p.givenFor(slot) != null) return true
        if (p.givenCount("f:", "@$day") >= FRESH_MAX) return false
        p.setGiven(slot, 1)
        return true
    }

    /**
     * Desmarcar tira os pontos que [id] deu. Se já os gastaste, ficam como dados: voltar a marcar não dá outra vez
     * (marcar, gastar, desmarcar e marcar dava pontos sem fim). Devolve os pontos tirados.
     */
    fun takeBack(p: Prefs, id: String): Int {
        val pts = p.givenFor(id) ?: return 0
        if (p.pointsFrozen || p.pointsBalance < pts) return 0
        p.losePoints(pts, penalty = false)
        p.setGiven(id, null)
        return pts
    }

    // ---------- Guardar, apagar e acabar ----------

    private fun nm(ctx: Context) = ctx.getSystemService(android.app.NotificationManager::class.java)

    /** Id da missão a que pertence esta chave ("5:900" → 5). */
    private fun idOf(key: String) = key.substringBefore(':').toIntOrNull()

    /**
     * Guarda uma missão ou tarefa (nova ou mudada): os avisos das horas antigas saem (ficavam presos, com um "Feito" de
     * uma hora que já não existe) e o temporizador passa para a hora nova.
     */
    fun save(ctx: Context, m: Mission) {
        val p = Prefs(ctx)
        val today = LocalDate.now()
        val old = p.missions.firstOrNull { it.id == m.id }
        var shown = false
        if (old != null) {
            val ids = old.times.map { Reminders.missionNotifId(Occ(old, it.minute)) }.toSet()
            shown = try { nm(ctx).activeNotifications.any { it.id in ids } } catch (_: Exception) { false }
            ids.forEach { nm(ctx).cancel(it) }
            val before = old.times.map { it.minute }.toSet()
            for (t in m.times) if (t.minute !in before) p.setGiven(movedId("${m.id}:${t.minute}", today), 1)
            if (p.doRunning && idOf(p.doKey) == m.id) {
                val at = p.doKey.substringAfter(':').toIntOrNull() ?: 0
                m.times.minByOrNull { kotlin.math.abs(it.minute - at) }?.let { p.doKey = "${m.id}:${it.minute}"; p.doName = m.name }
            }
        }
        p.saveMission(m)
        // O aviso estava à vista: volta com o nome e a hora novos (se ainda for altura).
        if (shown) for (o in p.occurrencesOn(today)) if (o.mission.id == m.id) Reminders.repost(ctx, o.key, today.toString())
        changed(ctx)
    }

    /** Apaga uma missão ou tarefa, com os avisos e o temporizador dela. */
    fun delete(ctx: Context, id: Int) {
        val p = Prefs(ctx)
        val m = p.missions.firstOrNull { it.id == id } ?: return
        for (t in m.times) nm(ctx).cancel(Reminders.missionNotifId(Occ(m, t.minute)))
        if (p.doRunning && idOf(p.doKey) == id) DoService.stop(ctx)
        p.deleteMission(id)
        changed(ctx)
    }

    private fun changed(ctx: Context) {
        Reminders.scheduleNext(ctx)
        BlockService.refreshOverdue()
        BlockService.start(ctx)
    }

    /** Marca como feita. Se o temporizador era desta missão, acaba-o também (com os pontos do tempo). */
    fun finish(ctx: Context, key: String, day: LocalDate): String? {
        val p = Prefs(ctx)
        return if (p.doRunning && p.doKey == key) DoService.complete(ctx) else setMissionDone(ctx, key, day, true).text()
    }

    /** Marca a missão; dá (ou tira) os pontos dela e, se ficarem todas feitas, o prémio do dia. */
    fun setMissionDone(ctx: Context, key: String, day: LocalDate, done: Boolean): Result {
        val p = Prefs(ctx)
        val id = missionId(key, day)
        val m = p.missions.firstOrNull { it.id == idOf(key) }
        // Aviso antigo de uma missão apagada ou de uma hora que mudou: sai, sem pontos.
        if (done && m?.times?.any { "${m.id}:${it.minute}" == key } != true) {
            val minute = key.substringAfter(':').toIntOrNull()
            if (minute != null) idOf(key)?.let { nm(ctx).cancel(Reminders.missionNotifId(it, minute)) }
            return Result(0, false, false, "Essa missão já mudou ou foi apagada: não conta.")
        }
        var pts = 0
        var surprise = false
        var note: String? = null
        if (done && p.givenFor(id) == null) {
            val named = m?.let { nameId(it, key, day) }
            when {
                p.pointsFrozen -> note = "Feita ✓ (${Prefs.FROZEN})"
                named != null && p.givenFor(named) != null -> note = "Feita ✓ (esta tarefa já deu pontos hoje)"
                !freshOk(p, key, day) -> note = "Feita ✓ Sem pontos: só as $FRESH_MAX primeiras missões criadas hoje dão pontos."
                else -> {
                    // Sorteio guardado: desmarcar e voltar a marcar dá o mesmo (e a surpresa só conta uma vez).
                    pts = p.givenFor(rollId(key, day)) ?: missionPoints(Math.random()).also {
                        p.setGiven(rollId(key, day), it)
                        if (it > MISSION_POINTS) p.surprises = p.surprises + 1
                    }
                    surprise = pts > MISSION_POINTS
                    p.setGiven(id, pts)
                    named?.let { p.setGiven(it, pts) }
                    p.addPoints(pts)
                }
            }
        } else if (!done) {
            // Só esta vez a tinha dado: o "já deu pontos hoje" sai com ela (senão apagar o registo de outra cópia dava pontos outra vez).
            if (takeBack(p, id) > 0) m?.let { p.setGiven(nameId(it, key, day), null) }
            takeBack(p, onTimeId(key, day))
        }
        val bonus = Reminders.setDone(ctx, key, day, done)
        // Tarefa com prazo feita: fica hoje na lista como feita (conta para o "X de Y") e sai amanhã.
        // Antes era apagada logo e deixava de contar (David, 18 dez).
        val mId = idOf(key)
        if (done) {
            val minute = key.substringAfter(':').toIntOrNull()
            p.missions.firstOrNull { it.id == mId && it.isTodo }?.let { m ->
                if (minute != null) try {
                    nm(ctx).cancel(Reminders.missionNotifId(Occ(m, minute)))
                } catch (_: Exception) {}
                p.saveMission(m.copy(once = Deadline.finished(day, m.due)))
                p.todosDone = p.todosDone + 1
            }
        } else {
            // Desmarcaste: volta a ser uma tarefa por fazer, com o prazo que tinha.
            p.missions.firstOrNull { it.id == mId && it.finishedOn != null }?.let { m ->
                p.saveMission(m.copy(once = Deadline.encode(Deadline.finishedDue(m.once) ?: day)))
                p.todosDone = (p.todosDone - 1).coerceAtLeast(0)
            }
        }
        return Result(pts, surprise, bonus, note)
    }

    /** Marca um passo; devolve os pontos ganhos (ou negativos, se desmarcaste). */
    fun setStepDone(ctx: Context, key: String, i: Int, day: LocalDate, done: Boolean): Int {
        val p = Prefs(ctx)
        p.setStepDone(key, i, day, done)
        val id = stepId(key, i, day)
        return if (done && p.givenFor(id) == null) {
            if (p.pointsFrozen || !freshOk(p, key, day)) return 0
            p.setGiven(id, STEP_POINTS)
            p.addPoints(STEP_POINTS)
            p.stepsTotal = p.stepsTotal + 1
            STEP_POINTS
        } else if (!done) {
            val g = takeBack(p, id)
            if (g == 0) return 0
            p.stepsTotal = (p.stepsTotal - 1).coerceAtLeast(0)
            -g
        } else 0
    }

    /** Pontos do temporizador da missão (dentro do tempo e mais depressa, ver DoPoints). Uma vez por missão e dia. */
    fun timed(ctx: Context, key: String, day: LocalDate, points: Int): Int {
        val p = Prefs(ctx)
        if (points <= 0 || p.pointsFrozen) return 0
        // Só se a missão também deu pontos (senão mudar a hora e voltar a cronometrar dava estes sem fim).
        if (p.givenFor(missionId(key, day)) == null) return 0
        val id = onTimeId(key, day)
        if (p.givenFor(id) != null) return 0
        p.setGiven(id, points)
        p.addPoints(points)
        return points
    }
}
