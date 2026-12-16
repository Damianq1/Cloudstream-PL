package com.example.airouter

import android.app.AlertDialog
import android.content.Context
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import kotlinx.coroutines.runBlocking
import org.jsoup.Jsoup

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
                    val r = runBlocking {
                        val page = app.get(base + "login").text
                        val csrf = Jsoup.parse(page).selectFirst("input[name=_csrf_token]")?.attr("value") ?: ""
                        app.post(
                            base + "login",
                            data = mapOf("_username" to user, "_password" to pass, "_csrf_token" to csrf),
                            headers = mapOf("Content-Type" to "application/x-www-form-urlencoded", "Referer" to base + "login")
                        )
                    }
                    val cookies = r.cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
                    if (cookies.isNotBlank()) {
                        prefs.edit().putString("cookie", cookies).putString("user", user).putString("pass", pass).apply()
                        etCookie.post { etCookie.setText(cookies); Toast.makeText(context, "Zalogowano, cookies zapisane", Toast.LENGTH_LONG).show() }
                    } else {
                        etCookie.post { Toast.makeText(context, "Brak cookies – sprawdź login/hasło", Toast.LENGTH_LONG).show() }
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
