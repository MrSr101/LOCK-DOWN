package pt.lockdown.app

/**
 * O mínimo de DNS e de IPv4/UDP para o bloqueio de sites: a VPN do telemóvel só recebe as perguntas de DNS
 * ("qual é o endereço de instagram.com?") e responde "não existe" quando um navegador está à frente.
 * Tudo o resto vai para o DNS normal da rede. Nenhum outro tráfego passa pela app.
 */
object Dns {
    private fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)

    /** O nome perguntado (em minúsculas), ou null se a mensagem não for uma pergunta simples. */
    fun name(msg: ByteArray): String? {
        if (msg.size < 17 || u16(msg, 4) < 1) return null
        val sb = StringBuilder()
        var i = 12
        while (i < msg.size) {
            val l = msg[i].toInt() and 0xFF
            if (l == 0) return sb.toString().lowercase()
            if (l and 0xC0 != 0 || i + 1 + l > msg.size || sb.length > 253) return null
            if (sb.isNotEmpty()) sb.append('.')
            sb.append(String(msg, i + 1, l, Charsets.US_ASCII))
            i += 1 + l
        }
        return null
    }

    private fun skipName(msg: ByteArray, start: Int): Int? {
        var i = start
        while (i < msg.size) {
            val l = msg[i].toInt() and 0xFF
            if (l == 0) return i + 1
            if (l and 0xC0 == 0xC0) return i + 2
            if (l and 0xC0 != 0) return null
            i += 1 + l
        }
        return null
    }

    /** Onde acaba a secção das perguntas. */
    fun questionEnd(msg: ByteArray): Int? {
        if (msg.size < 12) return null
        var i = 12
        repeat(u16(msg, 4)) { i = (skipName(msg, i) ?: return null) + 4 }
        return if (i <= msg.size) i else null
    }

    /** Resposta "esse nome não existe" (NXDOMAIN) à pergunta [q]. */
    fun nxdomain(q: ByteArray): ByteArray {
        val end = questionEnd(q) ?: 12
        val r = q.copyOf(maxOf(end, 12))
        r[2] = (0x80 or (q[2].toInt() and 0x79)).toByte() // resposta, mesmo tipo de pergunta, recursão pedida
        r[3] = (0x80 or 3).toByte()                          // recursão disponível, "não existe"
        if (end <= 12) { r[4] = 0; r[5] = 0 }
        for (k in 6..11) r[k] = 0
        return r
    }

    /** Baixa o tempo de cache das respostas para [max] segundos (para não ficarem guardadas para o navegador). */
    fun capTtl(msg: ByteArray, max: Int): ByteArray {
        val r = msg.copyOf()
        var i = questionEnd(r) ?: return msg
        val n = u16(r, 6) + u16(r, 8) + u16(r, 10)
        repeat(n) {
            i = skipName(r, i) ?: return msg
            if (i + 10 > r.size) return msg
            val type = u16(r, i)
            if (type != 41) { // 41 = OPT, não tem TTL
                val ttl = ((r[i + 4].toLong() and 0xFF) shl 24) or ((r[i + 5].toLong() and 0xFF) shl 16) or
                    ((r[i + 6].toLong() and 0xFF) shl 8) or (r[i + 7].toLong() and 0xFF)
                if (ttl > max) {
                    r[i + 4] = (max ushr 24).toByte(); r[i + 5] = (max ushr 16).toByte()
                    r[i + 6] = (max ushr 8).toByte(); r[i + 7] = max.toByte()
                }
            }
            i += 10 + u16(r, i + 8)
            if (i > r.size) return msg
        }
        return r
    }
}

/** Pacotes IPv4 com UDP (só o que a VPN de DNS precisa). */
object Packets {
    class Udp(val src: ByteArray, val dst: ByteArray, val srcPort: Int, val dstPort: Int, val payload: ByteArray)

    private fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
    private fun put16(b: ByteArray, i: Int, v: Int) { b[i] = (v ushr 8).toByte(); b[i + 1] = v.toByte() }

    fun parse(p: ByteArray, len: Int): Udp? {
        if (len < 28 || (p[0].toInt() ushr 4) and 0xF != 4 || p[9].toInt() != 17) return null
        val ihl = (p[0].toInt() and 0xF) * 4
        val total = minOf(u16(p, 2), len)
        if (ihl < 20 || ihl + 8 > total) return null
        val size = minOf(u16(p, ihl + 4), total - ihl) - 8
        if (size <= 0) return null
        return Udp(p.copyOfRange(12, 16), p.copyOfRange(16, 20), u16(p, ihl), u16(p, ihl + 2),
            p.copyOfRange(ihl + 8, ihl + 8 + size))
    }

