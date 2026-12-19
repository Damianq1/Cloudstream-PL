package com.example.airouter.bajeczkitv

import android.util.Log
import java.util.ArrayDeque

object SourceErrorLog {
    private const val TAG = "AiRouter:bajeczki.tv"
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
