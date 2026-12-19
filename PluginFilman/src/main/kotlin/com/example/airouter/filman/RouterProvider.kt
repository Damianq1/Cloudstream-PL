package com.example.airouter.filman

import org.json.JSONObject

import android.content.Context
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document

class RouterProvider(private val appContext: Context? = null) : MainAPI() {
    
    override var mainUrl = "https://filman.cc"
    private val startUrl = "https://filman.cc/filmy/"
    override var name = "filman.cc"
    override val hasMainPage = true
    override var lang = "pl"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val sessionStore by lazy { appContext?.let { SourceSessionStore(it) } }

    private fun headers(): Map<String, String> {
        val h = mutableMapOf(
            "User-Agent" to (sessionStore?.getUserAgent()
                ?: "Mozilla/5.0 (Android 17; Mobile; rv:161.0) Gecko/161.0 Firefox/161.0"),
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "pl-PL,pl;q=0.9,en-US;q=0.8,en;q=0.7",
            "Referer" to mainUrl
        )
        val cookies = sessionStore?.getCookies().orEmpty()
        if (cookies.isNotBlank()) h["Cookie"] = cookies
        return h
    }

    private fun isNavContainer(el: org.jsoup.nodes.Element): Boolean =
        el.parents().any { p ->
            val cls = p.className().lowercase()
            val tag = p.tagName().lowercase()
            tag in listOf("nav", "header", "footer") ||
                listOf("nav", "menu", "dropdown", "select", "breadcrumb", "footer", "sidebar").any { cls.contains(it) }
        }

    private fun extractMediaAnchors(doc: org.jsoup.nodes.Document, pageUrl: String): List<org.jsoup.nodes.Element> {
        val baseNorm = pageUrl.trimEnd('/').lowercase()
        val mainNorm = mainUrl.trimEnd('/').lowercase()
        val anchors = doc.select("a[href]").filter { el ->
            if (isNavContainer(el)) return@filter false
            val href = el.absUrl("href").trim()
            if (href.isBlank()) return@filter false
            val norm = href.substringBefore("#").trimEnd('/').lowercase()
            if (norm == baseNorm || norm == mainNorm || norm.endsWith("/online")) return@filter false
            if (isBlockedServiceUrl(href) || !RedirectGuard.isAllowedHop(href)) return@filter false
            val label = el.text().ifBlank { el.attr("title") }.ifBlank { el.selectFirst("img")?.attr("alt").orEmpty() }.trim()
            if (isNavOrLegalLabel(label)) return@filter false
            true
        }
        val withPoster = anchors.filter { it.selectFirst("img") != null }
        return if (withPoster.isNotEmpty()) withPoster else anchors
    }

    private fun isNavOrLegalLabel(title: String): Boolean {
        val low = title.trim().lowercase()
        if (low.length < 2) return true
        return listOf("home", "filmy", "seriale", "dladzieci", "dla dzieci", "listynew", "rekomendacje", "zgłoś naruszenie", "polityka prywatności", "prawa autorskie", "regulamin", "kontakt", "centrum pomocy", "logowanie", "rejestracja").any { low == it || low.startsWith("$it ") }
    }

    private fun isBlockedServiceUrl(url: String): Boolean =
        listOf("/rejestracja", "/logowanie", "/wylogowanie", "/profil", "/materialy", "/premium", "/regulamin", "/kontakt", "/centrum-pomocy", "/faq", "/dmca", "/rss", "/sitemap", "/polityka-prywatnosci", "/cookies").any { url.contains(it, true) }

    private suspend fun fetchGuarded(url: String, allowExternalPlayer: Boolean = false): Document? {
        var current = url
        repeat(6) { hop ->
            if (!RedirectGuard.isAllowedHop(current, allowExternalPlayer = hop > 0 && allowExternalPlayer)) {
                SourceErrorLog.record("redirect_block", "hop=$hop blocked url=$current")
                return null
            }
            try {
                val res = app.get(current, headers = headers(), allowRedirects = false)
                val loc = res.headers["Location"] ?: res.headers["location"]
                if (res.code in 300..399 && !loc.isNullOrBlank()) {
                    val next = if (loc.startsWith("http")) loc else mainUrl.trimEnd('/') + "/" + loc.trimStart('/')
                    if (RedirectGuard.isAdOrTracker(next)) {
                        SourceErrorLog.record("ad_redirect", "$current -> $next")
                        return null
                    }
                    current = next
                    return@repeat
                }
                if (res.code !in 200..299) {
                    SourceErrorLog.record("http_${res.code}", "url=$current authRequired=True")
                    return null
                }
                return res.document
            } catch (e: Exception) {
                SourceErrorLog.record("fetch_err", "url=$current err=${e.message}")
                return null
            }
        }
        SourceErrorLog.record("redirect_loop", "url=$url")
        return null
    }

