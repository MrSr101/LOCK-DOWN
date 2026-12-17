package pt.lockdown.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.tflite.java.TfLite
import org.tensorflow.lite.InterpreterApi
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Os objetos autorizados, guardados à parte (sem fotos). */
class PhotoStore(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("objetos", Context.MODE_PRIVATE)

    init {
        // Os números das fotos de referência mudam com o motor: objetos da versão antiga têm de ser refeitos.
        if (p.getInt("motor", 1) != ENGINE) p.edit().remove("list").putInt("motor", ENGINE).apply()
    }

    var objects: List<PhotoObject>
        get() = (p.getString("list", "") ?: "").split(';').filter { it.isNotBlank() }.mapNotNull { PhotoMatch.decodeObject(it) }
        set(v) { p.edit().putString("list", v.joinToString(";") { PhotoMatch.encodeObject(it) }).apply() }

    fun add(name: String, refs: List<FloatArray>) {
        val id = (objects.maxOfOrNull { it.id } ?: 0) + 1
        objects = objects + PhotoObject(id, name, refs, PhotoMatch.threshold(refs))
    }

    fun delete(id: Int) { objects = objects.filter { it.id != id } }

    companion object {
        /** 2 = LiteRT do Google Play (antes: MediaPipe, 14 MB a mais na app). */
        private const val ENGINE = 2

        fun hasCamera(ctx: Context) =
            ctx.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        /** O desafio da foto só entra se estiver ligado, houver objetos e a câmara estiver autorizada. */
        fun ready(ctx: Context) = Prefs(ctx).photoOn && hasCamera(ctx) && PhotoStore(ctx).objects.isNotEmpty()
    }
}

/**
 * Modelo que transforma uma imagem em números para comparar objetos (corre no telemóvel, sem internet).
 * Usa o LiteRT que já vem com o Google Play (não ocupa espaço na app). Entrada: 224×224 RGB de 0 a 1.
 */
object Vision {
    private const val MODEL = "mobilenet_v3_small.tflite"
    private const val SIZE = 224
    private const val DIM = 1024
    private var interpreter: InterpreterApi? = null

    /** Chamar numa linha de fundo (espera pelo LiteRT do Google Play na primeira vez). */
    @Synchronized
    fun embed(ctx: Context, bmp: Bitmap): FloatArray {
        val itp = interpreter ?: open(ctx.applicationContext).also { interpreter = it }
        val out = Array(1) { FloatArray(DIM) }
        itp.run(input(bmp), out)
        val v = out[0]
        val norm = kotlin.math.sqrt(v.fold(0.0) { a, x -> a + x * x }).toFloat()
        if (norm > 0f) for (i in v.indices) v[i] /= norm
        return v
    }

    private fun open(ctx: Context): InterpreterApi {
        Tasks.await(TfLite.initialize(ctx), 30, TimeUnit.SECONDS)
        val model = ctx.assets.openFd(MODEL).use { fd ->
            FileInputStream(fd.fileDescriptor).channel.use { it.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
        }
        return InterpreterApi.create(model,
            InterpreterApi.Options().setRuntime(InterpreterApi.Options.TfLiteRuntime.FROM_SYSTEM_ONLY))
    }

    private fun input(src: Bitmap): ByteBuffer {
        val b = Bitmap.createScaledBitmap(src, SIZE, SIZE, true)
        val px = IntArray(SIZE * SIZE)
        b.getPixels(px, 0, SIZE, 0, 0, SIZE, SIZE)
        if (b !== src) b.recycle()
        val buf = ByteBuffer.allocateDirect(SIZE * SIZE * 3 * 4).order(ByteOrder.nativeOrder())
        for (p in px) {
            buf.putFloat(((p shr 16) and 0xff) / 255f)
            buf.putFloat(((p shr 8) and 0xff) / 255f)
            buf.putFloat((p and 0xff) / 255f)
        }
        buf.rewind()
        return buf
    }
}

/**
 * Câmara dentro da app. As imagens só existem na memória enquanto são comparadas:
 * não vão para a galeria nem ficam guardadas em lado nenhum.
 */
class CameraFeed(private val ctx: Context, owner: LifecycleOwner?) {
    val view = PreviewView(ctx).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
    }
    private val own = if (owner == null) OwnLifecycle() else null
    private val lifecycleOwner: LifecycleOwner = owner ?: own!!
    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var provider: ProcessCameraProvider? = null
    @Volatile private var request: ((FloatArray?) -> Unit)? = null
    @Volatile private var stopped = false
    private var lastLive = 0L

    /** Chamado (na linha principal) mais ou menos 2 vezes por segundo, para o modo de teste. */
    @Volatile var live: ((FloatArray) -> Unit)? = null
    var onError: (String) -> Unit = {}

    fun start() {
        own?.start()
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            if (stopped) return@addListener
            try {
                val p = future.get()
                provider = p
                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(view.surfaceProvider)
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                analysis.setAnalyzer(exec) { image -> analyze(image) }
                p.unbindAll()
                p.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (e: Exception) {
                onError(e.message ?: "Câmara indisponível")
            }
        }, ContextCompat.getMainExecutor(ctx))
    }

    /** Usa a próxima imagem da câmara. [cb] recebe null se não deu para analisar. */
    fun capture(cb: (FloatArray?) -> Unit) { request = cb }

    private fun analyze(image: ImageProxy) {
        try {
            val cb = request
            val now = SystemClock.elapsedRealtime()
            val wantLive = live != null && now - lastLive > 500
            if (cb == null && !wantLive) return
            val emb = try {
                val bmp = crop(image.toBitmap(), image.imageInfo.rotationDegrees)
                try { Vision.embed(ctx, bmp) } finally { bmp.recycle() }
            } catch (_: Throwable) { null }
            if (cb != null) {
                request = null
                main.post { if (!stopped) cb(emb) }
            } else if (emb != null) {
                lastLive = now
                main.post { if (!stopped) live?.invoke(emb) }
            }
        } finally {
            image.close()
        }
    }

    /** Quadrado do centro (onde está o objeto), já rodado. A imagem original é logo apagada. */
    private fun crop(src: Bitmap, rotation: Int): Bitmap {
        val side = (minOf(src.width, src.height) * 0.85f).toInt()
        val m = Matrix().apply { postRotate(rotation.toFloat()) }
        val out = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side, m, true)
        if (out !== src) src.recycle()
        return out
    }

    fun stop() {
        if (stopped) return
        stopped = true
        live = null
        request = null
        try { provider?.unbindAll() } catch (_: Exception) {}
        own?.stop()
        exec.shutdown()
    }

    /** Para usar a câmara num ecrã que não é uma AppCompatActivity (o ecrã do alarme). */
    private class OwnLifecycle : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
        private var started = false
        fun start() { started = true; registry.currentState = Lifecycle.State.RESUMED }
        fun stop() { if (started) registry.currentState = Lifecycle.State.DESTROYED }
    }
}
