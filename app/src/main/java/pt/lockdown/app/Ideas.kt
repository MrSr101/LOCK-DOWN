package pt.lockdown.app

import org.json.JSONArray
import org.json.JSONObject

/** Ideias novas para a loja, pedidas ao Gemini (com a chave do David). */
object Ideas {
    fun prompt(have: List<String>, bought: List<String>, shown: List<String>): String = """
        És o assistente da loja de recompensas da app LOCK Down. Escreve em português de Portugal.
        O David tem PHDA e ganha pontos com treinos, missões e leitura (10 pontos = 1 minuto de apps;
        um treino dá cerca de 300 pontos; um dia com tudo feito dá cerca de 1500).
        Sugere 8 recompensas novas, variadas e concretas, que o motivem: coisas para fazer, comer, comprar,
        experimentar ou descansar (não só tempo de ecrã). Nomes curtos (até 30 letras), cada um a começar por um emoji que combine com o texto.
        Preço justo em pontos, entre 200 e 6000: mais caro para coisas maiores.
        Já tem na loja: ${have.joinToString("; ").ifEmpty { "nada" }}.
        Trocou há pouco: ${bought.joinToString("; ").ifEmpty { "nada" }}.
        Não repitas nenhuma destas: ${shown.joinToString("; ")}.
        Responde só com JSON, assim: [{"nome": "🎬 Ver um filme", "pontos": 1200}]
    """.trimIndent()

    fun request(have: List<String>, bought: List<String>, shown: List<String>): JSONObject = JSONObject()
        .put("contents", JSONArray().put(JSONObject().put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", prompt(have, bought, shown))))))
        .put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("temperature", 1.0))

    /** Pontos por euro para recompensas que custam dinheiro (100 € ≈ 15 000 pontos, uns dias de esforço a sério). */
    const val POINTS_PER_EURO = 150

    /**
     * Preço sugerido pela IA para uma recompensa (pedido do David, 20 dez: "equipamento de mota é quase sempre acima
     * de 100 €, devia ser muitos pontos"). Ele não escolhe o preço à sorte: a IA avalia e explica.
     */
    fun pricePrompt(name: String): String = """
        És o avaliador de preços da loja de recompensas da app LOCK Down. Escreve em português de Portugal.
        O David ganha pontos com treinos (1 kcal = 1 ponto; 1 h de futebol ≈ 1000), missões (50 cada, todas feitas = +1000)
        e leitura. Um dia muito bom dá 3000 a 5000 pontos. 10 pontos = 1 minuto de apps.
        Avalia esta recompensa: "$name".
        Regras: se custa dinheiro, estima o preço típico em Portugal em euros e usa $POINTS_PER_EURO pontos por euro.
        Se não custa dinheiro (descanso, tempo livre, ver uma série), usa 10 pontos por minuto de prazer, mais se tirar
        tempo às tarefas. Mínimo 100, máximo 200000.
        Responde só com JSON: {"euros": 0, "pontos": 0, "porque": "uma frase curta"}
    """.trimIndent()

    fun priceRequest(name: String): JSONObject = JSONObject()
        .put("contents", JSONArray().put(JSONObject().put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", pricePrompt(name))))))
        .put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("temperature", 0.2))

    /** (pontos, porquê) da resposta, ou null. */
    fun parsePrice(text: String): Pair<Int, String>? {
        val t = text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val o = runCatching { JSONObject(t) }.getOrNull() ?: return null
        val pts = o.optInt("pontos", 0).takeIf { it > 0 } ?: return null
        val eur = o.optDouble("euros", 0.0)
        val why = o.optString("porque").trim().take(160)
        return pts.coerceIn(100, 200_000) to (if (eur > 0) "≈ ${eur.toInt()} € · " else "") + why
    }

    /** Lê a resposta (lista JSON de {nome, pontos}); ignora o que não fizer sentido. */
    fun parse(text: String): List<Pair<String, Int>> {
        val t = text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val arr = runCatching { JSONArray(t) }.getOrNull()
            ?: runCatching { JSONObject(t).optJSONArray("ideias") }.getOrNull()
            ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val n = o.optString("nome").replace('|', '/').trim().take(40)
            val p = o.optInt("pontos", 0)
            if (n.isBlank() || p <= 0) null else n to p.coerceIn(50, 20_000)
        }.distinctBy { it.first.lowercase() }.take(10)
    }
}
