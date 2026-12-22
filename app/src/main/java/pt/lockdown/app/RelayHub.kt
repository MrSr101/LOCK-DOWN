package pt.lockdown.app

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Lado Android da ligação "ld1" (ver [Relay]): guarda a chave e o canal em privado, lê o canal no ntfy.sh
 * ao abrir a app e de 15 em 15 min, dá os pontos e responde no canal "-r" para o outro dispositivo
 * tirar a viagem da fila.
 */
object RelayHub {
    const val PKG_PREFIX = "remoto:"
    private const val FILE = "relay"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** O emparelhamento atual (cria um na primeira vez que pedes o código). */
    fun pairing(ctx: Context, create: Boolean = false): Relay.Pairing? {
        val p = sp(ctx)
        val ch = p.getString("canal", null)
        val key = p.getString("chave", null)?.let { Relay.decodeKey(it) }
        if (ch != null && key != null) return Relay.Pairing(ch, key)
        if (!create) return null
        return reset(ctx)
    }

    /** Canal e chave novos: os dispositivos antigos deixam logo de conseguir dar pontos. */
    fun reset(ctx: Context): Relay.Pairing {
        val n = Relay.newPairing()
        sp(ctx).edit()
            .putString("canal", n.channel)
            .putString("chave", Relay.encodeKey(n.key))
            .putLong("desde", System.currentTimeMillis())
            .remove("ultimo").remove("dispositivos")
            .commit()
        LinkHub.removeRemotes(ctx)
        return n
    }

    fun pairedAt(ctx: Context) = sp(ctx).getLong("desde", 0L)

    /** Última vez que o canal respondeu (para o "Está tudo a funcionar?"). */
    fun lastPoll(ctx: Context) = sp(ctx).getLong("verificado", 0L)

    /** Dispositivos que já mandaram alguma coisa: nome → última vez. */
    fun devices(ctx: Context): List<Pair<String, Long>> =
        (sp(ctx).getString("dispositivos", "") ?: "").split('\n').mapNotNull { l ->
            val i = l.lastIndexOf('|')
            if (i <= 0) null else l.substring(i + 1).toLongOrNull()?.let { l.substring(0, i) to it }
        }.sortedByDescending { it.second }

    private fun seen(ctx: Context, device: String, at: Long) {
        val list = devices(ctx).filter { it.first != device } + (device to at)
        sp(ctx).edit().putString("dispositivos", list.takeLast(20).joinToString("\n") { "${it.first}|${it.second}" }).apply()
    }

    private fun clean(s: String) = s.replace('|', ' ').replace('\n', ' ').trim().take(40).ifEmpty { "Outro dispositivo" }

    @Volatile private var busy = false

