package pt.lockdown.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Bundle
import android.util.Base64
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.LocalDate

/**
 * Missões com prova (pedido do David, 17 dez: "comprovar as tarefas diárias com fotografias avaliadas por IA").
 * Uma missão com [Mission.photo] só fica feita depois de uma foto tirada na hora e aprovada pelo Gemini.
 * A foto vai só para o Gemini (com a tua chave) e não fica guardada no telemóvel.
 */
object Proof {
    fun mission(ctx: Context, key: String): Mission? {
        val id = key.substringBefore(':').toIntOrNull() ?: return null
        return Prefs(ctx).missions.firstOrNull { it.id == id }
    }

    /** Esta missão precisa de foto? (sem chave Gemini não dá para verificar: conta como sempre). */
    fun needed(ctx: Context, key: String) = mission(ctx, key)?.photo == true && Gemini.ready(ctx)

    fun intent(ctx: Context, key: String, day: LocalDate): Intent = Intent(ctx, ProofActivity::class.java)
        .putExtra(EXTRA_KEY, key).putExtra(EXTRA_DAY, day.toString())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun open(ctx: Context, key: String, day: LocalDate) {
        try { ctx.startActivity(intent(ctx, key, day)) } catch (_: Exception) {}
    }

    /** Resposta do Gemini: aceite (null = não deu para perguntar) e a frase para mostrar. */
    class Verdict(val ok: Boolean?, val reason: String)

    /** Pergunta ao Gemini se a foto mostra a missão feita. Chamar fora da linha principal. */
    fun check(ctx: Context, m: Mission, minute: Int, jpeg: ByteArray): Verdict {
        val steps = m.stepsFor(minute).takeIf { it.isNotEmpty() }?.joinToString("; ")
        val prompt = """
            És o verificador de uma app que ajuda uma pessoa com PHDA a cumprir as tarefas do dia.
            A tarefa é: "${m.name}"${if (steps != null) ". Passos: $steps" else ""}.
            A foto foi tirada agora mesmo com a câmara da app, para provar que a tarefa está feita.
            Decide se a foto mostra de forma credível a tarefa feita ou o resultado dela.
            Sê justo e prático: aceita quando o resultado está à vista (ex.: cozinha arrumada, loiça na máquina,
            cama feita, saco do lixo no contentor). Recusa se a foto não tem nada a ver com a tarefa, se é a foto
            de um ecrã ou de outra fotografia, se está tão escura ou tremida que não se vê nada, ou se mostra
            a tarefa claramente por fazer.
            Responde só em JSON: {"aceite": true ou false, "motivo": "uma frase curta em ${Lang.forPrompt()},
            a falar com a pessoa por tu; se recusares, diz o que deve aparecer na foto"}
        """.trimIndent()
        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg")
                .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))))
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("temperature", 0))
        val reply = Gemini.call(ctx, body)
        val content = reply.content ?: return Verdict(null, reply.error ?: "Não consegui falar com o Gemini.")
        return try {
            val text = Gemini.text(content)
            val o = JSONObject(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1))
            Verdict(o.optBoolean("aceite", false), o.optString("motivo").ifBlank { "Foto verificada." })
        } catch (_: Exception) { Verdict(null, "O Gemini respondeu de forma estranha. Tenta outra vez.") }
    }

    /** Foto aprovada: marca a missão (com o temporizador, se estava a correr) e devolve o texto dos pontos. */
    fun complete(ctx: Context, key: String, day: LocalDate): String? {
        val p = Prefs(ctx)
        val text = if (p.doRunning && p.doKey == key) DoService.complete(ctx)
            else Tasks.setMissionDone(ctx, key, day, true).text()
        try { BlockService.refreshOverdue() } catch (_: Exception) {}
        try { BlockService.start(ctx) } catch (_: Exception) {}
        return text
    }

    /** Imagem para enviar: rodada, no máximo 1024 px, JPEG 80. */
    fun jpeg(src: Bitmap, rotation: Int): ByteArray {
        val scale = minOf(1f, 1024f / maxOf(src.width, src.height))
        val m = Matrix().apply { postScale(scale, scale); postRotate(rotation.toFloat()) }
        val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        val bytes = ByteArrayOutputStream().use { s -> out.compress(Bitmap.CompressFormat.JPEG, 80, s); s.toByteArray() }
        if (out !== src) out.recycle()
        src.recycle()
        return bytes
    }

    const val EXTRA_KEY = "chave"
    const val EXTRA_DAY = "dia"
}

