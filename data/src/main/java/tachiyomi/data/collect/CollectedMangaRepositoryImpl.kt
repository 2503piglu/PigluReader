package tachiyomi.data.collect

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import tachiyomi.data.Collected_source
import tachiyomi.data.Database
import tachiyomi.data.GetMangaBySource
import tachiyomi.data.subscribeToList
import tachiyomi.data.subscribeToOneOrNull
import tachiyomi.domain.collect.model.CollectedCounts
import tachiyomi.domain.collect.model.CollectedDetails
import tachiyomi.domain.collect.model.CollectedManga
import tachiyomi.domain.collect.model.CollectedSource
import tachiyomi.domain.collect.repository.CollectedMangaRepository
import tachiyomi.domain.manga.model.Manga
import kotlin.time.Instant

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class CollectedMangaRepositoryImpl(
    private val database: Database,
) : CollectedMangaRepository {

    private val queries get() = database.collectedQueries

    override suspend fun getSource(sourceId: Long): CollectedSource? {
        return queries.getSource(sourceId).awaitAsOneOrNull()?.toModel()
    }

    override fun getSourceAsFlow(sourceId: Long): Flow<CollectedSource?> {
        return queries.getSource(sourceId).subscribeToOneOrNull().map { it?.toModel() }
    }

    override suspend fun getRunningSource(): CollectedSource? {
        return queries.getRunningSource().awaitAsOneOrNull()?.toModel()
    }

    override suspend fun saveSource(source: CollectedSource) {
        queries.upsertSource(
            sourceId = source.id,
            name = source.name,
            status = source.status.name,
            step = source.step.name,
            page = source.page.toLong(),
            isRefresh = source.isRefresh,
            startedAt = source.startedAt.toEpochMilliseconds(),
            collectedAt = source.collectedAt?.toEpochMilliseconds(),
        )
    }

    override suspend fun changeStatus(
        sourceId: Long,
        from: Set<CollectedSource.Status>,
        to: CollectedSource.Status,
    ): Boolean {
        return database.transactionWithResult {
            val status = queries.getSource(sourceId).awaitAsOneOrNull()?.toModel()?.status
            if (status !in from) return@transactionWithResult false
            queries.changeStatus(
                newStatus = to.name,
                sourceId = sourceId,
                oldStatuses = from.map { it.name },
            )
            true
        }
    }

    override suspend fun saveStep(sourceId: Long, step: CollectedSource.Step, page: Int) {
        queries.saveStep(step = step.name, page = page.toLong(), sourceId = sourceId)
    }

    override suspend fun finish(sourceId: Long) {
        queries.finish(sourceId)
    }

    override suspend fun deleteSource(sourceId: Long) {
        queries.deleteSource(sourceId)
    }

    override suspend fun saveListed(
        sourceId: Long,
        manga: List<Manga>,
        isPopularList: Boolean,
        runStartedAt: Instant,
        listedAt: Instant,
    ): Int {
        val since = runStartedAt.toEpochMilliseconds()
        return database.transactionWithResult {
            val listedBefore = queries.getListedSince(sourceId, since, manga.map { it.url }).awaitAsList().toSet()
            val newlyListed = manga.distinctBy { it.url }.filterNot { it.url in listedBefore }
            val ranked = if (isPopularList) queries.countPopularSince(sourceId, since).awaitAsOne() else 0
            newlyListed.forEachIndexed { index, item ->
                queries.upsertListed(
                    sourceId = sourceId,
                    url = item.url,
                    listedAt = listedAt.toEpochMilliseconds(),
                    popularRank = (ranked + index + 1).takeIf { isPopularList },
                    title = item.title,
                    cover = item.thumbnailUrl,
                    memo = item.memo.toString(),
                )
            }
            newlyListed.size
        }
    }

    override suspend fun clearOldPopularity(sourceId: Long, runStartedAt: Instant) {
        queries.clearOldPopularity(sourceId = sourceId, since = runStartedAt.toEpochMilliseconds())
    }

    override suspend fun getWaiting(sourceId: Long, limit: Int): List<Manga> {
        return queries.getWaiting(sourceId, limit.toLong(), savedMangaMapper(sourceId)).awaitAsList()
    }

    override suspend fun saveDetails(details: CollectedDetails, readAt: Instant): Boolean {
        val manga = details.manga
        val chapters = details.chapters
        return database.transactionWithResult {
            val before = queries.getChapterFacts(manga.source, manga.url).awaitAsOneOrNull()
            queries.saveDetails(
                readAt = readAt.toEpochMilliseconds(),
                totalChapters = chapters.totalChapters?.toLong(),
                newestChapter = chapters.newestChapter,
                newestChapterAt = chapters.newestChapterAt?.toEpochMilliseconds(),
                firstChapterAt = chapters.firstChapterAt?.toEpochMilliseconds(),
                usualDaysBetween = chapters.usualDaysBetween,
                status = manga.status,
                type = details.type,
                title = manga.title,
                author = manga.author,
                artist = manga.artist,
                cover = manga.thumbnailUrl,
                link = details.link,
                genres = manga.genre?.joinToString(SEPARATOR)?.ifEmpty { null },
                missingChapters = chapters.missingChapters
                    .joinToString(SEPARATOR) { if (it.first == it.last) "${it.first}" else "${it.first}-${it.last}" }
                    .ifEmpty { null },
                scanlators = chapters.scanlators.joinToString(SEPARATOR).ifEmpty { null },
                otherTitles = details.otherTitles,
                memo = manga.memo.toString(),
                description = manga.description,
                sourceId = manga.source,
                url = manga.url,
            )
            before == null ||
                before.total_chapters != chapters.totalChapters?.toLong() ||
                before.newest_chapter != chapters.newestChapter ||
                before.newest_chapter_at != chapters.newestChapterAt?.toEpochMilliseconds()
        }
    }

    override suspend fun saveFailure(sourceId: Long, url: String, maxTries: Int) {
        queries.saveFailure(maxTries = maxTries.toLong(), sourceId = sourceId, url = url)
    }

    override suspend fun retryFailed(sourceId: Long) {
        queries.retryFailed(sourceId)
    }

    override suspend fun readUnfinishedAgain(sourceId: Long) {
        queries.readUnfinishedAgain(sourceId)
    }

    override suspend fun getReadSince(sourceId: Long, urls: List<String>, since: Instant): Set<String> {
        return queries.getReadSince(sourceId, since.toEpochMilliseconds(), urls).awaitAsList().toSet()
    }

    override fun getCountsAsFlow(sourceId: Long): Flow<CollectedCounts> {
        return queries.getCounts(sourceId).subscribeToList().map { rows ->
            val countByState = rows.associate { it.read_state to it.count.toInt() }
            CollectedCounts(
                waiting = countByState[STATE_WAITING] ?: 0,
                read = countByState[STATE_READ] ?: 0,
                failed = countByState[STATE_FAILED] ?: 0,
            )
        }
    }

    override fun getMangaAsFlow(sourceId: Long): Flow<List<CollectedManga>> {
        return queries.getMangaBySource(sourceId).subscribeToList().map { rows ->
            rows.map { it.toModel(sourceId) }
        }
    }

    override suspend fun getManga(sourceId: Long, url: String): Manga? {
        return queries.getManga(sourceId, url, savedMangaMapper(sourceId)).awaitAsOneOrNull()
    }

    override suspend fun search(sourceId: Long, text: String): Set<String> {
        return queries.search(sourceId = sourceId, text = text).awaitAsList().toSet()
    }

    private fun Collected_source.toModel() = CollectedSource(
        id = source_id,
        name = name,
        status = CollectedSource.Status.valueOf(status),
        step = CollectedSource.Step.valueOf(step),
        page = page.toInt(),
        isRefresh = is_refresh,
        startedAt = Instant.fromEpochMilliseconds(started_at),
        collectedAt = collected_at?.let(Instant::fromEpochMilliseconds),
    )

    private fun GetMangaBySource.toModel(sourceId: Long) = CollectedManga(
        sourceId = sourceId,
        url = url,
        title = title,
        author = author,
        artist = artist,
        genres = genres?.split(SEPARATOR).orEmpty(),
        status = status,
        type = type,
        thumbnailUrl = cover,
        popularRank = popular_rank?.toInt(),
        totalChapters = total_chapters?.toInt(),
        newestChapter = newest_chapter,
        newestChapterAt = newest_chapter_at?.let(Instant::fromEpochMilliseconds),
        firstChapterAt = first_chapter_at?.let(Instant::fromEpochMilliseconds),
        usualDaysBetween = usual_days_between,
        missingChapters = missing_chapters,
        scanlators = scanlators,
        isRead = read_state == STATE_READ,
        isFailed = read_state == STATE_FAILED,
        isInLibrary = in_library,
    )

    private fun savedMangaMapper(sourceId: Long) = {
            url: String,
            title: String,
            author: String?,
            artist: String?,
            genres: String?,
            status: Long,
            cover: String?,
            memo: String,
            description: String?,
        ->
        Manga.create().copy(
            source = sourceId,
            url = url,
            title = title,
            author = author,
            artist = artist,
            genre = genres?.split(SEPARATOR),
            status = status,
            thumbnailUrl = cover,
            memo = Json.parseToJsonElement(memo).jsonObject,
            description = description,
        )
    }

    private companion object {
        const val STATE_WAITING = 0L
        const val STATE_READ = 1L
        const val STATE_FAILED = 2L
        const val SEPARATOR = ", "
    }
}
