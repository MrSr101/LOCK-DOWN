package pt.lockdown.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SmsManager
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Botão de emergência: a app envia um código por SMS à tua pessoa de confiança, que não o mostra a ti.
 * Só com esse código é que o alarme pára e o bloqueio fica em pausa durante 1 hora.
 * O mesmo código serve para mudar a pessoa de confiança.
 */
object Emergency {
    const val PAUSE_MS = 60 * 60_000L
    private const val CODE_VALID_MS = 30 * 60_000L
    private const val RESEND_WAIT_MS = 5 * 60_000L
    /** Ao 5.º código errado, o código deixa de valer (para não dar para experimentar todos). */
    const val MAX_TRIES = 5

    fun newCode(): String = (0 until 6).map { SecureRandom().nextInt(10) }.joinToString("")

    fun hash(code: String): String =
        MessageDigest.getInstance("SHA-256").digest(("lockdown:" + code.trim()).toByteArray())
            .joinToString("") { "%02x".format(it) }

    fun hasSmsPermission(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    sealed class Result {
        data object Sent : Result()
        data object NoContact : Result()
        data object NoPermission : Result()
        data class Wait(val minutes: Long) : Result()
        data class Failed(val why: String) : Result()
    }

    /** Gera um código novo e envia-o por SMS. */
    fun requestCode(ctx: Context, reason: String): Result {
        val p = Prefs(ctx)
        val number = p.contactNumber?.takeIf { it.isNotBlank() } ?: return Result.NoContact
        if (!hasSmsPermission(ctx)) return Result.NoPermission
        val now = System.currentTimeMillis()
        val since = now - p.lastCodeSent
        if (since < RESEND_WAIT_MS && p.codeExpires > now) return Result.Wait((RESEND_WAIT_MS - since) / 60_000L + 1)
        val code = newCode()
        val text = "LOCK Down: pedido de código de emergência ($reason). " +
            "Código: $code (válido 30 min). Só lho dês se achares que é mesmo preciso."
        return try {
            val sms = ctx.getSystemService(SmsManager::class.java)
            sms.sendMultipartTextMessage(number, null, sms.divideMessage(text), null, null)
            p.codeHash = hash(code)
            p.codeExpires = now + CODE_VALID_MS
            p.codeTries = 0
            p.lastCodeSent = now
            Result.Sent
        } catch (e: Exception) {
            Result.Failed(e.message ?: "erro ao enviar SMS")
        }
    }

    /** Verifica o código. Se estiver certo, gasta-o e devolve true. */
    fun consume(ctx: Context, code: String): Boolean {
        val p = Prefs(ctx)
        val h = p.codeHash ?: return false
        if (System.currentTimeMillis() > p.codeExpires) return false
        if (hash(code) != h) {
            p.codeTries = p.codeTries + 1
            if (p.codeTries >= MAX_TRIES) { p.codeHash = null; p.codeExpires = 0L }
            return false
        }
        p.codeHash = null
        p.codeExpires = 0L
        return true
    }

    /** Código certo: pára o alarme e põe o bloqueio em pausa durante 1 hora. */
    fun pauseAll(ctx: Context) {
        val p = Prefs(ctx)
        p.pausedUntil = System.currentTimeMillis() + PAUSE_MS
        if (AlarmService.currentMode != null || p.ringing) AlarmService.stop(ctx)
    }
}
