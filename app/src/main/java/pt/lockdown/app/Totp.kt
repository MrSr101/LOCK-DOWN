package pt.lockdown.app

import java.net.URLEncoder
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Códigos de emergência que só a pessoa de confiança tem: o mesmo método do Google Authenticator
 * (TOTP, RFC 6238: 6 números, mudam a cada 30 s). O segredo passa para o telemóvel dela uma vez,
 * por QR, e o LOCK Down nunca o volta a mostrar.
 */
object Totp {
    const val STEP_S = 30L
    const val DIGITS = 6
    /** Aceita códigos até 3 passos para trás (90 s: o tempo de ela to dizer ao telefone) e 1 para a frente. */
    const val BACK = 3
    const val AHEAD = 1

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun base32(bytes: ByteArray): String {
        val sb = StringBuilder()
        var buf = 0
        var bits = 0
        for (b in bytes) {
            buf = (buf shl 8) or (b.toInt() and 0xff)
            bits += 8
            while (bits >= 5) { sb.append(ALPHABET[(buf shr (bits - 5)) and 31]); bits -= 5 }
        }
        if (bits > 0) sb.append(ALPHABET[(buf shl (5 - bits)) and 31])
        return sb.toString()
    }

    fun unbase32(s: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var buf = 0
        var bits = 0
        for (c in s.uppercase()) {
            val v = ALPHABET.indexOf(c)
            if (v < 0) continue // espaços, "=" e traços
            buf = (buf shl 5) or v
            bits += 5
            if (bits >= 8) { out.write((buf shr (bits - 8)) and 0xff); bits -= 8 }
        }
        return out.toByteArray()
    }

    fun newSecret(): String = base32(ByteArray(20).also { java.security.SecureRandom().nextBytes(it) })

    fun counter(timeMs: Long) = Math.floorDiv(timeMs / 1000L, STEP_S)

    /** HOTP (RFC 4226) com HMAC-SHA1, como o Google Authenticator. */
    fun code(secret: String, counter: Long): String {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(unbase32(secret), "HmacSHA1"))
        val h = mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array())
        val o = h[h.size - 1].toInt() and 0x0f
        val bin = ((h[o].toInt() and 0x7f) shl 24) or ((h[o + 1].toInt() and 0xff) shl 16) or
            ((h[o + 2].toInt() and 0xff) shl 8) or (h[o + 3].toInt() and 0xff)
        return (bin % 1_000_000).toString().padStart(DIGITS, '0')
    }

    /**
     * Devolve o passo do código, se for válido agora e ainda não tiver sido usado (cada código serve uma vez:
     * tem de ser de um passo depois de [lastUsed]); senão null.
     */
    fun check(secret: String, typed: String, timeMs: Long, lastUsed: Long): Long? {
        val code = typed.filter { it.isDigit() }
        if (code.length != DIGITS) return null
        val now = counter(timeMs)
        for (c in (now - BACK)..(now + AHEAD)) {
            if (c > lastUsed && code(secret, c) == code) return c
        }
        return null
    }

    /** Endereço que o autenticador lê no QR. */
    fun uri(secret: String, label: String = "Emergência"): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        return "otpauth://totp/${enc("LOCK Down")}:${enc(label)}?secret=$secret&issuer=${enc("LOCK Down")}" +
            "&algorithm=SHA1&digits=$DIGITS&period=$STEP_S"
    }

    /** Segredo em grupos de 4 letras, para escrever à mão no autenticador. */
    fun pretty(secret: String) = secret.chunked(4).joinToString(" ")
}
