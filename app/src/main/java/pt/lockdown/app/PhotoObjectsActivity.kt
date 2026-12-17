package pt.lockdown.app

import android.Manifest
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

/** Escolher os objetos que servem para o desafio da foto (só se guardam números, nunca as fotos). */
class PhotoObjectsActivity : AppCompatActivity() {
    private lateinit var store: PhotoStore
    private lateinit var page: LinearLayout
    private var feed: CameraFeed? = null
    private var mode = MODE_LIST

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = PhotoStore(this)
        page = W.page(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            addView(Ui.text(context, "Objetos da foto", 28f, bold = true).apply {
                setPadding(Ui.dp(context, 20), Ui.dp(context, 12), Ui.dp(context, 20), Ui.dp(context, 4))
            })
            addView(ScrollView(context).apply { addView(page); isFillViewport = true }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        Ui.applyInsets(root)
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (mode != MODE_LIST) showList() else { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
            }
        })
        if (!PhotoStore.hasCamera(this)) requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        showList()
    }

    private fun stopFeed() { feed?.stop(); feed = null }

    private fun cameraFrame(): CameraFeed {
        stopFeed()
        val f = CameraFeed(this, this)
        feed = f
        page.addView(FrameLayout(this).apply {
            background = Ui.round(Ui.CARD2, Ui.dp(context, 20).toFloat())
            clipToOutline = true
            addView(f.view, FrameLayout.LayoutParams(-1, -1))
        }, LinearLayout.LayoutParams(-1, Ui.dp(this, 360)))
        f.onError = { toast("Não consegui abrir a câmara: $it") }
        f.start()
        return f
    }

    private fun showList() {
        mode = MODE_LIST
        stopFeed()
        page.removeAllViews()
        page.addView(W.card(this, highlight = true) {
            addView(W.title(context, "Objetos autorizados", "Só estes objetos servem para desligar o alarme com uma foto. " +
                "Escolhe coisas fora do quarto que tens mesmo em casa (ex.: lavatório, cafeteira, frigorífico).\n\n" +
                "As fotos nunca ficam guardadas, nem na galeria. A app só guarda uns números que descrevem o objeto, " +
                "como uma impressão digital, e de manhã compara a foto nova com eles."))
            if (!PhotoStore.hasCamera(context)) {
                addView(W.statusDot(context, false, "Falta autorizar a câmara"))
                addView(W.button(context, "Permitir câmara") {
                    requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
                })
            } else if (store.objects.isEmpty()) {
                addView(W.body(context, "Ainda não há objetos.", muted = true))
            }
        })
        for (o in store.objects) page.addView(W.card(this) {
            addView(W.title(context, o.name))
            addView(W.body(context, "Tem de ser ${(o.threshold * 100).toInt()}% parecido", muted = true))
            addView(Ui.row(context, 10).apply {
                addView(W.button(context, "Testar", outlined = true) { showTest(o) }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(W.button(context, "Apagar", R.drawable.ic_delete, outlined = true) {
                    MaterialAlertDialogBuilder(this@PhotoObjectsActivity)
                        .setTitle("Apagar ${o.name}?")
                        .setPositiveButton("Apagar") { _, _ -> store.delete(o.id); showList() }
                        .setNegativeButton("Cancelar", null)
                        .show()
                }, LinearLayout.LayoutParams(0, -2, 1f))
            })
        })
        if (PhotoStore.hasCamera(this)) page.addView(W.button(this, "Adicionar objeto", R.drawable.ic_add) { askName() })
    }

    private fun askName() {
        val til = TextInputLayout(this).apply { hint = "Nome (ex.: Cafeteira)" }
        val field = TextInputEditText(til.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        til.addView(field)
        val box = FrameLayout(this).apply {
            val pad = Ui.dp(context, 24); setPadding(pad, Ui.dp(context, 8), pad, 0)
            addView(til)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Novo objeto")
            .setView(box)
            .setPositiveButton("Continuar") { _, _ ->
                val name = field.text?.toString()?.trim().orEmpty()
                if (name.isNotEmpty()) showAdd(name)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showAdd(name: String) {
        mode = MODE_ADD
        page.removeAllViews()
        val shots = mutableListOf<FloatArray>()
        val title = W.title(this, "")
        fun update() { title.text = "$name: foto ${shots.size + 1} de ${PhotoMatch.REFS}" }
        update()
        page.addView(title)
        page.addView(W.body(this, "Tira as fotos de ângulos um pouco diferentes, com o objeto no meio.", muted = true))
        val f = cameraFrame()
        var busy = false
        page.addView(W.button(this, "📸  Tirar foto") {
            if (busy) return@button
            busy = true
            f.capture { e ->
                busy = false
                if (e == null) { toast("Não deu para ver bem. Tenta outra vez."); return@capture }
                shots.add(e)
                if (shots.size >= PhotoMatch.REFS) {
                    store.add(name, shots)
                    toast("$name guardado ✓ (as fotos não ficam guardadas)")
                    showList()
                } else update()
            }
        })
        page.addView(W.button(this, "Cancelar", outlined = true) { showList() })
    }

    private fun showTest(o: PhotoObject) {
        mode = MODE_TEST
        page.removeAllViews()
        page.addView(W.title(this, "Testar: ${o.name}"))
        val pct = W.big(this, "—")
        page.addView(pct)
        page.addView(W.body(this, "Passa a partir de ${(o.threshold * 100).toInt()}%. Aponta para o objeto e para outras " +
            "coisas para veres a diferença.", muted = true))
        val f = cameraFrame()
        f.live = { e ->
            val sim = PhotoMatch.best(e, o.refs)
            val ok = sim >= o.threshold
            pct.text = "${(sim * 100).toInt()}% " + if (ok) "✓ passa" else "✗"
            pct.setTextColor(if (ok) Ui.OK else Ui.ACCENT)
        }
        page.addView(W.button(this, "Voltar", outlined = true) { showList() })
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA && mode == MODE_LIST) showList()
    }

    override fun onDestroy() {
        stopFeed()
        super.onDestroy()
    }

    companion object {
        private const val REQ_CAMERA = 30
        private const val MODE_LIST = 0
        private const val MODE_ADD = 1
        private const val MODE_TEST = 2
    }
}
