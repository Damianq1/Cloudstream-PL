package com.example.airouter
import android.app.AlertDialog
import android.content.Context
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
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
        val groupByCategory = prefs.getBoolean("group_by_category", true)
        val sortMode = prefs.getString("sort_mode", "default") ?: "default"
        registerMainAPI(AiRouterProvider(configs, groupByCategory, sortMode))
        openSettings = { ctx -> showSettingsDialog(ctx) }
    }
    private val defaultSites = listOf(
        "maxvod.tv",
        "openclip.info",
        "filman.cc",
        "ekino.ws",
        "obejrzyj.to",
        "cda-hd.cc",
        "zaluknij.cc",
        "iitv.info",
        "virpe.cc",
        "filmyonline.cc",
        "telekino.top",
        "bajeczki24.pl",
        "bajeczki.tv",
        "seriale.vip",
        "vider.info"
    )
    private fun cleanSite(raw: String): String {
        val s = raw.trim().substringBefore("](").substringBefore("?").trimEnd('/')
        if (s.isBlank()) return ""
        return s.substringAfter("://").substringBefore("/").lowercase()
    }
    private fun loadConfigs(prefs: android.content.SharedPreferences): List<SiteConfig> {
        val json = prefs.getString("configs", "[]") ?: "[]"
        val map = LinkedHashMap<String, SiteConfig>()
        defaultSites.forEach { d -> map[d] = SiteConfig(d) }
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val host = cleanSite(o.optString("site"))
                if (host.isBlank()) continue
                val existing = map[host]
                val user = o.optString("user").ifBlank { existing?.user.orEmpty() }
                val pass = o.optString("pass").ifBlank { existing?.pass.orEmpty() }
                val cookie = o.optString("cookie").ifBlank { existing?.cookie.orEmpty() }
                map[host] = SiteConfig(host, user, pass, cookie)
            }
        } catch (_: Exception) { }
        return map.values.toList()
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
        val etUser = EditText(context).apply { hint = "Login lub email" }
        val etPass = EditText(context).apply { hint = "Hasło" }
        val cbClearPass = CheckBox(context).apply {
            text = "Wyczyść hasło po zapisie (zostaw tylko cookies)"
            isChecked = true
        }
        val btnLogin = Button(context).apply { text = "Zaloguj w WebView" }
        val etCookie = EditText(context).apply {
            hint = "Cookie (auto po logowaniu)"
            maxLines = 3
            setHorizontallyScrolling(false)
            isVerticalScrollBarEnabled = true
        }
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
            val currentUser = etUser.text.toString().trim()
            val currentPass = etPass.text.toString().trim()
            val loginUrl = cfg.base + "/"
            val webView = WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                isFocusable = true
                isFocusableInTouchMode = true
                requestFocus()
            }
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(webView, true)
            val blockedWebHosts = setOf(
                "doubleclick.net", "googlesyndication.com", "googletagmanager.com", "google-analytics.com",
                "adservice.google.com", "facebook.com", "m.facebook.com", "l.facebook.com",
                "twitter.com", "x.com", "instagram.com", "tiktok.com", "t.me", "telegram.me",
                "bit.ly", "tinyurl.com", "adf.ly", "ouo.io", "linkvertise.com",
                "clickadu.com", "propellerads.com", "exoclick.com", "juicyads.com", "mgid.com"
            )
            val blockedWebTokens = listOf("popunder", "clickadu", "propeller", "exoclick", "juicyads", "mgid", "sharer.php")
            val emptyResp = WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
            webView.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val u = request?.url?.toString()?.trim().orEmpty()
                    val low = u.lowercase()
                    if (low.isBlank()) return true
                    if (!low.startsWith("http://") && !low.startsWith("https://")) {
                        return true
                    }
                    val targetHost = cfg.site.substringAfter("://").substringBefore("/").lowercase().removePrefix("www.")
                    val reqHost = low.substringAfter("://").substringBefore("/").substringBefore(":").removePrefix("www.")
                    val badRedirectHosts = listOf(
                        "aliexpress.com", "1xbet", "bet365", "stake.com", "bwin", "ladbrokes",
                        "escort", "abadaba", "casino", "kasyno", "bukmacher", "doubleclick",
                        "googlesyndication", "clickadu", "propellerads", "exoclick", "juicyads", "mgid"
                    )
                    if (badRedirectHosts.any { reqHost.contains(it) || low.contains(it) }) {
                        return true
                    }
                    val allowedSameSite = reqHost == targetHost || reqHost.endsWith(".$targetHost") || targetHost.endsWith(".$reqHost")
                    val isCfChallenge = low.contains("cdn-cgi") || low.contains("challenge-platform")
                    return !allowedSameSite && !isCfChallenge
                }

                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                    val reqUrl = request?.url?.toString()?.lowercase().orEmpty()
                    if (reqUrl.isBlank()) return null
                    val reqHost = reqUrl.substringAfter("://").substringBefore("/").substringBefore(":").removePrefix("www.")
                    if (reqHost in blockedWebHosts || blockedWebHosts.any { reqHost.endsWith(".$it") }) {
                        return emptyResp
                    }
                    if (blockedWebTokens.any { reqUrl.contains(it) }) {
                        return emptyResp
                    }
                    return null
                }
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url == null) return
                    {
                        etPass.text.toString().trim()
                    }
                    configs[pos] = configs[pos].copy(
                        user = etUser.text.toString().trim(),
                        pass = savedPass,
                        cookie = savedCookie
                    )
                }
                val selectedGroupByCategory = cbGroupByCategory.isChecked
                val selectedSort = sortKeys.getOrElse(spSort.selectedItemPosition) { "default" }
                prefs.edit()
                    .putBoolean("group_by_category", selectedGroupByCategory)
                    .putString("sort_mode", selectedSort)
                    .apply()
                saveConfigs(prefs, configs)
                Toast.makeText(context, "Zapisano — przeładuj wtyczkę lub ekran główny, aby zobaczyć zmiany", Toast.LENGTH_LONG).show()
                dialog.dismiss()
            }
        }
        dialog.show()
    }
}
