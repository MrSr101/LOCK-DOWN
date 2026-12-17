package pt.lockdown.app

import android.Manifest
import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Emergência: com um código do autenticador da pessoa de confiança, pára o alarme e o bloqueio
 * durante 1 hora, ou deixa mudar a pessoa de confiança (e ligar o autenticador dela).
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
        // Sem autenticador ainda ligado, escolher a pessoa não precisa de código (não há nenhum).
        if (changeContact && !Emergency.ready(prefs)) showContactForm() else showRequest()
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

    private fun checkText(r: Emergency.Check) = when (r) {
        is Emergency.Check.Wrong -> "Código errado (mais ${r.left} tentativas)"
        is Emergency.Check.Locked -> "Erraste ${Emergency.MAX_TRIES} vezes. Tenta outra vez daqui a ${r.minutes} min."
        Emergency.Check.NoSetup -> "O autenticador ainda não está ligado."
        Emergency.Check.Ok -> null
    }

    private fun showRequest() {
        secure(false)
        page.removeAllViews()
        page.addView(W.big(this, if (changeContact) "Mudar pessoa de confiança" else "Emergência", size = 30f))
        val name = prefs.contactName ?: "a tua pessoa de confiança"
        if (prefs.contactNumber.isNullOrBlank() || prefs.totpSecret == null) {
            page.addView(W.body(this, if (prefs.contactNumber.isNullOrBlank()) "Ainda não escolheste uma pessoa de confiança."
                else "Falta ligar o autenticador de $name."))
            page.addView(W.button(this, "Configurar agora", R.drawable.ic_sos) { showContactForm() })
            if (!changeContact) otherExits()
            page.addView(W.button(this, "Voltar", outlined = true) { finish() })
            return
        }
        page.addView(W.body(this,
            (if (changeContact) "Para mudar de pessoa precisas de um código de $name."
            else "Com um código de $name, o alarme pára e o bloqueio fica em pausa durante 1 hora.") +
                " O código está no autenticador dela, em \"LOCK Down\": liga-lhe ou avisa-a por SMS.", muted = true))
        val info = W.body(this, "")
        page.addView(W.button(this, "Avisar $name por SMS", R.drawable.ic_sos, outlined = true) {
            if (!Emergency.hasSmsPermission(this)) {
                requestPermissions(arrayOf(Manifest.permission.SEND_SMS), 1)
                info.text = "Permite enviar SMS e carrega outra vez."
                return@button
            }
            info.text = when (val r = Emergency.alert(this, if (changeContact) "mudar pessoa de confiança" else "pausa de 1 hora")) {
                Emergency.Result.Sent -> "Avisei $name. Pede-lhe o código."
                Emergency.Result.NoContact -> "Falta escolher a pessoa de confiança."
                Emergency.Result.NoPermission -> "Falta a permissão de SMS."
                is Emergency.Result.Wait -> "Já a avisei. Podes avisar outra vez daqui a ${r.minutes} min."
                is Emergency.Result.Failed -> "Não consegui enviar: ${r.why}"
            }
        })
        page.addView(info)
        val (til, edit) = field("Código de 6 números", InputType.TYPE_CLASS_NUMBER)
        page.addView(til)
        page.addView(W.button(this, "Confirmar", R.drawable.ic_check) {
            val r = Emergency.consume(this, edit.text?.toString() ?: "")
            if (r != Emergency.Check.Ok) { til.error = checkText(r); return@button }
            if (changeContact) showContactForm() else {
                Emergency.pauseAll(this)
                val until = Instant.ofEpochMilli(prefs.pausedUntil).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("HH:mm"))
                page.removeAllViews()
                page.addView(W.big(this, "Em pausa até às $until", size = 28f))
                page.addView(W.body(this, "O alarme parou e as apps estão livres até lá.", muted = true))
                page.postDelayed({ finish() }, 2500)
            }
        })
        if (!changeContact) otherExits()
        page.addView(W.button(this, "Voltar", outlined = true) { finish() })
    }

    private fun hm(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))

    private fun paused() {
        page.removeAllViews()
        page.addView(W.big(this, "Em pausa até às ${hm(prefs.pausedUntil)}", size = 28f))
        page.addView(W.body(this, "O alarme parou e as apps estão livres até lá.", muted = true))
        page.postDelayed({ finish() }, 2500)
    }

    /** Sem código: pausa paga com pontos ou pedida com 24 h de espera. */
    private fun otherExits() {
        page.addView(W.label(this, "Sem código"))
        page.addView(W.card(this) {
            addView(W.body(context, "Pausa de 1 h por ${Emergency.EXIT_POINTS} pontos. Uma vez por dia.", muted = true))
            val info = W.body(context, "")
            addView(W.button(context, "Pagar ${Emergency.EXIT_POINTS} pontos", outlined = true) {
                when {
                    Emergency.paidToday(prefs) -> info.text = "Já usaste esta pausa hoje."
                    prefs.pointsBalance < Emergency.EXIT_POINTS ->
                        info.text = "Faltam ${Emergency.EXIT_POINTS - prefs.pointsBalance} pontos."
                    else -> TDialog(this@EmergencyActivity)
                        .setTitle("Pagar ${Emergency.EXIT_POINTS} pontos?")
                        .setMessage("O alarme pára e as apps ficam livres durante 1 hora.")
                        .setPositiveButton("Pagar") { _, _ -> if (Emergency.payExit(this@EmergencyActivity)) paused() }
                        .setNegativeButton("Cancelar", null).show()
                }
            })
            addView(info)
        })
        page.addView(W.card(this) {
            when (val w = Emergency.waited(prefs)) {
                Emergency.Waited.None -> {
                    addView(W.body(context, "Ou pede uma pausa de 1 h: fica pronta daqui a 24 h.", muted = true))
                    addView(W.button(context, "Pedir pausa (24 h)", outlined = true) {
                        prefs.exitAskedAt = System.currentTimeMillis(); showRequest()
                    })
                }
                is Emergency.Waited.Waiting -> {
                    addView(W.body(context, "Pediste uma pausa. Fica pronta amanhã às ${hm(w.readyAt)}.", muted = true))
                    addView(W.button(context, "Cancelar o pedido", outlined = true) { prefs.exitAskedAt = 0L; showRequest() })
                }
                is Emergency.Waited.Ready -> {
                    addView(W.body(context, "A tua pausa está pronta (até amanhã às ${hm(w.until)}).", muted = true))
                    addView(W.button(context, "Começar a pausa de 1 h", R.drawable.ic_check) {
                        if (Emergency.useWaited(this@EmergencyActivity)) paused()
                    })
                }
            }
        })
    }

    private fun showContactForm() {
        secure(false)
        page.removeAllViews()
        page.addView(W.big(this, "Pessoa de confiança", size = 28f))
        page.addView(W.body(this, "Escolhe alguém que não te dê o código só porque pedes. A seguir ela lê um QR com o " +
            "telemóvel dela, uma vez, e passa a ter os códigos.", muted = true))
        val (tilName, name) = field("Nome", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val (tilNum, num) = field("Número de telemóvel", InputType.TYPE_CLASS_PHONE)
        name.setText(prefs.contactName ?: "")
        num.setText(prefs.contactNumber ?: "")
        page.addView(tilName)
        page.addView(tilNum)
        page.addView(W.button(this, "Continuar", R.drawable.ic_check) {
            val n = num.text?.toString()?.trim().orEmpty()
            if (n.length < 9) { tilNum.error = "Número inválido"; return@button }
            showAuthSetup(name.text?.toString()?.trim().orEmpty().ifEmpty { null }, n)
        })
        page.addView(W.button(this, "Cancelar", outlined = true) { finish() })
    }

    /**
     * Passa o telemóvel à pessoa: ela lê o QR no autenticador e escreve o código que aparece.
     * O segredo só fica a valer quando o código bate certo; depois nunca mais é mostrado.
     */
    private fun showAuthSetup(name: String?, number: String) {
        secure(true) // sem capturas de ecrã do QR
        val secret = prefs.totpPending ?: Totp.newSecret().also { prefs.totpPending = it }
        val who = name ?: "a pessoa"
        page.removeAllViews()
        page.addView(W.big(this, "Passa o telemóvel a $who", size = 26f))
        page.addView(W.body(this, "1. No telemóvel dela, abre o Google Authenticator (ou outro autenticador).\n" +
            "2. Toca em + › Ler código QR e aponta para aqui.\n" +
            "3. Escreve em baixo o código de 6 números que aparece em \"LOCK Down\"."))
        val size = (resources.displayMetrics.widthPixels * 0.7).toInt()
        page.addView(ImageView(this).apply {
            setImageBitmap(Emergency.qr(Totp.uri(secret), size))
        }, LinearLayout.LayoutParams(size, size).apply { gravity = Gravity.CENTER_HORIZONTAL })
        val key = W.body(this, "Não dá para ler? Toca aqui para ver a chave.", muted = true).apply { textSize = 13f }
        key.setOnClickListener { key.text = "Chave (escolher \"Introduzir chave\"): ${Totp.pretty(secret)}" }
        page.addView(key)
        val (til, edit) = field("Código que aparece no telemóvel dela", InputType.TYPE_CLASS_NUMBER)
        page.addView(til)
        page.addView(W.button(this, "Confirmar", R.drawable.ic_check) {
            val r = Emergency.consume(this, edit.text?.toString() ?: "", secret)
            if (r != Emergency.Check.Ok) { til.error = checkText(r); return@button }
            prefs.contactName = name
            prefs.contactNumber = number
            prefs.totpSecret = secret
            prefs.totpPending = null
            secure(false)
            page.removeAllViews()
            page.addView(W.big(this, "Pronto ✓", size = 30f))
            page.addView(W.body(this, "A partir de agora só $who tem os códigos de emergência.", muted = true))
            if (!Emergency.hasSmsPermission(this)) requestPermissions(arrayOf(Manifest.permission.SEND_SMS), 1)
            page.postDelayed({ finish() }, 3000)
        })
        page.addView(W.button(this, "Cancelar", outlined = true) { prefs.totpPending = null; finish() })
    }

    private fun secure(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    companion object {
        const val EXTRA_CHANGE_CONTACT = "changeContact"
    }
}
