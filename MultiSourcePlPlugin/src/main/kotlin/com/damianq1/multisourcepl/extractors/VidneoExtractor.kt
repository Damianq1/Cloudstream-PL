package com.damianq1.multisourcepl.extractors

import com.damianq1.multisourcepl.EmbedRouter
import java.net.HttpURLConnection
import java.net.URL

class VidneoExtractor {
    val name = "Vidneo"
    val mainUrl = "https://vidneo.cc"

    fun extract(embedUrl: String, referer: String = "https://obejrzyj.to/"): List<Pair<String, Map<String, String>>> {
        val normalized = EmbedRouter.normalizeUrl(embedUrl)
        val html = fetchText(normalized, referer)
        val playlists = Regex("""https?://[^"'\\\s<>]+/hls/[^"'\\\s<>]+\.m3u8(?:\?[^"'\\\s<>]*)?""")
            .findAll(html)
            .map { it.value.replace("\\/", "/") }
            .distinct()
            .toList()

        val streamHeaders = EmbedRouter.defaultHeaders(normalized)
        return playlists.map { it to streamHeaders }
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
