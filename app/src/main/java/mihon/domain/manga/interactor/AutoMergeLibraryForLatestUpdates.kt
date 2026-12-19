package mihon.domain.manga.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.domain.manga.model.toDomainManga
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.source.model.MERGED_SOURCE_ID
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * PigluReader customization: for every favorited manga, searches each of the user's enabled
 * sources by title and links any confident match in as another merge source (see [CreateMerge]),
 * so the whole library benefits from "whichever source posts first" without merging titles
 * one at a time. Only an exact (normalized) match with one of the titles the manga already has on its linked
 * sources is linked, to avoid merging the wrong manga under a similar name.
 */
@Inject
class AutoMergeLibraryForLatestUpdates(
    private val getLibraryManga: GetLibraryManga,
    private val getManga: GetManga,
    private val mangaMergeRepository: MangaMergeRepository,
    private val sourceManager: SourceManager,
    private val sourcePreferences: SourcePreferences,
    private val networkToLocalManga: NetworkToLocalManga,
    private val createMerge: CreateMerge,
    private val getInUseSourceIds: GetInUseSourceIds,
) {

    /**
     * @param mangaId the one library entry to search for, or null for the whole library. The whole library is only
     * searched on sources it already uses, as every installed source takes hours. A single entry is searched on every
     * source, including ones searched before, as asking for it means the earlier searches aren't trusted. In the
     * whole library each entry gets a limited time, and the sources it didn't reach are searched on the next run.
     * @param onProgress called before each manga is searched for, with how many came before it and how many there are.
     */
    suspend fun await(
        mangaId: Long? = null,
        onProgress: suspend (done: Int, total: Int, manga: Manga) -> Unit,
    ): Result {
        val sources = candidateSources(onlyInUse = mangaId == null)
        if (sources.isEmpty()) return Result(mergedManga = emptyList(), sourcesAdded = 0)

        val failingSources = FailingSources()
        // The slots are shared by every manga searched at once, so one waiting on its slowest sources leaves the
        // rest to the others
        val searches = Searches(Semaphore(SEARCH_PARALLELISM), failingSources, BlockingSources())

        val libraryManga = getLibraryManga.await()
            .map { it.manga }
            .distinctBy { it.id }
            .filterNot { it.isLocal() }
            .filter { mangaId == null || it.id == mangaId }

        val started = AtomicInteger(0)
        val mangaSlots = Semaphore(MANGA_PARALLELISM)
        val linked = coroutineScope {
            libraryManga
                .map { manga ->
                    async {
                        mangaSlots.withPermit {
                            onProgress(started.getAndIncrement(), libraryManga.size, manga)
                            try {
                                linkMatches(
                                    manga = manga,
                                    sources = sources.filterNot(failingSources::isFailing),
                                    searches = searches,
                                    skipRecentSearches = mangaId == null,
                                    timeLimit = MANGA_TIME_LIMIT.takeIf { mangaId == null },
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                // One manga that can't be merged shouldn't stop the rest of the library
                                logcat(LogPriority.ERROR, e) { "Couldn't auto-merge ${manga.title}" }
                                manga to 0
                            }
                        }
                    }
                }
                .awaitAll()
        }
        val withNewSources = linked.filter { (_, added) -> added > 0 }
        val mergedManga = withNewSources.map { (merged, _) -> merged }
        val sourcesAdded = withNewSources.sumOf { (_, added) -> added }

        return Result(mergedManga, sourcesAdded)
    }

    private suspend fun candidateSources(onlyInUse: Boolean): List<HttpSource> {
        val enabledLanguages = sourcePreferences.enabledLanguages.get()
        val disabledSources = sourcePreferences.disabledSources.get()
        val inUseSourceIds = if (onlyInUse) getInUseSourceIds.await() else null
        return sourceManager.getOnlineSources()
            .filter { it.id != MERGED_SOURCE_ID && it.lang in enabledLanguages && "${it.id}" !in disabledSources }
            .filter { inUseSourceIds == null || it.id in inUseSourceIds }
    }

    /** Returns [manga]'s library entry once linked, and the number of new sources linked in for it. */
    private suspend fun linkMatches(
        manga: Manga,
        sources: List<HttpSource>,
        searches: Searches,
        skipRecentSearches: Boolean,
        timeLimit: Duration?,
    ): Pair<Manga, Int> {
        val linkedManga = linkedManga(manga)
        val linkedSourceIds = linkedManga.mapTo(mutableSetOf()) { it.source }
        val recentlySearchedSourceIds = if (skipRecentSearches) {
            mangaMergeRepository.getAutoMergeSearchedSourceIds(manga.id, since = Clock.System.now() - SEARCH_MEMORY)
        } else {
            emptySet()
        }
        val toSearch = sources.filterNot { it.id in linkedSourceIds || it.id in recentlySearchedSourceIds }
        // A title in another script normalizes to nothing, and would match every other such title
        val titles = (listOf(manga.title) + linkedManga.map { it.title })
            .distinctBy { it.normalizedForMatch() }
            .filter { it.normalizedForMatch().isNotEmpty() }
        if (toSearch.isEmpty() || titles.isEmpty()) return manga to 0

        val deadline = timeLimit?.let { TimeSource.Monotonic.markNow() + it }
        val results = supervisorScope {
            toSearch
                .map { source ->
                    async {
                        searches.slots.withPermit {
                            searches.blockingSources.oneAtATime(source.id) {
                                findMatch(source, titles, searches, deadline)
                            }
                        }
                    }
                }
                .awaitAll()
        }

        val matches = results.mapNotNull { it.match }
        var current = manga
        for (match in matches) {
            current = createMerge.await(current, match)
        }
        // Only searches that got an answer, so a source that was down is searched again next time
        val answeredSourceIds = results.filter { it.answered }.map { it.sourceId }
        mangaMergeRepository.recordAutoMergeSearches(current.id, answeredSourceIds, searchedAt = Clock.System.now())
        return current to matches.size
    }

    /** [manga] itself, or every manga linked into it if it's a merged entry. */
    private suspend fun linkedManga(manga: Manga): List<Manga> {
        if (manga.source != MERGED_SOURCE_ID) return listOf(manga)
        return mangaMergeRepository.getMangaIdsByMergeId(manga.id).mapNotNull { getManga.await(it) }
    }

    /**
     * Searches [source] for each of [titles] in turn, until one of them finds a result named like any of them. Past
     * [deadline] it stops without an answer, so [source] is searched again next time.
     */
    private suspend fun findMatch(
        source: HttpSource,
        titles: List<String>,
        searches: Searches,
        deadline: TimeMark?,
    ): Search {
        val targets = titles.mapTo(mutableSetOf()) { it.normalizedForMatch() }
        for (title in titles) {
            val timeLeft = deadline?.let { -it.elapsedNow() } ?: SEARCH_TIMEOUT
            if (!timeLeft.isPositive()) return Search(source.id, answered = false, match = null)

            val page = try {
                // A source stuck behind a captcha or down can hang far longer than its search is worth waiting for
                withTimeoutOrNull(minOf(SEARCH_TIMEOUT, timeLeft)) {
                    source.getSearchManga(1, title, source.getFilterList())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is HttpException && e.code in BLOCKING_HTTP_CODES) searches.blockingSources.record(source.id)
                null
            }
            if (page == null) {
                // Running out of this manga's time says nothing about the source
                if (deadline?.hasPassedNow() != true) searches.failingSources.recordFailure(source.id)
                return Search(source.id, answered = false, match = null)
            }
            searches.failingSources.recordSuccess(source.id)

            val match = page.mangas.firstOrNull { it.title.normalizedForMatch() in targets }
            if (match != null) {
                return Search(source.id, answered = true, match = networkToLocalManga(match.toDomainManga(source.id)))
            }
        }
        return Search(source.id, answered = true, match = null)
    }

    private class Search(val sourceId: Long, val answered: Boolean, val match: Manga?)

    private class Searches(
        val slots: Semaphore,
        val failingSources: FailingSources,
        val blockingSources: BlockingSources,
    )

    /**
     * Sources that refused a search as too many or not allowed. Several manga are searched at once, so these are
     * searched for one manga at a time from then on, while every other source keeps taking several.
     */
    private class BlockingSources {
        private val locks = ConcurrentHashMap<Long, Mutex>()

        fun record(sourceId: Long) {
            locks.putIfAbsent(sourceId, Mutex())
        }

        suspend fun <T> oneAtATime(sourceId: Long, search: suspend () -> T): T {
            val lock = locks[sourceId] ?: return search()
            return lock.withLock { search() }
        }
    }

    private fun String.normalizedForMatch(): String {
        return lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
    }

    /**
     * Sources whose searches keep failing, so the rest of the library isn't searched on them too: on a big library
     * a source that's down otherwise costs a timeout for every single manga.
     */
    private class FailingSources {
        private val consecutiveFailures = ConcurrentHashMap<Long, Int>()

        fun isFailing(source: HttpSource): Boolean {
            return (consecutiveFailures[source.id] ?: 0) >= FAILURES_BEFORE_SKIPPING
        }

        fun recordFailure(sourceId: Long) {
            consecutiveFailures.merge(sourceId, 1) { failures, _ -> failures + 1 }
        }

        fun recordSuccess(sourceId: Long) {
            consecutiveFailures.remove(sourceId)
        }
    }

    /** @param mergedManga the library entries that got at least one new source linked in. */
    data class Result(val mergedManga: List<Manga>, val sourcesAdded: Int)
}

private const val SEARCH_PARALLELISM = 32
private const val MANGA_PARALLELISM = 3

// Too many requests, forbidden and unavailable, the answers a site gives an app it's turning away
private val BLOCKING_HTTP_CODES = setOf(403, 429, 503)
private val SEARCH_TIMEOUT = 8.seconds

// Long enough that most runs search only what's new, short enough that a title a source adds later is still found
private val SEARCH_MEMORY = 30.days
private const val FAILURES_BEFORE_SKIPPING = 3
private val MANGA_TIME_LIMIT = 60.seconds
