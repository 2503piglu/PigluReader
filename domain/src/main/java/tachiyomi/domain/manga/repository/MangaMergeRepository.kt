package tachiyomi.domain.manga.repository

import tachiyomi.domain.manga.model.MergedMangaReference

interface MangaMergeRepository {
    suspend fun getReferencesByMergeId(mergeId: Long): List<MergedMangaReference>

    suspend fun getMangaIdsByMergeId(mergeId: Long): List<Long>

    suspend fun getMergeIdByMangaId(mangaId: Long): Long?

    suspend fun insert(reference: MergedMangaReference): Long?

    suspend fun deleteById(id: Long)

    suspend fun deleteByMergeId(mergeId: Long)
}
