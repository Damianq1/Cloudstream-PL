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

class AiRouterProvider(private val sites: List<String>, private val cookie: String) : MainAPI() {
    override var name = "AiRouter"
    override var lang = "pl"
    override var mainUrl = sites.firstOrNull()?.let { if (it.startsWith("http")) it else "https://$it/" } ?: ""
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

    private fun hostOf(site: String): String = site.substringAfter("://").substringBefore("/").substringBefore(":")

    private fun isSinkhole(host: String): Boolean = try {
        val ip = InetAddress.getByName(host).hostAddress ?: ""
        ip.startsWith("192.0.2.") || ip.startsWith("198.51.100.") || ip.startsWith("203.0.113.") || ip == "0.0.0.0"
    } catch (e: Exception) { false }

    private fun logSkip(site: String, reason: String) {
        deadSites.add(site)
        Log.w("AiRouter", "POMIJAM $site — $reason")
    }

    // bezpieczne wywołanie app.get z czytelnym logowaniem
    private suspend fun safeGet(url: String, referer: String? = null, headers: Map<String, String> = emptyMap()): org.jsoup.nodes.Document? {
        return try {
            app.get(url, referer = referer, headers = headers + (if (cookie.isNotBlank()) mapOf("Cookie" to cookie) else emptyMap()), interceptor = interceptor).document
        } catch (e: UnknownHostException) {
            Log.w("AiRouter", "NXDOMAIN: $url"); null
        } catch (e: SocketTimeoutException) {
            Log.w("AiRouter", "TIMEOUT: $url"); null
        } catch (e: SSLPeerUnverifiedException) {
            Log.w("AiRouter", "SSL: $url — ${e.message}"); null
        } catch (e: IOException) {
            if (e.message != "Canceled") Log.w("AiRouter", "IO: $url — ${e.message}")
            null
        } catch (e: Exception) {
            Log.w("AiRouter", "BŁĄD: $url — ${e.message}"); null
        }
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        if (query.startsWith("http")) {
            return listOf(newMovieSearchResponse(query.substringAfterLast("/").replace("-", " "), query, TvType.Movie) {})
        }
        val q = query.replace(" ", "+")
        val templates = listOf("?s=", "search?q=", "szukaj?q=", "api/search?q=")
        val out = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()
        for (site in sites) {
            if (site in deadSites) continue
            val host = hostOf(site)
            if (isSinkhole(host)) { logSkip(site, "sinkhole"); continue }
            val base = if (site.startsWith("http")) site else "https://$site/"
            var worked = false
            for (t in templates) {
                try {
                    val doc = app.get("$base$t$q", headers = if (cookie.isNotBlank()) mapOf("Cookie" to cookie) else emptyMap(), interceptor = interceptor).document
                    val hits = doc.select("article, div.post, div.item, a[href*=/movie/], a[href*=/film/], a[href*=/series/], a[href*=/serial/]")
                    if (hits.isNotEmpty()) {
                        hits.forEach { el ->
                            val a = el.selectFirst("a[href]") ?: return@forEach
                            val href = a.attr("href")
                            if (href.isBlank()) return@forEach
                            val abs = if (href.startsWith("http")) href else base.trimEnd('/') + href
                            if (!seen.add(abs)) return@forEach
                            val title = a.text().trim().ifBlank { href.substringAfterLast("/").replace("-", " ") }
                            val type = if (abs.contains("/series/", true) || abs.contains("/serial/", true)) TvType.TvSeries else TvType.Movie
                            val poster = a.selectFirst("img")?.attr("src")?.let { if (it.startsWith("http")) it else base.trimEnd('/') + it }
                            out.add(newMovieSearchResponse(title, abs, type) { this.posterUrl = poster })
                        }
                        worked = true
                        break
                    }
                } catch (e: UnknownHostException) { logSkip(site, "NXDOMAIN"); break }
                catch (e: SocketTimeoutException) { Log.w("AiRouter", "TIMEOUT: $site"); break }
                catch (e: SSLPeerUnverifiedException) { logSkip(site, "SSL ${e.message}"); break }
                catch (e: IOException) { if (e.message != "Canceled") Log.w("AiRouter", "IO: $site — ${e.message}"); break }
                catch (e: Exception) { Log.w("AiRouter", "BŁĄD: $site — ${e.message}"); break }
            }
            if (!worked && site !in deadSites) Log.d("AiRouter", "brak wyników: $site")
        }
        return out.distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = safeGet(url) ?: return null
        val title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { null } ?: doc.title().substringBefore("|").trim()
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
                this.plot = plot
            }
        } else {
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
        var added = false
        if (data.contains("maxvod.", true) || mainUrl.contains("maxvod.", true)) {
            try { added = resolveMaxVod(data, subtitleCallback, callback) } catch (e: Exception) { Log.w("AiRouter", "maxvod: ${e.message}") }
        }
        if (added) return true
        val doc = safeGet(data) ?: return false
        doc.select("video source[src]").forEach { s ->
            val file = s.attr("src").let { if (it.startsWith("http")) it else mainUrl.trimEnd('/') + it }
            val label = s.attr("label").ifBlank { null }
            if (file.contains(".m3u8", true)) {
                M3u8Helper.generateM3u8(name, file, data).forEach(callback)
            } else {
                callback.invoke(newExtractorLink(name, name, file, ExtractorLinkType.VIDEO) {
                    this.referer = data
                    this.quality = getQualityFromName(label)
                })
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
        return added
    }

    private suspend fun resolveMaxVod(
        movieUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var found = false
        val movieDoc = safeGet(movieUrl) ?: return false
        val iframe = movieDoc.selectFirst("iframe[src]")?.attr("src") ?: run {
            Log.w("AiRouter", "maxvod: brak iframe w $movieUrl"); return false
        }
        val playerUrl = if (iframe.startsWith("http")) iframe else mainUrl.trimEnd('/') + iframe
        val playerHtml = try { app.get(playerUrl, referer = movieUrl, headers = if (cookie.isNotBlank()) mapOf("Cookie" to cookie) else emptyMap(), interceptor = interceptor).text }
        catch (e: Exception) { Log.w("AiRouter", "maxvod player: ${e.message}"); return false }
        val sourcesMatch = Regex("SOURCES\\s*=\\s*(\\[[^\\]]+\\])").find(playerHtml) ?: run {
            Log.w("AiRouter", "maxvod: brak SOURCES w $playerUrl"); return false
        }
        val sources = org.json.JSONArray(sourcesMatch.groupValues[1])
        val uuids = LinkedHashSet<String>()
        for (i in 0 until sources.length()) {
            val u = sources.getJSONObject(i).optString("uuid")
            if (u.isNotBlank()) uuids.add(u)
        }
        Log.d("AiRouter", "maxvod: uuids=$uuids")
        uuids.forEach { uuid ->
            try {
                val apiResp = app.get(
                    mainUrl.trimEnd('/') + "/api/player/url/$uuid",
                    referer = playerUrl, headers = mapOf("Accept" to "application/json", "X-Requested-With" to "XMLHttpRequest") + (if (cookie.isNotBlank()) mapOf("Cookie" to cookie) else emptyMap()),
                    interceptor = interceptor
                ).text
                val playPath = org.json.JSONObject(apiResp).optString("url")
                if (playPath.isNotBlank()) {
                    val playUrl = if (playPath.startsWith("http")) playPath else mainUrl.trimEnd('/') + playPath
                    val playHtml = app.get(playUrl, referer = playerUrl, headers = if (cookie.isNotBlank()) mapOf("Cookie" to cookie) else emptyMap(), interceptor = interceptor).text
                    Regex("url=['\"]([^'\"]+)['\"]", RegexOption.IGNORE_CASE).find(playHtml)?.let { mr ->
                        val stream = mr.groupValues[1]
                        if (stream.startsWith("http") && (stream.contains(".mp4") || stream.contains(".m3u8") || stream.contains(":4545") || stream.contains("5.187"))) {
                            callback.invoke(newExtractorLink(name, name, stream, ExtractorLinkType.VIDEO) {
                                this.referer = mainUrl
                            })
                            found = true
                            Log.d("AiRouter", "maxvod: STREAM=$stream")
                        }
                    }
                }
            } catch (e: Exception) { Log.w("AiRouter", "maxvod uuid $uuid: ${e.message}") }
        }
        return found
    }
}
