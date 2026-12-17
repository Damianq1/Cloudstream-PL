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
                    if (false && (currentUser.isNotBlank() || currentPass.isNotBlank())) {
                        val jsUser = JSONObject.quote(currentUser)
                        val jsPass = JSONObject.quote(currentPass)
                        val js = """
                            (function() {
                                function setVal(el, val) {
                                    if (!el || !val) return;
                                    el.focus();
                                    el.value = val;
                                    el.dispatchEvent(new Event('input', { bubbles: true }));
                                    el.dispatchEvent(new Event('change', { bubbles: true }));
                                }
                                document.querySelectorAll('input[type="password"]').forEach(function(p) {
                                    var form = p.closest('form') || document;
                                    var u = form.querySelector('input[type="email"], input[name*="email"], input[name*="user"], input[name*="login"], input[type="text"], input:not([type="password"]):not([type="hidden"]):not([type="checkbox"]):not([type="submit"])');
                                    setVal(u, $jsUser);
                                    setVal(p, $jsPass);
                                });
                            (function() {
                                    document.querySelectorAll('div, section, aside, iframe').forEach(function(el) {
                                        var st = window.getComputedStyle ? window.getComputedStyle(el) : null;
                                        var zi = st ? parseInt(st.zIndex || '0', 10) : 0;
                                        var txt = (el.innerText || '').toLowerCase();
                                        if (zi > 900 || txt.indexOf('odpisz') !== -1 || txt.indexOf('wyciągnąć z domu') !== -1 || txt.indexOf('wyciagnac z domu') !== -1) {
                                            if (txt.indexOf('cloudflare') === -1 && txt.indexOf('hasło') === -1 && txt.indexOf('login') === -1) {
                                                el.remove();
                                            }
                                        }
                                    });
                                })();
                        """.trimIndent()
                        view?.evaluateJavascript(js, null)
                        view?.evaluateJavascript("""(function() {
                                    function nukeAds() {
                                        document.querySelectorAll('div, section, aside, iframe, ins, amp-ad').forEach(function(el) {
                                            var st = window.getComputedStyle ? window.getComputedStyle(el) : null;
                                            var pos = st ? st.position : '';
                                            var zi = st ? parseInt(st.zIndex || '0', 10) : 0;
                                            var r = el.getBoundingClientRect ? el.getBoundingClientRect() : { width: 0, height: 0 };
                                            var txt = (el.innerText || '').toLowerCase();
                                            var keepAuth = txt.indexOf('cloudflare') !== -1 ||
                                                txt.indexOf('hasło') !== -1 ||
                                                txt.indexOf('login') !== -1 ||
                                                txt.indexOf('zaloguj') !== -1 ||
                                                el.querySelector('input[type="password"]') !== null;
                                            var badText = txt.indexOf('odpisz') !== -1 ||
                                                txt.indexOf('wyciągnąć z domu') !== -1 ||
                                                txt.indexOf('wyciagnac z domu') !== -1 ||
                                                txt.indexOf('is typing') !== -1 ||
                                                txt.indexOf('join me') !== -1 ||
                                                txt.indexOf('ominąć reklamy') !== -1 ||
                                                txt.indexOf('ominac reklamy') !== -1 ||
                                                txt.indexOf('wypłacalne kasyna') !== -1 ||
                                                txt.indexOf('wyplacalne kasyna') !== -1;
                                            if (!keepAuth && (badText || zi >= 50 || ((pos === 'fixed' || pos === 'sticky') && r.width > 100 && r.height > 30))) {
                                                el.remove();
                                            }
                                        });
                                    }
                                    nukeAds();
                                    setTimeout(nukeAds, 800);
                                    setTimeout(nukeAds, 2000);
                                    setTimeout(nukeAds, 4000);
                                })();""".trimIndent(), null)
                      } else if (url.isNotBlank()) {
                        cookieManager.flush()
                        val cookies = cookieManager.getCookie(url) ?: cookieManager.getCookie(cfg.base) ?: ""
                        if (cookies.isNotBlank()) {
                            configs[pos] = cfg.copy(cookie = cookies)
                            etCookie.post { etCookie.setText(cookies) }
                            
                        }
                    }
                }
            }
            webView.loadUrl(loginUrl)
            val webDialog = AlertDialog.Builder(context)
                .setTitle("Zaloguj się na ${cfg.site}")
                .setView(webView)
                .setPositiveButton("Gotowe") { _, _ ->
                    cookieManager.flush()
                    val cookies = cookieManager.getCookie(cfg.base) ?: ""
                    if (cookies.isNotBlank()) {
                        configs[pos] = cfg.copy(cookie = cookies)
                        etCookie.setText(cookies)
                        Toast.makeText(context, "Cookies zapisane", Toast.LENGTH_SHORT).show(); AiRouterLog.d("WebView", "saved cookies for ${cfg.site}")
                    }
                    webView.destroy()
                }
                .setNegativeButton("Anuluj") { _, _ -> webView.destroy() }
                .create()
            webDialog.show()
            webDialog.window?.clearFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            )
            webDialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        }
        val cbGroupByCategory = CheckBox(context).apply {
            text = "Grupuj we wspólne kategorie (odznacz = osobne źródła)"
            isChecked = prefs.getBoolean("group_by_category", true)
        }
        val sortLabels = listOf("Domyślnie (kolejność strony)", "Alfabetycznie (A-Z)")
        val sortKeys = listOf("default", "name")
        val spSort = Spinner(context).apply {
            adapter = android.widget.ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, sortLabels)
            val savedKey = prefs.getString("sort_mode", "default") ?: "default"
            val idx = sortKeys.indexOf(savedKey).takeIf { it >= 0 } ?: 0
            setSelection(idx)
        }
        val tvHealthStatus = android.widget.TextView(context).apply {
            text = "Samokontrola źródeł: nie sprawdzano"
            setPadding(0, 12, 0, 8)
        }
        val btnCheckHealth = Button(context).apply {
            text = "Sprawdź źródła"
            setOnClickListener {
                tvHealthStatus.text = "Sprawdzanie ${configs.size} źródeł..."
                Thread {
                    val okList = mutableListOf<String>()
                    val cookieList = mutableListOf<String>()
                    val failList = mutableListOf<String>()
                    val uaCandidates = listOf(
                        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"
                    )
                    for (c in configs) {
                        val target = if (c.site.startsWith("http")) c.site.trimEnd('/') + "/" else "https://${c.site.trimEnd('/')}/"
                        val label = c.site.substringAfter("://").substringBefore("/")
                        var status = "fail"
                        for (ua in uaCandidates) {
                            try {
                                val reqBuilder = okhttp3.Request.Builder()
                                    .url(target)
                                    .header("User-Agent", ua)
                                if (c.cookie.isNotBlank()) {
                                    reqBuilder.header("Cookie", c.cookie)
                                }
                                val client = okhttp3.OkHttpClient.Builder()
                                    .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                                    .readTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
                                    .followRedirects(true)
                                    .build()
                                client.newCall(reqBuilder.build()).execute().use { resp ->
                                    val body = resp.body?.string().orEmpty()
                                    val low = body.lowercase()
                                    val isCf = low.contains("cdn-cgi") || low.contains("just a moment") ||
                                        low.contains("challenge-platform") || low.contains("cf-browser-verification")
                                    val hasCookieSent = c.cookie.isNotBlank()
                                    val pathLower = resp.request.url.encodedPath.lowercase()
                                    val loginRedirect = pathLower.contains("login") ||
                                        pathLower.contains("zaloguj") ||
                                        pathLower.contains("auth")
                                    val explicitCookieWall = low.contains("cookies are required") ||
                                        low.contains("enable cookies") ||
                                        low.contains("wymagane ciasteczka") ||
                                        low.contains("włącz cookies") ||
                                        low.contains("wlacz cookies") ||
                                        low.contains("zaloguj się, aby") ||
                                        low.contains("zaloguj sie, aby")
                                    val needsCookie = isCf || resp.code == 401 || resp.code == 403 ||
                                        (!hasCookieSent && (loginRedirect || explicitCookieWall))
                                    if (resp.isSuccessful && body.trim().length >= 80 && !isCf) {
                                        status = "ok"
                                    } else if (needsCookie && status != "ok") {
                                        status = "cookie"
                                    } else if (status != "ok") {
                                        status = "fail"
                                    }
                                }
                                if (status == "ok") break
                            } catch (_: Exception) { }
                        }
                        when (status) {
                            "ok" -> okList.add(label)
                            "cookie" -> cookieList.add(label)
                            else -> failList.add(label)
                        }
                    }
                    tvHealthStatus.post {
                        tvHealthStatus.text =
                            "OK (${okList.size}): ${okList.joinToString(", ").ifBlank { "brak" }}\n" +
                            "Odśwież cookies/CF (${cookieList.size}): ${cookieList.joinToString(", ").ifBlank { "brak" }}\n" +
                            "Błędy (${failList.size}): ${failList.joinToString(", ").ifBlank { "brak" }}"
                    }
                }.start()
            }
        }
        layout.addView(cbGroupByCategory)
        layout.addView(spSort)
        layout.addView(btnCheckHealth)
        layout.addView(tvHealthStatus)
        val btnShowLogs = Button(context).apply {
            text = "Logi AiRouter"
            setOnClickListener {
                val tvLog = android.widget.TextView(context).apply {
                    text = AiRouterLog.dump()
                    textSize = 11f
                    setPadding(24, 24, 24, 24)
                    setTextIsSelectable(true)
                }
                val logScroll = android.widget.ScrollView(context).apply { addView(tvLog) }
                AlertDialog.Builder(context)
                    .setTitle("Logi AiRouter")
                    .setView(logScroll)
                    .setPositiveButton("Kopiuj") { _, _ ->
                        if (AiRouterLog.copyToClipboard(context)) {
                            Toast.makeText(context, "Skopiowano logi AiRouter", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNeutralButton("Wyczyść") { _, _ ->
                        AiRouterLog.clear()
                        Toast.makeText(context, "Wyczyszczono logi AiRouter", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Zamknij", null)
                    .show()
            }
        }
        layout.addView(btnShowLogs)

        val scrollView = android.widget.ScrollView(context).apply {
            isFillViewport = true
            addView(layout)
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle("AiRouter - Ustawienia")
            .setView(scrollView)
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
                val selectedGroupByCategory = cbGroupByCategory.isChecked
                val selectedSort = sortKeys.getOrElse(spSort.selectedItemPosition) { "default" }
                prefs.edit()
                    .putBoolean("group_by_category", selectedGroupByCategory)
                    .putString("sort_mode", selectedSort)
                    .apply()
                saveConfigs(prefs, configs)
                registerMainAPI(AiRouterProvider(configs, selectedGroupByCategory, selectedSort))
                Toast.makeText(context, "Zapisano — odśwież ekran główny, aby zobaczyć zmiany", Toast.LENGTH_LONG).show()
                dialog.dismiss()
            }
        }
        dialog.show()
    }
}
