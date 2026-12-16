package com.example.airouter

import android.app.AlertDialog
import android.content.Context
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Toast
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import org.json.JSONObject

@CloudstreamPlugin
class AiRouterPlugin : Plugin() {
    override fun load(context: Context) {
        val prefs = context.getSharedPreferences("airouter_prefs", Context.MODE_PRIVATE)
        registerMainAPI(AiRouterProvider(prefs))
    }

    override fun openSettings(context: Context) {
        val prefs = context.getSharedPreferences("airouter_prefs", Context.MODE_PRIVATE)
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }

        val presetGroup = RadioGroup(context).apply { orientation = RadioGroup.HORIZONTAL }
        val rbGemini = RadioButton(context).apply { text = "Gemini"; id = 1001 }
        val rbOpenRouter = RadioButton(context).apply { text = "OpenRouter"; id = 1002 }
        val rbOpenAI = RadioButton(context).apply { text = "OpenAI"; id = 1003 }
        val rbCustom = RadioButton(context).apply { text = "Custom"; id = 1004 }
        presetGroup.addView(rbGemini); presetGroup.addView(rbOpenRouter)
        presetGroup.addView(rbOpenAI); presetGroup.addView(rbCustom)
        layout.addView(presetGroup)

        val etEndpoint = EditText(context).apply {
            hint = "API Endpoint URL"
            setText(prefs.getString("endpoint", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"))
        }
        layout.addView(etEndpoint)

        val etKey = EditText(context).apply {
            hint = "API Key (AIza... lub sk-...)"
            setText(prefs.getString("apikey", ""))
        }
        layout.addView(etKey)

        val etModel = EditText(context).apply {
            hint = "Model Name"
            setText(prefs.getString("model", "gemini-2.5-flash"))
        }
        layout.addView(etModel)

        val etSite = EditText(context).apply {
            hint = "Target Website URL"
            setText(prefs.getString("site", ""))
        }
        layout.addView(etSite)

        val btnTest = Button(context).apply { text = "Testuj Router API" }
        layout.addView(btnTest)

        val dialog = AlertDialog.Builder(context)
            .setTitle("AiRouter – Ustawienia")
            .setView(layout)
            .setPositiveButton("Zapisz", null)
            .setNegativeButton("Anuluj", null)
            .create()

        presetGroup.setOnCheckedChangeListener { _, checkedId ->
            when (checkedId) {
                1001 -> { etEndpoint.setText("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"); etModel.setText("gemini-2.5-flash") }
                1002 -> { etEndpoint.setText("https://openrouter.ai/api/v1/chat/completions"); etModel.setText("google/gemini-2.5-flash") }
                1003 -> { etEndpoint.setText("https://api.openai.com/v1/chat/completions"); etModel.setText("gpt-4o-mini") }
                1004 -> {}
            }
        }

        btnTest.setOnClickListener {
            Thread {
                try {
                    val endpoint = etEndpoint.text.toString().trim()
                    val key = etKey.text.toString().trim()
                    val model = etModel.text.toString().trim()
                    val body = JSONObject().apply {
                        put("model", model)
                        put("messages", org.json.JSONArray().put(JSONObject().put("role", "user").put("content", "ping")))
                        put("max_tokens", 5)
                    }
                    val res = app.post(
                        url = endpoint,
                        headers = mapOf("Authorization" to "Bearer $key", "Content-Type" to "application/json"),
                        json = body
                    )
                    val msg = if (res.code in 200..299) "✅ SUKCES: Połączono z $model"
                              else "❌ BŁĄD HTTP ${res.code}: ${res.text.take(150)}"
                    btnTest.post { Toast.makeText(context, msg, Toast.LENGTH_LONG).show() }
                } catch (e: Exception) {
                    btnTest.post { Toast.makeText(context, "❌ BŁĄD: ${e.message}", Toast.LENGTH_LONG).show() }
                }
            }.start()
        }

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                prefs.edit()
                    .putString("endpoint", etEndpoint.text.toString().trim())
                    .putString("apikey", etKey.text.toString().trim())
                    .putString("model", etModel.text.toString().trim())
                    .putString("site", etSite.text.toString().trim())
                    .apply()
                Toast.makeText(context, "✅ Zapisano ustawienia", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.show()
    }
}
