package pt.lockdown.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.CharacterStyle
import android.text.style.ParagraphStyle
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.io.File
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Idiomas da app. O texto original é português; para inglês, espanhol, francês, alemão
 * e russo a app traduz no próprio telemóvel (ML Kit, sem internet depois de transferir
 * o idioma, ~30 MB). As traduções ficam guardadas, por isso cada frase só é traduzida
 * uma vez. Os textos no ecrã são trocados quando aparecem; o que tem de ficar igual
 * (frases para copiar, conversa com o assistente) é marcado com [keep].
 */
object Lang {
    data class Option(val code: String, val name: String)

    val OPTIONS = listOf(
        Option("pt", "Português"), Option("en", "English"), Option("es", "Español"),
        Option("fr", "Français"), Option("de", "Deutsch"), Option("ru", "Русский"),
    )

    enum class Status { OFF, DOWNLOADING, READY, ERROR }

    @Volatile var code = "pt"; private set
    @Volatile var status = Status.OFF; private set

    private var app: Context? = null
    private var translator: Translator? = null
    private val cache = ConcurrentHashMap<String, String>()
    private val failed = ConcurrentHashMap.newKeySet<String>()
    private val lock = Any()
    private val queued = HashSet<String>()
    private val queue = ArrayDeque<String>()
    private var inFlight = 0
    private val main = Handler(Looper.getMainLooper())
    private val roots = WeakHashMap<View, Boolean>()
    private val listeners = mutableListOf<() -> Unit>()

