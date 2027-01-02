package eu.kanade.tachiyomi.ui.manga

import android.content.Context
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastFilter
import androidx.compose.ui.util.fastMap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.core.preference.asState
import eu.kanade.core.util.addOrRemove
import eu.kanade.core.util.insertSeparators
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.chapter.interactor.GetAvailableScanlators
import eu.kanade.domain.chapter.interactor.SetReadStatus
import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.SetExcludedScanlators
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.chaptersFiltered
import eu.kanade.domain.manga.model.downloadedFilter
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.track.interactor.RefreshTracks
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.domain.track.model.AutoTrackState
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.presentation.manga.DownloadAction
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.library.AutoMergeWorker
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.chapter.getNextUnread
import eu.kanade.tachiyomi.util.removeCovers
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import mihon.domain.chapter.interactor.FilterChaptersForDownload
import mihon.domain.manga.interactor.BackToOneSource
import mihon.domain.manga.interactor.BuildChapterSourceBatchOptions
import mihon.domain.manga.interactor.FindAnotherChapterSource
import mihon.domain.manga.interactor.FoldMergedChapterParts
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.preference.mapAsCheckboxState
import tachiyomi.core.common.util.lang.SubscriberGate
import tachiyomi.core.common.util.lang.pausedWhileUnsubscribed
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.chapter.service.calculateChapterGap
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.chapter.service.missingChaptersCount
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMangaWithChapters
import tachiyomi.domain.manga.interactor.RankMergedSources
import tachiyomi.domain.manga.interactor.SetMangaChapterFlags
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.model.MergedSourceRankStat
import tachiyomi.domain.manga.model.MergedSourceRoles
import tachiyomi.domain.manga.model.applyFilter
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.source.model.MERGED_SOURCE_ID
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.i18n.MR
import tachiyomi.source.local.isLocal
import kotlin.math.floor
import kotlin.time.Duration.Companion.seconds

