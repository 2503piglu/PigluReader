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

    /** The manga id of the linked source whose copy the user chose to use for each chapter number, by chapter number. */
    suspend fun getChapterPicks(mergeId: Long): Map<Double, Long>

    /** Remembers that [mangaId]'s copy of chapter [chapterNumber] is the one to use for merged entry [mergeId]. */
    suspend fun setChapterPick(mergeId: Long, chapterNumber: Double, mangaId: Long)

    /** Forgets the remembered pick, if any, for [mergeId]'s chapter [chapterNumber]. */
    suspend fun clearChapterPick(mergeId: Long, chapterNumber: Double)
}