    /** Palavras curtas mais vistas, traduzidas à mão (a tradução automática erra palavras soltas). */
    private val GLOSS: Map<String, Map<String, String>> = run {
        val rows = listOf(
            "Despertar" to "Wake up|Despertar|Réveil|Wecken|Подъём",
            "Bloquear" to "Block|Bloquear|Bloquer|Sperren|Блокировка",
            "Missões" to "Missions|Misiones|Missions|Missionen|Миссии",
            "Treino" to "Workout|Entreno|Entraînement|Training|Тренировка",
            "Definições" to "Settings|Ajustes|Réglages|Einstellungen|Настройки",
            "‹ Definições" to "‹ Settings|‹ Ajustes|‹ Réglages|‹ Einstellungen|‹ Настройки",
            "Despertadores" to "Alarms|Alarmas|Alarmes|Wecker|Будильники",
            "Desafios" to "Challenges|Desafíos|Défis|Aufgaben|Задания",
            "Final do dia" to "End of day|Fin del día|Fin de journée|Tagesende|Конец дня",
            "Feito" to "Done|Hecho|Fait|Erledigt|Готово",
            "Guardar" to "Save|Guardar|Enregistrer|Speichern|Сохранить",
            "Cancelar" to "Cancel|Cancelar|Annuler|Abbrechen|Отмена",
            "Fechar" to "Close|Cerrar|Fermer|Schließen|Закрыть",
            "Apagar" to "Delete|Borrar|Supprimer|Löschen|Удалить",
            "Voltar" to "Back|Volver|Retour|Zurück|Назад",
            "Sim" to "Yes|Sí|Oui|Ja|Да",
            "Não" to "No|No|Non|Nein|Нет",
            "Mudar" to "Change|Cambiar|Modifier|Ändern|Изменить",
            "Adicionar" to "Add|Añadir|Ajouter|Hinzufügen|Добавить",
            "Editar" to "Edit|Editar|Modifier|Bearbeiten|Изменить",
            "Estou a fazer" to "I'm on it|Lo estoy haciendo|Je m'y mets|Ich mache es|Делаю",
            "Já fiz" to "Done it|Ya lo hice|C'est fait|Schon erledigt|Уже сделал",
            "Silenciar" to "Silence|Silenciar|Couper le son|Stumm|Выключить звук",
            "Parar" to "Stop|Parar|Arrêter|Stopp|Стоп",
            "Loja" to "Shop|Tienda|Boutique|Shop|Магазин",
            "Níveis" to "Levels|Niveles|Niveaux|Level|Уровни",
            "Medalhas" to "Medals|Medallas|Médailles|Medaillen|Медали",
            "pontos" to "points|puntos|points|Punkte|очков",
            "Pontos" to "Points|Puntos|Points|Punkte|Очки",
            "Água" to "Water|Agua|Eau|Wasser|Вода",
            "Leitura" to "Reading|Lectura|Lecture|Lesen|Чтение",
            "Ginásio" to "Gym|Gimnasio|Salle de sport|Fitnessstudio|Спортзал",
            "Emergência" to "Emergency|Emergencia|Urgence|Notfall|Экстренный режим",
            "Permissões" to "Permissions|Permisos|Autorisations|Berechtigungen|Разрешения",
            "Atualizações" to "Updates|Actualizaciones|Mises à jour|Updates|Обновления",
            "Assistente" to "Assistant|Asistente|Assistant|Assistent|Ассистент",
            "Memória" to "Memory|Memoria|Mémoire|Gedächtnis|Память",
            "Bebi" to "I drank|Bebí|J'ai bu|Getrunken|Выпил",
            "Comprar" to "Buy|Comprar|Acheter|Kaufen|Купить",
            "Idioma" to "Language|Idioma|Langue|Sprache|Язык",
            "Hoje" to "Today|Hoy|Aujourd'hui|Heute|Сегодня",
            "HOJE" to "TODAY|HOY|AUJOURD'HUI|HEUTE|СЕГОДНЯ",
            "Amanhã" to "Tomorrow|Mañana|Demain|Morgen|Завтра",
            "Modo foco" to "Focus mode|Modo concentración|Mode concentration|Fokusmodus|Режим фокуса",
            "Férias" to "Vacation|Vacaciones|Vacances|Urlaub|Отпуск",
            "Ligações" to "Connections|Conexiones|Connexions|Verbindungen|Подключения",
            "Desligar" to "Turn off|Apagar|Désactiver|Ausschalten|Выключить",
            "Ligar" to "Turn on|Activar|Activer|Einschalten|Включить",
            "Ligado" to "On|Activado|Activé|An|Вкл.",
            "Desligado" to "Off|Desactivado|Désactivé|Aus|Выкл.",
            "Começar" to "Start|Empezar|Commencer|Starten|Начать",
            "Continuar" to "Continue|Continuar|Continuer|Weiter|Продолжить",
            "Seguinte" to "Next|Siguiente|Suivant|Weiter|Далее",
            "Ok" to "OK|OK|OK|OK|ОК",
            "Tarefas" to "Tasks|Tareas|Tâches|Aufgaben|Задачи",
            "Recompensas" to "Rewards|Recompensas|Récompenses|Belohnungen|Награды",
            "Progresso" to "Progress|Progreso|Progrès|Fortschritt|Прогресс",
            "Proteção" to "Protection|Protección|Protection|Schutz|Защита",
            "Limpeza" to "Cleanup|Limpieza|Nettoyage|Aufräumen|Очистка",
            "coisa a corrigir" to "thing to fix|cosa por corregir|chose à corriger|Sache zu beheben|проблема",
            "coisas a corrigir" to "things to fix|cosas por corregir|choses à corriger|Dinge zu beheben|проблемы",
            "por ativar" to "to turn on|por activar|à activer|zu aktivieren|не включено",
            // Loja: "Trocar" saía "To switch" (David, 18 dez: "use trade, is better to read").
            "Trocar" to "Trade|Canjear|Échanger|Eintauschen|Обменять",
            "Histórico de trocas" to "Trade history|Historial de canjes|Historique des échanges|Tauschverlauf|История обменов",
            "troca" to "trade|canje|échange|Tausch|обмен",
            "trocas" to "trades|canjes|échanges|Tausche|обмена",
            // Traduções automáticas que saíam mal no teste (18 dez).
            "Sem pessoa de confiança" to "No trusted person|Sin persona de confianza|Aucune personne de confiance|Keine Vertrauensperson|Нет доверенного лица",
            "Pausa obrigatória" to "Mandatory break|Pausa obligatoria|Pause obligatoire|Pflichtpause|Обязательный перерыв",
            "Tarefas com prazo" to "Tasks with a deadline|Tareas con plazo|Tâches avec échéance|Aufgaben mit Frist|Задачи со сроком",
            "Treino caseiro" to "Home workout|Entrenamiento en casa|Entraînement à la maison|Heimtraining|Домашняя тренировка",
            "Treino caseiro, Duolingo e agachamentos" to "Home workout, Duolingo and squats|Entrenamiento en casa, Duolingo y sentadillas|Entraînement à la maison, Duolingo et squats|Heimtraining, Duolingo und Kniebeugen|Домашняя тренировка, Duolingo и приседания",
            "Pausa consciente (10 s" to "Mindful pause (10 s|Pausa consciente (10 s|Pause consciente (10 s|Bewusste Pause (10 s|Осознанная пауза (10 с",
            "Nova tarefa com prazo" to "New task|Nueva tarea|Nouvelle tâche|Neue Aufgabe|Новая задача",
            "Tarefa com prazo" to "Task with a deadline|Tarea con plazo|Tâche avec échéance|Aufgabe mit Frist|Задача со сроком",
            "Prazo" to "Deadline|Plazo|Échéance|Frist|Срок",
            "Idioma · Language" to "Language · Idioma|Idioma · Language|Langue · Language|Sprache · Language|Язык · Language",
        )
        val langs = listOf("en", "es", "fr", "de", "ru")
        langs.withIndex().associate { (i, l) -> l to rows.associate { (pt, all) -> pt to all.split('|')[i] } }
    }

