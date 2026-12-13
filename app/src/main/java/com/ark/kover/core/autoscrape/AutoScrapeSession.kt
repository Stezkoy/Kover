package com.ark.kover.core.autoscrape

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ark.kover.core.backup.BackupRepository
import com.ark.kover.core.launcher.LauncherAdapter
import com.ark.kover.core.launcher.SwitchableLauncherAdapter
import com.ark.kover.core.library.LibraryRepository
import com.ark.kover.core.matcher.NameNormalizer
import com.ark.kover.core.media.MixImageComposer
import com.ark.kover.core.model.Asset
import com.ark.kover.core.model.Metadata
import com.ark.kover.core.model.Rom
import com.ark.kover.core.network.hasInternet
import com.ark.kover.core.scraper.Scraper
import com.ark.kover.scraper.LibretroThumbnailsScraper
import com.ark.kover.scraper.NeoAssetsScraper
import com.ark.kover.scraper.ScreenScraperScraper
import com.ark.kover.scraper.SteamGridDbScraper
import com.ark.kover.scraper.SteamStoreScraper
import com.ark.kover.ui.common.EsDeSlots
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

private const val MAX_CONSECUTIVE_FAILURES = 5
private const val MIN_MATCH_CONFIDENCE = 0.75f
private val MatchStopWords = setOf("the", "a", "an", "of", "and", "for", "to", "in")
private val NeoStationDescriptionLangs = setOf("en", "es", "fr", "de", "it", "pt")

/**
 * Bulk artwork scraping in an application-wide scope.
 *
 * Only empty artwork slots are filled. The launcher adapter and media folder are
 * captured when the run starts, so switching the launcher later cannot redirect
 * the writes. Searches are sequential and throttled to keep scraper quotas sane.
 */
