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

    // ---- Música: canciones, videos y listas de YouTube ----
    private fun html(t: String) = android.text.Html.fromHtml(t, 0).toString()
    /** Respuesta guardada en el equipo: el cupo diario de búsquedas de YouTube lo comparten todos los usuarios */
    private fun ytJson(ctx: Context, path: String, hours: Int): JSONObject {
        val f = java.io.File(java.io.File(ctx.cacheDir, "ytm").also { it.mkdirs() }, Integer.toHexString(path.hashCode()) + "_" + path.length + ".json")
        fun old() = try { if (f.exists()) JSONObject(f.readText()).takeIf { it.optString("_p") == path } else null } catch (_: Exception) { null }
        val age = System.currentTimeMillis() - f.lastModified()
        if (f.exists() && age < hours * 3600_000L) old()?.let { return it }
        return try {
            val j = getJson("https://www.googleapis.com/youtube/v3/$path&key=" + Uri.encode(ytKey(ctx))).put("_p", path)
            try { val t = java.io.File(f.path + ".tmp"); t.writeText(j.toString()); t.renameTo(f); f.parentFile?.listFiles()?.takeIf { it.size > 200 }?.sortedBy { it.lastModified() }?.take(60)?.forEach { it.delete() } } catch (_: Exception) {}
            j
        } catch (e: Exception) { (if (age < 25 * 86400_000L) old() else null) ?: throw e }
    }
    private fun vids(j: JSONObject): List<Vid> { val a = j.optJSONArray("items") ?: JSONArray()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { v -> val s = v.optJSONObject("snippet") ?: return@mapNotNull null
            val o = v.optJSONObject("id"); val pl = o?.optString("playlistId").orEmpty()
            val id = if (pl.isNotBlank()) "pl:$pl" else s.optJSONObject("resourceId")?.optString("videoId")?.takeIf { it.isNotBlank() } ?: (if (o != null) o.optString("videoId") else v.optString("id"))
            if (id.isBlank() || s.optString("title") == "Private video" || s.optString("title") == "Deleted video") return@mapNotNull null
            Vid(id, html(s.optString("title")), (if (pl.isNotBlank()) "Lista · " else "") + html(s.optString("videoOwnerChannelTitle").ifBlank { s.optString("channelTitle") }), s.optJSONObject("thumbnails")?.let { t -> (t.optJSONObject("medium") ?: t.optJSONObject("default"))?.optString("url") }.orEmpty()) } }
    /** Sin búsqueda: lo más escuchado. Con búsqueda: canciones y videos (solo los que se pueden ver aquí) y al final las listas */
    fun music(ctx: Context, q: String, kids: Boolean = false): List<Vid> {
        if (q.isBlank()) return vids(ytJson(ctx, "videos?part=snippet&chart=mostPopular&videoCategoryId=10&regionCode=CO&maxResults=50", 6))
        val all = vids(ytJson(ctx, "search?part=snippet&type=video,playlist&maxResults=50&regionCode=CO&relevanceLanguage=es&safeSearch=" + (if (kids) "strict" else "moderate") + "&q=" + Uri.encode(q), 168))
        val (pls, vs) = all.partition { it.id.startsWith("pl:") }
        if (vs.isEmpty()) return pls
        val good = try {
            val a = ytJson(ctx, "videos?part=snippet,status&id=" + vs.joinToString(",") { it.id }, 48).optJSONArray("items") ?: JSONArray()
            val by = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.associateBy { it.optString("id") }
            val ok = vs.filter { v -> by[v.id]?.let { it.optJSONObject("status")?.optBoolean("embeddable", true) != false } == true }
            ok.filter { by[it.id]?.optJSONObject("snippet")?.optString("categoryId") == "10" }.let { if (it.size >= 4) it else ok }
        } catch (_: Exception) { vs }
        return good + pls
    }
    fun playlist(ctx: Context, id: String): List<Vid> { val out = ArrayList<Vid>(); var tok = ""
        for (n in 0 until 4) { val j = try { ytJson(ctx, "playlistItems?part=snippet&maxResults=50&playlistId=" + Uri.encode(id) + (if (tok.isNotBlank()) "&pageToken=$tok" else ""), 48) } catch (e: Exception) { if (out.isEmpty()) throw e; break }
            out.addAll(vids(j)); tok = j.optString("nextPageToken"); if (tok.isBlank()) break }
        return out }

    fun favs(ctx: Context, tab: String): List<String> = try { val a = JSONObject(prefs(ctx).getString("streamFavs", "{}") ?: "{}").optJSONArray(tab) ?: JSONArray()
        (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } } catch (_: Exception) { emptyList() }
    fun addFav(ctx: Context, tab: String, ch: String) {
        val o = try { JSONObject(prefs(ctx).getString("streamFavs", "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        val l = (listOf(ch.lowercase()) + favs(ctx, tab).filter { it != ch.lowercase() }).take(30)
        o.put(tab, JSONArray(l)); prefs(ctx).edit().putString("streamFavs", o.toString()).apply()
    }
    fun clean(ch: String) = ch.trim().lowercase().removePrefix("@").replace(Regex("^https?://(www\\.)?(twitch\\.tv|kick\\.com)/"), "").split('/', '?', '#').first()

    /** Abre con el reproductor oficial: YouTube en su app (o su reproductor incrustado), Twitch y Kick con su reproductor incrustado */
    fun playList(ctx: Context, l: List<Vid>, i: Int) {
        val from = maxOf(0, i - 20); val q = l.drop(from).take(150)
        ctx.startActivity(Intent(ctx, EmbedActivity::class.java).putExtra("tab", "youtube").putExtra("id", l[i].id).putExtra("ids", q.map { it.id }.toTypedArray()).putExtra("names", q.map { it.title }.toTypedArray()).putExtra("at", i - from))
    }
    fun play(ctx: Context, tab: String, id: String) {
        // YouTube se ve dentro de la app con su reproductor oficial incrustado; si el dueño del video no permite incrustarlo, se abre la app de YouTube
        if (tab != "youtube") addFav(ctx, tab, id)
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
        val root = android.widget.FrameLayout(this); root.addView(web)
        hint = android.widget.TextView(this).apply { setTextColor(android.graphics.Color.WHITE); textSize = 18f; setPadding(36, 20, 36, 20)
            background = android.graphics.drawable.GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = 40f }; visibility = View.GONE }
        root.addView(hint, android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL).apply { bottomMargin = 60 })
        setContentView(root)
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
        yt = tab == "youtube"; ytId = intent.getStringExtra("id").orEmpty()
        ids = intent.getStringArrayExtra("ids") ?: emptyArray(); names = intent.getStringArrayExtra("names") ?: emptyArray(); at = intent.getIntExtra("at", 0)
        val html = if (yt) ytPage(id) else "<!DOCTYPE html><html><head><meta name=viewport content='width=device-width,initial-scale=1'></head><body style='margin:0;background:#000;overflow:hidden'>" +
            "<iframe src='$src' allow='autoplay; fullscreen; encrypted-media; picture-in-picture' allowfullscreen style='border:0;width:100vw;height:100vh'></iframe></body></html>"
        if (yt) web.addJavascriptInterface(object {
            // En una lista, la que no se puede ver aquí se salta; un video suelto se abre en la app de YouTube
            @android.webkit.JavascriptInterface fun blocked() { runOnUiThread { if (ids.size > 1) { if (++skips <= 8) step(1) else finish() } else openApp() } }
            @android.webkit.JavascriptInterface fun ended() { runOnUiThread { if (ids.size > 1) step(1) } }
            @android.webkit.JavascriptInterface fun playing() { runOnUiThread { skips = 0 } }
            @android.webkit.JavascriptInterface fun state(s: String) { runOnUiThread { hint.text = s; hint.visibility = if (s.isBlank()) View.GONE else View.VISIBLE } }
        }, "NatYT")
        web.loadDataWithBaseURL("https://$host/", html, "text/html", "utf-8", null)
    }
    private var yt = false; private var ytId = ""; private lateinit var hint: android.widget.TextView
    private var ids: Array<String> = emptyArray(); private var names: Array<String> = emptyArray(); private var at = 0; private var skips = 0
    /** Siguiente o anterior de la cola de música */
    private fun step(d: Int) {
        val n = at + d; if (n < 0) return; if (n >= ids.size) { finish(); return }
        at = n; ytId = ids[n]
        web.evaluateJavascript("go(" + JSONObject.quote(ytId) + "," + JSONObject.quote(names.getOrElse(n) { "" }) + ")", null)
    }
    private fun openApp() {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$ytId"))) } catch (_: Exception) { android.widget.Toast.makeText(this, "Este video no se puede ver aquí", android.widget.Toast.LENGTH_LONG).show() }
        finish()
    }
    /** Reproductor oficial de YouTube (API IFrame) manejado con el control remoto */
    private val tip get() = if (ids.size > 1) "OK pausa · ◀ ▶ 10 s · ▲ anterior · ▼ siguiente" else "OK pausa · ◀ ▶ 10 s · ▲ ▼ volumen"
    private fun ytPage(id: String) = """<!DOCTYPE html><html><head><meta name=viewport content='width=device-width,initial-scale=1'></head>
<body style='margin:0;background:#000;overflow:hidden'><div id=p></div>
<script>
var P,T=0;function st(s){NatYT.state(s);clearTimeout(T);if(s)T=setTimeout(function(){NatYT.state('')},1800)}
function onYouTubeIframeAPIReady(){P=new YT.Player('p',{width:'100%',height:'100%',videoId:'$id',playerVars:{autoplay:1,playsinline:1,rel:0,fs:0},
events:{onReady:function(e){e.target.playVideo();st('$tip')},onError:function(e){if(e.data==101||e.data==150||e.data==153)NatYT.blocked();else if(e.data==100||e.data==2||e.data==5)NatYT.blocked();else st('No se pudo reproducir este video')},onStateChange:function(e){if(e.data===0)NatYT.ended();if(e.data===1)NatYT.playing()}}});
document.getElementById('p').style.cssText='position:fixed;inset:0;width:100vw;height:100vh'}
function go(i,n){if(P&&P.loadVideoById){P.loadVideoById(i);st('♪ '+n)}}
function k(c){if(!P||!P.getPlayerState)return;var t=P.getCurrentTime()||0;
if(c=='ok'){if(P.getPlayerState()==1){P.pauseVideo();st('Pausa')}else{P.playVideo();st('')}}
else if(c=='l'){P.seekTo(Math.max(0,t-10),true);st('−10 s')}else if(c=='r'){P.seekTo(t+10,true);st('+10 s')}
else if(c=='u'){P.unMute();P.setVolume(Math.min(100,P.getVolume()+10));st('Volumen '+P.getVolume())}else if(c=='d'){P.setVolume(Math.max(0,P.getVolume()-10));st('Volumen '+P.getVolume())}}
</script><script src='https://www.youtube.com/iframe_api'></script></body></html>"""
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) { finish(); return true }
        if (yt && ids.size > 1) when (keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP -> { step(1); return true }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN -> { step(-1); return true }
        }
        if (yt) {
            val c = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> "ok"
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> "l"
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "r"
                KeyEvent.KEYCODE_DPAD_UP -> "u"; KeyEvent.KEYCODE_DPAD_DOWN -> "d"
                else -> null
            }
            if (c != null) { web.evaluateJavascript("k('$c')", null); return true }
        }
        return super.onKeyDown(keyCode, event)
    }
    override fun onPause() { super.onPause(); web.onPause() }
    override fun onResume() { super.onResume(); web.onResume() }
    override fun onDestroy() { try { web.destroy() } catch (_: Exception) {}; super.onDestroy() }
}
