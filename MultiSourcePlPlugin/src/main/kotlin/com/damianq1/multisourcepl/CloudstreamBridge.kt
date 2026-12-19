package com.damianq1.multisourcepl

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.utils.*
import com.damianq1.multisourcepl.extractors.SecVideo1Extractor
import com.damianq1.multisourcepl.extractors.VidneoExtractor
import com.damianq1.multisourcepl.providers.ObejrzyjToProvider
import com.damianq1.multisourcepl.providers.SerialeVipProvider

@CloudstreamPlugin
class MultiSourcePlCloudstreamPlugin : Plugin() {
    override fun load(context: android.content.Context) {
        registerMainAPI(SerialeVipCsApi())
        registerMainAPI(ObejrzyjToCsApi())
        registerExtractorAPI(SecVideo1CsExtractor())
        registerExtractorAPI(VidneoCsExtractor())
    }
}

class SerialeVipCsApi : MainAPI() {
    private val core = SerialeVipProvider()
    override var mainUrl = core.mainUrl
    override var name = "Seriale.vip"
    override var lang = "pl"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.TvSeries, TvType.Movie)

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val doc = app.get(mainUrl).document
        val items = doc.select("a[href*='/serials/'], a[href*='/movies/']").mapNotNull { el ->
            val href = el.attr("absUrl").ifBlank { return@mapNotNull null }
            val title = el.attr("title").ifBlank { el.text() }.trim()
            if (title.isBlank()) return@mapNotNull null
            newTvSeriesSearchResponse(title, href, TvType.TvSeries)
        }.distinctBy { it.url }
        return newHomePageResponse(HomePageList(request.name.ifBlank { "Seriale.vip" }, items))
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url).document
        val title = doc.selectFirst("h1")?.text()?.trim() ?: "Seriale.vip"
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val newsId = core.extractNewsId(url)
        val embeds = if (newsId != null) {
            val raw = app.get(core.playlistUrl(newsId), referer = url).text
            core.parseEmbeds(raw)
        } else {
            emptyList()
        }
        val episodes = embeds.mapIndexed { idx, embed ->
            newEpisode("$url#$embed") {
                name = "Źródło ${idx + 1}"
                episode = idx + 1
            }
        }
        return if (episodes.isNotEmpty()) {
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) { posterUrl = poster }
        } else {
            newMovieLoadResponse(title, url, TvType.Movie, url) { posterUrl = poster }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val embed = data.substringAfter("#", "")
        if (embed.isBlank()) return false
        return loadExtractor(embed, mainUrl, subtitleCallback, callback)
    }
}

class ObejrzyjToCsApi : MainAPI() {
    private val core = ObejrzyjToProvider()
    override var mainUrl = core.mainUrl
    override var name = "Obejrzyj.to"
    override var lang = "pl"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val doc = app.get(mainUrl).document
        val items = doc.select("a[href*='/watch/'], a[href*='/titles/']").mapNotNull { el ->
            val href = el.attr("absUrl").ifBlank { return@mapNotNull null }
            val title = el.attr("title").ifBlank { el.text() }.trim()
            if (title.isBlank()) return@mapNotNull null
            newMovieSearchResponse(title, href, TvType.Movie)
        }.distinctBy { it.url }
        return newHomePageResponse(HomePageList(request.name.ifBlank { "Obejrzyj.to" }, items))
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url).document
        val title = doc.selectFirst("h1, title")?.text()?.trim() ?: "Obejrzyj.to"
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val embeds = core.extractEmbedsFromHtml(doc.outerHtml())
        return newMovieLoadResponse(title, url, TvType.Movie, embeds.joinToString("|")) {
            posterUrl = poster
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val embeds = data.split("|").filter { it.isNotBlank() }
        embeds.forEach { embed ->
            loadExtractor(embed, "$mainUrl/", subtitleCallback, callback)
        }
        return embeds.isNotEmpty()
    }
}

class SecVideo1CsExtractor : ExtractorApi() {
    private val core = SecVideo1Extractor()
    override var name = core.name
    override var mainUrl = core.mainUrl
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        core.extract(url, referer ?: "$mainUrl/").forEach { (streamUrl, headers) ->
            callback(
                newExtractorLink(name, "$name MP4", streamUrl, ExtractorLinkType.VIDEO) {
                    this.referer = headers["Referer"] ?: "$mainUrl/"
                    this.headers = headers
                    this.quality = Qualities.P360.value
                }
            )
        }
    }
}

class VidneoCsExtractor : ExtractorApi() {
    private val core = VidneoExtractor()
    override var name = core.name
    override var mainUrl = core.mainUrl
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        core.extract(url, referer ?: "https://obejrzyj.to/").forEach { (streamUrl, headers) ->
            callback(
                newExtractorLink(name, "$name HLS", streamUrl, ExtractorLinkType.M3U8) {
                    this.referer = headers["Referer"] ?: url
                    this.headers = headers
                    this.quality = Qualities.Unknown.value
                }
            )
        }
    }
}
