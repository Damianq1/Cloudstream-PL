package com.example.airouter.filmyonline

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Environment
import android.text.InputType
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object SourceSettingsDialog {
    private fun findCookieFiles(): List<File> {
        val roots = listOfNotNull(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            File("/storage/emulated/0/Rozne"),
            File("/storage/emulated/0/Download")
        ).distinct()
        val found = mutableListOf<File>()
        for (root in roots) {
            if (!root.exists() || !root.isDirectory) continue
            root.walkTopDown().maxDepth(2).filter { f ->
                f.isFile &&
                    (f.name.endsWith(".txt", true) || f.name.endsWith(".json", true) || f.name.endsWith(".local", true)) &&
                    (f.name.contains("cookie", true) || f.name.contains("filmyonline", true) || f.name.contains("filman", true))
            }.take(25).forEach { found.add(it) }
        }
        return found.distinctBy { it.absolutePath }
    }

    private fun openEmbeddedLoginWebView(
        context: Context,
        store: SourceSessionStore,
        onDone: () -> Unit
    ) {
        val loginUrl = "https://filmyonline.cc/logowanie"
        val user = store.getUsername().replace("\\", "\\\\").replace("'", "\\'")
        val pass = store.getPassword().replace("\\", "\\\\").replace("'", "\\'")

        val webView = WebView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                1200
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.userAgentString = store.getUserAgent()
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    CookieManager.getInstance().flush()
                    if (user.isNotBlank() || pass.isNotBlank()) {
                        val js = "(function(){var u=document.querySelector('input[type=email],input[name*=login i],input[name*=user i],input[name*=mail i],input[id*=login i],input[id*=user i]');var p=document.querySelector('input[type=password]');if(u&&'$user'){u.value='$user';u.dispatchEvent(new Event('input',{bubbles:true}));u.dispatchEvent(new Event('change',{bubbles:true}));}if(p&&'$pass'){p.value='$pass';p.dispatchEvent(new Event('input',{bubbles:true}));p.dispatchEvent(new Event('change',{bubbles:true}));}})();"
                        view?.evaluateJavascript(js, null)
                    }
                }
            }
            loadUrl(loginUrl)
        }

        AlertDialog.Builder(context)
            .setTitle("WebView: filmyonline.cc")
            .setView(webView)
            .setPositiveButton("Pobierz ciastka i zamknij") { _, _ ->
                CookieManager.getInstance().flush()
                store.syncFromWebView()
                webView.destroy()
                onDone()
            }
            .setNegativeButton("Zamknij") { _, _ ->
                webView.destroy()
            }
            .show()
    }

    fun show(context: Context) {
        val store = SourceSessionStore(context)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 28, 36, 24)
        }

        fun section(label: String) = TextView(context).apply {
            text = label
            setPadding(0, 20, 0, 6)
            setTypeface(typeface, Typeface.BOLD)
        }

        val authTs = store.getLastAuthTs()
        val authFormatted = if (authTs > 0L)
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(authTs))
        else "brak"

        val statusView = TextView(context).apply {
            text = "Status: ${if (store.isLoggedIn()) "ZALOGOWANO ($authFormatted)" else "NIEZALOGOWANO"}\nCiastka w pamięci: ${store.cookieNamesSummary()}"
            textSize = 12f
        }
        root.addView(statusView)

        root.addView(section("Konto i logowanie"))
        val userInput = EditText(context).apply {
            hint = "Login / e-mail"
            setText(store.getUsername())
            setSingleLine(true)
        }
        root.addView(userInput)

        val passInput = EditText(context).apply {
            hint = "Hasło"
            setText(store.getPassword())
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        root.addView(passInput)

        val cbRemember = CheckBox(context).apply {
            text = "Zapamiętaj login i hasło"
            isChecked = store.isRememberCredentials()
        }
        root.addView(cbRemember)

        val cbClearPw = CheckBox(context).apply {
            text = "Wyczyść hasło po zapisie (zostaw sesję)"
            isChecked = store.isClearPasswordAfterSave()
        }
        root.addView(cbClearPw)

        val cookieInput = EditText(context).apply {
            hint = "Wklej nagłówek Cookie (np. PHPSESSID=...; cf_clearance=...)"
            setText(store.getCookies())
            minLines = 3
            maxLines = 6
        }

        val authRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val btnWebView = Button(context).apply {
            text = "Zaloguj / CF w WebView"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                openEmbeddedLoginWebView(context, store) {
                    val fresh = store.getCookies()
                    if (fresh.isNotBlank()) {
                        cookieInput.setText(fresh)
                        statusView.text = "Status: ${if (store.isLoggedIn()) "ZALOGOWANO (WebView)" else "SPRAWDŹ SESJĘ"}\nCiastka w pamięci: ${store.cookieNamesSummary()}"
                    }
                    Toast.makeText(context, "Zaktualizowano ciastka z WebView", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val btnLogout = Button(context).apply {
            text = "Wyloguj"
            setOnClickListener {
                store.logoutSession()
                cookieInput.setText("")
                statusView.text = "Status: NIEZALOGOWANO\nCiastka w pamięci: brak"
                Toast.makeText(context, "Wylogowano i zresetowano sesję", Toast.LENGTH_SHORT).show()
            }
        }
        authRow.addView(btnWebView)
        authRow.addView(btnLogout)
        root.addView(authRow)

        root.addView(section("Ciasteczka i Cloudflare"))
        root.addView(cookieInput)

        val cookieBtns1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val btnPaste = Button(context).apply {
            text = "Wklej ze schowka"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim()
                if (clip.isNotBlank()) {
                    val parsed = store.parseImportedCookies(clip)
                    cookieInput.setText(parsed)
                    Toast.makeText(context, "Wklejono ciastka ze schowka", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "Schowek jest pusty", Toast.LENGTH_SHORT).show()
                }
            }
        }
        val btnImportFile = Button(context).apply {
            text = "Wczytaj z pliku"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val files = findCookieFiles()
                if (files.isEmpty()) {
                    Toast.makeText(context, "Brak plików *cookie*/*.json w Download/Rozne", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val labels = files.map { "${it.name} (${it.parentFile?.name})" }.toTypedArray()
                AlertDialog.Builder(context)
                    .setTitle("Wybierz plik ciasteczek")
                    .setItems(labels) { _, which ->
                        val imported = store.loadCookiesFromFile(files[which])
                        if (imported.isNotBlank()) {
                            cookieInput.setText(imported)
                            store.markLoggedIn(true)
                            statusView.text = "Status: ZALOGOWANO (plik)\nCiastka w pamięci: ${store.cookieNamesSummary()}"
                            Toast.makeText(context, "Wczytano ${files[which].name}", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "Nie udało się odczytać pliku", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNegativeButton("Anuluj", null)
                    .show()
            }
        }
        cookieBtns1.addView(btnPaste)
        cookieBtns1.addView(btnImportFile)
        root.addView(cookieBtns1)

        val btnSyncWv = Button(context).apply {
            text = "Odczytaj WebView"
            setOnClickListener {
                store.syncFromWebView()
                val fresh = store.getCookies()
                cookieInput.setText(fresh)
                statusView.text = "Status: ${if (store.isLoggedIn()) "ZALOGOWANO" else "BRAK SESJI W WEBVIEW"}\nCiastka w pamięci: ${store.cookieNamesSummary()}"
                Toast.makeText(context, if (fresh.isBlank()) "WebView nie ma ciastek dla filmyonline.cc" else "Zsynchronizowano ciastka", Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(btnSyncWv)

        val btnClearCf = Button(context).apply {
            text = "Usuń ciasteczka (wymuś nowe Cloudflare)"
            setOnClickListener {
                store.clearCookiesAndForceCf()
                cookieInput.setText("")
                statusView.text = "Status: NIEZALOGOWANO\nCiastka w pamięci: brak"
                Toast.makeText(context, "Usunięto ciasteczka — przy kolejnym wejściu wymusi nowe CF", Toast.LENGTH_LONG).show()
            }
        }
        root.addView(btnClearCf)

        root.addView(section("Klient i punkt startowy"))
        val startUrlInput = EditText(context).apply {
            hint = "Adres startowy (np. https://filmyonline.cc/)"
            setText(store.getStartUrl())
            setSingleLine(true)
        }
        root.addView(startUrlInput)

        val uaPresets = arrayOf("Firefox Mobile (domyślny)", "Chrome Android", "Firefox Desktop")
        val uaSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, uaPresets)
        }
        root.addView(uaSpinner)

        val uaInput = EditText(context).apply {
            hint = "User-Agent"
            setText(store.getUserAgent())
            minLines = 2
            maxLines = 3
        }
        root.addView(uaInput)

        uaSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            private var first = true
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (first) { first = false; return }
                uaInput.setText(
                    when (pos) {
                        1 -> SourceSessionStore.CHROME_ANDROID_UA
                        2 -> SourceSessionStore.DESKTOP_FF_UA
                        else -> SourceSessionStore.DEFAULT_UA
                    }
                )
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val refInput = EditText(context).apply {
            hint = "Referer"
            setText(store.getReferer())
            setSingleLine(true)
        }
        root.addView(refInput)

        val cbBlockAds = CheckBox(context).apply {
            text = "Blokuj przekierowania reklamowe / trackery"
            isChecked = store.isBlockAds()
        }
        root.addView(cbBlockAds)

        val cbDiag = CheckBox(context).apply {
            text = "Tryb diagnostyczny (szczegółowe logi)"
            isChecked = store.isDiagMode()
        }
        root.addView(cbDiag)

        root.addView(section("Logi błędów (filmyonline.cc)"))
        val logText = TextView(context).apply {
            text = SourceErrorLog.dump().ifBlank { "Brak wpisów w buforze." }
            textSize = 11f
        }
        root.addView(logText)

        val logBtns = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val btnCopy = Button(context).apply {
            text = "Kopiuj"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("log_filmyonline", logText.text))
                Toast.makeText(context, "Skopiowano logi", Toast.LENGTH_SHORT).show()
            }
        }
        val btnShare = Button(context).apply {
            text = "Udostępnij"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Logi filmyonline.cc")
                    putExtra(Intent.EXTRA_TEXT, logText.text.toString())
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(Intent.createChooser(send, "Udostępnij logi").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        val btnClearLog = Button(context).apply {
            text = "Wyczyść"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                SourceErrorLog.clear()
                logText.text = "Brak wpisów w buforze."
            }
        }
        logBtns.addView(btnCopy)
        logBtns.addView(btnShare)
        logBtns.addView(btnClearLog)
        root.addView(logBtns)

        val scroll = ScrollView(context).apply { addView(root) }

        AlertDialog.Builder(context)
            .setTitle("Ustawienia: filmyonline.cc")
            .setView(scroll)
            .setPositiveButton("Zapisz") { _, _ ->
                val cookiesVal = cookieInput.text.toString().trim()
                store.saveCookies(cookiesVal)
                store.saveCredentials(
                    userInput.text.toString(),
                    passInput.text.toString(),
                    cbRemember.isChecked,
                    cbClearPw.isChecked
                )
                store.saveStartUrl(startUrlInput.text.toString())
                store.saveUserAgent(uaInput.text.toString())
                store.saveReferer(refInput.text.toString())
                store.saveFlags(cbBlockAds.isChecked, cbDiag.isChecked)
                if (cookiesVal.isNotBlank()) store.markLoggedIn(true)
                Toast.makeText(context, "Zapisano ustawienia dla filmyonline.cc", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Zamknij", null)
            .show()
    }
}
