package pt.lockdown.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.telephony.SmsManager
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/**
 * Botão de emergência: a pessoa de confiança tem os códigos no autenticador dela (Google Authenticator ou outro).
 * Com um código, o alarme pára e o bloqueio fica em pausa durante 1 hora; também serve para mudar de pessoa.
 * O SMS só a avisa: não leva código nenhum (o Android guarda os SMS enviados nas tuas mensagens).
 */
object Emergency {
    const val PAUSE_MS = 60 * 60_000L
    private const val ALERT_WAIT_MS = 5 * 60_000L
    /** Ao 5.º código errado seguido, fica bloqueado 15 min (para não dar para experimentar todos). */
    const val MAX_TRIES = 5
    const val LOCK_MS = 15 * 60_000L

    fun hasSmsPermission(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    /** Há pessoa de confiança com o autenticador ligado? */
    fun ready(p: Prefs) = !p.contactNumber.isNullOrBlank() && p.totpSecret != null

    sealed class Result {
        data object Sent : Result()
        data object NoContact : Result()
        data object NoPermission : Result()
        data class Wait(val minutes: Long) : Result()
        data class Failed(val why: String) : Result()
    }

    /** Avisa a pessoa por SMS de que pediste um código (o SMS não leva o código). */
    fun alert(ctx: Context, reason: String): Result {
        val p = Prefs(ctx)
        val number = p.contactNumber?.takeIf { it.isNotBlank() } ?: return Result.NoContact
        if (!hasSmsPermission(ctx)) return Result.NoPermission
        val now = System.currentTimeMillis()
        val since = now - p.lastCodeSent
        if (since in 0 until ALERT_WAIT_MS) return Result.Wait((ALERT_WAIT_MS - since) / 60_000L + 1)
        val text = "LOCK Down: pedido de código de emergência ($reason). Se achares que é mesmo preciso, " +
            "abre o autenticador e diz o código de 6 números de \"LOCK Down\". Se não, ignora."
        return try {
            val sms = ctx.getSystemService(SmsManager::class.java)
            sms.sendMultipartTextMessage(number, null, sms.divideMessage(text), null, null)
            p.lastCodeSent = now
            Result.Sent
        } catch (e: Exception) {
            Result.Failed(e.message ?: "erro ao enviar SMS")
        }
    }

    sealed class Check {
        data object Ok : Check()
        data object NoSetup : Check()
        data class Wrong(val left: Int) : Check()
        data class Locked(val minutes: Long) : Check()
    }

    /**
     * Verifica um código do autenticador (cada código só serve uma vez).
     * [setup] = segredo novo a ser ligado agora (ainda sem códigos usados).
     */
    fun consume(ctx: Context, typed: String, setup: String? = null): Check {
        val p = Prefs(ctx)
        val secret = setup ?: p.totpSecret ?: return Check.NoSetup
        val now = System.currentTimeMillis()
        if (now < p.codeLockUntil) return Check.Locked((p.codeLockUntil - now) / 60_000L + 1)
        val step = Totp.check(secret, typed, now, if (setup != null) -1L else p.totpLastUsed)
        if (step != null) {
            p.totpLastUsed = step
            p.codeTries = 0
            return Check.Ok
        }
        p.codeTries = p.codeTries + 1
        if (p.codeTries >= MAX_TRIES) {
            p.codeTries = 0
            p.codeLockUntil = now + LOCK_MS
            return Check.Locked(LOCK_MS / 60_000L)
        }
        return Check.Wrong(MAX_TRIES - p.codeTries)
    }

    /** Código certo: pára o alarme e põe o bloqueio em pausa durante 1 hora. */
    fun pauseAll(ctx: Context) {
        val p = Prefs(ctx)
        p.pausedUntil = System.currentTimeMillis() + PAUSE_MS
        if (AlarmService.currentMode != null || p.ringing) AlarmService.stop(ctx)
    }

    /** QR para o autenticador da pessoa ler. */
    /** QR preto em branco com 4 módulos de margem branca: com menos, no fundo escuro da app as câmaras não o encontram. */
    fun qr(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 4))
        val w = m.width
        val h = m.height
        val px = IntArray(w * h) { if (m.get(it % w, it / w)) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }
}
