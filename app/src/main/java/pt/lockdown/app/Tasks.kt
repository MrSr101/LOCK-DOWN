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

    data class Result(val points: Int, val surprise: Boolean, val bonus: Boolean) {
        /** Texto curto para mostrar (ou null se não houve pontos). */
        fun text(): String? = when {
            points <= 0 && !bonus -> null
            surprise -> "🎁 Surpresa! Pontos a dobrar: +$points" + if (bonus) " e +${Reminders.BONUS_POINTS} (todas feitas)" else ""
            bonus -> "🎉 Todas feitas! +$points e +${Reminders.BONUS_POINTS} pontos"
            else -> "+$points pontos"
        }
    }

    private fun missionId(key: String, day: LocalDate) = "m:$key@$day"
    private fun stepId(key: String, i: Int, day: LocalDate) = "s:$key#$i@$day"
    private fun onTimeId(key: String, day: LocalDate) = "t:$key@$day"

    /** Marca a missão; dá (ou tira) os pontos dela e, se ficarem todas feitas, o prémio do dia. */
    fun setMissionDone(ctx: Context, key: String, day: LocalDate, done: Boolean): Result {
        val p = Prefs(ctx)
        val id = missionId(key, day)
        var pts = 0
        var surprise = false
        if (done && p.givenFor(id) == null) {
            pts = missionPoints(Math.random())
            surprise = pts > MISSION_POINTS
            p.setGiven(id, pts)
            p.addPoints(pts)
            if (surprise) p.surprises = p.surprises + 1
        } else if (!done) {
            p.givenFor(id)?.let { p.losePoints(it, penalty = false); p.setGiven(id, null) }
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
        return Result(pts, surprise, bonus)
    }

    /** Marca um passo; devolve os pontos ganhos (ou negativos, se desmarcaste). */
    fun setStepDone(ctx: Context, key: String, i: Int, day: LocalDate, done: Boolean): Int {
        val p = Prefs(ctx)
        p.setStepDone(key, i, day, done)
        val id = stepId(key, i, day)
        return if (done && p.givenFor(id) == null) {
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
