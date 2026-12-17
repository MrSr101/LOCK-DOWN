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
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imageembedder.ImageEmbedder
import java.util.concurrent.Executors

/** Os objetos autorizados, guardados à parte (sem fotos). */
class PhotoStore(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("objetos", Context.MODE_PRIVATE)

    var objects: List<PhotoObject>
        get() = (p.getString("list", "") ?: "").split(';').filter { it.isNotBlank() }.mapNotNull { PhotoMatch.decodeObject(it) }
        set(v) { p.edit().putString("list", v.joinToString(";") { PhotoMatch.encodeObject(it) }).apply() }

    fun add(name: String, refs: List<FloatArray>) {
        val id = (objects.maxOfOrNull { it.id } ?: 0) + 1
        objects = objects + PhotoObject(id, name, refs, PhotoMatch.threshold(refs))
    }

    fun delete(id: Int) { objects = objects.filter { it.id != id } }

    companion object {
        fun hasCamera(ctx: Context) =
            ctx.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        /** O desafio da foto só entra se estiver ligado, houver objetos e a câmara estiver autorizada. */
        fun ready(ctx: Context) = Prefs(ctx).photoOn && hasCamera(ctx) && PhotoStore(ctx).objects.isNotEmpty()
    }
}

/** Modelo que transforma uma imagem em números para comparar objetos (corre no telemóvel, sem internet). */
object Vision {
    private const val MODEL = "mobilenet_v3_small.tflite"
    private var embedder: ImageEmbedder? = null

    @Synchronized
    fun embed(ctx: Context, bmp: Bitmap): FloatArray {
        val e = embedder ?: ImageEmbedder.createFromOptions(ctx.applicationContext,
            ImageEmbedder.ImageEmbedderOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL).build())
                .setRunningMode(RunningMode.IMAGE)
                .setL2Normalize(true)
                .build()).also { embedder = it }
        val result = e.embed(BitmapImageBuilder(bmp).build())
        return result.embeddingResult().embeddings()[0].floatEmbedding()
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
