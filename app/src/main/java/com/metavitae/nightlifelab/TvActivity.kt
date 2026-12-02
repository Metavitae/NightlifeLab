package com.metavitae.nightlifelab

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.WebView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

/**
 * A bar TV (a TV stick on the bar's Wi-Fi; the POCO stands in for tests). Shows tv.html: what's playing, the winners,
 * what's next, tonight's lineup, and the lower "Next" banner.
 * When a match is live and its game is installed here with a WATCH screen (Nightlife's TV feed note, Dec 2 2026),
 * the game's own WATCH screen is opened on top, and the "Next" banner is drawn over it. When the match ends, the
 * TV comes back to Nightlife (the winners).
 */
class TvActivity : Activity() {
    private lateinit var web: WebView
    @Volatile private var pageReady = false
    private val h = Handler(Looper.getMainLooper())
    private var watching: String? = null          // match id whose WATCH screen was opened
    private var overlay: View? = null
    private var overlayText: TextView? = null
    private var overlayBanner = 0
    private var front = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Diary.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_FULLSCREEN)
        web = WebView(this).apply { settings.javaScriptEnabled = true; setBackgroundColor(0xFF14110F.toInt()) }
        web.webViewClient = object : android.webkit.WebViewClient() { override fun onPageFinished(v: WebView?, url: String?) { pageReady = true } }
        web.loadUrl("file:///android_asset/web/tv.html")
        setContentView(web)
        Net.listener = object : Net.Listener { override fun tvState(json: String) = h.post { state(json) }.let { } }
        Net.startTv(this)
        if (!Settings.canDrawOverlays(this)) Diary.note("TV: no permission to draw over other apps; the Next banner will not show over a game's WATCH screen")
        Diary.note("TV opened")
    }
    override fun onResume() { super.onResume(); front = true; hideOverlay() }
    override fun onPause() { super.onPause(); front = false }
    override fun onDestroy() { super.onDestroy(); hideOverlay(); if (isFinishing) { Net.listener = null; Net.stop() } }

    private fun state(json: String) {
        if (pageReady) web.evaluateJavascript("tv.state($json)", null)
        val s = try { JSONObject(json) } catch (e: Exception) { return }
        val live = s.optString("phase") == "live"
        val now = s.optJSONObject("now")
        val pkg = now?.optString("pkg").orEmpty()
        val match = if (now != null) now.optString("game") + "|" + now.optString("label") else null
        if (live && match != null && match != watching && pkg.isNotEmpty()) openWatch(pkg, match)
        if (!live && watching != null) {                 // match over: back to Nightlife for the winners
            watching = null
            Diary.note("TV: match over, back to Nightlife")
            startActivity(Intent(this, TvActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        // over a game's WATCH screen: the Next banner, while the console shows it
        val bn = s.optJSONObject("banner")
        if (!front && watching != null && bn != null) { if (bn.optInt("id") != overlayBanner) { overlayBanner = bn.optInt("id"); showOverlay(bn.optString("text"), bn.optInt("secs", 10)) } }
        else if (bn == null) hideOverlay()
    }

    /** the game's own spectator screen, if this device has the game with a WATCH screen; otherwise Nightlife stays */
    private fun openWatch(pkg: String, match: String) {
        val i = Intent("com.kithe.nightlife.WATCH").setPackage(pkg)
            .putExtra("bar", "Nightlife Lab").putExtra("match", match).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (packageManager.queryIntentActivities(i, 0).isEmpty()) { Diary.note("TV: $pkg has no WATCH screen here, Nightlife shows the match"); watching = null; return }
        watching = match
        try { startActivity(i); Diary.note("TV: opened $pkg WATCH for $match") } catch (e: Exception) { Diary.note("TV: WATCH failed ${e.javaClass.simpleName}"); watching = null }
    }

    private fun showOverlay(text: String, secs: Int) {
        if (!Settings.canDrawOverlays(this)) return
        hideOverlay()
        val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt() }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bar.addView(LinearLayout(this).apply {                        // the five-colour band
            for (c in intArrayOf(0xFFFFE16A.toInt(), 0xFFFBBE36.toInt(), 0xFFF7932F.toInt(), 0xFFF2662A.toInt(), 0xFFE8361B.toInt()))
                addView(View(this@TvActivity).apply { setBackgroundColor(c) }, LinearLayout.LayoutParams(0, dp(6f), 1f))
        })
        val row = LinearLayout(this).apply { setBackgroundColor(0xFFFFF6E5.toInt()); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(32f), dp(14f), dp(32f), dp(14f)) }
        val nx = text.startsWith("Next · ")
        row.addView(TextView(this).apply { this.text = if (nx) "NEXT" else "TONIGHT"; setTextColor(0xFFFFE16A.toInt()); setBackgroundColor(0xFF14110F.toInt())
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f)); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); typeface = android.graphics.Typeface.MONOSPACE })
        overlayText = TextView(this).apply { this.text = if (nx) text.removePrefix("Next · ") else text; setTextColor(0xFF14110F.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f); typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(dp(20f), 0, 0, 0) }
        row.addView(overlayText)
        bar.addView(row)
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.BOTTOM }
        try { windowManager.addView(bar, lp); overlay = bar; bar.translationY = dp(120f).toFloat(); bar.animate().translationY(0f).setDuration(260).start() }
        catch (e: Exception) { Diary.note("TV: banner over the game failed ${e.javaClass.simpleName}") }
        h.postDelayed({ hideOverlay() }, secs * 1000L)
    }
    private fun hideOverlay() { overlay?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }; overlay = null }
}
