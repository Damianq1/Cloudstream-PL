package com.example.airouter

import android.util.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.Response
import org.jsoup.Jsoup
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLPeerUnverifiedException

data class SiteConfig(
    val site: String,
    val user: String = "",
    val pass: String = "",
    val cookie: String = ""
) {
    val base: String get() = if (site.startsWith("http")) site.trimEnd('/') else "https://$site"
    val host: String get() = base.substringAfter("://").substringBefore("/").substringBefore(":")
}

class AiRouterProvider(
    private val configs: List<SiteConfig>,
    private val groupByCategory: Boolean = true,
    private val sortMode: String = "default"
) : MainAPI() {
    override var name = "AiRouter"
    override var lang = "pl"
    override var mainUrl = configs.firstOrNull()?.base?.plus("/") ?: "https://maxvod.tv/"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override val mainPage = mainPageOf("" to "Strony główne")

    private val cfKiller by lazy { CloudflareKiller() }
    private val interceptor by lazy { CfInterceptor(cfKiller) }
    private val deadSites = ConcurrentHashMap.newKeySet<String>()
    private val httpSemaphore = Semaphore(6)

    private val junkTitles = setOf(
        "ogladaj teraz", "ogladaj", "zobacz", "zobacz wiecej", "wiecej", "play", "watch", "watch now",
        "filmy", "seriale", "film", "serial", "4k", "hd", "fhd", "cam", "sd", "dvd",
        "lektor", "napisy", "dubbing", "pl", "wszystkie", "kategorie", "gatunki",
        "logowanie", "zaloguj", "rejestracja", "nowosci", "popularne", "polecane", "top"
    )

    class CfInterceptor(private val killer: CloudflareKiller) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val res = chain.proceed(req)
            val body = try { res.peekBody(512 * 1024).string() } catch (_: Exception) { "" }
            val title = if (body.isNotBlank()) Jsoup.parse(body).select("title").text() else ""
            if (title == "Just a moment...") return killer.intercept(chain)
            return res
        }
    }

    private fun configFor(host: String): SiteConfig? {
        val h = host.substringBefore(":").lowercase()
        return configs.firstOrNull { it.host.equals(h, true) }
            ?: configs.firstOrNull { h.endsWith(".${it.host.lowercase()}") }
    }

    private fun cookieFor(host: String): String = configFor(host)?.cookie ?: ""

    private fun normalizeText(input: String): String {
        val nfd = Normalizer.normalize(input.lowercase(), Normalizer.Form.NFD)
        return nfd.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace("ł", "l")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun isJunkTitle(title: String): Boolean {
        val rawLower = title.trim().lowercase()
        if (rawLower.length < 2) return true
        val cleaned = rawLower.replace(Regex("""[^\p{L}\p{N}\s.]+"""), " ").replace(Regex("""\s+"""), " ").trim()
        if (cleaned.length < 2) return true
        val junkPhrases = listOf(
            "zgłoś naruszenie", "zglos naruszenie", "naruszenie", "prawa autorskie",
            "regulamin", "polityka prywatności", "polityka prywatnosci", "dmca",
            "kontakt", "ciasteczka", "cookies", "poszukiwane", "nowości", "nowosci", "przypomnij hasło", "przypomnij haslo", "abuse", "prywatnosc", "prywatnosci", "dodaj linki", "dodaj film", "dodaj serial", "dodaj odcinek", "zostań premium", "zostan premium", "odblokuj cloudflare", "odśwież ciasteczka", "odswiez ciasteczka", "brak dostępu", "brak dostepu", "kasyno", "casino", "escort", "bukmacher", "1xbet", "bet365", "stake.com", "bwin", "ladbrokes", "odpisz", "wyciągnąć z domu", "wyciagnac z domu", "is typing"
        )
        if (junkPhrases.any { rawLower.contains(it) || cleaned.contains(it) }) return true
        val junkExact = setOf(
            "dladzieci", "dla dzieci", "listynew", "listy new", "rekomendacje", "rekomendacj",
            "premium", "regulamin", "kontakt", "logowanie", "zaloguj", "rejestracja",
            "szukaj", "wyszukiwarka", "strona glowna", "strona główna", "polityka",
            "cookies", "ciasteczka", "dmca", "faq", "pomoc", "kategorie", "gatunki",
            "filmy", "seriale", "serial", "film", "nowosci", "nowości", "top", "polecane",
            "filman.cc", "filman"
        )
        if (rawLower in junkExact || cleaned in junkExact) return true
        val junkPrefixes = listOf("rekomendacj", "listynew", "premiu", "dla dzieci", "dladzieci")
        if (junkPrefixes.any { cleaned.startsWith(it) }) return true
        return false
    }

    private fun extractHost(url: String): String =
        url.substringAfter("://").substringBefore("/").substringBefore(":").lowercase().removePrefix("www.")

    private fun isBlockedRedirectUrl(url: String): Boolean {
        val lower = url.trim().lowercase()
        if (lower.isBlank() || lower.startsWith("javascript:") || lower.startsWith("mailto:") || lower.startsWith("tel:")) {
            return true
        }
        val host = extractHost(lower)
        val blockedHosts = setOf(
            "doubleclick.net", "googlesyndication.com", "googletagmanager.com", "google-analytics.com",
            "adservice.google.com", "facebook.com", "m.facebook.com", "l.facebook.com",
            "twitter.com", "x.com", "instagram.com", "tiktok.com", "t.me", "telegram.me",
            "bit.ly", "tinyurl.com", "adf.ly", "ouo.io", "linkvertise.com", "shrinke.me", "cuty.io"
        )
        if (host in blockedHosts || blockedHosts.any { host.endsWith(".$it") }) return true
        val blockedPatterns = listOf(
            "sharer.php", "intent/tweet", "popunder", "clickadu", "propellerads", "exoclick", "juicyads", "mgid"
        )
        return blockedPatterns.any { lower.contains(it) }
    }

    private fun isJunkUrl(url: String): Boolean {
        if (isBlockedRedirectUrl(url)) return true
        val lower = url.lowercase().substringBefore("#")
        val path = lower.substringAfter("://").substringAfter("/", "").trimEnd('/')
        if (path.isBlank()) return true
        val badSegments = listOf(
            "category/", "kategoria/", "kategorie/", "genre/", "gatunek/", "tag/",
            "/cat/", "sort:", "quality:", "request-film", "login", "register",
            "regulamin", "kontakt", "polityka", "page/", "strona/", "rok/", "year/",
            "quality=", "sort=", "feed/", "comments/", "dodaj-wideo", "index/",
            "movie/add", "wp-content/", "wp-json/", "cdn-cgi/",
            "filmy-top-20", "all-categories", "/chat", "/dir/", "/ranking/",
            "/abuse", "/faq", "/lost-password", "dodaj-linki",
            "prawa-autorskie", "zglos-naruszenie", "poszukiwane", "{{", "}}"
        )
        val extraBad = listOf(
            "dla-dzieci", "dla-dzieci-pl", "dladzieci", "listy", "poszukiwane", "news",
            "rekomendacj", "nowosci", "nowości", "top-filmy", "top-seriale", "ranking",
            "kontakt", "regulamin", "cookies", "prawa-autorskie", "zglos-naruszenie", "online"
        )
        if (badSegments.any { path.contains(it) } || extraBad.any { path == it || path.startsWith("$it/") }) return true
        val exactBad = setOf("movies", "movie", "filmy", "film", "series", "seriale", "serial", "4k", "hd")
        if (path in exactBad) return true
        return false
    }

    private fun matchesQuery(title: String, url: String, queryTokens: List<String>): Boolean {
        if (queryTokens.isEmpty()) return true
        val haystack = normalizeText("$title ${url.substringAfterLast("/")}")
        return queryTokens.all { token -> haystack.contains(token) }
    }

    private suspend fun isSinkhole(host: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val ip = InetAddress.getByName(host).hostAddress ?: ""
            ip.startsWith("192.0.2.") ||
                ip.startsWith("198.51.100.") ||
                ip.startsWith("203.0.113.") ||
                ip == "0.0.0.0" ||
                ip == "127.0.0.1"
        } catch (_: Exception) {
            false
        }
    }

    private val checkedSites = ConcurrentHashMap.newKeySet<String>()

    private suspend fun isSiteDead(cfg: SiteConfig): Boolean { return false
        val h = cfg.host
        if (h.isBlank() || h in deadSites) return true
        if (isSinkhole(h)) {
            deadSites.add(h)
            Log.w("AiRouter", "SINKHOLE $h")
            return true
        }
        if (checkedSites.add(h)) {
            val probe = getDoc(cfg.base + "/", timeoutMs = 6_000L)
            val bodyLen = probe?.body()?.text()?.trim()?.length ?: 0
            if (probe == null || bodyLen < 40) {
                deadSites.add(h)
                Log.w("AiRouter", "SELF-CHECK DEAD $h (len=$bodyLen)")
                return true
            }
        }
        return false
    }

    private fun absUrl(base: String, href: String): String {
        val b = base.trimEnd('/')
        val h = href.trim()
        return when {
            h.startsWith("http://") || h.startsWith("https://") -> h
            h.startsWith("//") -> "https:$h"
            h.startsWith("/") -> "$b$h"
            else -> "$b/$h"
        }
    }

    private suspend fun getDoc(
        url: String,
        referer: String? = null,
        timeoutMs: Long = 15_000L,
        useCfInterceptor: Boolean = false
    ): org.jsoup.nodes.Document? = withTimeoutOrNull(timeoutMs) {
        httpSemaphore.withPermit {
            try {
                val host = url.substringAfter("://").substringBefore("/").substringBefore(":")
                val cookie = cookieFor(host)
                val browserUa = if (cookie.contains("cf_clearance=", ignoreCase = true) || host.contains("filman", ignoreCase = true)) {
                    "Mozilla/5.0 (Android 17; Mobile; rv:161.0) Gecko/161.0 Firefox/161.0"
                } else {
                    "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
                }
                val headers = buildMap {
                    put("User-Agent", browserUa)
                    put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    put("Accept-Language", "pl-PL")
                    val effectiveReferer = referer?.takeIf { it.isNotBlank() }
                        ?: if (host.contains("filman", ignoreCase = true)) "https://$host/logowanie" else "https://$host/"
                    put("Referer", effectiveReferer)
                    if (cookie.isNotBlank()) put("Cookie", cookie)
                }
                val uaList = listOf(
                    "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"
                )
                for (ua in uaList) {
                    val tryHeaders = headers.toMutableMap().apply { put("User-Agent", ua) }
                    val res = app.get(url, referer = referer, headers = tryHeaders, interceptor = if (useCfInterceptor) interceptor else null)
                    if (isBlockedRedirectUrl(res.url)) {
                        Log.w("AiRouter", "getDoc blocked redirect ($url -> ${res.url})"); AiRouterLog.w("getDoc", "blocked redirect $url -> ${res.url}")
                        continue
                    }
                    val doc = res.document
                    val htmlLow = doc?.html()?.lowercase().orEmpty()
                    if (res.code !in 200..299) { Log.w("AiRouter", "getDoc HTTP ${res.code} ($url)"); continue }
                    val isCf = htmlLow.contains("cdn-cgi") || htmlLow.contains("just a moment") || htmlLow.contains("challenge-platform")
                    if (doc != null && !isCf && htmlLow.length > 200) {
                        return@withPermit doc
                    }
                }
                null
            } catch (e: Exception) {
                when (e) {
                    is UnknownHostException, is SocketTimeoutException, is IOException, is SSLPeerUnverifiedException -> {
                        Log.w("AiRouter", "getDoc net err ($url): ${e.message}")
                        AiRouterLog.e("getDoc", "net err $url: ${e.message}")
                    }
                    else -> {
                        Log.w("AiRouter", "getDoc err ($url): ${e.message}")
                        AiRouterLog.e("getDoc", "err $url: ${e.message}")
                    }
                }
                null
            }
        }
    }

        private data class BootstrapEntry(
        val section: String,
        val title: String,
        val url: String,
        val poster: String?
    )

                        private fun normalizeCleanUrl(rawUrl: String, baseUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank() || trimmed.startsWith("javascript:", true) || trimmed.startsWith("mailto:", true) || trimmed.startsWith("#")) {
            return null
        }
        val resolved = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("/") -> "${baseUrl.trimEnd('/')}$trimmed"
            else -> "${baseUrl.trimEnd('/')}/$trimmed"
        }
        // Naprawia podwójne slashe w ścieżce (po "://")
        val schemeIdx = resolved.indexOf("://")
        if (schemeIdx >= 0) {
            val prefix = resolved.substring(0, schemeIdx + 3)
            val rest = resolved.substring(schemeIdx + 3)
            val firstSlash = rest.indexOf('/')
            if (firstSlash >= 0) {
                val hostPart = rest.substring(0, firstSlash)
                val pathPart = rest.substring(firstSlash).replace(Regex("""/{2,}"""), "/")
                return "$prefix$hostPart$pathPart"
            }
        }
        return resolved
    }

        private fun isForbidden403Hint(htmlLower: String): Boolean {
        val tokens = listOf(
            "403 forbidden", "error 403", "access denied", "odmowa dostępu",
            "odmowa dostepu", "cloudflare", "cf-browser-verification",
            "just a moment", "ddos-guard", "imunify360", "waf"
        )
        return tokens.any { htmlLower.contains(it) }
    }

    private fun isJunkMediaUrl(url: String): Boolean {
        val low = url.lowercase()
        val junkHostsOrTokens = listOf(
            "/aserver/", "vidoomy", "doubleclick", "googlesyndication", "adsystem",
            "clickadu", "propellerads", "exoclick", "juicyads", "mgid",
            "twitter.com", "x.com", "instagram.com", "tiktok.com", "facebook.com",
            "youtube.com", "youtu.be", "wp-json/oembed", "/wp-content/themes/"
        )
        return junkHostsOrTokens.any { low.contains(it) }
    }

    private fun cleanSeriesSeasonLabel(raw: String): String {
        val cleaned = cleanRawTitle(raw)
            .replace(Regex("""\s+\d+\s+odcink[a-zA-ZąćęłńóśźżĄĆĘŁŃÓŚŹŻ]*$""", RegexOption.IGNORE_CASE), "")
            .trim()
        return if (cleaned.length >= 2) cleaned else cleanRawTitle(raw)
    }

    private fun cleanCategoryLabel(raw: String): String {
        val cleaned = cleanRawTitle(raw)
            .replace(Regex("""\s+\d+$"""), "")
            .trim()
        return if (cleaned.length >= 2) cleaned else cleanRawTitle(raw)
    }

    private fun cleanRawTitle(raw: String): String {
        return raw
            .replace(Regex("""\[/?xf[^\]]*\]""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""<[^>]+>"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

                private suspend fun emitCleanPlayerLinks(
        html: String,
        pageUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Int {
        val players = extractCleanPlayerUrls(html, pageUrl)
        if (players.isEmpty()) return 0
        var emitted = 0
        for (pUrl in players) {
            if (isJunkMediaUrl(pUrl)) continue
            try {
                val beforeCount = emitted
                loadExtractor(pUrl, pageUrl, subtitleCallback) { link ->
                    if (!isJunkMediaUrl(link.url)) {
                        emitted++
                        callback(link)
                    }
                }
                if (emitted == beforeCount) {
                    callback(
                        newExtractorLink(
                            source = extractHost(pUrl),
                            name = "${extractHost(pUrl)} (embed)",
                            url = pUrl,
                            type = if (pUrl.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                        ) {
                            this.referer = pageUrl
                        }
                    )
                    emitted++
                }
            } catch (e: Exception) {
                AiRouterLog.d("player", "skip ${extractHost(pUrl)}: ${e.message}")
            }
        }
        return emitted
    }

    private fun extractCleanPlayerUrls(html: String, baseUrl: String): List<String> {
        val out = LinkedHashSet<String>()
        val iframeRegex = Regex("""<iframe[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        for (m in iframeRegex.findAll(html)) {
            val rawSrc = m.groupValues.getOrNull(1) ?: continue
            val norm = normalizeCleanUrl(rawSrc, baseUrl) ?: continue
            if (!isJunkMediaUrl(norm)) {
                out.add(norm)
            }
        }
        val embedRegex = Regex("""(?:https?:)?//[^\s"'<>]+/(?:embed|player|e)/[^\s"'<>]*""", RegexOption.IGNORE_CASE)
        for (m in embedRegex.findAll(html)) {
            val norm = normalizeCleanUrl(m.value, baseUrl) ?: continue
            if (!isJunkMediaUrl(norm)) {
                out.add(norm)
            }
        }
        return out.toList()
    }

    private fun bootstrapToSearchResponses(
        entries: List<BootstrapEntry>,
        cfg: SiteConfig
    ): List<SearchResponse> {
        if (entries.isEmpty()) return emptyList()
        val seen = HashSet<String>()
        val out = ArrayList<SearchResponse>(entries.size)
        for (e in entries) {
            val cleanTitle = cleanRawTitle(e.title)
            if (cleanTitle.length < 2 || isJunkTitle(cleanTitle)) continue
            val cleanUrl = normalizeCleanUrl(e.url, cfg.base) ?: continue
            if (isJunkMediaUrl(cleanUrl)) continue
            if (!seen.add(cleanUrl)) continue
            val resolvedPoster = e.poster?.let { normalizeCleanUrl(it, cfg.base) }
            val lowSec = e.section.lowercase()
            val isSeries = lowSec.contains("serial") || lowSec.contains("sezon") || lowSec.contains("tv")
            val item: SearchResponse = if (isSeries) {
                newTvSeriesSearchResponse(cleanTitle, cleanUrl, TvType.TvSeries, false) {
                    this.posterUrl = resolvedPoster
                    
                }
            } else {
                newMovieSearchResponse(cleanTitle, cleanUrl, TvType.Movie, false) {
                    this.posterUrl = resolvedPoster
                    
                }
            }
            out.add(item)
        }
        AiRouterLog.d("bootstrap", "${cfg.host}: mapped ${out.size} items from bootstrapData")
        return out
    }

    private fun bestTitleFromLink(rawTitle: String, url: String): String {
        val t = rawTitle.trim()
        val low = t.lowercase()
        val looksLikeDuration = Regex("""^\d{1,2}:\d{2}(?::\d{2})?$""").matches(t)
        val looksLikeCta = low in setOf(
            "oglądaj teraz", "ogladaj teraz", "oglądaj", "ogladaj",
            "zobacz", "zobacz więcej", "zobacz wiecej", "więcej", "wiecej",
            "play", "watch", "watch now", "odtwórz", "odtworz"
        )
        if (t.isBlank() || looksLikeDuration || looksLikeCta || isJunkTitle(t)) {
            val fromSlug = slugToTitle(url)
                .replace(Regex("""-\d{4}(?:-[a-z0-9-]+)?$"""), "")
                .trim()
            if (fromSlug.length >= 2 && !isJunkTitle(fromSlug)) {
                return fromSlug
            }
        }
        return t
    }

    private fun extractBootstrapEntries(html: String, baseUrl: String): List<BootstrapEntry> {
        val marker = "window.bootstrapData"
        val startIdx = html.indexOf(marker)
        if (startIdx < 0) return emptyList()
        val braceStart = html.indexOf('{', startIdx)
        if (braceStart < 0) return emptyList()

        var depth = 0
        var inString = false
        var escape = false
        var endIdx = -1
        for (i in braceStart until html.length) {
            val ch = html[i]
            if (escape) {
                escape = false
                continue
            }
            if (ch == '\\' && inString) {
                escape = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (ch == '{') depth++
                else if (ch == '}') {
                    depth--
                    if (depth == 0) {
                        endIdx = i
                        break
                    }
                }
            }
        }
        if (endIdx <= braceStart) return emptyList()
        val jsonStr = html.substring(braceStart, endIdx + 1)

        return try {
            val root = org.json.JSONObject(jsonStr)
            val loaders = root.optJSONObject("loaders")
            val channelPage = loaders?.optJSONObject("channelPage")
            val channel = channelPage?.optJSONObject("channel")
            val rows = channel?.optJSONObject("content")?.optJSONArray("data") ?: return emptyList()
            val cleanBase = baseUrl.trimEnd('/')
            val out = mutableListOf<BootstrapEntry>()

            for (r in 0 until rows.length()) {
                val row = rows.optJSONObject(r) ?: continue
                val secName = row.optString("name").ifBlank { row.optString("title") }.ifBlank { "Polecane" }
                val items = row.optJSONObject("content")?.optJSONArray("data") ?: continue
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    val title = item.optString("name").ifBlank { item.optString("title") }.trim()
                    if (title.isBlank() || isJunkTitle(title)) continue
                    val id = item.optInt("id", -1)
                    val slug = item.optString("slug").trim().trim('/')
                    val itemUrl = when {
                        id > 0 -> "$cleanBase/titles/$id"
                        slug.isNotBlank() -> "$cleanBase/$slug"
                        else -> continue
                    }
                    val poster = item.optString("poster").takeIf { it.isNotBlank() }
                        ?: item.optString("backdrop").takeIf { it.isNotBlank() }
                    out.add(BootstrapEntry(secName, title, itemUrl, poster))
                }
            }
            out
        } catch (e: Exception) {
            AiRouterLog.e("bootstrap", "parse err: ${e.message}")
            emptyList()
        }
    }

    private fun slugToTitle(url: String): String {
        val rawPart = url.substringAfterLast("/").substringBefore("?").substringBeforeLast(".html")
        if (rawPart.startsWith("epizod,", true)) {
            val parts = rawPart.split(",")
            val showSlug = parts.getOrNull(1)?.replace("-", " ")?.trim().orEmpty()
            val epCode = parts.getOrNull(2)?.uppercase()?.trim().orEmpty()
            val showTitle = showSlug.split(" ").filter { it.isNotBlank() }.joinToString(" ") { w ->
                w.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            }
            return listOfNotNull(showTitle.ifBlank { null }, epCode.ifBlank { null }).joinToString(" ")
        }
        return rawPart
            .replace("-", " ")
            .replace("_", " ")
            .trim()
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }

    private fun parseSearchElements(
        elements: org.jsoup.select.Elements,
        base: String,
        hostLabel: String,
        prefixHost: Boolean,
        queryTokens: List<String> = emptyList()
    ): List<SearchResponse> {
        val byUrl = LinkedHashMap<String, SearchResponse>()
        for (el in elements) {
            val a = if (el.tagName().equals("a", true)) el else el.selectFirst("a[href]")
            val href = a?.attr("href")?.trim().orEmpty()
            if (href.isBlank() || href.startsWith("#") || href.startsWith("javascript:", true)) continue
            val abs = absUrl(base, href)
            if (isJunkUrl(abs)) continue
            val baseHost = extractHost(base)
            val absHost = extractHost(abs)
            if (baseHost.isNotBlank() && absHost.isNotBlank() && absHost != baseHost && !absHost.endsWith(".$baseHost")) {
                continue
            }

            val card = el.closest("article, .movie-card, .card, .item, .post, .film, .video-item") ?: el
            val imgEl = el.selectFirst("img") ?: card.selectFirst("img")
            val rawPoster = imgEl?.attr("data-src")?.takeIf { it.isNotBlank() && !it.startsWith("data:") }
                ?: imgEl?.attr("data-lazy-src")?.takeIf { it.isNotBlank() && !it.startsWith("data:") }
                ?: imgEl?.attr("src")?.takeIf { it.isNotBlank() && !it.startsWith("data:") }
            val poster = rawPoster?.let { absUrl(base, it) }

            val candidates = listOf(
                card.selectFirst("h1, h2, h3, h4, .title, .name, .movie-title")?.text()?.trim().orEmpty(),
                a?.attr("title")?.trim().orEmpty(),
                imgEl?.attr("alt")?.trim().orEmpty(),
                a?.text()?.trim().orEmpty()
            )
            val firstGood = candidates.firstOrNull { !isJunkTitle(it) }.orEmpty()
            val rawTitle = if (hostLabel.contains("iitv", true) && (firstGood.isBlank() || firstGood.startsWith("odcinek", true) || firstGood.matches(Regex("""(?i)^s\d+e\d+.*""")))) {
                val slug = slugToTitle(abs)
                if (slug.isNotBlank() && !isJunkTitle(slug)) slug else firstGood.ifBlank { slug }
            } else {
                firstGood.ifBlank { slugToTitle(abs) }
            }
            if (isJunkTitle(rawTitle)) continue

            if (queryTokens.isNotEmpty() && !matchesQuery(rawTitle, abs, queryTokens)) continue

            val displayTitle = if (prefixHost) "[$hostLabel] $rawTitle" else rawTitle
            val type = if (abs.contains("/series/", true) || abs.contains("/serial/", true) || abs.contains("/odcinek", true)) {
                TvType.TvSeries
            } else {
                TvType.Movie
            }

            val existing = byUrl[abs]
            if (existing == null || (existing.posterUrl.isNullOrBlank() && !poster.isNullOrBlank())) {
                byUrl[abs] = newMovieSearchResponse(displayTitle, abs, type) {
                    this.posterUrl = poster
                    
                }
            }
        }
        return byUrl.values.toList()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        if (configs.isEmpty()) return newHomePageResponse(emptyList())
        configs.filter { it.cookie.isNotBlank() }.forEach { cfg ->
            deadSites.remove(cfg.host)
            checkedSites.remove(cfg.host)
        }
        configs.filter { it.cookie.isNotBlank() }.forEach { cfg ->
            deadSites.remove(cfg.host)
            checkedSites.remove(cfg.host)
        }
        val ordered = configs.sortedByDescending { it.cookie.isNotBlank() }

        val siteNotices = ConcurrentHashMap<String, String>()

        fun noticeItem(cfg: SiteConfig, label: String): SearchResponse =
            newMovieSearchResponse(label, cfg.base, TvType.Movie) {  }

        fun detectBlockReason(htmlLower: String, hasCookie: Boolean): String {
            val isCf = htmlLower.contains("cdn-cgi") ||
                htmlLower.contains("turnstile") ||
                htmlLower.contains("just a moment") ||
                htmlLower.contains("attention required") ||
                htmlLower.contains("cf-browser-verification") ||
                htmlLower.contains("challenge-platform")
            val hasExplicitLoginWall = htmlLower.contains("wymagane logowanie") ||
                htmlLower.contains("zaloguj się, aby") ||
                htmlLower.contains("zaloguj sie, aby") ||
                htmlLower.contains("konto premium")
            return when {
                isCf -> "Odblokuj Cloudflare (WebView w ustawieniach)"
                hasExplicitLoginWall && !hasCookie -> "Wymagane logowanie lub ciasteczka (WebView)"
                htmlLower.isBlank() || htmlLower.length < 400 ->
                    if (hasCookie) "Odśwież ciasteczka lub brak treści" else "Brak dostępu lub pusta odpowiedź"
                else -> "Brak dopasowanych pozycji (inny układ strony)"
            }
        }

        val perSite: List<Pair<SiteConfig, List<SearchResponse>>> = coroutineScope {
            ordered.map { cfg ->
                async {
                    if (isSiteDead(cfg)) {
                        return@async cfg to emptyList<SearchResponse>()
                    }
                    val doc = getDoc(cfg.base + "/", timeoutMs = 10_000L, useCfInterceptor = false)
                    if (doc == null) {
                        return@async cfg to emptyList<SearchResponse>()
                    }
                    var links = doc.select("a[href*=/movie/], a[href*=/film/], a[href*=/filmy/], a[href*=/vid/], a[href*=/series/], a[href*=/serial], a[href*=epizod,], a[href*=seriale-online-]")
                    var parsed = parseSearchElements(links, cfg.base, cfg.host, prefixHost = false)
                    if (parsed.isEmpty()) {
                        links = doc.select("article a[href], .post a[href], .item a[href], .movie-card a[href], .video-item a[href]")
                        parsed = parseSearchElements(links, cfg.base, cfg.host, prefixHost = false)
                    }
                    if (parsed.isEmpty()) {
                        links = doc.select("main a[href], #content a[href], .content a[href], a[href]")
                        parsed = parseSearchElements(links, cfg.base, cfg.host, prefixHost = false)
                    }
                    if (parsed.isEmpty() && doc.html().contains("window.bootstrapData")) {
                        val boot = extractBootstrapEntries(doc.html(), cfg.base)
                        val bootItems = bootstrapToSearchResponses(boot, cfg)
                        if (bootItems.isNotEmpty()) {
                            parsed = bootItems
                        }
                    }
                    parsed = parsed.map { item ->
                        val refined = bestTitleFromLink(cleanRawTitle(item.name), item.url)
                        if (refined.isNotBlank() && refined != item.name && !isJunkTitle(refined)) {
                            when (item) {
                                is MovieSearchResponse -> newMovieSearchResponse(refined, item.url, TvType.Movie, false) {
                                    posterUrl = item.posterUrl
                    
                                }
                                is TvSeriesSearchResponse -> newTvSeriesSearchResponse(refined, item.url, TvType.TvSeries, false) {
                                    posterUrl = item.posterUrl
                    
                                }
                                else -> item
                            }
                        } else {
                            item
                        }
                    }
                    val cleaned = parsed
                        .sortedByDescending { !it.posterUrl.isNullOrBlank() }
                        .take(24)
                    Log.w("AiRouter", "mainPage ${cfg.host}: raw=${links.size} parsed=${parsed.size} cleaned=${cleaned.size}"); AiRouterLog.d("mainPage", "${cfg.host}: raw=${links.size} parsed=${parsed.size} cleaned=${cleaned.size}")
                    if (cleaned.isNotEmpty()) {
                        cfg to cleaned
                    } else {
                        cfg to emptyList<SearchResponse>()
                    }
                }
            }.awaitAll().filterNotNull()
        }

        val grouped = LinkedHashMap<String, MutableList<SearchResponse>>()
        fun addGroup(cat: String, item: SearchResponse) {
            val bucket = grouped.getOrPut(cat) { mutableListOf() }
            if (bucket.size < 36 && bucket.none { it.url == item.url }) {
                bucket.add(item)
            }
        }

        for ((cfg, items) in perSite) {
            for (item in items) {
                val hay = "${item.url} ${item.name}".lowercase()
                when {
                    cfg.host.contains("bajecz", true) || hay.contains("bajk") || hay.contains("animac") || hay.contains("dla dzieci") ->
                        addGroup("Bajki i animacje", item)
                    hay.contains("serial") || hay.contains("epizod") || hay.contains("sezon") || hay.contains("odcinek") ->
                        addGroup("Seriale", item)
                    hay.contains("film") || hay.contains("movie") || hay.contains("/vid/") ->
                        addGroup("Filmy", item)
                    else ->
                        addGroup("Nowości", item)
                }
            }
        }

        fun applySort(items: List<SearchResponse>): List<SearchResponse> =
            if (sortMode == "name") items.sortedBy { it.name.lowercase() } else items

        val actionItems: List<SearchResponse> = perSite.flatMap { (cfg, items) ->
            val reason = siteNotices[cfg.host]
            if (reason != null) {
                listOf(noticeItem(cfg, "${cfg.host}: $reason"))
            } else {
                items.filter { it.url == cfg.base }
            }
        }.distinctBy { it.name }

        val lists: List<HomePageList> = if (groupByCategory && grouped.isNotEmpty()) {
            val baseLists = grouped.mapNotNull { (cat, items) ->
                val realItems = items.filter { it.url != mainUrl.trimEnd('/') && !it.name.contains(": Odblokuj Cloudflare", true) && !it.name.contains(": Odśwież ciasteczka", true) && !it.name.contains(": Brak dostępu", true) }
                val sorted = applySort(realItems)
                if (sorted.isNotEmpty()) HomePageList(cat, sorted) else null
            }
            if (actionItems.isNotEmpty()) {
                baseLists + HomePageList("Wymaga akcji / Cloudflare / Ciasteczka", actionItems)
            } else {
                baseLists
            }
        } else {
            perSite.map { (cfg, items) ->
                val safeItems = if (items.isNotEmpty()) {
                    applySort(items)
                } else {
                    listOf(noticeItem(cfg, cfg.host))
                }
                HomePageList(cfg.host, safeItems)
            }
        }

        return newHomePageResponse(lists)
    }

    
    private suspend fun searchSingleConfig(cfg: SiteConfig, query: String): List<SearchResponse> {
        if (isSiteDead(cfg)) return emptyList()
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        val queryTokensPre = normalizeText(query).split(" ").filter { it.length >= 2 }
        // sprawdz bootstrapData (obejrzyj.to, ekino.ws itd.) – filtruj po query
        try {
            val homeDoc = getDoc(cfg.base + "/", timeoutMs = 5_000L, useCfInterceptor = false)
            if (homeDoc != null && homeDoc.html().contains("window.bootstrapData")) {
                val boot = extractBootstrapEntries(homeDoc.html(), cfg.base)
                val bootItems = bootstrapToSearchResponses(boot, cfg)
                val filtered = bootItems.filter { matchesQuery(it.name, it.url, queryTokensPre) }
                if (filtered.isNotEmpty()) return filtered.take(8)
            }
        } catch (_: Exception) { }
        if (cfg.host.contains("virpe", true)) {
            try {
                val res = app.post(
                    "${cfg.base}/search.html",
                    data = mapOf("search" to query),
                    headers = if (cfg.cookie.isNotBlank()) mapOf("Cookie" to cfg.cookie) else emptyMap(),
                    interceptor = if (false) interceptor else null
                ).document
                val links = res.select("a[href]")
                val queryTokens = normalizeText(query).split(" ").filter { it.length >= 2 }
                val parsed = links.mapNotNull { el ->
                    val href = el.absUrl("href").ifBlank { return@mapNotNull null }
                    if (!href.startsWith("http")) return@mapNotNull null
                    val host = href.substringAfter("://").substringBefore("/").substringBefore(":")
                    if (!host.equals(cfg.host, true) && !host.endsWith(".${cfg.host}", true)) return@mapNotNull null
                    val title = el.attr("title").ifBlank { el.text() }.trim()
                    if (title.length < 2 || junkTitles.any { title.lowercase().contains(it) }) return@mapNotNull null
                    if (queryTokens.isNotEmpty() && !matchesQuery(title, href, queryTokens)) return@mapNotNull null
                    val poster = el.selectFirst("img")?.let { img -> img.absUrl("data-src").ifBlank { img.absUrl("src") } }?.takeIf { it.isNotBlank() }
                    newMovieSearchResponse("${cfg.host}: $title", href, TvType.Movie) { this.posterUrl = poster }
                }.distinctBy { it.url }.take(8)
                if (parsed.isNotEmpty()) return parsed
            } catch (_: Exception) { }
        }
        val candidates = listOf(
            "${cfg.base}/?s=$encoded",
            "${cfg.base}/"
        )
        for (url in candidates) {
            val doc = getDoc(url, timeoutMs = 8_000L, useCfInterceptor = false) ?: continue
            val links = doc.select("a[href]")
            val queryTokens = normalizeText(query).split(" ").filter { it.length >= 2 }
            val parsed = links.mapNotNull { el ->
                val href = el.absUrl("href").ifBlank { return@mapNotNull null }
                if (!href.startsWith("http")) return@mapNotNull null
                val host = href.substringAfter("://").substringBefore("/").substringBefore(":")
                if (!host.equals(cfg.host, true) && !host.endsWith(".${cfg.host}", true)) return@mapNotNull null
                if (href.contains("/tag/") || href.contains("/category/") || href.contains("/login") || href.contains("/register")) return@mapNotNull null
                val title = el.attr("title").ifBlank { el.text() }.trim()
                if (title.length < 2 || junkTitles.any { title.lowercase().contains(it) }) return@mapNotNull null
                if (queryTokens.isNotEmpty() && !matchesQuery(title, href, queryTokens)) return@mapNotNull null
                val poster = el.selectFirst("img")?.let { img ->
                    img.absUrl("data-src").ifBlank { img.absUrl("src") }
                }?.takeIf { it.isNotBlank() }
                newMovieSearchResponse("${cfg.host}: $title", href, TvType.Movie) {
                    this.posterUrl = poster
                    
                }
            }.distinctBy { it.url }.take(8)
            if (parsed.isNotEmpty()) return parsed
        }
        return emptyList()
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        val q = query.trim()
        if (q.startsWith("http://") || q.startsWith("https://")) {
            return listOf(newMovieSearchResponse(q, q, TvType.Movie) {  })
        }
        if (configs.isEmpty()) return emptyList()
        val matchedHostCfg = configs.firstOrNull { it.host.equals(q, true) || q.contains(it.host, true) }
        val targets = if (q.equals("all", true) || q == "*" || q.equals("test", true)) {
            configs
        } else if (matchedHostCfg != null) {
            listOf(matchedHostCfg) + configs.filter { it.host != matchedHostCfg.host }
        } else {
            // tylko strony z cookie (zalogowane) – reszta (Cloudflare challenge) i tak nie zadziala bez WebView
            configs
        }
        val results = kotlinx.coroutines.coroutineScope {
            targets.map { cfg ->
                async(kotlinx.coroutines.Dispatchers.IO) {
                    httpSemaphore.withPermit {
                        try {
                            searchSingleConfig(cfg, if (matchedHostCfg != null) "film" else q)
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                }
            }.awaitAll().flatten()
        }
        return results.distinctBy { it.url }.take(60)
    }
    override suspend fun load(url: String): LoadResponse? {
        // airouter-fallback-load
        val cfgForUrl = configFor(url.substringAfter("://").substringBefore("/").substringBefore(":"))
        val isDeadHost = cfgForUrl?.let { isSiteDead(it) } == true
        if (isDeadHost) {
            return newMovieLoadResponse(cfgForUrl?.host ?: url, url, TvType.Movie, url) {
                this.plot = "Host chwilowo niedostępny lub wymaga odświeżenia sesji."
                
            }
        }

        val doc = getDoc(url) ?: run {
            val host = url.substringAfter("://").substringBefore("/").substringBefore(":")
            val cfg = configFor(host)
            val fallbackTitle = slugToTitle(url).ifBlank { cfg?.host ?: host.ifBlank { url } }
            return newMovieLoadResponse(fallbackTitle, url, TvType.Movie, url) {
                this.plot = "Źródło chwilowo niedostępne lub wymaga odświeżenia sesji."
                
            }
        }
        val host = url.substringAfter("://").substringBefore("/").substringBefore(":")
        val cfg = configFor(host)
        val base = cfg?.base ?: mainUrl.trimEnd('/')
        val h1Text: String = doc.selectFirst("h1")?.text()?.trim().orEmpty()
        val rawHeadTitle: String = doc.selectFirst("title")?.text()?.trim().orEmpty()
        val cleanHeadTitle: String = rawHeadTitle.substringBefore("|").substringBefore("-").trim()
        val fallbackSlug: String = slugToTitle(url)
        val title: String = when {
            h1Text.isNotEmpty() -> h1Text
            cleanHeadTitle.isNotEmpty() -> cleanHeadTitle
            fallbackSlug.isNotEmpty() -> fallbackSlug
            else -> url
        }
        val poster = doc.selectFirst("img[src*=poster], img[src*=cover], img[src*=images], img[data-src]")?.let { img ->
            val raw = img.attr("data-src").ifBlank { img.attr("src") }
            if (raw.isNotBlank() && !raw.startsWith("data:")) absUrl(base, raw) else null
        }
        val badPlotMarkers = listOf("login/e-mail", "hasło", "zaloguj", "zarejestruj", "odzyskaj hasło", "nie pamiętasz hasła")
        val plot = doc.select(".description, .plot, [itemprop=description], meta[name=description], p")
            .mapNotNull { el ->
                val txt = (if (el.tagName().equals("meta", true)) el.attr("content") else el.text())
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                val low = txt.lowercase()
                if (txt.length < 15 || badPlotMarkers.any { low.contains(it) }) null else txt
            }
            .firstOrNull()
        val eps = doc.select("a[href*=odcinek], a[href*=episode], a[href*=sezon]").mapIndexedNotNull { i, el ->
            val u = el.attr("href").trim()
            val txt = el.text().trim()
            if (u.isBlank() || txt.contains("dodaj", true) || u.contains("dodaj", true) || u.contains("add", true) || txt.contains("nowe odcinki", true) || u.contains("nowe-odcinki", true)) null else {
                val abs = absUrl(base, u)
                newEpisode(abs) { this.name = txt.ifBlank { "Odcinek ${i + 1}" } }
            }
        }
        val year = Regex("\\b(19|20)\\d{2}\\b").find("$title $url")?.value?.toIntOrNull()
        return if (eps.isEmpty()) {
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                
            }
        } else {
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, eps) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val normalizedData = if (data.contains("?sezon=") || data.contains("&sezon=")) {
            data.substringBefore("?sezon=").substringBefore("&sezon=")
        } else {
            data
        }
        val resolvedData = if (normalizedData.contains("sharer.php", true) || normalizedData.contains("intent/tweet", true) || normalizedData.contains("t.me/share", true)) {
            val rawU = Regex("""[?&]u=([^&]+)""").find(data)?.groupValues?.get(1).orEmpty()
            val decoded = try { java.net.URLDecoder.decode(rawU, "UTF-8") } catch (_: Exception) { rawU }
            if (decoded.startsWith("http")) decoded else return false
        } else {
            data
        }
        val host = resolvedData.substringAfter("://").substringBefore("/").substringBefore(":")
        if (host.contains("facebook.com", true) || host.contains("twitter.com", true) || host.contains("x.com", true) || host.contains("instagram.com", true) || host.contains("tiktok.com", true)) {
            return false
        }
        val cfg = configFor(host)
        val base = cfg?.base ?: mainUrl.trimEnd('/')
        val targetPageUrl = if (resolvedData.startsWith("http")) resolvedData else absUrl(base, resolvedData)
        Log.w("AiRouter", "loadLinks start: $data (cookie=${cfg?.cookie?.isNotBlank() == true})")
        var added = false
        if (host.contains("maxvod", true)) {
            try {
                added = resolveMaxVod(data, base, cfg?.cookie ?: "", subtitleCallback, callback)
            } catch (e: Exception) {
                Log.w("AiRouter", "maxvod err: ${e.message}")
            }
            if (added) return true
        }
        if (host.contains("ekino", true)) {
            try {
                added = resolveEkino(data, base, subtitleCallback, callback)
            } catch (e: Exception) {
                Log.w("AiRouter", "ekino err: ${e.message}")
            }
            if (added) return true
        }
        val doc = getDoc(data) ?: return false
        val seenLinks = LinkedHashSet<String>()

        fun tryDecodeBase64Url(raw: String): String? {
            val v = raw.trim()
            if (v.startsWith("http://") || v.startsWith("https://") || v.startsWith("//")) return v
            return try {
                val decoded = String(android.util.Base64.decode(v, android.util.Base64.DEFAULT))
                    .replace("\\/", "/")
                val m = Regex("""https?://[^"'\s<>\\]+""").find(decoded)
                m?.value
            } catch (_: Exception) { null }
        }

        // 1) Bezpośrednie <video><source>
        doc.select("video source[src], video[src]").forEach { s ->
            val rawSrc = s.attr("src").trim()
            if (rawSrc.isBlank()) return@forEach
            val file = absUrl(base, rawSrc)
            if (!seenLinks.add(file)) return@forEach
            if (file.contains(".m3u8", true)) {
                M3u8Helper.generateM3u8("[$host]", file, data).forEach(callback)
            } else {
                callback.invoke(newExtractorLink(name, "[$host]", file, ExtractorLinkType.VIDEO) { this.referer = data })
            }
            added = true
        }

        // 2) Iframe oraz atrybuty data-iframe / data-src / data-url / data-embed (w tym Base64)
        val candidateEmbeds = LinkedHashSet<String>()
        doc.select("iframe[src], iframe[data-src]").forEach { ifr ->
            val raw = ifr.attr("src").ifBlank { ifr.attr("data-src") }.trim()
            if (raw.isNotBlank() && !raw.startsWith("about:")) candidateEmbeds.add(absUrl(base, raw))
        }
        val dataAttrs = listOf("data-iframe", "data-src", "data-url", "data-embed", "data-link", "data-player")
        for (attr in dataAttrs) {
            doc.select("[$attr]").forEach { el ->
                val raw = el.attr(attr).trim()
                if (raw.isBlank()) return@forEach
                val decoded = tryDecodeBase64Url(raw)
                if (!decoded.isNullOrBlank()) {
                    candidateEmbeds.add(absUrl(base, decoded))
                }
            }
        }

        // 3) Bezpośrednie linki .m3u8/.mp4 i znane hosty wideo w surowym HTML
        val html = doc.html().replace("\\/", "/")
        Regex("""https?://[^"'\s<>\\]+\.(?:m3u8|mp4)(?:\?[^"'\s<>\\]*)?""", RegexOption.IGNORE_CASE)
            .findAll(html)
            .forEach { m ->
                val media = m.value
                if (seenLinks.add(media)) {
                    if (media.contains(".m3u8", true)) {
                        M3u8Helper.generateM3u8("[$host]", media, data).forEach(callback)
                    } else {
                        callback.invoke(newExtractorLink(name, "[$host]", media, ExtractorLinkType.VIDEO) { this.referer = data })
                    }
                    added = true
                }
            }

        Regex(
            """https?://(?:www\.)?(?:voe\.|streamtape\.|filemoon\.|dood\.|d000d\.|vidoza\.|vidguard\.|mixdrop\.|upstream\.|luluvdo\.|vidneo\.|vtube\.|sbembed\.|uqload\.|vidmoly\.|vidara\.|streamin\.|vodlocker\.|filelions\.|myvidplay\.)[^"'\s<>\\]+""",
            RegexOption.IGNORE_CASE
        ).findAll(html).forEach { m ->
            candidateEmbeds.add(m.value)
        }

        if (!isJunkMediaUrl(targetPageUrl)) {
            val cleanCount = emitCleanPlayerLinks(doc.html(), targetPageUrl, subtitleCallback, callback)
            if (cleanCount > 0) added = true
        }

        for (embed in candidateEmbeds) {
            if (!seenLinks.add(embed)) continue
            Log.w("AiRouter", "loadLinks embed: $embed")
            try {
                loadExtractor(embed, data, subtitleCallback, callback)
                added = true
            } catch (_: Exception) { }
        }
        if (host.contains("iitv", true)) {
            val playerPaths = Regex("""(?:data-href|href|src)=['"]([^'"]*(?:show-player|player|embed|watch|mirror)[^'"]*)['"]""", RegexOption.IGNORE_CASE)
                .findAll(html)
                .map { absUrl(base, it.groupValues[1]) }
                .filter { !it.contains("iitv.info/epizod,", true) }
                .distinct()
                .toList()
            Log.w("AiRouter", "iitv playerPaths (${playerPaths.size}) on $data")
            for (pUrl in playerPaths) {
                if (!seenLinks.add(pUrl)) continue
                val pDoc = getDoc(pUrl, referer = data, timeoutMs = 8_000L) ?: continue
                pDoc.select("iframe[src], iframe[data-src], video source[src], a[href*=http]").forEach { el ->
                    val raw = el.attr("src").ifBlank { el.attr("data-src") }.ifBlank { el.attr("href") }.trim()
                    if (raw.startsWith("http") && !raw.contains("iitv.info", true) && !raw.contains("google", true) && !raw.contains("facebook", true)) {
                        try {
                            loadExtractor(raw, pUrl, subtitleCallback, callback)
                            added = true
                        } catch (_: Exception) { }
                    }
                }
                Regex("""https?://[^"'\s<>\\]+\.(?:m3u8|mp4)(?:\?[^"'\s<>\\]*)?""", RegexOption.IGNORE_CASE)
                    .findAll(pDoc.html().replace("\\/", "/"))
                    .forEach { m ->
                        val media = m.value
                        if (seenLinks.add(media)) {
                            if (media.contains(".m3u8", true)) {
                                M3u8Helper.generateM3u8("[iitv.info]", media, pUrl).forEach(callback)
                            } else {
                                callback.invoke(newExtractorLink(name, "[iitv.info]", media, ExtractorLinkType.VIDEO) { this.referer = pUrl })
                            }
                            added = true
                        }
                    }
            }
        }

        if (host.contains("vider", true)) {
            Regex("""[?&]file=(https?://[^&"'\s<>]+)""", RegexOption.IGNORE_CASE)
                .findAll(html)
                .map { it.groupValues[1] }
                .distinct()
                .forEach { fileUrl ->
                    if (fileUrl.contains("video_dummy", true)) return@forEach
                    if (seenLinks.add(fileUrl)) {
                        if (fileUrl.contains(".m3u8", true)) {
                            M3u8Helper.generateM3u8("[$host]", fileUrl, data).forEach(callback)
                        } else {
                            callback.invoke(
                                newExtractorLink(name, "[$host]", fileUrl, ExtractorLinkType.VIDEO) {
                                    this.referer = "https://vider.info/"
                                    this.headers = mapOf(
                                        "Referer" to "https://vider.info/",
                                        "User-Agent" to "Mozilla/5.0 (Linux; Android 13)"
                                    )
                                }
                            )
                        }
                        added = true
                    }
                }
        }

        return added
    }

    private suspend fun resolveEkino(
        movieUrl: String,
        base: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = getDoc(movieUrl) ?: return false
        val html = doc.html()
        val pairs = Regex("""ShowPlayer\(\s*['"]([^'"]+)['"]\s*,\s*['"]([^'"]+)['"]\s*\)""")
            .findAll(html)
            .map { it.groupValues[1] to it.groupValues[2] }
            .distinct()
            .toList()
        Log.w("AiRouter", "ekino ShowPlayer pairs: ${pairs.size}")
        var found = false
        for ((pHost, pId) in pairs) {
            val watchUrl = "${base.trimEnd('/')}/watch/f/$pHost/$pId"
            val wDoc = getDoc(watchUrl, referer = movieUrl, timeoutMs = 8_000L) ?: continue
            val wHtml = wDoc.html().replace("\\/", "/")
            val targets = LinkedHashSet<String>()
            wDoc.select("iframe[src], a[href*=http]").forEach { el ->
                val raw = el.attr("src").ifBlank { el.attr("href") }.trim()
                if (raw.startsWith("http") && !raw.contains("ekino.ws", true) && !raw.contains("google", true)) {
                    targets.add(raw)
                }
            }
            Regex("""(?:location\.href|window\.open)\s*\(?\s*['"](https?://[^'"]+)['"]""")
                .findAll(wHtml)
                .forEach { targets.add(it.groupValues[1]) }
            Regex("""var\s+url\s*=\s*['"](https?://[^'"]+)['"]""")
                .findAll(wHtml)
                .forEach { targets.add(it.groupValues[1].replace("#WIDTH", "1280").replace("#HEIGHT", "720")) }
            for (t in targets) {
                Log.w("AiRouter", "ekino target: $t")
                try {
                    if (t.contains("ekino.link", true)) {
                        val r = app.get(t, referer = watchUrl, interceptor = interceptor)
                        val finalUrl = r.url
                        Log.w("AiRouter", "ekino resolved: $finalUrl")
                        if (finalUrl.contains(".m3u8", true)) {
                            M3u8Helper.generateM3u8("[ekino.ws]", finalUrl, watchUrl).forEach(callback)
                            found = true
                        } else if (finalUrl.contains(".mp4", true)) {
                            callback.invoke(newExtractorLink(name, "[ekino.ws]", finalUrl, ExtractorLinkType.VIDEO) { this.referer = watchUrl })
                            found = true
                        } else {
                            val rDoc = r.document
                            val innerIframe = rDoc.selectFirst("iframe[src]")?.attr("src")?.trim().orEmpty()
                            val targetForExtractor = if (innerIframe.startsWith("http")) innerIframe else finalUrl
                            loadExtractor(targetForExtractor, watchUrl, subtitleCallback, callback)
                            found = true
                        }
                    } else {
                        loadExtractor(t, watchUrl, subtitleCallback, callback)
                        found = true
                    }
                } catch (e: Exception) {
                    Log.w("AiRouter", "ekino target err: ${e.message}")
                }
            }
        }
        return found
    }

    private suspend fun resolveMaxVod(
        movieUrl: String,
        base: String,
        cookie: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val h = if (cookie.isNotBlank()) mapOf("Cookie" to cookie) else emptyMap()
        val movieDoc = try {
            app.get(movieUrl, headers = h, interceptor = interceptor).document
        } catch (e: Exception) {
            Log.w("AiRouter", "maxvod movieDoc fail: ${e.message}")
            return false
        }
        val iframe = movieDoc.selectFirst("iframe[src]")?.attr("src")?.trim()
        if (iframe.isNullOrBlank()) {
            Log.w("AiRouter", "maxvod brak iframe na $movieUrl (zalogowany=${cookie.isNotBlank()})")
            return false
        }
        val playerUrl = absUrl(base, iframe)
        Log.w("AiRouter", "maxvod playerUrl: $playerUrl")
        val playerHtml = try {
            app.get(playerUrl, referer = movieUrl, headers = h, interceptor = interceptor).text
        } catch (e: Exception) {
            Log.w("AiRouter", "maxvod playerHtml fail: ${e.message}")
            return false
        }
        val sourcesMatch = Regex("SOURCES\\s*=\\s*(\\[[^\\]]+\\])").find(playerHtml)
        if (sourcesMatch == null) {
            Log.w("AiRouter", "maxvod brak SOURCES w playerHtml (len=${playerHtml.length})")
            return false
        }
        val sources = org.json.JSONArray(sourcesMatch.groupValues[1])
        val apiHeaders = h + mapOf("Accept" to "application/json", "X-Requested-With" to "XMLHttpRequest")
        var found = false

        suspend fun emitStream(streamUrl: String, label: String): Boolean {
            val s = streamUrl.trim()
            if (!s.startsWith("http")) return false
            if (s.contains(".m3u8", true)) {
                M3u8Helper.generateM3u8(label, s, base.trimEnd('/') + "/").forEach(callback)
                return true
            }
            if (s.contains(".mp4", true) || s.contains(":4545") || s.contains("5.187") || s.contains("/stream", true)) {
                callback.invoke(newExtractorLink(name, label, s, ExtractorLinkType.VIDEO) {
                    this.referer = base.trimEnd('/') + "/"
                    this.headers = mapOf(
                        "User-Agent" to "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36",
                        "Referer" to base.trimEnd('/') + "/",
                        "Origin" to base.trimEnd('/')
                    )
                })
                return true
            }
            return false
        }

        for (i in 0 until sources.length()) {
            val obj = sources.getJSONObject(i)
            val uuid = obj.optString("uuid")
            if (uuid.isBlank()) continue
            val variant = if (obj.optString("variant") == "original") "?original=1" else ""
            val label = listOf(
                obj.optString("label").ifBlank { name },
                obj.optString("langLabel"),
                obj.optString("quality")
            ).filter { it.isNotBlank() }.joinToString(" • ")

            try {
                val castResp = app.get(
                    "${base.trimEnd('/')}/api/player/cast-url/$uuid$variant",
                    referer = playerUrl,
                    headers = apiHeaders,
                    interceptor = interceptor
                ).text
                Log.w("AiRouter", "maxvod cast-url ($uuid): ${castResp.take(180)}"); AiRouterLog.d("maxvod", "cast-url $uuid: ${castResp.take(180)}"); AiRouterLog.d("maxvod", "cast-url $uuid: ${castResp.take(180)}")
                val castUrl = try { org.json.JSONObject(castResp).optString("url") } catch (_: Exception) { "" }
                if (castUrl.isNotBlank() && emitStream(absUrl(base, castUrl), label)) {
                    found = true
                    continue
                }

                val apiResp = app.get(
                    "${base.trimEnd('/')}/api/player/url/$uuid$variant",
                    referer = playerUrl,
                    headers = apiHeaders,
                    interceptor = interceptor
                ).text
                Log.w("AiRouter", "maxvod api-url ($uuid): ${apiResp.take(180)}"); AiRouterLog.d("maxvod", "api-url $uuid: ${apiResp.take(180)}"); AiRouterLog.d("maxvod", "api-url $uuid: ${apiResp.take(180)}")
                val playPath = try { org.json.JSONObject(apiResp).optString("url") } catch (_: Exception) { "" }
                if (playPath.isNotBlank()) {
                    val playUrl = absUrl(base, playPath)
                    if (emitStream(playUrl, label)) {
                        found = true
                        continue
                    }
                    val playResp = app.get(playUrl, referer = playerUrl, headers = h, interceptor = interceptor)
                    val finalUrl = playResp.url
                    val playHtml = playResp.text
                    Log.w("AiRouter", "maxvod finalUrl: $finalUrl"); AiRouterLog.d("maxvod", "finalUrl: $finalUrl"); AiRouterLog.d("maxvod", "finalUrl: $finalUrl")
                    val refreshMatch = Regex(
                        "<meta[^>]+http-equiv=['\"]refresh['\"][^>]+content=['\"][^'\"]*url=['\"]?([^'\"\\s>]+)",
                        RegexOption.IGNORE_CASE
                    ).find(playHtml)
                    val refreshUrl = refreshMatch?.groupValues?.get(1)?.trim().orEmpty()
                    if (refreshUrl.isNotBlank()) {
                        Log.w("AiRouter", "maxvod refresh stream: $refreshUrl"); AiRouterLog.d("maxvod", "refresh stream: $refreshUrl"); AiRouterLog.d("maxvod", "refresh stream: $refreshUrl")
                        if (emitStream(refreshUrl, label)) {
                            found = true
                        } else {
                            loadExtractor(refreshUrl, finalUrl, subtitleCallback, callback)
                        }
                    } else {
                        val finalOrigin = finalUrl.substringBefore("://") + "://" + finalUrl.substringAfter("://").substringBefore("/")
                        val unescapedHtml = playHtml.replace("\\/", "/").replace("\\\"", "\"")
                        val absMedia = Regex("""https?://[^"'\s<>\\]+\.(?:m3u8|mp4)(?:\?[^"'\s<>\\]*)?""", RegexOption.IGNORE_CASE)
                            .findAll(unescapedHtml)
                            .map { it.value }
                            .toList()
                        val relMedia = Regex("""["'](/[^"'\s<>\\]+\.(?:m3u8|mp4)(?:\?[^"'\s<>\\]*)?)["']""", RegexOption.IGNORE_CASE)
                            .findAll(unescapedHtml)
                            .map { finalOrigin + it.groupValues[1] }
                            .toList()
                        val directMedia = (absMedia + relMedia).distinct()
                        var emittedDirect = false
                        for (media in directMedia) {
                            Log.w("AiRouter", "maxvod directMedia: $media (ref=$finalOrigin/)"); AiRouterLog.d("maxvod", "directMedia: $media (ref=$finalOrigin/)"); AiRouterLog.d("maxvod", "directMedia: $media (ref=$finalOrigin/)")
                            if (media.contains(".m3u8", true)) {
                                M3u8Helper.generateM3u8(label, media, "$finalOrigin/").forEach(callback)
                                emittedDirect = true
                                found = true
                            } else if (emitStream(media, label)) {
                                emittedDirect = true
                                found = true
                            }
                        }
                        if (!emittedDirect) {
                            loadExtractor(finalUrl, playerUrl, subtitleCallback, callback)
                            found = true
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("AiRouter", "uuid $uuid ${e.message}")
            }
        }
        return found
    }
}