    // ---------- Arranque e escolha ----------

    fun init(ctx: Context) {
        app = ctx.applicationContext
        val c = Prefs(ctx).language
        if (c != "pt" && OPTIONS.any { it.code == c }) start(c)
    }

    /** Muda a língua (no fio principal). Os ecrãs abertos devem ser refeitos a seguir. */
    fun set(ctx: Context, c: String) {
        app = ctx.applicationContext
        Prefs(ctx).language = c
        stop()
        if (c == "pt") { code = "pt"; status = Status.OFF; changed() } else start(c)
    }

    /** Tenta outra vez transferir o idioma (ex.: depois de ligar a internet). */
    fun retry() { if (status == Status.ERROR && code != "pt") start(code) }

    fun name(c: String = code) = OPTIONS.firstOrNull { it.code == c }?.name ?: "Português"

    /** Para datas e dias da semana. */
    fun locale(): Locale = if (code == "pt") Locale.forLanguageTag("pt-PT") else Locale.forLanguageTag(code)

    /** Língua para o ditado por voz e a leitura em voz alta. */
    fun speechTag(): String = when (code) {
        "en" -> "en-GB"; "es" -> "es-ES"; "fr" -> "fr-FR"; "de" -> "de-DE"; "ru" -> "ru-RU"; else -> "pt-PT"
    }

    /** Como dizer ao assistente (em português) em que língua responder. */
    fun forPrompt(): String = when (code) {
        "en" -> "inglês"; "es" -> "espanhol"; "fr" -> "francês"; "de" -> "alemão"; "ru" -> "russo"
        else -> "português de Portugal"
    }

    /** Avisa quando há traduções novas ou o estado muda (ex.: página do Idioma). */
    fun listen(f: () -> Unit) { if (f !in listeners) listeners += f }
    fun unlisten(f: () -> Unit) { listeners -= f }

