package com.example.airouter

import android.app.AlertDialog
import android.content.Context
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.Toast
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import org.json.JSONArray
import org.json.JSONObject

@CloudstreamPlugin
class AiRouterPlugin : Plugin() {
    override fun load(context: Context) {
        val prefs = context.getSharedPreferences("airouter_prefs", Context.MODE_PRIVATE)
        val configs = loadConfigs(prefs)
        registerMainAPI(AiRouterProvider(configs))
        openSettings = { ctx -> showSettingsDialog(ctx) }
    }

    private fun loadConfigs(prefs: android.content.SharedPreferences): List<SiteConfig> {
        val json = prefs.getString("configs", "[]") ?: "[]"
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                SiteConfig(
                    site = o.optString("site"),
                    user = o.optString("user"),
                    pass = o.optString("pass"),
                    cookie = o.optString("cookie")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveConfigs(prefs: android.content.SharedPreferences, configs: List<SiteConfig>) {
        val arr = JSONArray()
        configs.forEach { c ->
            arr.put(JSONObject().apply {
                put("site", c.site)
                put("user", c.user)
                put("pass", c.pass)
                put("cookie", c.cookie)
            })
        }
        prefs.edit().putString("configs", arr.toString()).apply()
    }

    private fun showSettingsDialog(context: Context) {
        val prefs = context.getSharedPreferences("airouter_prefs", Context.MODE_PRIVATE)
        val configs = loadConfigs(prefs).toMutableList()
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }
        val etSite = EditText(context).apply { hint = "Nowa strona (np. maxvod.tv;filman.cc;ekino.ws)" }
        val btnAdd = Button(context).apply { text = "Dodaj strony" }
        val spinner = Spinner(context)
        val etUser = EditText(context).apply { hint = "Login (email)" }
        val etPass = EditText(context).apply { hint = "Hasło" }
        val cbClearPass = CheckBox(context).apply {
            text = "Wyczyść hasło po zapisie (zostaw tylko cookies)"
            isChecked = true
        }
        val btnLogin = Button(context).apply { text = "Zaloguj w WebView" }
        val etCookie = EditText(context).apply { hint = "Cookie (auto po logowaniu)" }

        layout.addView(etSite)
        layout.addView(btnAdd)
        layout.addView(spinner)
        layout.addView(etUser)
        layout.addView(etPass)
        layout.addView(cbClearPass)
        layout.addView(btnLogin)
        layout.addView(etCookie)

        fun refreshSpinner() {
            val names = configs.map { it.site }
            spinner.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, names).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            val sel = configs.indexOfFirst { it.user.isNotBlank() || it.cookie.isNotBlank() }
            if (sel >= 0) spinner.setSelection(sel)
        }

        fun fillFields() {
            val pos = spinner.selectedItemPosition
            if (pos in configs.indices) {
                etUser.setText(configs[pos].user)
                etPass.setText(configs[pos].pass)
                etCookie.setText(configs[pos].cookie)
            }
        }

        refreshSpinner()
        fillFields()

        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                fillFields()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnAdd.setOnClickListener {
            val newSites = etSite.text.toString().split(";").map { it.trim() }.filter { it.isNotBlank() }
            var addedCount = 0
            newSites.forEach { s ->
                if (configs.none { it.site.equals(s, true) }) {
                    configs.add(SiteConfig(s))
                    addedCount++
                }
            }
            etSite.setText("")
            refreshSpinner()
            if (configs.isNotEmpty() && spinner.selectedItemPosition < 0) spinner.setSelection(0)
            fillFields()
            Toast.makeText(context, "Dodano $addedCount stron", Toast.LENGTH_SHORT).show()
        }

        btnLogin.setOnClickListener {
            val pos = spinner.selectedItemPosition
            if (pos !in configs.indices) return@setOnClickListener
            val cfg = configs[pos]
            val loginUrl = cfg.base + "/login"
            val webView = WebView(context)
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(webView, true)
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url != null && !url.contains("/login", true)) {
                        val cookies = cookieManager.getCookie(url) ?: cookieManager.getCookie(cfg.base) ?: ""
                        if (cookies.isNotBlank()) {
                            configs[pos] = cfg.copy(cookie = cookies)
                            etCookie.post { etCookie.setText(cookies) }
                            Toast.makeText(context, "Zalogowano ${cfg.site}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            webView.settings.javaScriptEnabled = true
            webView.settings.domStorageEnabled = true
            webView.isFocusable = true
            webView.isFocusableInTouchMode = true
            webView.requestFocus()
            webView.loadUrl(loginUrl)

            AlertDialog.Builder(context)
                .setTitle("Zaloguj się na ${cfg.site}")
                .setView(webView)
                .setPositiveButton("Gotowe") { _, _ ->
                    val cookies = cookieManager.getCookie(cfg.base) ?: ""
                    if (cookies.isNotBlank()) {
                        configs[pos] = cfg.copy(cookie = cookies)
                        etCookie.setText(cookies)
                        Toast.makeText(context, "Cookies zapisane", Toast.LENGTH_SHORT).show()
                    }
                    webView.destroy()
                }
                .setNegativeButton("Anuluj") { _, _ -> webView.destroy() }
                .create().apply {
                    window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
                }.show()
        }

        val dialog = AlertDialog.Builder(context)
            .setTitle("AiRouter - Ustawienia")
            .setView(layout)
            .setPositiveButton("Zapisz", null)
            .setNegativeButton("Anuluj", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val pos = spinner.selectedItemPosition
                if (pos in configs.indices) {
                    val savedCookie = etCookie.text.toString().trim()
                    val savedPass = if (cbClearPass.isChecked && savedCookie.isNotBlank()) {
                        ""
                    } else {
                        etPass.text.toString().trim()
                    }
                    configs[pos] = configs[pos].copy(
                        user = etUser.text.toString().trim(),
                        pass = savedPass,
                        cookie = savedCookie
                    )
                }
                saveConfigs(prefs, configs)
                registerMainAPI(AiRouterProvider(configs))
                Toast.makeText(context, "Zapisano ${configs.size} stron", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.show()
    }
}
