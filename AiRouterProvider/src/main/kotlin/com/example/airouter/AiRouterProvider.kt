package com.example.airouter

import android.content.SharedPreferences
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.BufferedReader
import java.net.CookieHandler
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URL

class AiRouterProvider(private val prefs: SharedPreferences) : MainAPI() {
    override var name: String = "AiRouter"
    override val hasMainPage: Boolean = false
    override val supportedTypes: Set<TvType> = setOf(TvType.Movie, TvType.TvSeries)

    private val sites: List<String> by lazy {
        (prefs.getString("site", "") ?: "").split(";").map { it.trim() }.filter { it.isNotBlank() }
    }

    override var mainUrl: String
        get() = sites.firstOrNull()?.let { if (it.startsWith("http")) it else "https://$it/" } ?: ""
        set(_) {}

    init {
        if (CookieHandler.getDefault() == null) {
            CookieHandler.setDefault(CookieManager(null, CookiePolicy.ACCEPT_ALL))
        }
    }

    private val streamRegex = Regex("""https?://[^\s"'<>\\]+\.(?:m3u8|mp4|mpd|ts)(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)

    private fun httpGet(url: String, referer: String? = null, extraHeaders: Map<String, String> = emptyMap()): String {
        var attempt = 0
        while (true) {
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.connectTimeout = 30000
                conn.readTimeout = 60000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
                conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                conn.setRequestProperty("Accept-Language", "pl-PL,pl;q=0.9,en;q=0.8")
                if (referer != null) conn.setRequestProperty("Referer", referer)
                extraHeaders.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                return conn.inputStream.bufferedReader().use(BufferedReader::readText)
            } catch (e: Exception) {
                attempt++
                if (attempt >= 3) throw e
                Thread.sleep(2000L * attempt)
            }
        }
    }

    private fun extractByPatterns(html: String): List<String> {
        val out = LinkedHashSet<String>()
        listOf(
            Regex("""url=['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE),
            Regex("""<meta[^>]+property=['"]og:video[^'"]*['"][^>]+content=['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE),
            Regex("""<iframe[^>]+src=['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE),
            Regex("""(?:file|source|src)\s*[:=]\s*['"](https?://[^'"]+)['"]""", RegexOption.IGNORE_CASE),
            Regex("""data-(?:src|video|player|file|stream|url)\s*=\s*['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE),
            streamRegex
        ).forEach { regex ->
            regex.findAll(html).forEach { m ->
                val v = m.groupValues.getOrElse(1) { m.value }
                if (v.startsWith("http")) out.add(v)
                else if (v.startsWith("/")) out.add(mainUrl.trimEnd('/') + v)
            }
        }
        return out.toList()
    }

    private fun resolveMaxVod(movieUrl: String): List<String> {
        val out = LinkedHashSet<String>()
        try {
            val movieHtml = httpGet(movieUrl)
            val iframeMatch = Regex("""<iframe[^>]+src=['"]([^'"]+)['"]""").find(movieHtml)
            val playerPath = iframeMatch?.groupValues?.get(1)
            if (playerPath.isNullOrBlank()) return emptyList()
            val playerUrl = if (playerPath.startsWith("http")) playerPath else mainUrl.trimEnd('/') + playerPath
            val playerHtml = httpGet(playerUrl, referer = movieUrl)
            val sourcesMatch = Regex("""SOURCES\s*=\s*(\[[^\]]+\])""").find(playerHtml) ?: return emptyList()
            val sources = try { JSONArray(sourcesMatch.groupValues[1]) } catch (e: Exception) { return emptyList() }
            val uuids = LinkedHashSet<String>()
            for (i in 0 until sources.length()) {
                val u = sources.getJSONObject(i).optString("uuid")
                if (u.isNotBlank()) uuids.add(u)
            }
            uuids.forEach { uuid ->
                try {
                    val apiUrl = mainUrl.trimEnd('/') + "/api/player/url/$uuid"
                    val apiResp = httpGet(apiUrl, referer = playerUrl, extraHeaders = mapOf(
                        "Accept" to "application/json",
                        "X-Requested-With" to "XMLHttpRequest"
                    ))
                    val playPath = try { JSONObject(apiResp).optString("url") } catch (e: Exception) { "" }
                    if (playPath.isNotBlank()) {
                        val playUrl = if (playPath.startsWith("http")) playPath else mainUrl.trimEnd('/') + playPath
                        val playHtml = httpGet(playUrl, referer = playerUrl)
                        val mr = Regex("""url=['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE).find(playHtml)
                        if (mr != null) {
                            val stream = mr.groupValues[1]
                            if (stream.startsWith("http")) out.add(stream)
                        }
                    }
                } catch (e: Exception) { }
            }
        } catch (e: Exception) { }
        return out.toList()
    }

