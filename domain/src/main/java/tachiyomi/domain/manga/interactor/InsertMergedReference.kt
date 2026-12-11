package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.repository.MangaMergeRepository

@Inject
class InsertMergedReference(
    private val repository: MangaMergeRepository,
) {
    @IgnorableReturnValue
    suspend fun await(reference: MergedMangaReference): Long? {
        return repository.insert(reference)
    }
}
