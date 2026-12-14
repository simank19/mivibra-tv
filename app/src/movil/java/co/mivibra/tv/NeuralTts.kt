package co.mivibra.tv

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Voces naturales sin internet para el lector (sherpa-onnx): Piper «Daniela» (acento argentino) y Kokoro «Santa», «Alex» y «Dora».
 * La voz se descarga una sola vez (de los modelos publicados por sherpa-onnx en GitHub) la primera vez que se usa.
 */
object NeuralTts {
    const val PREFIX = "MiVibra natural · "
    private class V(val label: String, val pack: String, val kokoro: Boolean, val model: String, val sid: Int, val mb: Int)
    private val VOICES = listOf(
        V("Santa (hombre)", "kokoro-int8-multi-lang-v1_0", true, "model.int8.onnx", 53, 130),
        V("Alex (hombre)", "kokoro-int8-multi-lang-v1_0", true, "model.int8.onnx", 29, 130),
        V("Dora (mujer)", "kokoro-int8-multi-lang-v1_0", true, "model.int8.onnx", 28, 130),
        V("Daniela (mujer, acento argentino)", "vits-piper-es_AR-daniela-high", false, "es_AR-daniela-high.onnx", 0, 110),
    )
    private const val BASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/"
    private val engines = HashMap<String, OfflineTts>()
    @Volatile private var token = 0
    @Volatile private var track: AudioTrack? = null
    @Volatile private var pending: ((Boolean, String?) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    // Un solo hilo genera la voz (el motor no es para varios a la vez); el párrafo siguiente se prepara mientras suena el actual
    private val gen = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val ahead = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, java.util.concurrent.Future<com.k2fsa.sherpa.onnx.GeneratedAudio>>() {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, java.util.concurrent.Future<com.k2fsa.sherpa.onnx.GeneratedAudio>>?) = size > 4
    })
    private fun voiceOf(name: String): V { val label = name.removePrefix(PREFIX).substringBefore(" · se descarga"); return VOICES.firstOrNull { it.label == label } ?: VOICES[0] }
    private fun keyOf(v: V, text: String, rate: Double) = v.label + "|" + rate + "|" + text
    private fun job(ctx: Context, v: V, text: String, rate: Double) = gen.submit(java.util.concurrent.Callable {
        download(ctx, v); engine(ctx, v).generate(text = text, sid = v.sid, speed = rate.toFloat().coerceIn(0.5f, 2f))
    })
    /** Preparar ya el siguiente párrafo (sin sonar) */
    fun prefetch(ctx: Context, text: String, rate: Double, name: String) {
        if (text.isBlank()) return
        val v = voiceOf(name); if (!ready(ctx, v)) return
        val k = keyOf(v, text, rate); if (ahead.containsKey(k)) return
        ahead[k] = job(ctx, v, text, rate)
    }

    private fun root(ctx: Context) = File(ctx.filesDir, "voces")
    private fun ready(ctx: Context, v: V) = File(File(root(ctx), v.pack), ".ok").exists()

    fun names(ctx: Context): List<String> = VOICES.map { PREFIX + it.label + if (ready(ctx, it)) "" else " · se descarga (${it.mb} MB)" }

    private fun toast(ctx: Context, t: String) = main.post { Toast.makeText(ctx.applicationContext, t, Toast.LENGTH_SHORT).show() }

    @Synchronized private fun download(ctx: Context, v: V) {
        if (ready(ctx, v)) return
        val dir = root(ctx); dir.mkdirs()
        val tmp = File(ctx.cacheDir, v.pack + ".tar.bz2")
        toast(ctx, "Descargando la voz ${v.label.substringBefore(" (")} (${v.mb} MB)… solo esta vez")
        var u = URL(BASE + v.pack + ".tar.bz2"); var c: HttpURLConnection
        var hops = 0
        while (true) {
            c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false; c.connectTimeout = 20000; c.readTimeout = 60000
            val code = c.responseCode
            if (code in 300..399 && hops++ < 6) { u = URL(u, c.getHeaderField("Location")); c.disconnect(); continue }
            if (code != 200) throw IllegalStateException("No se pudo descargar la voz (respuesta $code)")
            break
        }
        val total = c.contentLengthLong; var got = 0L; var last = 0
        c.inputStream.use { ins -> tmp.outputStream().use { os ->
            val buf = ByteArray(256 * 1024)
            while (true) { val n = ins.read(buf); if (n < 0) break; os.write(buf, 0, n); got += n
                if (total > 0) { val p = (got * 100 / total).toInt(); if (p >= last + 20) { last = p; toast(ctx, "Voz ${v.label.substringBefore(" (")}: $p%") } } }
        } }
        toast(ctx, "Preparando la voz…")
        val bz = org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream(tmp.inputStream().buffered(1 shl 16))
        org.apache.commons.compress.archivers.tar.TarArchiveInputStream(bz).use { tar ->
            while (true) {
                val e = tar.nextTarEntry ?: break
                val out = File(dir, e.name)
                if (!out.canonicalPath.startsWith(dir.canonicalPath)) continue
                if (e.isDirectory) { out.mkdirs(); continue }
                out.parentFile?.mkdirs(); out.outputStream().use { tar.copyTo(it, 1 shl 16) }
            }
        }
        tmp.delete()
        File(File(dir, v.pack), ".ok").writeText("1")
    }

    @Synchronized private fun engine(ctx: Context, v: V): OfflineTts {
        engines[v.pack]?.let { return it }
        val d = File(root(ctx), v.pack).absolutePath
        val threads = maxOf(2, minOf(4, Runtime.getRuntime().availableProcessors() / 2))
        val model = if (v.kokoro) OfflineTtsModelConfig(
            kokoro = OfflineTtsKokoroModelConfig(model = "$d/${v.model}", voices = "$d/voices.bin", tokens = "$d/tokens.txt",
                dataDir = "$d/espeak-ng-data", lexicon = "$d/lexicon-us-en.txt", lang = "es-419"),
            numThreads = threads, debug = false, provider = "cpu")
        else OfflineTtsModelConfig(
            vits = OfflineTtsVitsModelConfig(model = "$d/${v.model}", tokens = "$d/tokens.txt", dataDir = "$d/espeak-ng-data"),
            numThreads = threads, debug = false, provider = "cpu")
        val t = OfflineTts(config = OfflineTtsConfig(model = model))
        engines[v.pack] = t
        return t
    }

    fun speak(ctx: Context, id: String, text: String, rate: Double, name: String, done: (Boolean, String?) -> Unit) {
        val v = voiceOf(name)
        stop()
        val my = ++token
        pending = done
        try {
            val k = keyOf(v, text, rate)
            val f = ahead.remove(k) ?: job(ctx, v, text, rate)
            val a = f.get()
            if (my != token) return
            val s = a.samples
            if (s.isEmpty()) { finish(my, true, null); return }
            val minBuf = AudioTrack.getMinBufferSize(a.sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            val tr = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(a.sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(minBuf, 4 * a.sampleRate)).setTransferMode(AudioTrack.MODE_STREAM).build()
            track = tr
            tr.play()
            var off = 0
            while (off < s.size && my == token) { val n = tr.write(s, off, minOf(8192, s.size - off), AudioTrack.WRITE_BLOCKING); if (n <= 0) break; off += n }
            // esperar a que suene lo que quedó en el búfer
            val t0 = System.currentTimeMillis(); val maxMs = s.size * 1000L / a.sampleRate + 3000
            while (my == token && tr.playbackHeadPosition < s.size && System.currentTimeMillis() - t0 < maxMs) Thread.sleep(40)
            try { tr.stop(); tr.release() } catch (_: Exception) {}
            if (track === tr) track = null
            finish(my, true, null)
        } catch (e: Throwable) {
            val c = if (e is java.util.concurrent.ExecutionException) e.cause ?: e else e
            finish(my, false, c.message ?: "No se pudo leer con esta voz")
        }
    }

    private fun finish(my: Int, ok: Boolean, err: String?) {
        if (my != token) return
        val d = pending; pending = null; d?.invoke(ok, err)
    }

    fun stop() {
        token++
        val d = pending; pending = null
        try { track?.let { it.pause(); it.flush(); it.stop(); it.release() } } catch (_: Exception) {}
        track = null
        d?.invoke(false, "interrupted")
    }
}
