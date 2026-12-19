package com.example.airouter.filman

import com.lagradost.cloudstream3.app
import org.json.JSONObject

object FilmanEmbedResolver {
    private val hostRegex = Regex(
        """https?://(?:www\.)?(?:voe\.sx|vidmoly\.[a-z]+|luluvdo\.com|bysezoxexe\.com|filemoon\.[a-z]+|streamtape\.[a-z]+|dood[a-z0-9.-]*\.[a-z]+|cda\.pl/video/[a-zA-Z0-9]+)[^\s"'<>]*"""
    )
    private val tokenPairRegex = Regex(
        """link/token\?link_id=(\d+)&(?:amp;)?rt=([a-zA-Z0-9_-]+)"""
    )
    private val globalRtRegex = Regex(
        """["']?rt["']?\s*[:=]\s*["']([a-zA-Z0-9_-]{6,})["']"""
    )
    private val linkIdRegex = Regex(
        """data-(?:link-id|id|link)=["'](\d{4,})["']"""
    )
    private val urlRegex = Regex("""https?://[^\s"'<>]+""")
    private val iframeRegex = Regex(
        """<iframe[^>]+src=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )

    fun extractTokenPairs(html: String, pageUrl: String): List<Pair<String, String>> {
        val out = linkedSetOf<Pair<String, String>>()
        tokenPairRegex.findAll(html).forEach { m ->
            val id = m.groupValues[1].trim()
            val rt = m.groupValues[2].trim()
            if (id.isNotEmpty() && rt.isNotEmpty()) out.add(id to rt)
        }
        val globalRt = globalRtRegex.find(html)?.groupValues?.get(1).orEmpty()
        if (globalRt.isNotEmpty()) {
            linkIdRegex.findAll(html).forEach { m -> out.add(m.groupValues[1] to globalRt) }
        }
        if (out.isEmpty()) {
            SourceErrorLog.record("filman_tokens", "0 token pairs on $pageUrl")
        }
        return out.toList()
    }

    fun extractEmbedFromJson(body: String): String? {
        val trimmed = body.trim()
        if (trimmed.startsWith("http")) return trimmed.substringBefore('"').trim()
        return try {
            val obj = JSONObject(trimmed)
            listOf("url", "link", "embed", "src", "redirect")
                .firstNotNullOfOrNull { k -> obj.optString(k, "").takeIf { it.startsWith("http") } }
        } catch (_: Exception) {
            urlRegex.find(trimmed)?.value
        }
    }

    suspend fun resolveTargets(
        baseUrl: String,
        pageUrl: String,
        html: String,
        seedEmbeds: Collection<String>,
        headers: Map<String, String>
    ): List<String> {
        val rawEmbeds = linkedSetOf<String>()
        seedEmbeds.filter { it.startsWith("http") && !it.contains("/404") }.forEach { rawEmbeds.add(it) }

        for ((linkId, rt) in extractTokenPairs(html, pageUrl).take(12)) {
            val tokenUrl = "$baseUrl/link/token?link_id=$linkId&rt=$rt"
            try {
                val body = app.get(tokenUrl, headers = headers).text
                val embed = extractEmbedFromJson(body)
                if (!embed.isNullOrBlank() && !embed.contains("/404")) {
                    rawEmbeds.add(embed)
                } else {
                    SourceErrorLog.record("filman_token_empty", "id=$linkId body=${body.take(120)}")
                }
            } catch (e: Exception) {
                SourceErrorLog.record("filman_token_err", "id=$linkId err=${e.message}")
            }
        }

        val targets = linkedSetOf<String>()
        for (embed in rawEmbeds) {
            if (!embed.contains("tmp-url.pro", true)) {
                targets.add(embed)
                continue
            }
            try {
                val resp = app.get(embed, headers = headers + ("Referer" to pageUrl))
                if (resp.url.isNotBlank() && !resp.url.contains("tmp-url.pro", true)) {
                    targets.add(resp.url)
                }
                val body = resp.text
                hostRegex.findAll(body).forEach { targets.add(it.value) }
                iframeRegex.findAll(body).forEach { m ->
                    val u = m.groupValues[1]
                    if (u.startsWith("http") && !u.contains("tmp-url.pro", true)) targets.add(u)
                }
            } catch (e: Exception) {
                SourceErrorLog.record("tmp_embed_err", "url=$embed err=${e.message}")
            }
            if (targets.none { it.contains("tmp-url.pro", true) } && targets.isEmpty()) {
                targets.add(embed)
            }
        }
        return targets.toList()
    }
}
