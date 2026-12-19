package com.damianq1.multisourcepl

object EmbedRouter {
    private val blockedHosts = listOf(
        "doubleclick.net",
        "googletagmanager.com",
        "yandex.ru/ads",
        "bidster.net",
        "adpod.in",
        "mc.yandex.ru"
    )

    fun normalizeUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        return if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
    }

    fun isBlocked(url: String): Boolean =
        blockedHosts.any { url.contains(it, ignoreCase = true) }

    fun defaultHeaders(referer: String): Map<String, String> = mapOf(
        "User-Agent" to "Mozilla/5.0 (Android 17; Mobile; rv:161.0) Gecko/161.0 Firefox/161.0",
        "Accept-Language" to "pl-PL",
        "Referer" to referer
    )
}
