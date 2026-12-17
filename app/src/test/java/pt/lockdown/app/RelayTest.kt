package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RelayTest {
    @Test fun pairingCode() {
        val p = Relay.newPairing()
        assertEquals(26, p.channel.length)
        val back = Relay.parse(p.code)
        assertNotNull(back)
        assertEquals(p.channel, back!!.channel)
        assertEquals(p.key.toList(), back.key.toList())
        assertNull(Relay.parse("ld2:abc:xyz"))
        assertEquals("mzxw6ytboi", Relay.base32("foobar".toByteArray()))
    }

    @Test fun sealAndOpen() {
        val p = Relay.newPairing()
        val other = Relay.newPairing()
        val msg = """{"v":1,"tipo":"ping","disp":"Tablet"}"""
        val s = Relay.seal(p.key, msg)
        assertEquals(msg, Relay.open(p.key, s))
        assertNull(Relay.open(other.key, s)) // chave de outra pessoa: ignorado
        assertNull(Relay.open(p.key, "lixo"))
        assertEquals(Links.ACCEPTED, Relay.replyState(Links.LIMIT))
        assertEquals(Links.INVALID, Relay.replyState(Links.OFF))
    }
}
