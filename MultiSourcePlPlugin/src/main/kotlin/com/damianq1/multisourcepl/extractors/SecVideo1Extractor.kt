package com.damianq1.multisourcepl.extractors

import com.damianq1.multisourcepl.EmbedRouter
import java.net.HttpURLConnection
import java.net.URL

class SecVideo1Extractor {
    val name = "SecVideo1"
    val mainUrl = "https://secvideo1.online"

    fun extract(embedUrl: String, referer: String = "$mainUrl/"): List<Pair<String, Map<String, String>>> {
        val normalized = EmbedRouter.normalizeUrl(embedUrl)
        val html = fetchText(normalized, referer)
        val candidates = linkedSetOf<String>()

        Regex("""https?://[^"'\\\s<>]+remote_control\.php[^"'\\\s<>]+""")
            .findAll(html)
            .forEach { candidates += it.value.replace("\\/", "/") }

        Regex("""https?://[^"'\\\s<>]+\.mp4(?:\?[^"'\\\s<>]*)?""")
            .findAll(html)
            .forEach { candidates += it.value.replace("\\/", "/") }

        val streamHeaders = EmbedRouter.defaultHeaders("$mainUrl/")
        return candidates.map { it to streamHeaders }
    }

    private fun fetchText(target: String, referer: String): String {
        val conn = (URL(target).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 10000
            EmbedRouter.defaultHeaders(referer).forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return conn.inputStream.bufferedReader().use { it.readText() }
    }
}
