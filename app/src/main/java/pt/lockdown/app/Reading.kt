package pt.lockdown.app

/**
 * Leitura: dizes até que página leste e resumes essa parte. O resumo só é aceite se parecer um resumo
 * a sério (português, tamanho certo, sem repetições, sem copiar a sinopse) e se falar do mesmo livro
 * (personagens e assuntos da sinopse ou dos teus resumos anteriores). Sem Android, para os testes.
 */
object Reading {
    const val POINTS_PER_PAGE = 20
    const val MAX_PAGES_DAY = 100
    /** Ninguém lê mais de 2 páginas por minuto a sério (conta desde o último registo). */
    const val MAX_PAGES_PER_MIN = 2.0

    /** Palavras mínimas do resumo para [pages] páginas. */
    fun minWords(pages: Int) = (20 + 3 * pages).coerceAtMost(100)

    fun points(pages: Int) = pages * POINTS_PER_PAGE

    /** Palavras pequenas que existem em qualquer texto em português (e quase nunca em texto ao calhas). */
    private val STOP = setOf(
        "a", "o", "as", "os", "um", "uma", "uns", "umas", "de", "do", "da", "dos", "das", "em", "no", "na", "nos", "nas",
        "por", "pelo", "pela", "pelos", "pelas", "para", "pra", "com", "sem", "sobre", "entre", "até", "ao", "aos", "à", "às",
        "e", "ou", "mas", "que", "se", "como", "quando", "porque", "porquê", "onde", "quem", "qual", "quais", "também",
        "já", "ainda", "não", "nem", "muito", "muita", "mais", "menos", "só", "depois", "antes", "então", "assim",
        "é", "são", "foi", "foram", "era", "eram", "está", "estão", "estava", "estavam", "ser", "estar", "ter", "tem",
        "têm", "tinha", "tinham", "há", "havia", "vai", "vão", "fica", "ficou", "faz", "fez", "diz", "disse",
        "ele", "ela", "eles", "elas", "eu", "nós", "lhe", "lhes", "se", "seu", "sua", "seus", "suas", "dele", "dela",
        "deles", "delas", "este", "esta", "estes", "estas", "esse", "essa", "esses", "essas", "isto", "isso", "aquilo",
        "aquele", "aquela", "num", "numa", "outro", "outra", "todo", "toda", "todos", "todas", "cada", "mesmo", "mesma",
        "me", "te", "nos", "meu", "minha", "teu", "tua",
    ) + setOf( // as outras línguas da app (resumos noutra língua também contam)
        "the", "of", "and", "to", "in", "is", "was", "he", "she", "it", "they", "his", "her", "that", "with", "for",
        "on", "at", "by", "from", "but", "not", "had", "has", "have", "were", "are", "be", "this", "an", "him", "them",
        "el", "la", "los", "las", "un", "una", "del", "al", "y", "en", "con", "por", "que", "es", "su", "sus", "lo", "pero",
        "le", "les", "des", "du", "et", "est", "il", "elle", "ils", "dans", "pour", "pas", "qui", "sur", "avec", "au", "aux",
        "der", "die", "das", "und", "ist", "ein", "eine", "nicht", "mit", "sich", "auf", "den", "dem", "zu", "von", "er", "sie", "es",
        "и", "в", "не", "на", "что", "он", "она", "они", "с", "как", "по", "но", "его", "её", "к", "из", "за", "то", "это", "был", "была",
    )

    private val VOWELS = "aeiouyáàâãéèêëíìîïóòôõöúùûüœæаеёиоуыэюя"