    private fun looksLikeMediaUrl(url: String): Boolean =
        listOf("/film", "/filmy", "/serial", "/seriale", "/odcinek", "/movie", "/series", "/watch", "/video", "/embed").any { url.contains(it, true) }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val target = if (page <= 1) startUrl else "$startUrl?page=$page"
        val doc = fetchGuarded(target) ?: return newHomePageResponse(name, emptyList())
        val candidateAnchors = extractMediaAnchors(doc, mainUrl)
        val items = candidateAnchors.mapNotNull { el ->
            val href = el.absUrl("href")
            if (listOf("/rejestracja", "/logowanie", "/wylogowanie", "/profil", "/materialy", "/premium", "/regulamin", "/kontakt", "/rss", "/sitemap").any { href.contains(it, true) }) return@mapNotNull null
            val label = el.text().ifBlank { el.attr("title") }.ifBlank { el.attr("alt") }.trim()
            if (href.isBlank() || isBlockedServiceUrl(href) || isNavOrLegalLabel(label) || !RedirectGuard.isAllowedHop(href)) return@mapNotNull null
            val title = el.attr("title").ifBlank { el.text() }.trim()
            if (title.length < 2) return@mapNotNull null
            val poster = el.selectFirst("img")?.let { img ->
                val raw = img.attr("data-src").ifBlank { img.attr("src") }
                if (raw.isBlank() || RedirectGuard.isAdOrTracker(raw)) null else img.absUrl("src").ifBlank { raw }
            }
            if (listOf("/online", "/filmy", "/seriale", "/dladzieci", "/logowanie", "/rejestracja").any { href.trimEnd('/').endsWith(it, true) || href.contains("$it/", true) }) return@mapNotNull null
            newMovieSearchResponse(title, href, TvType.Movie) { posterUrl = poster }
        }.distinctBy { it.url }.take(40)
        if (items.isEmpty()) SourceErrorLog.record("empty_home", "url=$target")
        return newHomePageResponse(HomePageList(name, items), hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        val doc = fetchGuarded("$mainUrl/?s=$encoded") ?: return emptyList()
        return doc.select("a[href]").mapNotNull { el ->
            val href = el.absUrl("href")
            if (listOf("/rejestracja", "/logowanie", "/wylogowanie", "/profil", "/materialy", "/premium", "/regulamin", "/kontakt", "/rss", "/sitemap").any { href.contains(it, true) }) return@mapNotNull null
            val label = el.text().ifBlank { el.attr("title") }.ifBlank { el.attr("alt") }.trim()
            if (href.isBlank() || isBlockedServiceUrl(href) || isNavOrLegalLabel(label) || !RedirectGuard.isAllowedHop(href)) return@mapNotNull null
            val title = el.attr("title").ifBlank { el.text() }.trim()
            if (title.length < 2) return@mapNotNull null
            newMovieSearchResponse(title, href, TvType.Movie)
        }.distinctBy { it.url }.take(30)
    }

    
    override suspend fun load(url: String): LoadResponse {
        val normUrl = url.trimEnd('/').lowercase()
        if (listOf("/online", "/filmy", "/seriale", "/dladzieci", "/logowanie", "/rejestracja").any { normUrl.endsWith(it) }) {
            SourceErrorLog.record("non_media_url", "url=$url")
            return newMovieLoadResponse(name, url, TvType.Movie, "") { this.plot = "Wybierz konkretny film lub serial." }
        }
        val doc = fetchGuarded(url, allowExternalPlayer = true)
        val rawTitle = doc?.selectFirst("meta[property=og:title]")?.attr("content")
            ?.ifBlank { doc.title() }
            ?.ifBlank { name } ?: name
        val cleanTitle = rawTitle.replace("Logowanie", "", ignoreCase = true).trim(' ', '-', '|', '–').ifBlank { name }
        val poster = doc?.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.isNotBlank() && !RedirectGuard.isAdOrTracker(it) }
        val plot = doc?.selectFirst("meta[name=description]")?.attr("content")

        val entries = doc?.select("a[href]")
            ?.mapNotNull { el ->
                val href = el.absUrl("href")
                if (href.trimEnd('/').equals(url.trimEnd('/'), true) || href.endsWith("/online", true)) return@mapNotNull null
                val text = el.text().ifBlank { el.attr("title") }.ifBlank { el.selectFirst("img")?.attr("alt").orEmpty() }.trim()
                if (href.isBlank() || isBlockedServiceUrl(href) || isNavOrLegalLabel(text)) return@mapNotNull null
                newEpisode(href) { this.name = text.ifBlank { "Pozycja" } }
            }
            ?.distinctBy { it.data }
            .orEmpty()

