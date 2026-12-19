package com.example.airouter.seriale

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink

class SecVideoExtractor : ExtractorApi() {
    override val name = "SecVideo"
    override val mainUrl = "https://secvideo1.online"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val ref = referer?.takeIf { it.isNotBlank() } ?: "https://seriale.vip/"
        val ua = "Mozilla/5.0 (Android 17; Mobile; rv:161.0) Gecko/161.0 Firefox/161.0"
        val headers = mapOf(
            "User-Agent" to ua,
            "Referer" to ref,
            "Accept-Language" to "pl-PL"
        )

        val html = app.get(url, headers = headers).text
        val remoteUrls = Regex("""https?://[^"'\\\s<>]+remote_control\.php\?[^"'\\\s<>]+""")
            .findAll(html)
            .map { it.value.replace("&amp;", "&") }
            .distinct()
            .toList()

        if (remoteUrls.isNotEmpty()) {
            remoteUrls.forEach { streamUrl ->
                val quality = Regex("""_(\d{3,4})p\.mp4""")
                    .find(streamUrl)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: Qualities.Unknown.value
                callback(
                    newExtractorLink(
                        source = name,
                        name = if (quality != Qualities.Unknown.value) "$name ${quality}p" else name,
                        url = streamUrl
                    ) {
                        this.referer = "$mainUrl/"
                        this.quality = quality
                        this.headers = mapOf(
                            "User-Agent" to ua,
                            "Referer" to "$mainUrl/",
                            "Range" to "bytes=0-"
                        )
                    }
                )
            }
            return
        }

        val playerJs = Regex("""/player/player-[^"'\\\s<>]+\.js""").find(html)?.value
        if (playerJs != null) {
            val js = app.get(
                url = "$mainUrl$playerJs",
                headers = headers + ("Referer" to url)
            ).text
            Regex("""https?://[^"'\\\s<>]+remote_control\.php\?[^"'\\\s<>]+""")
                .findAll(js)
                .map { it.value.replace("&amp;", "&") }
                .distinct()
                .forEach { streamUrl ->
                    val quality = Regex("""_(\d{3,4})p\.mp4""")
                        .find(streamUrl)?.groupValues?.getOrNull(1)?.toIntOrNull()
                        ?: Qualities.Unknown.value
                    callback(
                        newExtractorLink(
                            source = name,
                            name = if (quality != Qualities.Unknown.value) "$name ${quality}p" else name,
                            url = streamUrl
                        ) {
                            this.referer = "$mainUrl/"
                            this.quality = quality
                            this.headers = mapOf(
                                "User-Agent" to ua,
                                "Referer" to "$mainUrl/",
                                "Range" to "bytes=0-"
                            )
                        }
                    )
                }
        }
    }
}
