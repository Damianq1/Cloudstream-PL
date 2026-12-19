package com.example.airouter.filmyonline

import android.util.Log
import java.util.ArrayDeque

object SourceErrorLog {
    private const val TAG = "AiRouter:filmyonline.cc"
    private const val MAX_ENTRIES = 100
    private val entries = ArrayDeque<String>()

    @Synchronized
    fun record(stage: String, detail: String) {
        val line = "${System.currentTimeMillis()} [$stage] $detail"
        if (entries.size >= MAX_ENTRIES) entries.removeFirst()
        entries.addLast(line)
        Log.w(TAG, line)
    }

    @Synchronized
    fun dump(): String = entries.joinToString("\n")

    @Synchronized
    fun clear() { entries.clear() }
}