@AssistedInject
class MangaViewModel(
    @Assisted private val mangaId: Long,
    @Assisted private val isFromSource: Boolean,
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val context: Context,
    private val basePreferences: BasePreferences,
    private val sourcePreferences: SourcePreferences,
    private val libraryPreferences: LibraryPreferences,
    trackPreferences: TrackPreferences,
    readerPreferences: ReaderPreferences,
    private val trackerManager: TrackerManager,
    private val trackChapter: TrackChapter,
    private val downloadManager: DownloadManager,
    private val downloadCache: DownloadCache,
    private val getMangaAndChapters: GetMangaWithChapters,
    private val getMergedChaptersByMangaId: GetMergedChaptersByMangaId,
    private val getManga: GetManga,
    private val getDuplicateLibraryManga: GetDuplicateLibraryManga,
    private val getAvailableScanlators: GetAvailableScanlators,
    private val getExcludedScanlators: GetExcludedScanlators,
    private val setExcludedScanlators: SetExcludedScanlators,
    private val setMangaChapterFlags: SetMangaChapterFlags,
    private val setMangaDefaultChapterFlags: SetMangaDefaultChapterFlags,
    private val setReadStatus: SetReadStatus,
    private val updateChapter: UpdateChapter,
    private val updateManga: UpdateManga,
    private val getCategories: GetCategories,
    private val getTracks: GetTracks,
    private val addTracks: AddTracks,
    private val setMangaCategories: SetMangaCategories,
    private val filterChaptersForDownload: FilterChaptersForDownload,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
    private val sourceManager: SourceManager,
    private val refreshTracks: RefreshTracks,
    private val coverCache: CoverCache,
    private val mangaMergeRepository: MangaMergeRepository,
    private val findAnotherChapterSource: FindAnotherChapterSource,
    private val buildChapterSourceBatchOptions: BuildChapterSourceBatchOptions,
    private val foldMergedChapterParts: FoldMergedChapterParts,
    private val rankMergedSources: RankMergedSources,
    private val backToOneSource: BackToOneSource,
    private val getChaptersByMangaId: GetChaptersByMangaId,
) : ViewModel() {

    private val subscriberGate = SubscriberGate()

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(mangaId: Long, isFromSource: Boolean): MangaViewModel
    }

    val snackbarHostState: SnackbarHostState = SnackbarHostState()

    private val successState: State.Success?
        get() = state.value as? State.Success

    val manga: Manga?
        get() = successState?.manga

    val source: Source?
        get() = successState?.source

    private val isFavorited: Boolean
        get() = manga?.favorite ?: false

    private val allChapters: List<ChapterList.Item>?
        get() = successState?.chapters

    private val filteredChapters: List<ChapterList.Item>?
        get() = successState?.processedChapters

    val chapterSwipeStartAction = libraryPreferences.swipeToEndAction.get()
    val chapterSwipeEndAction = libraryPreferences.swipeToStartAction.get()
    var autoTrackState = trackPreferences.autoUpdateTrackOnMarkRead.get()

    private val skipFiltered by readerPreferences.skipFiltered.asState(viewModelScope)

    val isUpdateIntervalEnabled =
        LibraryPreferences.MANGA_OUTSIDE_RELEASE_PERIOD in libraryPreferences.autoUpdateMangaRestrictions.get()

    private val selectedPositions: Array<Int> = arrayOf(-1, -1) // first and last selected index in list
    private val selectedChapterIds = MutableStateFlow(emptySet<Long>())

    private val dialog = MutableStateFlow<Dialog?>(null)

    private val isRefreshingData = MutableStateFlow(false)

    private val downloadStates = MutableStateFlow(emptyMap<Long, Download.State>())

    // Bumped to force the merged chapter list to re-run its pick, since picking a chapter source
    // changes no chapter row and so would otherwise never retrigger the chapters flow.
    private val chapterPickRefresh = MutableStateFlow(0)

    // Progress ticks often, so only the download indicators that read it recompose instead of every tick rebuilding
    // the chapter list
    private val downloadProgress = mutableStateMapOf<Long, Int>()

    // A finished chapter leaves the queue, and its last status change can be lost with it, so its state is left to
    // the queried item once it's no longer queued
    private val queuedDownloadStates = combine(downloadStates, downloadManager.queueState) { states, queue ->
        val queuedChapterIds = queue.mapTo(HashSet()) { it.chapter.id }
        states.filterKeys { it in queuedChapterIds }
    }

    private val hideMissingChapters = libraryPreferences.hideMissingChapters.get()

    private var hasPromptedToAddBefore = false

    private val defaultChapterFlagsJob = viewModelScope.launch {
        val manga = getMangaAndChapters.awaitManga(mangaId)
        if (!manga.favorite) {
            setMangaDefaultChapterFlags.await(manga)
        }
    }

    private val mangaAndChapters = combine(
        flow {
            // So an entry outside the library isn't shown with its old chapter settings first
            defaultChapterFlagsJob.join()
            emitAll(getMangaAndChapters.subscribe(mangaId, applyScanlatorFilter = true, keepMergedCopies = true))
        }
            .distinctUntilChanged(),
        downloadCache.changes.pausedWhileUnsubscribed(),
        downloadManager.queueState.pausedWhileUnsubscribed(),
        chapterPickRefresh,
    ) { (manga, chapters), _, _, _ ->
        val source = sourceManager.getOrStub(manga.source)
        MangaAndChapters(
            manga = manga,
            source = source,
            sourceName = source.getNameForMangaInfo(sourcePreferences),
            chapters = chapters.toChapterListItems(manga),
        )
    }

    private val scanlators = combine(
        getAvailableScanlators.subscribe(mangaId).distinctUntilChanged(),
        getExcludedScanlators.subscribe(mangaId).distinctUntilChanged(),
        ::Pair,
    )

    private val trackers = flow { emit(sourceManager.getOrStub(getMangaAndChapters.awaitManga(mangaId).source)) }
        .flatMapLatest { source ->
            combine(
                getTracks.subscribe(mangaId).catch { logcat(LogPriority.ERROR, it) },
                trackerManager.loggedInTrackersFlow(),
            ) { mangaTracks, loggedInTrackers ->
                // Show only if the service supports this manga's source
                val supportedTrackers = loggedInTrackers.filter { (it as? EnhancedTracker)?.accept(source) ?: true }
                val supportedTrackerIds = supportedTrackers.map { it.id }.toHashSet()
                val supportedTrackerTracks = mangaTracks.filter { it.trackerId in supportedTrackerIds }
                supportedTrackerTracks.size to supportedTrackers.isNotEmpty()
            }
        }
        .distinctUntilChanged()
        .onStart { emit(0 to false) }

    val state: StateFlow<State> = combine(
        mangaAndChapters,
        scanlators,
        trackers,
        combine(selectedChapterIds, queuedDownloadStates.pausedWhileUnsubscribed(), ::Pair),
        combine(dialog, isRefreshingData, basePreferences.downloadedOnly.changes(), ::Triple),
    ) {
            mangaAndChapters,
            (availableScanlators, excludedScanlators),
            (trackingCount, hasLoggedInTrackers),
            (selectedIds, downloads),
            (dialog, isRefreshingData, downloadedOnly),
        ->
        State.Success(
            manga = mangaAndChapters.manga,
            source = mangaAndChapters.source,
            sourceName = mangaAndChapters.sourceName,
            isFromSource = isFromSource,
            chapters = mangaAndChapters.chapters.map { item ->
                val downloadState = downloads[item.id]
                val selected = item.id in selectedIds
                if (downloadState == null && !selected) return@map item
                item.copy(
                    downloadState = downloadState ?: item.downloadState,
                    selected = selected,
                )
            },
            availableScanlators = availableScanlators,
            excludedScanlators = excludedScanlators,
            trackingCount = trackingCount,
            hasLoggedInTrackers = hasLoggedInTrackers,
            isRefreshingData = isRefreshingData,
            dialog = dialog,
            hideMissingChapters = hideMissingChapters,
            downloadedOnly = downloadedOnly,
        )
    }
        // Composition would otherwise build these on first read, on the main thread, for every new state
        .onEach {
            val _ = it.processedChapters
            val _ = it.chapterListItems
            val _ = it.isAnySelected
            val _ = it.selectedChapters
            val _ = it.hasUnreadChapters
            val _ = it.hasReadChapters
            val _ = it.missingChapterCount
        }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope + subscriberGate, subscriberGate.whileSubscribed(5.seconds), State.Loading)

    init {
        viewModelScope.launch(Dispatchers.Default) {
            downloadManager.statusFlow()
                .filter { it.manga.id == mangaId }
                .catch { logcat(LogPriority.ERROR, it) }
                .collect(::updateDownloadState)
        }
        viewModelScope.launch(Dispatchers.Default) {
            downloadManager.progressFlow()
                .filter { it.manga.id == mangaId }
                .catch { logcat(LogPriority.ERROR, it) }
                .collect { downloadProgress[it.chapter.id] = it.progress }
        }

        viewModelScope.launch {
            // The state loads the entry and its chapters anyway, so they aren't queried separately
            val loadedState = state.filterIsInstance<State.Success>().first()
            val manga = loadedState.manga
            val needRefreshInfo = !manga.initialized
            val needRefreshChapter = loadedState.chapters.isEmpty()

            // Fetch info-chapters when needed
            if (needRefreshInfo || needRefreshChapter) {
                isRefreshingData.value = true
                fetchAllFromSource(
                    manga = manga,
                    manualFetch = false,
                    updateDetails = needRefreshInfo,
                    updateChapters = needRefreshChapter,
                )
                isRefreshingData.value = false
            }
        }
    }

    fun fetchAllFromSource(manualFetch: Boolean = true) {
        viewModelScope.launch {
            isRefreshingData.value = true
            fetchAllFromSource(
                manga = getMangaAndChapters.awaitManga(mangaId),
                manualFetch = manualFetch,
                updateDetails = true,
                updateChapters = true,
            )
            isRefreshingData.value = false
        }
    }

    private suspend fun fetchAllFromSource(
        manga: Manga,
        manualFetch: Boolean,
        updateDetails: Boolean,
        updateChapters: Boolean,
    ) {
        try {
            val update = updateMangaFromRemote(
                source = sourceManager.getOrStub(manga.source),
                manga = manga,
                updateDetails = updateDetails,
                updateChapters = updateChapters,
                manualFetch = manualFetch,
            )
                .getOrThrow()

            if (manualFetch) {
                downloadNewChapters(update.newChapters)
            }
        } catch (_: CancellationException) {
            // ignore
        } catch (e: Exception) {
            val message = if (e is NoChaptersException) {
                context.stringResource(MR.strings.no_chapters_error)
            } else {
                logcat(LogPriority.ERROR, e)
                with(context) { e.formattedMessage }
            }

            viewModelScope.launch {
                snackbarHostState.showSnackbar(message = message)
            }
        }
    }

    // Manga info - start

    fun toggleFavorite() {
        toggleFavorite(
            onRemoved = {
                viewModelScope.launch {
                    if (!hasDownloads()) return@launch
                    val result = snackbarHostState.showSnackbar(
                        message = context.stringResource(MR.strings.delete_downloads_for_manga),
                        actionLabel = context.stringResource(MR.strings.action_delete),
                        withDismissAction = true,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        deleteDownloads()
                    }
                }
            },
        )
    }

    /**
     * Update favorite status of manga, (removes / adds) manga (to / from) library.
     */
    fun toggleFavorite(
        onRemoved: () -> Unit,
        checkDuplicate: Boolean = true,
    ) {
        val state = successState ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val manga = state.manga

            if (isFavorited) {
                // Remove from library
                if (updateManga.awaitUpdateFavorite(manga.id, false)) {
                    manga.removeCovers(coverCache)
                    onRemoved()
                }
            } else {
                // Add to library
                // First, check if duplicate exists if callback is provided
                if (checkDuplicate) {
                    val duplicates = getDuplicateLibraryManga(manga)

                    if (duplicates.isNotEmpty()) {
                        dialog.value = Dialog.DuplicateManga(manga, duplicates)
                        return@launch
                    }
                }

                // Now check if user previously set categories, when available
                val categories = getCategories()
                val defaultCategoryId = libraryPreferences.defaultCategory.get().toLong()
                val defaultCategory = categories.find { it.id == defaultCategoryId }
                when {
                    // Default category set
                    defaultCategory != null -> {
                        val result = updateManga.awaitUpdateFavorite(manga.id, true)
                        if (!result) return@launch
                        moveMangaToCategory(defaultCategory)
                    }

                    // Automatic 'Default' or no categories
                    defaultCategoryId == 0L || categories.isEmpty() -> {
                        val result = updateManga.awaitUpdateFavorite(manga.id, true)
                        if (!result) return@launch
                        moveMangaToCategory(null)
                    }

                    // Choose a category
                    else -> showChangeCategoryDialog()
                }

                // Finally match with enhanced tracking when available
                appScope.launch { addTracks.bindEnhancedTrackers(manga, state.source) }
            }
        }
    }

    fun showRemoveFromLibraryDialog() {
        if (successState?.manga?.favorite == true) dialog.value = Dialog.RemoveFromLibrary
    }

    fun showChangeCategoryDialog() {
        val manga = successState?.manga ?: return
        viewModelScope.launch {
            val categories = getCategories()
            val selection = getMangaCategoryIds(manga)
            dialog.value = Dialog.ChangeCategory(
                manga = manga,
                initialSelection = categories.mapAsCheckboxState { it.id in selection },
            )
        }
    }

    fun showSetFetchIntervalDialog() {
        val manga = successState?.manga ?: return
        dialog.value = Dialog.SetFetchInterval(manga)
    }

    fun setFetchInterval(manga: Manga, interval: Int) {
        viewModelScope.launch {
            updateManga.awaitUpdateFetchInterval(
                // Custom intervals are negative
                manga.copy(fetchInterval = -interval),
            )
        }
    }

    /**
     * Returns true if the manga has any downloads.
     */
    private suspend fun hasDownloads(): Boolean {
        val state = successState ?: return false
        if (state.manga.source == MERGED_SOURCE_ID) {
            return getMergedDownloadedChapterIds(state.chapters.map { it.chapter }).isNotEmpty()
        }
        return downloadManager.getDownloadCount(state.manga) > 0
    }

    /**
     * Deletes all the downloads for the manga.
     */
    private fun deleteDownloads() {
        val state = successState ?: return
        appScope.launch {
            if (state.manga.source == MERGED_SOURCE_ID) {
                // The merged entry's own title/source match no download folder on disk; delete
                // each real linked source's download folder instead.
                mangaMergeRepository.getMangaIdsByMergeId(state.manga.id).forEach { childMangaId ->
                    val childManga = getManga.await(childMangaId) ?: return@forEach
                    downloadManager.deleteManga(childManga, sourceManager.getOrStub(childManga.source))
                }
            } else {
                downloadManager.deleteManga(state.manga, state.source)
            }
        }
    }

    /**
     * Get user categories.
     *
     * @return List of categories, not including the default category
     */
    suspend fun getCategories(): List<Category> {
        return getCategories.await().filterNot { it.isSystemCategory }
    }

    /**
     * Gets the category id's the manga is in, if the manga is not in a category, returns the default id.
     *
     * @param manga the manga to get categories from.
     * @return Array of category ids the manga is in, if none returns default id
     */
    private suspend fun getMangaCategoryIds(manga: Manga): List<Long> {
        return getCategories.await(manga.id)
            .map { it.id }
    }

    fun moveMangaToCategoriesAndAddToLibrary(manga: Manga, categories: List<Long>) {
        moveMangaToCategory(categories)
        if (manga.favorite) return

        viewModelScope.launch {
            updateManga.awaitUpdateFavorite(manga.id, true)
        }
    }

    /**
     * Move the given manga to categories.
     *
     * @param categories the selected categories.
     */
    private fun moveMangaToCategories(categories: List<Category>) {
        val categoryIds = categories.map { it.id }
        moveMangaToCategory(categoryIds)
    }

    private fun moveMangaToCategory(categoryIds: List<Long>) {
        viewModelScope.launch {
            setMangaCategories.await(mangaId, categoryIds)
        }
    }

    /**
     * Move the given manga to the category.
     *
     * @param category the selected category, or null for default category.
     */
    private fun moveMangaToCategory(category: Category?) {
        moveMangaToCategories(listOfNotNull(category))
    }

    // Manga info - end

    // Chapters list - start

    private fun updateDownloadState(download: Download) {
        val chapterId = download.chapter.id
        downloadStates.update {
            // Terminal states are derived by the queried item itself, so drop the override instead
            // of letting it outlive reality, e.g. showing a since deleted chapter as downloaded.
            if (download.status == Download.State.NOT_DOWNLOADED || download.status == Download.State.DOWNLOADED) {
                it - chapterId
            } else {
                it + (chapterId to download.status)
            }
        }
        if (download.status == Download.State.DOWNLOADING) {
            downloadProgress[chapterId] = download.progress
        } else {
            downloadProgress.remove(chapterId)
        }
    }

    fun getDownloadProgress(chapterId: Long): Int {
        return downloadProgress[chapterId] ?: 0
    }

    private suspend fun List<Chapter>.toChapterListItems(manga: Manga): List<ChapterList.Item> {
        val isLocal = manga.isLocal()
        val queuedDownloads = if (isLocal) emptyMap() else downloadManager.getQueuedDownloadsByChapterId()
        val downloadedChapterIds = when {
            isLocal -> emptySet()
            // A merged chapter list spans several real sources, each with its own download
            // folder, so the lookup has to run per originating manga instead of against the
            // virtual merge entry (whose title/source id match no download folder on disk).
            manga.source == MERGED_SOURCE_ID -> getMergedDownloadedChapterIds(this)
            else -> downloadManager.getDownloadedChapterIds(this, manga)
        }
        val allSourceOptionsByNumber = if (manga.source == MERGED_SOURCE_ID) {
            buildChapterSourceOptions(this)
        } else {
            emptyMap()
        }
        val firstMangaId = if (manga.source == MERGED_SOURCE_ID) {
            getMergedChaptersByMangaId.getFirstMangaId(manga.id)
        } else {
            null
        }
        val chapterFolds = if (manga.source == MERGED_SOURCE_ID) {
            mangaMergeRepository.getChapterFolds(manga.id)
        } else {
            emptyMap()
        }
        val chapters = if (manga.source == MERGED_SOURCE_ID) {
            val copiesToShow = downloadedChapterIds + queuedDownloads.keys
            val picks = mangaMergeRepository.getChapterPicks(manga.id)
            getMergedChaptersByMangaId.dedupe(
                this,
                firstMangaId = firstMangaId,
                preferredIds = copiesToShow,
                pickedMangaIds = picks,
                foldedPartNumbers = chapterFolds.values.flatten().toSet(),
            )
        } else {
            this
        }
        return chapters.map { chapter ->
            val activeDownload = queuedDownloads[chapter.id]
            val downloaded = isLocal || chapter.id in downloadedChapterIds
            val downloadState = when {
                activeDownload != null -> activeDownload.status
                downloaded -> Download.State.DOWNLOADED
                else -> Download.State.NOT_DOWNLOADED
            }

            val allSourceOptions = allSourceOptionsByNumber[chapter.chapterNumber].orEmpty()
            val foldedParts = chapterFolds[chapter.chapterNumber]?.let {
                getMergedChaptersByMangaId.foldedCopies(this, firstMangaId, it)
            }.orEmpty()
            ChapterList.Item(
                chapter = chapter,
                downloadState = downloadState,
                sourceOptions = allSourceOptions.takeIf { it.size > 1 }.orEmpty(),
                allSourceOptions = allSourceOptions,
                foldedParts = foldedParts,
            )
        }
    }

    private suspend fun getMergedDownloadedChapterIds(chapters: List<Chapter>): Set<Long> {
        return chapters.groupBy { it.mangaId }
            .flatMap { (childMangaId, childChapters) ->
                val childManga = getManga.await(childMangaId) ?: return@flatMap emptyList()
                downloadManager.getDownloadedChapterIds(childChapters, childManga)
            }
            .toSet()
    }

    /** Every linked source's copy of each chapter number, for the "choose source" dialogs. */
    private suspend fun buildChapterSourceOptions(copies: List<Chapter>): Map<Double, List<ChapterSourceOption>> {
        val mangaById = copies.map { it.mangaId }.distinct()
            .mapNotNull { id -> getManga.await(id)?.let { id to it } }
            .toMap()
        return copies.groupBy { it.chapterNumber }
            .mapValues { (_, group) ->
                group.mapNotNull { copy ->
                    val copyManga = mangaById[copy.mangaId] ?: return@mapNotNull null
                    ChapterSourceOption(
                        chapter = copy,
                        mangaId = copy.mangaId,
                        mangaTitle = copyManga.title,
                        sourceName = sourceManager.getOrStub(copyManga.source).getNameForMangaInfo(sourcePreferences),
                    )
                }
            }
    }

    /** Shows the "choose source" dialog for [items]: the plain, single-chapter one for one, a batch one for several. */
    fun showChapterSourceDialog(items: List<ChapterList.Item>) {
        if (items.size == 1) {
            showSingleChapterSourceDialog(items[0])
        } else {
            showBatchChapterSourceDialog(items)
        }
    }

    private fun showSingleChapterSourceDialog(item: ChapterList.Item) {
        viewModelScope.launch {
            val pickedMangaId = mangaMergeRepository.getChapterPicks(mangaId)[item.chapter.chapterNumber]
            dialog.value = Dialog.ChapterSource(
                item.chapter.chapterNumber,
                item.sourceOptions,
                pickedMangaId,
                item.chapter.mangaId,
            )
        }
    }

    private fun showBatchChapterSourceDialog(items: List<ChapterList.Item>) {
        viewModelScope.launch {
            val picks = mangaMergeRepository.getChapterPicks(mangaId)
            val allOptionsByChapter = items.associate { it.chapter.chapterNumber to it.allSourceOptions }
            val availableMangaIdsByChapter = allOptionsByChapter.mapValues { (_, options) ->
                options.mapTo(mutableSetOf()) { it.mangaId }
            }
            val currentMangaIdByChapter = items.associate { item ->
                item.chapter.chapterNumber to (picks[item.chapter.chapterNumber] ?: item.chapter.mangaId)
            }
            val sourceOptions = buildChapterSourceBatchOptions.await(allOptionsByChapter)
            dialog.value = Dialog.ChapterSourceBatch(availableMangaIdsByChapter, currentMangaIdByChapter, sourceOptions)
        }
    }

    /** Shows the dialog listing [item]'s folded split parts, opened from its "N parts" label. */
    fun showFoldedChapterParts(item: ChapterList.Item) {
        dialog.value = Dialog.FoldedChapterParts(item.foldedParts)
    }

    fun chooseChapterSource(chapterNumber: Double, pickedMangaId: Long) {
        viewModelScope.launch {
            mangaMergeRepository.setChapterPick(
                mergeId = mangaId,
                chapterNumber = chapterNumber,
                mangaId = pickedMangaId,
            )
            foldMergedChapterParts.await(mangaId, chapterNumber, pickedMangaId)
            dismissDialog()
            chapterPickRefresh.update { it + 1 }
        }
    }

    /** Applies [pickedMangaId] to every chapter in [availableMangaIdsByChapter] that source has a copy of. */
    fun chooseChapterSourceForChapters(availableMangaIdsByChapter: Map<Double, Set<Long>>, pickedMangaId: Long) {
        viewModelScope.launch {
            availableMangaIdsByChapter.forEach { (chapterNumber, mangaIds) ->
                if (pickedMangaId in mangaIds) {
                    mangaMergeRepository.setChapterPick(
                        mergeId = mangaId,
                        chapterNumber = chapterNumber,
                        mangaId = pickedMangaId,
                    )
                    foldMergedChapterParts.await(mangaId, chapterNumber, pickedMangaId)
                }
            }
            dismissDialog()
            chapterPickRefresh.update { it + 1 }
        }
    }

    fun useAutomaticChapterSource(chapterNumber: Double) {
        viewModelScope.launch {
            mangaMergeRepository.clearChapterPick(mergeId = mangaId, chapterNumber = chapterNumber)
            foldMergedChapterParts.await(mangaId, chapterNumber, newMangaId = null)
            dismissDialog()
            chapterPickRefresh.update { it + 1 }
        }
    }

    fun useAutomaticChapterSourceForChapters(chapterNumbers: Collection<Double>) {
        viewModelScope.launch {
            chapterNumbers.forEach {
                mangaMergeRepository.clearChapterPick(mergeId = mangaId, chapterNumber = it)
                foldMergedChapterParts.await(mangaId, it, newMangaId = null)
            }
            dismissDialog()
            chapterPickRefresh.update { it + 1 }
        }
    }

    /**
     * PigluReader customization: tries the next-best ranked linked source for [chapterNumber], then the user's
     * other enabled sources once every linked one has been tried, proving its pages load before switching.
     */
    fun findAnotherSourceForChapter(chapterNumber: Double, currentMangaId: Long) {
        viewModelScope.launch {
            when (
                val result = findAnotherChapterSource.await(
                    mergeId = mangaId,
                    chapterNumber = chapterNumber,
                    currentMangaId = currentMangaId,
                )
            ) {
                is FindAnotherChapterSource.Result.Switched -> {
                    dismissDialog()
                    chapterPickRefresh.update { it + 1 }
                    val sourceName = getManga.await(result.mangaId)
                        ?.let { sourceManager.getOrStub(it.source).getNameForMangaInfo(sourcePreferences) }
                        .orEmpty()
                    snackbarHostState.showSnackbar(
                        context.stringResource(MR.strings.find_another_source_switched, sourceName),
                    )
                }
                FindAnotherChapterSource.Result.NoneLeft -> {
                    val snackbarResult = snackbarHostState.showSnackbar(
                        message = context.stringResource(MR.strings.find_another_source_none_left),
                        actionLabel = context.stringResource(MR.strings.action_start_over),
                    )
                    if (snackbarResult == SnackbarResult.ActionPerformed) {
                        findAnotherChapterSource.startOver(mangaId, chapterNumber)
                        findAnotherSourceForChapter(chapterNumber, currentMangaId)
                    }
                }
            }
        }
    }

    /**
     * PigluReader customization: the batch form of [findAnotherSourceForChapter], for several selected chapters
     * at once. Tries every chapter's linked sources first, then the wide search across the user's other enabled
     * sources runs at most once for the whole batch, and ends with one snackbar saying how many of
     * [currentMangaIdByChapter]'s chapters switched and how many didn't. "Start over" retries only the chapters
     * that didn't.
     */
    fun findAnotherSourceForChapters(currentMangaIdByChapter: Map<Double, Long>) {
        viewModelScope.launch {
            val items = currentMangaIdByChapter.map { (chapterNumber, currentMangaId) ->
                FindAnotherChapterSource.BatchItem(chapterNumber, currentMangaId)
            }
            dialog.value = Dialog.FindAnotherSourceProgress(done = 0, total = items.size)
            val result = findAnotherChapterSource.awaitBatch(mangaId, items) { done, total ->
                dialog.value = Dialog.FindAnotherSourceProgress(done, total)
            }
            dismissDialog()
            if (result.switched > 0) chapterPickRefresh.update { it + 1 }
            val startOverLabel = context.stringResource(MR.strings.action_start_over)
                .takeIf { result.failed.isNotEmpty() }
            val snackbarResult = snackbarHostState.showSnackbar(
                message = context.stringResource(
                    MR.strings.find_another_source_batch_result,
                    result.switched,
                    result.failed.size,
                ),
                actionLabel = startOverLabel,
            )
            if (snackbarResult == SnackbarResult.ActionPerformed) {
                val retryMangaIdByChapter = result.failed.associateWith { currentMangaIdByChapter.getValue(it) }
                retryMangaIdByChapter.keys.forEach { findAnotherChapterSource.startOver(mangaId, it) }
                findAnotherSourceForChapters(retryMangaIdByChapter)
            }
        }
    }

    /** PigluReader customization: the merged manga's linked sources, ranked, for the "source ranking" dialog. */
    fun showSourceRankingDialog() {
        viewModelScope.launch {
            dialog.value = Dialog.SourceRanking(buildRankedSourceInfo())
        }
    }

    private suspend fun buildRankedSourceInfo(): List<RankedSourceInfo> {
        val mergedReferences = mangaMergeRepository.getReferencesByMergeId(mangaId)
        val references = mergedReferences.map { it.mangaId }
        val stats = mangaMergeRepository.getRankStats(mangaId).associateBy { it.mangaId }
        val roles = MergedSourceRoles.of(mergedReferences, stats)
        val mangaById = references.mapNotNull { id -> getManga.await(id)?.let { id to it } }.toMap()
        val chaptersByManga = references.associateWith { getChaptersByMangaId.await(it) }
        val ranked = rankMergedSources.await(
            references.mapNotNull { id ->
                if (id !in mangaById) return@mapNotNull null
                val known = chaptersByManga[id].orEmpty()
                RankMergedSources.Candidate(
                    mangaId = id,
                    stat = stats[id] ?: MergedSourceRankStat(mangaId = id),
                    latestChapterNumber = known.filter { it.isRecognizedNumber }.maxOfOrNull { it.chapterNumber },
                    latestChapterDate = known.mapNotNull { it.dateUpload }.maxOrNull(),
                )
            },
        )
        return ranked.mapNotNull { rank ->
            val manga = mangaById[rank.mangaId] ?: return@mapNotNull null
            RankedSourceInfo(
                mangaId = rank.mangaId,
                sourceName = sourceManager.getOrStub(manga.source).getNameForMangaInfo(sourcePreferences),
                reason = rank.reason,
                pinned = stats[rank.mangaId]?.pinned == true,
                role = when {
                    rank.mangaId == roles.first -> MergedSourceRole.FIRST
                    rank.mangaId in roles.resting -> MergedSourceRole.RESTING
                    roles.newest.singleOrNull() == rank.mangaId -> MergedSourceRole.NEWEST
                    else -> null
                },
            )
        }
    }

    /** Whether this manga was taken back to one source, so it can be merged again. */
    val isSplit: StateFlow<Boolean> = mangaMergeRepository.getSplitMangaIdsAsFlow()
        .map { mangaId in it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** The manga that took this one's place in the library, to show instead. */
    val replacementMangaId: StateFlow<Long?>
        field = MutableStateFlow<Long?>(null)

    /** PigluReader customization: lists the linked sources to go back to. */
    fun showKeepOneSourceDialog() {
        viewModelScope.launch {
            val options = backToOneSource.getOptions(mangaId).map { option ->
                OneSourceOption(
                    option = option,
                    sourceName = sourceManager.getOrStub(option.manga.source).getNameForMangaInfo(sourcePreferences),
                )
            }
            dialog.value = Dialog.KeepOneSource(options)
        }
    }

    /** Asks to confirm [chosen], after loading its whole chapter list if that isn't known yet. */
    fun chooseSourceToKeep(chosen: OneSourceOption) {
        dismissDialog()
        viewModelScope.launch {
            if (!chosen.option.isComplete) {
                launch {
                    snackbarHostState.showSnackbar(
                        context.stringResource(MR.strings.one_source_opening, chosen.sourceName),
                    )
                }
            }
            val option = withContext(Dispatchers.IO) { backToOneSource.complete(mangaId, chosen.option) }
            snackbarHostState.currentSnackbarData?.dismiss()
            if (option == null) {
                snackbarHostState.showSnackbar(
                    context.stringResource(MR.strings.one_source_cant_open, chosen.sourceName),
                )
            } else {
                dialog.value = Dialog.ConfirmOneSource(chosen.copy(option = option))
            }
        }
    }

    fun goBackToOneSource(chosen: OneSourceOption) {
        dismissDialog()
        viewModelScope.launch {
            val entry = getManga.await(mangaId) ?: return@launch
            withContext(Dispatchers.IO) { backToOneSource.await(entry, chosen.option.manga) }
            replacementMangaId.value = chosen.option.manga.id
        }
    }

    fun mergeAgain() {
        viewModelScope.launch {
            val manga = getManga.await(mangaId) ?: return@launch
            replacementMangaId.value = backToOneSource.mergeAgain(manga)
        }
    }

    fun toggleSourcePinned(mangaId: Long, pinned: Boolean) {
        viewModelScope.launch {
            mangaMergeRepository.setSourcePinned(this@MangaViewModel.mangaId, mangaId, pinned)
            dialog.value = Dialog.SourceRanking(buildRankedSourceInfo())
        }
    }

    /** Moves [mangaId] one place up the ranking by giving it a manual order ahead of the source currently there. */
    fun moveSourceUp(mangaId: Long) {
        viewModelScope.launch {
            val current = (dialog.value as? Dialog.SourceRanking)?.sources.orEmpty()
            val index = current.indexOfFirst { it.mangaId == mangaId }
            if (index <= 0) return@launch
            val aboveId = current[index - 1].mangaId
            mangaMergeRepository.setSourceManualOrder(this@MangaViewModel.mangaId, mangaId, index.toLong() - 1)
            mangaMergeRepository.setSourceManualOrder(this@MangaViewModel.mangaId, aboveId, index.toLong())
            dialog.value = Dialog.SourceRanking(buildRankedSourceInfo())
        }
    }

    /**
     * @throws IllegalStateException if the swipe action is [LibraryPreferences.ChapterSwipeAction.Disabled]
     */
    fun chapterSwipe(chapterItem: ChapterList.Item, swipeAction: LibraryPreferences.ChapterSwipeAction) {
        viewModelScope.launch {
            executeChapterSwipeAction(chapterItem, swipeAction)
        }
    }

    /**
     * @throws IllegalStateException if the swipe action is [LibraryPreferences.ChapterSwipeAction.Disabled]
     */
    private fun executeChapterSwipeAction(
        chapterItem: ChapterList.Item,
        swipeAction: LibraryPreferences.ChapterSwipeAction,
    ) {
        val chapter = chapterItem.chapter
        when (swipeAction) {
            LibraryPreferences.ChapterSwipeAction.ToggleRead -> {
                markChaptersRead(listOf(chapter), !chapter.read)
            }
            LibraryPreferences.ChapterSwipeAction.ToggleBookmark -> {
                bookmarkChapters(listOf(chapter), !chapter.bookmark)
            }
            LibraryPreferences.ChapterSwipeAction.Download -> {
                val downloadAction: ChapterDownloadAction = when (chapterItem.downloadState) {
                    Download.State.ERROR,
                    Download.State.NOT_DOWNLOADED,
                    -> ChapterDownloadAction.START_NOW
                    Download.State.QUEUE,
                    Download.State.DOWNLOADING,
                    -> ChapterDownloadAction.CANCEL
                    Download.State.DOWNLOADED -> ChapterDownloadAction.DELETE
                }
                runChapterDownloadActions(
                    items = listOf(chapterItem),
                    action = downloadAction,
                )
            }
            LibraryPreferences.ChapterSwipeAction.Disabled -> throw IllegalStateException()
        }
    }

    /**
     * Returns the next unread chapter or null if everything is read.
     */
    fun getNextUnreadChapter(): Chapter? {
        val successState = successState ?: return null
        return successState.chapters.getNextUnread(successState.manga, successState.downloadedOnly)
    }

    private fun getUnreadChapters(): List<Chapter> {
        val chapterItems = if (skipFiltered) filteredChapters.orEmpty() else allChapters.orEmpty()
        return chapterItems
            .filter { (chapter, dlStatus) -> !chapter.read && dlStatus == Download.State.NOT_DOWNLOADED }
            .map { it.chapter }
    }

    private fun getUnreadChaptersSorted(): List<Chapter> {
        val manga = successState?.manga ?: return emptyList()
        val chaptersSorted = getUnreadChapters().sortedWith(getChapterSort(manga))
        return if (manga.sortDescending()) chaptersSorted.reversed() else chaptersSorted
    }

    private fun getBookmarkedChapters(): List<Chapter> {
        val chapterItems = if (skipFiltered) filteredChapters.orEmpty() else allChapters.orEmpty()
        return chapterItems
            .filter { (chapter, dlStatus) -> chapter.bookmark && dlStatus == Download.State.NOT_DOWNLOADED }
            .map { it.chapter }
    }

    private fun startDownload(
        chapters: List<Chapter>,
        startNow: Boolean,
    ) {
        if (successState == null) return
        val startNowId = if (startNow) chapters.singleOrNull()?.id ?: return else null

        viewModelScope.launch {
            // The queueing outlives the screen, the add to library prompt doesn't
            appScope.launch {
                if (startNowId != null) {
                    downloadManager.startDownloadNow(startNowId)
                } else {
                    downloadChapters(chapters)
                }
            }.join()
            if (startNowId == null) toggleAllSelection(false)

            if (!isFavorited && !hasPromptedToAddBefore) {
                hasPromptedToAddBefore = true
                val result = snackbarHostState.showSnackbar(
                    message = context.stringResource(MR.strings.snack_add_to_library),
                    actionLabel = context.stringResource(MR.strings.action_add),
                    withDismissAction = true,
                )
                if (result == SnackbarResult.ActionPerformed && !isFavorited) {
                    toggleFavorite()
                }
            }
        }
    }

    fun runChapterDownloadActions(
        items: List<ChapterList.Item>,
        action: ChapterDownloadAction,
    ) {
        when (action) {
            ChapterDownloadAction.START -> {
                startDownload(items.map { it.chapter }, false)
                if (items.any { it.downloadState == Download.State.ERROR }) {
                    downloadManager.startDownloads()
                }
            }
            ChapterDownloadAction.START_NOW -> {
                val chapter = items.singleOrNull()?.chapter ?: return
                startDownload(listOf(chapter), true)
            }
            ChapterDownloadAction.CANCEL -> {
                val chapterId = items.singleOrNull()?.id ?: return
                cancelDownload(chapterId)
            }
            ChapterDownloadAction.DELETE -> {
                deleteChapters(items.map { it.chapter })
            }
        }
    }

    /** Searches every enabled source for this manga and links in the ones that have it, in the background. */
    fun autoMerge() {
        AutoMergeWorker.startForManga(context.workManager, mangaId)
        viewModelScope.launch {
            snackbarHostState.showSnackbar(context.stringResource(MR.strings.auto_merge_manga_started))
        }
    }

    fun runDownloadAction(action: DownloadAction) {
        val chaptersToDownload = when (action) {
            DownloadAction.NEXT_1_CHAPTER -> getUnreadChaptersSorted().take(1)
            DownloadAction.NEXT_5_CHAPTERS -> getUnreadChaptersSorted().take(5)
            DownloadAction.NEXT_10_CHAPTERS -> getUnreadChaptersSorted().take(10)
            DownloadAction.NEXT_25_CHAPTERS -> getUnreadChaptersSorted().take(25)
            DownloadAction.UNREAD_CHAPTERS -> getUnreadChapters()
            DownloadAction.BOOKMARKED_CHAPTERS -> getBookmarkedChapters()
        }
        if (chaptersToDownload.isNotEmpty()) {
            startDownload(chaptersToDownload, false)
        }
    }

    private fun cancelDownload(chapterId: Long) {
        val activeDownload = downloadManager.getQueuedDownloadOrNull(chapterId) ?: return
        viewModelScope.launch {
            downloadManager.cancelQueuedDownloads(listOf(activeDownload))
            updateDownloadState(activeDownload.apply { status = Download.State.NOT_DOWNLOADED })
        }
    }

    fun markPreviousChapterRead(pointer: Chapter) {
        val manga = successState?.manga ?: return
        val chapters = filteredChapters.orEmpty().map { it.chapter }
        val prevChapters = if (manga.sortDescending()) chapters.asReversed() else chapters
        val pointerPos = prevChapters.indexOf(pointer)
        if (pointerPos != -1) markChaptersRead(prevChapters.take(pointerPos), true)
    }

    /**
     * Mark the selected chapter list as read/unread.
     * @param chapters the list of selected chapters.
     * @param read whether to mark chapters as read or unread.
     */
    fun markChaptersRead(chapters: List<Chapter>, read: Boolean) {
        toggleAllSelection(false)
        if (chapters.isEmpty()) return
        viewModelScope.launch {
            val manga = successState?.manga
            val chaptersToMark = if (manga?.source == MERGED_SOURCE_ID) {
                expandToAllMergedCopies(chapters)
            } else {
                chapters
            }
            // The read state is written even if the screen closes, the tracking prompt isn't
            appScope.launch {
                val _ = setReadStatus.await(
                    read = read,
                    chapters = chaptersToMark.toTypedArray(),
                )
            }.join()

            if (!read || successState?.hasLoggedInTrackers == false || autoTrackState == AutoTrackState.NEVER) {
                return@launch
            }

            refreshTrackers()

            val tracks = getTracks.await(mangaId)
            val maxChapterNumber = chapters.maxOf { it.chapterNumber }
            val shouldPromptTrackingUpdate = tracks.any { track -> maxChapterNumber > track.lastChapterRead }

            if (!shouldPromptTrackingUpdate) return@launch
            if (autoTrackState == AutoTrackState.ALWAYS) {
                trackChapter.await(context, mangaId, maxChapterNumber)
                context.toast(context.stringResource(MR.strings.trackers_updated_summary, maxChapterNumber.toInt()))
                return@launch
            }

            val result = snackbarHostState.showSnackbar(
                message = context.stringResource(MR.strings.confirm_tracker_update, maxChapterNumber.toInt()),
                actionLabel = context.stringResource(MR.strings.action_ok),
                duration = SnackbarDuration.Short,
                withDismissAction = true,
            )

            if (result == SnackbarResult.ActionPerformed) {
                trackChapter.await(context, mangaId, maxChapterNumber)
            }
        }
    }

    private suspend fun refreshTrackers() {
        refreshTracks.await(mangaId)
            .filter { it.first != null }
            .forEach { (track, e) ->
                logcat(LogPriority.ERROR, e) {
                    "Failed to refresh track data mangaId=$mangaId for service ${track!!.id}"
                }
                withContext(Dispatchers.Main) {
                    context.toast(
                        context.stringResource(
                            MR.strings.track_error,
                            track!!.name,
                            e.message ?: "",
                        ),
                    )
                }
            }
    }

    /**
     * Downloads the given list of chapters with the manager.
     * @param chapters the list of chapters to download.
     */
    private suspend fun downloadChapters(chapters: List<Chapter>) {
        val manga = successState?.manga ?: return
        if (manga.source == MERGED_SOURCE_ID) {
            // Each chapter still belongs to its real originating manga/source, which is what
            // the downloader needs to fetch pages from; the virtual merge entry has neither.
            forEachMergedChildChapterGroup(chapters) { childManga, childChapters ->
                downloadManager.downloadChapters(childManga, childChapters)
            }
            return
        }
        downloadManager.downloadChapters(manga, chapters)
    }

    private suspend fun forEachMergedChildChapterGroup(
        chapters: List<Chapter>,
        action: suspend (Manga, List<Chapter>) -> Unit,
    ) {
        chapters.groupBy { it.mangaId }.forEach { (childMangaId, childChapters) ->
            val childManga = getManga.await(childMangaId) ?: return@forEach
            action(childManga, childChapters)
        }
    }

    /**
     * Every linked source's copy of [chapters]' chapter numbers, so a mark (read, unread) applied to the shown
     * copies also lands on every other copy - [GetMergedChaptersByMangaId.dedupe] keeps a read mark from any
     * copy, so marking just the shown one unread wouldn't stick while another copy is still marked read.
     */
    private suspend fun expandToAllMergedCopies(chapters: List<Chapter>): List<Chapter> {
        val allCopies = getMergedChaptersByMangaId.subscribeAllCopies(mangaId).first()
        return getMergedChaptersByMangaId.copiesMatching(allCopies, chapters)
    }

    /**
     * Bookmarks the given list of chapters.
     * @param chapters the list of chapters to bookmark.
     */
    fun bookmarkChapters(chapters: List<Chapter>, bookmarked: Boolean) {
        viewModelScope.launch {
            chapters
                .filterNot { it.bookmark == bookmarked }
                .map { ChapterUpdate(it.id) { bookmark = bookmarked } }
                .let { updateChapter.awaitAll(it) }
        }
        toggleAllSelection(false)
    }

    /**
     * Deletes the given list of chapter.
     *
     * @param chapters the list of chapters to delete.
     */
    fun deleteChapters(chapters: List<Chapter>) {
        val state = successState ?: return
        // Outlives the screen, which the delete dialog usually closes along with
        appScope.launch {
            try {
                if (state.manga.source == MERGED_SOURCE_ID) {
                    // Each chapter's download sits under its real originating manga/source,
                    // not the virtual merge entry, so the delete has to target that instead.
                    forEachMergedChildChapterGroup(chapters) { childManga, childChapters ->
                        downloadManager.deleteChapters(
                            childChapters,
                            childManga,
                            sourceManager.getOrStub(childManga.source),
                        )
                    }
                } else {
                    downloadManager.deleteChapters(chapters, state.manga, state.source)
                }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    private fun downloadNewChapters(chapters: List<Chapter>) {
        appScope.launch {
            val manga = successState?.manga ?: return@launch
            val chaptersToDownload = filterChaptersForDownload.await(manga, chapters)

            if (chaptersToDownload.isNotEmpty()) {
                downloadChapters(chaptersToDownload)
            }
        }
    }

    /**
     * Sets the read filter and requests an UI update.
     * @param state whether to display only unread chapters or all chapters.
     */
    fun setUnreadFilter(state: TriState) {
        val manga = successState?.manga ?: return

        val flag = when (state) {
            TriState.DISABLED -> Manga.SHOW_ALL
            TriState.ENABLED_IS -> Manga.CHAPTER_SHOW_UNREAD
            TriState.ENABLED_NOT -> Manga.CHAPTER_SHOW_READ
        }
        appScope.launch {
            setMangaChapterFlags.awaitSetUnreadFilter(manga, flag)
        }
    }

    /**
     * Sets the download filter and requests an UI update.
     * @param state whether to display only downloaded chapters or all chapters.
     */
    fun setDownloadedFilter(state: TriState) {
        val manga = successState?.manga ?: return

        val flag = when (state) {
            TriState.DISABLED -> Manga.SHOW_ALL
            TriState.ENABLED_IS -> Manga.CHAPTER_SHOW_DOWNLOADED
            TriState.ENABLED_NOT -> Manga.CHAPTER_SHOW_NOT_DOWNLOADED
        }

        appScope.launch {
            setMangaChapterFlags.awaitSetDownloadedFilter(manga, flag)
        }
    }

    /**
     * Sets the bookmark filter and requests an UI update.
     * @param state whether to display only bookmarked chapters or all chapters.
     */
    fun setBookmarkedFilter(state: TriState) {
        val manga = successState?.manga ?: return

        val flag = when (state) {
            TriState.DISABLED -> Manga.SHOW_ALL
            TriState.ENABLED_IS -> Manga.CHAPTER_SHOW_BOOKMARKED
            TriState.ENABLED_NOT -> Manga.CHAPTER_SHOW_NOT_BOOKMARKED
        }

        appScope.launch {
            setMangaChapterFlags.awaitSetBookmarkFilter(manga, flag)
        }
    }

    /**
     * Sets the active display mode.
     * @param mode the mode to set.
     */
    fun setDisplayMode(mode: Long) {
        val manga = successState?.manga ?: return

        appScope.launch {
            setMangaChapterFlags.awaitSetDisplayMode(manga, mode)
        }
    }

    /**
     * Sets the sorting method and requests an UI update.
     * @param sort the sorting mode.
     */
    fun setSorting(sort: Long) {
        val manga = successState?.manga ?: return

        appScope.launch {
            setMangaChapterFlags.awaitSetSortingModeOrFlipOrder(manga, sort)
        }
    }

    fun setCurrentSettingsAsDefault(applyToExisting: Boolean) {
        val manga = successState?.manga ?: return
        viewModelScope.launch {
            appScope.launch {
                libraryPreferences.setChapterSettingsDefault(manga)
                if (applyToExisting) {
                    setMangaDefaultChapterFlags.awaitAll()
                }
            }.join()
            snackbarHostState.showSnackbar(message = context.stringResource(MR.strings.chapter_settings_updated))
        }
    }

    fun resetToDefaultSettings() {
        val manga = successState?.manga ?: return
        viewModelScope.launch {
            setMangaDefaultChapterFlags.await(manga)
        }
    }

    fun toggleSelection(
        item: ChapterList.Item,
        selected: Boolean,
        fromLongPress: Boolean = false,
    ) {
        val chapters = successState?.processedChapters ?: return
        val selectedIndex = chapters.indexOfFirst { it.id == item.chapter.id }
        if (selectedIndex < 0) return

        // Read from the ids, as the state catches up with a selection only after it's been made
        val selectedIds = HashSet(selectedChapterIds.value)
        if ((item.id in selectedIds) == selected) return

        val firstSelection = chapters.none { it.id in selectedIds }
        selectedIds.addOrRemove(item.id, selected)

        if (selected && fromLongPress) {
            if (firstSelection) {
                selectedPositions[0] = selectedIndex
                selectedPositions[1] = selectedIndex
            } else {
                // Try to select the items in-between when possible
                val range: IntRange
                if (selectedIndex < selectedPositions[0]) {
                    range = selectedIndex + 1..<selectedPositions[0]
                    selectedPositions[0] = selectedIndex
                } else if (selectedIndex > selectedPositions[1]) {
                    range = (selectedPositions[1] + 1)..<selectedIndex
                    selectedPositions[1] = selectedIndex
                } else {
                    // Just select itself
                    range = IntRange.EMPTY
                }

                range.forEach { selectedIds.add(chapters[it].id) }
            }
        } else if (!fromLongPress) {
            if (!selected) {
                if (selectedIndex == selectedPositions[0]) {
                    selectedPositions[0] = chapters.indexOfFirst { it.id in selectedIds }
                } else if (selectedIndex == selectedPositions[1]) {
                    selectedPositions[1] = chapters.indexOfLast { it.id in selectedIds }
                }
            } else {
                if (selectedIndex < selectedPositions[0]) {
                    selectedPositions[0] = selectedIndex
                } else if (selectedIndex > selectedPositions[1]) {
                    selectedPositions[1] = selectedIndex
                }
            }
        }
        selectedChapterIds.value = selectedIds
    }

    fun toggleAllSelection(selected: Boolean) {
        selectedChapterIds.value = if (selected) allChapters.orEmpty().mapTo(HashSet()) { it.id } else emptySet()
        selectedPositions[0] = -1
        selectedPositions[1] = -1
    }

    fun invertSelection() {
        val selectedIds = selectedChapterIds.value
        selectedChapterIds.value = allChapters.orEmpty().filterNot { it.id in selectedIds }.mapTo(HashSet()) { it.id }
        selectedPositions[0] = -1
        selectedPositions[1] = -1
    }

    // Chapters list - end

    sealed interface Dialog {
        data class ChangeCategory(
            val manga: Manga,
            val initialSelection: List<CheckboxState<Category>>,
        ) : Dialog
        data class DeleteChapters(val chapters: List<Chapter>) : Dialog
        data class DuplicateManga(val manga: Manga, val duplicates: List<MangaWithChapterCount>) : Dialog
        data class Migrate(val target: Manga, val current: Manga) : Dialog
        data class SetFetchInterval(val manga: Manga) : Dialog
        data class ChapterSource(
            val chapterNumber: Double,
            val options: List<ChapterSourceOption>,
            val pickedMangaId: Long?,
            val shownMangaId: Long,
        ) : Dialog

        /**
         * The "choose source" dialog for several selected chapters at once.
         * @param availableMangaIdsByChapter each selected chapter number, and the linked sources that have a copy
         * of it - which chapters picking a source in [sourceOptions] applies to.
         * @param currentMangaIdByChapter each selected chapter number's current pick (or shown copy, if none),
         * the source "find another source" tries to move it away from.
         */
        data class ChapterSourceBatch(
            val availableMangaIdsByChapter: Map<Double, Set<Long>>,
            val currentMangaIdByChapter: Map<Double, Long>,
            val sourceOptions: List<BuildChapterSourceBatchOptions.Option>,
        ) : Dialog

        /** Shown while "find another source" works through a batch's chapters one by one. */
        data class FindAnotherSourceProgress(val done: Int, val total: Int) : Dialog

        /** The split parts a chapter's "N parts" label folds, opened from [ChapterList.Item.foldedParts]. */
        data class FoldedChapterParts(val parts: List<Chapter>) : Dialog
        data class SourceRanking(val sources: List<RankedSourceInfo>) : Dialog
        data class KeepOneSource(val options: List<OneSourceOption>) : Dialog
        data class ConfirmOneSource(val option: OneSourceOption) : Dialog
        data object RemoveFromLibrary : Dialog
        data object SettingsSheet : Dialog
        data object FullCover : Dialog
    }

    fun dismissDialog() {
        dialog.value = null
    }

    fun showDeleteChapterDialog(chapters: List<Chapter>) {
        dialog.value = Dialog.DeleteChapters(chapters)
    }

    fun showSettingsDialog() {
        dialog.value = Dialog.SettingsSheet
    }

    fun showCoverDialog() {
        dialog.value = Dialog.FullCover
    }

    fun showMigrateDialog(duplicate: Manga) {
        val manga = successState?.manga ?: return
        dialog.value = Dialog.Migrate(target = manga, current = duplicate)
    }

    fun setExcludedScanlators(excludedScanlators: Set<String>) {
        viewModelScope.launch {
            setExcludedScanlators.await(mangaId, excludedScanlators)
        }
    }

    private data class MangaAndChapters(
        val manga: Manga,
        val source: Source,
        val sourceName: String,
        val chapters: List<ChapterList.Item>,
    )

    sealed interface State {
        @Immutable
        data object Loading : State

        @Immutable
        data class Success(
            val manga: Manga,
            val source: Source,
            val sourceName: String,
            val isFromSource: Boolean,
            val chapters: List<ChapterList.Item>,
            val availableScanlators: Set<String>,
            val excludedScanlators: Set<String>,
            val trackingCount: Int = 0,
            val hasLoggedInTrackers: Boolean = false,
            val isRefreshingData: Boolean = false,
            val dialog: Dialog? = null,
            val hideMissingChapters: Boolean = false,
            val downloadedOnly: Boolean = false,
        ) : State {
            val processedChapters by lazy {
                chapters.applyFilters(manga).toList()
            }

            val isAnySelected by lazy {
                chapters.fastAny { it.selected }
            }

            val selectedChapters by lazy {
                processedChapters.fastFilter { it.selected }
            }

            val hasUnreadChapters by lazy {
                processedChapters.fastAny { !it.chapter.read }
            }

            val hasReadChapters by lazy {
                chapters.fastAny { it.chapter.read }
            }

            val missingChapterCount by lazy {
                if (hideMissingChapters) return@lazy 0
                processedChapters.fastMap { it.chapter.chapterNumber }.missingChaptersCount()
            }

            val chapterListItems by lazy {
                if (hideMissingChapters) {
                    return@lazy processedChapters
                }

                processedChapters.insertSeparators { before, after ->
                    val (lowerChapter, higherChapter) = if (manga.sortDescending()) {
                        after to before
                    } else {
                        before to after
                    }
                    if (higherChapter == null) return@insertSeparators null

                    if (lowerChapter == null) {
                        floor(higherChapter.chapter.chapterNumber)
                            .toInt()
                            .minus(1)
                            .coerceAtLeast(0)
                    } else {
                        calculateChapterGap(higherChapter.chapter, lowerChapter.chapter)
                    }
                        .takeIf { it > 0 }
                        ?.let { missingCount ->
                            ChapterList.MissingCount(
                                id = "${lowerChapter?.id}-${higherChapter.id}",
                                count = missingCount,
                            )
                        }
                }
            }

            val scanlatorFilterActive: Boolean
                get() = excludedScanlators.intersect(availableScanlators).isNotEmpty()

            val filterActive: Boolean
                get() = scanlatorFilterActive || manga.chaptersFiltered(downloadedOnly)

            /**
             * Applies the view filters to the list of chapters obtained from the database.
             * @return an observable of the list of chapters filtered and sorted.
             */
            private fun List<ChapterList.Item>.applyFilters(manga: Manga): Sequence<ChapterList.Item> {
                val isLocalManga = manga.isLocal()
                val unreadFilter = manga.unreadFilter
                val downloadedFilter = manga.downloadedFilter(downloadedOnly)
                val bookmarkedFilter = manga.bookmarkedFilter
                val chapterSort = getChapterSort(manga)
                return asSequence()
                    .filter { (chapter) -> applyFilter(unreadFilter) { !chapter.read } }
                    .filter { (chapter) -> applyFilter(bookmarkedFilter) { chapter.bookmark } }
                    .filter { applyFilter(downloadedFilter) { it.isDownloaded || isLocalManga } }
                    .sortedWith { (chapter1), (chapter2) -> chapterSort(chapter1, chapter2) }
            }
        }
    }
}

@Immutable
sealed class ChapterList {
    @Immutable
    data class MissingCount(
        val id: String,
        val count: Int,
    ) : ChapterList()

    @Immutable
    data class Item(
        val chapter: Chapter,
        val downloadState: Download.State,
        val selected: Boolean = false,
        /** The linked sources' copies, only set when there's more than one, for the single-chapter dialog. */
        val sourceOptions: List<ChapterSourceOption> = emptyList(),
        /** Every linked source's copy, even when there's only one, for the batch dialog's per-source counts. */
        val allSourceOptions: List<ChapterSourceOption> = emptyList(),
        /** This chapter's split parts, folded into its row because its picked source posts it whole. */
        val foldedParts: List<Chapter> = emptyList(),
    ) : ChapterList() {
        val id = chapter.id
        val isDownloaded = downloadState == Download.State.DOWNLOADED
    }
}

/** PigluReader customization: a linked source's copy of a merged chapter, for the "choose source" dialog. */
@Immutable
data class ChapterSourceOption(
    val chapter: Chapter,
    val mangaId: Long,
    val mangaTitle: String,
    val sourceName: String,
)

/** PigluReader customization: a linked source a merged manga can go back to. */
@Immutable
data class OneSourceOption(
    val option: BackToOneSource.Option,
    val sourceName: String,
)

/** PigluReader customization: what a linked source does for a merged manga, see [MergedSourceRoles]. */
enum class MergedSourceRole { FIRST, NEWEST, RESTING }

/**
 * PigluReader customization: a linked source's rank, for the "source ranking" dialog.
 *
 * @param role null for a source the user pinned or moved, or while no newest source is picked yet.
 */
@Immutable
data class RankedSourceInfo(
    val mangaId: Long,
    val sourceName: String,
    val reason: RankMergedSources.Reason,
    val pinned: Boolean,
    val role: MergedSourceRole?,
)
