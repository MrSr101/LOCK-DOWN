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
                "Nada sai do telemóvel. A app não envia dados para lado nenhum e não escreve nada no Health Connect.\n\n" +
                "Treinos registados à mão não contam.", 17f))
        setContentView(ScrollView(this).apply { setBackgroundColor(Ui.BG); addView(col) })
    }
}
