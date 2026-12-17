package pt.lockdown.app

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Atalho para a app Google Health (antiga Fitbit), para começar lá a gravar o treino (pedido do David, 17 dez).
 * A Google não publica uma ligação direta para "começar exercício", por isso abre-se a app.
 */
object Fitbit {
    const val PACKAGE = "com.fitbit.FitbitMobile"

    fun installed(ctx: Context) = ctx.packageManager.getLaunchIntentForPackage(PACKAGE) != null

    /** Abre a app; se não estiver instalada, abre a página dela na Play Store. Devolve true se abriu a app. */
    fun open(ctx: Context): Boolean {
        val launch = ctx.packageManager.getLaunchIntentForPackage(PACKAGE)
        val intent = (launch ?: Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$PACKAGE")))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { ctx.startActivity(intent); launch != null }.getOrDefault(false)
    }
}
