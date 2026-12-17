package pt.lockdown.app.desafios

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.ActionMode
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import pt.lockdown.app.Ui
import java.text.Normalizer
import kotlin.random.Random

private fun r(a: Int, b: Int) = Random.nextInt(a, b + 1)

private fun input(ctx: Context, type: Int) = EditText(ctx).apply {
    inputType = type
    textSize = 24f
    setTextColor(Ui.TEXT)
    setHintTextColor(Ui.MUTED)
    background = Ui.round(Ui.CARD2, Ui.dp(ctx, 12).toFloat())
    val p = Ui.dp(ctx, 12)
    setPadding(p, p, p, p)
}

/** Grelha quadrada de botões, n×n. */
private fun grid(ctx: Context, n: Int, label: (Int) -> String, onTap: (Int, Button) -> Unit): Pair<GridLayout, List<Button>> {
    val g = GridLayout(ctx).apply { columnCount = n; rowCount = n }
    val size = (ctx.resources.displayMetrics.widthPixels - Ui.dp(ctx, 64)) / n
    val m = Ui.dp(ctx, 3)
    val buttons = (0 until n * n).map { i ->
        Button(ctx).apply {
            text = label(i)
            textSize = if (n >= 5) 18f else 22f
            setTextColor(Ui.TEXT)
            background = Ui.round(Ui.CARD2, Ui.dp(ctx, 10).toFloat())
            layoutParams = GridLayout.LayoutParams().apply {
                width = size - 2 * m; height = size - 2 * m; setMargins(m, m, m, m)
            }
            setOnClickListener { onTap(i, this) }
        }
    }
    buttons.forEach { g.addView(it) }
    return g to buttons
}

/** 3 contas seguidas sem errar; um erro volta ao início. */
class MathChallenge(ctx: Context, difficulty: Int, private val need: Int = 3) : Challenge(ctx, difficulty) {
    override val title = "Contas"
    private var ok = 0
    private var answer = 0

    override fun createView(): View {
        val col = Ui.column(ctx, 14)
        val hint = Ui.text(ctx, "", 15f, Ui.MUTED)
        val q = Ui.text(ctx, "", 40f, bold = true).apply { gravity = Gravity.CENTER }
        val field = input(ctx, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED).apply {
            setHint("Resposta"); gravity = Gravity.CENTER; imeOptions = EditorInfo.IME_ACTION_DONE
        }
        fun next() {
            val (text, ans) = when (difficulty) {
                0 -> { val x = r(12, 49); val y = r(11, 49); "$x + $y" to x + y }
                1 -> { val x = r(3, 12); val y = r(4, 12); val z = r(11, 60); "$x × $y + $z" to x * y + z }
                else -> { val x = r(13, 29); val y = r(4, 9); val z = r(11, 49); "$x × $y − $z" to x * y - z }
            }
            answer = ans
            q.text = text
            hint.text = "Conta ${ok + 1} de $need · um erro volta ao início"
            field.setText("")
        }
        fun submit() {
            val v = field.text.toString().trim().toIntOrNull()
            if (v != null && v == answer) {
                ok++
                if (ok >= need) onDone() else next()
            } else {
                ok = 0
                onMistake()
                next()
            }
        }
        field.setOnEditorActionListener { _, _, _ -> submit(); true }
        col.addView(hint); col.addView(q); col.addView(field)
        col.addView(Ui.button(ctx, "Confirmar") { submit() })
        next()
        field.requestFocus()
        return col
    }
}

/** Repete a ordem das casas que acendem. */
class MemoryChallenge(ctx: Context, difficulty: Int) : Challenge(ctx, difficulty) {
    override val title = "Memória"
    private val h = Handler(Looper.getMainLooper())
    private val n = if (difficulty == 0) 3 else if (difficulty == 1) 3 else 4
    private val len = if (difficulty == 0) 3 else if (difficulty == 1) 5 else 7
    private var seq = listOf<Int>()
    private var pos = 0
    private var busy = true

    override fun createView(): View {
        val col = Ui.column(ctx, 14)
        val hint = Ui.text(ctx, "", 16f, Ui.MUTED)
        lateinit var cells: List<Button>
        fun light(b: Button, on: Boolean, color: Int = Ui.ACCENT) {
            b.background = Ui.round(if (on) color else Ui.CARD2, Ui.dp(ctx, 10).toFloat())
        }
        fun play() {
            h.removeCallbacksAndMessages(null)
            val s = mutableListOf<Int>()
            repeat(len) { var c: Int; do c = r(0, n * n - 1) while (s.isNotEmpty() && c == s.last()); s.add(c) }
            seq = s; pos = 0; busy = true
            hint.text = "Observa a ordem…"
            seq.forEachIndexed { i, c ->
                h.postDelayed({ light(cells[c], true) }, 600L + i * 650L)
                h.postDelayed({ light(cells[c], false) }, 600L + i * 650L + 420L)
            }
            h.postDelayed({ busy = false; hint.text = "Agora repete as $len casas, pela mesma ordem" }, 600L + len * 650L)
        }
        val (g, b) = grid(ctx, n, { "" }) { i, btn ->
            if (busy) return@grid
            light(btn, true, Ui.MUTED); h.postDelayed({ light(btn, false) }, 180)
            if (i == seq[pos]) {
                if (++pos == len) { busy = true; h.postDelayed({ onDone() }, 250) }
            } else {
                onMistake(); busy = true
                hint.text = "Errado. Nova sequência…"
                h.postDelayed({ play() }, 800)
            }
        }
        cells = b
        col.addView(hint); col.addView(g)
        play()
        return col
    }

    override fun dispose() = h.removeCallbacksAndMessages(null)
}

