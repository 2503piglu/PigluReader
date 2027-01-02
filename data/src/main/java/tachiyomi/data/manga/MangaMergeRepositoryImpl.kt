package tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.model.MergedSourceRankStat
import tachiyomi.domain.manga.repository.MangaMergeRepository
import kotlin.time.Instant

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class MangaMergeRepositoryImpl(
    private val database: Database,
) : MangaMergeRepository {

    override suspend fun getReferencesByMergeId(mergeId: Long): List<MergedMangaReference> {
        return database.mergedQueries
            .getReferencesByMergeId(mergeId, ::mapReference)
            .awaitAsList()
    }

    override suspend fun getMangaIdsByMergeId(mergeId: Long): List<Long> {
        return database.mergedQueries
            .getMangaIdsByMergeId(mergeId)
            .awaitAsList()
    }

    override suspend fun getMergeIdByMangaId(mangaId: Long): Long? {
        return database.mergedQueries
            .getMergeIdByMangaId(mangaId)
            .awaitAsOneOrNull()
    }

    override suspend fun insert(reference: MergedMangaReference): Long? {
        return database.transactionWithResult {
            database.mergedQueries.insert(
                mergeId = reference.mergeId,
                mangaId = reference.mangaId,
                getChapterUpdates = reference.getChapterUpdates,
                isInfoManga = reference.isInfoManga,
            )
            database.mergedQueries.selectLastInsertedRowId().awaitAsOneOrNull()
        }
    }

    override suspend fun setChapterUpdates(mergeId: Long, mangaId: Long, getChapterUpdates: Boolean) {
        database.mergedQueries.setChapterUpdates(
            getChapterUpdates = getChapterUpdates,
            mergeId = mergeId,
            mangaId = mangaId,
        )
    }

    override suspend fun deleteById(id: Long) {
        database.mergedQueries.deleteById(id)
    }

    override suspend fun deleteByMergeId(mergeId: Long) {
        database.mergedQueries.deleteByMergeId(mergeId)
    }

    override suspend fun split(mergeId: Long, mangaId: Long) {
        val queries = database.merged_splitQueries
        database.transaction {
            queries.copyReadMarks(mangaId = mangaId, mergeId = mergeId)
            queries.copyBookmarks(mangaId = mangaId, mergeId = mergeId)
            queries.copyProgress(mergeId = mergeId, mangaId = mangaId)
            queries.copyHistory(mangaId = mangaId, mergeId = mergeId)
            queries.deleteCopiedHistory(mangaId = mangaId, mergeId = mergeId)
            moveEntry(fromId = mergeId, toId = mangaId)
            queries.insert(mangaId = mangaId, mergeId = mergeId)
            queries.favoriteKept(mergeId = mergeId, mangaId = mangaId)
            queries.unfavorite(mergeId)
        }
    }

    override suspend fun undoSplit(mangaId: Long): Long? {
        val queries = database.merged_splitQueries
        return database.transactionWithResult {
            val mergeId = queries.getMergeIdByMangaId(mangaId).awaitAsOneOrNull() ?: return@transactionWithResult null
            moveEntry(fromId = mangaId, toId = mergeId)
            queries.favoriteMerged(mergeId)
            queries.unfavorite(mangaId)
            queries.delete(mergeId)
            mergeId
        }
    }

    private suspend fun moveEntry(fromId: Long, toId: Long) {
        val queries = database.merged_splitQueries
        queries.copyEntrySettings(fromId = fromId, toId = toId)
        queries.clearCategories(toId)
        queries.copyCategories(toId = toId, fromId = fromId)
        queries.clearReplacedTracks(toId = toId, fromId = fromId)
        queries.moveTracks(toId = toId, fromId = fromId)
    }

    override suspend fun getSplitMangaIds(): Set<Long> {
        return database.merged_splitQueries.getMangaIds().awaitAsList().toSet()
    }

    override fun getSplitMangaIdsAsFlow(): Flow<Set<Long>> {
        return database.merged_splitQueries.getMangaIds().subscribeToList().map { it.toSet() }
    }

    override suspend fun getAutoMergeSearchedSourceIds(mangaId: Long, since: Instant): Set<Long> {
        return database.auto_merge_searchQueries
            .getSourceIdsSearchedSince(mangaId = mangaId, since = since.toEpochMilliseconds())
            .awaitAsList()
            .toSet()
    }

    override suspend fun recordAutoMergeSearches(
        mangaId: Long,
        matchesBySource: Map<Long, Long?>,
        searchedAt: Instant,
    ) {
        database.transaction {
            matchesBySource.forEach { (sourceId, matchMangaId) ->
                database.auto_merge_searchQueries.upsert(
                    mangaId = mangaId,
                    sourceId = sourceId,
                    searchedAt = searchedAt.toEpochMilliseconds(),
                    matchMangaId = matchMangaId,
                )
            }
        }
    }

    override suspend fun getAutoMergeMatches(mangaId: Long): List<Long> {
        return database.auto_merge_searchQueries
            .getMatchMangaIds(mangaId)
            .awaitAsList()
    }

    override suspend fun getChapterPicks(mergeId: Long): Map<Double, Long> {
        return database.merged_chapter_pickQueries
            .getPicksByMergeId(mergeId)
            .awaitAsList()
            .associate { it.chapter_number to it.manga_id }
    }

    override suspend fun setChapterPick(mergeId: Long, chapterNumber: Double, mangaId: Long) {
        database.merged_chapter_pickQueries.upsert(
            mergeId = mergeId,
            chapterNumber = chapterNumber,
            mangaId = mangaId,
        )
    }

    override suspend fun clearChapterPick(mergeId: Long, chapterNumber: Double) {
        database.merged_chapter_pickQueries.delete(mergeId = mergeId, chapterNumber = chapterNumber)
    }

    override suspend fun getRankStats(mergeId: Long): List<MergedSourceRankStat> {
        return database.merged_source_rankQueries
            .getByMergeId(mergeId)
            .awaitAsList()
            .map {
                MergedSourceRankStat(
                    mangaId = it.manga_id,
                    firstSeenWins = it.first_seen_wins,
                    races = it.races,
                    realPageSuccesses = it.real_page_successes,
                    realPageChecks = it.real_page_checks,
                    totalFetchMs = it.total_fetch_ms,
                    fetchCount = it.fetch_count,
                    consecutiveFailures = it.consecutive_failures,
                    lastCheckHadOnlyPlaceholders = it.had_only_placeholders,
                    lastCheckedAt = it.last_checked_at?.let(Instant::fromEpochMilliseconds),
                    pinned = it.pinned,
                    manualOrder = it.manual_order,
                )
            }
    }

    override suspend fun getRankStatsBySource(): Map<Long, MergedSourceRankStat> {
        return database.merged_source_rankQueries
            .getTotalsBySource()
            .awaitAsList()
            .associate {
                it.source_id to MergedSourceRankStat(
                    mangaId = -1,
                    firstSeenWins = it.first_seen_wins ?: 0,
                    races = it.races ?: 0,
                    realPageSuccesses = it.real_page_successes ?: 0,
                    realPageChecks = it.real_page_checks ?: 0,
                    totalFetchMs = it.total_fetch_ms ?: 0,
                    fetchCount = it.fetch_count ?: 0,
                )
            }
    }

    override suspend fun recordSourceCheck(
        mergeId: Long,
        mangaId: Long,
        wins: Long,
        races: Long,
        hadOnlyPlaceholders: Boolean,
        fetchDurationMs: Long,
        checkedAt: Instant,
    ) {
        database.merged_source_rankQueries.recordCheckSuccess(
            mergeId = mergeId,
            mangaId = mangaId,
            wins = wins,
            races = races,
            hadOnlyPlaceholders = hadOnlyPlaceholders,
            fetchDurationMs = fetchDurationMs,
            checkedAt = checkedAt.toEpochMilliseconds(),
        )
    }

    override suspend fun creditSourceRace(mergeId: Long, mangaId: Long, wins: Long, races: Long) {
        database.merged_source_rankQueries.creditRace(mergeId = mergeId, mangaId = mangaId, wins = wins, races = races)
    }

    override suspend fun recordSourceCheckFailure(mergeId: Long, mangaId: Long, checkedAt: Instant) {
        database.merged_source_rankQueries.recordCheckFailure(
            mergeId = mergeId,
            mangaId = mangaId,
            checkedAt = checkedAt.toEpochMilliseconds(),
        )
    }

    override suspend fun recordPageResult(mergeId: Long, mangaId: Long, success: Boolean) {
        if (success) {
            database.merged_source_rankQueries.recordPageSuccess(mergeId = mergeId, mangaId = mangaId)
        } else {
            database.merged_source_rankQueries.recordPageFailure(mergeId = mergeId, mangaId = mangaId)
        }
    }

    override suspend fun setSourcePinned(mergeId: Long, mangaId: Long, pinned: Boolean) {
        database.merged_source_rankQueries.setPinned(mergeId = mergeId, mangaId = mangaId, pinned = pinned)
    }

    override suspend fun setSourceManualOrder(mergeId: Long, mangaId: Long, order: Long?) {
        database.merged_source_rankQueries.setManualOrder(mergeId = mergeId, mangaId = mangaId, order = order)
    }

    override suspend fun getChapterRejections(mergeId: Long, chapterNumber: Double): Set<Long> {
        return database.merged_chapter_rejectionQueries
            .getByMergeAndChapter(mergeId, chapterNumber)
            .awaitAsList()
            .toSet()
    }

    override suspend fun addChapterRejection(mergeId: Long, chapterNumber: Double, mangaId: Long, rejectedAt: Instant) {
        database.merged_chapter_rejectionQueries.insert(
            mergeId = mergeId,
            chapterNumber = chapterNumber,
            mangaId = mangaId,
            rejectedAt = rejectedAt.toEpochMilliseconds(),
        )
    }

    override suspend fun clearChapterRejections(mergeId: Long, chapterNumber: Double) {
        database.merged_chapter_rejectionQueries.clearByMergeAndChapter(
            mergeId = mergeId,
            chapterNumber = chapterNumber,
        )
    }

    override suspend fun getChapterFolds(mergeId: Long): Map<Double, Set<Double>> {
        return database.merged_chapter_foldQueries
            .getByMergeId(mergeId)
            .awaitAsList()
            .groupBy({ it.base_chapter_number }, { it.part_chapter_number })
            .mapValues { (_, partNumbers) -> partNumbers.toSet() }
    }

    override suspend fun foldChapterParts(mergeId: Long, baseChapterNumber: Double, partChapterNumbers: Set<Double>) {
        database.transaction {
            partChapterNumbers.forEach { partChapterNumber ->
                database.merged_chapter_foldQueries.insert(
                    mergeId = mergeId,
                    baseChapterNumber = baseChapterNumber,
                    partChapterNumber = partChapterNumber,
                )
            }
        }
    }

    override suspend fun clearChapterFold(mergeId: Long, baseChapterNumber: Double) {
        database.merged_chapter_foldQueries.clearByMergeAndBase(
            mergeId = mergeId,
            baseChapterNumber = baseChapterNumber,
        )
    }

    private fun mapReference(
        id: Long,
        mergeId: Long,
        mangaId: Long,
        getChapterUpdates: Boolean,
        isInfoManga: Boolean,
    ): MergedMangaReference = MergedMangaReference(
        id = id,
        mergeId = mergeId,
        mangaId = mangaId,
        getChapterUpdates = getChapterUpdates,
        isInfoManga = isInfoManga,
    )
}
