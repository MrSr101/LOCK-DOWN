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
