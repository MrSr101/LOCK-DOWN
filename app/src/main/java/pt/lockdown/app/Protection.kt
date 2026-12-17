package pt.lockdown.app

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * Proteção: com o LOCK Down como "app de administração do dispositivo", o Android desativa
 * o botão "Forçar paragem" e não deixa desinstalar sem primeiro tirar essa permissão.
 * Se tentares tirá-la sem estar em pausa de emergência, o ecrã bloqueia logo.
 */
class AdminReceiver : DeviceAdminReceiver() {
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence {
        if (!Prefs(context).paused) {
            try { Protection.dpm(context).lockNow() } catch (_: Exception) {}
            return "Sem o código de emergência isto desliga a proteção do LOCK Down. " +
                "Pede o código em Definições › Emergência (pausa de 1 hora) e tenta outra vez."
        }
        return "A proteção do LOCK Down vai ser desligada."
    }
}

object Protection {
    fun dpm(ctx: Context) = ctx.getSystemService(DevicePolicyManager::class.java)
    fun component(ctx: Context) = ComponentName(ctx, AdminReceiver::class.java)
    fun isActive(ctx: Context) = dpm(ctx).isAdminActive(component(ctx))

    fun enableIntent(ctx: Context) = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component(ctx))
        .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
            "Impede o \"Forçar paragem\" e a desinstalação do LOCK Down, para não dares a volta ao alarme e ao bloqueio.")
}
