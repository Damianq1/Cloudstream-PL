package com.example.airouter

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.*
import okhttp3.Interceptor
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

class AiRouterProvider(
    private val sites: List<String>
) : MainAPI() {
    override var name = "AiRouter"
    override var lang = "pl"
    override var mainUrl = sites.firstOrNull()?.let { if (it.startsWith("http")) it else "https://$it/" } ?: ""
    override val hasMainPage = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val cfKiller by lazy { CloudflareKiller() }
    private val interceptor by lazy { CfInterceptor(cfKiller) }

    class CfInterceptor(private val killer: CloudflareKiller) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val res = chain.proceed(req)
            val body = res.peekBody(1024 * 1024).string()
            val title = Jsoup.parse(body).select("title").text()
            if (title == "Just a moment...") {
                return killer.intercept(chain)
            }
            return res
        }
    }

    private fun Element.toResult(base: String): SearchResponse? {
        val a = selectFirst("a[href]") ?: return null
        val href = a.attr("href")
        if (href.isBlank()) return null
        val abs = if (href.startsWith("http")) href else base.trimEnd('/') + href
        val title = selectFirst("img")?.attr("alt")?.ifBlank { null }
            ?: a.text().ifBlank { null } ?: return null
        val poster = selectFirst("img")?.attr("src")?.let {
            if (it.startsWith("http")) it else base.trimEnd('/') + it
        }
        val type = if (abs.contains("/series/", true) || abs.contains("/serial/", true)) TvType.TvSeries else TvType.Movie
        return newMovieSearchResponse(title, abs, type) {
            this.posterUrl = poster
            this.posterHeaders = cfKiller.getCookieHeaders(base).toMap()
        }
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        if (query.startsWith("http")) {
            return listOf(newMovieSearchResponse(
                query.substringAfterLast("/").replace("-", " "), query, TvType.Movie
            ) {})
        }
        val templates = listOf("?s=", "search?q=", "szukaj?q=", "api/search?q=")
        val q = query.replace(" ", "+")
        val out = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()
        for (site in sites) {
            val base = if (site.startsWith("http")) site else "https://$site/"
            for (t in templates) {
                try {
                    val doc = app.get("$base$t$q", interceptor = interceptor).document
                    val hits = doc.select("article, div.post, div.item, a[href*=/movie/], a[href*=/film/], a[href*=/series/], a[href*=/serial/]")
                    if (hits.isNotEmpty()) {
                        hits.forEach { el ->
                            el.toResult(base)?.let { r ->
                                if (seen.add(r.url)) out.add(r)
                            }
                        }
                        break
                    }
                } catch (e: Exception) { }
            }
        }
        return out.distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url, interceptor = interceptor).document
        val title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null }
            ?: doc.title().substringBefore("|").trim()
        val poster = doc.selectFirst("img[src*=poster], img[src*=cover], img[src*=images]")?.attr("src")?.let {
            if (it.startsWith("http")) it else mainUrl.trimEnd('/') + it
        }
        val plot = doc.selectFirst(".description, .plot, [itemprop=description], p")?.text()?.trim()
        val eps = doc.select("a[href*=odcinek], a[href*=episode], a[href*=sezon]").mapIndexedNotNull { i, el ->
            val u = el.attr("href")
            if (u.isBlank()) null else {
                val abs = if (u.startsWith("http")) u else mainUrl.trimEnd('/') + u
                newEpisode(abs) { this.name = el.text().trim().ifBlank { "Odcinek ${i + 1}" } }
            }
        }
        return if (eps.isEmpty()) {
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = poster
                this.posterHeaders = cfKiller.getCookieHeaders(mainUrl).toMap()
                this.plot = plot
            }
        } else {
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, eps) {
                this.posterUrl = poster
                this.posterHeaders = cfKiller.getCookieHeaders(mainUrl).toMap()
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
        var added = false
        // 1) maxvod dedykowany resolver
        if (data.contains("maxvod.", true) || mainUrl.contains("maxvod.", true)) {
            try {
                resolveMaxVod(data, subtitleCallback, callback)
                added = true
            } catch (e: Exception) {
                android.util.Log.w("AiRouter", "resolveMaxVod: ${e.message}", e)
            }
        }
        // 2) generyczny skan HTML (video source, iframe, track)
        try {
            val doc = app.get(data, interceptor = interceptor).document
            doc.select("video source[src]").forEach { s ->
                val file = s.attr("src").let { if (it.startsWith("http")) it else mainUrl.trimEnd('/') + it }
                val label = s.attr("label").ifBlank { null }
                if (file.contains(".m3u8", true)) {
                    M3u8Helper.generateM3u8(name, file, data).forEach(callback)
                } else {
                    callback.invoke(
                        newExtractorLink(name, name, file, ExtractorLinkType.VIDEO) {
                            this.referer = data
                            this.quality = getQualityFromName(label)
                        }
                    )
                }
                added = true
            }
            doc.select("video track[src], track[kind=subtitles][src], track[kind=captions][src]").forEach { t ->
                val subUrl = t.attr("src").let { if (it.startsWith("http")) it else mainUrl.trimEnd('/') + it }
                val label = t.attr("label").ifBlank { t.attr("srclang").ifBlank { "Polski" } }
                subtitleCallback.invoke(SubtitleFile(label, subUrl))
            }
            doc.select("iframe[src]").forEach { ifr ->
                val src = ifr.attr("src").let { if (it.startsWith("http")) it else mainUrl.trimEnd('/') + it }
                try { loadExtractor(src, data, subtitleCallback, callback); added = true } catch (_: Exception) { }
            }
        } catch (e: Exception) {
            android.util.Log.w("AiRouter", "loadLinks: ${e.message}", e)
        }
        return added
    }

    private suspend fun resolveMaxVod(
        movieUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        try {
            val movieDoc = app.get(movieUrl, interceptor = interceptor).document
            val iframe = movieDoc.selectFirst("iframe[src]")?.attr("src") ?: return
            val playerUrl = if (iframe.startsWith("http")) iframe else mainUrl.trimEnd('/') + iframe
            val playerHtml = app.get(playerUrl, referer = movieUrl, interceptor = interceptor).text
            val sourcesMatch = Regex("""SOURCES\s*=\s*(\[[^\]]+\])""").find(playerHtml) ?: return
            val sources = org.json.JSONArray(sourcesMatch.groupValues[1])
            val uuids = LinkedHashSet<String>()
            for (i in 0 until sources.length()) {
                val u = sources.getJSONObject(i).optString("uuid")
                if (u.isNotBlank()) uuids.add(u)
            }
            uuids.forEach { uuid ->
                try {
                    val apiResp = app.get(
                        mainUrl.trimEnd('/') + "/api/player/url/$uuid",
                        referer = playerUrl,
                        headers = mapOf(
                            "Accept" to "application/json",
                            "X-Requested-With" to "XMLHttpRequest"
                        ),
                        interceptor = interceptor
                    ).text
                    val playPath = org.json.JSONObject(apiResp).optString("url")
                    if (playPath.isNotBlank()) {
                        val playUrl = if (playPath.startsWith("http")) playPath else mainUrl.trimEnd('/') + playPath
                        val playHtml = app.get(playUrl, referer = playerUrl, interceptor = interceptor).text
                        Regex("""url=['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE).find(playHtml)?.let { mr ->
                            val stream = mr.groupValues[1]
                            if (stream.startsWith("http")) {
                                callback.invoke(
                                    newExtractorLink(name, name, stream, ExtractorLinkType.VIDEO) {
                                        this.referer = mainUrl
                                    }
                                )
                            }
                        }
                    }
                } catch (e: Exception) { }
            }
        } catch (e: Exception) { }
    }
}
