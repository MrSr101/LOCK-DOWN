package com.duolingo

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.TextView
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/** Como o Duolingo verdadeiro: abre no ecrã inicial e passa logo para o ecrã da lição. */
class HomeActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContentView(TextView(this).apply { text = "Duolingo (teste): início"; textSize = 24f })
        Handler(Looper.getMainLooper()).postDelayed({
            startActivity(Intent(this, LessonActivity::class.java))
        }, 1500)
    }
}

class LessonActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContentView(TextView(this).apply { text = "Duolingo (teste): lição"; textSize = 24f })
    }
}

/**
 * Como a Google Health no dia do futebol do David: calorias totais de 15 em 15 min das últimas 26 h, com um jogo (e
 * intervalo) há 20 h SEM treino gravado, e há 10 h um treino escrito à mão com esforço medido.
 */
fun FitActivity.football(tv: TextView) {
    MainScope().launch {
        try {
            val q = 15 * 60_000L
            val base = System.currentTimeMillis() / q * q
            val rule = ZoneId.systemDefault().rules
            val meta = Metadata.autoRecorded(Device(type = Device.TYPE_FITNESS_BAND))
            val game = listOf(60, 268, 268, 40, 268, 268, 50) // aquecimento, 1.ª parte, intervalo, 2.ª parte, fim
            val recs = (1..104).map { k ->
                val a = Instant.ofEpochMilli(base - k * q); val b = Instant.ofEpochMilli(base - (k - 1) * q)
                val kcal = game.getOrNull(80 - k) ?: if (k in 38..40) 118 else 18
                TotalCaloriesBurnedRecord(startTime = a, startZoneOffset = rule.getOffset(a), endTime = b, endZoneOffset = rule.getOffset(b),
                    energy = Energy.kilocalories(kcal.toDouble()), metadata = meta)
            }
            val a = Instant.ofEpochMilli(base - 40 * q); val b = Instant.ofEpochMilli(base - 37 * q)
            val hand = ExerciseSessionRecord(startTime = a, startZoneOffset = rule.getOffset(a), endTime = b, endZoneOffset = rule.getOffset(b),
                metadata = Metadata.manualEntry(), exerciseType = ExerciseSessionRecord.EXERCISE_TYPE_SOCCER)
            HealthConnectClient.getOrCreate(this@football).insertRecords(recs + hand)
            Log.i("FAKEFIT", "FUTEBOL GRAVADO")
            tv.text = "Gravado"
        } catch (e: Throwable) {
            Log.e("FAKEFIT", "FALHOU", e)
            tv.text = "Falhou: $e"
        }
    }
}

/**
 * Caminhada e MetaboPulse: há 7 h um treino de força escrito pela MetaboPulse (o relógio mediu 60 kcal por 15 min) e há 5 h
 * uma caminhada detetada pelo relógio, puxada (118 kcal por 15 min). Há 12 h andar depressa, sem nada gravado.
 */
fun FitActivity.kinds(tv: TextView) {
    MainScope().launch {
        try {
            val q = 15 * 60_000L
            val base = System.currentTimeMillis() / q * q
            val rule = ZoneId.systemDefault().rules
            val band = Metadata.autoRecorded(Device(type = Device.TYPE_FITNESS_BAND))
            fun at(k: Int) = Instant.ofEpochMilli(base - k * q)
            fun cal(k: Int, kcal: Int) = TotalCaloriesBurnedRecord(startTime = at(k), startZoneOffset = rule.getOffset(at(k)),
                endTime = at(k - 1), endZoneOffset = rule.getOffset(at(k - 1)), energy = Energy.kilocalories(kcal.toDouble()), metadata = band)
            fun session(k: Int, meta: Metadata, type: Int, title: String?) = ExerciseSessionRecord(startTime = at(k),
                startZoneOffset = rule.getOffset(at(k)), endTime = at(k - 3), endZoneOffset = rule.getOffset(at(k - 3)),
                metadata = meta, exerciseType = type, title = title)
            HealthConnectClient.getOrCreate(this@kinds).insertRecords(
                (28 downTo 26).map { cal(it, 60) } + (20 downTo 18).map { cal(it, 118) } + (48 downTo 45).map { cal(it, 105) } + cal(6, 18) +
                    session(28, Metadata.manualEntry(clientRecordId = "mp-teste"), ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING, "MetaboPulse · Peito") +
                    session(20, band, ExerciseSessionRecord.EXERCISE_TYPE_WALKING, null))
            Log.i("FAKEFIT", "TIPOS GRAVADOS")
            tv.text = "Gravado"
        } catch (e: Throwable) {
            Log.e("FAKEFIT", "FALHOU", e)
            tv.text = "Falhou: $e"
        }
    }
}

