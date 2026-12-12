package mihon.domain.manga.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.source.model.MERGED_SOURCE_ID

/**
 * PigluReader customization: the set of source ids that actually back something in the library,
 * so the Extensions screen can tell a source apart from one that's installed but unused. A
 * merged entry counts every one of its linked sources rather than the virtual "Merged" id.
 */
@Inject
class GetInUseSourceIds(
    private val getLibraryManga: GetLibraryManga,
    private val getManga: GetManga,
    private val mangaMergeRepository: MangaMergeRepository,
) {

    suspend fun await(): Set<Long> {
        return getLibraryManga.await()
            .map { it.manga }
            .flatMapTo(mutableSetOf()) { manga ->
                if (manga.source == MERGED_SOURCE_ID) {
                    mangaMergeRepository.getMangaIdsByMergeId(manga.id)
                        .mapNotNull { getManga.await(it)?.source }
                } else {
                    listOf(manga.source)
                }
            }
    }
}