    private fun sum(b: ByteArray, off: Int, len: Int, start: Long = 0L): Long {
        var s = start
        var i = off
        while (i < off + len - 1) { s += u16(b, i); i += 2 }
        if (len % 2 == 1) s += (b[off + len - 1].toLong() and 0xFF) shl 8
        return s
    }

    private fun fold(s0: Long): Int {
        var s = s0
        while (s ushr 16 != 0L) s = (s and 0xFFFF) + (s ushr 16)
        return (s.inv() and 0xFFFF).toInt()
    }

    fun build(src: ByteArray, dst: ByteArray, srcPort: Int, dstPort: Int, payload: ByteArray): ByteArray {
        val total = 28 + payload.size
        val b = ByteArray(total)
        b[0] = 0x45; put16(b, 2, total); b[6] = 0x40; b[8] = 64; b[9] = 17
        System.arraycopy(src, 0, b, 12, 4); System.arraycopy(dst, 0, b, 16, 4)
        put16(b, 10, fold(sum(b, 0, 20)))
        put16(b, 20, srcPort); put16(b, 22, dstPort); put16(b, 24, 8 + payload.size)
        System.arraycopy(payload, 0, b, 28, payload.size)
        // soma do UDP com o pseudo-cabeçalho (origem, destino, protocolo, tamanho)
        var s = sum(b, 12, 8) + 17 + (8 + payload.size)
        s = sum(b, 20, 8 + payload.size, s)
        val c = fold(s)
        put16(b, 26, if (c == 0) 0xFFFF else c)
        return b
    }
}

/** Que sites fechar no navegador: os das apps que tens na lista de bloqueadas. */
object WebRules {
    private val INSTAGRAM = listOf("instagram.com", "cdninstagram.com", "instagr.am", "ig.me")
    private val FACEBOOK = listOf("facebook.com", "fb.com", "fb.me", "fb.watch")
    private val TIKTOK = listOf("tiktok.com", "tiktokv.com", "tiktokcdn.com", "tiktokcdn-us.com", "musical.ly", "vm.tiktok.com")

    val DOMAINS: Map<String, List<String>> = mapOf(
        "com.instagram.android" to INSTAGRAM,
        "com.instagram.lite" to INSTAGRAM,
        "com.facebook.katana" to FACEBOOK,
        "com.facebook.lite" to FACEBOOK,
        "com.zhiliaoapp.musically" to TIKTOK,
        "com.zhiliaoapp.musically.go" to TIKTOK,
        "com.ss.android.ugc.trill" to TIKTOK,
    )

    /** DNS seguro dos navegadores (davam a volta ao bloqueio): fechado enquanto um navegador está à frente. */
    val SECURE_DNS = setOf("dns.google", "dns.google.com", "cloudflare-dns.com", "mozilla.cloudflare-dns.com",
        "chrome.cloudflare-dns.com", "one.one.one.one", "dns.quad9.net", "doh.opendns.com", "dns.nextdns.io",
        "dns.adguard-dns.com", "dns.adguard.com", "doh.cleanbrowsing.org", "dns.mullvad.net", "doh.dns.sb")

    /** Navegadores conhecidos (a app junta os que encontrar no telemóvel). */
    val BROWSERS = setOf("com.android.chrome", "com.chrome.beta", "com.sec.android.app.sbrowser", "org.mozilla.firefox",
        "org.mozilla.focus", "com.opera.browser", "com.opera.mini.native", "com.brave.browser", "com.microsoft.emmx",
        "com.duckduckgo.mobile.android", "com.kiwibrowser.browser", "com.vivaldi.browser", "com.google.android.googlequicksearchbox")

    fun domainsFor(blocked: Set<String>): Set<String> = blocked.flatMap { DOMAINS[it] ?: emptyList() }.toSet()

    fun matches(name: String, domains: Set<String>) = domains.any { name == it || name.endsWith(".$it") }

    /** Fecha este nome agora? Só com um navegador à frente, e só os sites das apps bloqueadas (e o DNS seguro). */
    fun block(name: String, browserFront: Boolean, domains: Set<String>) =
        browserFront && (matches(name, domains) || matches(name, SECURE_DNS))
}
