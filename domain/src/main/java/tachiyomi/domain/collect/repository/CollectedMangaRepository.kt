package tachiyomi.domain.collect.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.collect.model.CollectedCounts
import tachiyomi.domain.collect.model.CollectedDetails
import tachiyomi.domain.collect.model.CollectedManga
import tachiyomi.domain.collect.model.CollectedSource
import tachiyomi.domain.manga.model.Manga
import kotlin.time.Instant

interface CollectedMangaRepository {

    suspend fun getSource(sourceId: Long): CollectedSource?

    fun getSourceAsFlow(sourceId: Long): Flow<CollectedSource?>

    /** The source to work on now, the one started first. */
    suspend fun getRunningSource(): CollectedSource?

    suspend fun saveSource(source: CollectedSource)

    /** Returns false if [sourceId]'s status wasn't [from], so a pause isn't undone by a run that just ended. */
    suspend fun changeStatus(sourceId: Long, from: Set<CollectedSource.Status>, to: CollectedSource.Status): Boolean

    suspend fun saveStep(sourceId: Long, step: CollectedSource.Step, page: Int)

    suspend fun finish(sourceId: Long)

    /** Deletes the source and all its manga. */
    suspend fun deleteSource(sourceId: Long)

    /**
     * Saves a page of [sourceId]'s list. Manga that are new wait for their details.
     *
     * @param isPopularList whether their order is their popularity.
     * @param runStartedAt manga listed since then were already on another page of this run.
     * @return how many weren't listed in this run before.
     */
    suspend fun saveListed(
        sourceId: Long,
        manga: List<Manga>,
        isPopularList: Boolean,
        runStartedAt: Instant,
        listedAt: Instant,
    ): Int

    /** Forgets the popularity of manga that weren't listed since [runStartedAt]. */
    suspend fun clearOldPopularity(sourceId: Long, runStartedAt: Instant)

    /** Up to [limit] manga waiting for their details, the ones that failed before last. */
    suspend fun getWaiting(sourceId: Long, limit: Int): List<Manga>

    /** Returns whether its chapters changed since they were read before. */
    suspend fun saveDetails(details: CollectedDetails, readAt: Instant): Boolean

    /** Lets manga [url] wait for another try, or after [maxTries] puts it in the list of failed ones. */
    suspend fun saveFailure(sourceId: Long, url: String, maxTries: Int)

    suspend fun retryFailed(sourceId: Long)

    /** Lets every manga that isn't finished wait for its details again. */
    suspend fun readUnfinishedAgain(sourceId: Long)

    /** Among [urls], the ones read since [since]. */
    suspend fun getReadSince(sourceId: Long, urls: List<String>, since: Instant): Set<String>

    fun getCountsAsFlow(sourceId: Long): Flow<CollectedCounts>

    fun getMangaAsFlow(sourceId: Long): Flow<List<CollectedManga>>

    /** What's saved of a manga, to open it with. */
    suspend fun getManga(sourceId: Long, url: String): Manga?

    /** The urls of the manga with [text] in a title, a name, the genres or the description. */
    suspend fun search(sourceId: Long, text: String): Set<String>
}
