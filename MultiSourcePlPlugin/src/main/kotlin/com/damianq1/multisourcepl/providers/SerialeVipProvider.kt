package com.damianq1.multisourcepl.providers

import com.damianq1.multisourcepl.EmbedRouter
import java.net.HttpURLConnection
import java.net.URL

class SerialeVipProvider {
    val mainUrl = "https://seriale.vip"

    fun playlistUrl(newsId: String): String =
        "$mainUrl/engine/ajax/controller.php?mod=playlists&news_id=$newsId&xfield=pl"

    fun extractNewsId(pageUrl: String): String? =
        Regex("""/(\d+)-""").find(pageUrl)?.groupValues?.get(1)

    fun fetchPlaylist(newsId: String, referer: String): String {
        val conn = (URL(playlistUrl(newsId)).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 10000
            EmbedRouter.defaultHeaders(referer).forEach { (k, v) -> setRequestProperty(k, v) }
            setRequestProperty("X-Requested-With", "XMLHttpRequest")
            setRequestProperty("Accept", "application/json, text/javascript, */*; q=0.01")
        }
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    fun parseEmbeds(raw: String): List<String> {
        val found = mutableListOf<String>()

        Regex("""data-(?:link|url)=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(raw)
            .forEach { found += EmbedRouter.normalizeUrl(it.groupValues[1]) }

        Regex("""<iframe[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(raw)
            .forEach { found += EmbedRouter.normalizeUrl(it.groupValues[1]) }

        Regex("""["'](?:file|url)["']\s*:\s*["']([^"']+)["']""")
            .findAll(raw)
            .forEach { found += EmbedRouter.normalizeUrl(it.groupValues[1].replace("\\/", "/")) }

        return found
            .filter { it.startsWith("http") && !EmbedRouter.isBlocked(it) }
            .distinct()
    }
}
