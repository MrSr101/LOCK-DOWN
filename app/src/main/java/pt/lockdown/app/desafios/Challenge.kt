package pt.lockdown.app.desafios

import android.content.Context
import android.view.View

/** Um desafio do despertador. Chama [onDone] quando estiver resolvido. */
abstract class Challenge(val ctx: Context, val difficulty: Int) {
    abstract val title: String
    var onDone: () -> Unit = {}
    var onMistake: () -> Unit = {}
    abstract fun createView(): View
    open fun dispose() {}

    companion object {
        const val SQUATS = "agachamentos"
    }
}
