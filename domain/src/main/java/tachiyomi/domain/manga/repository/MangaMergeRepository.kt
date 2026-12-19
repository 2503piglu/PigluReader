package tachiyomi.domain.manga.repository

import tachiyomi.domain.manga.model.MergedMangaReference
import kotlin.time.Instant

interface MangaMergeRepository {
    suspend fun getReferencesByMergeId(mergeId: Long): List<MergedMangaReference>

    suspend fun getMangaIdsByMergeId(mergeId: Long): List<Long>

    suspend fun getMergeIdByMangaId(mangaId: Long): Long?

    suspend fun insert(reference: MergedMangaReference): Long?

    suspend fun deleteById(id: Long)

    suspend fun deleteByMergeId(mergeId: Long)

    /** The sources auto-merge searched for library entry [mangaId] at or after [since]. */
    suspend fun getAutoMergeSearchedSourceIds(mangaId: Long, since: Instant): Set<Long>

    suspend fun recordAutoMergeSearches(mangaId: Long, sourceIds: Collection<Long>, searchedAt: Instant)
}
