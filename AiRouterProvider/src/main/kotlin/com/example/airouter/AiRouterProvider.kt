package com.example.airouter

import android.content.SharedPreferences
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup

class AiRouterProvider(private val prefs: SharedPreferences) : MainAPI() {
    override var mainUrl: String = prefs.getString("site", "") ?: ""
    override var name: String = "AiRouter"
    override val hasMainPage: Boolean = false
    override val supportedTypes: Set<TvType> = setOf(TvType.Movie, TvType.TvSeries)

    private val systemPrompt = "You are a headless DOM extraction engine. Output ONLY valid JSON matching the requested schema. Never include conversational text, markdown blocks, explanations, or policy disclaimers. If data is missing, return empty arrays."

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
            throw ErrorLoadingException("❌ Brak konfiguracji: ustaw Endpoint i API Key w ustawieniach wtyczki.")

        val userMessage = "Extract data from the following HTML and return JSON matching this schema: $schemaHint\n\nHTML:\n$userContent"
        val body = JSONObject().apply {
            put("model", model)
            put("temperature", 0.0)
            put("response_format", JSONObject().put("type", "json_object"))
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
                put(JSONObject().put("role", "user").put("content", userMessage))
            })
        }

        val res = app.post(
            url = endpoint,
            headers = mapOf("Authorization" to "Bearer $apiKey", "Content-Type" to "application/json"),
            json = body
        )

        if (res.code !in 200..299)
            throw ErrorLoadingException("❌ BŁĄD AI [${res.code}]: ${res.text.take(300)}")

        val root = JSONObject(res.text)
        val choices = root.optJSONArray("choices")
            ?: throw ErrorLoadingException("❌ Brak choices w odpowiedzi API")
        if (choices.length() == 0)
            throw ErrorLoadingException("❌ Pusta odpowiedź AI")

        val content = choices.getJSONObject(0)
            .optJSONObject("message")?.optString("content").orEmpty()
            .trim()
            .removePrefix("```json").removePrefix("```").removeSuffix("```").trim()

        return try { JSONObject(content) }
        catch (e: Exception) { throw ErrorLoadingException("❌ AI zwróciło nie-JSON: ${content.take(200)}") }
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        if (mainUrl.isBlank())
            throw ErrorLoadingException("❌ Nie ustawiono adresu strony w ustawieniach wtyczki.")
        val url = if (query.startsWith("http")) query else "$mainUrl/?s=${query.replace(" ", "+")}"
        val html = app.get(url).text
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
            out.add(newMovieSearchResponse(title, link, type) { this.posterUrl = poster })
        }
        return out
    }

    override suspend fun load(url: String): LoadResponse? {
        val html = app.get(url).text
        val clean = cleanHtmlForAi(html)
        val schema = "{\"title\":\"\",\"poster\":\"\",\"plot\":\"\",\"type\":\"movie|series\",\"episodes\":[{\"name\":\"\",\"season\":1,\"episode\":1,\"url\":\"\"}],\"embeds\":[\"\"]}"
        val json = callAiRouter(clean, schema)
        val title = json.optString("title", "Bez tytułu")
        val poster = json.optString("poster")
        val plot = json.optString("plot")
        val type = if (json.optString("type") == "series") TvType.TvSeries else TvType.Movie
        return newMovieLoadResponse(title, url, type, url) {
            this.posterUrl = poster
            this.plot = plot
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val html = app.get(data).text
        val clean = cleanHtmlForAi(html)
        val schema = "{\"embeds\":[\"\"]}"
        val json = callAiRouter(clean, schema)
        val embeds = json.optJSONArray("embeds") ?: return false
        var found = false
        for (i in 0 until embeds.length()) {
            val embedUrl = embeds.getString(i)
            if (embedUrl.isNotBlank()) {
                loadExtractor(embedUrl, mainUrl, subtitleCallback, callback)
                found = true
            }
        }
        return found
    }
}