@Singleton
class AutoScrapeSession @Inject constructor(
    @ApplicationContext private val context: Context,
    private val launchers: SwitchableLauncherAdapter,
    private val httpClient: OkHttpClient,
    private val neoAssets: NeoAssetsScraper,
    private val steamGridDb: SteamGridDbScraper,
    private val libretro: LibretroThumbnailsScraper,
    private val steamStore: SteamStoreScraper,
    private val screenScraper: ScreenScraperScraper,
    private val normalizer: NameNormalizer,
    private val backups: BackupRepository,
    private val library: LibraryRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    private val allScrapers: List<Scraper> = listOf(
        neoAssets, screenScraper, steamGridDb, libretro, steamStore,
    )

    var isRunning by mutableStateOf(false)
        private set
    var isStopping by mutableStateOf(false)
        private set
    var finished by mutableStateOf(false)
        private set
    var cancelled by mutableStateOf(false)
        private set
    var total by mutableStateOf(0)
        private set
    var processed by mutableStateOf(0)
        private set
    var gamesUpdated by mutableStateOf(0)
        private set
    var assetsWritten by mutableStateOf(0)
        private set
    var metadataUpdated by mutableStateOf(0)
        private set
    var skippedFilled by mutableStateOf(0)
        private set
    var skippedNoMatch by mutableStateOf(0)
        private set
    var failedGames by mutableStateOf(0)
        private set
    var failedAssets by mutableStateOf(0)
        private set
    var currentGame by mutableStateOf("")
        private set
    var networkError by mutableStateOf(false)
        private set
    var providerError by mutableStateOf(false)
        private set
    var quotaError by mutableStateOf(false)
        private set

    private fun scraper(id: String): Scraper? = allScrapers.firstOrNull { it.id == id }

    fun start(
        launcherType: String,
        launcherDirUri: Uri,
        roms: List<Rom>,
        sourceIds: List<String>,
        slots: Set<String>,
        metadata: Boolean,
        overwrite: Boolean,
        descriptionLang: String,
    ) {
        if (isRunning) return
        val snapshot = roms.toList()
        val selectedSlots = slots.toSet()
        val sources = sourceIds.distinct().mapNotNull(::scraper)

        total = snapshot.size
        processed = 0
        gamesUpdated = 0
        assetsWritten = 0
        metadataUpdated = 0
        skippedFilled = 0
        skippedNoMatch = 0
        failedGames = 0
        failedAssets = 0
        currentGame = ""
        cancelled = false
        finished = false
        isStopping = false
        networkError = false
        providerError = false
        quotaError = false

        if (snapshot.isEmpty() || (selectedSlots.isEmpty() && !metadata) || sources.isEmpty()) {
            finished = true
            return
        }
        if (!context.hasInternet()) {
            networkError = true
            finished = true
            return
        }

        val launcher = launchers.adapterFor(launcherType)
        val resolver = context.contentResolver
        isRunning = true

        job = scope.launch {
            var wasCancelled = false
            var consecutiveFailures = 0
            var neoDelayMs = 350L
            try {
                var activeSources = sources
                if (sources.any { it.id == "neoassets" }) {
                    val account = withContext(Dispatchers.IO) {
                        runCatching { neoAssets.accountInfo() }.getOrNull()
                    }
                    neoDelayMs = if (
                        account?.subject?.equals("guest", ignoreCase = true) == true
                    ) 2100L else 350L
                    val remaining = account?.remaining
                    if (remaining != null && remaining <= 0) {
                        activeSources = activeSources.filter { it.id != "neoassets" }
                        if (activeSources.isEmpty()) {
                            quotaError = true
                            return@launch
                        }
                    }
                }

                run@ for ((system, systemRoms) in snapshot.groupBy { it.system }) {
                    val kinds = EsDeSlots.kindsFor(launcherType, system)
                        .filter { it in selectedSlots }
                    if (kinds.isEmpty() && !metadata) {
                        skippedFilled += systemRoms.size
                        processed += systemRoms.size
                        continue
                    }

                    // One batch read per system: parsing gamelist.xml once instead of per game.
                    val systemMetadata = if (metadata) {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                launcher.readMetadataForSystem(
                                    resolver,
                                    launcherDirUri,
                                    system,
                                    systemRoms,
                                )
                            }.getOrDefault(emptyMap())
                        }
                    } else {
                        emptyMap()
                    }

                    for (rom in systemRoms) {
                        ensureActive()
                        currentGame = rom.name

                        val existing = withContext(Dispatchers.IO) {
                            runCatching {
                                launcher.readAssets(
                                    resolver,
                                    launcherDirUri,
                                    system,
                                    rom.name,
                                )
                            }.getOrDefault(emptyMap())
                        }
                        val artKinds = if (overwrite) {
                            kinds.filter { it != "miximages" }
                        } else {
                            kinds.filter { it != "miximages" && existing[it].isNullOrEmpty() }
                        }
                        val currentMeta = systemMetadata[rom.relativePath] ?: Metadata()
                        val targetDescLang = if (launcherType == "neostation") {
                            descriptionLang.lowercase().takeIf {
                                it in NeoStationDescriptionLangs
                            } ?: "en"
                        } else {
                            ""
                        }
                        val currentDesc = if (launcherType == "neostation") {
                            currentMeta.descByLang[targetDescLang].orEmpty().ifBlank {
                                if (targetDescLang == "en") currentMeta.desc else ""
                            }
                        } else {
                            currentMeta.desc
                        }
                        val needsMetadata = metadata &&
                            (overwrite || metadataHasEmpty(currentMeta, currentDesc))
                        val mixRequested = "miximages" in kinds
                        val mixMissing = mixRequested &&
                            (overwrite || existing["miximages"].isNullOrEmpty())
                        val needsScrape = artKinds.isNotEmpty() || needsMetadata

                        if (!needsScrape && !mixMissing) {
                            skippedFilled++
                            processed++
                            continue
                        }

                        val available = linkedMapOf<String, Asset>()
                        var bestMetadata: Metadata? = null
                        var requestFailed = false

                        if (needsScrape) {
                            for (source in activeSources) {
                                if (!source.supportsSystem(system)) continue
                                try {
                                    val candidates = withContext(Dispatchers.IO) {
                                        source.searchCandidates(system, rom.name, null)
                                    }
                                    if (source.id == "neoassets") delay(neoDelayMs)
                                    val candidate = candidates.firstOrNull {
                                        it.confidence >= MIN_MATCH_CONFIDENCE &&
                                            namesMatch(rom.name, it.name)
                                    } ?: continue
                                    val result = withContext(Dispatchers.IO) {
                                        source.fetchFor(system, candidate.id)
                                    }
                                    if (source.id == "screenscraper") delay(250)
                                    if (result != null) {
                                        if (bestMetadata == null &&
                                            hasAnyMetadata(result.metadata)
                                        ) {
                                            bestMetadata = result.metadata
                                        }
                                        result.assets.forEach { asset ->
                                            if (asset.kind in artKinds &&
                                                asset.url.isNotBlank()
                                            ) {
                                                available.putIfAbsent(asset.kind, asset)
                                            }
                                        }
                                    }
                                    val allArt = artKinds.all { available.containsKey(it) }
                                    val metaReady = !needsMetadata || bestMetadata != null
                                    if (allArt && metaReady) break
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    requestFailed = true
                                    android.util.Log.e(
                                        "AutoScrape",
                                        "${source.id} failed for ${rom.relativePath}",
                                        e,
                                    )
                                }
                            }
                        }

                        val hadSourceData = available.isNotEmpty() || bestMetadata != null
                        var written = 0
                        for (kind in artKinds) {
                            val asset = available[kind] ?: continue
                            ensureActive()
                            val bytes = withContext(Dispatchers.IO) { download(asset) }
                            if (bytes == null) {
                                failedAssets++
                                continue
                            }
                            val ok = withContext(Dispatchers.IO) {
                                try {
                                    launcher.writeAsset(
                                        resolver,
                                        launcherDirUri,
                                        system,
                                        rom.name,
                                        kind,
                                        asset,
                                        bytes,
                                    )
                                    true
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    android.util.Log.e(
                                        "AutoScrape",
                                        "write failed for ${rom.relativePath}/$kind",
                                        e,
                                    )
                                    false
                                }
                            }
                            if (ok) written++ else failedAssets++
                        }

                        var metadataChanged = false
                        val sourceMetadata = bestMetadata
                        if (needsMetadata && sourceMetadata != null) {
                            val merged = mergeMetadata(
                                currentMeta,
                                sourceMetadata,
                                overwrite,
                                perLanguage = launcherType == "neostation",
                                descriptionLang = descriptionLang,
                            )
                            if (merged != null) {
                                val updated = merged.metadata
                                val writeLang = if (merged.descChanged) descriptionLang else ""
                                val ok = withContext(Dispatchers.IO) {
                                    runCatching {
                                        backups.saveMetadataBackup(
                                            resolver,
                                            launcherDirUri,
                                            system,
                                            rom.relativePath,
                                            currentMeta,
                                            updated,
                                        )
                                    }
                                    try {
                                        launcher.writeMetadata(
                                            resolver,
                                            launcherDirUri,
                                            system,
                                            rom.relativePath,
                                            updated,
                                            writeLang,
                                        )
                                        true
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        android.util.Log.e(
                                            "AutoScrape",
                                            "metadata write failed for ${rom.relativePath}",
                                            e,
                                        )
                                        false
                                    }
                                }
                                if (ok) metadataChanged = true
                            }
                        }

                        if (mixMissing) {
                            val mixBytes = composeMixImage(
                                launcher,
                                resolver,
                                launcherDirUri,
                                system,
                                rom.name,
                            )
                            if (mixBytes != null) {
                                val ok = withContext(Dispatchers.IO) {
                                    try {
                                        launcher.writeAsset(
                                            resolver,
                                            launcherDirUri,
                                            system,
                                            rom.name,
                                            "miximages",
                                            Asset(
                                                kind = "miximages",
                                                url = "miximage.png",
                                                mime = "image/png",
                                            ),
                                            mixBytes,
                                        )
                                        true
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        android.util.Log.e(
                                            "AutoScrape",
                                            "miximage write failed for ${rom.relativePath}",
                                            e,
                                        )
                                        false
                                    }
                                }
                                if (ok) written++ else failedAssets++
                            }
                        }

                        if (written > 0) library.invalidateCovers()

                        if (written > 0 || metadataChanged) {
                            gamesUpdated++
                            assetsWritten += written
                            if (metadataChanged) metadataUpdated++
                            consecutiveFailures = 0
                        } else if (!hadSourceData && !mixMissing) {
                            skippedNoMatch++
                            consecutiveFailures = if (requestFailed) {
                                consecutiveFailures + 1
                            } else {
                                0
                            }
                        } else if (available.isNotEmpty()) {
                            failedGames++
                        } else {
                            skippedNoMatch++
                        }
                        processed++

                        if (!context.hasInternet()) {
                            networkError = true
                            break@run
                        }
                        if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                            providerError = true
                            break@run
                        }
                        delay(250)
                    }
                }
            } catch (e: CancellationException) {
                wasCancelled = true
            } catch (e: Exception) {
                android.util.Log.e("AutoScrape", "run failed", e)
            } finally {
                withContext(NonCancellable) {
                    cancelled = wasCancelled
                    finished = true
                    isRunning = false
                    isStopping = false
                    currentGame = ""
                }
            }
        }
    }

    fun cancel() {
        if (!isRunning || isStopping) return
        isStopping = true
        job?.cancel()
    }

    fun clearReport() {
        if (isRunning) return
        finished = false
        cancelled = false
        total = 0
        processed = 0
        gamesUpdated = 0
        assetsWritten = 0
        metadataUpdated = 0
        skippedFilled = 0
        skippedNoMatch = 0
        failedGames = 0
        failedAssets = 0
        currentGame = ""
        networkError = false
        providerError = false
        quotaError = false
    }

    private fun download(asset: Asset): ByteArray? = try {
        if (asset.url.startsWith("http://") || asset.url.startsWith("https://")) {
            httpClient.newCall(Request.Builder().url(asset.url).build()).execute().use { response ->
                if (response.isSuccessful) response.body?.bytes() else null
            }
        } else {
            File(asset.url).takeIf { it.exists() }?.readBytes()
        }
    } catch (e: Exception) {
        android.util.Log.e("AutoScrape", "download failed: ${asset.url}", e)
        null
    }

    private fun hasAnyMetadata(meta: Metadata): Boolean =
        meta.name.isNotBlank() || meta.desc.isNotBlank() ||
            meta.developer.isNotBlank() || meta.publisher.isNotBlank() ||
            meta.genre.isNotBlank() || meta.players.isNotBlank() ||
            meta.releaseDate.isNotBlank() || meta.rating > 0f

    private fun metadataHasEmpty(meta: Metadata, desc: String = meta.desc): Boolean =
        meta.name.isBlank() || desc.isBlank() ||
            meta.developer.isBlank() || meta.publisher.isBlank() ||
            meta.genre.isBlank() || meta.players.isBlank() ||
            meta.releaseDate.isBlank() || meta.rating <= 0f

    private data class MetadataMerge(val metadata: Metadata, val descChanged: Boolean)

    private fun mergeMetadata(
        current: Metadata,
        source: Metadata,
        overwrite: Boolean,
        perLanguage: Boolean,
        descriptionLang: String,
    ): MetadataMerge? {
        fun pick(cur: String, incoming: String): String = when {
            incoming.isBlank() -> cur
            overwrite -> incoming
            cur.isBlank() -> incoming
            else -> cur
        }
        val targetLang = if (perLanguage) {
            descriptionLang.lowercase().takeIf { it in NeoStationDescriptionLangs } ?: "en"
        } else {
            "en"
        }
        val requestedLang = descriptionLang.lowercase()
        val localized = source.descByLang[requestedLang]?.takeIf { it.isNotBlank() }
        val incomingDesc = when {
            localized != null -> localized
            perLanguage &&
                requestedLang in NeoStationDescriptionLangs &&
                requestedLang != "en" -> ""
            else -> source.desc
        }
        val currentDesc = if (perLanguage) {
            current.descByLang[targetLang].orEmpty().ifBlank {
                if (targetLang == "en") current.desc else ""
            }
        } else {
            current.desc
        }
        val descChanged = when {
            incomingDesc.isBlank() -> false
            overwrite -> true
            currentDesc.isBlank() -> true
            else -> false
        }
        val rating = when {
            source.rating <= 0f -> current.rating
            overwrite -> source.rating
            current.rating <= 0f -> source.rating
            else -> current.rating
        }
        val merged = current.copy(
            name = pick(current.name, source.name),
            desc = if (descChanged) incomingDesc else current.desc,
            rating = rating,
            releaseDate = pick(current.releaseDate, source.releaseDate),
            developer = pick(current.developer, source.developer),
            publisher = pick(current.publisher, source.publisher),
            genre = pick(current.genre, source.genre),
            players = pick(current.players, source.players),
        )
        val otherChanged = merged.name != current.name ||
            merged.rating != current.rating ||
            merged.releaseDate != current.releaseDate ||
            merged.developer != current.developer ||
            merged.publisher != current.publisher ||
            merged.genre != current.genre ||
            merged.players != current.players
        if (!descChanged && !otherChanged) return null
        return MetadataMerge(merged, descChanged)
    }

    /** Builds a miximage from the files that are already on disk for this game. */
    private suspend fun composeMixImage(
        launcher: LauncherAdapter,
        resolver: ContentResolver,
        launcherDirUri: Uri,
        system: String,
        gameName: String,
    ): ByteArray? {
        val assets = withContext(Dispatchers.IO) {
            runCatching {
                launcher.readAssets(resolver, launcherDirUri, system, gameName)
            }.getOrDefault(emptyMap())
        }
        fun local(kind: String): File? = assets[kind]?.firstOrNull()?.url
            ?.takeUnless { it.startsWith("http://") || it.startsWith("https://") }
            ?.let(::File)
            ?.takeIf { it.isFile }

        val screenshot = local("screenshots") ?: return null
        val box3d = local("3dboxes")
        val sources = MixImageComposer.Sources(
            screenshot = screenshot,
            marquee = local("marquees"),
            box = box3d ?: local("covers"),
            boxIs3D = box3d != null,
            media = local("physicalmedia"),
        )
        return withContext(Dispatchers.Default) { MixImageComposer.compose(sources) }
    }

    /** Rejects unrelated search hits: the shared words must cover most of the shorter name. */
    private fun namesMatch(romName: String, candidateName: String): Boolean {
        val left = normalizer.normalize(romName)
        val right = normalizer.normalize(candidateName)
        if (left.equals(right, ignoreCase = true)) return true
        val leftTokens = tokens(left)
        val rightTokens = tokens(right)
        if (leftTokens.isEmpty() || rightTokens.isEmpty()) return false
        val overlap = leftTokens.count { it in rightTokens }
        val smaller = minOf(leftTokens.size, rightTokens.size)
        return smaller > 0 && overlap.toFloat() / smaller >= 0.6f
    }

    private fun tokens(value: String): Set<String> = value
        .lowercase(Locale.ROOT)
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.isNotBlank() && it !in MatchStopWords }
        .toSet()
}