        val isLoginPage = doc?.selectFirst("input[type=password]") != null ||
            rawTitle.contains("logowanie", ignoreCase = true)

        if (entries.isNotEmpty() && (isLoginPage || url.endsWith("/online") || url.contains("/kategoria", true))) {
            return newTvSeriesLoadResponse(cleanTitle, url, TvType.TvSeries, entries) {
                posterUrl = poster
                this.plot = plot ?: "Wybierz pozycję z listy."
            }
        }

        return newMovieLoadResponse(cleanTitle, url, TvType.Movie, url) {
            posterUrl = poster
            this.plot = plot
        }
    }

    private fun extractTokenTargets(html: String, pageUrl: String): List<Pair<String, String>> {
        val out = linkedSetOf<Pair<String, String>>()
        val tokenRe = Regex("link/token\\?link_id=(\\d+)&(?:amp;)?rt=([a-zA-Z0-9_-]+)")
        tokenRe.findAll(html).forEach { m ->
            val id = m.groupValues[1].trim()
            val rt = m.groupValues[2].trim()
            if (id.isNotEmpty() && rt.isNotEmpty()) out.add(id to rt)
        }
        val rtRe = Regex("[\"']?rt[\"']?\\s*[:=]\\s*[\"']([a-zA-Z0-9_-]{6,})[\"']")
        val globalRt = rtRe.find(html)?.groupValues?.get(1).orEmpty()
        if (globalRt.isNotEmpty()) {
            val idRe = Regex("data-(?:link-id|id|link)=[\"'](\\d{4,})[\"']")
            idRe.findAll(html).forEach { m -> out.add(m.groupValues[1] to globalRt) }
        }
        if (out.isEmpty()) {
            SourceErrorLog.record("filman_tokens", "0 token pairs on $pageUrl")
        }
        return out.toList()
    }

    private fun extractEmbedFromTokenJson(body: String): String? {
        val trimmed = body.trim()
        if (trimmed.startsWith("http")) return trimmed.substringBefore('"').trim()
        return try {
            val obj = JSONObject(trimmed)
            listOf("url", "link", "embed", "src", "redirect")
                .firstNotNullOfOrNull<String, String> { k -> obj.optString(k, "").takeIf { it.startsWith("http") } }
        } catch (_: Exception) {
            Regex("https?://[^\\s\"']+").find(trimmed)?.value
        }
    }

    private suspend fun unwrapTmpEmbed(embedUrl: String, referer: String, headers: Map<String, String>): List<String> {
        val targets = linkedSetOf<String>()
        if (!embedUrl.contains("tmp-url.pro", true)) {
            targets.add(embedUrl)
            return targets.toList()
        }
        try {
            val resp = app.get(embedUrl, headers = headers + ("Referer" to referer))
            val finalUrl = resp.url
            if (finalUrl.isNotBlank() && !finalUrl.contains("tmp-url.pro", true)) {
                targets.add(finalUrl)
            }
            val html = resp.text
            val hostPattern = "https?://(?:www\\.)?(?:voe\\.sx|vidmoly\\.[a-z]+|luluvdo\\.com|bysezoxexe\\.com|filemoon\\.[a-z]+|streamtape\\.[a-z]+|dood[a-z0-9.-]*\\.[a-z]+|cda\\.pl/video/[a-zA-Z0-9]+)[^\\s\"']*"
            Regex(hostPattern).findAll(html).forEach { targets.add(it.value) }
            val iframeRe = Regex("<iframe[^>]+src=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
            iframeRe.findAll(html).forEach { m ->
                val u = m.groupValues[1]
                if (u.startsWith("http") && !u.contains("tmp-url.pro", true)) targets.add(u)
            }
        } catch (e: Exception) {
            SourceErrorLog.record("tmp_embed_err", "url=$embedUrl err=${e.message}")
        }
        if (targets.isEmpty()) targets.add(embedUrl)
        return targets.toList()
    }


    private suspend fun collectSubpagesForLinks(
        rootUrl: String,
        headers: Map<String, String>,
        maxPages: Int = 6
    ): List<Pair<String, String>> {
        val queue = ArrayDeque<Pair<String, Int>>()
        val visited = linkedSetOf<String>()
        val results = mutableListOf<Pair<String, String>>()

        queue.add(rootUrl to 0)
        while (queue.isNotEmpty() && results.size < maxPages) {
            val (currentUrl, depth) = queue.removeFirst()
            val norm = currentUrl.substringBefore("#").trimEnd('/')
            if (norm.isBlank() || !visited.add(norm)) continue
            if (isBlockedServiceUrl(currentUrl) || norm.endsWith("/404") || norm.endsWith("/online")) continue
            if (!RedirectGuard.isAllowedHop(currentUrl)) continue

            val doc = try {
                fetchGuarded(currentUrl, allowExternalPlayer = true)
            } catch (_: Exception) {
                null
            } ?: continue

            val html = doc.outerHtml()
            results.add(currentUrl to html)

            if (depth < 1) {
                doc.select("a[href]")
                    .mapNotNull { el ->
                        val href = el.absUrl("href").trim()
                        if (href.isBlank() || isBlockedServiceUrl(href) || !RedirectGuard.isAllowedHop(href)) return@mapNotNull null
                        if (!looksLikeMediaUrl(href) && !href.contains("embed", true) && !href.contains("player", true)) return@mapNotNull null
                        val hNorm = href.substringBefore("#").trimEnd('/')
                        if (hNorm in visited || hNorm.endsWith("/online")) return@mapNotNull null
                        href
                    }
                    .distinct()
                    .take(8)
                    .forEach { nextUrl -> queue.add(nextUrl to (depth + 1)) }
            }
        }
        return results
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (isBlockedServiceUrl(data) || data.endsWith("/404")) {
            SourceErrorLog.record("blocked_data_url", "data=$data")
            return false
        }

        val ctx = appContext ?: return false
        val store = SourceSessionStore(ctx)
        val headers = mutableMapOf(
            "User-Agent" to store.getUserAgent(),
            "Accept" to "application/json, text/javascript, */*; q=0.01",
            "Accept-Language" to "pl-PL,pl;q=0.9",
            "Referer" to data,
            "X-Requested-With" to "XMLHttpRequest"
        )
        val cookies = store.getCookies()
        if (cookies.isNotBlank()) headers["Cookie"] = cookies

        val doc = fetchGuarded(data, allowExternalPlayer = true)
        val html = doc?.outerHtml().orEmpty()
        val rawEmbeds = linkedSetOf<String>()

        doc?.select("iframe[src], [data-iframe], [data-src]")?.forEach { el ->
            val raw = el.attr("src").ifBlank { el.attr("data-iframe") }.ifBlank { el.attr("data-src") }
            val abs = if (raw.startsWith("http")) raw else el.absUrl("src")
            if (abs.startsWith("http") && !abs.contains("/404") && !RedirectGuard.isAdOrTracker(abs)) {
                rawEmbeds.add(abs)
            }
        }

        val pairs = extractTokenTargets(html, data)
        for ((linkId, rt) in pairs.take(12)) {
            if (data.isBlank() || listOf("/online", "/filmy", "/seriale", "/dladzieci").any { data.trimEnd('/').endsWith(it, true) }) {
                SourceErrorLog.record("stale_or_list_data", "data=$data")
                return false
            }
            val tokenUrl = "$mainUrl/link/token?link_id=$linkId&rt=$rt"
            try {
                val resp = app.get(tokenUrl, headers = headers).text
                val embedUrl = extractEmbedFromTokenJson(resp)
                if (!embedUrl.isNullOrBlank() && !embedUrl.contains("/404")) {
                    rawEmbeds.add(embedUrl)
                } else {
                    SourceErrorLog.record("filman_token_empty", "id=$linkId body=${resp.take(120)}")
                }
            } catch (e: Exception) {
                SourceErrorLog.record("filman_token_err", "id=$linkId err=${e.message}")
            }
        }

        var emitted = 0
        for (rawEmbed in rawEmbeds) {
            val resolvedTargets = unwrapTmpEmbed(rawEmbed, data, headers)
            for (target in resolvedTargets) {
                val before = emitted
                val ok = loadExtractor(target, data, subtitleCallback) { link ->
                    emitted++
                    callback(link)
                }
                if (!ok && emitted == before && target.contains("tmp-url.pro", true)) {
                    callback(
                        ExtractorLink(
                            source = name,
                            name = "$name (embed)",
                            url = target,
                            referer = "$mainUrl/",
                            quality = Qualities.Unknown.value,
                            type = ExtractorLinkType.VIDEO
                        )
                    )
                    emitted++
                }
            }
        }

        if (emitted == 0) {
            SourceErrorLog.record("no_links", "data=$data")
        }
        return emitted > 0
    }

    override val mainPage by lazy {
        mainPageOf(
            "$mainUrl/online/" to "Online",
            "$mainUrl/filmy/" to "Filmy",
            "$mainUrl/seriale/" to "Seriale",
            "$mainUrl/dladzieci/" to "Dla dzieci"
        )
    }
}