/** Escreve a frase à mão. Colar não funciona. */
class PhraseChallenge(ctx: Context, difficulty: Int) : Challenge(ctx, difficulty) {
    override val title = "Frase"

    override fun createView(): View {
        val phrase = PHRASES[difficulty.coerceIn(0, 2)].random()
        val col = Ui.column(ctx, 14)
        col.addView(Ui.text(ctx,
            (if (difficulty == 2) "Escreve exatamente, com maiúsculas, acentos e pontuação."
            else "Escreve a frase. Maiúsculas e acentos não contam.") + " Colar não funciona.",
            15f, Ui.MUTED))
        col.addView(Ui.text(ctx, phrase, 21f).apply {
            background = Ui.round(Ui.CARD2, Ui.dp(ctx, 12).toFloat())
            val p = Ui.dp(ctx, 12); setPadding(p, p, p, p)
            setTextIsSelectable(false)
            pt.lockdown.app.Lang.keep(this) // a frase fica em português (é a que se compara)
        })
        // Sem sugestões do teclado: assim não dá para completar palavras de uma vez.
        val field = input(ctx, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD).apply {
            textSize = 19f; minLines = 3; gravity = Gravity.TOP
            isLongClickable = false
            val noMenu = object : ActionMode.Callback {
                override fun onCreateActionMode(m: ActionMode?, menu: Menu?) = false
                override fun onPrepareActionMode(m: ActionMode?, menu: Menu?) = false
                override fun onActionItemClicked(m: ActionMode?, item: MenuItem?) = false
                override fun onDestroyActionMode(m: ActionMode?) {}
            }
            customSelectionActionModeCallback = noMenu
            customInsertionActionModeCallback = noMenu
        }
        val target = norm(phrase)
        field.addTextChangedListener(object : TextWatcher {
            private var cutStart = -1
            private var cutEnd = -1
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                // Mais de 3 letras de uma vez = colado ou ditado: essa parte é apagada.
                if (count - before > 3) { cutStart = start; cutEnd = start + count }
            }
            override fun afterTextChanged(s: Editable?) {
                if (s == null) return
                if (cutStart >= 0) {
                    val a = cutStart; val b = cutEnd.coerceAtMost(s.length)
                    cutStart = -1
                    if (a < b) { s.delete(a, b); return } // delete volta a chamar este método
                }
                val okSoFar = target.startsWith(norm(s.toString()))
                field.setTextColor(if (okSoFar) Ui.TEXT else Ui.ACCENT)
            }
        })
        col.addView(field)
        col.addView(Ui.button(ctx, "Confirmar") {
            if (norm(field.text.toString()) == target) onDone()
            else { onMistake(); field.setTextColor(Ui.ACCENT) }
        })
        field.requestFocus()
        return col
    }

    private fun norm(s: String): String =
        if (difficulty == 2) s.trim()
        else Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^\\w\\s]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

    companion object {
        val PHRASES = listOf(
            listOf("Bom dia, hoje vai correr bem", "Levanta-te e bebe um copo de água",
                "O sol já nasceu lá fora", "Primeiro os pés no chão, depois o resto"),
            listOf("Quem cedo madruga, Deus ajuda, e eu já estou de pé.",
                "Hoje abro a janela, respiro fundo e começo o dia com calma.",
                "Às sete e meia já estou vestido e pronto para sair.",
                "Se escrevi isto tudo, então já estou acordado de verdade."),
            listOf("À beira-mar, o pescador comeu pão, queijo e figos às 06h45.",
                "Três tristes tigres comeram trigo num trigal; eu já acordei!",
                "Caí da cama às 7h03 e nem o café (bem forte) me salvou: 2,50 €.",
                "O João pôs a mesa às 8h15, mas a Inês já tinha saído, não é?"),
        )
    }
}

/** Toca nos números do 1 ao fim, por ordem. */
class OrderChallenge(ctx: Context, difficulty: Int) : Challenge(ctx, difficulty) {
    override val title = "Por ordem"
    private val h = Handler(Looper.getMainLooper())

    override fun createView(): View {
        val n = when (difficulty) { 0 -> 3; 1 -> 4; else -> 5 }
        val total = n * n
        val values = (1..total).shuffled()
        var k = 1
        val col = Ui.column(ctx, 14)
        col.addView(Ui.text(ctx, "Toca do 1 ao $total, por ordem" +
            if (difficulty == 0) "" else " · um erro volta ao início", 16f, Ui.MUTED))
        lateinit var cells: List<Button>
        val (g, b) = grid(ctx, n, { values[it].toString() }) { i, btn ->
            if (values[i] == k) {
                btn.background = Ui.round(Ui.OK, Ui.dp(ctx, 10).toFloat())
                btn.setTextColor(Color.BLACK); btn.isEnabled = false
                if (++k > total) h.postDelayed({ onDone() }, 200)
            } else {
                onMistake()
                btn.background = Ui.round(Ui.ACCENT, Ui.dp(ctx, 10).toFloat())
                h.postDelayed({ if (btn.isEnabled) btn.background = Ui.round(Ui.CARD2, Ui.dp(ctx, 10).toFloat()) }, 300)
                if (difficulty != 0) {
                    k = 1
                    cells.forEach {
                        it.isEnabled = true; it.setTextColor(Ui.TEXT)
                        it.background = Ui.round(Ui.CARD2, Ui.dp(ctx, 10).toFloat())
                    }
                }
            }
        }
        cells = b
        col.addView(g)
        return col
    }

    override fun dispose() = h.removeCallbacksAndMessages(null)
}

/** Usado na confirmação de acordado: uma conta fácil. */
fun quickCheck(ctx: Context) = MathChallenge(ctx, 0, need = 1)
