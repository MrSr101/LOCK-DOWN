package pt.lockdown.app

import android.app.NotificationChannel
import android.app.NotificationManager

/**
 * Todos os canais de notificação passam por aqui: sem número no ícone da app (pedido do David, 17 dez).
 * Um canal não deixa mudar isto depois de criado, por isso os canais passaram a ter nomes novos ("_v2")
 * e os antigos são apagados uma vez.
 */
object Channels {
    private val OLD = listOf("avisos", "foco", "agua", "habitos", "alarme", "fazer", "fazer-fim", "ginasio", "pontos", "estado", "missoes", "deitar", "resumo", "boanoite", "ligacoes")

    fun make(nm: NotificationManager, ch: NotificationChannel) {
        ch.setShowBadge(false)
        nm.createNotificationChannel(ch)
    }

    /** Apaga os canais antigos (com número no ícone). Chamado ao arrancar a app. */
    fun cleanup(nm: NotificationManager) {
        for (id in OLD) try { nm.deleteNotificationChannel(id) } catch (_: Exception) {}
    }
}
