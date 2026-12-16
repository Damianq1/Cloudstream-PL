package com.example.airouter

import android.app.AlertDialog
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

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
        val btnLogin = Button(context).apply { text = "Zaloguj w WebView" }
        val etCookie = EditText(context).apply { hint = "Cookie (auto po logowaniu)"; setText(prefs.getString("cookie", "")) }
        layout.addView(etSite); layout.addView(btnLogin); layout.addView(etCookie)

        val dialog = AlertDialog.Builder(context).setTitle("AiRouter - Ustawienia").setView(layout)
            .setPositiveButton("Zapisz", null).setNegativeButton("Anuluj", null).create()

        btnLogin.setOnClickListener {
            val site = etSite.text.toString().split(";").map { it.trim() }.firstOrNull { it.isNotBlank() } ?: return@setOnClickListener
            val base = if (site.startsWith("http")) site else "https://$site/"
            val loginUrl = base.trimEnd('/') + "/login"

            val webView = WebView(context)
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(webView, true)

            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url != null && !url.contains("/login", true)) {
                        val cookies = cookieManager.getCookie(url) ?: ""
                        if (cookies.isNotBlank()) {
                            prefs.edit().putString("cookie", cookies).apply()
                            etCookie.post { etCookie.setText(cookies) }
                            Toast.makeText(context, "Zalogowano (cookies zapisane)", Toast.LENGTH_LONG).show()
                            view?.post { view?.destroy() }
                        }
                    }
                }
            }
            webView.settings.javaScriptEnabled = true
            webView.settings.domStorageEnabled = true
            webView.isFocusable = true
            webView.isFocusableInTouchMode = true
            webView.requestFocus()
            webView.settings.domStorageEnabled = true
            webView.loadUrl(loginUrl)

            AlertDialog.Builder(context)
                .setTitle("Zaloguj się na $site")
                .setView(webView)
                .setPositiveButton("Gotowe", { _, _ ->
                    val cookies = cookieManager.getCookie(base.trimEnd('/')) ?: ""
                    if (cookies.isNotBlank()) {
                        prefs.edit().putString("cookie", cookies).apply()
                        etCookie.setText(cookies)
                        Toast.makeText(context, "Cookies zapisane", Toast.LENGTH_SHORT).show()
                    }
                    webView.destroy()
                })
                .setNegativeButton("Anuluj", { _, _ -> webView.destroy() })
                .create().apply { window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE) }.show()
        }

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val siteValue = etSite.text.toString().trim()
                val cookieValue = etCookie.text.toString().trim()
                prefs.edit().putString("site", siteValue).putString("cookie", cookieValue).apply()
                val sites = siteValue.split(";").map { it.trim() }.filter { it.isNotBlank() }
                registerMainAPI(AiRouterProvider(sites, cookieValue))
                Toast.makeText(context, "Zapisano ${sites.size} stron + cookie", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.show()
    }
}
