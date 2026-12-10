package co.mivibra.tv.nat

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout

/** Navegador de la versión de TV: barra de dirección y un puntero que se mueve con las flechas del control (OK = tocar) */
class BrowserActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var url: EditText
    private lateinit var cursor: Cursor
    private var cx = 0f; private var cy = 0f
    private var lastMove = 0L; private var speed = 1f

    private inner class Cursor(ctx: android.content.Context) : View(ctx) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 4f }
        override fun onDraw(c: Canvas) { c.drawCircle(cx, cy, 14f, fill); c.drawCircle(cx, cy, 14f, ring) }
    }

    private val prefs get() = getSharedPreferences("nat", 0)
    private var blocked = 0
    private lateinit var shield: android.widget.TextView
    private fun adOn() = prefs.getBoolean("adblock", true)

    /** Fondo redondeado que se ilumina con el foco (se ve dónde está el control) */
    private fun pill(radius: Float, base: Int = Color.parseColor("#1E2128")): android.graphics.drawable.StateListDrawable {
        fun g(c: Int, stroke: Int) = android.graphics.drawable.GradientDrawable().apply { cornerRadius = radius; setColor(c); if (stroke != 0) setStroke((3 * resources.displayMetrics.density).toInt(), stroke) }
        return android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), g(Color.WHITE, 0))
            addState(intArrayOf(), g(base, 0))
        }
    }
    private fun iconBtn(t: String, desc: String, f: () -> Unit): android.widget.TextView {
        val d = resources.displayMetrics.density
        return android.widget.TextView(this).apply {
            text = t; textSize = 20f; gravity = Gravity.CENTER; isFocusable = true; contentDescription = desc
            background = pill(100 * d)
            setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(Color.BLACK, Color.WHITE)))
            layoutParams = LinearLayout.LayoutParams((46 * d).toInt(), (46 * d).toInt()).apply { marginEnd = (8 * d).toInt() }
            setOnClickListener { f() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0D0E11")) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), (12 * d).toInt()); setBackgroundColor(Color.parseColor("#14161B")) }
        bar.addView(iconBtn("✕", "Salir") { finish() })
        bar.addView(iconBtn("‹", "Atrás") { if (web.canGoBack()) web.goBack() })
        bar.addView(iconBtn("›", "Adelante") { if (web.canGoForward()) web.goForward() })
        bar.addView(iconBtn("⟳", "Recargar") { web.reload() })
        bar.addView(iconBtn("⌂", "Inicio") { go("https://www.google.com") })
        url = EditText(this).apply {
            setSingleLine(); textSize = 17f; setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#8A8F98")); hint = "Buscar o escribir una dirección"
            imeOptions = EditorInfo.IME_ACTION_GO; setSelectAllOnFocus(true)
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 100 * d; setColor(Color.parseColor("#1E2128")) }
            setPadding((20 * d).toInt(), 0, (20 * d).toInt(), 0)
            setOnFocusChangeListener { v, f -> (v.background as android.graphics.drawable.GradientDrawable).setStroke(if (f) (3 * d).toInt() else 0, Color.WHITE) }
            setOnEditorActionListener { _, _, _ -> go(text.toString()); web.requestFocus(); true }
        }
        bar.addView(url, LinearLayout.LayoutParams(0, (46 * d).toInt(), 1f).apply { marginStart = (4 * d).toInt(); marginEnd = (10 * d).toInt() })
        shield = android.widget.TextView(this).apply {
            textSize = 14f; gravity = Gravity.CENTER; isFocusable = true; background = pill(100 * d)
            setPadding((16 * d).toInt(), 0, (16 * d).toInt(), 0)
            setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(Color.BLACK, Color.WHITE)))
            setOnClickListener { prefs.edit().putBoolean("adblock", !adOn()).apply(); blocked = 0; showShield(); web.reload() }
        }
        bar.addView(shield, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, (46 * d).toInt()))
        showShield()
        root.addView(bar)
        val frame = FrameLayout(this)
        web = WebView(this)
        web.settings.javaScriptEnabled = true; web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false; web.settings.loadWithOverviewMode = true; web.settings.useWideViewPort = true
        web.settings.builtInZoomControls = true; web.settings.displayZoomControls = false
        // Sin ventanas emergentes (la mayoría son publicidad)
        web.settings.javaScriptCanOpenWindowsAutomatically = false; web.settings.setSupportMultipleWindows(false)
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(v: WebView, u: String, f: android.graphics.Bitmap?) { if (!url.hasFocus()) url.setText(u.removePrefix("https://").removePrefix("www.")) }
            override fun shouldInterceptRequest(v: WebView, r: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? {
                if (adOn() && AdBlock.blocked(r.url.host.orEmpty())) {
                    blocked++; runOnUiThread { showShield() }
                    return android.webkit.WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0)))
                }
                return null
            }
            override fun shouldOverrideUrlLoading(v: WebView, r: android.webkit.WebResourceRequest): Boolean = adOn() && AdBlock.blocked(r.url.host.orEmpty())
        }
        cursor = Cursor(this)
        frame.addView(web, FrameLayout.LayoutParams(-1, -1)); frame.addView(cursor, FrameLayout.LayoutParams(-1, -1))
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        frame.post { cx = frame.width / 2f; cy = frame.height / 3f; cursor.invalidate() }
        go(intent.getStringExtra("url") ?: "https://www.google.com")
        web.requestFocus()
    }
    private fun showShield() { shield.text = if (adOn()) "🛡 Anuncios bloqueados" + (if (blocked > 0) " · $blocked" else "") else "🛡 Bloqueo apagado" }

    private fun go(t: String) {
        val s = t.trim(); if (s.isEmpty()) return
        val u = when { s.startsWith("http://") || s.startsWith("https://") -> s
            s.contains('.') && !s.contains(' ') -> "https://$s"
            else -> "https://www.google.com/search?q=" + android.net.Uri.encode(s) }
        web.loadUrl(u)
    }

    private fun tap() {
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, cx, cy, 0); val up = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, cx, cy, 0)
        web.dispatchTouchEvent(down); web.dispatchTouchEvent(up); down.recycle(); up.recycle()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        // Mientras se escribe en la barra, las teclas son de la barra
        if (url.hasFocus()) {
            if (e.action == KeyEvent.ACTION_DOWN && e.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) { web.requestFocus(); return true }
            if (e.keyCode == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP) { web.requestFocus(); return true }
            return super.dispatchKeyEvent(e)
        }
        val k = e.keyCode
        val dir = k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN || k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT
        if (web.hasFocus() && dir) {
            if (e.action == KeyEvent.ACTION_DOWN) {
                val now = SystemClock.uptimeMillis()
                speed = if (now - lastMove < 200) (speed + 0.5f).coerceAtMost(5f) else 1f; lastMove = now
                val step = 18f * speed; val w = cursor.width.toFloat(); val h = cursor.height.toFloat()
                when (k) {
                    KeyEvent.KEYCODE_DPAD_UP -> if (cy <= 30f) { if (web.scrollY > 0) web.scrollBy(0, -(h / 3).toInt()) else { url.requestFocus(); return true } } else cy -= step
                    KeyEvent.KEYCODE_DPAD_DOWN -> if (cy >= h - 30f) web.scrollBy(0, (h / 3).toInt()) else cy += step
                    KeyEvent.KEYCODE_DPAD_LEFT -> cx = (cx - step).coerceAtLeast(10f)
                    KeyEvent.KEYCODE_DPAD_RIGHT -> cx = (cx + step).coerceAtMost(w - 10f)
                }
                cy = cy.coerceIn(10f, h - 10f); cursor.invalidate()
            }
            return true
        }
        if (web.hasFocus() && (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER)) { if (e.action == KeyEvent.ACTION_UP) tap(); return true }
        if (k == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP) { if (web.canGoBack()) web.goBack() else finish(); return true }
        if (k == KeyEvent.KEYCODE_BACK) return true
        return super.dispatchKeyEvent(e)
    }
    override fun onPause() { super.onPause(); web.onPause() }
    override fun onResume() { super.onResume(); web.onResume() }
    override fun onDestroy() { try { web.destroy() } catch (_: Exception) {}; super.onDestroy() }
}


