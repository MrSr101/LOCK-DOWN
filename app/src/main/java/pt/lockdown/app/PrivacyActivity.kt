package pt.lockdown.app

import android.app.Activity
import android.os.Bundle
import android.widget.ScrollView

/** Explica ao Health Connect (e a ti) para que servem os dados de saúde. */
class PrivacyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = Ui.column(this, 14)
        Ui.applyInsets(col, Ui.dp(this, 20))
        col.addView(Ui.text(this, "Dados de saúde", 26f, bold = true))
        col.addView(Ui.text(this,
            "O LOCK Down lê os teus treinos e as calorias gastas nesses treinos no Health Connect " +
                "(vindos do Samsung Health, Fitbit ou outras apps) só para te dar pontos: " +
                "1 kcal = 1 ponto, 10 pontos = 1 minuto de Instagram, Facebook ou TikTok.\n\n" +
                "Lê também o sono (para o \"Como acordas\") e os batimentos (para provar o esforço de um treino escrito à mão).\n\n" +
                "Nada disto sai do telemóvel e a app não escreve nada no Health Connect. As apps que aceitares em " +
                "Definições › Ligações, neste telemóvel, podem saber quantas horas dormiste na última noite e a que horas acordaste.", 17f))
        setContentView(ScrollView(this).apply { setBackgroundColor(Ui.BG); addView(col) })
    }
}
