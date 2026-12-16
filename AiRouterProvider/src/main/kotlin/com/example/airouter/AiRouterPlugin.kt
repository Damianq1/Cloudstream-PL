package com.example.airouter

import android.app.AlertDialog
import android.content.Context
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
        registerMainAPI(AiRouterProvider(sites))
        openSettings = { ctx -> showSettingsDialog(ctx) }
    }

    private fun showSettingsDialog(context: Context) {
        val prefs = context.getSharedPreferences("airouter_prefs", Context.MODE_PRIVATE)
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }
        val etSite = EditText(context).apply {
            hint = "Target Websites (; separated)"
            setText(prefs.getString("site", ""))
        }
        layout.addView(etSite)
        val dialog = AlertDialog.Builder(context)
            .setTitle("AiRouter - Ustawienia")
            .setView(layout)
            .setPositiveButton("Zapisz", null)
            .setNegativeButton("Anuluj", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = etSite.text.toString().trim()
                prefs.edit().putString("site", value).apply()
                val sites = value.split(";").map { it.trim() }.filter { it.isNotBlank() }
                registerMainAPI(AiRouterProvider(sites))
                Toast.makeText(context, "Zapisano ${sites.size} stron", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.show()
    }
}
