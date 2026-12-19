package com.example.airouter.bajeczki24

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import org.json.JSONArray
import org.json.JSONObject

class SourceSessionStore(private val context: Context) {
    private val prefs by lazy {
        context.getSharedPreferences("airouter_session_bajeczki24", Context.MODE_PRIVATE)
    }

    fun getCookies(): String {
        val manual = prefs.getString("cookies", "").orEmpty().trim()
        if (manual.isNotEmpty()) return manual
        return readWebViewCookies()
    }

    fun readWebViewCookies(): String {
        return try {
            val cm = CookieManager.getInstance()
            val c1 = cm.getCookie("https://bajeczki24.pl").orEmpty()
            val c2 = cm.getCookie("https://bajeczki24.pl/glowna/").orEmpty()
            listOf(c1, c2)
                .flatMap { it.split(";") }
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString("; ")
        } catch (e: Exception) {
            SourceErrorLog.record("cookie_read", e.message ?: "error")
            ""
        }
    }

    fun saveCookies(cookieHeader: String) {
        prefs.edit().putString("cookies", cookieHeader.trim()).apply()
    }

    fun clearCookiesAndForceCf() {
        prefs.edit()
            .remove("cookies")
            .putBoolean("logged_in", false)
            .remove("last_auth_ts")
            .apply()
        try {
            val cm = CookieManager.getInstance()
            listOf("https://bajeczki24.pl", "https://bajeczki24.pl/glowna/", "https://.bajeczki24.pl").forEach { u ->
                val existing = cm.getCookie(u).orEmpty()
                existing.split(";").map { it.trim().substringBefore("=") }.filter { it.isNotBlank() }.forEach { k ->
                    cm.setCookie(u, "$k=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/")
                }
            }
            cm.flush()
        } catch (e: Exception) {
            SourceErrorLog.record("cookie_clear", e.message ?: "error")
        }
        SourceErrorLog.record("cf_reset", "Cleared cookies & forced fresh CF/session check")
    }

    fun syncFromWebView() {
        val merged = readWebViewCookies()
        if (merged.isNotBlank()) {
            saveCookies(merged)
            val hasSession = listOf("PHPSESSID=", "user_id=", "cf_clearance=", "session", "token", "BKD_REMEMBER=").any { merged.contains(it, true) }
            if (hasSession) markLoggedIn(true) else markLoggedIn(false)
        }
    }

    fun cookieNamesSummary(): String {
        val raw = getCookies()
        if (raw.isBlank()) return "brak"
        val names = raw.split(";")
            .map { it.trim().substringBefore("=").trim() }
            .filter { it.isNotBlank() }
            .distinct()
        return if (names.isEmpty()) "brak" else names.joinToString(", ")
    }

    fun loadCookiesFromFile(file: java.io.File): String {
        return try {
            if (!file.exists() || !file.canRead()) return ""
            val parsed = parseImportedCookies(file.readText())
            if (parsed.isNotBlank()) saveCookies(parsed)
            parsed
        } catch (e: Exception) {
            SourceErrorLog.record("cookie_file", e.message ?: "error")
            ""
        }
    }

    fun parseImportedCookies(content: String): String {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            return try {
                val pairs = mutableListOf<String>()
                val arr = if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONObject(trimmed).optJSONArray("cookies") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val n = obj.optString("name").trim()
                    val v = obj.optString("value").trim()
                    if (n.isNotEmpty()) pairs.add("$n=$v")
                }
                pairs.joinToString("; ")
            } catch (_: Exception) { trimmed }
        }
        val lines = trimmed.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        val netscape = lines.mapNotNull { line ->
            val cols = line.split("\t")
            if (cols.size >= 7) "${cols[5].trim()}=${cols[6].trim()}" else null
        }
        return if (netscape.isNotEmpty()) netscape.joinToString("; ") else trimmed
    }

    fun importCookiesFromUri(uri: Uri): String {
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
        val parsed = parseImportedCookies(text)
        if (parsed.isNotBlank()) saveCookies(parsed)
        return parsed
    }

    fun getUsername(): String = prefs.getString("username", "").orEmpty()
    fun getPassword(): String = prefs.getString("password", "").orEmpty()
    fun isRememberCredentials(): Boolean = prefs.getBoolean("remember_creds", true)
    fun isClearPasswordAfterSave(): Boolean = prefs.getBoolean("clear_pw_after_save", false)
    fun isLoggedIn(): Boolean = prefs.getBoolean("logged_in", false)
    fun getLastAuthTs(): Long = prefs.getLong("last_auth_ts", 0L)
    fun isBlockAds(): Boolean = prefs.getBoolean("block_ads", true)
    fun isDiagMode(): Boolean = prefs.getBoolean("diag_mode", true)

    fun saveCredentials(username: String, password: String, remember: Boolean, clearAfterSave: Boolean) {
        val ed = prefs.edit()
            .putBoolean("remember_creds", remember)
            .putBoolean("clear_pw_after_save", clearAfterSave)
        if (remember) {
            ed.putString("username", username.trim())
            if (!clearAfterSave) ed.putString("password", password) else ed.remove("password")
        } else {
            ed.remove("username").remove("password")
        }
        ed.apply()
    }

    fun markLoggedIn(logged: Boolean) {
        prefs.edit()
            .putBoolean("logged_in", logged)
            .putLong("last_auth_ts", if (logged) System.currentTimeMillis() else 0L)
            .apply()
    }

    fun logoutSession() {
        prefs.edit()
            .putBoolean("logged_in", false)
            .remove("last_auth_ts")
            .remove("cookies")
            .apply()
        SourceErrorLog.record("logout", "Session reset")
    }

    fun getStartUrl(): String = prefs.getString("start_url", "https://bajeczki24.pl/glowna/").orEmpty().ifBlank { "https://bajeczki24.pl/glowna/" }
    fun saveStartUrl(url: String) { prefs.edit().putString("start_url", url.trim()).apply() }

    fun getUserAgent(): String =
        prefs.getString("ua", DEFAULT_UA).orEmpty().ifBlank { DEFAULT_UA }

    fun saveUserAgent(ua: String) { prefs.edit().putString("ua", ua.trim()).apply() }

    fun getAcceptLanguage(): String =
        prefs.getString("accept_lang", "pl-PL,pl;q=0.9,en-US;q=0.8,en;q=0.7").orEmpty()

    fun saveAcceptLanguage(lang: String) { prefs.edit().putString("accept_lang", lang.trim()).apply() }

    fun getReferer(): String = prefs.getString("referer", "https://bajeczki24.pl/").orEmpty()
    fun saveReferer(ref: String) { prefs.edit().putString("referer", ref.trim()).apply() }

    fun saveFlags(blockAds: Boolean, diagMode: Boolean) {
        prefs.edit().putBoolean("block_ads", blockAds).putBoolean("diag_mode", diagMode).apply()
    }

    companion object {
        const val DEFAULT_UA = "Mozilla/5.0 (Android 17; Mobile; rv:161.0) Gecko/161.0 Firefox/161.0"
        const val CHROME_ANDROID_UA = "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        const val DESKTOP_FF_UA = "Mozilla/5.0 (X11; Linux x86_64; rv:161.0) Gecko/20100101 Firefox/161.0"
    }
}
