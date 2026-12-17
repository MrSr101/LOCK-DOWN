package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TotpTest {
    // RFC 6238, apêndice B (SHA1, segredo "12345678901234567890"), com 6 números
    private val secret = Totp.base32("12345678901234567890".toByteArray())

    @Test fun rfcVectors() {
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", secret)
        assertEquals("287082", Totp.code(secret, Totp.counter(59_000L)))
        assertEquals("081804", Totp.code(secret, Totp.counter(1_111_111_109_000L)))
        assertEquals("005924", Totp.code(secret, Totp.counter(1_234_567_890_000L)))
        assertEquals("279037", Totp.code(secret, Totp.counter(2_000_000_000_000L)))
    }

    @Test fun base32RoundTrip() {
        val s = Totp.newSecret()
        assertEquals(32, s.length)
        assertEquals(s, Totp.base32(Totp.unbase32(s)))
        assertEquals(s, Totp.base32(Totp.unbase32(Totp.pretty(s).lowercase())))
    }

    @Test fun checkWindowAndReplay() {
        val t = 1_700_000_000_000L
        val now = Totp.counter(t)
        val code = Totp.code(secret, now)
        assertEquals(now, Totp.check(secret, code, t, -1))
        assertEquals(now, Totp.check(secret, "${code.take(3)} ${code.drop(3)}", t, -1))
        // dito há 90 s ainda vale; há 3 min já não
        assertEquals(now, Totp.check(secret, code, t + 90_000L, -1))
        assertNull(Totp.check(secret, code, t + 180_000L, -1))
        // cada código só serve uma vez
        assertNull(Totp.check(secret, code, t, now))
        assertNull(Totp.check(secret, "12345", t, -1))
        assertTrue(Totp.uri(secret).startsWith("otpauth://totp/LOCK%20Down:Emerg%C3%AAncia?secret=$secret&issuer=LOCK%20Down"))
    }
}