/** Uma noite medida pelo relógio: das 23:40 às 06:10, acordado das 02:00 às 02:20 = 6 h 10 a dormir. */
fun FitActivity.night(tv: TextView) {
    MainScope().launch {
        try {
            val zone = ZoneId.systemDefault()
            // de madrugada as 06:10 ainda não chegaram: a noite acaba há 10 minutos
            val end = minOf(java.time.LocalDate.now().atTime(6, 10).atZone(zone).toInstant(), Instant.now().minusSeconds(600))
            val mid = end.minusSeconds(370 * 60)
            fun at(min: Long) = mid.plusSeconds(min * 60)
            fun stage(a: Long, b: Long, t: Int) = SleepSessionRecord.Stage(at(a), at(b), t)
            HealthConnectClient.getOrCreate(this@night).insertRecords(listOf(SleepSessionRecord(
                startTime = at(-20), startZoneOffset = zone.rules.getOffset(at(-20)),
                endTime = at(370), endZoneOffset = zone.rules.getOffset(at(370)),
                metadata = Metadata.autoRecorded(Device(type = Device.TYPE_FITNESS_BAND)),
                stages = listOf(stage(-20, 120, SleepSessionRecord.STAGE_TYPE_LIGHT), stage(120, 140, SleepSessionRecord.STAGE_TYPE_AWAKE),
                    stage(140, 370, SleepSessionRecord.STAGE_TYPE_DEEP)))))
            Log.i("FAKEFIT", "NOITE GRAVADA")
            tv.text = "Gravado"
        } catch (e: Throwable) {
            Log.e("FAKEFIT", "FALHOU", e)
            tv.text = "Falhou: $e"
        }
    }
}

/** Grava um treino com calorias no Health Connect, como a Fitbit (gravado pelo relógio, não à mão). */
class FitActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val tv = TextView(this).apply { text = "A gravar treino…"; textSize = 24f }
        setContentView(tv)
        val since = intent.getLongExtra("desde", 0L)
        val kcal = intent.getIntExtra("kcal", 250).toDouble()
        if (intent.getBooleanExtra("futebol", false)) { football(tv); return }
        if (intent.getBooleanExtra("sono", false)) { night(tv); return }
        if (intent.getBooleanExtra("tipos", false)) { kinds(tv); return }
        MainScope().launch {
            try {
                val now = System.currentTimeMillis()
                val start = Instant.ofEpochMilli(maxOf(since + 5_000L, now - 30 * 60_000L))
                val end = Instant.ofEpochMilli(now - 2_000L)
                val zone = ZoneId.systemDefault().rules.getOffset(end)
                val meta = Metadata.activelyRecorded(Device(type = Device.TYPE_WATCH))
                val client = HealthConnectClient.getOrCreate(this@FitActivity)
                Log.i("FAKEFIT", "permissoes: " + client.permissionController.getGrantedPermissions())
                client.insertRecords(listOf(
                    ExerciseSessionRecord(startTime = start, startZoneOffset = zone, endTime = end, endZoneOffset = zone,
                        metadata = meta, exerciseType = ExerciseSessionRecord.EXERCISE_TYPE_RUNNING, title = "Corrida (teste)"),
                    // A Google Health (Fitbit) só escreve as calorias totais; "ativas" fica para outras apps.
                    if (intent.getBooleanExtra("total", true))
                        TotalCaloriesBurnedRecord(startTime = start, startZoneOffset = zone, endTime = end, endZoneOffset = zone,
                            energy = Energy.kilocalories(kcal), metadata = meta)
                    else ActiveCaloriesBurnedRecord(startTime = start, startZoneOffset = zone, endTime = end, endZoneOffset = zone,
                        energy = Energy.kilocalories(kcal), metadata = meta),
                ))
                Log.i("FAKEFIT", "GRAVADO $start $end $kcal")
                tv.text = "Gravado"
            } catch (e: Throwable) {
                Log.e("FAKEFIT", "FALHOU", e)
                tv.text = "Falhou: $e"
            }
        }
    }
}
