package pt.lockdown.app

import androidx.health.connect.client.records.ExerciseSessionRecord as E

/**
 * Que treinos dão pontos (pedido do David, 24 dez): combate, força, corrida e futebol. Caminhadas, bicicleta, ioga e
 * afins não: os relógios detetam-nas sozinhos e davam pontos por andar na rua.
 */
object Sport {
    enum class Counts {
        YES, NO,
        /** Treino sem tipo nem nome que ajude: só com esforço a sério ([hard]). */
        IF_HARD,
    }

    private val TRAINING = setOf(
        E.EXERCISE_TYPE_BOXING, E.EXERCISE_TYPE_MARTIAL_ARTS,
        E.EXERCISE_TYPE_STRENGTH_TRAINING, E.EXERCISE_TYPE_WEIGHTLIFTING, E.EXERCISE_TYPE_CALISTHENICS,
        E.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING,
        E.EXERCISE_TYPE_RUNNING, E.EXERCISE_TYPE_RUNNING_TREADMILL,
        E.EXERCISE_TYPE_SOCCER,
    )
    private val WALKS = setOf(E.EXERCISE_TYPE_WALKING, E.EXERCISE_TYPE_HIKING, E.EXERCISE_TYPE_WHEELCHAIR)

    /** O Health Connect não tem kickboxing: há apps que o mandam como "outro treino" só com o nome certo. */
    private val NAMES = Regex("\\b(kick|box|muay|mma\\b|karat|jud[oô]|jiu|krav|taekwon|sparring|artes marciais|martial|" +
        "for[cç]a|strength|weights|muscula|calist|crossfit|hiit|corrida|correr|run|jog|futebol|futsal|football|soccer|" +
        "metabopulse)", RegexOption.IGNORE_CASE)
    private val WALK_NAMES = Regex("\\b(caminh|passei|walk|hik|trek)", RegexOption.IGNORE_CASE)

    fun counts(type: Int, title: String?): Counts = when {
        type in TRAINING -> Counts.YES
        type in WALKS -> Counts.NO
        title != null && NAMES.containsMatchIn(title) -> Counts.YES
        type != E.EXERCISE_TYPE_OTHER_WORKOUT || (title != null && WALK_NAMES.containsMatchIn(title)) -> Counts.NO
        else -> Counts.IF_HARD
    }

    /** Batimentos médios de um treino a sério: a andar ficam quase sempre abaixo. */
    private const val HARD_BPM = 120.0
    /** Sem batimentos: calorias por minuto acima do repouso (a andar depressa são 3 a 5; futebol e kickboxing passam de 7). */
    private const val HARD_KCAL_PER_MIN = 6.5

    /** Foi treino ou foi só andar depressa? Decidem os batimentos; sem eles, as calorias. */
    fun hard(kcal: Int, minutes: Int, bpm: Double?): Boolean =
        if (bpm != null) bpm >= HARD_BPM else kcal >= minutes * HARD_KCAL_PER_MIN

    const val WHAT = "boxe e artes marciais, força, corrida e futebol"
}
