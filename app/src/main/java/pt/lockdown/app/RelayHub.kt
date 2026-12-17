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

    /** Lê as mensagens novas do canal e trata-as. Chamar fora da linha principal. Devolve os pontos dados. */
    fun poll(ctx: Context): Int {
        val pair = pairing(ctx) ?: return 0
        if (busy) return 0
        busy = true
        var pts = 0
        try {
            val p = sp(ctx)
            val since = p.getString("ultimo", null) ?: (pairedAt(ctx) / 1000L).toString()
            val url = "${Relay.HOST}/${pair.channel}/json?poll=1&since=${URLEncoder.encode(since, "UTF-8")}"
            val c = URL(url).openConnection() as HttpURLConnection
            val lines = try {
                c.connectTimeout = 15_000; c.readTimeout = 30_000
                if (c.responseCode != 200) return 0
                c.inputStream.bufferedReader().readLines()
            } finally { c.disconnect() }
            p.edit().putLong("verificado", System.currentTimeMillis()).apply()
            for (line in lines) {
                val m = runCatching { JSONObject(line) }.getOrNull() ?: continue
                val id = m.optString("id")
                if (m.optString("event") == "message") pts += handle(ctx, pair, m.optString("message"))
                if (id.isNotEmpty()) p.edit().putString("ultimo", id).apply()
            }
        } catch (_: Exception) {
        } finally { busy = false }
        return pts
    }

    /** Uma mensagem do canal: viagem ou ping. O que não decifrar com a chave é ignorado. */
    private fun handle(ctx: Context, pair: Relay.Pairing, sealed: String): Int {
        val text = Relay.open(pair.key, sealed) ?: return 0
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return 0
        if (o.optInt("v") != 1) return 0
        val device = clean(o.optString("disp"))
        val pkg = PKG_PREFIX + device
        val now = System.currentTimeMillis()
        seen(ctx, device, now)
        if (o.optString("tipo") == "ping") {
            send(ctx, pair, JSONObject().put("v", 1).put("tipo", "estado")
                .put("estado", if (LinkHub.remoteOff(ctx, pkg)) "desligada" else "ligada"))
            return 0
        }
        val start = o.optLong("inicio")
        val end = o.optLong("fim")
        val minutes = if (o.has("minutos")) o.optInt("minutos") else ((end - start) / 60_000L).toInt()
        val km = if (o.has("km")) o.optDouble("km") else null
        val r = LinkReport(pkg, o.optString("id"), o.optString("tipo"), start, end, minutes, km)
        val (status, pts) = LinkHub.reportRemote(ctx, device, r, pairedAt(ctx))
        send(ctx, pair, JSONObject().put("v", 1).put("id", r.id).put("estado", Relay.replyState(status)).put("pontos", pts))
        return pts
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
