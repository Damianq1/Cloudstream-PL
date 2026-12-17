package com.example.airouter

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AiRouterLog {
    private const val MAX_ENTRIES = 200
    private val entries = ArrayDeque<String>(MAX_ENTRIES)
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Synchronized
    fun d(tag: String, msg: String) = append("D", tag, msg)

    @Synchronized
    fun w(tag: String, msg: String) = append("W", tag, msg)

    @Synchronized
    fun e(tag: String, msg: String) = append("E", tag, msg)

    @Synchronized
    private fun append(level: String, tag: String, msg: String) {
        val ts = fmt.format(Date())
        val line = "$ts [$level/$tag] $msg"
        if (entries.size >= MAX_ENTRIES) {
            entries.removeFirst()
        }
        entries.addLast(line)
    }

    @Synchronized
    fun dump(): String {
        if (entries.isEmpty()) return "Brak wpisów w logu AiRouter."
        return entries.joinToString("\n")
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    fun copyToClipboard(context: Context): Boolean {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        cm.setPrimaryClip(ClipData.newPlainText("AiRouter Logs", dump()))
        return true
    }
}
