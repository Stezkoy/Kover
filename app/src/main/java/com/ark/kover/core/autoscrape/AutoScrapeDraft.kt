package com.ark.kover.core.autoscrape

import javax.inject.Inject
import javax.inject.Singleton

/** Keeps the auto-scrape selection while the screen is left and reopened. */
@Singleton
class AutoScrapeDraft @Inject constructor() {
    var launcher: String? = null
    var selectedSystems: Set<String> = emptySet()
    var sourceId: String = ""
    var fallback: Boolean = false
    var slots: Set<String> = emptySet()
    var metadata: Boolean = true
    var overwrite: Boolean = false
    var descriptionLang: String = ""
}
