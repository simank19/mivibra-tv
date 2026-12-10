package co.mivibra.tv.nat

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import co.mivibra.tv.Net
import org.json.JSONArray
import org.json.JSONObject

/** YouTube, Twitch y Kick en la versión de TV: listas desde sus API oficiales y reproducción con sus reproductores oficiales */
object NatStreams {
    data class Vid(val id: String, val title: String, val sub: String, val thumb: String)
    private val tok = HashMap<String, Pair<String, Long>>()
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("nat", 0)
    private fun keys(ctx: Context) = try { JSONObject(prefs(ctx).getString("streamKeys", "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
    fun ytKey(ctx: Context) = prefs(ctx).getString("ytKey", "").orEmpty().trim()
    fun hasKey(ctx: Context, tab: String): Boolean { val k = keys(ctx); return if (tab == "kick") k.optString("kickId").isNotBlank() && k.optString("kickSecret").isNotBlank() else k.optString("twitchId").isNotBlank() && k.optString("twitchSecret").isNotBlank() }

    private fun getJson(url: String, headers: Map<String, String> = emptyMap()): JSONObject {
        val c = Net.open(url, headers, 15000)
        try { val code = c.responseCode; val t = Net.body(c).bufferedReader().readText(); if (code >= 400) throw Exception("respondió $code"); return JSONObject(t) } finally { c.disconnect() }
    }
    private fun token(ctx: Context, tab: String): String {
        tok[tab]?.let { (v, exp) -> if (exp > System.currentTimeMillis()) return v }
        val k = keys(ctx); val id = k.optString(if (tab == "kick") "kickId" else "twitchId"); val sec = k.optString(if (tab == "kick") "kickSecret" else "twitchSecret")
        val url = if (tab == "kick") "https://id.kick.com/oauth/token" else "https://id.twitch.tv/oauth2/token"
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 15000
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.outputStream.use { it.write(("grant_type=client_credentials&client_id=" + Uri.encode(id) + "&client_secret=" + Uri.encode(sec)).toByteArray()) }
        val j = try { JSONObject((if (c.responseCode >= 400) c.errorStream else c.inputStream).bufferedReader().readText()) } finally { c.disconnect() }
        val v = j.optString("access_token").ifBlank { throw Exception(j.optString("message").ifBlank { "clave rechazada" }) }
        tok[tab] = v to (System.currentTimeMillis() + (j.optLong("expires_in", 3600) - 120) * 1000)
        return v
    }
    /** Canales transmitiendo ahora (más vistos primero) */
    fun live(ctx: Context, tab: String, es: Boolean): List<Vid> {
        val t = token(ctx, tab); val out = ArrayList<Vid>()
        if (tab == "kick") {
            val a = getJson("https://api.kick.com/public/v1/livestreams?limit=60&sort=viewer_count" + (if (es) "&language=es" else ""), mapOf("Authorization" to "Bearer $t", "Accept" to "application/json")).optJSONArray("data") ?: JSONArray()
            for (i in 0 until a.length()) { val s = a.optJSONObject(i) ?: continue
                val ch = s.optString("slug").ifBlank { s.optJSONObject("channel")?.optString("slug").orEmpty() }; if (ch.isBlank()) continue
                val th = s.opt("thumbnail").let { if (it is String) it else (it as? JSONObject)?.optString("url").orEmpty() }.ifBlank { s.optString("profile_picture") }
                out.add(Vid(ch, s.optString("stream_title").ifBlank { ch }, s.optString("username").ifBlank { ch } + " · " + fmt(s.optInt("viewer_count")) + " viendo", th))
            }
        } else {
            val id = keys(ctx).optString("twitchId")
            val a = getJson("https://api.twitch.tv/helix/streams?first=60" + (if (es) "&language=es" else ""), mapOf("Client-Id" to id, "Authorization" to "Bearer $t")).optJSONArray("data") ?: JSONArray()
            for (i in 0 until a.length()) { val s = a.optJSONObject(i) ?: continue
                out.add(Vid(s.optString("user_login"), s.optString("title"), s.optString("user_name") + (s.optString("game_name").let { g -> if (g.isNotBlank()) " · $g" else "" }) + " · " + fmt(s.optInt("viewer_count")) + " viendo",
                    s.optString("thumbnail_url").replace("{width}", "440").replace("{height}", "248")))
            }
        }
        return out
    }
    private fun fmt(n: Int) = if (n >= 1000) String.format(java.util.Locale.US, if (n >= 10000) "%.0f mil" else "%.1f mil", n / 1000.0).replace(".0 mil", " mil") else n.toString()

    /** YouTube: tendencias del país o búsqueda (API oficial de datos con la clave de la app) */
    fun youtube(ctx: Context, q: String): List<Vid> {
        val k = Uri.encode(ytKey(ctx)); val out = ArrayList<Vid>()
        if (q.isBlank()) {
            val a = getJson("https://www.googleapis.com/youtube/v3/videos?part=snippet&chart=mostPopular&regionCode=CO&maxResults=40&key=$k").optJSONArray("items") ?: JSONArray()
            for (i in 0 until a.length()) { val v = a.optJSONObject(i) ?: continue; val s = v.optJSONObject("snippet") ?: continue
                out.add(Vid(v.optString("id"), s.optString("title"), s.optString("channelTitle"), s.optJSONObject("thumbnails")?.optJSONObject("medium")?.optString("url").orEmpty())) }
        } else {
            val a = getJson("https://www.googleapis.com/youtube/v3/search?part=snippet&type=video&maxResults=40&regionCode=CO&q=" + Uri.encode(q) + "&key=$k").optJSONArray("items") ?: JSONArray()
            for (i in 0 until a.length()) { val v = a.optJSONObject(i) ?: continue; val s = v.optJSONObject("snippet") ?: continue
                val id = v.optJSONObject("id")?.optString("videoId").orEmpty(); if (id.isBlank()) continue
                out.add(Vid(id, android.text.Html.fromHtml(s.optString("title"), 0).toString(), s.optString("channelTitle"), s.optJSONObject("thumbnails")?.optJSONObject("medium")?.optString("url").orEmpty())) }
        }
        return out
    }

    fun favs(ctx: Context, tab: String): List<String> = try { val a = JSONObject(prefs(ctx).getString("streamFavs", "{}") ?: "{}").optJSONArray(tab) ?: JSONArray()
        (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } } catch (_: Exception) { emptyList() }
    fun addFav(ctx: Context, tab: String, ch: String) {
        val o = try { JSONObject(prefs(ctx).getString("streamFavs", "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        val l = (listOf(ch.lowercase()) + favs(ctx, tab).filter { it != ch.lowercase() }).take(30)
        o.put(tab, JSONArray(l)); prefs(ctx).edit().putString("streamFavs", o.toString()).apply()
    }
    fun clean(ch: String) = ch.trim().lowercase().removePrefix("@").replace(Regex("^https?://(www\\.)?(twitch\\.tv|kick\\.com)/"), "").split('/', '?', '#').first()

    /** Abre con el reproductor oficial: YouTube en su app (o su reproductor incrustado), Twitch y Kick con su reproductor incrustado */
    fun play(ctx: Context, tab: String, id: String) {
        if (tab == "youtube") {
            try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$id")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) {}
        } else addFav(ctx, tab, id)
        ctx.startActivity(Intent(ctx, EmbedActivity::class.java).putExtra("tab", tab).putExtra("id", id))
    }
}

/** Pantalla completa con el reproductor oficial incrustado (Twitch, Kick o YouTube si no está su app) */
class EmbedActivity : Activity() {
    private lateinit var web: WebView
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.webViewClient = WebViewClient(); web.webChromeClient = WebChromeClient()
        web.setBackgroundColor(android.graphics.Color.BLACK)
        setContentView(web)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val tab = intent.getStringExtra("tab").orEmpty(); val id = Uri.encode(intent.getStringExtra("id").orEmpty())
        val host = "simank19.github.io"
        val src = when (tab) {
            "kick" -> "https://player.kick.com/$id?autoplay=true&muted=false"
            "youtube" -> "https://www.youtube.com/embed/$id?autoplay=1&playsinline=1"
            else -> "https://player.twitch.tv/?channel=$id&parent=$host&autoplay=true&muted=false"
        }
        val html = "<!DOCTYPE html><html><head><meta name=viewport content='width=device-width,initial-scale=1'></head><body style='margin:0;background:#000;overflow:hidden'>" +
            "<iframe src='$src' allow='autoplay; fullscreen; encrypted-media; picture-in-picture' allowfullscreen style='border:0;width:100vw;height:100vh'></iframe></body></html>"
        web.loadDataWithBaseURL("https://$host/", html, "text/html", "utf-8", null)
    }
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) { finish(); return true }
        return super.onKeyDown(keyCode, event)
    }
    override fun onPause() { super.onPause(); web.onPause() }
    override fun onResume() { super.onResume(); web.onResume() }
    override fun onDestroy() { try { web.destroy() } catch (_: Exception) {}; super.onDestroy() }
}
