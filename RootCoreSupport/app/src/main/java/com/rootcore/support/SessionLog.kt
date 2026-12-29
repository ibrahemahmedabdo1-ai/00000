package com.rootcore.support

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object SessionLog {
    private fun file(c: Context) = File(c.filesDir, "sessions.log")

    @Synchronized fun add(c: Context, msg: String) {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        file(c).appendText("$time  $msg\n")
    }

    @Synchronized fun read(c: Context): String =
        file(c).takeIf { it.exists() }?.readLines()?.takeLast(200)?.reversed()?.joinToString("\n") ?: ""
}
