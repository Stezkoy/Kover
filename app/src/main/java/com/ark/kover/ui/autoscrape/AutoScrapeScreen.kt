package com.ark.kover.ui.autoscrape

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ark.kover.R
import com.ark.kover.core.autoscrape.AutoScrapeDraft
import com.ark.kover.core.autoscrape.AutoScrapeSession
import com.ark.kover.core.launcher.SwitchableLauncherAdapter
import com.ark.kover.core.library.LibraryRepository
import com.ark.kover.core.library.SystemArtRepository
import com.ark.kover.core.scraper.Scraper
import com.ark.kover.core.settings.AppSettings
import com.ark.kover.core.settings.SettingsRepository
import com.ark.kover.core.settings.launcherDirUri
import com.ark.kover.core.settings.launcherLabel
import com.ark.kover.scraper.LibretroThumbnailsScraper
import com.ark.kover.scraper.NeoAssetsScraper
import com.ark.kover.scraper.ScreenScraperScraper
import com.ark.kover.scraper.SteamGridDbScraper
import com.ark.kover.scraper.SteamStoreScraper
import com.ark.kover.ui.common.EsDeSlots
import com.ark.kover.ui.common.slotLabel
import com.ark.kover.ui.components.ActionRow
import com.ark.kover.ui.components.AppScaffold
import com.ark.kover.ui.components.EmptyState
import com.ark.kover.ui.components.FocusableCard
import com.ark.kover.ui.components.KoverButton
import com.ark.kover.ui.components.KoverChip
import com.ark.kover.ui.components.KoverTab
import com.ark.kover.ui.components.PlatformTile
import com.ark.kover.ui.components.SectionTitle
import com.ark.kover.ui.components.rememberInitialFocus
import com.ark.kover.ui.theme.Dimens
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject

private val DefaultAutoScrapeSlots = setOf("covers", "fanart", "screenshots", "marquees")

/** Languages NeoAssets can provide descriptions in. */
private val NeoAssetsDescriptionLanguages = listOf(
    "ru", "en", "de", "es", "fr", "it", "pt", "ja", "ko", "zh",
)

/** ScreenScraper's synopsis is available in these languages. */
private val ScreenScraperDescriptionLanguages = listOf(
    "en", "fr", "de", "es", "it", "pt",
)

private fun descriptionLanguagesFor(id: String?): List<String> = when (id) {
    "neoassets" -> NeoAssetsDescriptionLanguages
    "screenscraper" -> ScreenScraperDescriptionLanguages
    else -> emptyList()
}

private fun localizedDescriptionSource(id: String?): Boolean =
    descriptionLanguagesFor(id).isNotEmpty()

