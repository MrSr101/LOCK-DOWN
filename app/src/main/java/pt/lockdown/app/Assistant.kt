package pt.lockdown.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import android.text.InputType
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Assistente dentro da app (Gemini, com a chave do David): responde a dúvidas sobre o LOCK Down e marca
 * missões, despertadores, tarefas, a frase para amanhã e recompensas. Não dá pontos, não desbloqueia apps
 * e não pausa nada: essas portas não existem aqui.
 */
object Assistant {
    private const val GUIDE = """
O LOCK Down é uma app Android para ajudar o David (tem PHDA) a acordar, a fazer as tarefas e a usar menos as redes sociais.
Separadores: Despertar (Despertadores | Desafios | Final do dia), Bloquear, Missões, Treino (Pontos | Loja | Progresso), Definições.
- Pontos: 1 kcal de treino = 1 ponto; 10 pontos = 1 minuto nas apps bloqueadas. Fontes: Health Connect/Fitbit, treino caseiro,
  ginásio (5 pts/min, 20 min a 3 h, máx. 300), missões (+50 cada, às vezes a dobrar, passos +20, a tempo +30, todas do dia +1000),
  modo foco (3 pts/min, só se acabar), leitura (20 pts/página com resumo verificado, máx. 100 páginas/dia), primeiro passo
  (até 30 min depois do alarme: sair de casa +100, Duolingo +50), apps ligadas (ex.: Rota Curva, mota 300 pts/h).
  Perde 10 pontos por cada minuto a mais a desligar o alarme (depois de 3 min de folga).
- Bloqueio: as apps escolhidas estão fechadas o dia todo; das 11:00 às 22:00 abrem enquanto houver minutos (e o Duolingo do dia
  feito); das 22:00 às 11:00 sempre fechadas. Tirar uma app da lista só conta 24 h depois. Pausa consciente de 10 s.
  Com a hora do telemóvel em manual, as apps ficam fechadas.
- Alarme: agachamentos (acelerómetro) + desafios (contas, memória, frase, números por ordem) + foto opcional de um objeto.
  Só o botão "Silenciar" (muda de sítio) cala o alarme; volta a tocar após 10 s sem mexer. Luz ao acordar 10 min antes.
  Frase para amanhã no Despertar. Confirmação de acordado X min depois.
- Missões: cada missão tem horas e dias, passos pequenos e o botão ▶ "Estou a fazer" (tempo à escolha, círculo a encolher,
  lembretes em voz alta de 5 em 5 min). Avisos antes, à hora, depois de 30 em 30 min e de 5 em 5 min.
- Final do dia: hora de deitar, pôr o telemóvel a carregar longe da cama, "Não incomodar", resumo semanal ao domingo.
- Loja: trocar pontos por recompensas dele ou por tempo numa app. Progresso: nível, medalhas, como acorda, gráfico.
- Emergência: a pessoa de confiança tem um código no autenticador dela; com o código, tudo pausa 1 hora.
- Definições: Permissões, Emergência, Treino (exercícios, Duolingo, profundidade dos agachamentos), Missões (avisos),
  Atualizações (a app atualiza-se sozinha do GitHub), Ligações, Limpeza (apps que não usa), Assistente (chave Gemini).
"""

    private fun rules() = """
És o assistente do LOCK Down. Falas português de Portugal, tratas o David por tu, com frases curtas e simples
(ele tem PHDA): no máximo 4 frases ou uma lista curta, um passo de cada vez. Sê motivador sem exagerar.
Usa as funções para marcar coisas quando ele pedir (missões, despertadores, tarefas com tempo, frase para amanhã,
recompensas) e "ver_estado" para saber pontos, minutos, missões e alarmes. Se faltar um dado importante (ex.: a hora),
pergunta só isso. Depois de marcar, diz em poucas palavras o que ficou feito.
NUNCA dás pontos ou minutos, não desbloqueias apps, não tiras apps do bloqueio, não pausas o alarme nem o bloqueio e
não mudas as regras: se ele pedir, explica com simpatia que isso não existe de propósito e sugere como ganhar pontos.
Não inventes funções que a app não tem; se não souberes, diz.
Hoje é ${LocalDate.now().dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale("pt", "PT"))},
${LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"))}. Dias da semana nas funções: 1 = segunda … 7 = domingo.
Guia da app:
$GUIDE
"""

