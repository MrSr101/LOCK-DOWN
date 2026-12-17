package pt.lockdown.app

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate

/**
 * Um livro que estás a ler. [edition]: editora e ano (e ISBN) da edição que tens, para a IA saber que parte
 * do livro são as páginas que dizes. [id] separa dois livros com o mesmo título.
 */
data class Book(
    val title: String,
    val author: String,
    val pages: Int,
    val about: String,
    val page: Int,
    val edition: String = "",
    val id: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("t", title).put("a", author).put("n", pages)
        .put("s", about.take(3000)).put("p", page).put("e", edition)

    companion object {
        fun from(o: JSONObject) = Book(o.getString("t"), o.optString("a"), o.optInt("n"), o.optString("s"), o.optInt("p"),
            o.optString("e"), o.optString("id").ifBlank { o.getString("t") })
    }
}

/** Livros que estás a ler (vários ao mesmo tempo), resumos e páginas lidas (guardado em JSON). */
class BookStore(ctx: Context) {
    private val p = ctx.getSharedPreferences("leitura", Context.MODE_PRIVATE)

    /** Os livros a ler agora, o último em que mexeste primeiro. */
    var books: List<Book>
        get() {
            val raw = p.getString("livros", null)
            if (raw == null) {
                // versão antiga: um livro só
                val old = p.getString("livro", null)?.let { runCatching { Book.from(JSONObject(it)) }.getOrNull() }
                return listOfNotNull(old)
            }
            return runCatching { JSONArray(raw).let { a -> (0 until a.length()).map { Book.from(a.getJSONObject(it)) } } }
                .getOrDefault(emptyList())
        }
        set(v) = p.edit().putString("livros", JSONArray(v.map { it.toJson() }).toString()).remove("livro").apply()

    fun get(id: String) = books.firstOrNull { it.id == id }

    /** Guarda (ou atualiza) e põe-no no topo. */
    fun save(b: Book) { books = listOf(b) + books.filter { it.id != b.id } }

    fun remove(id: String) { books = books.filter { it.id != id } }

    fun newId() = "l" + System.currentTimeMillis()

    /** Resumos deste livro, com as páginas (os mais recentes no fim). */
    fun entries(b: Book): List<JSONObject> = log().filter {
        val id = it.optString("id")
        if (id.isNotBlank()) id == b.id else it.optString("t") == b.title
    }

    fun summaries(b: Book): List<String> = entries(b).map { it.optString("r") }

    fun log(): List<JSONObject> = runCatching {
        val a = JSONArray(p.getString("registos", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }
    }.getOrDefault(emptyList())

    fun add(b: Book, from: Int, to: Int, pages: Int, summary: String) {
        val list = log() + JSONObject().put("id", b.id).put("t", b.title).put("de", from).put("ate", to).put("n", pages)
            .put("r", summary).put("em", System.currentTimeMillis()).put("dia", LocalDate.now().toString())
        p.edit().putString("registos", JSONArray(list.takeLast(120)).toString())
            .putInt("total", total + pages).apply()
    }

    val total: Int get() = p.getInt("total", 0)
    fun pagesToday(): Int = log().filter { it.optString("dia") == LocalDate.now().toString() }.sumOf { it.optInt("n") }
    fun lastAt(): Long? = log().lastOrNull()?.optLong("em")?.takeIf { it > 0 }
}

/** Pesquisa de livros (Google Books, sem conta) e verificação opcional com o Gemini. */
object Books {
    /** Cada resultado é uma edição (editora, ano, páginas, ISBN). */
    fun search(q: String): List<Book> {
        val url = URL("https://www.googleapis.com/books/v1/volumes?maxResults=15&printType=books&q=" +
            URLEncoder.encode(q, "UTF-8"))
        val c = url.openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 10_000
        return try {
            if (c.responseCode != 200) return emptyList()
            val items = JSONObject(c.inputStream.bufferedReader().readText()).optJSONArray("items") ?: return emptyList()
            (0 until items.length()).mapNotNull { i ->
                val item = items.getJSONObject(i)
                val v = item.optJSONObject("volumeInfo") ?: return@mapNotNull null
                val authors = v.optJSONArray("authors")?.let { a -> (0 until a.length()).joinToString(", ") { a.getString(it) } }
                val isbn = v.optJSONArray("industryIdentifiers")?.let { a ->
                    (0 until a.length()).map { a.getJSONObject(it) }
                        .sortedByDescending { it.optString("type") == "ISBN_13" }.firstOrNull()?.optString("identifier")
                }
                val edition = listOfNotNull(v.optString("publisher").ifBlank { null }, v.optString("publishedDate").take(4).ifBlank { null },
                    v.optString("language").ifBlank { null }?.uppercase(), isbn?.let { "ISBN $it" }).joinToString(" · ")
                Book(v.optString("title") + (v.optString("subtitle").takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""),
                    authors.orEmpty(), v.optInt("pageCount"), v.optString("description"), 0, edition,
                    "g" + item.optString("id").ifBlank { System.currentTimeMillis().toString() })
            }.filter { it.title.isNotBlank() }
        } finally { c.disconnect() }
    }

