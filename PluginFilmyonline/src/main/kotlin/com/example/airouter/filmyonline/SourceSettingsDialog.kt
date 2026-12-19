package com.example.airouter.filmyonline

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CookieImportActivity : Activity() {
    private var pendingCookieEdit: EditText? = null
    private var pendingStore: SourceSessionStore? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_PICK)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK && resultCode == RESULT_OK) {
            val uri: Uri? = data?.data
            if (uri != null) {
                val store = SourceSessionStore(applicationContext)
                val imported = store.importCookiesFromUri(uri)
                Toast.makeText(
                    applicationContext,
                    if (imported.isNotBlank()) "Zaimportowano ciastka (filmyonline.cc)" else "Plik pusty lub niepoprawny",
                    Toast.LENGTH_SHORT
                ).show()
                pendingCookieEdit?.setText(imported)
                pendingStore?.markLoggedIn(imported.isNotBlank())
            }
        }
        finish()
    }

    companion object {
        private const val REQ_PICK = 9145
    }
}

object SourceSettingsDialog {
    fun show(context: Context) {
        val store = SourceSessionStore(context)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 28, 36, 24)
        }

        fun section(label: String) = TextView(context).apply {
            text = label
            setPadding(0, 20, 0, 6)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

        // Stan konta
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

        val authRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val btnWebView = Button(context).apply {
            text = "Zaloguj / CF w przeglądarce"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                try {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse(store.getStartUrl()))
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(i)
                } catch (e: Exception) {
                    SourceErrorLog.record("browser_open", e.message ?: "err")
                }
            }
        }
        val btnLogout = Button(context).apply {
            text = "Wyloguj"
            setOnClickListener {
                store.logoutSession()
                statusView.text = "Status: NIEZALOGOWANO\nCiastka w pamięci: brak"
                Toast.makeText(context, "Wylogowano i zresetowano sesję", Toast.LENGTH_SHORT).show()
            }
        }
        authRow.addView(btnWebView)
        authRow.addView(btnLogout)
        root.addView(authRow)

        // Ciasteczka + Cloudflare
        root.addView(section("Ciasteczka i Cloudflare"))
        val cookieInput = EditText(context).apply {
            hint = "Wklej nagłówek Cookie (np. PHPSESSID=...; cf_clearance=...)"
            setText(store.getCookies())
            minLines = 3
            maxLines = 6
        }
        root.addView(cookieInput)

        val cookieBtns1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val btnImportFile = Button(context).apply {
            text = "Import z pliku"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val i = Intent(context, CookieImportActivity::class.java)
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(i)
            }
        }
        val btnSyncWv = Button(context).apply {
            text = "Odczytaj WebView"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                store.syncFromWebView()
                val fresh = store.getCookies()
                cookieInput.setText(fresh)
                statusView.text = "Status: ${if (store.isLoggedIn()) "ZALOGOWANO" else "SPRAWDŹ SESJĘ"}\nCiastka w pamięci: ${store.cookieNamesSummary()}"
                Toast.makeText(context, "Zsynchronizowano ciastka", Toast.LENGTH_SHORT).show()
            }
        }
        cookieBtns1.addView(btnImportFile)
        cookieBtns1.addView(btnSyncWv)
        root.addView(cookieBtns1)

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

        // Klient i adres startowy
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
            override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, pos: Int, id: Long) {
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

        // Logi błędów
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