/** Ecrã da prova: câmara, "Tirar foto", resposta do Gemini. Nada fica guardado. */
class ProofActivity : AppCompatActivity() {
    private val scope = MainScope()
    private lateinit var page: LinearLayout
    private lateinit var key: String
    private lateinit var day: LocalDate
    private var mission: Mission? = null
    private var minute = 0
    private var capture: ImageCapture? = null
    private var provider: ProcessCameraProvider? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        key = intent.getStringExtra(Proof.EXTRA_KEY) ?: run { finish(); return }
        day = intent.getStringExtra(Proof.EXTRA_DAY)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now()
        mission = Proof.mission(this, key)
        minute = key.substringAfter(':').toIntOrNull() ?: 0
        page = W.page(this)
        val root = ScrollView(this).apply { setBackgroundColor(Ui.BG); addView(page); isFillViewport = true }
        Ui.applyInsets(root)
        setContentView(root)
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        showCamera()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA) showCamera()
    }

    override fun onDestroy() {
        try { provider?.unbindAll() } catch (_: Exception) {}
        scope.cancel()
        super.onDestroy()
    }

    private fun showCamera(message: String? = null) {
        val m = mission ?: run { finish(); return }
        page.removeAllViews()
        page.addView(W.big(this, m.name, size = 28f))
        page.addView(W.body(this, message ?: "Tira uma foto que mostre que está feito. A foto vai só para a IA e não fica guardada.",
            muted = message == null))
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            page.addView(W.button(this, "Permitir a câmara", R.drawable.ic_check) {
                requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            })
            page.addView(W.button(this, "Voltar", outlined = true) { finish() })
            return
        }
        val preview = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        page.addView(FrameLayout(this).apply {
            background = Ui.round(Ui.CARD2, Ui.dp(context, 20).toFloat())
            clipToOutline = true
            addView(preview, FrameLayout.LayoutParams(-1, -1))
        }, LinearLayout.LayoutParams(-1, Ui.dp(this, 380)))
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                val pv = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
                val ic = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
                capture = ic
                p.unbindAll()
                p.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, pv, ic)
            } catch (e: Exception) {
                Lang.toast(this, "Não consegui abrir a câmara: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
        page.addView(W.button(this, "Tirar foto", R.drawable.ic_check) { shoot() })
        page.addView(W.button(this, "Voltar", outlined = true) { finish() })
    }

    private fun shoot() {
        val ic = capture ?: return
        ic.takePicture(ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val rotation = image.imageInfo.rotationDegrees
                val bmp = try { image.toBitmap() } catch (_: Exception) { null } finally { image.close() }
                try { provider?.unbindAll() } catch (_: Exception) {}
                if (bmp == null) { showCamera("Não consegui tirar a foto. Tenta outra vez."); return }
                judge(bmp, rotation)
            }

            override fun onError(e: ImageCaptureException) { showCamera("Não consegui tirar a foto. Tenta outra vez.") }
        })
    }

    private fun judge(bmp: Bitmap, rotation: Int) {
        val m = mission ?: return
        page.removeAllViews()
        page.addView(W.big(this, m.name, size = 28f))
        val status = W.body(this, "A verificar a foto… 0 s")
        page.addView(status)
        val started = System.currentTimeMillis()
        val ticker = object : Runnable {
            override fun run() {
                status.text = "A verificar a foto… ${(System.currentTimeMillis() - started) / 1000} s"
                status.postDelayed(this, 1000)
            }
        }
        status.postDelayed(ticker, 1000)
        scope.launch {
            val v = withContext(Dispatchers.IO) {
                val jpeg = Proof.jpeg(bmp, rotation)
                Proof.check(this@ProofActivity, m, minute, jpeg)
            }
            status.removeCallbacks(ticker)
            when (v.ok) {
                true -> {
                    val pts = Proof.complete(this@ProofActivity, key, day)
                    page.removeAllViews()
                    page.addView(W.big(this@ProofActivity, "✅ ${m.name}", size = 28f))
                    page.addView(W.body(this@ProofActivity, v.reason))
                    pts?.let { page.addView(W.body(this@ProofActivity, it)) }
                    page.addView(W.button(this@ProofActivity, "Fechar", R.drawable.ic_check) { finish() })
                }
                false -> showCamera("❌ ${v.reason}")
                null -> {
                    // A IA não respondeu (sem rede, limite…): não te deixa preso. Podes tentar outra vez ou marcar sem foto.
                    page.removeAllViews()
                    page.addView(W.big(this@ProofActivity, m.name, size = 28f))
                    page.addView(W.body(this@ProofActivity, v.reason))
                    page.addView(W.button(this@ProofActivity, "Tentar outra vez", R.drawable.ic_check) { showCamera() })
                    page.addView(W.button(this@ProofActivity, "Marcar sem foto", outlined = true) {
                        val pts = Proof.complete(this@ProofActivity, key, day)
                        Lang.toast(this@ProofActivity, "Feita. ${pts.orEmpty()}".trim(), Toast.LENGTH_LONG).show()
                        finish()
                    })
                }
            }
        }
    }

    companion object { private const val REQ_CAMERA = 41 }
}
