package pt.lockdown.app

import android.app.NotificationManager
import android.content.Context
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * "Está tudo a funcionar?": cada forma de ganhar ou gastar pontos, a verde (funciona), amarelo
 * (funciona com limites), vermelho (não funciona) ou cinzento (desligada), com o que falta.
 */
object Checkup {
    enum class State { OK, WARN, BAD, OFF }

    /** O que o botão "Corrigir" abre. */
    enum class Fix { USAGE, OVERLAY, NOTIFS, EXACT, FULLSCREEN, BATTERY, LOCATION, BG_LOCATION, LOCATION_ON,
        HEALTH, HEALTH_INSTALL, GYM_PLACE, GEMINI, INSTALL_UPDATES, DUOLINGO_INSTALL, LINKS }

    data class Item(val title: String, val state: State, val detail: String, val fix: Fix? = null, val fixLabel: String = "Corrigir")

    /** O que se sabe do Health Connect (lê-se em segundo plano; null = ainda a ver). */
    data class HealthInfo(val available: Boolean, val workouts: Boolean, val background: Boolean)

    private val HM = DateTimeFormatter.ofPattern("HH:mm")

    /** "às 14:05", "ontem às 9:10" ou "a 12/12". */
    fun whenText(ms: Long): String {
        val t = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
        val today = LocalDate.now()
        return when (t.toLocalDate()) {
            today -> "às ${t.format(HM)}"
            today.minusDays(1) -> "ontem às ${t.format(HM)}"
            else -> "a ${t.dayOfMonth}/${t.monthValue}"
        }
    }