    fun words(text: String): List<String> =
        text.lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }

    /** Palavra que não parece português (sem vogais, 5 consoantes seguidas, letra repetida 3 vezes, enorme). */
    fun looksWrong(w: String): Boolean {
        if (w.length > 20) return true
        if (w.length >= 3 && w.none { it in VOWELS }) return true
        var run = 0
        for (c in w) {
            run = if (c !in VOWELS) run + 1 else 0
            if (run >= 5) return true
        }
        return Regex("(\\p{L})\\1\\1").containsMatchIn(w)
    }

    /** Raiz simples (5 letras) de uma palavra de conteúdo, para comparar textos. */
    private fun stems(text: String): Set<String> =
        words(text).filter { it.length >= 4 && it !in STOP }.map { it.take(5) }.toSet()

    /** Nomes próprios (palavras com maiúscula que não começam a frase). */
    fun names(text: String): Set<String> {
        val out = mutableSetOf<String>()
        val tokens = text.split(Regex("\\s+"))
        var sentenceStart = true
        for (t in tokens) {
            val w = t.trim { !it.isLetter() }
            if (w.length >= 3 && w[0].isUpperCase() && !sentenceStart && w.lowercase() !in STOP) out += w.lowercase()
            sentenceStart = t.endsWith('.') || t.endsWith('!') || t.endsWith('?') || t.endsWith(':')
        }
        return out
    }

    private fun shingles(text: String, n: Int = 5): Set<String> {
        val w = words(text)
        return if (w.size < n) emptySet() else (0..w.size - n).map { w.subList(it, it + n).joinToString(" ") }.toSet()
    }

    /** Parte do resumo que é igual a [other] (0 a 1), em grupos de 5 palavras. */
    fun copied(summary: String, other: String): Double {
        val a = shingles(summary)
        if (a.isEmpty()) return 0.0
        val b = shingles(other)
        return a.count { it in b }.toDouble() / a.size
    }

    /**
     * Vê se o resumo é aceitável. Devolve null se estiver bom, ou a razão (para mostrar) se não estiver.
     * [about]: título, autor e sinopse do livro. [previous]: os teus resumos anteriores deste livro.
     */
    fun problem(summary: String, pages: Int, about: String, previous: List<String>): String? {
        val w = words(summary)
        val need = minWords(pages)
        if (w.size < need) return "Escreve um bocadinho mais: ${w.size} de $need palavras para $pages páginas."
        val stop = w.count { it in STOP }.toDouble() / w.size
        if (stop < 0.22) return "Isto não parece um resumo em frases. Conta o que aconteceu, com frases normais."
        val wrong = w.count { looksWrong(it) }.toDouble() / w.size
        if (wrong > 0.08) return "Há muitas palavras que não existem. Escreve o resumo a sério."
        if (w.size >= 30 && w.toSet().size.toDouble() / w.size < 0.4) return "Tem demasiadas repetições."
        val sentences = summary.split(Regex("[.!?\\n]+")).map { it.trim().lowercase() }.filter { it.length > 15 }
        if (sentences.size != sentences.toSet().size) return "Tem frases repetidas."
        if (about.isNotBlank() && copied(summary, about) > 0.35) return "Parece copiado da sinopse. Usa as tuas palavras."
        for (p in previous) if (copied(summary, p) > 0.35) return "É muito parecido com um resumo que já escreveste."
        // Tem de falar do mesmo livro: pelo menos um nome ou assunto em comum.
        val known = about + " " + previous.joinToString(" ")
        val aboutWords = words(about).size
        if (previous.isNotEmpty() || aboutWords >= 40) {
            val shared = (stems(summary) intersect stems(known)).size + (names(summary) intersect names(known)).size
            if (shared == 0) return "Não encontro nada deste livro no resumo. Fala das personagens, dos sítios ou do assunto."
        }
        return null
    }

    /** Quantas páginas contam agora: até 100 por dia e no máximo 2 por minuto desde o último registo. */
    fun allowedPages(pages: Int, pagesToday: Int, minutesSinceLast: Long?): Int {
        var ok = pages.coerceAtMost((MAX_PAGES_DAY - pagesToday).coerceAtLeast(0))
        if (minutesSinceLast != null) ok = ok.coerceAtMost((minutesSinceLast * MAX_PAGES_PER_MIN).toInt())
        return ok.coerceAtLeast(0)
    }
}