    /**
     * Pergunta ao Gemini se o resumo bate com aquelas páginas daquela edição. Devolve (aceite, motivo), ou null se
     * não deu para perguntar (sem chave, sem rede…): aí fica só a verificação do telemóvel.
     */
    fun aiCheck(ctx: Context, store: BookStore, book: Book, from: Int, to: Int, summary: String): Pair<Boolean, String>? {
        if (!Gemini.ready(ctx)) return null
        val prev = store.entries(book).takeLast(5).map { "p. ${it.optInt("de")}–${it.optInt("ate")}: ${it.optString("r").take(400)}" }
        val where = if (book.pages > 0) " (cerca de ${from * 100 / book.pages}% a ${to * 100 / book.pages}% do livro)" else ""
        val prompt = """
            És um verificador rigoroso mas justo de uma app que dá pontos por ler (o leitor tem PHDA: ler custa-lhe).
            O utilizador diz que leu as páginas $from a $to$where do livro "${book.title}"${if (book.author.isNotBlank()) " de ${book.author}" else ""}.
            Edição: ${book.edition.ifBlank { "desconhecida" }}${if (book.pages > 0) ", ${book.pages} páginas" else ""}.
            Sinopse: ${book.about.take(1500).ifBlank { "(sem sinopse)" }}
            Resumos anteriores dele deste livro: ${if (prev.isEmpty()) "(nenhum)" else prev.joinToString(" || ")}
            Resumo agora: "$summary"
            Passos:
            1. Se conheces bem este livro, vê que parte corresponde a estas páginas nesta edição (dá margem de alguns
               capítulos: as edições mudam a paginação) e se o resumo bate com o que acontece aí. Recusa se contar
               coisas claramente de outra parte do livro ou se contradisser o livro.
            2. Se não conheces bem o livro, dá o benefício da dúvida: aceita se for coerente com a sinopse e com os
               resumos anteriores (continua a história, as mesmas personagens ou ideias) e falar de coisas concretas.
            3. Recusa sempre texto ao acaso, que fale de outra coisa, tão genérico que servia para qualquer livro, ou que
               copie a sinopse.
            Responde só em JSON: {"aceite": true ou false, "conheco": true ou false, "motivo": "uma frase curta em
            português de Portugal, a falar com o utilizador por tu"}
        """.trimIndent()
        val body = JSONObject()
            .put("contents", JSONArray().put(Gemini.userText(prompt)))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("temperature", 0))
        val content = Gemini.call(ctx, body).content ?: return null
        return try {
            val text = Gemini.text(content)
            val o = JSONObject(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1))
            o.optBoolean("aceite", false) to o.optString("motivo").ifBlank { "Resumo verificado." }
        } catch (_: Exception) { null }
    }
}

