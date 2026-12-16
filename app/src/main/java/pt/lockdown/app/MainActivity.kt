package pt.lockdown.app

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.health.connect.client.PermissionController
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Ecrã principal: permissões, definições do despertador e estado do bloqueio. */
class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var content: LinearLayout
    private val pt = Locale.forLanguageTag("pt-PT")
    private val scope = MainScope()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        content = Ui.column(this, 16)
        Ui.applyInsets(content, Ui.dp(this, 16))
        setContentView(ScrollView(this).apply { setBackgroundColor(Ui.BG); addView(content) })
        AlarmService.createChannel(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        // Enquanto o alarme toca, abrir a app leva-te aos desafios (não dá para o desligar aqui).
        if (AlarmService.currentMode != null && AlarmService.currentMode != AlarmService.MODE_TEST) {
            startActivity(Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        BlockService.start(this)
        Scheduler.scheduleWatchdog(this)
        Gym.register(this)
        render()
        refreshHealthState()
    }

    private fun render() {
        content.removeAllViews()
        content.addView(Ui.text(this, "LOCK Down", 30f, bold = true))
        content.addView(todayCard())
        content.addView(earnCard())
        content.addView(permissionsCard())
        content.addView(alarmCard())
        content.addView(blockCard())
    }

    // ---------- Hoje (o que importa, logo à vista) ----------

    private fun todayCard(): LinearLayout {
        val card = Ui.card(this)
        val bank = (prefs.bankMs / 60_000L).toInt()
        val t = LocalTime.now()
        val night = BlockRules.isBlockedTime(t.hour, t.minute)
        card.addView(Ui.text(this, "$bank min", 48f, if (bank > 0) Ui.OK else Ui.TEXT, bold = true))
        card.addView(Ui.text(this,
            if (night) "de Instagram, Facebook e TikTok guardados para depois das 11:00"
            else "de Instagram, Facebook e TikTok para gastar", 15f, Ui.MUTED))
        val stats = Ui.row(this, 16)
        stats.addView(Ui.weight(Ui.text(this, "⭐ ${prefs.pointsToday}\npontos hoje", 15f).apply { gravity = Gravity.CENTER }))
        stats.addView(Ui.weight(Ui.text(this, "💪 ${prefs.workoutsToday}\ntreinos hoje", 15f).apply { gravity = Gravity.CENTER }))
        stats.addView(Ui.weight(Ui.text(this, "🔥 ${prefs.wakeStreak}\ndias a acordar", 15f).apply { gravity = Gravity.CENTER }))
        stats.addView(Ui.weight(Ui.text(this, "🦵 ${prefs.totalSquats}\nagachamentos", 15f).apply { gravity = Gravity.CENTER }))
        card.addView(stats)
        card.addView(Ui.button(this, "Treinar: ${prefs.earnReps} agachamentos = +${prefs.earnMinutes} min") {
            startActivity(Intent(this, AlarmActivity::class.java)
                .putExtra(AlarmActivity.EXTRA_WORKOUT, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.apply { textSize = 18f }, LinearLayout.LayoutParams(-1, Ui.dp(this, 64)))
        if (prefs.bankMs >= Prefs.MAX_BANK_MS) {
            card.addView(Ui.text(this, "Já tens o máximo de 60 min guardados.", 13f, Ui.MUTED))
        }
        return card
    }

    // ---------- Ganhar minutos com treinos de fora da app ----------

    private fun earnCard(): LinearLayout {
        val card = Ui.card(this)
        card.addView(Ui.text(this, "Ganhar minutos", 20f, bold = true))
        card.addView(Ui.text(this, "1 kcal = 1 ponto · 10 pontos = 1 minuto. 300 kcal = 30 min.", 15f, Ui.MUTED))

        // Health Connect
        val hcRow = Ui.row(this)
        hcRow.addView(Ui.weight(Ui.text(this, "Samsung Health / Fitbit", 16f)))
        when {
            !HealthSync.available(this) -> card.addView(Ui.text(this,
                "O Health Connect não está disponível neste telemóvel.", 14f, Ui.ACCENT))
            healthConnected -> {
                hcRow.addView(Ui.button(this, "Atualizar", primary = false) { syncHealth(showResult = true) })
                card.addView(hcRow)
                card.addView(Ui.text(this, "Ligado. Os treinos com calorias contam sozinhos (a cada 15 min). " +
                    "Treinos escritos à mão não contam.", 13f, Ui.MUTED))
            }
            else -> {
                hcRow.addView(Ui.button(this, "Ligar") { requestHealth() })
                card.addView(hcRow)
                card.addView(Ui.text(this, "No Samsung Health: Definições › Health Connect › permite partilhar " +
                    "exercício e calorias. Na app Fitbit/Google Health faz o mesmo.", 13f, Ui.MUTED))
            }
        }

        // Ginásio
        val gymRow = Ui.row(this)
        gymRow.addView(Ui.weight(Ui.text(this, if (prefs.hasGym) "Ginásio guardado" else "Ginásio", 16f)))
        gymRow.addView(Ui.button(this, if (prefs.hasGym) "Mudar" else "Estou lá agora", primary = !prefs.hasGym) {
            if (!Gym.hasForeground(this)) {
                requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION)
            } else saveGym()
        })
        card.addView(gymRow)
        if (prefs.hasGym && !Gym.hasBackground(this)) {
            card.addView(Ui.button(this, "Permitir localização \"sempre\"") {
                requestPermissions(arrayOf(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_BG_LOCATION)
            })
            card.addView(Ui.text(this, "Sem isto a app não sabe quando estás no ginásio.", 13f, Ui.ACCENT))
        } else {
            card.addView(Ui.text(this, "Ficar 20+ min no ginásio dá 5 pontos por minuto (máx. 300 por visita). " +
                "Se o relógio também registar o treino, conta o maior dos dois." +
                if (prefs.gymEnter > 0) "\nEstás no ginásio agora." else "", 13f, Ui.MUTED))
        }
        return card
    }

    private var healthConnected = false

    private fun refreshHealthState() {
        if (!HealthSync.available(this)) return
        scope.launch {
            val ok = try { HealthSync.hasPermissions(this@MainActivity) } catch (_: Exception) { false }
            if (ok && prefs.healthSince == 0L) prefs.healthSince = System.currentTimeMillis()
            if (ok != healthConnected) { healthConnected = ok; render() }
            if (ok) syncHealth(showResult = false)
        }
    }

    private fun requestHealth() {
        val contract = PermissionController.createRequestPermissionResultContract()
        tryStart { startActivityForResult(contract.createIntent(this, HealthSync.PERMISSIONS + HealthSync.BACKGROUND), REQ_HEALTH) }
    }

    private fun syncHealth(showResult: Boolean) {
        scope.launch {
            val list = try { HealthSync.sync(this@MainActivity) } catch (_: Exception) { emptyList() }
            if (showResult || list.isNotEmpty()) {
                val pts = list.sumOf { it.points }
                Toast.makeText(this@MainActivity,
                    if (list.isEmpty()) "Sem treinos novos" else "+$pts pontos = +${pts / 10} min 💪",
                    Toast.LENGTH_LONG).show()
            }
            if (list.isNotEmpty()) render()
        }
    }

    private fun saveGym() {
        Toast.makeText(this, "A procurar a tua localização…", Toast.LENGTH_SHORT).show()
        Gym.setHere(this) { ok ->
            Toast.makeText(this, if (ok) "Ginásio guardado ✓" else "Não consegui a localização. Liga o GPS e tenta outra vez.",
                Toast.LENGTH_LONG).show()
            render()
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_HEALTH) {
            refreshHealthState()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_LOCATION -> if (Gym.hasForeground(this)) saveGym()
            REQ_BG_LOCATION -> { Gym.register(this); render() }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // ---------- Permissões ----------

    private fun permissionsCard(): LinearLayout {
        val card = Ui.card(this)
        card.addView(Ui.text(this, "Permissões", 20f, bold = true))
        val nm = getSystemService(NotificationManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        val rows = listOf(
            Triple("Notificações", nm.areNotificationsEnabled()) {
                startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            },
            Triple("Acesso de utilização (para saber que app está aberta)", BlockService.hasUsageAccess(this)) {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName")))
            },
            Triple("Sobrepor a outras apps (para tapar as apps bloqueadas e abrir o alarme)", Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            },
            Triple("Alarmes exatos", Scheduler.canScheduleExact(this)) {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            },
            Triple("Alarme em ecrã inteiro", Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent()) {
                if (Build.VERSION.SDK_INT >= 34) startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
            },
            Triple("Bateria sem restrições", pm.isIgnoringBatteryOptimizations(packageName)) {
                @Suppress("BatteryLife")
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            },
        )
        for ((label, ok, fix) in rows) {
            val row = Ui.row(this)
            row.addView(Ui.text(this, if (ok) "✓" else "✗", 20f, if (ok) Ui.OK else Ui.ACCENT, bold = true))
            row.addView(Ui.weight(Ui.text(this, label, 15f)))
            if (!ok) row.addView(Ui.button(this, "Ativar") { tryStart(fix) })
            card.addView(row)
        }
        card.addView(Ui.text(this,
            "Samsung: em Definições › Bateria › Limites de utilização em segundo plano › " +
                "Apps que nunca entram em suspensão, adiciona o LOCK Down. Sem isto, o Android pode parar o bloqueio.",
            13f, Ui.MUTED))
        return card
    }

    companion object {
        private const val REQ_HEALTH = 11
        private const val REQ_LOCATION = 12
        private const val REQ_BG_LOCATION = 13
    }

    private fun tryStart(fix: () -> Unit) {
        try { fix() } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    // ---------- Despertador ----------

    private fun alarmCard(): LinearLayout {
        val card = Ui.card(this)
        val top = Ui.row(this)
        top.addView(Ui.weight(Ui.text(this, "Despertador", 20f, bold = true)))
        top.addView(Switch(this).apply {
            isChecked = prefs.alarmEnabled
            setOnCheckedChangeListener { _, v -> prefs.alarmEnabled = v; changed() }
        })
        card.addView(top)

        val time = "%02d:%02d".format(prefs.hour, prefs.minute)
        card.addView(Ui.text(this, time, 56f, bold = true).apply {
            gravity = Gravity.CENTER
            setOnClickListener {
                TimePickerDialog(this@MainActivity, { _, h, m ->
                    prefs.hour = h; prefs.minute = m; prefs.alarmEnabled = true; changed()
                }, prefs.hour, prefs.minute, true).show()
            }
        }, LinearLayout.LayoutParams(-1, -2))
        card.addView(Ui.text(this, nextText(), 14f, Ui.MUTED).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-1, -2))

        // dias
        val days = Ui.row(this, 4)
        for (d in 1..7) {
            val on = d in prefs.days
            val name = java.time.DayOfWeek.of(d).getDisplayName(TextStyle.SHORT, pt).take(3)
            days.addView(Ui.weight(Ui.button(this, name, primary = on) {
                prefs.days = if (on) prefs.days - d else prefs.days + d
                changed()
            }.apply { textSize = 13f; setPadding(0, 0, 0, 0) }))
        }
        card.addView(days)

        // dificuldade
        card.addView(Ui.text(this, "Dificuldade", 15f, Ui.MUTED))
        val diff = Ui.row(this)
        listOf("Fácil", "Médio", "Difícil").forEachIndexed { i, s ->
            diff.addView(Ui.weight(Ui.button(this, s, primary = prefs.difficulty == i) { prefs.difficulty = i; changed() }))
        }
        card.addView(diff)

        // agachamentos
        card.addView(switchRow("Agachamentos (sempre o primeiro desafio)", prefs.squatsOn) { prefs.squatsOn = it; changed() })
        if (prefs.squatsOn) {
            card.addView(stepper("Quantos", prefs.squatReps.toString(), { prefs.squatReps -= 1 }, { prefs.squatReps += 1 }))
            card.addView(stepper("Profundidade mínima", "${prefs.squatDepthCm} cm",
                { prefs.squatDepthCm -= 5 }, { prefs.squatDepthCm += 5 }))
            card.addView(Ui.button(this, "Testar agachamentos", primary = false) {
                startActivity(Intent(this, AlarmActivity::class.java)
                    .putExtra(AlarmActivity.EXTRA_SQUAT_TEST, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            })
        }

        // outros desafios
        card.addView(stepper("Outros desafios", prefs.challengeCount.toString(),
            { prefs.challengeCount -= 1 }, { prefs.challengeCount += 1 }))
        val names = mapOf(Prefs.CONTAS to "Contas", Prefs.MEMORIA to "Memória", Prefs.FRASE to "Frase", Prefs.ORDEM to "Números por ordem")
        for ((k, label) in names) {
            card.addView(CheckBox(this).apply {
                text = label; setTextColor(Ui.TEXT); isChecked = k in prefs.types
                setOnCheckedChangeListener { _, v -> prefs.types = if (v) prefs.types + k else prefs.types - k }
            })
        }

        // confirmação
        card.addView(switchRow("Confirmar que continuo acordado", prefs.checkInOn) { prefs.checkInOn = it; changed() })
        if (prefs.checkInOn) {
            card.addView(stepper("Minutos depois", prefs.checkInMinutes.toString(),
                { prefs.checkInMinutes -= 1 }, { prefs.checkInMinutes += 1 }))
            card.addView(Ui.text(this,
                "Depois de desligares o alarme, a app vibra e pede-te uma conta rápida. Se não responderes em " +
                    "${AlarmService.CHECKIN_SECONDS} segundos, o alarme volta a tocar com todos os desafios.",
                13f, Ui.MUTED))
        }

        card.addView(Ui.button(this, "Testar o alarme agora", primary = false) {
            AlarmService.start(this, AlarmService.MODE_TEST)
        })
        return card
    }

    private fun nextText(): String {
        val next = Scheduler.nextAlarm(this) ?: return if (prefs.alarmEnabled) "Escolhe pelo menos um dia" else "Desligado"
        val day = next.dayOfWeek.getDisplayName(TextStyle.FULL, pt)
        return "Próximo: $day às ${next.format(DateTimeFormatter.ofPattern("HH:mm"))}"
    }

    private fun changed() {
        Scheduler.scheduleAlarm(this)
        render()
    }

    private fun switchRow(label: String, on: Boolean, set: (Boolean) -> Unit) = Ui.row(this).apply {
        addView(Ui.weight(Ui.text(this@MainActivity, label, 16f)))
        addView(Switch(this@MainActivity).apply { isChecked = on; setOnCheckedChangeListener { _, v -> set(v) } })
    }

    private fun stepper(label: String, value: String, minus: () -> Unit, plus: () -> Unit) = Ui.row(this).apply {
        addView(Ui.weight(Ui.text(this@MainActivity, label, 16f)))
        addView(Ui.button(this@MainActivity, "−", primary = false) { minus(); render() })
        addView(Ui.text(this@MainActivity, value, 18f, bold = true).apply {
            gravity = Gravity.CENTER; minWidth = Ui.dp(this@MainActivity, 56)
        })
        addView(Ui.button(this@MainActivity, "+", primary = false) { plus(); render() })
    }

    // ---------- Bloqueio ----------

    private fun blockCard(): LinearLayout {
        val card = Ui.card(this)
        card.addView(Ui.text(this, "Bloqueio", 20f, bold = true))
        val t = LocalTime.now()
        val active = BlockRules.isBlockedTime(t.hour, t.minute)
        val ready = BlockService.hasUsageAccess(this) && Settings.canDrawOverlays(this)
        val status: TextView = Ui.text(this,
            when {
                !ready -> "Faltam permissões: o bloqueio ainda não funciona."
                active -> "Noite: tudo fechado até às 11:00."
                else -> "Dia: abre só com minutos ganhos."
            }, 17f, if (ready) Ui.OK else Ui.ACCENT, bold = true)
        card.addView(status)
        card.addView(Ui.text(this,
            "Instagram, Facebook e TikTok estão sempre fechados. Das 11:00 às 22:00 abrem enquanto tiveres " +
                "minutos ganhos com treinos (no máximo 60 min guardados). Das 22:00 às 11:00 não abrem, " +
                "nem com minutos. Não há botão para desligar.", 15f))
        card.addView(stepper("Agachamentos por treino", prefs.earnReps.toString(),
            { prefs.earnReps -= 5 }, { prefs.earnReps += 5 }))
        card.addView(stepper("Minutos ganhos", prefs.earnMinutes.toString(),
            { prefs.earnMinutes -= 5 }, { prefs.earnMinutes += 5 }))
        return card
    }
}