    /** Resultado de uma verificação do canal (para Definições › Outros dispositivos). */
    data class Check(val at: Long, val http: Int, val messages: Int, val opened: Int, val error: String?,
                     val points: Int = 0, val fromStart: Boolean = false, val notes: List<String> = emptyList()) {
        fun text(): String {
            val hm = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
            val net = if (http > 0) "HTTP $http" else "sem ligação"
            val msg = if (messages == 1) "1 mensagem" else "$messages mensagens"
            val ok = if (opened == 1) "1 decifrada" else "$opened decifradas"
            return "Última verificação: $hm · $net · $msg · $ok" +
                (if (fromStart) " (desde o início)" else "") + "\n" + result() + (error?.let { "\nErro: $it" } ?: "")
        }

        /** "+150 pontos" e o que veio em cada mensagem (pedido do David, 18 dez: dizer quantos pontos recebeu). */
        fun result(): String {
            val head = if (points > 0) "Recebeste +$points pontos" else "0 pontos novos"
            return if (notes.isEmpty()) head else "$head: ${notes.groupingBy { it }.eachCount()
                .entries.joinToString(" · ") { (n, c) -> if (c > 1) "$c× $n" else n }}"
        }
    }

    fun lastCheck(ctx: Context): Check? {
        val p = sp(ctx)
        val at = p.getLong("diagEm", 0L).takeIf { it > 0 } ?: return null
        return Check(at, p.getInt("diagHttp", 0), p.getInt("diagLinhas", 0), p.getInt("diagOk", 0),
            p.getString("diagErro", null), p.getInt("diagPontos", 0), p.getBoolean("diagTudo", false),
            (p.getString("diagNotas", "") ?: "").split('\n').filter { it.isNotEmpty() })
    }

    /** Lê as mensagens novas do canal e trata-as. Chamar fora da linha principal. Devolve os pontos dados. */
    // (de férias ou em modo anónimo espera: as mensagens ficam no canal e contam depois)
    fun poll(ctx: Context): Int = if (Prefs(ctx).pointsFrozen) 0 else check(ctx)?.points ?: 0

    /**
     * Verifica o canal agora e guarda o resultado. Se nada decifrar, tenta outra vez com since=all (recupera
     * um "ultimo" estragado). Mensagens já tratadas (ids em "vistos") não contam duas vezes.
     * Null se não houver ligação ou já estiver a verificar. Chamar fora da linha principal.
     */
    fun check(ctx: Context): Check? {
        val pair = pairing(ctx) ?: return null
        if (busy) return null
        busy = true
        try {
            val p = sp(ctx)
            val since = p.getString("ultimo", null) ?: (pairedAt(ctx) / 1000L).toString()
            var r = fetch(ctx, pair, since)
            if (r.opened == 0) {
                val all = fetch(ctx, pair, "all")
                r = all.copy(points = r.points + all.points, fromStart = true,
                    error = all.error ?: r.error, messages = maxOf(all.messages, r.messages), notes = r.notes + all.notes)
            }
            p.edit().putLong("diagEm", r.at).putInt("diagHttp", r.http).putInt("diagLinhas", r.messages)
                .putInt("diagOk", r.opened).putString("diagErro", r.error).putBoolean("diagTudo", r.fromStart)
                .putInt("diagPontos", r.points).putString("diagNotas", r.notes.takeLast(20).joinToString("\n")).apply()
            return r
        } finally { busy = false }
    }

    private fun fetch(ctx: Context, pair: Relay.Pairing, since: String): Check {
        val p = sp(ctx)
        var http = 0; var messages = 0; var opened = 0; var pts = 0
        val notes = mutableListOf<String>()
        return try {
            val url = "${Relay.HOST}/${pair.channel}/json?poll=1&since=${URLEncoder.encode(since, "UTF-8")}"
            val c = URL(url).openConnection() as HttpURLConnection
            val lines = try {
                c.connectTimeout = 15_000; c.readTimeout = 30_000
                http = c.responseCode
                if (http != 200) {
                    val body = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
                    return Check(System.currentTimeMillis(), http, 0, 0, body.trim().take(120).ifEmpty { null })
                }
                c.inputStream.bufferedReader().readLines()
            } finally { c.disconnect() }
            p.edit().putLong("verificado", System.currentTimeMillis()).apply()
            val seenIds = (p.getString("vistos", "") ?: "").split('\n').filter { it.isNotEmpty() }.toMutableList()
            for (line in lines) {
                val m = runCatching { JSONObject(line) }.getOrNull() ?: continue
                if (m.optString("event") != "message") continue
                messages++
                val id = m.optString("id")
                val text = Relay.open(pair.key, m.optString("message"))
                if (text != null) {
                    opened++
                    if (id.isEmpty() || id !in seenIds) {
                        val (got, note) = handle(ctx, pair, text)
                        pts += got
                        note?.let { notes += it }
                        if (id.isNotEmpty()) seenIds += id
                    } else notes += "já tratada antes"

                }
                if (id.isNotEmpty()) p.edit().putString("ultimo", id).apply()
            }
            p.edit().putString("vistos", seenIds.takeLast(100).joinToString("\n")).apply()
            Check(System.currentTimeMillis(), http, messages, opened, null, pts, notes = notes)
        } catch (e: Exception) {
            Check(System.currentTimeMillis(), http, messages, opened, "${e.javaClass.simpleName}: ${e.message ?: ""}".take(120), pts, notes = notes)
        }
    }

    /**
     * Uma mensagem já decifrada: viagem ou ping. O que não for do formato v1 é ignorado.
     * Devolve os pontos e uma nota curta para o diagnóstico. Avisa sempre com uma notificação:
     * com pontos (LinkHub já avisa), sem pontos (e porquê) e o teste de ligação.
     */
    private fun handle(ctx: Context, pair: Relay.Pairing, text: String): Pair<Int, String?> {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return 0 to "formato desconhecido"
        if (o.optInt("v") != 1) return 0 to "formato desconhecido"
        val device = clean(o.optString("disp"))
        val pkg = PKG_PREFIX + device
        val now = System.currentTimeMillis()
        seen(ctx, device, now)
        if (o.optString("tipo") == "ping") {
            val off = LinkHub.remoteOff(ctx, pkg)
            send(ctx, pair, JSONObject().put("v", 1).put("tipo", "estado").put("estado", if (off) "desligada" else "ligada"))
            Notify.points(ctx, "🔗 Teste de $device recebido",
                if (off) "Está desligado em Definições › Ligações: liga-o para receberes pontos." else "A ligação funciona. As viagens dão pontos.")
            return 0 to "teste de ligação"
        }
        val start = o.optLong("inicio")
        val end = o.optLong("fim")
        val minutes = if (o.has("minutos")) o.optInt("minutos") else ((end - start) / 60_000L).toInt()
        val km = if (o.has("km")) o.optDouble("km") else null
        val r = LinkReport(pkg, o.optString("id"), o.optString("tipo"), start, end, minutes, km)
        val (status, pts) = LinkHub.reportRemote(ctx, device, r, pairedAt(ctx))
        send(ctx, pair, JSONObject().put("v", 1).put("id", r.id).put("estado", Relay.replyState(status)).put("pontos", pts))
        val t = Links.type(r.type)
        val what = "${t?.name ?: "atividade"} de ${r.minutes} min"
        if (pts > 0) return pts to "$what: +$pts"
        val why = when (status) {
            Links.REPEATED -> "já tinha contado este tempo"
            Links.LIMIT -> "já chegaste ao máximo de hoje para isto"
            Links.ACCEPTED -> Prefs.FROZEN
            Links.OFF -> "$device está desligado em Definições › Ligações"
            else -> Links.problem(r, now) ?: "é de antes de ligares os dois"
        }
        Notify.points(ctx, "${t?.emoji ?: "🔗"} ${t?.name ?: "Atividade"}: ${r.minutes} min ($device)", "0 pontos: $why.")
        return 0 to "$what: 0 ($why)"
    }

    private fun send(ctx: Context, pair: Relay.Pairing, body: JSONObject) {
        try {
            val c = URL("${Relay.HOST}/${pair.replyChannel}").openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15_000; c.readTimeout = 30_000
                c.requestMethod = "POST"
                c.doOutput = true
                c.outputStream.use { it.write(Relay.seal(pair.key, body.toString()).toByteArray()) }
                c.responseCode
            } finally { c.disconnect() }
        } catch (_: Exception) {}
    }
}
