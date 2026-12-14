package co.mivibra.tv

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Voces en línea de Google (Cloud Text-to-Speech) para el lector; la clave la pone el superadministrador en Ajustes. */
object GoogleTts {
    const val PREFIX = "Google en línea · "
    @Volatile var key = ""
    private val VOICES = listOf(
        "es-US-Chirp3-HD-Charon" to "Charon (hombre, la más natural)",
        "es-US-Chirp3-HD-Puck" to "Puck (hombre)",
        "es-US-Chirp3-HD-Kore" to "Kore (mujer, la más natural)",
        "es-US-Chirp3-HD-Aoede" to "Aoede (mujer)",
        "es-US-Neural2-B" to "Neural2 B (hombre)",
        "es-US-Neural2-C" to "Neural2 C (hombre)",
        "es-US-Neural2-A" to "Neural2 A (mujer)",
    )
    fun names(): List<String> = VOICES.map { PREFIX + it.second }
    @Volatile private var token = 0
    @Volatile private var mp: MediaPlayer? = null
    @Volatile private var pending: ((Boolean, String?) -> Unit)? = null

    private val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
    private val ahead = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, java.util.concurrent.Future<File>>() {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, java.util.concurrent.Future<File>>?) = size > 4
    })
    private var seq = 0
    fun prefetch(ctx: Context, text: String, rate: Double, name: String) {
        if (text.isBlank() || key.isBlank()) return
        val k = "$name|$rate|$text"; if (ahead.containsKey(k)) return
        ahead[k] = pool.submit(java.util.concurrent.Callable { synth(ctx, text, rate, name) })
    }
    fun speak(ctx: Context, id: String, text: String, rate: Double, name: String, done: (Boolean, String?) -> Unit) {
        stop()
        val my = ++token; pending = done
        try {
            val k = "$name|$rate|$text"
            val f = try { (ahead.remove(k) ?: pool.submit(java.util.concurrent.Callable { synth(ctx, text, rate, name) })).get() }
                catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
            if (my != token) { f.delete(); return }
            val voice = VOICES.firstOrNull { it.second == name.removePrefix(PREFIX) }?.first ?: VOICES[0].first
            val chirp = voice.contains("Chirp")
            val p = MediaPlayer()
            p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            p.setDataSource(f.absolutePath)
            p.setOnCompletionListener { try { it.release() } catch (_: Exception) {}; f.delete(); if (mp === it) mp = null; finish(my, true, null) }
            p.setOnErrorListener { mpx, _, _ -> try { mpx.release() } catch (_: Exception) {}; f.delete(); finish(my, false, "No se pudo reproducir la voz"); true }
            p.prepare()
            if (my != token) { p.release(); f.delete(); return }
            if (chirp && rate != 1.0 && android.os.Build.VERSION.SDK_INT >= 23) try { p.playbackParams = p.playbackParams.setSpeed(rate.toFloat().coerceIn(0.5f, 2f)) } catch (_: Exception) {}
            mp = p; p.start()
        } catch (e: Throwable) { finish(my, false, e.message ?: "No se pudo leer con la voz de Google") }
    }
    /** Pide el audio a Google y lo deja en un archivo */
    private fun synth(ctx: Context, text: String, rate: Double, name: String): File {
            if (key.isBlank()) throw IllegalStateException("Falta la clave de Google: ponla en Ajustes › Claves › Voces de Google")
            val label = name.removePrefix(PREFIX)
            val voice = VOICES.firstOrNull { it.second == label }?.first ?: VOICES[0].first
            val chirp = voice.contains("Chirp")
            val body = JSONObject()
                .put("input", JSONObject().put("text", text))
                .put("voice", JSONObject().put("languageCode", "es-US").put("name", voice))
                .put("audioConfig", JSONObject().put("audioEncoding", "MP3").apply { if (!chirp) put("speakingRate", rate.coerceIn(0.25, 4.0)) })
            val c = URL("https://texttospeech.googleapis.com/v1/text:synthesize?key=" + java.net.URLEncoder.encode(key, "UTF-8")).openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 30000
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.setRequestProperty("X-Android-Package", ctx.packageName)
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) {
                val msg = try { JSONObject(txt).optJSONObject("error")?.optString("message").orEmpty() } catch (_: Exception) { "" }
                throw IllegalStateException(when (code) {
                    403 -> "Google no aceptó la clave: activa «Cloud Text-to-Speech API» en ese proyecto" + (if (msg.isNotBlank()) " ($msg)" else "")
                    400 -> "Google no pudo leer este texto" + (if (msg.isNotBlank()) ": $msg" else "")
                    429 -> "Se acabó el cupo de Google por ahora"
                    else -> "Google respondió $code" + (if (msg.isNotBlank()) ": $msg" else "")
                })
            }
            val audio = Base64.decode(JSONObject(txt).optString("audioContent"), Base64.DEFAULT)
            val f = File(ctx.cacheDir, "gtts-" + (++seq) + "-" + System.nanoTime() + ".mp3"); f.writeBytes(audio)
            return f
    }
    private fun finish(my: Int, ok: Boolean, err: String?) { if (my != token) return; val d = pending; pending = null; d?.invoke(ok, err) }
    fun stop() {
        token++
        val d = pending; pending = null
        try { mp?.let { it.stop(); it.release() } } catch (_: Exception) {}
        mp = null
        d?.invoke(false, "interrupted")
    }
}
