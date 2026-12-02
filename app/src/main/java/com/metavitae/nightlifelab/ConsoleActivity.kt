package com.metavitae.nightlifelab

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.widget.LinearLayout
import android.widget.TextView
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.FrameLayout
import com.google.ar.core.ArCoreApk
import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The MC's console: the camera view of the bar (VenueGL) with the pixel page (console.html) on top.
 * The page keeps the night (lineup, matches, winners) and tells Android what to draw and what the TVs show.
 *
 * TVs (founder Dec 2 2026: no TV sticks; route 3 + the browser):
 * - This phone is cast to the TV (Android's Cast). Between matches it shows the TV screen (landscape); during a match the
 *   game's own WATCH screen opens on this phone, with the NEXT banner drawn over it now and then.
 * - Any TV's browser can open LiveServer's page instead, with the live picture of the match.
 * - A game does NOT have to be installed on this phone (founder Dec 2 2026: "Just the way for it to get what it needs").
 *   Any game, on any phone, hands Nightlife what it needs through LiveServer's door: its live picture, result, "free", sign-ups.
 * - If a game IS installed here with a WATCH screen, Start opens it; after its own celebration it opens Nightlife again
 *   with action com.kithe.nightlife.FREE (extras: match, result = the end-result JSON): "free to go to the next match".
 */
class ConsoleActivity : Activity() {
    private lateinit var web: WebView
    private var venue: VenueGL? = null
    private var askedInstall = false
    @Volatile private var pageReady = false
    private val h = Handler(Looper.getMainLooper())
    private var front = false
    private var watching = false
    private var overlay: View? = null
    private var overlayBanner = 0
    private var lastBanner = 0

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Diary.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // draw into the camera-hole edge too (sideways TV screen): the colours reach the edge, the words keep clear (page)
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        window.decorView.setBackgroundColor(INK)                      // never the theme's grey behind the page
        val root = FrameLayout(this).apply { setBackgroundColor(INK) }
        // the TV screen's words keep clear of the camera hole: Android's own numbers, sent to the page (CSS px)
        root.setOnApplyWindowInsetsListener { v, ins ->
            val c = ins.displayCutout; val d = resources.displayMetrics.density
            page("safe", JSONObject().put("l", (c?.safeInsetLeft ?: 0) / d).put("r", (c?.safeInsetRight ?: 0) / d).toString())
            v.onApplyWindowInsets(ins)
        }
        web = WebView(this).apply {
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true
            setBackgroundColor(Color.TRANSPARENT); setLayerType(View.LAYER_TYPE_HARDWARE, null)
            addJavascriptInterface(Bridge(), "NLB")
        }
        setContentView(root)
        root.addView(web)
        web.webViewClient = object : android.webkit.WebViewClient() {
            override fun onPageFinished(v: WebView?, url: String?) { pageReady = true; pushPeers() }
        }
        web.loadUrl("file:///android_asset/web/console.html")
        Net.listener = object : Net.Listener {
            override fun result(json: String) = page("result", json)
            override fun join(json: String) = page("join", json)
            override fun peersChanged() = pushPeers()
        }
        Net.startHost(this)
        LiveServer.listener = object : LiveServer.Listener {          // games talking through Nightlife's door (HTTP)
            override fun result(json: String) = page("result", json)
            override fun free(json: String) = runOnUiThread { watching = false; hideOverlay(); page("free", json) }
            override fun join(json: String) = page("join", json)
        }
        LiveServer.start(assets)
        h.post(object : Runnable { override fun run() {
            page("server", JSONObject().put("url", LiveServer.url()).put("viewers", LiveServer.viewers()).put("live", LiveServer.live).put("feed", LiveServer.feed()).put("onAir", LiveServer.onAir()).toString())
            h.postDelayed(this, 2000)
        } })
        Diary.note("console opened")
        free(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); free(i) }

    /** the game's WATCH screen is done (its celebration ended): free to go to the next match */
    private fun free(i: Intent?) {
        if (i?.action != FREE) return
        watching = false; hideOverlay()
        val match = i.getStringExtra("match") ?: ""
        val result = i.getStringExtra("result")?.let { r -> try { JSONObject(r) } catch (_: Exception) { Diary.note("free: result not readable"); null } }
        Diary.note("FREE from the game · match $match · result ${result?.toString()?.take(160) ?: "none"}")
        val o = JSONObject().put("match", match); if (result != null) o.put("result", result)
        h.postDelayed({ page("free", o.toString()) }, if (pageReady) 0 else 1500)
    }

    override fun onResume() {
        super.onResume()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1); return
        }
        try {
            if (ArCoreApk.getInstance().requestInstall(this, !askedInstall) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) { askedInstall = true; return }
        } catch (e: Exception) { Diary.note("Google AR not available: ${e.javaClass.simpleName}"); return }
        val v = venue ?: VenueGL(this) { name, json -> page(name, json) }.also { venue = it; (web.parent as FrameLayout).addView(it.view, 0) }
        if (!v.resume()) page("venue", JSONObject().put("tracking", false).put("planes", 0).put("picture", "none").put("failed", v.failed).toString())
    }
    override fun onStart() { super.onStart(); front = true; hideOverlay() }
    override fun onStop() { super.onStop(); front = false }
    override fun onPause() { super.onPause(); venue?.pause() }
    override fun onDestroy() {
        super.onDestroy(); venue?.close(); hideOverlay()
        if (isFinishing) { Net.listener = null; Net.stop(); stopService(Intent(this, LiveService::class.java)) }
    }
    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) { super.onRequestPermissionsResult(c, p, r) }

    @Deprecated("Activity result")
    override fun onActivityResult(req: Int, code: Int, data: Intent?) {
        super.onActivityResult(req, code, data)
        if (req != CAPTURE) return
        if (code != RESULT_OK || data == null) { Diary.note("live picture: the MC said no"); return }
        startForegroundService(Intent(this, LiveService::class.java).putExtra("code", code).putExtra("data", data))
    }

    /** the game's own spectator screen, on this phone (cast to the TV and streamed to TV browsers) */
    private fun watch(o: JSONObject) {
        val pkg = o.optString("pkg"); val name = o.optString("name")
        val i = Intent(WATCH).setPackage(pkg).putExtra("bar", "Nightlife Lab").putExtra("code", o.optString("code")).putExtra("match", o.optString("match"))
        val opened = pkg.isNotEmpty() && packageManager.queryIntentActivities(i, 0).isNotEmpty() &&
            try { startActivity(i); true } catch (e: Exception) { Diary.note("WATCH failed: ${e.javaClass.simpleName}"); false }
        watching = opened
        Diary.note(if (opened) "WATCH opened: $pkg match ${o.optString("match")}" else "no WATCH screen for $name ($pkg) on this phone")
        page("watch", JSONObject().put("opened", opened).put("name", name).toString())
    }

    /** over the game's WATCH screen: the NEXT banner, whenever the page raises a new one */
    private fun tvState(st: JSONObject) {
        val bn = st.optJSONObject("banner")
        if (bn == null) { lastBanner = 0; return }
        val id = bn.optInt("id")
        if (id != lastBanner) { lastBanner = id; if (!front && watching) showOverlay(bn.optString("text"), bn.optInt("secs", 10)) }
    }

    private fun showOverlay(text: String, secs: Int) {
        if (!Settings.canDrawOverlays(this)) { Diary.note("banner over the game: no 'display over other apps' permission"); return }
        hideOverlay()
        val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt() }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bar.addView(LinearLayout(this).apply {                        // the five-colour band
            for (c in intArrayOf(0xFFFFE16A.toInt(), 0xFFFBBE36.toInt(), 0xFFF7932F.toInt(), 0xFFF2662A.toInt(), 0xFFE8361B.toInt()))
                addView(View(this@ConsoleActivity).apply { setBackgroundColor(c) }, LinearLayout.LayoutParams(0, dp(5f), 1f))
        })
        val row = LinearLayout(this).apply { setBackgroundColor(0xFFFFF6E5.toInt()); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(24f), dp(10f), dp(24f), dp(10f)) }
        val nx = text.startsWith("Next · ")
        row.addView(TextView(this).apply { this.text = if (nx) "NEXT" else "TONIGHT"; setTextColor(0xFFFFE16A.toInt()); setBackgroundColor(0xFF14110F.toInt())
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f)); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); typeface = android.graphics.Typeface.MONOSPACE })
        val words = if (nx) text.removePrefix("Next · ") else text
        row.addView(TextView(this).apply {                           // sliding, like the TV page's banner
            this.text = List(4) { words }.joinToString("      ◆      ", postfix = "      ◆      ")
            setTextColor(0xFF14110F.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f); typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(14f), 0, 0, 0); isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1; isHorizontalFadingEdgeEnabled = true; isSelected = true
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(row)
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.BOTTOM; layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        try { windowManager.addView(bar, lp); overlay = bar; bar.translationY = dp(90f).toFloat(); bar.animate().translationY(0f).setDuration(260).start() }
        catch (e: Exception) { Diary.note("banner over the game failed: ${e.javaClass.simpleName}") }
        val mine = bar
        h.postDelayed({ if (overlay === mine) hideOverlay() }, secs * 1000L)
    }
    private fun hideOverlay() { overlay?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }; overlay = null }

    /** call window.nl.<name>(json) on the page */
    /** TV screen on: sideways and the whole screen (no status or navigation bar, page reaches the camera-hole edge). Off: the console as before. */
    private var faceOn = false
    private fun face(on: Boolean) {
        faceOn = on
        requestedOrientation = if (on) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        WindowCompat.setDecorFitsSystemWindows(window, !on)
        val ctl = WindowInsetsControllerCompat(window, window.decorView)
        if (on) { ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; ctl.hide(WindowInsetsCompat.Type.systemBars()) }
        else ctl.show(WindowInsetsCompat.Type.systemBars())
        window.decorView.requestApplyInsets()
    }

    /** back from a game's WATCH screen or a swipe: the TV screen stays whole */
    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has && faceOn) face(true) }

    private fun page(name: String, json: String) {
        if (!pageReady) return
        runOnUiThread { web.evaluateJavascript("window.nl && nl.$name($json)", null) }
    }
    private fun pushPeers() {
        val o = JSONObject()
            .put("games", JSONArray().apply { Net.games().forEach { put(JSONObject().put("name", it.name).put("via", it.via?.title ?: "")) } })
        page("peers", o.toString())
    }

    companion object {
        const val WATCH = "com.kithe.nightlife.WATCH"
        const val FREE = "com.kithe.nightlife.FREE"
        const val INK = 0xFF14110F.toInt()
        private const val CAPTURE = 41
    }

    inner class Bridge {
        @JavascriptInterface fun cmd(s: String) {
            val o = try { JSONObject(s) } catch (e: Exception) { return }
            val v = venue
            when (o.optString("do")) {
                "tower" -> v?.setTower(o.optJSONArray("blocks") ?: JSONArray())
                "tv" -> {
                    val st = o.optJSONObject("state") ?: return
                    LiveServer.state = st.toString()
                    val now = st.optJSONObject("now")
                    LiveServer.match = if (st.optString("phase") == "live" && now != null)
                        JSONObject().put("match", now.optString("match")).put("game", now.optString("game")).put("label", now.optString("label")).toString() else "{}"
                    runOnUiThread { tvState(st) }
                }
                "watch" -> runOnUiThread { watch(o) }
                "code" -> { LiveServer.code = o.optString("code"); LiveServer.codeUntil = o.optString("until") }
                "face" -> runOnUiThread { face(o.optBoolean("on")) }
                "capture" -> runOnUiThread {
                    if (LiveServer.live) return@runOnUiThread
                    @Suppress("DEPRECATION") startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), CAPTURE)
                }
                "picture" -> v?.picture()
                "placeTower" -> v?.placeTower()
                "addTv" -> v?.addTv()
                "removeTv" -> v?.removeTv(o.optInt("id"))
                "forget" -> v?.forget()
            }
            if (o.optString("do") !in setOf("tower", "tv")) Diary.note("MC: ${o.optString("do")}")
        }
        /** Lab stand-in for today's player code: 4 letters from the week's code and the bar day.
         *  How the games check it (offline, at the bar) is not decided yet; this is only the console's side. */
        @JavascriptInterface fun dayCode(weekly: String, day: String): String {
            if (weekly.isEmpty()) return ""
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(weekly.toByteArray(), "HmacSHA256")) }
            val h = mac.doFinal("nightlife-day|$day".toByteArray())
            val abc = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"                    // no 0/O or 1/I: read aloud in a loud bar
            return (0 until 4).joinToString("") { abc[(h[it].toInt() and 0xFF) % abc.length].toString() }
        }
    }
}
