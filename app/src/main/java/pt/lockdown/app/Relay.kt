package pt.lockdown.app

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Ligação "ld1" a outros dispositivos do David (ex.: a Rota Curva noutro telemóvel ou num tablet na mota),
 * pelo relé grátis ntfy.sh. Tudo vai cifrado com AES-256-GCM e uma chave que só existe neste LOCK Down
 * e nos dispositivos emparelhados com o código: o que não decifrar com a chave é ignorado.
 * Formato em docs/LIGACOES.md (secção "Outros dispositivos").
 */
object Relay {
    const val PREFIX = "ld1"
    const val HOST = "https://ntfy.sh"
    private const val NONCE = 12
    private const val TAG_BITS = 128
    private val rnd = SecureRandom()
    private val b64 = Base64.getUrlEncoder().withoutPadding()
    private val unb64 = Base64.getUrlDecoder()

    data class Pairing(val channel: String, val key: ByteArray) {
        val code get() = "$PREFIX:$channel:${b64.encodeToString(key)}"
        val replyChannel get() = "$channel-r"
    }

    fun newPairing(): Pairing {
        val ch = ByteArray(16).also { rnd.nextBytes(it) }
        val key = ByteArray(32).also { rnd.nextBytes(it) }
        return Pairing(base32(ch), key)
    }

    /** Lê um código "ld1:<canal>:<chave>" (para testes e para o outro lado). */
    fun parse(code: String): Pairing? {
        val f = code.trim().split(':')
        if (f.size != 3 || f[0] != PREFIX || !f[1].matches(Regex("[a-z2-7]{26}"))) return null
        val key = runCatching { unb64.decode(f[2]) }.getOrNull() ?: return null
        return if (key.size == 32) Pairing(f[1], key) else null
    }

    fun encodeKey(key: ByteArray): String = b64.encodeToString(key)
    fun decodeKey(s: String): ByteArray? = runCatching { unb64.decode(s) }.getOrNull()?.takeIf { it.size == 32 }

    /** Base32 (RFC 4648) em minúsculas e sem "=". */
    fun base32(bytes: ByteArray): String {
        val abc = "abcdefghijklmnopqrstuvwxyz234567"
        val sb = StringBuilder()
        var buf = 0
        var bits = 0
        for (b in bytes) {
            buf = (buf shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                sb.append(abc[(buf shr (bits - 5)) and 31])
                bits -= 5
            }
        }
        if (bits > 0) sb.append(abc[(buf shl (5 - bits)) and 31])
        return sb.toString()
    }

    /** base64url( nonce de 12 bytes + AES-256-GCM(chave, texto) ). */
    fun seal(key: ByteArray, plain: String): String {
        val nonce = ByteArray(NONCE).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        return b64.encodeToString(nonce + c.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    /** O texto decifrado, ou null se não for desta chave (ou estiver estragado). */
    fun open(key: ByteArray, sealed: String): String? = try {
        val all = unb64.decode(sealed.trim())
        if (all.size <= NONCE + 16) null else {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, all, 0, NONCE))
            String(c.doFinal(all, NONCE, all.size - NONCE), Charsets.UTF_8)
        }
    } catch (_: Exception) { null }

    /** Estado a mandar de volta (o outro lado só conhece aceite, repetida e invalida). */
    fun replyState(status: String): String = when (status) {
        Links.ACCEPTED, Links.LIMIT -> Links.ACCEPTED
        Links.REPEATED -> Links.REPEATED
        else -> Links.INVALID
    }
}