    private data class AiSearchResponse(
        override var name: String,
        override var url: String,
        override var type: TvType?,
        override var posterUrl: String? = null
    ) : SearchResponse {
        override var apiName: String = "AiRouter"
        override var posterHeaders: Map<String, String>? = null
        override var id: Int? = null
        override var quality: SearchQuality? = null
        override var score: Score? = null
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        if (query.startsWith("http")) {
            return listOf(AiSearchResponse(query.substringAfterLast("/").replace("-", " "), query, TvType.Movie, null))
        }
        val out = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()
        sites.forEach { site ->
            val base = if (site.startsWith("http")) site else "https://$site/"
            try {
                val url = "$base/?s=${query.replace(" ", "+")}"
                val html = httpGet(url)
                val doc = Jsoup.parse(html)
                doc.select("a[href*=/movie/], a[href*=/film/], a[href*=/series/], a[href*=/serial/], a[href*=/watch/]").forEach { a ->
                    val href = a.attr("href")
                    if (href.isBlank() || !seen.add(href)) return@forEach
                    val abs = if (href.startsWith("http")) href else base.trimEnd('/') + href
                    val title = a.text().trim().ifBlank { href.substringAfterLast("/").replace("-", " ") }
                    val type = if (abs.contains("/series/", true) || abs.contains("/serial/", true)) TvType.TvSeries else TvType.Movie
                    val poster = a.selectFirst("img")?.attr("src")?.let { if (it.startsWith("http")) it else base.trimEnd('/') + it }
                    out.add(AiSearchResponse(title, abs, type, poster))
                }
            } catch (e: Exception) { }
        }
        return out.distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse? {
        val html = httpGet(url)
        val doc = Jsoup.parse(html)
        val title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: doc.title().substringBefore("|").trim()
        val poster = doc.selectFirst("img[src*=poster], img[src*=images], img[src*=cover]")?.attr("src")?.let {
            if (it.startsWith("http")) it else mainUrl.trimEnd('/') + it
        }
        val plot = doc.selectFirst("p, .description, .plot, [itemprop=description]")?.text()?.trim()
        val type = if (url.contains("/series/", true) || url.contains("/serial/", true)) TvType.TvSeries else TvType.Movie
        return if (type == TvType.Movie) {
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = poster
                this.plot = plot
            }
        } else {
            val eps = doc.select("a[href*=sezon], a[href*=odcinek], a[href*=episode]").mapIndexedNotNull { i, el ->
                val u = el.attr("href")
                if (u.isBlank()) null else {
                    val abs = if (u.startsWith("http")) u else mainUrl.trimEnd('/') + u
                    newEpisode(abs) { this.name = "Odcinek ${i + 1}" }
                }
            }.toMutableList()
            if (eps.isEmpty()) eps.add(newEpisode(url) { this.name = "Odtwórz" })
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, eps) {
                this.posterUrl = poster
                this.plot = plot
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val found = LinkedHashSet<String>()
        // 1) maxvod resolver
        if (data.contains("maxvod.", true) || mainUrl.contains("maxvod.", true)) {
            try { found.addAll(resolveMaxVod(data)) } catch (e: Exception) { }
        }
        // 2) generyczny skan HTML + iframe
        if (found.isEmpty()) {
            try {
                val html = httpGet(data)
                found.addAll(extractByPatterns(html))
                // iframe: wejdź w każdy iframe i skanuj
                val doc = Jsoup.parse(html)
                doc.select("iframe[src]").forEach { ifr ->
                    val s = ifr.attr("src")
                    val abs = if (s.startsWith("http")) s else mainUrl.trimEnd('/') + s
                    try {
                        val inner = httpGet(abs, referer = data)
                        found.addAll(extractByPatterns(inner))
                    } catch (e: Exception) { }
                    found.add(abs)
                }
            } catch (e: Exception) { }
        }
        var added = false
        found.forEachIndexed { idx, u ->
            if (u.startsWith("http")) {
                callback.invoke(buildLink(u, idx))
                added = true
            }
        }
        return added
    }

    private suspend fun buildLink(url: String, idx: Int): ExtractorLink {
        val type = when {
            url.contains(".m3u8", true) -> ExtractorLinkType.M3U8
            url.contains(".mpd", true) -> ExtractorLinkType.DASH
            else -> null
        }
        val nameLabel = when (type) {
            ExtractorLinkType.M3U8 -> "AI HLS ${idx + 1}"
            ExtractorLinkType.DASH -> "AI DASH ${idx + 1}"
            else -> "AI Stream ${idx + 1}"
        }
        return com.lagradost.cloudstream3.utils.newExtractorLink(
            source = "AiRouter",
            name = nameLabel,
            url = url,
            type = type
        ) {
            this.referer = mainUrl
            this.headers = mapOf(
                "User-Agent" to "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
                "Referer" to mainUrl,
                "Origin" to mainUrl.trimEnd('/')
            )
        }
    }
}