    private fun fn(name: String, desc: String, props: JSONObject = JSONObject(), required: List<String> = emptyList()) =
        JSONObject().put("name", name).put("description", desc).apply {
            // sem parâmetros: o Gemini não aceita um objeto vazio
            if (props.length() > 0) put("parameters", JSONObject().put("type", "object").put("properties", props)
                .apply { if (required.isNotEmpty()) put("required", JSONArray(required)) })
        }

    private fun str(desc: String) = JSONObject().put("type", "string").put("description", desc)
    private fun int(desc: String) = JSONObject().put("type", "integer").put("description", desc)
    private fun arr(desc: String, item: String) = JSONObject().put("type", "array").put("description", desc)
        .put("items", JSONObject().put("type", item))

    private val TOOLS = JSONArray().put(JSONObject().put("functionDeclarations", JSONArray()
        .put(fn("ver_estado", "Pontos, minutos de apps, missões de hoje, próximo alarme, Duolingo, livro e regras do bloqueio agora."))
        .put(fn("guardar_missao", "Cria uma missão, ou muda uma que já existe com o mesmo nome.", JSONObject()
            .put("nome", str("O que é preciso fazer"))
            .put("horas", arr("Horas no formato HH:MM", "string"))
            .put("dias", arr("Dias da semana (1 = segunda … 7 = domingo). Vazio = só hoje.", "integer"))
            .put("passos", arr("Passos pequenos, por ordem (opcional)", "string")), listOf("nome", "horas")))
        .put(fn("criar_despertador", "Cria um despertador novo.", JSONObject()
            .put("hora", str("HH:MM"))
            .put("dias", arr("Dias da semana (1 = segunda … 7 = domingo)", "integer"))
            .put("nome", str("Nome opcional")), listOf("hora", "dias")))
        .put(fn("comecar_tarefa", "Começa já o temporizador \"Estou a fazer\" de uma tarefa (círculo a encolher e lembretes em voz alta).",
            JSONObject().put("nome", str("A tarefa")).put("minutos", int("Tempo para acabar (1 a 180)")), listOf("nome", "minutos")))
        .put(fn("frase_para_amanha", "Guarda a frase que aparece quando o alarme tocar amanhã.",
            JSONObject().put("texto", str("A frase")), listOf("texto")))
        .put(fn("adicionar_recompensa", "Junta uma recompensa à loja (coisa dele, ex.: ver um filme).", JSONObject()
            .put("nome", str("Recompensa, pode começar com um emoji")).put("custo", int("Pontos (100 a 20000)")),
            listOf("nome", "custo")))
        .put(fn("abrir", "Abre um ecrã da app para ele ver ou mexer.", JSONObject()
            .put("ecra", JSONObject().put("type", "string").put("enum", JSONArray(listOf("despertar", "desafios", "final_do_dia",
                "bloquear", "missoes", "pontos", "loja", "progresso", "leitura", "definicoes")))), listOf("ecra")))
    ))

