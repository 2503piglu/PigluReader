package mihon.feature.collected

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import mihon.core.metro.AppCoroutineScope
import mihon.domain.collect.CollectedSourceControl
import tachiyomi.core.common.preference.TriState
import tachiyomi.domain.collect.model.CollectedCounts
import tachiyomi.domain.collect.model.CollectedManga
import tachiyomi.domain.collect.model.CollectedSource
import tachiyomi.domain.collect.repository.CollectedMangaRepository
import tachiyomi.domain.collect.service.CollectedMangaFilter
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** PigluReader customization: the page with everything that was collected from one source. */
@AssistedInject
class CollectedSourceViewModel(
    @Assisted private val sourceId: Long,
    @Assisted sortByTotalChapters: Boolean,
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val repository: CollectedMangaRepository,
    private val control: CollectedSourceControl,
    private val networkToLocalManga: NetworkToLocalManga,
) : ViewModel() {

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(sourceId: Long, sortByTotalChapters: Boolean): CollectedSourceViewModel
    }

    val filter: StateFlow<CollectedMangaFilter>
        field = MutableStateFlow(
            CollectedMangaFilter(
                if (sortByTotalChapters) {
                    CollectedMangaFilter.Sort.TOTAL_CHAPTERS
                } else {
                    CollectedMangaFilter.Sort.POPULARITY
                },
            ),
        )

    val searchQuery: StateFlow<String?>
        field = MutableStateFlow<String?>(null)

    /** Null until it's known how far the source got. */
    val progress: StateFlow<Progress?> = combine(
        repository.getSourceAsFlow(sourceId),
        repository.getCountsAsFlow(sourceId),
    ) { source, counts -> source?.let { Progress(it, counts) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), null)

    private val allManga = repository.getMangaAsFlow(sourceId)
        .conflate()
        // While details are collected, every manga that's read would list everything again
        .transform {
            emit(it)
            delay(LIST_UPDATE_INTERVAL)
        }

    private val foundUrls: Flow<Set<String>?> = searchQuery
        .debounce { if (it.isNullOrBlank()) 0.milliseconds else SEARCH_DELAY }
        .mapLatest { query -> query?.trim()?.ifEmpty { null }?.let { repository.search(sourceId, it) } }

    /** Null while loading. */
    val manga: StateFlow<List<CollectedManga>?> = combine(allManga, filter, foundUrls) { all, filter, found ->
        filter.apply(all, found)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), null)

    val options: StateFlow<Options> = allManga
        .map { all ->
            Options(
                genres = all.flatMapTo(sortedSetOf(String.CASE_INSENSITIVE_ORDER)) { it.genres }.toList(),
                statuses = all.filter { it.isRead }.mapTo(sortedSetOf<Long>()) { it.status }.toList(),
                types = all.mapNotNullTo(sortedSetOf<String>()) { it.type }.toList(),
            )
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), Options())

    fun setFilter(newFilter: CollectedMangaFilter) {
        filter.value = newFilter
    }

    fun search(query: String?) {
        searchQuery.value = query
    }

    fun filterByGenre(genre: String) {
        searchQuery.value = null
        filter.update { it.withoutFilters().copy(genres = mapOf(genre to TriState.ENABLED_IS)) }
    }

    /** The manga to open, which the app only knows from here on. */
    suspend fun getManga(item: CollectedManga): Manga? {
        return repository.getManga(item.sourceId, item.url)?.let { networkToLocalManga(it) }
    }

    // Outside the page's own scope, so leaving it right after a press doesn't undo the press
    fun refresh() = launchControl { refresh(sourceId) }

    fun pause() = launchControl { pause(sourceId) }

    fun resume() = launchControl { resume(sourceId) }

    fun stop() = launchControl { stop(sourceId) }

    fun retryFailed() = launchControl { retryFailed(sourceId) }

    fun delete() = launchControl { delete(sourceId) }

    private fun launchControl(action: suspend CollectedSourceControl.() -> Unit) {
        appScope.launch { control.action() }
    }

    data class Progress(val source: CollectedSource, val counts: CollectedCounts)

    /** What the source's manga can be filtered by. */
    data class Options(
        val genres: List<String> = emptyList(),
        val statuses: List<Long> = emptyList(),
        val types: List<String> = emptyList(),
    )

    private companion object {
        val LIST_UPDATE_INTERVAL = 2.seconds
        val SEARCH_DELAY = 250.milliseconds
    }
}
