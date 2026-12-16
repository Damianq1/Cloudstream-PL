package com.example.airouter

import android.app.AlertDialog
import android.content.Context
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.util.concurrent.TimeUnit

@CloudstreamPlugin
class AiRouterPlugin : Plugin() {
    override fun load(context: Context) {
        val prefs = context.getSharedPreferences("airouter_prefs", Context.MODE_PRIVATE)
        val sites = (prefs.getString("site", "") ?: "").split(";").map { it.trim() }.filter { it.isNotBlank() }
        val cookie = prefs.getString("cookie", "") ?: ""
        registerMainAPI(AiRouterProvider(sites, cookie))
        openSettings = { ctx -> showSettingsDialog(ctx) }
    }

    private fun showSettingsDialog(context: Context) {
        val prefs = context.getSharedPreferences("airouter_prefs", Context.MODE_PRIVATE)
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }
        val etSite = EditText(context).apply { hint = "Target Websites (; separated)"; setText(prefs.getString("site", "")) }
        val etUser = EditText(context).apply { hint = "Login (email)"; setText(prefs.getString("user", "")) }
        val etPass = EditText(context).apply { hint = "Hasło"; setText(prefs.getString("pass", "")) }
        val btnLogin = Button(context).apply { text = "Zaloguj" }
        val etCookie = EditText(context).apply { hint = "Cookie (auto po logowaniu)"; setText(prefs.getString("cookie", "")) }
        layout.addView(etSite); layout.addView(etUser); layout.addView(etPass); layout.addView(btnLogin); layout.addView(etCookie)

        val dialog = AlertDialog.Builder(context).setTitle("AiRouter - Ustawienia").setView(layout)
            .setPositiveButton("Zapisz", null).setNegativeButton("Anuluj", null).create()

        btnLogin.setOnClickListener {
            val site = etSite.text.toString().split(";").map { it.trim() }.firstOrNull { it.isNotBlank() } ?: return@setOnClickListener
            val base = if (site.startsWith("http")) site else "https://$site/"
            val user = etUser.text.toString().trim()
            val pass = etPass.text.toString().trim()
            Thread {
                try {
                    val cookieJar = object : CookieJar {
                        private val store = mutableMapOf<String, MutableList<Cookie>>()
                        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                            val key = url.host
                            store.getOrPut(key) { mutableListOf() }.removeAll { old -> cookies.any { it.name == old.name } }
                            store[key]?.addAll(cookies)
                        }
                        override fun loadForRequest(url: HttpUrl): List<Cookie> = store[url.host] ?: emptyList()
                        fun header(host: String): String = (store[host] ?: emptyList()).joinToString("; ") { "${it.name}=${it.value}" }
                    }
                    val client = OkHttpClient.Builder()
                        .cookieJar(cookieJar)
                        .connectTimeout(15, TimeUnit.SECONDS)
                        .readTimeout(30, TimeUnit.SECONDS)
                        .followRedirects(true)
                        .build()

                    val loginUrl = base.trimEnd('/') + "/login"
                    val host = loginUrl.toHttpUrlOrNull()?.host ?: ""
                    val pageReq = Request.Builder().url(loginUrl)
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36")
                        .build()
                    val pageResp = client.newCall(pageReq).execute()
                    val pageHtml = pageResp.body?.string() ?: ""
                    pageResp.close()
                    val csrf = Jsoup.parse(pageHtml).selectFirst("input[name=_csrf_token]")?.attr("value") ?: ""
                    val form = FormBody.Builder()
                        .add("_username", user)
                        .add("_password", pass)
                        .add("_csrf_token", csrf)
                        .build()
                    val loginReq = Request.Builder().url(loginUrl)
                        .post(form)
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36")
                        .header("Referer", loginUrl)
                        .header("Origin", base.trimEnd('/'))
                        .build()
                    val loginResp = client.newCall(loginReq).execute()
                    val finalUrl = loginResp.request.url.toString()
                    val loggedIn = !finalUrl.endsWith("/login")
                    loginResp.close()

                    val allCookies = cookieJar.header(host)
                    if (allCookies.isNotBlank() && loggedIn) {
                        prefs.edit().putString("cookie", allCookies).putString("user", user).putString("pass", pass).apply()
                        etCookie.post {
                            etCookie.setText(allCookies)
                            Toast.makeText(context, "Zalogowano (URL: $finalUrl)", Toast.LENGTH_LONG).show()
                        }
                    } else {
                        etCookie.post { Toast.makeText(context, "Nie zalogowano (URL: $finalUrl, cookies: ${allCookies.length} znaków)", Toast.LENGTH_LONG).show() }
                    }
                } catch (e: Exception) {
                    etCookie.post { Toast.makeText(context, "Błąd logowania: ${e.message}", Toast.LENGTH_LONG).show() }
                }
            }.start()
        }

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val siteValue = etSite.text.toString().trim()
                val cookieValue = etCookie.text.toString().trim()
                prefs.edit().putString("site", siteValue).putString("cookie", cookieValue)
                    .putString("user", etUser.text.toString().trim()).putString("pass", etPass.text.toString().trim()).apply()
                val sites = siteValue.split(";").map { it.trim() }.filter { it.isNotBlank() }
                registerMainAPI(AiRouterProvider(sites, cookieValue))
                Toast.makeText(context, "Zapisano ${sites.size} stron + cookie", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.show()
    }
}
