package com.example.airouter

import android.content.SharedPreferences
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

class AiRouterProvider(private val prefs: SharedPreferences) : MainAPI() {
    override var mainUrl: String = prefs.getString("site", "") ?: ""
    override var name: String = "AiRouter"
    override val hasMainPage: Boolean = false
    override val supportedTypes: Set<TvType> = setOf(TvType.Movie, TvType.TvSeries)

    private val systemPrompt = "You are a headless DOM extraction engine. Output ONLY valid JSON matching the requested schema. Never include conversational text, markdown blocks, explanations, or policy disclaimers. If data is missing, return empty arrays."

    private fun httpGet(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36")
        return conn.inputStream.bufferedReader().use(BufferedReader::readText)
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
        doc.select("script, style, svg, path, noscript, meta, link, header, footer, nav").remove()
        val allowed = setOf("class", "id", "href", "src", "data-src", "data-url", "title", "alt")
        doc.allElements.forEach { el ->
            val keys = el.attributes().associate { it.key to it.value }
            el.clearAttributes()
            keys.forEach { (k, v) -> if (k in allowed) el.attr(k, v) }
        }
        return doc.body().html().replace(Regex("\\s+"), " ").trim().take(18000)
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
            throw ErrorLoadingException("BŁĄD AI [$code]: ${text.take(300)}")

        val root = JSONObject(text)
        val choices = root.optJSONArray("choices") ?: throw ErrorLoadingException("Brak choices w odpowiedzi API")
        if (choices.length() == 0) throw ErrorLoadingException("Pusta odpowiedź AI")
        val content = choices.getJSONObject(0).optJSONObject("message")?.optString("content").orEmpty()
            .trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        return try { JSONObject(content) }
        catch (e: Exception) { throw ErrorLoadingException("AI zwróciło nie-JSON: ${content.take(200)}") }
    }

    // ─── własna implementacja SearchResponse ───
    private data class AiSearchResponse(
        override val name: String,
        override val url: String,
        override val type: TvType,
        override var posterUrl: String? = null
    ) : SearchResponse {
        override var apiName: String = "AiRouter"
        override var posterHeaders: Map<String, String>? = null
        override var id: Int? = null
        override var quality: SearchQuality? = null
        override var score: Score? = null
    }

    // ─── własna implementacja LoadResponse (minimalna) ───
    private data class AiLoadResponse(
        override val name: String,
        override val url: String,
        override val type: TvType,
        override var posterUrl: String? = null,
        override var plot: String? = null
    ) : LoadResponse {
        override var apiName: String = "AiRouter"
        override var year: Int? = null
        override var score: Score? = null
        override var tags: List<String>? = null
        override var duration: Int? = null
        override var trailers: List<TrailerData>? = null
        override var recommendations: List<SearchResponse>? = null
        override var actors: List<ActorData>? = null
        override var comingSoon: Boolean = false
        override var syncData: Map<String, String>? = null
        override var posterHeaders: Map<String, String>? = null
        override var backgroundPosterUrl: String? = null
        override var logoUrl: String? = null
        override var contentRating: String? = null
        override var uniqueUrl: String? = null
        override var rating: Int? = null
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        if (mainUrl.isBlank())
            throw ErrorLoadingException("Nie ustawiono adresu strony w ustawieniach wtyczki.")
        val url = if (query.startsWith("http")) query else "$mainUrl/?s=${query.replace(" ", "+")}"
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
        val html = httpGet(data)
        val clean = cleanHtmlForAi(html)
        val schema = "{\"embeds\":[\"\"]}"
        val json = callAiRouter(clean, schema)
        val embeds = json.optJSONArray("embeds") ?: return false
        var found = false
        for (i in 0 until embeds.length()) {
            val embedUrl = embeds.getString(i).trim()
            if (embedUrl.isBlank()) continue
            // Jeśli to bezpośredni strumień .m3u8 / .mp4 – dodajemy jako link
            if (embedUrl.contains(".m3u8") || embedUrl.contains(".mp4")) {
                callback.invoke(ExtractorLink(
                    source = "AiRouter",
                    name = "AI Stream ${i + 1}",
                    url = embedUrl,
                    referer = mainUrl,
                    quality = ExtractorLink.QUALITY_UNKNOWN,
                    headers = mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36"),
                    isM3u8 = embedUrl.contains(".m3u8")
                ))
                found = true
            } else {
                // Spróbuj załadować przez Cloudstream extractor
                try {
                    com.lagradost.cloudstream3.utils.loadExtractor(embedUrl, mainUrl, subtitleCallback, callback)
                    found = true
                } catch (e: Exception) {
                    // pomijamy – może to iframe, którego nie da się rozpoznać
                }
            }
        }
        return found
    }
}
