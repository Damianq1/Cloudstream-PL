package com.example.airouter

import android.util.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.*
import okhttp3.Interceptor
import okhttp3.Response
import org.jsoup.Jsoup
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLPeerUnverifiedException

data class SiteConfig(
    val site: String,
    val user: String = "",
    val pass: String = "",
    val cookie: String = ""
) {
    val base: String get() = if (site.startsWith("http")) site.trimEnd('/') else "https://$site"
    val host: String get() = base.substringAfter("://").substringBefore("/")
}

class AiRouterProvider(private val configs: List<SiteConfig>) : MainAPI() {
    override var name = "AiRouter"
    override var lang = "pl"
    override var mainUrl = configs.firstOrNull()?.base?.plus("/") ?: ""
    override val hasMainPage = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val cfKiller by lazy { CloudflareKiller() }
    private val interceptor by lazy { CfInterceptor(cfKiller) }
    private val deadSites = mutableSetOf<String>()

    class CfInterceptor(private val killer: CloudflareKiller) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val res = chain.proceed(req)
            val body = res.peekBody(1024 * 1024).string()
            val title = Jsoup.parse(body).select("title").text()
            if (title == "Just a moment...") return killer.intercept(chain)
            return res
        }
    }

    private fun configFor(host: String): SiteConfig? = configs.firstOrNull { it.host.equals(host, true) }
    private fun cookieFor(host: String): String = configFor(host)?.cookie ?: ""

    private fun isSinkhole(host: String): Boolean = try {
        val ip = InetAddress.getByName(host).hostAddress ?: ""
        ip.startsWith("192.0.2.") || ip.startsWith("198.51.100.") || ip.startsWith("203.0.113.") || ip == "0.0.0.0"
    } catch (e: Exception) { false }

    private suspend fun getDoc(url: String, referer: String? = null, headers: Map<String, String> = emptyMap()): org.jsoup.nodes.Document? {
        val host = url.substringAfter("://").substringBefore("/")
        val cookie = cookieFor(host)
        val h = headers + (if (cookie.isNotBlank()) mapOf("Cookie" to cookie) else emptyMap())
        return try {
            app.get(url, referer = referer, headers = h, interceptor = interceptor).document
        } catch (e: UnknownHostException) { deadSites.add(host); Log.w("AiRouter", "NXDOMAIN $url"); null }
        catch (e: SocketTimeoutException) { Log.w("AiRouter", "TIMEOUT $url"); null }
        catch (e: SSLPeerUnverifiedException) { deadSites.add(host); Log.w("AiRouter", "SSL $url"); null }
        catch (e: IOException) { if (e.message != "Canceled") Log.w("AiRouter", "IO $url"); null }
        catch (e: Exception) { Log.w("AiRouter", "ERR $url ${e.message}"); null }
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        if (query.startsWith("http")) {
            return listOf(newMovieSearchResponse(query.substringAfterLast("/").replace("-", " "), query, TvType.Movie) {})
        }
        val q = query.replace(" ", "+")
        val templates = listOf("?s=", "search?q=", "szukaj?q=", "api/search?q=")
        val out = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()
        for (cfg in configs) {
            if (cfg.host in deadSites) continue
            if (isSinkhole(cfg.host)) { deadSites.add(cfg.host); continue }
            for (t in templates) {
                try {
                    val url = cfg.base + "/" + t + q
                    val doc = app.get(url, headers = if (cfg.cookie.isNotBlank()) mapOf("Cookie" to cfg.cookie) else emptyMap(), interceptor = interceptor).document
                    val hits = doc.select("article, div.post, div.item, a[href*=/movie/], a[href*=/film/], a[href*=/series/], a[href*=/serial/]")
                    if (hits.isNotEmpty()) {
                        hits.forEach { el ->
                            val a = el.selectFirst("a[href]") ?: return@forEach
                            val href = a.attr("href")
                            if (href.isBlank()) return@forEach
                            val abs = if (href.startsWith("http")) href else cfg.base + "/" + href.trimStart('/')
                            if (!seen.add(abs)) return@forEach
                            val title = a.text().trim().ifBlank { href.substringAfterLast("/").replace("-", " ") }
                            val type = if (abs.contains("/series/", true) || abs.contains("/serial/", true)) TvType.TvSeries else TvType.Movie
                            val poster = a.selectFirst("img")?.attr("src")?.let { if (it.startsWith("http")) it else cfg.base + "/" + it.trimStart('/') }
                            out.add(newMovieSearchResponse(title, abs, type) { this.posterUrl = poster })
                        }
                        break
                    }
                } catch (e: Exception) { }
            }
        }
        return out.distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = getDoc(url) ?: return null
        val host = url.substringAfter("://").substringBefore("/")
        val cfg = configFor(host)
        val base = cfg?.base ?: mainUrl.trimEnd('/')
        val title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: doc.title().substringBefore("|").trim()
        val poster = doc.selectFirst("img[src*=poster], img[src*=cover], img[src*=images]")?.attr("src")?.let {
            if (it.startsWith("http")) it else "$base/${it.trimStart('/')}"
        }
        val plot = doc.selectFirst(".description, .plot, [itemprop=description], p")?.text()?.trim()
        val eps = doc.select("a[href*=odcinek], a[href*=episode], a[href*=sezon]").mapIndexedNotNull { i, el ->
            val u = el.attr("href")
            if (u.isBlank()) null else {
                val abs = if (u.startsWith("http")) u else "$base/${u.trimStart('/')}"
                newEpisode(abs) { this.name = el.text().trim().ifBlank { "Odcinek ${i + 1}" } }
            }
        }
        return if (eps.isEmpty()) {
            newMovieLoadResponse(title, url, TvType.Movie, url) { this.posterUrl = poster; this.plot = plot }
        } else {
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, eps) { this.posterUrl = poster; this.plot = plot }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val host = data.substringAfter("://").substringBefore("/")
        val cfg = configFor(host)
        val base = cfg?.base ?: mainUrl.trimEnd('/')
        var added = false
        if (host.contains("maxvod", true)) {
            try { added = resolveMaxVod(data, base, cfg?.cookie ?: "", subtitleCallback, callback) } catch (e: Exception) { Log.w("AiRouter", "maxvod ${e.message}") }
            if (added) return true
        }
        val doc = getDoc(data) ?: return false
        doc.select("video source[src]").forEach { s ->
            val file = s.attr("src").let { if (it.startsWith("http")) it else "$base/${it.trimStart('/')}" }
            if (file.contains(".m3u8", true)) M3u8Helper.generateM3u8(name, file, data).forEach(callback)
            else callback.invoke(newExtractorLink(name, name, file, ExtractorLinkType.VIDEO) { this.referer = data })
            added = true
        }
        doc.select("iframe[src]").forEach { ifr ->
            val src = ifr.attr("src").let { if (it.startsWith("http")) it else "$base/${it.trimStart('/')}" }
            try { loadExtractor(src, data, subtitleCallback, callback); added = true } catch (_: Exception) { }
        }
        return added
    }

    private suspend fun resolveMaxVod(
        movieUrl: String,
        base: String,
        cookie: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val h = if (cookie.isNotBlank()) mapOf("Cookie" to cookie) else emptyMap()
        val movieDoc = try { app.get(movieUrl, headers = h, interceptor = interceptor).document } catch (e: Exception) { return false }
        val iframe = movieDoc.selectFirst("iframe[src]")?.attr("src") ?: return false
        val playerUrl = if (iframe.startsWith("http")) iframe else "$base/${iframe.trimStart('/')}"
        val playerHtml = try { app.get(playerUrl, referer = movieUrl, headers = h, interceptor = interceptor).text } catch (e: Exception) { return false }
        val sourcesMatch = Regex("SOURCES\\s*=\\s*(\\[[^\\]]+\\])").find(playerHtml) ?: return false
        val sources = org.json.JSONArray(sourcesMatch.groupValues[1])
        val uuids = LinkedHashSet<String>()
        for (i in 0 until sources.length()) {
            val u = sources.getJSONObject(i).optString("uuid")
            if (u.isNotBlank()) uuids.add(u)
        }
        var found = false
        uuids.forEach { uuid ->
            try {
                val apiResp = app.get(
                    "$base/api/player/url/$uuid",
                    referer = playerUrl,
                    headers = h + mapOf("Accept" to "application/json", "X-Requested-With" to "XMLHttpRequest"),
                    interceptor = interceptor
                ).text
                val playPath = org.json.JSONObject(apiResp).optString("url")
                if (playPath.isNotBlank()) {
                    val playUrl = if (playPath.startsWith("http")) playPath else "$base/${playPath.trimStart('/')}"
                    val playHtml = app.get(playUrl, referer = playerUrl, headers = h, interceptor = interceptor).text
                    Regex("<meta[^>]+http-equiv=['\"]refresh['\"][^>]+content=['\"][^'\"]*url=['\"]([^'\"]+)['\"]", RegexOption.IGNORE_CASE).find(playHtml)?.let { mr ->
                        val stream = mr.groupValues[1]
                        if (stream.startsWith("http") && (stream.contains(".mp4") || stream.contains(".m3u8") || stream.contains(":4545") || stream.contains("5.187"))) {
                            callback.invoke(newExtractorLink(name, name, stream, ExtractorLinkType.VIDEO) { this.referer = base + "/" })
                            found = true
                        }
                    }
                }
            } catch (e: Exception) { Log.w("AiRouter", "uuid $uuid ${e.message}") }
        }
        return found
    }
}
