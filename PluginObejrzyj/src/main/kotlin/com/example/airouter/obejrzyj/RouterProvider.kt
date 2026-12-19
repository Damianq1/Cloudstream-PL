package com.example.airouter.obejrzyj

import android.content.Context
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document

class RouterProvider(private val appContext: Context? = null) : MainAPI() {
    override var mainUrl = "https://obejrzyj.to"
    private val startUrl = "https://obejrzyj.to/"
    override var name = "obejrzyj.to"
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
                    SourceErrorLog.record("http_${res.code}", "url=$current authRequired=False")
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
        val doc = fetchGuarded(url, allowExternalPlayer = true)
        val rawTitle = doc?.selectFirst("meta[property=og:title]")?.attr("content")
            ?.ifBlank { doc.selectFirst("h1, .entry-title, .title")?.text() }
            ?.ifBlank { doc.title() }
            ?.ifBlank { name } ?: name
        val cleanTitle = rawTitle.replace("Logowanie", "", ignoreCase = true).trim(' ', '-', '|', '–').ifBlank { name }
        val poster = listOf(
            doc?.selectFirst("meta[property=og:image]")?.attr("content"),
            doc?.selectFirst(".poster img, .thumb img, .cover img, img[data-src]")?.let {
                it.attr("data-src").ifBlank { it.attr("src") }
            }
        ).firstOrNull { !it.isNullOrBlank() && !RedirectGuard.isAdOrTracker(it) }
        val plot = listOf(
            doc?.selectFirst("meta[name=description]")?.attr("content"),
            doc?.selectFirst("meta[property=og:description]")?.attr("content"),
            doc?.selectFirst(".description, .desc, .plot, .entry-content p, article p")?.text()
        ).firstOrNull { !it.isNullOrBlank() }?.trim()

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
                        if (isBlockedServiceUrl(data)) {
            SourceErrorLog.record("blocked_data_url", "data=$data")
            return false
        }
        val doc = fetchGuarded(data, allowExternalPlayer = true) ?: return false
        var linksAdded = 0
        val wrappedCallback: (ExtractorLink) -> Unit = { link ->
            linksAdded++
            callback(link)
        }
        val embeds = LinkedHashSet<String>()
        val embedHints = listOf(
            "embed", "player", "video", "stream", "filemoon", "voe", "dood", "streamtape",
            "upstream", "luluvdo", "vidmoly", "vk.com", "ok.ru", "cda.pl", "sibnet", "uqload", "vudeo"
        )
        val junkExt = listOf(".css", ".js", ".png", ".jpg", ".jpeg", ".webp", ".svg", ".ico", ".woff", ".woff2", ".json", ".xml")

        fun normalizeEmbed(rawIn: String): String? {
            val raw = rawIn.trim()
            if (raw.isBlank()) return null
            val url = when {
                raw.startsWith("//") -> "https:$raw"
                raw.startsWith("http://", true) || raw.startsWith("https://", true) -> raw
                else -> return null
            }
            if (RedirectGuard.isAdOrTracker(url) || isBlockedServiceUrl(url)) return null
            val lower = url.lowercase()
            if (junkExt.any { lower.substringBefore("?").endsWith(it) }) return null
            val hostPart = url.substringAfter("://").substringBefore("/").lowercase()
            if (hostPart.contains("obejrzyj.to")) return null
            return url
        }

        doc.select("iframe[src], iframe[data-src], iframe[data-url], [data-embed], [data-link]").forEach { el ->
            listOf("src", "data-src", "data-url", "data-embed", "data-link").forEach { attr ->
                normalizeEmbed(el.attr(attr))?.let { embeds.add(it) }
            }
        }
        doc.select("a[href]").forEach { el ->
            val candidate = normalizeEmbed(el.attr("href")) ?: return@forEach
            val lower = candidate.lowercase()
            if (embedHints.any { lower.contains(it) }) embeds.add(candidate)
        }

        for (embed in embeds.take(20)) {
            try {
                loadExtractor(embed, data, subtitleCallback, wrappedCallback)
            } catch (e: Exception) {
                SourceErrorLog.record("extractor_err", "embed=$embed err=${e.message}")
            }
        }
        if (linksAdded == 0) SourceErrorLog.record("no_links", "data=$data embeds=${embeds.size}")
        return linksAdded > 0
    }
}
