package pt.lockdown.app

import android.Manifest
import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Emergência: pede um código à pessoa de confiança (por SMS) e, com ele, pára o alarme e
 * o bloqueio durante 1 hora, ou deixa mudar a pessoa de confiança.
 */
class EmergencyActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var page: LinearLayout
    private var changeContact = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setShowWhenLocked(true)
        changeContact = intent.getBooleanExtra(EXTRA_CHANGE_CONTACT, false)
        page = W.page(this)
        Ui.applyInsets(page, Ui.dp(this, 4))
        setContentView(ScrollView(this).apply { setBackgroundColor(Ui.BG); addView(page) })
        if (changeContact && prefs.contactNumber.isNullOrBlank()) showContactForm() else showRequest()
    }

    override fun onResume() { super.onResume(); AlarmState.emergencyOpen = true }
    override fun onPause() { AlarmState.emergencyOpen = false; super.onPause() }

    private fun field(hint: String, type: Int): Pair<TextInputLayout, TextInputEditText> {
        val til = TextInputLayout(this)
        val edit = TextInputEditText(til.context).apply { inputType = type; textSize = 20f }
        til.hint = hint
        til.addView(edit)
        til.layoutParams = LinearLayout.LayoutParams(-1, -2)
        return til to edit
    }

    private fun showRequest() {
        page.removeAllViews()
        page.addView(W.big(this, if (changeContact) "Mudar pessoa de confiança" else "Emergência", size = 30f))
        val name = prefs.contactName ?: "a tua pessoa de confiança"
        if (prefs.contactNumber.isNullOrBlank()) {
            page.addView(W.body(this, "Ainda não escolheste uma pessoa de confiança. Vai a Definições › Emergência."))
            page.addView(W.button(this, "Voltar", outlined = true) { finish() })
            return
        }
        page.addView(W.body(this,
            if (changeContact) "Para mudar de pessoa precisas de um código enviado a $name."
            else "Envia um código por SMS a $name. Pede-lho e, com ele, o alarme pára e o bloqueio fica " +
                "em pausa durante 1 hora. Tu não vês o código.", muted = true))
        val info = W.body(this, "")
        page.addView(W.button(this, "Enviar código a $name", R.drawable.ic_sos) {
            if (!Emergency.hasSmsPermission(this)) {
                requestPermissions(arrayOf(Manifest.permission.SEND_SMS), 1)
                info.text = "Permite enviar SMS e carrega outra vez."
                return@button
            }
            info.text = when (val r = Emergency.requestCode(this, if (changeContact) "mudar pessoa de confiança" else "pausa de 1 hora")) {
                Emergency.Result.Sent -> "Código enviado. Pede-o a $name."
                Emergency.Result.NoContact -> "Falta escolher a pessoa de confiança."
                Emergency.Result.NoPermission -> "Falta a permissão de SMS."
                is Emergency.Result.Wait -> "Já enviei um código. Podes pedir outro daqui a ${r.minutes} min."
                is Emergency.Result.Failed -> "Não consegui enviar: ${r.why}"
            }
        })
        page.addView(info)
        val (til, edit) = field("Código", InputType.TYPE_CLASS_NUMBER)
        page.addView(til)
        page.addView(W.button(this, "Confirmar", R.drawable.ic_check) {
            if (Emergency.consume(this, edit.text?.toString() ?: "")) {
                if (changeContact) showContactForm() else {
                    Emergency.pauseAll(this)
                    val until = Instant.ofEpochMilli(prefs.pausedUntil).atZone(ZoneId.systemDefault())
                        .format(DateTimeFormatter.ofPattern("HH:mm"))
                    page.removeAllViews()
                    page.addView(W.big(this, "Em pausa até às $until", size = 28f))
                    page.addView(W.body(this, "O alarme parou e as apps estão livres até lá.", muted = true))
                    page.postDelayed({ finish() }, 2500)
                }
            } else {
                til.error = if (prefs.codeHash == null) "Código já não vale (expirou ou erraste ${Emergency.MAX_TRIES} vezes). Pede outro."
                    else "Código errado (${Emergency.MAX_TRIES - prefs.codeTries} tentativas)"
            }
        })
        page.addView(W.button(this, "Voltar", outlined = true) { finish() })
    }

    private fun showContactForm() {
        page.removeAllViews()
        page.addView(W.big(this, "Pessoa de confiança", size = 28f))
        page.addView(W.body(this, "Recebe os códigos de emergência por SMS. Escolhe alguém que não te dê o código " +
            "só porque pedes. Depois de guardada, mudar esta pessoa também precisa de um código.", muted = true))
        val (tilName, name) = field("Nome", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val (tilNum, num) = field("Número de telemóvel", InputType.TYPE_CLASS_PHONE)
        name.setText(prefs.contactName ?: "")
        num.setText(prefs.contactNumber ?: "")
        page.addView(tilName)
        page.addView(tilNum)
        page.addView(W.button(this, "Guardar", R.drawable.ic_check) {
            val n = num.text?.toString()?.trim().orEmpty()
            if (n.length < 9) { tilNum.error = "Número inválido"; return@button }
            prefs.contactName = name.text?.toString()?.trim().orEmpty().ifEmpty { null }
            prefs.contactNumber = n
            if (!Emergency.hasSmsPermission(this)) requestPermissions(arrayOf(Manifest.permission.SEND_SMS), 1)
            finish()
        })
        page.addView(W.button(this, "Cancelar", outlined = true) { finish() })
    }

    companion object {
        const val EXTRA_CHANGE_CONTACT = "changeContact"
    }
}
