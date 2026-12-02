package com.metavitae.nightlifelab

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView

/** The Lab's first screen: is this device the MC's console or a bar TV? Remembered after the first pick. */
class MainActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Diary.init(this)
        val w = WebView(this)
        w.settings.javaScriptEnabled = true
        w.setBackgroundColor(0xFF14110F.toInt())
        w.addJavascriptInterface(object {
            @JavascriptInterface fun go(mode: String) = runOnUiThread {
                getSharedPreferences("nl", MODE_PRIVATE).edit().putString("mode", mode).apply()
                startActivity(Intent(this@MainActivity, if (mode == "tv") TvActivity::class.java else ConsoleActivity::class.java)); finish()
            }
            @JavascriptInterface fun last(): String = getSharedPreferences("nl", MODE_PRIVATE).getString("mode", "") ?: ""
        }, "NLB")
        w.loadUrl("file:///android_asset/web/index.html")
        setContentView(w)
    }
}