@HiltViewModel
class AutoScrapeViewModel @Inject constructor(
    val repo: LibraryRepository,
    private val settingsRepo: SettingsRepository,
    private val launchers: SwitchableLauncherAdapter,
    private val neoAssets: NeoAssetsScraper,
    private val steamGridDb: SteamGridDbScraper,
    private val libretro: LibretroThumbnailsScraper,
    private val steamStore: SteamStoreScraper,
    private val screenScraper: ScreenScraperScraper,
    private val draft: AutoScrapeDraft,
    val artRepo: SystemArtRepository,
    val session: AutoScrapeSession,
) : ViewModel() {
    val settings = settingsRepo.settings

    private val allScrapers: List<Scraper> = listOf(
        neoAssets, screenScraper, steamGridDb, libretro, steamStore,
    )
    private var enabledIds by mutableStateOf(
        setOf("neoassets", "steamgriddb", "libretro", "steam", "screenscraper"),
    )
    val scrapers: List<Scraper> get() = allScrapers.filter { it.id in enabledIds }

    var selectedSystems by mutableStateOf<Set<String>>(emptySet())
        private set
    var sourceId by mutableStateOf("")
        private set
    var fallback by mutableStateOf(false)
        private set
    var metadataEnabled by mutableStateOf(true)
        private set
    var overwrite by mutableStateOf(false)
        private set
    var descriptionLang by mutableStateOf("en")
        private set
    var selectedSlots by mutableStateOf(DefaultAutoScrapeSlots)
        private set
    var isLoading by mutableStateOf(false)
        private set

    val source: Scraper?
        get() = scrapers.firstOrNull { it.id == sourceId } ?: scrapers.firstOrNull()

    private var resolver: ContentResolver? = null
    private var dirUri: Uri? = null
    private var launcherType = "es-de"
    private var loadedFor: String? = null
    private var languageLoaded = false

    init {
        viewModelScope.launch {
            artRepo.ensureLoaded()
        }
        viewModelScope.launch {
            settings.collect { s ->
                enabledIds = s.activeScrapers.split(',')
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .toSet()
                if (scrapers.none { it.id == sourceId }) {
                    sourceId = scrapers.firstOrNull()?.id.orEmpty()
                }
                if (!languageLoaded) {
                    languageLoaded = true
                    if (draft.descriptionLang.isBlank()) {
                        draft.descriptionLang = s.translateTarget.ifBlank { "en" }
                    }
                    descriptionLang = draft.descriptionLang
                }
                normalizeDescriptionLang()
            }
        }
    }

    /** Restores the library for the active launcher (cache first, scan only when stale). */
    fun ensureLibrary(
        context: Context,
        romDirUri: String,
        launcherDirUri: String,
        launcher: String,
    ) {
        launcherType = launcher
        resolver = context.contentResolver
        dirUri = launcherDirUri.takeIf { it.isNotBlank() }?.let(Uri::parse)
        if (draft.launcher != launcher) {
            draft.launcher = launcher
            draft.selectedSystems = emptySet()
            draft.sourceId = ""
            draft.slots = defaultSlots(launcher, emptySet())
            draft.fallback = false
            draft.metadata = true
            draft.overwrite = false
            if (!session.isRunning) session.clearReport()
        }
        if (selectedSystems != draft.selectedSystems) selectedSystems = draft.selectedSystems
        if (fallback != draft.fallback) fallback = draft.fallback
        metadataEnabled = draft.metadata
        overwrite = draft.overwrite
        if (selectedSlots != draft.slots && draft.slots.isNotEmpty()) {
            selectedSlots = draft.slots
        }
        if (draft.sourceId.isNotBlank() && sourceId != draft.sourceId) {
            sourceId = draft.sourceId
        }
        if (draft.descriptionLang.isNotBlank() && descriptionLang != draft.descriptionLang) {
            descriptionLang = draft.descriptionLang
        }
        normalizeDescriptionLang()
        if (romDirUri.isBlank()) return
        if (loadedFor == launcher && repo.hasData) {
            normalizeSlots()
            return
        }
        loadedFor = launcher
        viewModelScope.launch {
            repo.clear()
            isLoading = true
            val cached = repo.loadCache(romDirUri, launcher)
            val stale = System.currentTimeMillis() - repo.lastScanAt > 24L * 60 * 60 * 1000
            if (!cached || stale) {
                withContext(Dispatchers.IO) {
                    repo.scan(context.contentResolver, Uri.parse(romDirUri))
                }
            }
            isLoading = false
            normalizeSlots()
        }
    }

    fun setLauncher(type: String) {
        if (session.isRunning || type == launcherType) return
        session.clearReport()
        draft.launcher = type
        draft.selectedSystems = emptySet()
        draft.sourceId = ""
        draft.slots = defaultSlots(type, emptySet())
        draft.fallback = false
        draft.metadata = true
        draft.overwrite = false
        selectedSystems = emptySet()
        selectedSlots = draft.slots
        fallback = false
        metadataEnabled = true
        overwrite = false
        sourceId = ""
        loadedFor = null
        viewModelScope.launch {
            settingsRepo.update { it.copy(launcherType = type) }
            repo.clearCovers()
        }
    }

    fun chooseSource(id: String) {
        if (session.isRunning) return
        sourceId = id
        draft.sourceId = id
        normalizeDescriptionLang()
        session.clearReport()
    }

    fun toggleFallback() {
        if (session.isRunning) return
        fallback = !fallback
        draft.fallback = fallback
        session.clearReport()
    }

    fun toggleMetadata() {
        if (session.isRunning) return
        metadataEnabled = !metadataEnabled
        draft.metadata = metadataEnabled
        session.clearReport()
    }

    fun toggleOverwrite() {
        if (session.isRunning) return
        overwrite = !overwrite
        draft.overwrite = overwrite
        session.clearReport()
    }

    fun chooseDescriptionLang(code: String) {
        if (session.isRunning) return
        descriptionLang = code
        draft.descriptionLang = code
        session.clearReport()
    }

    fun toggleSystem(id: String) {
        if (session.isRunning) return
        selectedSystems = if (id in selectedSystems) {
            selectedSystems - id
        } else {
            selectedSystems + id
        }
        draft.selectedSystems = selectedSystems
        normalizeSlots()
        session.clearReport()
    }

    fun toggleAllPlatforms(ids: List<String>) {
        if (session.isRunning) return
        selectedSystems = if (ids.isNotEmpty() && selectedSystems.size == ids.size) {
            emptySet()
        } else {
            ids.toSet()
        }
        draft.selectedSystems = selectedSystems
        normalizeSlots()
        session.clearReport()
    }

    fun toggleSlot(kind: String) {
        if (session.isRunning) return
        selectedSlots = if (kind in selectedSlots) selectedSlots - kind else selectedSlots + kind
        draft.slots = selectedSlots
        session.clearReport()
    }

    fun availableSlots(): List<String> {
        val systems = if (selectedSystems.isEmpty()) listOf<String?>(null)
        else selectedSystems.toList()
        return systems.flatMap { EsDeSlots.kindsFor(launcherType, it) }.distinct()
    }

    fun start() {
        val dir = dirUri ?: return
        val primary = source ?: return
        if (selectedSystems.isEmpty()) return
        if (selectedSlots.isEmpty() && !metadataEnabled) return
        val roms = selectedSystems.sorted().flatMap { repo.roms(it) }
        if (roms.isEmpty()) return
        val sources = buildList {
            add(primary.id)
            if (fallback) {
                addAll(scrapers.filter { it.id != primary.id }.map { it.id })
            }
        }
        session.start(
            launcherType,
            dir,
            roms,
            sources,
            selectedSlots,
            metadataEnabled,
            overwrite,
            if (primary.id == "neoassets" || primary.id == "screenscraper") {
                descriptionLang
            } else {
                ""
            },
        )
    }

    private fun defaultSlots(launcher: String, systems: Set<String>): Set<String> {
        val keys = if (systems.isEmpty()) listOf<String?>(null) else systems.toList()
        val supported = keys.flatMap { EsDeSlots.kindsFor(launcher, it) }.toSet()
        val defaults = DefaultAutoScrapeSlots.filter { it in supported }.toSet()
        return if (defaults.isNotEmpty()) defaults else supported.take(4).toSet()
    }

    private fun normalizeDescriptionLang() {
        val available = descriptionLanguagesFor(source?.id)
        if (available.isNotEmpty() && descriptionLang !in available) {
            descriptionLang = available.first()
            draft.descriptionLang = descriptionLang
        }
    }

    private fun normalizeSlots() {
        val available = availableSlots()
        if (available.isEmpty()) {
            selectedSlots = emptySet()
        } else {
            val kept = selectedSlots.intersect(available.toSet())
            selectedSlots = kept.ifEmpty {
                defaultSlots(launcherType, selectedSystems).intersect(available.toSet())
            }
        }
        draft.slots = selectedSlots
    }
}

