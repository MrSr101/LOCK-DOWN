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

    /** Tempo máximo de uma pergunta (todas as tentativas juntas): nunca fica preso em "…". */
    private const val DEADLINE_MS = 45_000L

    /** Erros passageiros do lado da Google (sobrecarga): vale a pena tentar outra vez. */
    private fun busy(code: Int) = code == 500 || code == 502 || code == 503 || code == 504

    /** Faz o pedido (chamar fora da linha principal). [body] no formato generateContent. */
    fun call(ctx: Context, body: JSONObject): Reply {
        val p = Prefs(ctx)
        val key = p.geminiKey
        if (key.isBlank()) return Reply(null, "Falta a chave Gemini (Definições › Assistente).")
        val known = p.geminiModel
        val models = listOfNotNull(known) + MODELS.filter { it != known }
        val bytes = body.toString().toByteArray()
        val until = System.currentTimeMillis() + DEADLINE_MS
        var last: String? = null
        for (m in models) {
            // Chave no cabeçalho; se a Google recusar o tipo de chave (as novas "AQ."), tenta como ?key=.
            // Erro passageiro (503): espera um pouco e tenta outra vez, depois passa ao modelo seguinte.
            var inUrl = false
            var attempt = 0
            while (true) {
                val left = until - System.currentTimeMillis()
                if (left < 3_000) return Reply(null, last ?: "O Gemini demorou demasiado a responder. Tenta outra vez.")
                val r = once(m, key, inUrl, bytes, left)
                when {
                    r.code == 200 && r.content != null -> { p.geminiModel = m; return Reply(r.content, null) }
                    r.code == 200 -> return Reply(null, "O Gemini não deu resposta. Tenta dizer de outra maneira.")
                    r.code == 404 -> break // este modelo já não existe: tenta o seguinte
                    r.code == 429 -> return Reply(null, "Chegaste ao limite grátis do Gemini por agora. Tenta daqui a um bocado.")
                    r.code in 400..403 && r.keyProblem && !inUrl -> { inUrl = true; continue }
                    r.code in 400..403 && r.keyProblem -> return Reply(null,
                        "A Google não aceitou a chave (erro ${r.code}). As chaves novas que começam por \"AQ.\" às vezes " +
                            "demoram uns minutos a funcionar: espera um bocado ou cria outra em aistudio.google.com/apikey " +
                            "e cola-a em Definições › Assistente.")
                    r.code in 400..403 -> return Reply(null, "O Gemini recusou o pedido (erro ${r.code}).")
                    r.code == -1 -> return Reply(null, "Sem internet.")
                    r.code == -2 -> { last = "O Gemini demorou demasiado a responder. Tenta outra vez."; break }
                    busy(r.code) && attempt < 1 -> { attempt++; Thread.sleep(1_500) }
                    busy(r.code) -> { last = "O Gemini está sobrecarregado agora (erro ${r.code}). Tenta daqui a um minuto."; break }
                    else -> return Reply(null, "O Gemini não respondeu (erro ${r.code}). Tenta outra vez.")
                }
            }
        }
        return Reply(null, last ?: "Nenhum modelo do Gemini respondeu.")
    }

    /** Resultado de um pedido: código HTTP (-1 sem internet, -2 demorou demasiado), conteúdo e se o erro é da chave. */
    private class Raw(val code: Int, val content: JSONObject? = null, val keyProblem: Boolean = false)

    private fun once(model: String, key: String, keyInUrl: Boolean, bytes: ByteArray, leftMs: Long): Raw {
        val q = if (keyInUrl) "?key=" + java.net.URLEncoder.encode(key, "UTF-8") else ""
        val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent$q")
            .openConnection() as HttpURLConnection
        return try {
            c.connectTimeout = 10_000
            c.readTimeout = leftMs.coerceIn(3_000L, 30_000L).toInt()
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            if (!keyInUrl) c.setRequestProperty("x-goog-api-key", key)
            c.outputStream.use { it.write(bytes) }
            val code = c.responseCode
            if (code != 200) {
                val err = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
                val keyProblem = code == 401 || listOf("API key", "API_KEY", "ACCESS_TOKEN_TYPE_UNSUPPORTED", "UNAUTHENTICATED")
                    .any { err.contains(it, ignoreCase = true) }
                return Raw(code, keyProblem = keyProblem)
            }
            val o = JSONObject(c.inputStream.bufferedReader().readText())
            Raw(200, o.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content"))
        } catch (_: java.net.SocketTimeoutException) {
            Raw(-2)
        } catch (_: java.io.IOException) {
            Raw(-1)
        } catch (_: Exception) {
            Raw(200, null)
        } finally {
            c.disconnect()
        }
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