    private fun hm(s: String): Int? {
        val m = Regex("(\\d{1,2})[:h.](\\d{2})?").find(s.trim()) ?: return null
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].ifEmpty { "0" }.toInt()
        return if (h in 0..23 && min in 0..59) h * 60 + min else null
    }

    private fun ints(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optInt(it, -1).takeIf { d -> d in 1..7 } }.toSet()
    private fun strs(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optString(it).trim().ifEmpty { null } }

    /** Executa uma função pedida pelo Gemini. Corre na linha principal (mexe em ecrãs e alarmes). */
    fun run(act: Activity, name: String, args: JSONObject): JSONObject {
        val p = Prefs(act)
        val out = JSONObject()
        try {
            when (name) {
                "ver_estado" -> {
                    val today = LocalDate.now()
                    val next = Scheduler.nextOverall(act)?.second
                    out.put("pontos_para_gastar", p.pointsBalance).put("minutos_de_apps", p.bankMs / 60_000L)
                        .put("pontos_hoje", p.pointsToday).put("nivel", Levels.of(p.totalPoints).level)
                        .put("proximo_alarme", next?.format(DateTimeFormatter.ofPattern("dd/MM HH:mm")) ?: "nenhum")
                        .put("duolingo", if (p.duolingoOn) "${Duolingo.minutesToday(act)} de ${p.duolingoMinutes} min hoje" else "desligado")
                        .put("livro", BookStore(act).book?.let { "${it.title} (página ${it.page})" } ?: "nenhum")
                        .put("hora_manual", !Gamify.autoClock(act))
                        .put("missoes_hoje", JSONArray(p.occurrencesOn(today).map { o ->
                            JSONObject().put("nome", o.mission.name).put("hora", o.time).put("feita", p.isDone(o, today))
                                .put("passos", JSONArray(o.mission.steps))
                        }))
                        .put("despertadores", JSONArray(p.alarms.map { a ->
                            "%02d:%02d %s%s".format(a.hour, a.minute, a.days.sorted().joinToString(","), if (a.enabled) "" else " (desligado)")
                        }))
                }
                "guardar_missao" -> {
                    val n = args.optString("nome").trim()
                    val times = strs(args.optJSONArray("horas")).mapNotNull { hm(it) }.distinct()
                    if (n.isEmpty() || times.isEmpty()) return out.put("erro", "falta o nome ou a hora")
                    val days = ints(args.optJSONArray("dias"))
                    val existing = p.missions.firstOrNull { it.name.equals(n, ignoreCase = true) }
                    val steps = strs(args.optJSONArray("passos")).take(12).ifEmpty { existing?.steps ?: emptyList() }
                    val once = if (days.isEmpty()) LocalDate.now().toString() else ""
                    p.saveMission(Mission(existing?.id ?: p.newMissionId(), n, times.map { MTime(days, it) }, once, steps))
                    Reminders.scheduleNext(act)
                    out.put("ok", true).put("mudada", existing != null)
                }
                "criar_despertador" -> {
                    val t = hm(args.optString("hora")) ?: return out.put("erro", "hora inválida")
                    val days = ints(args.optJSONArray("dias")).ifEmpty { (1..7).toSet() }
                    p.saveAlarm(AlarmDef(p.newAlarmId(), t / 60, t % 60, days, true, args.optString("nome").take(40)))
                    Scheduler.scheduleAlarm(act)
                    out.put("ok", true)
                }
                "comecar_tarefa" -> {
                    val n = args.optString("nome").trim().ifEmpty { return out.put("erro", "falta a tarefa") }
                    val min = args.optInt("minutos", 15).coerceIn(1, 180)
                    val occ = p.occurrencesOn(LocalDate.now()).firstOrNull { it.mission.name.equals(n, ignoreCase = true) && !p.isDone(it) }
                    DoService.start(act, occ?.mission?.name ?: n, occ?.key.orEmpty(), LocalDate.now(), min, p.doVoice)
                    act.startActivity(DoActivity.intent(act, n))
                    out.put("ok", true).put("missao", occ != null)
                }
                "frase_para_amanha" -> {
                    p.tomorrowNote = args.optString("texto").trim()
                    out.put("ok", true)
                }
                "adicionar_recompensa" -> {
                    val n = args.optString("nome").trim().ifEmpty { return out.put("erro", "falta o nome") }
                    val c = args.optInt("custo", 0).coerceIn(100, 20_000)
                    p.saveReward(Reward(p.newRewardId(), n, c))
                    out.put("ok", true).put("custo", c)
                }
                "abrir" -> {
                    val (tab, section) = when (args.optString("ecra")) {
                        "despertar" -> MainActivity.TAB_DESPERTAR to 0
                        "desafios" -> MainActivity.TAB_DESPERTAR to 1
                        "final_do_dia" -> MainActivity.TAB_DESPERTAR to 2
                        "bloquear" -> MainActivity.TAB_BLOQUEAR to -1
                        "missoes" -> MainActivity.TAB_MISSOES to -1
                        "loja" -> MainActivity.TAB_TREINO to 1
                        "progresso" -> MainActivity.TAB_TREINO to 2
                        "definicoes" -> MainActivity.TAB_DEFINICOES to -1
                        "leitura" -> { act.startActivity(Intent(act, ReadingActivity::class.java)); return out.put("ok", true) }
                        else -> MainActivity.TAB_TREINO to 0
                    }
                    act.startActivity(Intent(act, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, tab)
                        .putExtra(MainActivity.EXTRA_SECTION, section).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                    out.put("ok", true)
                }
                else -> out.put("erro", "função desconhecida")
            }
        } catch (e: Exception) {
            out.put("erro", e.message ?: "falhou")
        }
        return out
    }

    /**
     * Uma volta de conversa: manda a conversa, executa as funções que o Gemini pedir (na linha principal) e
     * devolve o texto final. [history] fica com as mensagens novas.
     */
    suspend fun ask(act: Activity, history: JSONArray): String {
        repeat(5) {
            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", rules()))))
                .put("contents", history)
                .put("tools", TOOLS)
                .put("generationConfig", JSONObject().put("temperature", 0.4))
            val reply = withContext(Dispatchers.IO) { Gemini.call(act, body) }
            val content = reply.content ?: return reply.error ?: "Algo falhou."
            if (!content.has("role")) content.put("role", "model")
            history.put(content)
            val parts = content.optJSONArray("parts") ?: JSONArray()
            val calls = (0 until parts.length()).mapNotNull { parts.optJSONObject(it)?.optJSONObject("functionCall") }
            if (calls.isEmpty()) return Gemini.text(content).ifBlank { "…" }
            val responses = JSONArray()
            for (c in calls) {
                val name = c.optString("name")
                val result = run(act, name, c.optJSONObject("args") ?: JSONObject())
                responses.put(JSONObject().put("functionResponse", JSONObject().put("name", name)
                    .put("response", JSONObject().put("resultado", result))))
            }
            history.put(JSONObject().put("role", "user").put("parts", responses))
        }
        return "Não consegui acabar. Tenta pedir de outra maneira."
    }
}

