package pt.lockdown.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebTest {
    /** Pergunta de DNS "www.instagram.com", tipo A. */
    private fun query(name: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(0x12, 0x34, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0))
        for (l in name.split('.')) { out.write(l.length); out.write(l.toByteArray()) }
        out.write(byteArrayOf(0, 0, 1, 0, 1))
        return out.toByteArray()
    }

    @Test
    fun leONomeERespondeQueNaoExiste() {
        val q = query("www.Instagram.com")
        assertEquals("www.instagram.com", Dns.name(q))
        val r = Dns.nxdomain(q)
        assertEquals(q.size, r.size)
        assertEquals(0x12, r[0].toInt()); assertEquals(0x34, r[1].toInt())
        assertTrue(r[2].toInt() and 0x80 != 0)          // é resposta
        assertEquals(3, r[3].toInt() and 0x0F)          // NXDOMAIN
        assertEquals(1, r[5].toInt())                   // mantém a pergunta
    }

    @Test
    fun baixaOTtl() {
        val q = query("instagram.com")
        // resposta com 1 A (ponteiro para o nome), TTL 300
        val ans = byteArrayOf(0xC0.toByte(), 12, 0, 1, 0, 1, 0, 0, 1, 0x2C, 0, 4, 1, 2, 3, 4)
        val resp = q.copyOf() + ans
        resp[2] = 0x81.toByte(); resp[3] = 0x80.toByte(); resp[7] = 1
        val r = Dns.capTtl(resp, 5)
        val i = q.size + 6
        assertArrayEquals(byteArrayOf(0, 0, 0, 5), r.copyOfRange(i, i + 4))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), r.copyOfRange(r.size - 4, r.size))
    }

    @Test
    fun pacoteUdpIdaEVolta() {
        val payload = query("tiktok.com")
        val pkt = Packets.build(byteArrayOf(10, 0, 0, 5), byteArrayOf(10, 111, 222.toByte(), 2), 40000, 53, payload)
        val u = Packets.parse(pkt, pkt.size)
        assertNotNull(u)
        assertEquals(40000, u!!.srcPort); assertEquals(53, u.dstPort)
        assertArrayEquals(payload, u.payload)
        // soma de verificação do cabeçalho IP certa (somar tudo dá 0xFFFF)
        var s = 0L
        for (k in 0 until 20 step 2) s += ((pkt[k].toInt() and 0xFF) shl 8) or (pkt[k + 1].toInt() and 0xFF)
        while (s ushr 16 != 0L) s = (s and 0xFFFF) + (s ushr 16)
        assertEquals(0xFFFF, s.toInt())
    }

    @Test
    fun soFechaNoNavegadorEDasAppsBloqueadas() {
        val d = WebRules.domainsFor(setOf("com.instagram.android"))
        assertTrue(WebRules.block("www.instagram.com", true, d))
        assertTrue(WebRules.block("scontent.cdninstagram.com", true, d))
        assertFalse(WebRules.block("www.instagram.com", false, d))  // a app (fora do navegador) funciona
        assertFalse(WebRules.block("facebook.com", true, d))          // o Facebook não está na lista
        assertFalse(WebRules.block("notinstagram.com", true, d))
        assertTrue(WebRules.block("dns.google", true, d))             // DNS seguro do navegador
        assertFalse(WebRules.block("google.com", true, d))
    }
}
