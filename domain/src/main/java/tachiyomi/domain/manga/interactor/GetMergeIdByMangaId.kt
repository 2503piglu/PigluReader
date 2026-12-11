package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.manga.repository.MangaMergeRepository

@Inject
class GetMergeIdByMangaId(
    private val repository: MangaMergeRepository,
) {
    suspend fun await(mangaId: Long): Long? {
        return repository.getMergeIdByMangaId(mangaId)
    }
}
