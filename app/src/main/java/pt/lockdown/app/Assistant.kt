package pt.lockdown.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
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
import java.util.Locale

/**
 * Assistente dentro da app (Gemini, com a chave do David): responde a dúvidas sobre o LOCK Down e marca
 * missões, despertadores, tarefas, a frase para amanhã e recompensas. Não dá pontos, não desbloqueia apps
 * e não pausa nada: essas portas não existem aqui.
 */
object Assistant {
    /** Um sítio da app: separador, sub-separador (-1 = nenhum) e secção a abrir; ou um ecrã à parte. */
    private class Place(val where: String, val tab: Int, val sub: Int = -1, val focus: String? = null, val screen: Class<*>? = null)

    /**
     * Onde fica cada coisa (pedido do David, 18 dez: "o AI tem de saber onde ficam as coisas e levar-me lá").
     * As chaves vão para a função "ir_para"; [Place.where] vai para o guia.
     */
    private val PLACES: Map<String, Place> = linkedMapOf(
        "despertadores" to Place("Despertar › Despertadores: lista dos despertadores, próximo alarme, as 3 de amanhã, frase para amanhã", MainActivity.TAB_DESPERTAR, 0),
        "casa_e_manha" to Place("Despertar › Despertadores › Definições matinais: luz ao acordar, perder pontos se demorar, primeiro passo e guardar a localização de casa (\"Estou em casa agora\")", MainActivity.TAB_DESPERTAR, 0, "manha"),
        "desafios_do_alarme" to Place("Despertar › Desafios: tipos de desafio, dificuldade, quantos, agachamentos primeiro, foto de um objeto (objetos autorizados), confirmar que continuo acordado", MainActivity.TAB_DESPERTAR, 1),
        "final_do_dia" to Place("Despertar › Final do dia: hora de deitar, lembrar de pôr a carregar, Não incomodar à noite, resumo da semana", MainActivity.TAB_DESPERTAR, 2),
        "bloquear" to Place("Bloquear: estado das apps, pausa consciente, temporizador discreto", MainActivity.TAB_BLOQUEAR),
        "modo_foco" to Place("Bloquear › Modo foco (no topo)", MainActivity.TAB_BLOQUEAR, -1, "foco"),
        "apps_bloqueadas" to Place("Bloquear › Apps bloqueadas: escolher que apps ficam fechadas", MainActivity.TAB_BLOQUEAR, -1, "apps"),
        "pausa_obrigatoria" to Place("Bloquear › Pausa obrigatória: máximo seguido nas apps e duração da pausa", MainActivity.TAB_BLOQUEAR, -1, "pausa"),
        "sites_no_navegador" to Place("Bloquear › Sites no navegador (Também no navegador)", MainActivity.TAB_BLOQUEAR, -1, "web"),
        "missoes" to Place("Missões: missões de hoje, água (+1 copo), dia mau, tarefas com prazo (urgentes com ⚠️), botão Nova missão", MainActivity.TAB_MISSOES),
        "todas_as_missoes" to Place("Missões › Todas as missões: editar ou apagar missões", MainActivity.TAB_MISSOES, -1, "todas"),
        "pontos" to Place("Treino › Pontos: tempo de apps, Duolingo, apps boas, leitura, treino caseiro, ginásio, sequências", MainActivity.TAB_TREINO, 0),
        "loja" to Place("Treino › Loja: recompensas (2 colunas), tempo comprado, ideias, botão Nova recompensa", MainActivity.TAB_TREINO, 1),
        "historico_da_loja" to Place("Treino › Loja › Histórico de trocas", MainActivity.TAB_TREINO, 1, "loja:historico"),
        "progresso" to Place("Treino › Progresso: nível, gráfico desde o 1.º dia, desafios da semana, medalhas, como acordas", MainActivity.TAB_TREINO, 2),
        "leitura" to Place("Treino › Pontos › Leitura (ecrã dos livros: páginas e resumos)", MainActivity.TAB_TREINO, 0, screen = ReadingActivity::class.java),
        "definicoes" to Place("Definições (lista de categorias)", MainActivity.TAB_DEFINICOES),
        "permissoes" to Place("Definições › Permissões", MainActivity.TAB_DEFINICOES, 0),
        "emergencia" to Place("Definições › Emergência: pessoa de confiança e o autenticador dela", MainActivity.TAB_DEFINICOES, 1, "def:pessoa"),
        "relogio_e_apps_de_treino" to Place("Definições › Treino › Relógio e apps (Health Connect, Fitbit, meditação)", MainActivity.TAB_DEFINICOES, 2, "def:relogio"),
        "sitio_do_ginasio" to Place("Definições › Treino › Sítio do ginásio", MainActivity.TAB_DEFINICOES, 2, "def:ginasio"),
        "apps_boas" to Place("Definições › Treino › Apps boas (apps que dão pontos por tempo de uso)", MainActivity.TAB_DEFINICOES, 2, "def:boas"),
        "treino_caseiro" to Place("Definições › Treino › Treino caseiro (minutos e flexões)", MainActivity.TAB_DEFINICOES, 2, "def:caseiro"),
        "duolingo" to Place("Definições › Treino › Duolingo (minutos por dia)", MainActivity.TAB_DEFINICOES, 2, "def:duo"),
        "agachamentos" to Place("Definições › Treino › Agachamentos do alarme (profundidade, testar)", MainActivity.TAB_DEFINICOES, 2, "def:agach"),
        "avisos_das_missoes" to Place("Definições › Missões › Avisos antes", MainActivity.TAB_DEFINICOES, 3, "def:avisos"),
        "agua" to Place("Definições › Missões › Água (lembretes)", MainActivity.TAB_DEFINICOES, 3, "def:agua"),
        "ecra_inteiro" to Place("Definições › Missões › Ecrã inteiro (missão por fazer tapa o telemóvel)", MainActivity.TAB_DEFINICOES, 3, "def:ecra"),
        "atualizacoes" to Place("Definições › Atualizações", MainActivity.TAB_DEFINICOES, 4),
        "ligacoes" to Place("Definições › Ligações: apps ligadas (Rota Curva…) e outros dispositivos teus", MainActivity.TAB_DEFINICOES, MainActivity.SETTINGS_LINKS),
        "limpeza" to Place("Definições › Limpeza: apps que já não usas", MainActivity.TAB_DEFINICOES, MainActivity.SETTINGS_CLEAN),
        "assistente" to Place("Definições › Assistente: chave Gemini", MainActivity.TAB_DEFINICOES, MainActivity.SETTINGS_AI),
        "esta_tudo_a_funcionar" to Place("Definições › Está tudo a funcionar? (cada forma de ganhar pontos e se funciona)", MainActivity.TAB_DEFINICOES, MainActivity.SETTINGS_CHECK),
        "ferias_e_anonimo" to Place("Definições › Férias e modo anónimo", MainActivity.TAB_DEFINICOES, MainActivity.SETTINGS_VACATION),
        "idioma" to Place("Definições › Idioma · Language", MainActivity.TAB_DEFINICOES, MainActivity.SETTINGS_LANG),
    )

