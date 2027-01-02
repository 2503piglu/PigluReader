package tachiyomi.domain.manga.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.model.MergedSourceRankStat
import kotlin.time.Instant

interface MangaMergeRepository {
    suspend fun getReferencesByMergeId(mergeId: Long): List<MergedMangaReference>

    suspend fun getMangaIdsByMergeId(mergeId: Long): List<Long>

    suspend fun getMergeIdByMangaId(mangaId: Long): Long?

    suspend fun insert(reference: MergedMangaReference): Long?

    /** Sets whether [mangaId] is checked on every update of [mergeId], or rests. */
    suspend fun setChapterUpdates(mergeId: Long, mangaId: Long, getChapterUpdates: Boolean)

    suspend fun deleteById(id: Long)

    suspend fun deleteByMergeId(mergeId: Long)

    /**
     * Puts linked manga [mangaId] in the library in merged entry [mergeId]'s place, with everything the user set or
     * read on it. The links are kept for [undoSplit]. Either all of this happens or none of it.
     */
    suspend fun split(mergeId: Long, mangaId: Long)

    /**
     * Puts the merged entry that [mangaId] was split from back in the library in its place, and returns its id. Returns
     * null if [mangaId] isn't in the library on its own because of [split].
     */
    suspend fun undoSplit(mangaId: Long): Long?

    /** The manga in the library in the place of a merged entry, because of [split]. */
    suspend fun getSplitMangaIds(): Set<Long>

    fun getSplitMangaIdsAsFlow(): Flow<Set<Long>>

    /** The sources auto-merge searched for library entry [mangaId] at or after [since]. */
    suspend fun getAutoMergeSearchedSourceIds(mangaId: Long, since: Instant): Set<Long>

    /** @param matchesBySource the id of the manga found on each searched source, or null where there was none. */
    suspend fun recordAutoMergeSearches(mangaId: Long, matchesBySource: Map<Long, Long?>, searchedAt: Instant)

    /** The manga auto-merge found for library entry [mangaId] on other sources, linked or not. */
    suspend fun getAutoMergeMatches(mangaId: Long): List<Long>

    /** The manga id of the linked source whose copy the user chose to use for each chapter number, by chapter number. */
    suspend fun getChapterPicks(mergeId: Long): Map<Double, Long>

    /** Remembers that [mangaId]'s copy of chapter [chapterNumber] is the one to use for merged entry [mergeId]. */
    suspend fun setChapterPick(mergeId: Long, chapterNumber: Double, mangaId: Long)

    /** Forgets the remembered pick, if any, for [mergeId]'s chapter [chapterNumber]. */
    suspend fun clearChapterPick(mergeId: Long, chapterNumber: Double)

    /** How well each of [mergeId]'s linked sources has done, for [tachiyomi.domain.manga.interactor.RankMergedSources]. */
    suspend fun getRankStats(mergeId: Long): List<MergedSourceRankStat>

    /** How well each source has done over every merged manga it's linked to, by source id. */
    suspend fun getRankStatsBySource(): Map<Long, MergedSourceRankStat>

    /** Records that [mangaId] was checked, crediting [wins] races it was first for and [races] it took part in. */
    suspend fun recordSourceCheck(
        mergeId: Long,
        mangaId: Long,
        wins: Long,
        races: Long,
        hadOnlyPlaceholders: Boolean,
        fetchDurationMs: Long,
        checkedAt: Instant,
    )

    /**
     * Credits [mangaId] for [wins] of the [races] it took part in, without marking it as checked - for a source
     * that already had a chapter number another, just-checked source turned out to also have.
     */
    suspend fun creditSourceRace(mergeId: Long, mangaId: Long, wins: Long, races: Long)

    /** Records that checking [mangaId] failed outright, counting against it in the ranking. */
    suspend fun recordSourceCheckFailure(mergeId: Long, mangaId: Long, checkedAt: Instant)

    /** Records whether [mangaId]'s pages actually loaded, from reading or from "find another source". */
    suspend fun recordPageResult(mergeId: Long, mangaId: Long, success: Boolean)

    /** Pins or unpins [mangaId] to the top of [mergeId]'s ranking. */
    suspend fun setSourcePinned(mergeId: Long, mangaId: Long, pinned: Boolean)

    /** Overrides [mangaId]'s place in [mergeId]'s ranking, or clears the override when null. */
    suspend fun setSourceManualOrder(mergeId: Long, mangaId: Long, order: Long?)

    /** The linked sources already rejected for [mergeId]'s chapter [chapterNumber] by "find another source". */
    suspend fun getChapterRejections(mergeId: Long, chapterNumber: Double): Set<Long>

    /** Remembers that [mangaId]'s copy of [mergeId]'s chapter [chapterNumber] was rejected, and counts against it. */
    suspend fun addChapterRejection(mergeId: Long, chapterNumber: Double, mangaId: Long, rejectedAt: Instant)

    /** Forgets every rejection for [mergeId]'s chapter [chapterNumber], so "find another source" can start over. */
    suspend fun clearChapterRejections(mergeId: Long, chapterNumber: Double)

    /** The split-part chapter numbers folded into each of [mergeId]'s base chapter numbers, by base number. */
    suspend fun getChapterFolds(mergeId: Long): Map<Double, Set<Double>>

    /** Folds [partChapterNumbers] into [mergeId]'s chapter [baseChapterNumber], replacing any earlier fold for it. */
    suspend fun foldChapterParts(mergeId: Long, baseChapterNumber: Double, partChapterNumbers: Set<Double>)

    /** Unfolds every part currently folded into [mergeId]'s chapter [baseChapterNumber]. */
    suspend fun clearChapterFold(mergeId: Long, baseChapterNumber: Double)
}
