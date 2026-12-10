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

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0D0C0B")) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt()) }
        fun btn(t: String, f: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; textSize = 16f; setOnClickListener { f() } }
        bar.addView(btn("‹ Salir") { finish() })
        bar.addView(btn("◀") { if (web.canGoBack()) web.goBack() })
        bar.addView(btn("▶") { if (web.canGoForward()) web.goForward() })
        bar.addView(btn("⟳") { web.reload() })
        bar.addView(btn("Inicio") { go("https://www.google.com") })
        url = EditText(this).apply {
            setSingleLine(); textSize = 16f; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); hint = "Escribe una dirección o lo que quieras buscar"
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ -> go(text.toString()); web.requestFocus(); true }
        }
        bar.addView(url, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar)
        val frame = FrameLayout(this)
        web = WebView(this)
        web.settings.javaScriptEnabled = true; web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false; web.settings.loadWithOverviewMode = true; web.settings.useWideViewPort = true
        web.settings.builtInZoomControls = true; web.settings.displayZoomControls = false
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(v: WebView, u: String, f: android.graphics.Bitmap?) { if (!url.hasFocus()) url.setText(u) }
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