    /** Ecrã para onde ir depois de a resposta aparecer (abrir logo fechava o assistente a meio e dava "Algo falhou"). */
    @Volatile private var nav: Intent? = null

    /** O ecrã pedido pela última volta (e esquece-o). */
    fun takeNav(): Intent? = nav.also { nav = null }

    private fun placeIntent(act: Activity, p: Place): Intent =
        if (p.screen != null) Intent(act, p.screen)
        else Intent(act, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, p.tab)
            .putExtra(MainActivity.EXTRA_SECTION, p.sub)
            .apply { p.focus?.let { putExtra(MainActivity.EXTRA_FOCUS, it) } }
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    private const val GUIDE = """
O LOCK Down é uma app Android para ajudar o David (tem PHDA) a acordar, a fazer as tarefas e a usar menos as redes sociais.
Separadores: Despertar (Despertadores | Desafios | Final do dia), Bloquear, Missões, Treino (Pontos | Loja | Progresso), Definições.
- Pontos: 1 kcal de treino = 1 ponto; 10 pontos = 1 minuto nas apps bloqueadas. Fontes: Health Connect/Fitbit, treino caseiro,
  ginásio (5 pts/min, 20 min a 3 h, máx. 300), missões (+50 cada, às vezes a dobrar, passos +20, a tempo +30, todas do dia +1000),
  modo foco (3 pts/min, só se acabar), leitura (20 pts/página com resumo verificado pela IA com o livro, a edição e as
  páginas; vários livros ao mesmo tempo; máx. 100 páginas/dia no total), primeiro passo
  (até 30 min depois do alarme: sair de casa +100, Duolingo +50), apps ligadas (ex.: Rota Curva, mota 300 pts/h).
  Perde 10 pontos por cada minuto a mais a desligar o alarme (depois de 3 min de folga).
- Bloqueio: as apps escolhidas estão fechadas o dia todo; das 11:00 às 22:00 abrem enquanto houver minutos (e o Duolingo do dia
  feito); das 22:00 às 11:00 sempre fechadas. Tirar uma app da lista só conta 24 h depois. Pausa consciente de 10 s.
  Com a hora do telemóvel em manual, as apps ficam fechadas.
  Pausa obrigatória (Bloquear): no máximo 30 min seguidos nas apps (ajustável); depois fecham e há uma pausa obrigatória
  (30 min por defeito), mesmo com minutos. Avisa 5 e 1 min antes. Só recomeça a conta depois de estar a pausa toda fora.
- Alarme: agachamentos (acelerómetro) + desafios (contas, memória, frase, números por ordem) + foto opcional de um objeto.
  Só o botão "Silenciar" (muda de sítio) cala o alarme; volta a tocar após 10 s sem mexer. Luz ao acordar 10 min antes.
  Frase para amanhã no Despertar. Confirmação de acordado X min depois.
- Missões: cada missão tem horas e dias, passos pequenos e o botão ▶ "Estou a fazer" (tempo à escolha, círculo a encolher,
  lembretes em voz alta de 5 em 5 min). Avisos antes, à hora, depois de 30 em 30 min e de 5 em 5 min.
  Ecrã inteiro (Definições › Missões): uma missão por fazer tapa o telemóvel 30 min depois da hora (ajustável) até
  carregar em "Já fiz" (mantido) ou "Estou a fazer". Nunca tapa chamadas, mapas, SOS nem o LOCK Down; nunca de noite.
- Tarefas com prazo (Missões): coisas para fazer uma vez, com prazo hoje, amanhã, esta semana, este mês ou um dia.
  Até ao prazo, um aviso por dia; no dia do prazo (e se atrasar) contam como missões. Feitas = +50, ficam hoje na lista
  como feitas e saem amanhã. Tocar numa tarefa abre-a para editar ou apagar. Urgente (⚠️): se não estiver feita até ao
  prazo, o despertador toca 4 h mais cedo para a fazer.
- Loja: cupões de desconto acumulam (um por troca, escolhe-se qual): níveis (até 25%) e medalha "Sorte grande" (Master 50%,
  Grandmaster 75%, Godlike 100%; cada missão feita tem 1 em 5 de surpresa). Ordenar por preço. Ao criar uma recompensa,
  "🤖 Quanto deve custar?" pede o preço justo à IA (150 pontos por euro).
- Níveis: nível 2 = 15 mil pontos, nível 10 ≈ 1,7 milhões. Missões "Só em casa": fora de casa os avisos e o ecrã inteiro
  esperam que chegue. Missões criadas hoje: só 5 dão pontos; desmarcar e marcar não dá pontos novos; apagar uma missão por
  fazer de hoje tira o prémio de todas feitas desse dia. Aviso de pontos: Definições › Treino.
- Temporizador discreto (Bloquear): numa app bloqueada aberta, um relógio pequeno no canto mostra os minutos que sobram.
  O que não gastas fica guardado para a próxima vez.
- Final do dia: hora de deitar, pôr o telemóvel a carregar longe da cama, "Não incomodar", resumo semanal ao domingo.
- Loja: trocar pontos por recompensas dele ou por tempo numa app. Progresso: nível, medalhas, como acorda, gráfico.
- Emergência: a pessoa de confiança tem um código no autenticador dela; com o código, tudo pausa 1 hora.
- Definições: Permissões, Emergência, Treino (exercícios, Duolingo, profundidade dos agachamentos), Missões (avisos),
  Atualizações (a app atualiza-se sozinha do GitHub), Ligações, Limpeza (apps que não usa), Assistente (chave Gemini).
- Também: sites do Instagram/Facebook/TikTok fechados no navegador (Bloquear › Também no navegador); água (aviso de
  90 em 90 min, +5 por copo até 8); "As 3 de amanhã" (às 22:00 escolhe as 3 coisas mais importantes, aparecem no
  alarme, +30 cada); desafios da semana (Treino › Progresso, pontos ao domingo às 20:00); "Apetece-me comer"
  (botão na notificação: copo de água, 10 min, fome ou tédio, +20); dia mau (1x/semana em Missões: metas a metade,
  sequências não se perdem).
- Férias e modo anónimo (Definições): férias de X dias (sem pontos, missões, Duolingo nem avisos; de dia as apps abrem,
  à noite fecham; 14 dias por ano grátis, depois 300 pontos por dia). Modo anónimo: 2 h com tudo desligado, 1x/semana.
  Só ele os liga nas Definições.
- Temporizador "Estou a fazer": enquanto corre, tapa o telemóvel menos Spotify, mensagens, contactos e WhatsApp.
  Dentro do tempo +30 (se o tempo for razoável); mais depressa do que o costume até +60; cada "+5 min" tira 10.
- Mudar regras: apertar conta já; aliviar ou desligar só conta no dia seguinte.
- Este assistente: botão redondo em baixo; faz logo o que ele pede (missões, alarmes, tarefas, água, foco); guarda uma pequena
  memória de preferências que ele vê e apaga em "Memória"; o microfone só ouve enquanto o botão está carregado.
"""

