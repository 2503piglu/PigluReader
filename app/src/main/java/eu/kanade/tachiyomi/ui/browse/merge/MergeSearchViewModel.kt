package eu.kanade.tachiyomi.ui.browse.merge

import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import mihon.domain.manga.interactor.CreateMerge
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.source.service.SourceManager

/**
 * PigluReader customization: lets the user pick a result from a title search across every
 * installed source and link it into [mangaId]'s library entry as another source to check for
 * new chapters (see [CreateMerge]).
 */
@AssistedInject
class MergeSearchViewModel(
    @Assisted val mangaId: Long,
    sourcePreferences: SourcePreferences,
    sourceManager: SourceManager,
    extensionManager: ExtensionManager,
    networkToLocalManga: NetworkToLocalManga,
    private val getMangaById: GetManga,
    preferences: SourcePreferences,
    private val createMerge: CreateMerge,
    private val mangaMergeRepository: MangaMergeRepository,
) : SearchViewModel(
    sourcePreferences = sourcePreferences,
    sourceManager = sourceManager,
    extensionManager = extensionManager,
    networkToLocalManga = networkToLocalManga,
    getManga = getMangaById,
    preferences = preferences,
) {
    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(mangaId: Long): MergeSearchViewModel
    }

    private val _mergedMangaId = MutableStateFlow<Long?>(null)
    val mergedMangaId = _mergedMangaId.asStateFlow()

    init {
        viewModelScope.launch {
            val manga = getMangaById.await(mangaId)!!
            updateState {
                it.copy(from = manga, searchQuery = manga.title)
            }
            search()
        }
    }

    fun mergeWith(target: Manga) {
        viewModelScope.launch {
            val current = getMangaById.await(mangaId) ?: return@launch
            val merged = createMerge.await(current, target)
            // The user picked this source by hand, so it's checked whichever source is newest
            mangaMergeRepository.setSourcePinned(merged.id, target.id, pinned = true)
            _mergedMangaId.value = merged.id
        }
    }
}
