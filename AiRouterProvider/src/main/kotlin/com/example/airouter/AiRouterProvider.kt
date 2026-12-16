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
        // Globalny CookieManager – żeby VODSESSID był zapisywany między żądaniami
        if (CookieHandler.getDefault() == null) {
            CookieHandler.setDefault(CookieManager(null, CookiePolicy.ACCEPT_ALL))
        }
    }

    private val systemPrompt = "You are a headless DOM extraction engine. Output ONLY valid JSON matching the requested schema. Never include conversational text, markdown blocks, explanations, or policy disclaimers. If data is missing, return empty arrays. Look for video URLs inside iframe src, meta refresh, meta og:video, script type=application/ld+json, inline scripts (eval/atob), SOURCES arrays, data-* attributes, onclick handlers, HTML comments, CSS url(...) and noscript fallback."

    private fun httpGet(url: String, referer: String? = null, extraHeaders: Map<String, String> = emptyMap()): String {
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
        val text = conn.inputStream.bufferedReader().use(BufferedReader::readText)
        println("AiRouter httpGet $url -> ${conn.responseCode}, len=${text.length}")
        return text
    }

    private fun httpPostJson(url: String, apiKey: String, body: String): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15000
        conn.readTimeout = 60000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Authorization", "Bearer $apiKey")
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
        return code to text
    }

    private fun cleanHtmlForAi(rawHtml: String): String {
        val doc = Jsoup.parse(rawHtml)
        doc.select("script[src], link[rel=stylesheet], svg, path, img[src*=pixel], img[src*=analytics], iframe[src*=ads], iframe[src*=doubleclick]").remove()
        val allowed = setOf(
            "class", "id", "href", "src", "data-src", "data-url", "data-player",
            "data-video", "data-file", "data-stream", "data-hash", "data-id",
            "title", "alt", "type", "name", "value", "property", "content",
            "onclick", "onload", "onerror"
        )
        doc.allElements.forEach { el ->
            val keys = el.attributes().associate { it.key to it.value }
            el.clearAttributes()
            keys.forEach { (k, v) -> if (k in allowed) el.attr(k, v) }
        }
        return doc.html().replace(Regex("\\s+"), " ").trim().take(30000)
    }

    private fun callAiRouter(userContent: String, schemaHint: String): JSONObject {
        val endpoint = prefs.getString("endpoint", "").orEmpty()
        val apiKey = prefs.getString("apikey", "").orEmpty()
        val model = prefs.getString("model", "gemini-2.5-flash").orEmpty()
        if (endpoint.isBlank() || apiKey.isBlank())
            throw ErrorLoadingException("Brak konfiguracji: ustaw Endpoint i API Key w ustawieniach wtyczki.")

        val userMessage = "Extract data from the following HTML and return JSON matching this schema: $schemaHint\n\nHTML:\n$userContent"
        val body = JSONObject().apply {
            put("model", model)
            put("temperature", 0.0)
            put("response_format", JSONObject().put("type", "json_object"))
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
                put(JSONObject().put("role", "user").put("content", userMessage))
            })
        }.toString()

        val (code, text) = httpPostJson(endpoint, apiKey, body)
        if (code !in 200..299)
            throw ErrorLoadingException("BLAD AI [$code]: ${text.take(300)}")

        val root = JSONObject(text)
        val choices = root.optJSONArray("choices") ?: throw ErrorLoadingException("Brak choices w odpowiedzi API")
        if (choices.length() == 0) throw ErrorLoadingException("Pusta odpowiedz AI")
        val content = choices.getJSONObject(0).optJSONObject("message")?.optString("content").orEmpty()
            .trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        return try { JSONObject(content) }
        catch (e: Exception) { throw ErrorLoadingException("AI zwrocilo nie-JSON: ${content.take(200)}") }
    }

    // ══════════════════════════════════════════════════════════════
    // BAZA WZORCÓW – typowe ukrycia URL wideo
    // ══════════════════════════════════════════════════════════════
    private val streamDirectRegex = Regex(
        """https?://[^\s"'<>\\]+\.(?:m3u8|mp4|mpd|ts)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE
    )

    private fun extractByPatterns(html: String): List<String> {
        val out = LinkedHashSet<String>()
        val patterns = listOf(
            Regex("""url=['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE),
            Regex("""<meta[^>]+property=['"]og:video[^'"]*['"][^>]+content=['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE),
            Regex("""<iframe[^>]+src=['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE),
            Regex("""(?:file|source|src)\s*[:=]\s*['"](https?://[^'"]+)['"]""", RegexOption.IGNORE_CASE),
            Regex("""data-(?:src|video|player|file|stream|url)\s*=\s*['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE)
        )
        patterns.forEach { regex ->
            regex.findAll(html).forEach { m ->
                val v = m.groupValues[1]
                if (v.startsWith("http")) out.add(v)
                else if (v.startsWith("/")) out.add(mainUrl.trimEnd('/') + v)
            }
        }
        return out.toList()
    }

    // ══════════════════════════════════════════════════════════════
    // MAXVOD: /movie -> /player (SOURCES) -> /api/player/url/{uuid} -> /player/play/{uuid} -> meta refresh
    // ══════════════════════════════════════════════════════════════
    private fun resolveMaxVod(movieUrl: String): List<String> {
        val out = LinkedHashSet<String>()
        try {
            println("AiRouter maxvod: start $movieUrl")
            val movieHtml = httpGet(movieUrl)
            val iframeMatch = Regex("""<iframe[^>]+src=['"]([^'"]+)['"]""").find(movieHtml)
            val playerPath = iframeMatch?.groupValues?.get(1)
            if (playerPath.isNullOrBlank()) {
                println("AiRouter maxvod: brak iframe w $movieUrl")
                return emptyList()
            }
            val playerUrl = if (playerPath.startsWith("http")) playerPath else mainUrl.trimEnd('/') + playerPath
            println("AiRouter maxvod: iframe -> $playerUrl")

            val playerHtml = httpGet(playerUrl, referer = movieUrl)
            val sourcesMatch = Regex("""SOURCES\s*=\s*(\[[^\]]+\])""").find(playerHtml)
            if (sourcesMatch == null) {
                println("AiRouter maxvod: brak SOURCES w $playerUrl")
                return emptyList()
            }
            val sources = try { JSONArray(sourcesMatch.groupValues[1]) } catch (e: Exception) { return emptyList() }

            val uuids = LinkedHashSet<String>()
            for (i in 0 until sources.length()) {
                val u = sources.getJSONObject(i).optString("uuid")
                if (u.isNotBlank()) uuids.add(u)
            }
            println("AiRouter maxvod: uuids=$uuids")

            uuids.forEach { uuid ->
                try {
                    val apiUrl = mainUrl.trimEnd('/') + "/api/player/url/$uuid"
                    val apiResp = httpGet(apiUrl, referer = playerUrl, extraHeaders = mapOf(
                        "Accept" to "application/json",
                        "X-Requested-With" to "XMLHttpRequest"
                    ))
                    println("AiRouter maxvod: apiResp=$apiResp")
                    val playPath = try { JSONObject(apiResp).optString("url") } catch (e: Exception) { "" }
                    if (playPath.isNotBlank()) {
                        val playUrl = if (playPath.startsWith("http")) playPath else mainUrl.trimEnd('/') + playPath
                        val playHtml = httpGet(playUrl, referer = playerUrl)
                        val mr = Regex("""url=['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE).find(playHtml)
                        if (mr != null) {
                            val stream = mr.groupValues[1]
                            if (stream.startsWith("http")) {
                                out.add(stream)
                                println("AiRouter maxvod: STREAM FOUND $stream")
                            }
                        }
                    }
                } catch (e: Exception) {
                    println("AiRouter maxvod: blad dla uuid $uuid: ${e.message}")
                }
            }
        } catch (e: Exception) {
            println("AiRouter maxvod: blad: ${e.message}")
        }
        println("AiRouter maxvod: found=$out")
        return out.toList()
    }

    // ══════════════════════════════════════════════════════════════
    // SEARCH
    // ══════════════════════════════════════════════════════════════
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
        override var plot: String? = null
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

    override suspend fun search(query: String): List<SearchResponse>? {
        if (mainUrl.isBlank())
            throw ErrorLoadingException("Nie ustawiono adresu strony w ustawieniach wtyczki.")
        if (query.startsWith("http")) {
            return listOf(AiSearchResponse(query.substringAfterLast("/").replace("-", " "), query, TvType.Movie, null))
        }
        val url = "$mainUrl/?s=${query.replace(" ", "+")}"
        val html = httpGet(url)
        val clean = cleanHtmlForAi(html)
        val schema = "{\"results\":[{\"title\":\"\",\"url\":\"\",\"poster\":\"\",\"type\":\"movie|series\"}]}"
        val json = callAiRouter(clean, schema)
        val arr = json.optJSONArray("results") ?: return emptyList()
        val out = mutableListOf<SearchResponse>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val title = o.optString("title")
            val link = o.optString("url")
            val poster = o.optString("poster")
            val type = if (o.optString("type") == "series") TvType.TvSeries else TvType.Movie
            out.add(AiSearchResponse(title, link, type, poster))
        }
        return out
    }

    override suspend fun load(url: String): LoadResponse? {
        val html = httpGet(url)
        val clean = cleanHtmlForAi(html)
        val schema = "{\"title\":\"\",\"poster\":\"\",\"plot\":\"\",\"type\":\"movie|series\",\"episodes\":[{\"name\":\"\",\"season\":1,\"episode\":1,\"url\":\"\"}],\"embeds\":[\"\"]}"
        val json = callAiRouter(clean, schema)
        val title = json.optString("title", "Bez tytulu")
        val poster = json.optString("poster")
        val plot = json.optString("plot")
        val type = if (json.optString("type") == "series") TvType.TvSeries else TvType.Movie
        return AiLoadResponse(title, url, type, poster, plot)
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val found = LinkedHashSet<String>()
        if (data.contains("maxvod.", true) || mainUrl.contains("maxvod.", true)) {
            try { found.addAll(resolveMaxVod(data)) } catch (e: Exception) { println("AiRouter maxvod exception: ${e.message}") }
        }
        if (found.isEmpty()) {
            try {
                val html = httpGet(data)
                val clean = cleanHtmlForAi(html)
                val schema = "{\"embeds\":[\"\"],\"streams\":[\"\"]}"
                val json = callAiRouter(clean, schema)
                json.optJSONArray("embeds")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val u = arr.getString(i).trim()
                        if (u.isNotBlank()) found.add(u)
                    }
                }
                json.optJSONArray("streams")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val u = arr.getString(i).trim()
                        if (u.isNotBlank()) found.add(u)
                    }
                }
                found.addAll(extractByPatterns(html))
            } catch (e: Exception) { println("AiRouter loadLinks exception: ${e.message}") }
        }
        var added = false
        found.forEachIndexed { idx, u ->
            if (streamDirectRegex.matches(u) || u.startsWith("http")) {
                callback.invoke(buildLink(u, idx))
                added = true
            }
        }
        println("AiRouter loadLinks: added=$added, urls=$found")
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