    private fun start(c: String) {
        code = c
        status = Status.DOWNLOADING
        cache.clear(); failed.clear()
        synchronized(lock) { queued.clear(); queue.clear(); inFlight = 0 }
        load()
        val tr = Translation.getClient(TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.PORTUGUESE).setTargetLanguage(c).build())
        translator = tr
        changed()
        tr.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener {
                if (translator !== tr) return@addOnSuccessListener
                status = Status.READY
                prewarm()
                changed()
            }
            .addOnFailureListener {
                if (translator !== tr) return@addOnFailureListener
                status = Status.ERROR
                changed()
            }
    }

    private fun stop() {
        save()
        translator?.close()
        translator = null
        cache.clear(); failed.clear()
        synchronized(lock) { queued.clear(); queue.clear(); inFlight = 0 }
    }

    // ---------- Tradução ----------

    /** Texto na língua escolhida (ou o original, se ainda não houver tradução). */
    fun t(s: String): String = translate(s) ?: s

    fun t(s: CharSequence?): CharSequence? = when {
        s == null -> null
        s is Spanned && styled(s) -> translateSpanned(s) ?: s
        else -> t(s.toString())
    }

    /**
     * Texto com estilos (negrito, cor, o "?" de ajuda…): corta nas fronteiras dos estilos, traduz cada pedaço
     * e volta a pôr cada estilo à volta do pedaço traduzido. Null se algum pedaço ainda não está pronto.
     */
    fun translateSpanned(s: Spanned): CharSequence? {
        if (code == "pt") return s
        // Só estilos visíveis: os "vigias" internos do TextView (NoCopySpan, SpanWatcher) não se copiam.
        val spans = (s.getSpans(0, s.length, CharacterStyle::class.java).toList<Any>() +
            s.getSpans(0, s.length, ParagraphStyle::class.java)).filter { it !is android.text.NoCopySpan }.distinct()
        val cuts = sortedSetOf(0, s.length)
        for (sp in spans) { cuts += s.getSpanStart(sp).coerceIn(0, s.length); cuts += s.getSpanEnd(sp).coerceIn(0, s.length) }
        val at = cuts.toList()
        val pos = HashMap<Int, Int>()
        val out = SpannableStringBuilder()
        for (i in 0 until at.size - 1) {
            pos[at[i]] = out.length
            out.append(translate(s.subSequence(at[i], at[i + 1]).toString()) ?: return null)
        }
        pos[s.length] = out.length
        for (sp in spans) {
            val a = pos[s.getSpanStart(sp).coerceIn(0, s.length)] ?: continue
            val b = pos[s.getSpanEnd(sp).coerceIn(0, s.length)] ?: continue
            runCatching { out.setSpan(sp, a, b, s.getSpanFlags(sp)) }
        }
        return out
    }

    fun toast(ctx: Context, s: CharSequence, duration: Int): Toast = Toast.makeText(ctx, t(s) ?: s, duration)

    /** Tradução completa, ou null se alguma linha ainda não está pronta (fica pedida). */
    fun translate(s: String): String? {
        if (code == "pt" || s.isEmpty()) return s
        if ('\n' !in s) return line(s)
        val out = StringBuilder()
        var ok = true
        s.split('\n').forEachIndexed { i, l ->
            if (i > 0) out.append('\n')
            val r = line(l)
            if (r == null) ok = false else out.append(r)
        }
        return if (ok) out.toString() else null
    }

    /** "3 h 40 min", "25 min", "300 kcal": unidades ficam como estão (a tradução punha "3 H 40 min"). */
    private val UNITS = Regex("""^(h|min|s|kcal|km)( \d+ (h|min|s))*$""")

    /** Traduz o meio da linha; emojis, números e símbolos nas pontas ficam como estão. */
    private fun line(l: String): String? {
        var a = 0
        while (a < l.length && !l[a].isLetter()) a++
        if (a >= l.length) return l
        var b = l.length
        while (b > a && !l[b - 1].isLetter()) b--
        while (b < l.length && l[b] in ".?!") b++
        val core = l.substring(a, b)
        if (core.length < 2 || UNITS.matches(core) || core == "LOCK Down") return l
        val hit = brand(GLOSS[code]?.get(core) ?: cache[core] ?: run { request(core, true); return null })
        return if (a == 0 && b == l.length) hit else l.substring(0, a) + hit + l.substring(b)
    }

    /** O nome da app fica sempre "LOCK Down" (a tradução escrevia "Lockdown" ou "Локдаун"). */
    private val BRAND = Regex("(?i)lock\\s?down|локдаун")
    private fun brand(s: String) = s.replace(BRAND, "LOCK Down")

    private fun request(core: String, front: Boolean) {
        if (status != Status.READY) return
        synchronized(lock) {
            if (!queued.add(core)) {
                // Já estava na fila do pré-aquecimento (lá atrás): o que está no ecrã passa para a frente.
                if (front && queue.remove(core)) queue.addFirst(core)
                return
            }
            if (front) queue.addFirst(core) else queue.addLast(core)
        }
        main.post { pump() }
    }

    private fun pump() {
        val tr = translator ?: return
        while (true) {
            val core = synchronized(lock) {
                if (inFlight >= 4 || queue.isEmpty()) return
                inFlight++
                queue.removeFirst()
            }
            tr.translate(core.replace("LOCK Down", "LockDown")).addOnCompleteListener { task ->
                synchronized(lock) { inFlight = (inFlight - 1).coerceAtLeast(0) }
                if (translator !== tr) return@addOnCompleteListener
                val out = if (task.isSuccessful) task.result?.let { brand(it) }?.replace('\n', ' ') else null
                if (!out.isNullOrBlank()) cache[core] = out
                else { cache[core] = core; failed += core }
                dirty()
                pump()
            }
        }
    }

    /** Traduz de antemão os textos fixos da app (assets/lang_src.txt), atrás dos que estão no ecrã. */
    private fun prewarm() {
        val ctx = app ?: return
        Thread {
            val lines = try { ctx.assets.open("lang_src.txt").bufferedReader().readLines() } catch (_: Exception) { emptyList() }
            main.post {
                for (s in lines) for (l in s.split("\\n")) {
                    var a = 0
                    while (a < l.length && !l[a].isLetter()) a++
                    if (a >= l.length) continue
                    var b = l.length
                    while (b > a && !l[b - 1].isLetter()) b--
                    while (b < l.length && l[b] in ".?!") b++
                    val core = l.substring(a, b)
                    if (core.length >= 2 && GLOSS[code]?.containsKey(core) != true && !cache.containsKey(core)) request(core, false)
                }
            }
        }.start()
    }

    /** Quantos textos fixos já estão traduzidos (para a página do Idioma). */
    fun progress(): Pair<Int, Int> {
        val waiting = synchronized(lock) { queue.size + inFlight }
        return cache.size to cache.size + waiting
    }

    private val rewalk = Runnable { for (r in roots.keys.toList()) if (walk(r)) r.invalidate() }
    private val saver = Runnable { Thread { save() }.start() }
    private var lastNotify = 0L

    private fun dirty() {
        main.removeCallbacks(rewalk); main.postDelayed(rewalk, 120)
        // Grava no máximo de 3 em 3 s enquanto traduz (antes só gravava no fim e, se saísses a meio, perdia tudo).
        if (!main.hasCallbacks(saver)) main.postDelayed(saver, 3000)
        val now = System.currentTimeMillis()
        if (now - lastNotify > 1000) { lastNotify = now; changed() }
    }

    private fun changed() { main.post { for (f in listeners.toList()) try { f() } catch (_: Exception) {} } }

    // ---------- Guardar ----------

    private fun file(): File? = app?.let { File(File(it.filesDir, "idiomas").apply { mkdirs() }, "$code.txt") }

    private fun load() {
        val f = file() ?: return
        if (!f.exists()) return
        try {
            f.forEachLine { l ->
                val i = l.indexOf('\u0001')
                if (i > 0) cache[l.substring(0, i)] = l.substring(i + 1)
            }
        } catch (_: Exception) {}
    }

    @Synchronized private fun save() {
        if (code == "pt") return
        val f = file() ?: return
        try {
            val tmp = File(f.path + ".tmp")
            tmp.bufferedWriter().use { w ->
                for ((k, v) in cache) if (k !in failed) w.append(k).append('\u0001').append(v).append('\n')
            }
            tmp.renameTo(f)
        } catch (_: Exception) {}
    }

    // ---------- Ecrãs ----------

    /** Não traduzir esta vista nem o que está dentro dela. */
    fun <T : View> keep(v: T): T { v.setTag(R.id.lang_keep, true); return v }

    /** Traduz os textos desta janela sempre que mudam (antes de serem desenhados). */
    fun watch(root: View?) {
        if (root == null || root.getTag(R.id.lang_watch) == true) return
        root.setTag(R.id.lang_watch, true)
        roots[root] = true
        main.post { walk(root) }
        var cancels = 0
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (code == "pt") return true
                // Mudou texto: salta este desenho para o próximo já vir traduzido (máx. 3 seguidos).
                return if (walk(root) && cancels < 3) { cancels++; false } else { cancels = 0; true }
            }
        })
    }

    private fun styled(s: Spanned) =
        s.getSpans(0, s.length, CharacterStyle::class.java).isNotEmpty() ||
            s.getSpans(0, s.length, ParagraphStyle::class.java).isNotEmpty()

    private fun insideLayout(v: View): Boolean {
        var p = v.parent
        repeat(3) { if (p is TextInputLayout) return true; p = p?.parent }
        return false
    }

    private fun walk(v: View): Boolean {
        if (code == "pt" || v.getTag(R.id.lang_keep) == true || v.visibility == View.GONE) return false
        var changed = false
        if (v is ViewGroup) for (i in 0 until v.childCount) if (walk(v.getChildAt(i))) changed = true
        // Caixa de texto com rótulo (TextInputLayout): o rótulo é do layout. Antes punha a tradução também na
        // caixa e apareciam as duas línguas uma por cima da outra (David, 18 dez).
        if (v is TextInputLayout) {
            val h = v.hint
            if (!h.isNullOrEmpty()) {
                val s = h.toString()
                if (s != v.getTag(R.id.lang_hint)) translate(s)?.let {
                    v.setTag(R.id.lang_hint, it)
                    if (it != s) { v.hint = it; changed = true }
                }
            }
        }
        if (v is EditText && insideLayout(v)) {
            // o rótulo já foi traduzido no TextInputLayout
        } else if (v is EditText) {
            val h = v.hint
            if (!h.isNullOrEmpty()) {
                val s = h.toString()
                if (s != v.getTag(R.id.lang_hint)) translate(s)?.let {
                    v.setTag(R.id.lang_hint, it)
                    if (it != s) { v.hint = it; changed = true }
                }
            }
        } else if (v is TextView) {
            val cur = v.text
            if (!cur.isNullOrEmpty()) {
                val s = cur.toString()
                if (s != v.getTag(R.id.lang_out)) {
                    if (cur is Spanned && styled(cur)) translateSpanned(cur)?.let {
                        val plain = it.toString()
                        v.setTag(R.id.lang_out, plain)
                        if (plain != s) { v.text = it; changed = true }
                    } else translate(s)?.let {
                        v.setTag(R.id.lang_out, it)
                        if (it != s) { v.text = it; changed = true }
                    }
                }
            }
        }
        return changed
    }
}

/** Caixa de diálogo que se traduz sozinha (título, mensagem, botões e conteúdo). */
open class TDialog(ctx: Context) : MaterialAlertDialogBuilder(ctx) {
    override fun show(): androidx.appcompat.app.AlertDialog =
        super.show().also { d -> Lang.watch(d.window?.decorView) }

    // Para quem faz create() e show() à parte: vigia logo a seguir.
    override fun create(): androidx.appcompat.app.AlertDialog =
        super.create().also { d -> Handler(Looper.getMainLooper()).post { Lang.watch(d.window?.peekDecorView()) } }
}
