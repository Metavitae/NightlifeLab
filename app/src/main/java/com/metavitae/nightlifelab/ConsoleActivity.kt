package com.metavitae.nightlifelab

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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
 * - This phone is cast to the TV (Android's Cast) and shows the TV screen (landscape): what's on now and next, and during a
 *   match the live picture. Founder Dec 2 2026: "We don't need to draw" - the live picture is the players' and spectators'
 *   own phone views, in turn (LiveServer: /cam, onAir). No game opens a WATCH screen here any more.
 * - Any TV's browser can open LiveServer's page instead, with the live picture of the match.
 * - A game does NOT have to be installed on this phone (founder Dec 2 2026: "Just the way for it to get what it needs").
 *   Any game, on any phone, hands Nightlife what it needs through LiveServer's door: its live picture, result, "free", sign-ups.
 * - A game may still say "free to go to the next match" by an intent here: action com.kithe.nightlife.FREE (extras: match, result).
 * - NightService keeps the door and the link alive when this phone is locked or shows another app.
 */
class ConsoleActivity : Activity() {
    private lateinit var web: WebView
    private var venue: VenueGL? = null
    private var askedInstall = false
    private val prefs by lazy { getSharedPreferences("console", MODE_PRIVATE) }
    @Volatile private var pageReady = false
    private val h = Handler(Looper.getMainLooper())
    private var front = false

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
            override fun onPageFinished(v: WebView?, url: String?) { pageReady = true; pushPeers(); if (noAr != null) sendNoAr() }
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
            override fun free(json: String) = page("free", json)
            override fun join(json: String) = page("join", json)
        }
        LiveServer.start(assets)
        startForegroundService(Intent(this, NightService::class.java))
        h.post(object : Runnable { override fun run() {
            page("server", JSONObject().put("url", LiveServer.url()).put("viewers", LiveServer.viewers()).put("live", LiveServer.live).put("feed", LiveServer.feed()).put("onAir", LiveServer.onAir())
                .put("ready", LiveServer.ready()).toString())
            h.postDelayed(this, 2000)
        } })
        Diary.note("console opened")
        free(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); free(i) }

    /** a game on this phone says (by intent) its celebration ended: free to go to the next match */
    private fun free(i: Intent?) {
        if (i?.action != FREE) return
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
        if (noAr != null) return
        // a phone once found without Google AR stays that way: never send the MC to the Play Store again
        if (prefs.getBoolean("noAr", false)) { noAr = "remembered"; sendNoAr(); return }
        arCheck(0)
    }
    /** Android may first answer "still checking" (UNKNOWN_CHECKING), above all on a fresh start or right after an update.
     *  Wait for a real answer (up to ~6 s); only a phone that CAN have Google AR is ever offered the install. */
    private fun arCheck(tries: Int) {
        if (noAr != null || !front) return
        val avail = try { ArCoreApk.getInstance().checkAvailability(this) } catch (_: Exception) { null }
        if (avail != null && avail.isTransient && tries < 20) { h.postDelayed({ arCheck(tries + 1) }, 300); return }
        if (avail == null || avail.isUnsupported || avail.isTransient || avail == ArCoreApk.Availability.UNKNOWN_ERROR) {
            noAr = avail?.name ?: "check failed"
            if (avail != null && avail.isUnsupported) prefs.edit().putBoolean("noAr", true).apply()
            sendNoAr(); return
        }
        try {
            if (ArCoreApk.getInstance().requestInstall(this, !askedInstall) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) { askedInstall = true; return }
        } catch (e: Exception) { noAr = e.javaClass.simpleName; sendNoAr(); return }
        val v = venue ?: VenueGL(this) { name, json -> page(name, json) }.also { venue = it; (web.parent as FrameLayout).addView(it.view, 0) }
        if (!v.resume()) page("venue", JSONObject().put("tracking", false).put("planes", 0).put("picture", "none").put("failed", v.failed).toString())
    }
    /** a phone without Google AR (the POCO): no venue scan or room pins, straight to the night (lineup, codes, TVs) */
    private var noAr: String? = null
    private fun sendNoAr() {
        Diary.note("no Google AR on this phone ($noAr): the night runs without the venue scan")
        page("venue", JSONObject().put("noAr", true).put("tracking", false).put("planes", 0).put("picture", "none").toString())
    }
    override fun onStart() { super.onStart(); front = true }
    override fun onStop() { super.onStop(); front = false }
    override fun onPause() { super.onPause(); venue?.pause() }
    override fun onDestroy() {
        super.onDestroy(); venue?.close()
        if (isFinishing) { Net.listener = null; Net.stop(); stopService(Intent(this, NightService::class.java)) }
    }
    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) { super.onRequestPermissionsResult(c, p, r) }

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

    /** back from another app or a swipe: the TV screen stays whole */
    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has && faceOn) face(true) }

    /** call window.nl.<name>(json) on the page */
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
        const val FREE = "com.kithe.nightlife.FREE"
        const val INK = 0xFF14110F.toInt()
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
                }
                "code" -> { LiveServer.code = o.optString("code"); LiveServer.codeUntil = o.optString("until") }
                "face" -> runOnUiThread { face(o.optBoolean("on")) }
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
