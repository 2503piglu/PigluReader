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