/** Lista de servidores de publicidad y rastreo conocidos (se bloquea el servidor y todos sus subdominios) */
object AdBlock {
    private val HOSTS = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com", "pagead2.googlesyndication.com", "googletagservices.com",
        "amazon-adsystem.com", "adnxs.com", "taboola.com", "outbrain.com", "criteo.com", "criteo.net", "pubmatic.com", "rubiconproject.com", "openx.net",
        "scorecardresearch.com", "popads.net", "popcash.net", "propellerads.com", "adsterra.com", "exoclick.com", "juicyads.com", "mgid.com", "revcontent.com",
        "zedo.com", "moatads.com", "2mdn.net", "adform.net", "smartadserver.com", "yieldmo.com", "sharethrough.com", "onclickads.net", "hilltopads.net",
        "a-ads.com", "clickadu.com", "trafficjunky.net", "adsrvr.org", "casalemedia.com", "bidswitch.net", "quantserve.com", "teads.tv", "media.net",
        "adcolony.com", "applovin.com", "unityads.unity3d.com", "inmobi.com", "vungle.com", "chartboost.com", "adskeeper.com", "adsco.re", "admaven.com",
        "ad-maven.com", "galaksion.com", "monetag.com", "richpush.co", "pushame.com", "onclkds.com", "popunder.net", "popmyads.com", "adcash.com",
        "trafficstars.com", "tsyndicate.com", "realsrv.com", "adspyglass.com", "bebi.com", "highperformanceformat.com", "profitablecpmrate.com",
        "effectiveratecpm.com", "displayvertising.com", "dolohen.com", "mnaspm.com", "adsafeprotected.com", "doubleverify.com")
    fun blocked(host: String): Boolean {
        var h = host.lowercase()
        while (h.contains('.')) { if (h in HOSTS) return true; h = h.substringAfter('.') }
        return false
    }
}
