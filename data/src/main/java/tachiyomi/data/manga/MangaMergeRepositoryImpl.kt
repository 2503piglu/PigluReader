package tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.data.Database
import tachiyomi.domain.manga.model.MergedMangaReference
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

    override suspend fun deleteById(id: Long) {
        database.mergedQueries.deleteById(id)
    }

    override suspend fun deleteByMergeId(mergeId: Long) {
        database.mergedQueries.deleteByMergeId(mergeId)
    }

    override suspend fun getAutoMergeSearchedSourceIds(mangaId: Long, since: Instant): Set<Long> {
        return database.auto_merge_searchQueries
            .getSourceIdsSearchedSince(mangaId = mangaId, since = since.toEpochMilliseconds())
            .awaitAsList()
            .toSet()
    }

    override suspend fun recordAutoMergeSearches(mangaId: Long, sourceIds: Collection<Long>, searchedAt: Instant) {
        database.transaction {
            sourceIds.forEach { sourceId ->
                database.auto_merge_searchQueries.upsert(
                    mangaId = mangaId,
                    sourceId = sourceId,
                    searchedAt = searchedAt.toEpochMilliseconds(),
                )
            }
        }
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
