package pt.lockdown.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Gemini (Google) com a chave grátis do David, guardada só no telemóvel. Usado para verificar os resumos
 * da leitura e pelo assistente. Os nomes dos modelos mudam: tenta vários e lembra-se do que funcionou.
 */
object Gemini {
    private val MODELS = listOf("gemini-flash-latest", "gemini-flash-lite-latest", "gemini-2.5-flash", "gemini-2.0-flash")
    const val KEY_URL = "https://aistudio.google.com/apikey"

    class Reply(val content: JSONObject?, val error: String?)

    fun ready(ctx: Context) = Prefs(ctx).geminiKey.isNotBlank()

    /** Faz o pedido (chamar fora da linha principal). [body] no formato generateContent. */
    fun call(ctx: Context, body: JSONObject): Reply {
        val p = Prefs(ctx)
        val key = p.geminiKey
        if (key.isBlank()) return Reply(null, "Falta a chave Gemini (Definições › Assistente).")
        val known = p.geminiModel
        val models = listOfNotNull(known) + MODELS.filter { it != known }
        val bytes = body.toString().toByteArray()
        for (m in models) {
            val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent")
                .openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15_000
                c.readTimeout = 60_000
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("x-goog-api-key", key)
                c.outputStream.use { it.write(bytes) }
                val code = c.responseCode
                if (code == 404) continue // este modelo já não existe: tenta o seguinte
                if (code == 429) return Reply(null, "Chegaste ao limite grátis do Gemini por agora. Tenta daqui a um bocado.")
                if (code in 400..403) {
                    val err = c.errorStream?.bufferedReader()?.readText().orEmpty()
                    return Reply(null, if (err.contains("API key", ignoreCase = true) || err.contains("API_KEY"))
                        "A chave Gemini não é válida. Confirma-a em Definições › Assistente." else "O Gemini recusou o pedido.")
                }
                if (code != 200) return Reply(null, "O Gemini não respondeu (erro $code). Tenta outra vez.")
                val o = JSONObject(c.inputStream.bufferedReader().readText())
                val content = o.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")
                    ?: return Reply(null, "O Gemini não deu resposta. Tenta dizer de outra maneira.")
                p.geminiModel = m
                return Reply(content, null)
            } catch (_: java.io.IOException) {
                return Reply(null, "Sem internet.")
            } catch (_: Exception) {
                return Reply(null, "Resposta estranha do Gemini. Tenta outra vez.")
            } finally {
                c.disconnect()
            }
        }
        return Reply(null, "Nenhum modelo do Gemini respondeu.")
    }

    /** Texto todo de uma resposta. */
    fun text(content: JSONObject): String {
        val parts = content.optJSONArray("parts") ?: return ""
        return (0 until parts.length()).mapNotNull { parts.optJSONObject(it)?.optString("text")?.takeIf { t -> t.isNotBlank() } }
            .joinToString("\n").trim()
    }

    fun userText(text: String): JSONObject =
        JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text)))
}