@Composable
fun AutoScrapeScreen(
    onTabSelected: (KoverTab) -> Unit,
    onBack: () -> Unit,
    viewModel: AutoScrapeViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
    val repo = viewModel.repo
    val session = viewModel.session
    val firstFocus = rememberInitialFocus()
    val launcher = settings.launcherType
    val romDirUri = settings.romDirUri
    val launcherDir = settings.launcherDirUri
    var confirm by remember { mutableStateOf(false) }

    LaunchedEffect(romDirUri, launcherDir, launcher) {
        viewModel.ensureLibrary(context, romDirUri, launcherDir, launcher)
    }

    val platforms = repo.systems.filter { system ->
        system.romCount > 0 && when (launcher) {
            "neostation", "custom" -> true
            else -> system.id !in EsDeSlots.nonRomSystems
        }
    }
    val games = viewModel.selectedSystems.sumOf { repo.romsBySystem[it]?.size ?: 0 }
    val slots = viewModel.availableSlots()
    val source = viewModel.source

    AppScaffold(
        selectedTab = KoverTab.AutoScrape,
        onTabSelected = onTabSelected,
        breadcrumbs = listOf(settings.launcherLabel, stringResource(R.string.autoscrape_title)),
        onBack = onBack,
    ) {
        if (romDirUri.isBlank()) {
            EmptyState(
                title = stringResource(R.string.library_no_folder_title),
                body = stringResource(R.string.library_no_folder_body),
                action = {
                    ActionRow(
                        title = stringResource(R.string.library_open_settings),
                        onClick = { onTabSelected(KoverTab.Settings) },
                    )
                },
            )
            return@AppScaffold
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.Gap4),
        ) {
            KoverChip(
                label = "ES-DE",
                selected = launcher == "es-de",
                enabled = !session.isRunning,
                focusRequester = firstFocus,
                onClick = { viewModel.setLauncher("es-de") },
            )
            KoverChip(
                label = "NeoStation",
                selected = launcher == "neostation",
                enabled = !session.isRunning,
                onClick = { viewModel.setLauncher("neostation") },
            )
            KoverChip(
                label = "Custom",
                selected = launcher == "custom",
                enabled = !session.isRunning,
                onClick = { viewModel.setLauncher("custom") },
            )
        }

        if (launcherDir.isBlank()) {
            EmptyState(
                title = stringResource(R.string.autoscrape_title),
                body = stringResource(R.string.roms_no_launcher, settings.launcherLabel),
                action = {
                    ActionRow(
                        title = stringResource(R.string.roms_open_launchers),
                        onClick = { onTabSelected(KoverTab.Launcher) },
                    )
                },
            )
            return@AppScaffold
        }

        if (viewModel.scrapers.isEmpty()) {
            EmptyState(
                title = stringResource(R.string.autoscrape_title),
                body = stringResource(R.string.scrapers_none_enabled),
                action = {
                    ActionRow(
                        title = stringResource(R.string.nav_scrapers),
                        onClick = { onTabSelected(KoverTab.Scrapers) },
                    )
                },
            )
            return@AppScaffold
        }

        SectionTitle(text = stringResource(R.string.autoscrape_source))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Dimens.Gap4),
        ) {
            viewModel.scrapers.forEach { scraper ->
                KoverChip(
                    label = scraper.displayName,
                    selected = source?.id == scraper.id,
                    enabled = !session.isRunning,
                    onClick = { viewModel.chooseSource(scraper.id) },
                )
            }
        }
        AutoScrapeToggleRow(
            title = stringResource(R.string.autoscrape_fallback),
            subtitle = stringResource(R.string.autoscrape_fallback_desc),
            checked = viewModel.fallback,
            enabled = !session.isRunning,
            onCheckedChange = { viewModel.toggleFallback() },
        )
        AutoScrapeToggleRow(
            title = stringResource(R.string.autoscrape_metadata),
            subtitle = stringResource(R.string.autoscrape_metadata_desc),
            checked = viewModel.metadataEnabled,
            enabled = !session.isRunning,
            onCheckedChange = { viewModel.toggleMetadata() },
        )
        AutoScrapeToggleRow(
            title = stringResource(R.string.autoscrape_overwrite),
            subtitle = stringResource(R.string.autoscrape_overwrite_desc),
            checked = viewModel.overwrite,
            enabled = !session.isRunning,
            onCheckedChange = { viewModel.toggleOverwrite() },
        )
        if (viewModel.overwrite && !settings.backupOnChange) {
            Text(
                text = stringResource(R.string.translate_backup_off),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (viewModel.metadataEnabled &&
            localizedDescriptionSource(viewModel.source?.id)
        ) {
            val languages = descriptionLanguagesFor(viewModel.source?.id)
            SectionTitle(text = stringResource(R.string.autoscrape_description_language))
            for (row in languages.chunked(5)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Dimens.Gap6),
                ) {
                    for (code in row) {
                        KoverChip(
                            label = code.uppercase(Locale.ROOT),
                            selected = viewModel.descriptionLang == code,
                            enabled = !session.isRunning,
                            onClick = { viewModel.chooseDescriptionLang(code) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(5 - row.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
            Text(
                text = stringResource(R.string.autoscrape_description_language_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionTitle(text = stringResource(R.string.autoscrape_platforms))
        if (platforms.isNotEmpty()) {
            val allSelected = viewModel.selectedSystems.size == platforms.size
            val tiles: List<com.ark.kover.core.model.System?> = listOf(null) + platforms
            for (row in tiles.chunked(3)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Dimens.Gap6),
                ) {
                    for (system in row) {
                        if (system == null) {
                            PlatformTile(
                                label = stringResource(R.string.common_all),
                                artUrl = null,
                                placeholder = "★",
                                selected = allSelected,
                                onClick = {
                                    viewModel.toggleAllPlatforms(platforms.map { it.id })
                                },
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            PlatformTile(
                                label = stringResource(
                                    R.string.translate_platform_count,
                                    repo.systemName(system.id),
                                    system.romCount,
                                ),
                                artUrl = viewModel.artRepo.urlFor(system.id),
                                placeholder = system.name.take(1).uppercase(),
                                selected = system.id in viewModel.selectedSystems,
                                onClick = { viewModel.toggleSystem(system.id) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    repeat(3 - row.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        SectionTitle(text = stringResource(R.string.autoscrape_slots))
        for (row in slots.chunked(3)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Dimens.Gap6),
            ) {
                for (kind in row) {
                    KoverChip(
                        label = slotLabel(kind),
                        selected = kind in viewModel.selectedSlots,
                        enabled = !session.isRunning,
                        onClick = { viewModel.toggleSlot(kind) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(3 - row.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
        Text(
            text = stringResource(
                when {
                    viewModel.overwrite && viewModel.metadataEnabled ->
                        R.string.autoscrape_confirm_overwrite
                    viewModel.overwrite -> R.string.autoscrape_confirm_overwrite_art
                    else -> R.string.autoscrape_only_empty
                },
            ),
            style = MaterialTheme.typography.labelSmall,
            color = if (viewModel.overwrite) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )

        when {
            viewModel.selectedSystems.isEmpty() -> Text(
                text = stringResource(R.string.autoscrape_no_platforms),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            viewModel.selectedSlots.isEmpty() && !viewModel.metadataEnabled -> Text(
                text = stringResource(R.string.autoscrape_no_slots),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            else -> Text(
                text = stringResource(
                    R.string.autoscrape_summary,
                    games,
                    viewModel.selectedSystems.size,
                    viewModel.selectedSlots.size,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (launcher == "neostation" && !session.isRunning) {
            Text(
                text = stringResource(R.string.autoscrape_neostation),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (session.isRunning) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(Dimens.Gap6),
                ) {
                    LinearProgressIndicator(
                        progress = {
                            if (session.total > 0) {
                                session.processed.toFloat() / session.total
                            } else 0f
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = stringResource(
                            R.string.autoscrape_running,
                            session.processed,
                            session.total,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    if (session.currentGame.isNotBlank()) {
                        Text(
                            text = stringResource(
                                R.string.autoscrape_current,
                                session.currentGame,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = stringResource(
                            if (session.isStopping) R.string.autoscrape_stopping
                            else R.string.autoscrape_continue_hint,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            KoverButton(
                label = stringResource(
                    if (session.isStopping) R.string.autoscrape_stopping
                    else R.string.autoscrape_stop,
                ),
                enabled = !session.isStopping,
                destructive = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = { session.cancel() },
            )
        } else {
            if (session.networkError) {
                Text(
                    text = stringResource(R.string.autoscrape_network),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (session.quotaError) {
                Text(
                    text = stringResource(R.string.autoscrape_quota),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (session.providerError) {
                Text(
                    text = stringResource(R.string.autoscrape_provider),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (session.finished) {
                Text(
                    text = if (session.cancelled || session.networkError ||
                        session.providerError || session.quotaError
                    ) {
                        stringResource(
                            R.string.autoscrape_stopped,
                            session.gamesUpdated,
                            session.assetsWritten,
                        )
                    } else {
                        stringResource(
                            R.string.autoscrape_done,
                            session.gamesUpdated,
                            session.assetsWritten,
                            session.metadataUpdated,
                            session.skippedFilled,
                            session.skippedNoMatch,
                            session.failedGames,
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            KoverButton(
                label = stringResource(R.string.autoscrape_start),
                enabled = viewModel.selectedSystems.isNotEmpty() &&
                    (viewModel.selectedSlots.isNotEmpty() || viewModel.metadataEnabled) &&
                    !viewModel.isLoading &&
                    source != null,
                modifier = Modifier.fillMaxWidth(),
                onClick = { confirm = true },
            )
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.autoscrape_confirm_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Dimens.Gap6)) {
                    Text(
                        stringResource(
                            R.string.autoscrape_confirm_body,
                            games,
                            viewModel.selectedSystems.size,
                            source?.displayName.orEmpty(),
                        ),
                    )
                    Text(
                        stringResource(
                            when {
                                viewModel.overwrite && viewModel.metadataEnabled ->
                                    R.string.autoscrape_confirm_overwrite
                                viewModel.overwrite ->
                                    R.string.autoscrape_confirm_overwrite_art
                                else -> R.string.autoscrape_only_empty
                            },
                        ),
                        color = if (viewModel.overwrite) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (viewModel.metadataEnabled) {
                        Text(
                            if (localizedDescriptionSource(viewModel.source?.id)) {
                                stringResource(
                                    R.string.autoscrape_confirm_metadata,
                                    viewModel.descriptionLang.uppercase(Locale.ROOT),
                                )
                            } else {
                                stringResource(R.string.autoscrape_confirm_metadata_plain)
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (viewModel.fallback) {
                        Text(
                            stringResource(R.string.autoscrape_confirm_fallback),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (launcher == "neostation") {
                        Text(
                            stringResource(R.string.autoscrape_neostation),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    viewModel.start()
                }) {
                    Text(stringResource(R.string.autoscrape_start))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

@Composable
private fun AutoScrapeToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    FocusableCard(
        onClick = { if (enabled) onCheckedChange(!checked) },
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
    ) { focused ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.Gap6),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = when {
                        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                        focused -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                modifier = Modifier.width(44.dp),
            )
        }
    }
}
