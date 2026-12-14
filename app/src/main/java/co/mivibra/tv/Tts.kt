package co.mivibra.tv

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Lectura en voz alta con el motor de voz de Android (para el lector de libros). */
object Tts {
    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    private val waiting = ConcurrentHashMap<String, (Boolean, String?) -> Unit>()

    @Synchronized private fun ensure(ctx: Context): TextToSpeech {
        tts?.let { if (ready) return it }
        val latch = CountDownLatch(1)
        val t = TextToSpeech(ctx.applicationContext) { st -> ready = st == TextToSpeech.SUCCESS; latch.countDown() }
        latch.await(8, TimeUnit.SECONDS)
        if (!ready) { try { t.shutdown() } catch (e: Exception) {}; throw IllegalStateException("Este equipo no tiene un motor de voz. Instala \"Speech Services by Google\" desde la tienda.") }
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { id?.let { waiting.remove(it)?.invoke(true, null) } }
            @Deprecated("") override fun onError(id: String?) { id?.let { waiting.remove(it)?.invoke(false, "error") } }
            override fun onError(id: String?, code: Int) { id?.let { waiting.remove(it)?.invoke(false, "error $code") } }
            override fun onStop(id: String?, interrupted: Boolean) { id?.let { waiting.remove(it)?.invoke(false, "interrupted") } }
        })
        tts = t
        return t
    }

    /** Los nombres en chino se leen en pinyin (Zhou Mingrui) en vez de deletrearse; japonés y coreano se saltan */
    fun clean(t: String): String {
        if (!t.any { it.code >= 0x2E80 }) return t
        val sb = StringBuilder(); var prevHan = false
        val fmt = net.sourceforge.pinyin4j.format.HanyuPinyinOutputFormat().apply {
            toneType = net.sourceforge.pinyin4j.format.HanyuPinyinToneType.WITHOUT_TONE
            vCharType = net.sourceforge.pinyin4j.format.HanyuPinyinVCharType.WITH_V
            caseType = net.sourceforge.pinyin4j.format.HanyuPinyinCaseType.LOWERCASE
        }
        for (ch in t) {
            val c = ch.code
            val py = if (c in 0x4E00..0x9FFF || c in 0x3400..0x4DBF) try { net.sourceforge.pinyin4j.PinyinHelper.toHanyuPinyinStringArray(ch, fmt)?.firstOrNull() } catch (_: Exception) { null } else null
            if (py != null) { if (!prevHan && sb.isNotEmpty() && !sb.last().isWhitespace()) sb.append(' '); sb.append(if (!prevHan) py.replaceFirstChar { it.uppercase() } else py); prevHan = true; continue }
            if (prevHan && !ch.isWhitespace()) sb.append(' ')
            prevHan = false
            when {
                c in 0x3000..0x303F || c in 0xFF00..0xFF0F || c in 0xFF1A..0xFF20 -> sb.append(when (ch) { '。', '！', '？' -> ". "; '，', '、', '；', '：' -> ", "; else -> " " })
                c in 0x3040..0x30FF || c in 0xAC00..0xD7AF || c in 0x1100..0x11FF -> {}
                else -> sb.append(ch)
            }
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }
    fun prefetch(ctx: Context, text: String, rate: Double, voice: String) {
        val t = clean(text)
        if (voice.startsWith(NeuralTts.PREFIX)) NeuralTts.prefetch(ctx, t, rate, voice)
        else if (voice.startsWith(GoogleTts.PREFIX)) GoogleTts.prefetch(ctx, t, rate, voice)
    }
    fun speak(ctx: Context, id: String, text0: String, lang: String, rate: Double, voice: String, done: (Boolean, String?) -> Unit) {
        val text = clean(text0)
        // Voces naturales (sin internet) y de Google (en línea)
        if (voice.startsWith(NeuralTts.PREFIX)) { try { tts?.stop() } catch (_: Exception) {}; GoogleTts.stop(); Thread { NeuralTts.speak(ctx, id, text, rate, voice, done) }.start(); return }
        if (voice.startsWith(GoogleTts.PREFIX)) { try { tts?.stop() } catch (_: Exception) {}; NeuralTts.stop(); Thread { GoogleTts.speak(ctx, id, text, rate, voice, done) }.start(); return }
        NeuralTts.stop(); GoogleTts.stop()
        val t = ensure(ctx)
        val v = if (voice.isNotBlank()) t.voices?.firstOrNull { it.name == voice } else null
        if (v != null) t.voice = v else t.language = Locale.forLanguageTag(lang.ifBlank { "es-ES" })
        t.setSpeechRate(rate.toFloat().coerceIn(0.3f, 3f))
        waiting.values.forEach { it(false, "interrupted") }; waiting.clear()
        waiting[id] = done
        val r = t.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id)
        if (r != TextToSpeech.SUCCESS) { waiting.remove(id); done(false, "No se pudo leer en voz alta") }
    }

    fun stop() { try { waiting.clear(); tts?.stop() } catch (e: Exception) {}; NeuralTts.stop(); GoogleTts.stop() }

    fun voices(ctx: Context): JSONArray {
        val out = JSONArray()
        // Primero las naturales y las de Google (se eligen en el lector › Voz)
        NeuralTts.names(ctx).forEach { out.put(JSONObject().put("name", it).put("lang", "es-419").put("local", true)) }
        if (GoogleTts.key.isNotBlank()) GoogleTts.names().forEach { out.put(JSONObject().put("name", it).put("lang", "es-US").put("local", false)) }
        val t = try { ensure(ctx) } catch (e: Exception) { if (out.length() > 0) return out else throw e }
        (t.voices ?: emptySet()).filter { !it.features.contains("notInstalled") }.sortedBy { it.locale.toLanguageTag() }.forEach {
            out.put(JSONObject().put("name", it.name).put("lang", it.locale.toLanguageTag()).put("local", !it.isNetworkConnectionRequired))
        }
        return out
    }
}