    fun items(ctx: Context, health: HealthInfo?): List<Item> {
        val p = Prefs(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val usage = BlockService.hasUsageAccess(ctx)
        val overlay = Settings.canDrawOverlays(ctx)
        val notifs = nm.areNotificationsEnabled()
        val exact = Scheduler.canScheduleExact(ctx)
        val fullScreen = Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent()
        val battery = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
        val out = mutableListOf<Item>()

        // Bloqueio
        out += when {
            !usage -> Item("Bloqueio das apps", State.BAD, "Falta o acesso de utilização: sem ele nada fica bloqueado.", Fix.USAGE)
            !overlay -> Item("Bloqueio das apps", State.BAD, "Falta \"Sobrepor a outras apps\".", Fix.OVERLAY)
            !BlockService.isRunning -> Item("Bloqueio das apps", State.BAD,
                "O vigia não está a correr. Abre e fecha o LOCK Down; se continuar, permite a bateria sem restrições.", Fix.BATTERY)
            !battery -> Item("Bloqueio das apps", State.WARN,
                "Funciona, mas a Samsung pode pará-lo com a bateria em modo otimizado.", Fix.BATTERY)
            else -> Item("Bloqueio das apps", State.OK, "${p.blockedApps.size} apps vigiadas" +
                (BlockService.lastLoop.takeIf { it > 0 }?.let { " · última volta ${whenText(it)}" } ?: ""))
        }

        // Duolingo
        out += if (!p.duolingoOn) Item("Duolingo", State.OFF, "Desligado (Definições › Treino › Duolingo).")
        else if (!Duolingo.isInstalled(ctx)) Item("Duolingo", State.BAD, "O Duolingo não está instalado.", Fix.DUOLINGO_INSTALL, "Instalar")
        else if (!usage) Item("Duolingo", State.BAD, "Sem acesso de utilização não consigo contar o tempo.", Fix.USAGE)
        else {
            val t = Duolingo.today(ctx)
            val done = LocalDate.now() in p.duolingoDays
            Item("Duolingo", State.OK, (if (done) "Feito hoje ✓ " else "Hoje: ${t.minutes} de ${p.duolingoGoal} min") +
                (t.lastSeen?.let { " · aberto pela última vez ${whenText(it)}" } ?: " · ainda não o abriste hoje"))
        }

        // Relógio (Health Connect)
        out += when {
            health == null -> Item("Relógio (Fitbit / Samsung Health)", State.OFF, "A verificar…")
            !health.available -> Item("Relógio (Fitbit / Samsung Health)", State.BAD,
                "O Health Connect não está disponível.", Fix.HEALTH_INSTALL, "Abrir")
            !health.workouts -> Item("Relógio (Fitbit / Samsung Health)", State.BAD,
                "Falta autorizar o LOCK Down a ler treinos e calorias.", Fix.HEALTH, "Autorizar")
            else -> {
                val last = (p.lastHealthSync.takeIf { it > 0 }?.let { "Última leitura ${whenText(it)}" } ?: "Ainda sem leituras") +
                    (p.lastHealthWorkout.takeIf { it > 0 }?.let { " · último treino do relógio ${whenText(it)}" }
                        ?: " · ainda não chegou nenhum treino do relógio")
                val err = p.healthError?.let { " · erro: $it" } ?: ""
                if (!health.background) Item("Relógio (Fitbit / Samsung Health)", State.WARN,
                    "$last. Só lê com o LOCK Down aberto: falta \"ler em segundo plano\".$err", Fix.HEALTH, "Autorizar")
                else Item("Relógio (Fitbit / Samsung Health)", if (err.isEmpty()) State.OK else State.WARN,
                    "$last$err. Os treinos aparecem quando a Fitbit sincroniza.")
            }
        }

        // Ginásio
        val lm = ctx.getSystemService(LocationManager::class.java)
        out += when {
            !p.hasGym -> Item("Ginásio", State.OFF, "Sítio do ginásio por guardar.", Fix.GYM_PLACE, "Guardar")
            !Gym.hasForeground(ctx) -> Item("Ginásio", State.BAD, "Falta a localização.", Fix.LOCATION, "Permitir")
            !lm.isLocationEnabled -> Item("Ginásio", State.BAD, "A localização do telemóvel está desligada.", Fix.LOCATION_ON, "Ligar")
            !Gym.hasBackground(ctx) -> Item("Ginásio", State.BAD,
                "Falta a localização \"Permitir sempre\": sem ela o \"Estou no ginásio\" não liga.",
                Fix.BG_LOCATION, "Permitir")
            else -> Item("Ginásio", State.OK, "Sítio guardado, localização ligada" +
                (p.gymCheckedAt.takeIf { it > 0 }?.let { " · última confirmação ${whenText(it)}" } ?: ""))
        }

        // Leitura
        out += if (Gemini.ready(ctx)) Item("Leitura", State.OK, "Resumos verificados pela IA (Gemini).")
        else Item("Leitura", State.WARN, "Sem chave Gemini: só a verificação simples do telemóvel.", Fix.GEMINI, "Pôr chave")

        // Loja
        val last = p.redeemed.firstOrNull()?.split('|')
        out += Item("Loja", State.OK, "Saldo: ${p.pointsBalance} pontos" +
            (last?.let { " · última troca: ${it.getOrNull(1) ?: "?"} (${it[0].split('-').reversed().take(2).joinToString("/")})" } ?: " · ainda sem trocas"))

        // Missões, água e avisos
        out += when {
            !notifs -> Item("Missões e água", State.BAD, "As notificações estão desligadas: não recebes avisos.", Fix.NOTIFS)
            !exact -> Item("Missões e água", State.BAD, "Faltam os alarmes exatos: os avisos chegam tarde.", Fix.EXACT)
            else -> Item("Missões e água", State.OK, "Avisos ligados" + if (p.waterOn) " · água ligada" else "")
        }

        // Despertador
        out += when {
            !exact -> Item("Despertador", State.BAD, "Faltam os alarmes exatos.", Fix.EXACT)
            !fullScreen -> Item("Despertador", State.BAD, "Falta o alarme em ecrã inteiro.", Fix.FULLSCREEN)
            !battery -> Item("Despertador", State.WARN, "Funciona, mas a bateria otimizada pode atrasá-lo.", Fix.BATTERY)
            p.alarms.none { it.enabled } -> Item("Despertador", State.WARN, "Nenhum despertador ligado.")
            else -> Item("Despertador", State.OK, "Pronto a tocar.")
        }

        // Outras apps e dispositivos
        val apps = LinkHub.apps(ctx).filter { it.on }
        val paired = RelayHub.pairedAt(ctx) > 0
        out += if (apps.isEmpty() && !paired) Item("Outras apps e dispositivos", State.OFF, "Nenhuma ligada.")
        else Item("Outras apps e dispositivos", State.OK, listOfNotNull(
            apps.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.name },
            if (paired) RelayHub.lastPoll(ctx).takeIf { it > 0 }?.let { "outros dispositivos: verificado ${whenText(it)}" }
                ?: "outros dispositivos: à espera da 1.ª verificação" else null,
        ).joinToString(" · "))

        // Atualizações
        out += if (Updater.canInstall(ctx)) Item("Atualizações automáticas", State.OK, "Ligadas.")
        else Item("Atualizações automáticas", State.BAD, "Falta permitir instalar atualizações.", Fix.INSTALL_UPDATES, "Permitir")

        return out
    }

    /** Resumo para a lista das Definições. */
    fun summary(items: List<Item>): Pair<String, Boolean> {
        val bad = items.count { it.state == State.BAD }
        return when {
            bad == 1 -> "1 coisa a corrigir" to true
            bad > 1 -> "$bad coisas a corrigir" to true
            else -> "Tudo a funcionar ✓" to false
        }
    }
}
