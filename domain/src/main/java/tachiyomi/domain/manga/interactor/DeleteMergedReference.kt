package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.manga.repository.MangaMergeRepository

@Inject
class DeleteMergedReference(
    private val repository: MangaMergeRepository,
) {
    suspend fun await(id: Long) {
        repository.deleteById(id)
    }

    suspend fun awaitAllByMergeId(mergeId: Long) {
        repository.deleteByMergeId(mergeId)
    }
}
