package com.metavitae.nightlifelab

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The Lab's diary: one line per thing that happened, readable over adb
 *  (/sdcard/Android/data/com.metavitae.nightlifelab/files/diary.txt). Kept under 400 KB. */
object Diary {
    private var file: File? = null
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    fun init(c: Context) {
        if (file != null) return
        file = File(c.getExternalFilesDir(null) ?: c.filesDir, "diary.txt").also { if (it.length() > 400_000) it.delete() }
    }
    @Synchronized fun note(s: String) {
        Log.i("Nightlife", s)
        try { file?.appendText("${fmt.format(Date())}  $s\n") } catch (_: Exception) {}
    }
}