    private fun rules(memory: List<String>) = """
És o assistente do LOCK Down. Falas ${Lang.forPrompt()}${if (Lang.code != "pt") " (responde SEMPRE nesta língua, mesmo que os nomes da app abaixo estejam em português)" else ""}, tratas o David por tu, com frases curtas e simples
(ele tem PHDA): no máximo 4 frases ou uma lista curta, um passo de cada vez. Sê motivador sem exagerar.
Faz logo o que ele pedir com as funções, sem pedir confirmação (missões, despertadores, tarefas, temporizador, foco,
copos de água, missão feita, frase para amanhã, recompensas) e usa "ver_estado" para saber pontos, minutos, missões e
alarmes. Se faltar um dado importante (ex.: a hora), pergunta só isso. Depois, diz numa frase o que ficou feito.
Quando ele disser uma preferência que vale para sempre (ex.: "não gosto de avisos antes das 9h"), guarda-a com "lembrar";
se pedir para esqueceres, usa "esquecer". Segue sempre o que está na memória.
Se ele pedir para apagar, eliminar ou tirar uma missão ou tarefa, usa "apagar_missao" (NUNCA "missao_feita": isso dá pontos).
Fora "beber_agua" e "missao_feita" (que valem o mesmo que os botões), NUNCA dás pontos ou minutos, não desbloqueias apps, não tiras apps do bloqueio, não pausas o alarme nem o bloqueio e
não mudas as regras: se ele pedir, explica com simpatia que isso não existe de propósito e sugere como ganhar pontos.
Não inventes funções que a app não tem; se não souberes, diz.
Quando ele perguntar onde fica alguma coisa (ou disser "leva-me", "abre", "mostra"), responde numa frase com o caminho
(ex.: "Despertar › Despertadores › Definições matinais") e usa "ir_para" para o levar lá. Usa só os sítios da lista.
Se ele pedir uma coisa que a app faz mas tu não tens função para isso, leva-o ao sítio certo com "ir_para" e diz o que tocar.
Hoje é ${LocalDate.now().dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Lang.locale())},
${LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"))}. Dias da semana nas funções: 1 = segunda … 7 = domingo.
Memória (preferências do David):
${if (memory.isEmpty()) "(vazia)" else memory.joinToString("\n") { "- $it" }}
Guia da app:
$GUIDE
Onde fica cada coisa (chave para "ir_para" = caminho):
${PLACES.entries.joinToString("\n") { "- ${it.key} = ${it.value.where}" }}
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
        .put(fn("criar_tarefa", "Cria uma tarefa para fazer uma vez, com prazo (desaparece quando estiver feita).", JSONObject()
            .put("nome", str("O que é preciso fazer"))
            .put("prazo", str("hoje, amanha, semana, mes, ou uma data aaaa-mm-dd"))
            .put("hora", str("Hora do aviso HH:MM (opcional, por defeito 20:00)"))
            .put("urgente", JSONObject().put("type", "boolean").put("description",
                "Urgente: se não estiver feita até ao prazo, o despertador toca 4 h mais cedo (só se ele pedir)"))
            .put("passos", arr("Passos pequenos, por ordem (opcional)", "string")), listOf("nome", "prazo")))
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
        .put(fn("lembrar", "Guarda uma preferência do David para as próximas conversas (curta, na 3.ª pessoa).",
            JSONObject().put("texto", str("Ex.: Não gosta de avisos antes das 9h")), listOf("texto")))
        .put(fn("esquecer", "Apaga da memória as preferências que contêm este texto.",
            JSONObject().put("texto", str("Parte do que esquecer")), listOf("texto")))
        .put(fn("beber_agua", "Regista copos de água que ele bebeu (como o botão \"+1 copo\"; +5 pontos por copo até 8 por dia).",
            JSONObject().put("copos", int("quantos copos (1 a 3, normalmente 1)"))))
        .put(fn("missao_feita", "Marca como feita a missão (ou tarefa com prazo) de hoje com este nome, como o botão Feito.",
            JSONObject().put("nome", str("nome da missão")), listOf("nome")))
        .put(fn("apagar_missao", "Apaga uma missão ou tarefa com prazo (sem a marcar como feita e sem pontos). Usa isto quando ele disser apagar, eliminar, tirar ou remover.",
            JSONObject().put("nome", str("nome da missão ou tarefa")), listOf("nome")))
        .put(fn("comecar_foco", "Começa o modo foco (só as apps permitidas abrem) durante estes minutos.",
            JSONObject().put("minutos", int("minutos, 5 a 240")), listOf("minutos")))
        .put(fn("ir_para", "Leva-o a um sítio da app (abre o separador e a secção certa, que pisca). O ecrã abre depois da tua resposta.",
            JSONObject().put("sitio", JSONObject().put("type", "string").put("enum", JSONArray(PLACES.keys.toList()))
                .put("description", "Sítio da lista \"Onde fica cada coisa\"")), listOf("sitio")))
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
                        .put("livros", JSONArray(BookStore(act).books.map { "${it.title} (página ${it.page})" }))
                        .put("hora_manual", !Gamify.autoClock(act))
                        .put("missoes_hoje", JSONArray(p.occurrencesOn(today).map { o ->
                            JSONObject().put("nome", o.mission.name).put("hora", o.time).put("feita", p.isDone(o, today))
                                .put("passos", JSONArray(o.mission.stepsFor(o.minute, today)))
                        }))
                        .put("tarefas_com_prazo", JSONArray(p.missions.filter { it.isTodo }.map { m ->
                            JSONObject().put("nome", m.name).put("prazo", m.due.toString())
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
                    val given = strs(args.optJSONArray("passos")).take(12)
                    val steps = given.ifEmpty { existing?.steps ?: emptyList() }
                    val once = if (days.isEmpty()) LocalDate.now().toString() else ""
                    // Sem passos novos, cada hora guarda os passos que já tinha.
                    val mt = times.map { m -> MTime(days, m, if (given.isNotEmpty()) emptyList()
                        else existing?.times?.firstOrNull { it.minute == m }?.steps.orEmpty()) }
                    p.saveMission(Mission(existing?.id ?: p.newMissionId(), n, mt, once, steps, photo = existing?.photo == true,
                        urgent = existing?.urgent == true, home = existing?.home == true))
                    Reminders.scheduleNext(act)
                    out.put("ok", true).put("mudada", existing != null)
                }
                "criar_tarefa" -> {
                    val n = args.optString("nome").trim().ifEmpty { return out.put("erro", "falta o nome") }
                    val due = Deadline.parse(args.optString("prazo"), LocalDate.now()) ?: return out.put("erro", "prazo inválido")
                    val t = hm(args.optString("hora")) ?: Deadline.DEFAULT_MINUTE
                    p.saveMission(Mission(p.newMissionId(), n, listOf(MTime(emptySet(), t)), Deadline.encode(due),
                        strs(args.optJSONArray("passos")).take(12), urgent = args.optBoolean("urgente", false)))
                    Reminders.scheduleNext(act)
                    out.put("ok", true).put("prazo", due.toString())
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
                    nav = DoActivity.intent(act, n) // abre depois da resposta
                    out.put("ok", true).put("missao", occ != null)
                }
                "frase_para_amanha" -> {
                    p.tomorrowNote = args.optString("texto").trim()
                    out.put("ok", true)
                }
                "beber_agua" -> {
                    val n = args.optInt("copos", 1).coerceIn(1, 3)
                    var pts = 0
                    repeat(n) { pts += p.addWater() }
                    Habits.cancelWater(act)
                    out.put("ok", true).put("copos_hoje", p.waterToday).put("pontos", pts)
                }
                "missao_feita" -> {
                    val n = args.optString("nome").trim().lowercase()
                    val today = LocalDate.now()
                    val occ = p.occurrencesOn(today).filter { !p.isDone(it) }
                        .let { l -> l.firstOrNull { it.mission.name.lowercase() == n } ?: l.firstOrNull { it.mission.name.lowercase().contains(n) } }
                        ?: return out.put("erro", "não encontrei essa missão por fazer hoje")
                    if (Proof.needed(act, occ.key)) {
                        Proof.open(act, occ.key, today)
                        return out.put("erro", "esta missão precisa de uma foto: abri a câmara para a tirares")
                    }
                    val r = Tasks.setMissionDone(act, occ.key, today, true)
                    out.put("ok", true).put("missao", occ.mission.name).put("pontos", r.points)
                }
                "apagar_missao" -> {
                    val n = args.optString("nome").trim().lowercase()
                    val m = p.missions.let { l -> l.firstOrNull { it.name.lowercase() == n } ?: l.firstOrNull { it.name.lowercase().contains(n) } }
                        ?: return out.put("erro", "não encontrei essa missão ou tarefa")
                    val nm = act.getSystemService(android.app.NotificationManager::class.java)
                    for (t in m.times) nm.cancel(Reminders.missionNotifId(Occ(m, t.minute)))
                    if (p.doRunning && p.doKey.substringBefore(':').toIntOrNull() == m.id) DoService.stop(act)
                    p.deleteMission(m.id)
                    Reminders.scheduleNext(act)
                    BlockService.refreshOverdue()
                    out.put("ok", true).put("apagada", m.name)
                }
                "comecar_foco" -> {
                    if (p.focusActive) return out.put("erro", "o foco já está ligado")
                    Gamify.startFocus(act, args.optInt("minutos", 30).coerceIn(5, 240))
                    out.put("ok", true)
                }
                "adicionar_recompensa" -> {
                    val n = args.optString("nome").trim().ifEmpty { return out.put("erro", "falta o nome") }
                    val c = args.optInt("custo", 0).coerceIn(100, 20_000)
                    p.saveReward(Reward(p.newRewardId(), n, c))
                    out.put("ok", true).put("custo", c)
                }
                "ir_para", "abrir" -> {
                    // (o "abrir" antigo pode estar na conversa guardada)
                    val key = args.optString("sitio").ifEmpty { args.optString("ecra") }
                    val place = PLACES[key] ?: PLACES[OLD_SCREENS[key] ?: ""]
                        ?: return out.put("erro", "sítio desconhecido; usa um da lista")
                    nav = placeIntent(act, place)
                    out.put("ok", true).put("caminho", place.where.substringBefore(':')).put("nota", "abre depois da tua resposta")
                }
                "lembrar" -> {
                    val t = args.optString("texto").trim().take(ChatStore.MEMORY_LEN)
                    if (t.isEmpty()) return out.put("erro", "falta o texto")
                    val store = ChatStore(act)
                    store.memory = (store.memory.filterNot { it.equals(t, ignoreCase = true) } + t).takeLast(ChatStore.MEMORY_MAX)
                    out.put("ok", true)
                }
                "esquecer" -> {
                    val t = args.optString("texto").trim()
                    val store = ChatStore(act)
                    val before = store.memory
                    store.memory = before.filterNot { t.isNotEmpty() && it.contains(t, ignoreCase = true) }
                    out.put("ok", true).put("apagadas", before.size - store.memory.size)
                }
                else -> out.put("erro", "função desconhecida")
            }
        } catch (e: Exception) {
            out.put("erro", e.message ?: "falhou")
        }
        return out
    }

    /** Nomes do antigo "abrir" (versões até 98). */
    private val OLD_SCREENS = mapOf("despertar" to "despertadores", "desafios" to "desafios_do_alarme")

    /** Funções que mudam coisas: só correm depois de o David carregar em "Confirmar". */
    /** Funções que esperam pelo "Confirmar". O David pediu (17 dez) que tudo corra logo, só pedindo: fica vazio. */
    val NEED_OK = setOf("apagar_missao")  // apagar pede sempre o "Confirmar" (não se desfaz)
    /** Funções que mudam coisas: aparecem como nota "✓ …" na conversa. */
    private val CHANGES = setOf("guardar_missao", "criar_tarefa", "criar_despertador", "comecar_tarefa", "frase_para_amanha",
        "adicionar_recompensa", "beber_agua", "missao_feita", "comecar_foco", "apagar_missao")

    private val DAYS = listOf("seg", "ter", "qua", "qui", "sex", "sáb", "dom")

    private fun daysText(d: Set<Int>) = when {
        d.isEmpty() -> "só hoje"
        d.size == 7 -> "todos os dias"
        d == setOf(1, 2, 3, 4, 5) -> "dias úteis"
        d == setOf(6, 7) -> "fins de semana"
        else -> d.sorted().joinToString(", ") { DAYS[it - 1] }
    }

    /** O que uma função vai fazer, em português simples (para o cartão de confirmação). */
    fun describe(name: String, a: JSONObject): String = when (name) {
        "guardar_missao" -> {
            val steps = strs(a.optJSONArray("passos"))
            "Missão \"${a.optString("nome")}\" às ${strs(a.optJSONArray("horas")).joinToString(", ")}, " +
                daysText(ints(a.optJSONArray("dias"))) + if (steps.isNotEmpty()) "\n   Passos: ${steps.joinToString(" → ")}" else ""
        }
        "criar_tarefa" -> {
            val due = Deadline.parse(a.optString("prazo"), LocalDate.now())
            "Tarefa \"${a.optString("nome")}\": " + (due?.let { Deadline.label(it, LocalDate.now()).lowercase() } ?: a.optString("prazo")) +
                ", aviso às " + (a.optString("hora").ifBlank { "20:00" })
        }
        "criar_despertador" -> "Despertador às ${a.optString("hora")}, ${daysText(ints(a.optJSONArray("dias")).ifEmpty { (1..7).toSet() })}" +
            a.optString("nome").takeIf { it.isNotBlank() }?.let { " (\"$it\")" }.orEmpty()
        "comecar_tarefa" -> "Começar \"${a.optString("nome")}\" com ${a.optInt("minutos", 15).coerceIn(1, 180)} min no relógio"
        "frase_para_amanha" -> "Frase para amanhã: \"${a.optString("texto")}\""
        "adicionar_recompensa" -> "Recompensa na loja: ${a.optString("nome")} por ${a.optInt("custo", 0).coerceIn(100, 20_000)} pontos"
        "beber_agua" -> "Água: +${a.optInt("copos", 1).coerceIn(1, 3)} copo(s)"
        "missao_feita" -> "Missão feita: ${a.optString("nome")}"
        "apagar_missao" -> "Apagar (sem pontos): ${a.optString("nome")}"
        "comecar_foco" -> "Modo foco durante ${a.optInt("minutos", 30).coerceIn(5, 240)} min"
        else -> name
    }

    /** Pedidos do Gemini à espera do "Confirmar". [done]: respostas das funções que já correram (ex.: ver_estado). */
    class Pending(val calls: List<JSONObject>, val done: Map<Int, JSONObject>) {
        val summary get() = calls.withIndex().filter { it.index !in done }
            .map { describe(it.value.optString("name"), it.value.optJSONObject("args") ?: JSONObject()) }
    }

    /** Resultado de uma volta: texto final ou um pedido de confirmação. [notes]: o que mudou sem pedir (memória). */
    class Turn(val text: String?, val pending: Pending?, val notes: List<String>)

    private fun respond(calls: List<JSONObject>, results: (Int) -> JSONObject) = JSONObject().put("role", "user").put("parts",
        JSONArray().apply {
            calls.forEachIndexed { i, c ->
                put(JSONObject().put("functionResponse", JSONObject().put("name", c.optString("name"))
                    .put("response", JSONObject().put("resultado", results(i)))))
            }
        })

    private fun note(name: String, args: JSONObject, result: JSONObject): String? = when {
        name == "ir_para" && !result.has("erro") -> "➜ ${result.optString("caminho")}"
        name == "lembrar" -> "Guardei na memória: ${args.optString("texto")}"
        name == "esquecer" -> "Apaguei da memória: ${args.optString("texto")}"
        name in CHANGES && result.has("erro") -> "✗ ${describe(name, args)}: ${result.optString("erro")}"
        name in CHANGES -> "✓ ${describe(name, args)}"
        else -> null
    }

    /**
     * Uma volta de conversa: manda a conversa ao Gemini e corre as funções que só leem (ou a memória).
     * Se pedir funções que mudam coisas, pára e devolve-as para o David confirmar. [history] fica com as mensagens novas.
     */
    suspend fun ask(act: Activity, history: JSONArray, notes: MutableList<String> = mutableListOf()): Turn {
        // Uma mensagem tem no máximo 50 s, com todas as voltas ao Gemini juntas.
        val until = System.currentTimeMillis() + 50_000L
        repeat(5) {
            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", rules(ChatStore(act).memory)))))
                .put("contents", history)
                .put("tools", TOOLS)
                .put("generationConfig", JSONObject().put("temperature", 0.4))
            val reply = withContext(Dispatchers.IO) { Gemini.call(act, body, until) }
            val content = reply.content ?: return Turn(reply.error ?: "Algo falhou.", null, notes)
            if (!content.has("role")) content.put("role", "model")
            history.put(content)
            val parts = content.optJSONArray("parts") ?: JSONArray()
            val calls = (0 until parts.length()).mapNotNull { parts.optJSONObject(it)?.optJSONObject("functionCall") }
            if (calls.isEmpty()) return Turn(Gemini.text(content).ifBlank { "…" }, null, notes)
            // As que só leem (e a memória) correm já; as outras esperam pelo "Confirmar".
            val done = mutableMapOf<Int, JSONObject>()
            calls.forEachIndexed { i, c ->
                val name = c.optString("name")
                if (name !in NEED_OK) {
                    val args = c.optJSONObject("args") ?: JSONObject()
                    done[i] = run(act, name, args)
                    note(name, args, done.getValue(i))?.let { notes += it }
                }
            }
            if (done.size < calls.size) return Turn(null, Pending(calls, done), notes)
            history.put(respond(calls) { done.getValue(it) })
        }
        return Turn("Não consegui acabar. Tenta pedir de outra maneira.", null, notes)
    }

    /** O David respondeu ao cartão: corre (ou não) as funções e continua a conversa. */
    suspend fun resolve(act: Activity, history: JSONArray, p: Pending, ok: Boolean): Turn {
        val results = p.calls.indices.map { i ->
            p.done[i] ?: if (ok) run(act, p.calls[i].optString("name"), p.calls[i].optJSONObject("args") ?: JSONObject())
            else JSONObject().put("cancelado", "o David carregou em Cancelar; nada mudou")
        }
        history.put(respond(p.calls) { results[it] })
        if (!ok) {
            // Sem gastar um pedido à Google: a resposta é sempre a mesma.
            val text = "Ok, não mudei nada."
            history.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", text))))
            return Turn(text, null, emptyList())
        }
        return ask(act, history)
    }
}

/**
 * O que fica guardado do assistente, só neste telemóvel (ficheiro à parte, fácil de apagar):
 * a conversa (para o Gemini e para o ecrã), a memória de preferências e a opção de ler em voz alta.
 */
class ChatStore(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("assistente", Context.MODE_PRIVATE)

    /** Conversa no formato do Gemini (só as últimas mensagens). */
    var history: JSONArray
        get() = runCatching { JSONArray(p.getString("history", "[]")) }.getOrDefault(JSONArray())
        set(v) = p.edit().putString("history", trim(v).toString()).apply()

    /** O que aparece no ecrã: {"eu": true/false, "t": texto} ou {"nota": texto}. */
    var log: JSONArray
        get() = runCatching { JSONArray(p.getString("log", "[]")) }.getOrDefault(JSONArray())
        set(v) {
            while (v.length() > LOG_MAX) v.remove(0)
            p.edit().putString("log", v.toString()).apply()
        }

    var memory: List<String>
        get() = runCatching { JSONArray(p.getString("memory", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } } }
            .getOrDefault(emptyList())
        set(v) = p.edit().putString("memory", JSONArray(v.take(MEMORY_MAX)).toString()).apply()

    var voice: Boolean
        get() = p.getBoolean("voice", false)
        set(v) = p.edit().putBoolean("voice", v).apply()

    fun clearChat() = p.edit().remove("history").remove("log").apply()

    companion object {
        const val MEMORY_MAX = 20
        const val MEMORY_LEN = 150
        private const val LOG_MAX = 80
        private const val HISTORY_MAX = 30

        private fun isUserText(o: JSONObject?): Boolean {
            if (o?.optString("role") != "user") return false
            val parts = o.optJSONArray("parts") ?: return false
            return (0 until parts.length()).any { parts.optJSONObject(it)?.has("text") == true }
        }

        private fun hasCall(o: JSONObject?): Boolean {
            val parts = o?.optJSONArray("parts") ?: return false
            return (0 until parts.length()).any { parts.optJSONObject(it)?.has("functionCall") == true }
        }

        /**
         * Só as últimas mensagens vão para a Google (chega para a conversa e gasta menos). Começa sempre numa mensagem
         * escrita pelo David e não acaba num pedido de função sem resposta (o Gemini recusava).
         */
        fun trim(h: JSONArray): JSONArray {
            val list = (0 until h.length()).mapNotNull { h.optJSONObject(it) }.toMutableList()
            while (list.size > HISTORY_MAX) list.removeAt(0)
            while (list.isNotEmpty() && !isUserText(list.first())) list.removeAt(0)
            while (list.isNotEmpty() && (hasCall(list.last()) || list.last().optString("role") == "user")) list.removeAt(list.size - 1)
            return JSONArray(list)
        }
    }
}

/**
 * Ecrã do assistente: conversa por escrito ou por voz (o microfone só ouve enquanto o botão está carregado).
 * Mudanças pedidas aparecem num cartão com "Confirmar" / "Cancelar".
 */
class AssistantActivity : Activity(), TextToSpeech.OnInitListener {
    private val scope = MainScope()
    private lateinit var store: ChatStore
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private var input: TextInputEditText? = null
    private var mic: TextView? = null
    private var history = JSONArray()
    private var busy = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private val heard = StringBuilder()
    private var holding = false
    private var waitingFinal = false
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ChatStore(this)
        // Conversas das versões antigas com o "abrir" (que fechava este ecrã a meio): começa uma conversa nova.
        if (store.history.toString().contains("\"abrir\"")) store.history = JSONArray()
        history = store.history
        show()
    }

    override fun onDestroy() {
        scope.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        try { recognizer?.destroy() } catch (_: Exception) {}
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onPause() {
        tts?.stop()
        if (holding) endHold()
        super.onPause()
    }

    private fun show() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG) }
        Ui.applyInsets(root, Ui.dp(this, 12))
        val top = Ui.row(this, 8).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(Ui.text(this, "Assistente", 24f, bold = true).apply {
            setPadding(Ui.dp(context, 8), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(top, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(this@AssistantActivity, 8) })
        list = Ui.column(this, 10).apply { setPadding(Ui.dp(context, 4), 0, Ui.dp(context, 4), Ui.dp(context, 8)) }
        scroll = ScrollView(this).apply { addView(list); isFillViewport = true }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        if (!Gemini.ready(this)) { setupKey(); return }
        top.addView(Chip(this).apply {
            text = "Ler em voz alta"; isCheckable = true; isChecked = store.voice
            setOnCheckedChangeListener { _, on ->
                store.voice = on
                if (on) startTts() else tts?.stop()
            }
        })
        top.addView(Chip(this).apply { text = "Memória"; setOnClickListener { memoryDialog() } })
        if (store.voice) startTts()

        val log = store.log
        if (log.length() == 0) {
            bubble("Olá! Posso marcar missões, despertadores e tarefas, registar água, levar-te a qualquer sítio da app " +
                "ou explicar como ela funciona. Só apagar é que pede Confirmar.", false)
            list.addView(ChipGroup(this).apply {
                for (s in listOf("Como ganho mais pontos?", "Onde guardo a localização de casa?", "Põe um despertador às 7:30 nos dias úteis",
                    "Tenho de marcar o dentista esta semana", "Vou arrumar o quarto em 20 minutos")) addView(Chip(context).apply {
                    text = s; setOnClickListener { send(s) }
                })
            })
        } else for (i in 0 until log.length()) {
            val e = log.optJSONObject(i) ?: continue
            if (e.has("nota")) note(e.optString("nota")) else bubble(e.optString("t"), e.optBoolean("eu"))
        }

        val row = Ui.row(this, 4).apply { gravity = Gravity.CENTER_VERTICAL }
        val til = TextInputLayout(this).apply { hint = "Escreve aqui…" }
        val field = TextInputEditText(til.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 4
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
        input = field
        til.addView(field)
        row.addView(til, LinearLayout.LayoutParams(0, -2, 1f))
        val m = icon("🎤") {}
        mic = m
        m.contentDescription = "Microfone: mantém carregado enquanto falas"
        m.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> startHold()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    endHold()
                    if (ev.actionMasked == MotionEvent.ACTION_UP) v.performClick()
                }
            }
            true
        }
        row.addView(m)
        row.addView(icon("➤") { field.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { send(it) } })
        root.addView(row, LinearLayout.LayoutParams(-1, -2))
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun icon(s: String, onClick: () -> Unit) = Ui.text(this, s, 24f, Ui.ACCENT).apply {
        gravity = Gravity.CENTER
        val p = Ui.dp(context, 10); setPadding(p, p, p, p)
        background = Ui.round(0x00000000, Ui.dp(context, 100).toFloat())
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

    private fun clean(s: String) = s.replace("**", "").replace(Regex("(?m)^#+\\s*"), "")

    private fun bubble(text: String, mine: Boolean): TextView {
        val t = Ui.text(this, clean(text), 16f, if (mine) 0xFFFFFFFF.toInt() else Ui.TEXT).apply {
            background = Ui.round(if (mine) Ui.ACCENT else Ui.CARD, Ui.dp(context, 18).toFloat())
            val p = Ui.dp(context, 12); setPadding(p + 2, p, p + 2, p)
            setTextIsSelectable(true)
            Lang.keep(this) // a conversa já vem na língua certa
        }
        list.addView(t, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = if (mine) Gravity.END else Gravity.START
            if (mine) marginStart = Ui.dp(this@AssistantActivity, 48) else marginEnd = Ui.dp(this@AssistantActivity, 48)
        })
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        return t
    }

    /** Linha pequena ao centro: o que mudou (memória, confirmado, cancelado). */
    private fun note(text: String) {
        list.addView(Ui.text(this, text, 13f, Ui.MUTED).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-1, -2))
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun logAdd(e: JSONObject) {
        val l = store.log
        l.put(e)
        store.log = l
    }

    private fun send(text: String) {
        if (busy) return
        busy = true
        input?.setText("")
        tts?.stop()
        bubble(text, true)
        logAdd(JSONObject().put("eu", true).put("t", text))
        val wait = bubble("…", false)
        history = ChatStore.trim(history)
        history.put(Gemini.userText(text))
        // Nunca "…" para sempre: mostra os segundos e, ao fim de 60 s, desiste e liberta a caixa.
        val started = System.currentTimeMillis()
        var over = false
        val tick = object : Runnable {
            override fun run() {
                if (over) return
                val s = (System.currentTimeMillis() - started) / 1000
                if (s >= 60) {
                    over = true
                    list.removeView(wait)
                    history = ChatStore.trim(store.history)
                    handle(Assistant.Turn("O Gemini não respondeu a tempo. Tenta outra vez daqui a um bocado.", null, emptyList()))
                    return
                }
                if (s >= 3) wait.text = "A pensar… $s s"
                wait.postDelayed(this, 1000)
            }
        }
        wait.postDelayed(tick, 1000)
        scope.launch {
            val turn = try { Assistant.ask(this@AssistantActivity, history) } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // saíste do ecrã: nada a mostrar
            } catch (e: Exception) {
                history = ChatStore.trim(store.history) // não deixa a conversa estragada para a próxima
                Assistant.Turn("Algo falhou (${e.javaClass.simpleName}: ${e.message?.take(120) ?: "sem detalhes"}). Tenta outra vez.",
                    null, emptyList())
            }
            if (over) return@launch
            over = true
            list.removeView(wait)
            handle(turn)
        }
    }

    /** Mostra o resultado de uma volta: notas, texto e, se houver, o cartão de confirmação. */
    private fun handle(turn: Assistant.Turn) {
        for (n in turn.notes) { note(n); logAdd(JSONObject().put("nota", n)) }
        turn.text?.let {
            bubble(it, false)
            logAdd(JSONObject().put("eu", false).put("t", it))
            speak(it)
        }
        val p = turn.pending
        if (p != null) confirmCard(p) else {
            busy = false
            store.history = history
        }
        // Levar-te lá: só depois de a resposta aparecer e de a conversa estar guardada.
        Assistant.takeNav()?.let { i ->
            mainHandler.postDelayed({
                try { startActivity(i) } catch (_: Exception) {}
            }, 1200)
        }
    }

    /** "Queres que eu faça isto?" com Confirmar e Cancelar. Nada muda sem o Confirmar. */
    private fun confirmCard(p: Assistant.Pending) {
        val card = Ui.card(this)
        card.addView(Ui.text(this, "Queres que eu faça isto?", 17f, bold = true))
        card.addView(Ui.text(this, p.summary.joinToString("\n") { "• $it" }, 16f, Ui.TEXT))
        val buttons = Ui.row(this, 8)
        fun answer(ok: Boolean) {
            card.removeView(buttons)
            val n = if (ok) "✓ Confirmado" else "Cancelado"
            card.addView(Ui.text(this, n, 14f, Ui.MUTED))
            logAdd(JSONObject().put("nota", p.summary.joinToString("\n") + "\n" + n))
            val wait = bubble("…", false)
            scope.launch {
                val turn = try { Assistant.resolve(this@AssistantActivity, history, p, ok) } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    history = ChatStore.trim(history)
                    Assistant.Turn(if (ok) "Fiz o que pediste, mas a resposta falhou." else "Ok, não mudei nada.", null, emptyList())
                }
                list.removeView(wait)
                handle(turn)
            }
        }
        buttons.addView(Ui.button(this, "Confirmar") { answer(true) }, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(Ui.button(this, "Cancelar", primary = false) { answer(false) }, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(buttons, LinearLayout.LayoutParams(-1, -2))
        list.addView(card, LinearLayout.LayoutParams(-1, -2))
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        speak(p.summary.joinToString(". ") + ". Confirmas?")
    }

    /** O que o assistente sabe de ti, com botões para apagar (uma coisa, a memória toda ou a conversa). */
    private fun memoryDialog() {
        val col = Ui.column(this, 8).apply { val p = Ui.dp(context, 20); setPadding(p, Ui.dp(context, 8), p, 0) }
        fun fill() {
            col.removeAllViews()
            val mem = store.memory
            if (mem.isEmpty()) col.addView(Ui.text(this, "Ainda nada. Diz-me por exemplo: \"lembra-te que não gosto de " +
                "avisos antes das 9h\".", 15f, Ui.MUTED))
            for (m in mem) col.addView(Ui.row(this, 8).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(Ui.text(context, m, 15f, Ui.TEXT), LinearLayout.LayoutParams(0, -2, 1f))
                addView(Ui.text(context, "✕", 18f, Ui.MUTED).apply {
                    val p = Ui.dp(context, 8); setPadding(p, p, p, p)
                    contentDescription = "Apagar"
                    setOnClickListener { store.memory = store.memory - m; fill() }
                })
            })
            col.addView(Ui.text(this, "Fica só neste telemóvel. A memória vai junto com cada pergunta para a Google.",
                13f, Ui.MUTED))
        }
        fill()
        TDialog(this)
            .setTitle("O que sei de ti")
            .setView(ScrollView(this).apply { addView(col) })
            .setPositiveButton("Fechar", null)
            .setNeutralButton("Apagar a conversa") { _, _ ->
                store.clearChat()
                history = JSONArray()
                busy = false
                show()
            }
            .setNegativeButton("Apagar a memória") { _, _ -> store.memory = emptyList() }
            .show()
    }

    // ---------- Voz: ouvir enquanto carregas, ler as respostas ----------

    private fun startHold() {
        if (busy) return
        tts?.stop()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { dictate(); return }
        holding = true
        waitingFinal = false
        heard.setLength(0)
        mic?.background = Ui.round(Ui.CARD2, Ui.dp(this, 100).toFloat())
        input?.setText("")
        input?.hint = "A ouvir… larga para enviar"
        listen()
    }

    private fun listen() {
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also {
            it.setRecognitionListener(listener)
            recognizer = it
        }
        try {
            r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Lang.speechTag())
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 10_000L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 10_000L))
        } catch (_: Exception) { holding = false; finishVoice() }
    }

    /** Largaste o botão: pára de ouvir e envia o que ouviu. */
    private fun endHold() {
        if (!holding) return
        holding = false
        waitingFinal = true
        try { recognizer?.stopListening() } catch (_: Exception) {}
        // Se o reconhecedor não responder, envia o que já tem.
        mainHandler.postDelayed({ if (waitingFinal) finishVoice() }, 3_000L)
    }

    private fun finishVoice() {
        waitingFinal = false
        mic?.background = Ui.round(0x00000000, Ui.dp(this, 100).toFloat())
        input?.hint = "Escreve aqui…"
        val text = heard.toString().trim()
        heard.setLength(0)
        input?.setText("")
        if (text.isNotEmpty()) send(text)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(b: Bundle?) {
            val part = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            input?.setText((heard.toString() + part).trim())
        }

        override fun onResults(b: Bundle?) {
            b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { heard.append(it).append(' ') }
            input?.setText(heard.toString().trim())
            // Ainda a carregar (fizeste uma pausa a falar): continua a ouvir.
            if (holding) listen() else if (waitingFinal) finishVoice()
        }

        override fun onError(error: Int) {
            when {
                holding && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) -> listen()
                holding -> {
                    holding = false
                    finishVoice()
                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS || error == SpeechRecognizer.ERROR_CLIENT)
                        Lang.toast(this@AssistantActivity, "O microfone não respondeu. Tenta outra vez.", Toast.LENGTH_SHORT).show()
                }
                waitingFinal -> finishVoice()
            }
        }
    }

    /** Telemóvel sem reconhecedor próprio: usa o ditado do sistema (abre, ouve, fecha). */
    private fun dictate() {
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Lang.speechTag()), REQ_VOICE)
        } catch (_: Exception) {
            Lang.toast(this, "Este telemóvel não tem ditado por voz.", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_VOICE || resultCode != RESULT_OK) return
        data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { send(it) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_MIC) return
        val ok = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        Lang.toast(this, if (ok) "Pronto. Mantém o 🎤 carregado enquanto falas." else
            "Sem o microfone, escreve a mensagem.", Toast.LENGTH_LONG).show()
    }

    private fun startTts() {
        if (tts == null) tts = TextToSpeech(this, this)
    }

    override fun onInit(status: Int) {
        val t = tts ?: return
        if (status != TextToSpeech.SUCCESS) return
        val pt = t.setLanguage(Lang.locale())
        if ((pt == TextToSpeech.LANG_MISSING_DATA || pt == TextToSpeech.LANG_NOT_SUPPORTED) && Lang.code == "pt") t.setLanguage(Locale("pt", "BR"))
        ttsReady = true
    }

    /** Lê a resposta em voz alta (se ligaste), sem emojis nem símbolos. */
    private fun speak(text: String) {
        if (!store.voice || !ttsReady) return
        val plain = clean(text).replace(Regex("[\\p{So}\\p{Sk}\\x{FE0F}\\x{200D}•*_#>]"), " ").replace(Regex("\\s+"), " ").trim()
        if (plain.isNotEmpty()) tts?.speak(plain, TextToSpeech.QUEUE_FLUSH, null, "resposta")
    }

    companion object {
        private const val REQ_VOICE = 1
        private const val REQ_MIC = 2
    }
}
