package com.damianq1.multisourcepl.providers

import com.damianq1.multisourcepl.EmbedRouter
import java.net.HttpURLConnection
import java.net.URL

class ObejrzyjToProvider {
    val mainUrl = "https://obejrzyj.to"

    fun extractEmbedsFromHtml(html: String): List<String> =
        Regex("""<iframe[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(html)
            .map { EmbedRouter.normalizeUrl(it.groupValues[1]) }
            .filter { it.isNotBlank() && !EmbedRouter.isBlocked(it) }
            .distinct()
            .toList()

    fun fetchEmbeds(watchUrl: String): List<String> {
        val conn = (URL(watchUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 10000
            EmbedRouter.defaultHeaders("$mainUrl/").forEach { (k, v) -> setRequestProperty(k, v) }
        }
        val html = conn.inputStream.bufferedReader().use { it.readText() }
        return extractEmbedsFromHtml(html)
    }
}
