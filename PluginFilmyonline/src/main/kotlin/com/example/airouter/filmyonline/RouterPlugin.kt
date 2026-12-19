package com.example.airouter.filmyonline

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class RouterPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(RouterProvider(context.applicationContext))
        openSettings = { ctx ->
            SourceSettingsDialog.show(ctx)
        }
    }
}
