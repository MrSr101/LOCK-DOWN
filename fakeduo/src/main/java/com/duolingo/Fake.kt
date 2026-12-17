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

/** Grava um treino com calorias no Health Connect, como a Fitbit (gravado pelo relógio, não à mão). */
class FitActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val tv = TextView(this).apply { text = "A gravar treino…"; textSize = 24f }
        setContentView(tv)
        val since = intent.getLongExtra("desde", 0L)
        val kcal = intent.getIntExtra("kcal", 250).toDouble()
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
