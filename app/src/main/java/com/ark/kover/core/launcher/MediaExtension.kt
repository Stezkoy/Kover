package com.ark.kover.core.launcher

import com.ark.kover.core.model.Asset

/**
 * Picks a media file extension. Scraper URLs sometimes end with an API suffix
 * (`.php`) instead of the real format, so only known media suffixes are trusted.
 */
internal object MediaExtension {
    private val known = setOf(
        "png", "jpg", "jpeg", "webp", "gif", "bmp",
        "mp4", "webm", "pdf", "zip", "7z",
    )

    fun forAsset(asset: Asset, fromMime: (String) -> String): String {
        val fromUrl = asset.url.substringAfterLast('/').substringAfterLast('.', "")
            .substringBefore('?').lowercase()
        return if (fromUrl in known) fromUrl else fromMime(asset.mime)
    }
}
