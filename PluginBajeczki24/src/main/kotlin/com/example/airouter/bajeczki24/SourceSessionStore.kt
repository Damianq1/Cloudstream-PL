package com.example.airouter.bajeczki24

import android.content.Context
import android.webkit.CookieManager

class SourceSessionStore(private val context: Context) {
    private val prefs by lazy {
        context.getSharedPreferences("airouter_session_bajeczki24", Context.MODE_PRIVATE)
    }

    fun getCookies(): String {
        val manual = prefs.getString("cookies", "").orEmpty().trim()
        if (manual.isNotEmpty()) return manual
        return try {
            val cm = CookieManager.getInstance()
            val c1 = cm.getCookie("https://bajeczki24.pl").orEmpty()
            val c2 = cm.getCookie("https://bajeczki24.pl/glowna/").orEmpty()
            listOf(c1, c2).filter { it.isNotBlank() }.distinct().joinToString("; ")
        } catch (e: Exception) {
            SourceErrorLog.record("cookie_read", e.message ?: "error")
            ""
        }
    }

    fun saveCookies(cookieHeader: String) {
        prefs.edit().putString("cookies", cookieHeader.trim()).apply()
    }

    fun syncFromWebView() {
        val merged = getCookies()
        if (merged.isNotBlank()) saveCookies(merged)
    }

    fun getUserAgent(): String =
        prefs.getString("ua", "Mozilla/5.0 (Android 17; Mobile; rv:161.0) Gecko/161.0 Firefox/161.0")
            ?: "Mozilla/5.0 (Android 17; Mobile; rv:161.0) Gecko/161.0 Firefox/161.0"
}
