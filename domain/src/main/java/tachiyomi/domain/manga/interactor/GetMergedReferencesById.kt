package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.repository.MangaMergeRepository

@Inject
class GetMergedReferencesById(
    private val repository: MangaMergeRepository,
) {
    suspend fun await(mergeId: Long): List<MergedMangaReference> {
        return repository.getReferencesByMergeId(mergeId)
    }
}
