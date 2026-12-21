package pt.lockdown.app

import android.content.Context
import java.time.LocalDate

/**
 * Pontos das missões: cada missão feita dá 50, cada passo 20, acabar dentro do tempo que escolheste
 * mais 30. Às vezes (1 em 5) uma missão dá pontos a dobrar, sem avisar.
 * Desmarcar tira os pontos outra vez (não dá para ganhar duas vezes).
 */
object Tasks {
    const val MISSION_POINTS = 50
    const val STEP_POINTS = 20
    const val ON_TIME_POINTS = 30
    const val SURPRISE_CHANCE = 0.2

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
    private fun freshId(missionId: Int, day: LocalDate) = "f:$missionId@$day"

    /**
     * Pode dar pontos a esta missão hoje? As criadas antes de hoje sim; das criadas hoje, só as primeiras [FRESH_MAX]
     * (a vaga fica guardada à primeira vez que dá pontos).
     */
    private fun freshOk(p: Prefs, missionId: Int?, day: LocalDate): Boolean {
        if (missionId == null || p.createdOn(missionId) != day) return true
        if (p.givenFor(freshId(missionId, day)) != null) return true
        if (p.givenCount("f:", "@$day") >= FRESH_MAX) return false
        p.setGiven(freshId(missionId, day), 1)
        return true
    }

    /** Marca a missão; dá (ou tira) os pontos dela e, se ficarem todas feitas, o prémio do dia. */
    fun setMissionDone(ctx: Context, key: String, day: LocalDate, done: Boolean): Result {
        val p = Prefs(ctx)
        val id = missionId(key, day)
        val m = p.missions.firstOrNull { it.id == key.substringBefore(':').toIntOrNull() }
        var pts = 0
        var surprise = false
        var note: String? = null
        if (done && p.givenFor(id) == null) {
            val named = m?.let { nameId(it, key, day) }
            when {
                named != null && p.givenFor(named) != null -> note = "Feita ✓ (esta tarefa já deu pontos hoje)"
                !freshOk(p, m?.id, day) -> note = "Feita ✓ Sem pontos: só as $FRESH_MAX primeiras missões criadas hoje dão pontos."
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
            p.givenFor(id)?.let { p.losePoints(it, penalty = false); p.setGiven(id, null); m?.let { mm -> p.setGiven(nameId(mm, key, day), null) } }
            p.givenFor(onTimeId(key, day))?.let { p.losePoints(it, penalty = false); p.setGiven(onTimeId(key, day), null) }
        }
        val bonus = Reminders.setDone(ctx, key, day, done)
        // Tarefa com prazo feita: fica hoje na lista como feita (conta para o "X de Y") e sai amanhã.
        // Antes era apagada logo e deixava de contar (David, 18 dez).
        val mId = key.substringBefore(':').toIntOrNull()
        if (done) {
            val minute = key.substringAfter(':').toIntOrNull()
            p.missions.firstOrNull { it.id == mId && it.isTodo }?.let { m ->
                if (minute != null) try {
                    ctx.getSystemService(android.app.NotificationManager::class.java).cancel(Reminders.missionNotifId(Occ(m, minute)))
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
            if (!freshOk(p, key.substringBefore(':').toIntOrNull(), day)) return 0
            p.setGiven(id, STEP_POINTS)
            p.addPoints(STEP_POINTS)
            p.stepsTotal = p.stepsTotal + 1
            STEP_POINTS
        } else if (!done) {
            val g = p.givenFor(id) ?: return 0
            p.losePoints(g, penalty = false)
            p.setGiven(id, null)
            p.stepsTotal = (p.stepsTotal - 1).coerceAtLeast(0)
            -g
        } else 0
    }

    /** Pontos do temporizador da missão (dentro do tempo e mais depressa, ver DoPoints). Uma vez por missão e dia. */
    fun timed(ctx: Context, key: String, day: LocalDate, points: Int): Int {
        if (points <= 0) return 0
        val p = Prefs(ctx)
        val id = onTimeId(key, day)
        if (p.givenFor(id) != null) return 0
        p.setGiven(id, points)
        p.addPoints(points)
        return points
    }
}
