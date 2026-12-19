package com.example.airouter.bajeczki24

object RedirectGuard {
    private const val PRIMARY_HOST = "bajeczki24.pl"
    private val blockedTokens = listOf(
        "doubleclick", "googlesyndication", "adservice", "popads", "popcash",
        "propeller", "juicyads", "exoclick", "trafficjunky", "histats",
        "googletagmanager", "yllix", "hilltopads", "adsterra", "mgid"
    )

    fun isAdOrTracker(url: String): Boolean {
        val lower = url.lowercase()
        return blockedTokens.any { lower.contains(it) }
    }

    fun isAllowedHop(url: String, allowExternalPlayer: Boolean = false): Boolean {
        if (url.isBlank() || isAdOrTracker(url)) return false
        val targetHost = url.substringAfter("://", "").substringBefore("/").substringBefore(":").lowercase()
        if (targetHost.isBlank()) return false
        if (targetHost == PRIMARY_HOST || targetHost.endsWith(".$PRIMARY_HOST")) return true
        return allowExternalPlayer
    }
}