/** Ecrã do assistente: conversa por escrito (ou por voz). */
class AssistantActivity : Activity() {
    private val scope = MainScope()
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: TextInputEditText
    private val history = JSONArray()
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        show()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun show() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG) }
        Ui.applyInsets(root, Ui.dp(this, 12))
        root.addView(Ui.text(this, "💬 Assistente", 24f, bold = true).apply {
            setPadding(Ui.dp(context, 8), 0, 0, Ui.dp(context, 8))
        })
        list = Ui.column(this, 10).apply { setPadding(Ui.dp(context, 4), 0, Ui.dp(context, 4), Ui.dp(context, 8)) }
        scroll = ScrollView(this).apply { addView(list); isFillViewport = true }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        if (!Gemini.ready(this)) { setupKey(); return }
        bubble("Olá! Posso marcar missões, despertadores e tarefas com tempo, ou explicar como a app funciona. O que precisas?", false)
        list.addView(ChipGroup(this).apply {
            for (s in listOf("Como ganho mais pontos?", "Põe um despertador às 7:30 nos dias úteis",
                "Cria a missão estudar às 18:00", "Vou arrumar o quarto em 20 minutos")) addView(Chip(context).apply {
                text = s; setOnClickListener { send(s) }
            })
        })
        val row = Ui.row(this, 8)
        val til = TextInputLayout(this).apply { hint = "Escreve aqui…" }
        input = TextInputEditText(til.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 4
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
        til.addView(input)
        row.addView(til, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(icon("🎤") { listen() })
        row.addView(icon("➤") { input.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { send(it) } })
        root.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    private fun icon(s: String, onClick: () -> Unit) = Ui.text(this, s, 24f, Ui.ACCENT).apply {
        gravity = Gravity.CENTER
        val p = Ui.dp(context, 10); setPadding(p, p, p, p)
        setOnClickListener { onClick() }
    }

    /** Sem chave: explica como a arranjar (2 minutos) e onde a colar. */
    private fun setupKey() {
        list.addView(Ui.card(this).apply {
            addView(Ui.text(context, "Falta a chave do Gemini", 18f, bold = true))
            addView(Ui.text(context, "O assistente (e a verificação dos resumos) usa o Gemini da Google. A chave é grátis:\n\n" +
                "1. Abre o Google AI Studio (botão em baixo) e entra com a tua conta Google.\n" +
                "2. Carrega em \"Create API key\" e copia a chave.\n" +
                "3. Cola-a aqui e guarda.\n\nA chave fica só neste telemóvel. O que escreves aqui vai para a Google para ter resposta.",
                15f, Ui.MUTED))
            addView(Ui.button(context, "Abrir o Google AI Studio", primary = false) {
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Gemini.KEY_URL))) } catch (_: Exception) {}
            })
            val til = TextInputLayout(context).apply { hint = "Chave Gemini" }
            val k = TextInputEditText(til.context).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
            til.addView(k)
            addView(til, LinearLayout.LayoutParams(-1, -2))
            addView(Ui.button(context, "Guardar") {
                val key = k.text?.toString()?.trim().orEmpty()
                if (key.length < 20) { k.error = "Isto não parece uma chave."; return@button }
                Prefs(context).geminiKey = key
                Prefs(context).geminiModel = null
                show()
            })
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun bubble(text: String, mine: Boolean): TextView {
        val t = Ui.text(this, text, 16f, if (mine) 0xFFFFFFFF.toInt() else Ui.TEXT).apply {
            background = Ui.round(if (mine) Ui.ACCENT else Ui.CARD, Ui.dp(context, 18).toFloat())
            val p = Ui.dp(context, 12); setPadding(p + 2, p, p + 2, p)
            setTextIsSelectable(true)
        }
        list.addView(t, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = if (mine) Gravity.END else Gravity.START
            if (mine) marginStart = Ui.dp(this@AssistantActivity, 48) else marginEnd = Ui.dp(this@AssistantActivity, 48)
        })
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        return t
    }

    private fun send(text: String) {
        if (busy) return
        busy = true
        input.setText("")
        bubble(text, true)
        val wait = bubble("…", false)
        // Só as últimas mensagens vão para a Google (chega para a conversa e gasta menos).
        while (history.length() > 24) history.remove(0)
        while (history.length() > 0 && history.optJSONObject(0)?.optString("role") != "user") history.remove(0)
        history.put(Gemini.userText(text))
        scope.launch {
            val answer = try { Assistant.ask(this@AssistantActivity, history) } catch (_: Exception) { "Algo falhou. Tenta outra vez." }
            wait.text = answer
            busy = false
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    private fun listen() {
        try {
            startActivityForResult(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-PT"), REQ_VOICE)
        } catch (_: Exception) {
            android.widget.Toast.makeText(this, "Este telemóvel não tem ditado por voz.", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_VOICE || resultCode != RESULT_OK) return
        data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { send(it) }
    }

    companion object {
        private const val REQ_VOICE = 1
    }
}