/** Ecrã da leitura: escolher o livro, dizer até que página leste e resumir. */
class ReadingActivity : Activity() {
    private val scope = MainScope()
    private lateinit var store: BookStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = BookStore(this)
        show()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun page(build: LinearLayout.() -> Unit) {
        val col = Ui.column(this, 16).apply { setBackgroundColor(Ui.BG); build() }
        Ui.applyInsets(col, Ui.dp(this, 20))
        setContentView(ScrollView(this).apply { isFillViewport = true; setBackgroundColor(Ui.BG); addView(col) })
    }

    private fun field(parent: LinearLayout, hint: String, value: String, type: Int): TextInputEditText {
        val til = TextInputLayout(this).apply { this.hint = hint }
        val f = TextInputEditText(til.context).apply { setText(value); inputType = type }
        til.addView(f)
        parent.addView(til, LinearLayout.LayoutParams(-1, -2))
        return f
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun show() {
        val list = store.books
        if (list.isEmpty()) choose() else shelf(list)
    }

    /** Os livros que estás a ler: tocar num para registar páginas. */
    private fun shelf(list: List<Book>) = page {
        addView(Ui.text(context, "📖 Os teus livros", 24f, bold = true))
        addView(Ui.text(context, "+${Reading.POINTS_PER_PAGE} pontos por página · hoje: ${store.pagesToday()} de " +
            "${Reading.MAX_PAGES_DAY} páginas (todos os livros juntos)", 14f, Ui.MUTED))
        for (b in list) addView(Ui.card(context).apply {
            addView(Ui.text(context, b.title, 18f, bold = true))
            addView(Ui.text(context, listOfNotNull(b.author.ifBlank { null }, b.edition.ifBlank { null }).joinToString(" · ")
                .ifBlank { "Edição por dizer" }, 13f, Ui.MUTED))
            addView(Ui.text(context, if (b.pages > 0) "Página ${b.page} de ${b.pages}" else "Página ${b.page}", 15f))
            if (b.pages > 0) addView(com.google.android.material.progressindicator.LinearProgressIndicator(context).apply {
                max = b.pages; progress = b.page.coerceAtMost(b.pages); trackCornerRadius = Ui.dp(context, 4)
                trackThickness = Ui.dp(context, 6)
            }, LinearLayout.LayoutParams(-1, -2))
            setOnClickListener { read(b) }
        }, LinearLayout.LayoutParams(-1, -2))
        addView(Ui.button(context, "Outro livro", primary = false) { choose() }, LinearLayout.LayoutParams(-1, Ui.dp(context, 52)))
    }

    /** Procurar o livro e escolher a edição que tens (ou escrever à mão). */
    private fun choose() = page {
        if (store.books.isNotEmpty()) addView(Ui.text(context, "‹  Os teus livros", 16f, Ui.ACCENT, bold = true).apply {
            setOnClickListener { show() }
        })
        addView(Ui.text(context, "📖 Que livro estás a ler?", 24f, bold = true))
        addView(Ui.text(context, "Escolhe a edição que tens (editora, ano, páginas): assim a IA sabe que parte do livro são as " +
            "páginas que disseres.", 14f, Ui.MUTED))
        val q = field(this, "Título (e autor, se quiseres)", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val results = Ui.column(context, 8)
        addView(Ui.button(context, "Procurar") {
            val text = q.text?.toString()?.trim().orEmpty()
            if (text.isEmpty()) return@button
            results.removeAllViews()
            results.addView(Ui.text(context, "A procurar…", 15f, Ui.MUTED))
            scope.launch {
                val list = withContext(Dispatchers.IO) { runCatching { Books.search(text) }.getOrDefault(emptyList()) }
                results.removeAllViews()
                for (bk in list) results.addView(Ui.card(context).apply {
                    addView(Ui.text(context, bk.title, 17f, bold = true))
                    addView(Ui.text(context, listOfNotNull(bk.author.ifBlank { null },
                        if (bk.pages > 0) "${bk.pages} páginas" else null).joinToString(" · "), 14f, Ui.MUTED))
                    if (bk.edition.isNotBlank()) addView(Ui.text(context, bk.edition, 13f, Ui.MUTED))
                    setOnClickListener { startBook(bk) }
                })
                results.addView(Ui.button(context, "Não está aqui: escrever à mão", primary = false) { manual(text) })
            }
        }, LinearLayout.LayoutParams(-1, Ui.dp(context, 52)))
        addView(results, LinearLayout.LayoutParams(-1, -2))
    }

    /** Já leste uma parte? Diz em que página estás (o resumo começa daí). */
    private fun startBook(bk: Book) {
        val id = bk.id.ifBlank { store.newId() }
        if (store.get(id) != null) { read(store.get(id)!!); return }
        val til = TextInputLayout(this).apply { hint = "Em que página estás agora? (0 se vais começar)" }
        val f = TextInputEditText(til.context).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText("0") }
        til.addView(f)
        val box = Ui.column(this, 0).apply { val p = Ui.dp(context, 24); setPadding(p, Ui.dp(context, 8), p, 0); addView(til) }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(bk.title)
            .setMessage("As páginas que já leste antes não dão pontos.")
            .setView(box)
            .setPositiveButton("Começar") { _, _ ->
                val at = (f.text?.toString()?.toIntOrNull() ?: 0).coerceIn(0, if (bk.pages > 0) bk.pages else 5000)
                val b = bk.copy(page = at, id = id)
                store.save(b)
                read(b)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** Livro que não aparece na pesquisa: título, autor, edição e páginas à mão. */
    private fun manual(title: String) = page {
        addView(Ui.text(context, "📖 Livro à mão", 24f, bold = true))
        val t = field(this, "Título", title, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val a = field(this, "Autor", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val e = field(this, "Edição (editora e ano, ex.: Porto Editora 2019)", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val n = field(this, "Quantas páginas tem", "", InputType.TYPE_CLASS_NUMBER)
        addView(Ui.button(context, "Continuar") {
            val tt = t.text?.toString()?.trim().orEmpty()
            if (tt.isEmpty()) { t.error = "Falta o título."; return@button }
            startBook(Book(tt, a.text?.toString()?.trim().orEmpty(), n.text?.toString()?.toIntOrNull() ?: 0, "", 0,
                e.text?.toString()?.trim().orEmpty(), store.newId()))
        }, LinearLayout.LayoutParams(-1, Ui.dp(context, 52)))
    }

    private fun read(b: Book) = page {
        addView(Ui.text(context, "‹  Os teus livros", 16f, Ui.ACCENT, bold = true).apply { setOnClickListener { show() } })
        addView(Ui.card(context).apply {
            addView(Ui.text(context, b.title, 22f, bold = true))
            if (b.author.isNotBlank()) addView(Ui.text(context, b.author, 15f, Ui.MUTED))
            if (b.edition.isNotBlank()) addView(Ui.text(context, b.edition, 13f, Ui.MUTED))
            addView(Ui.text(context, if (b.pages > 0) "Página ${b.page} de ${b.pages}" else "Página ${b.page}", 16f))
            addView(Ui.text(context, "Acabei / tirar da lista", 14f, Ui.ACCENT).apply {
                setPadding(0, Ui.dp(context, 6), 0, 0)
                setOnClickListener {
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(this@ReadingActivity)
                        .setTitle("Tirar \"${b.title}\"?")
                        .setMessage("Os pontos e os resumos ficam. Podes voltar a juntá-lo depois.")
                        .setPositiveButton("Tirar") { _, _ -> store.remove(b.id); show() }
                        .setNegativeButton("Cancelar", null)
                        .show()
                }
            })
        }, LinearLayout.LayoutParams(-1, -2))

        val today = store.pagesToday()
        addView(Ui.text(context, "+${Reading.POINTS_PER_PAGE} pontos por página · hoje: $today de ${Reading.MAX_PAGES_DAY} páginas",
            14f, Ui.MUTED))
        val to = field(this, "Leste até à página…", "", InputType.TYPE_CLASS_NUMBER)
        val summary = field(this, "Resume o que leste (quem aparece, o que acontece, o que aprendeste)", "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        summary.minLines = 5
        val count = Ui.text(context, "", 14f, Ui.MUTED)
        addView(count)
        val result = Ui.text(context, "", 16f)
        fun pages() = ((to.text?.toString()?.toIntOrNull() ?: 0) - b.page).coerceAtLeast(0)
        fun updateCount() {
            val n = Reading.words(summary.text?.toString().orEmpty()).size
            val pg = pages()
            count.text = if (pg > 0) "$pg páginas · $n de ${Reading.minWords(pg)} palavras" else "$n palavras"
        }
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = updateCount()
        }
        to.addTextChangedListener(watcher)
        summary.addTextChangedListener(watcher)
        updateCount()
        lateinit var send: View
        send = Ui.button(context, "Enviar resumo") {
            val toPage = to.text?.toString()?.toIntOrNull() ?: 0
            val pg = toPage - b.page
            val text = summary.text?.toString()?.trim().orEmpty()
            when {
                pg <= 0 -> { say(result, "A página tem de ser depois da ${b.page}.", false); return@button }
                b.pages > 0 && toPage > b.pages + 5 -> { say(result, "Esse livro só tem ${b.pages} páginas.", false); return@button }
            }
            val since = store.lastAt()?.let { (System.currentTimeMillis() - it) / 60_000L }
            val allowed = Reading.allowedPages(pg, today, since)
            if (allowed <= 0) {
                say(result, if (today >= Reading.MAX_PAGES_DAY) "Hoje já contaste ${Reading.MAX_PAGES_DAY} páginas. Amanhã há mais!"
                else "Ainda há pouco registaste páginas. Lê mais um bocado e volta.", false)
                return@button
            }
            val about = listOf(b.title, b.author, b.about).joinToString(". ")
            Reading.problem(text, pg, about, store.summaries(b))?.let { say(result, it, false); return@button }
            send.isEnabled = false
            say(result, "A verificar…", true)
            scope.launch {
                val ai = withContext(Dispatchers.IO) {
                    runCatching { Books.aiCheck(this@ReadingActivity, store, b, b.page, toPage, text) }.getOrNull()
                }
                send.isEnabled = true
                if (ai != null && !ai.first) { say(result, ai.second, false); return@launch }
                store.add(b, b.page, toPage, allowed, text)
                store.save(b.copy(page = toPage))
                val pts = Reading.points(allowed)
                Prefs(this@ReadingActivity).addPoints(pts)
                Gamify.checkMedals(this@ReadingActivity)
                toast("📖 +$pts pontos" + (if (allowed < pg) " ($allowed páginas contam hoje)" else "") +
                    (ai?.second?.let { "\n$it" } ?: ""))
                finish()
            }
        }
        addView(send, LinearLayout.LayoutParams(-1, Ui.dp(context, 56)))
        addView(result, LinearLayout.LayoutParams(-1, -2))

        val last = store.entries(b).takeLast(4).reversed()
        if (last.isNotEmpty()) addView(Ui.card(context).apply {
            addView(Ui.text(context, "Os teus últimos resumos", 15f, Ui.MUTED))
            for (r in last) addView(Ui.text(context, "p. ${r.optInt("de")}–${r.optInt("ate")}: " +
                r.optString("r").take(120) + if (r.optString("r").length > 120) "…" else "", 14f))
        }, LinearLayout.LayoutParams(-1, -2))

        // Verificação com IA: a chave do Gemini (a mesma do assistente).
        addView(Ui.card(context).apply {
            val on = Gemini.ready(context)
            addView(Ui.text(context, if (on) "Verificação com IA: ligada ✓" else "Verificação com IA: desligada", 16f, bold = true))
            addView(Ui.text(context, if (on) "Primeiro o telemóvel vê se o resumo é a sério. Depois o Gemini, com o livro, a " +
                "edição e as páginas, vê se bate com essa parte do livro (e com os teus resumos anteriores)."
                else "O telemóvel já verifica o resumo sozinho. Para o Gemini também confirmar, põe a chave em " +
                    "Definições › Assistente.", 13f, Ui.MUTED))
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun say(v: TextView, s: String, ok: Boolean) {
        v.text = s
        v.setTextColor(if (ok) Ui.MUTED else Ui.ACCENT)
        v.gravity = Gravity.START
    }
}
