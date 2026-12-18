package pt.lockdown.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * Emojis das recompensas (pedido do David, 18 dez: "faz o AI dar emojis aos meus e aos sugeridos").
 * Com a chave Gemini a IA escolhe; sem ela (ou se falhar) uso palavras-chave.
 */
object Emoji {
    /** O nome já começa com um emoji? */
    fun has(name: String): Boolean {
        val t = name.trimStart()
        if (t.isEmpty()) return false
        val cp = t.codePointAt(0)
        return Character.getType(cp) == Character.OTHER_SYMBOL.toInt() || Character.isSupplementaryCodePoint(cp) ||
            cp in 0x2190..0x2BFF
    }

    private val WORDS = listOf(
        listOf("filme", "cinema", "pipoca") to "🎬", listOf("série", "serie", "episódio", "netflix") to "📺",
        listOf("jogo", "jogar", "playstation", "consola", "game") to "🎮", listOf("pizza") to "🍕",
        listOf("hambúrguer", "hamburguer", "burger") to "🍔", listOf("sushi") to "🍣",
        listOf("comer", "jantar", "almoço", "almoco", "restaurante", "lanche") to "🍽️",
        listOf("gelado", "doce", "bolo", "chocolate", "sobremesa") to "🍦", listOf("café", "cafe") to "☕",
        listOf("livro", "ler", "banda desenhada", "manga") to "📖", listOf("música", "musica", "álbum", "album", "concerto") to "🎧",
        listOf("praia", "mar") to "🏖️", listOf("viagem", "viajar", "férias") to "✈️", listOf("mota", "moto") to "🏍️",
        listOf("carro", "conduzir") to "🚗", listOf("amigos", "sair", "festa") to "🎉", listOf("dormir", "sesta", "descansar") to "😴",
        listOf("banho", "spa") to "🛁", listOf("massagem") to "💆", listOf("roupa", "ténis", "tenis", "sapatilhas") to "👕",
        listOf("comprar", "compra", "loja") to "🛍️", listOf("passeio", "caminhada", "natureza", "parque") to "🌳",
        listOf("ginásio", "ginasio", "treino", "desporto", "futebol") to "⚽", listOf("tempo", "minutos", "telemóvel") to "⏱️",
    )

    /** Um emoji pelas palavras do nome (🎁 se nada combinar). */
    fun guess(name: String): String {
        val n = name.lowercase()
        return WORDS.firstOrNull { (keys, _) -> keys.any { it in n } }?.second ?: "🎁"
    }

    /** Pedido ao Gemini: um emoji para cada nome. */
    fun request(names: List<String>): JSONObject {
        val prompt = """
            Para cada recompensa desta lista, escolhe UM emoji que combine bem com o que está escrito.
            Responde só com JSON, uma lista na mesma ordem: [{"nome": "...", "emoji": "🎬"}]
            Lista: ${names.joinToString("; ")}
        """.trimIndent()
        return JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("temperature", 0.3))
    }

    /** Lê a resposta: nome → emoji (só os que são mesmo um emoji curto). */
    fun parse(text: String, names: List<String>): Map<String, String> {
        val t = text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val arr = runCatching { JSONArray(t) }.getOrNull() ?: return emptyMap()
        val out = mutableMapOf<String, String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val e = o.optString("emoji").trim()
            if (e.isEmpty() || e.length > 8 || !has(e)) continue
            val n = o.optString("nome").trim()
            val name = names.firstOrNull { it.equals(n, ignoreCase = true) } ?: names.getOrNull(i) ?: continue
            out[name] = e
        }
        return out
    }
}
