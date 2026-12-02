package com.metavitae.nightlifelab

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.WindowManager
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
 * The page keeps the night (lineup, matches, winners) and tells Android what to draw and what to send to the TVs.
 */
class ConsoleActivity : Activity() {
    private lateinit var web: WebView
    private var venue: VenueGL? = null
    private var askedInstall = false
    @Volatile private var pageReady = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Diary.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(this)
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
        Diary.note("console opened")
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
    override fun onPause() { super.onPause(); venue?.pause() }
    override fun onDestroy() { super.onDestroy(); venue?.close(); if (isFinishing) { Net.listener = null; Net.stop() } }
    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) { super.onRequestPermissionsResult(c, p, r) }

    /** call window.nl.<name>(json) on the page */
    private fun page(name: String, json: String) {
        if (!pageReady) return
        runOnUiThread { web.evaluateJavascript("window.nl && nl.$name($json)", null) }
    }
    private fun pushPeers() {
        val o = JSONObject()
            .put("tvs", JSONArray().apply { Net.tvs().forEach { put(JSONObject().put("name", it.name).put("via", it.via?.title ?: "")) } })
            .put("games", JSONArray().apply { Net.games().forEach { put(JSONObject().put("name", it.name).put("via", it.via?.title ?: "")) } })
        page("peers", o.toString())
    }

    inner class Bridge {
        @JavascriptInterface fun cmd(s: String) {
            val o = try { JSONObject(s) } catch (e: Exception) { return }
            val v = venue
            when (o.optString("do")) {
                "tower" -> v?.setTower(o.optJSONArray("blocks") ?: JSONArray())
                "tv" -> Net.sendTv(o.optJSONObject("state")?.toString() ?: return)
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
