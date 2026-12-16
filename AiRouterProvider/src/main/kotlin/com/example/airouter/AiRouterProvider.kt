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
    override var mainUrl: String = prefs.getString("site", "") ?: ""
    override var name: String = "AiRouter"
    override val hasMainPage: Boolean = false
    override val supportedTypes: Set<TvType> = setOf(TvType.Movie, TvType.TvSeries)

    init {
        if (CookieHandler.getDefault() == null) {
            CookieHandler.setDefault(CookieManager(null, CookiePolicy.ACCEPT_ALL))
        }
    }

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

    private val streamDirectRegex = Regex("""https?://[^\s"'<>\\]+\.(?:m3u8|mp4|mpd|ts)(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)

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

    private data class AiLoadResponse(
        override var name: String,
        override var url: String,
        override var type: TvType,
        override var posterUrl: String? = null,
        override var plot: String? = null,
        override var episodes: MutableList<Episode> = mutableListOf()
    ) : LoadResponse {
        override var apiName: String = "AiRouter"
        override var year: Int? = null
        override var score: Score? = null
        override var tags: List<String>? = null
        override var duration: Int? = null
        override var trailers: MutableList<TrailerData> = mutableListOf()
        override var recommendations: List<SearchResponse>? = null
        override var actors: List<ActorData>? = null
        override var comingSoon: Boolean = false
        override var syncData: MutableMap<String, String> = mutableMapOf()
        override var posterHeaders: Map<String, String>? = null
        override var backgroundPosterUrl: String? = null
        override var logoUrl: String? = null
        override var contentRating: String? = null
        override var uniqueUrl: String = ""
        override var rating: Int? = null
    }

    // SEARCH BEZ AI – Jsoup z /?s=query
    override suspend fun search(query: String): List<SearchResponse>? {
        if (mainUrl.isBlank())
            throw ErrorLoadingException("Nie ustawiono adresu strony w ustawieniach wtyczki.")
        if (query.startsWith("http")) {
            return listOf(AiSearchResponse(query.substringAfterLast("/").replace("-", " "), query, TvType.Movie, null))
        }
        val url = "$mainUrl/?s=${query.replace(" ", "+")}"
        val html = httpGet(url)
        val doc = Jsoup.parse(html)
        val out = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()
        doc.select("a[href*=/movie/], a[href*=/series/]").forEach { a ->
            val href = a.attr("href")
            if (href.isBlank() || !seen.add(href)) return@forEach
            val abs = if (href.startsWith("http")) href else mainUrl.trimEnd('/') + href
            val title = a.text().trim().ifBlank { href.substringAfterLast("/").replace("-", " ") }
            val type = if (abs.contains("/series/", true)) TvType.TvSeries else TvType.Movie
            val poster = a.selectFirst("img")?.attr("src")?.let { if (it.startsWith("http")) it else mainUrl.trimEnd('/') + it }
            out.add(AiSearchResponse(title, abs, type, poster))
        }
        return out.distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse? {
        val html = httpGet(url)
        val doc = Jsoup.parse(html)
        val title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: doc.title().substringBefore("|").trim()
        val poster = doc.selectFirst("img[src*=poster], img[src*=images]")?.attr("src")?.let {
            if (it.startsWith("http")) it else mainUrl.trimEnd('/') + it
        }
        val plot = doc.selectFirst("p, .description")?.text()?.trim()
        val type = if (url.contains("/series/", true)) TvType.TvSeries else TvType.Movie
        val episodes = mutableListOf<Episode>()
        if (type == TvType.Movie) {
            episodes.add(newEpisode(url) { this.name = "Odtwórz" })
        } else {
            val eps = doc.select("a[href*=sezon], a[href*=odcinek], option[value*=sezon]")
            eps.forEachIndexed { i, el ->
                val u = el.attr("href").ifBlank { el.attr("value") }
                if (u.isNotBlank()) {
                    val abs = if (u.startsWith("http")) u else mainUrl.trimEnd('/') + u
                    episodes.add(newEpisode(abs) { this.name = "Odcinek ${i + 1}" })
                }
            }
            if (episodes.isEmpty()) episodes.add(newEpisode(url) { this.name = "Odtwórz" })
        }
        return AiLoadResponse(title, url, type, poster, plot, episodes)
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val found = LinkedHashSet<String>()
        val isMaxVod = data.contains("maxvod.", true) || mainUrl.contains("maxvod.", true)
        if (isMaxVod) {
            try { found.addAll(resolveMaxVod(data)) } catch (e: Exception) { }
        }
        if (found.isEmpty()) {
            val html = httpGet(data)
            val doc = Jsoup.parse(html)
            doc.select("iframe[src]").forEach { ifr ->
                val s = ifr.attr("src")
                val abs = if (s.startsWith("http")) s else mainUrl.trimEnd('/') + s
                found.add(abs)
            }
        }
        var added = false
        found.forEachIndexed { idx, u ->
            if (streamDirectRegex.matches(u) || u.startsWith("http")) {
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
