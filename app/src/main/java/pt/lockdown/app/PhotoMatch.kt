package pt.lockdown.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.sqrt

/**
 * Um objeto que autorizaste para o desafio da foto.
 * Não se guarda a foto: só uma "impressão digital" em números ([refs]) de cada foto de referência.
 */
data class PhotoObject(val id: Int, val name: String, val refs: List<FloatArray>, val threshold: Float)

/** Contas da comparação de fotos (sem Android, para poder testar). */
object PhotoMatch {
    const val MIN_THRESHOLD = 0.55f
    const val MAX_THRESHOLD = 0.75f
    const val MARGIN = 0.10f
    const val REFS = 3

    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        if (na == 0.0 || nb == 0.0) return 0f
        return (dot / (sqrt(na) * sqrt(nb))).toFloat()
    }

    /** Semelhança com o objeto: a melhor entre as fotos de referência. */
    fun best(e: FloatArray, refs: List<FloatArray>) = refs.maxOfOrNull { cosine(e, it) } ?: 0f

    /**
     * Quão parecida tem de ser a foto. Aprende com as tuas fotos de referência (tiradas de ângulos diferentes):
     * se variam muito entre si, aceita mais variação de manhã.
     */
    fun threshold(refs: List<FloatArray>): Float {
        var min = 1f
        for (i in refs.indices) for (j in i + 1 until refs.size) min = minOf(min, cosine(refs[i], refs[j]))
        if (refs.size < 2) min = 0.8f
        return (min - MARGIN).coerceIn(MIN_THRESHOLD, MAX_THRESHOLD)
    }

    fun encode(e: FloatArray): String {
        val buf = ByteBuffer.allocate(e.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        e.forEach { buf.putFloat(it) }
        return Base64.getEncoder().encodeToString(buf.array())
    }

    fun decode(s: String): FloatArray {
        val buf = ByteBuffer.wrap(Base64.getDecoder().decode(s)).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(buf.remaining() / 4) { buf.getFloat() }
    }

    fun encodeObject(o: PhotoObject) = listOf(o.id.toString(), o.name.replace("|", " ").replace(";", " "),
        o.threshold.toString(), o.refs.joinToString(",") { encode(it) }).joinToString("|")

    fun decodeObject(s: String): PhotoObject? {
        val f = s.split('|')
        if (f.size < 4) return null
        val refs = f[3].split(',').filter { it.isNotBlank() }.mapNotNull { runCatching { decode(it) }.getOrNull() }
        return PhotoObject(f[0].toIntOrNull() ?: return null, f[1], refs, f[2].toFloatOrNull() ?: return null)
    }
}
