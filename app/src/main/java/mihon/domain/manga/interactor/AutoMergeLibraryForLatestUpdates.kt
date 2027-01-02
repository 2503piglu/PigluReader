package mihon.domain.manga.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.domain.manga.model.toDomainManga
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.ChooseMergedSources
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
 * sources by title, opens the chapter list of every confident match once, and links only the source
 * with the newest chapters, next to the manga's own one (see [SettleMergedSources]). The other matches
 * are remembered, so they can be looked at again without a new search. Only an exact (normalized) match
 * with one of the titles the manga already has on its linked sources counts, to avoid merging the wrong
 * manga under a similar name.
 */
@Inject
class AutoMergeLibraryForLatestUpdates(
    private val getLibraryManga: GetLibraryManga,
    private val getManga: GetManga,
    private val mangaMergeRepository: MangaMergeRepository,
    private val sourceManager: SourceManager,
    private val sourcePreferences: SourcePreferences,
    private val networkToLocalManga: NetworkToLocalManga,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val chooseMergedSources: ChooseMergedSources,
    private val openSourceChapters: OpenSourceChapters,
    private val settleMergedSources: SettleMergedSources,
    private val getInUseSourceIds: GetInUseSourceIds,
    private val preferenceStore: PreferenceStore,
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

        val searches = Searches(preferenceStore)

        // Asking for one manga is the way to merge it again after going back to one source. The whole library isn't
        val entryId = mangaId?.let { mangaMergeRepository.undoSplit(it) ?: it }
        val splitMangaIds = mangaMergeRepository.getSplitMangaIds()
        val libraryManga = getLibraryManga.await()
            .map { it.manga }
            .distinctBy { it.id }
            .filterNot { it.isLocal() || it.id in splitMangaIds }
            .filter { entryId == null || it.id == entryId }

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
                                    sources = sources.filterNot(searches.failingSources::isFailing),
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

    /**
     * Opens the chapter list of [entry]'s title on other sources, for a chapter none of the sources it uses has a
     * working copy of. Nothing is linked.
     *
     * @param searchEverySource false to only open the sources already known to have the title, and true to search
     * every other source the user enabled for it.
     */
    suspend fun openOtherSources(entry: Manga, searchEverySource: Boolean): List<SourceChapterList> {
        val known = knownMatches(entry)
        if (!searchEverySource) return open(known)

        val linkedManga = linkedManga(entry)
        val knownSourceIds = (linkedManga + known).mapTo(mutableSetOf()) { it.source }
        val found = search(
            titles = matchTitles(entry, linkedManga),
            sources = candidateSources(onlyInUse = false).filterNot { it.id in knownSourceIds },
            searches = Searches(preferenceStore),
            deadline = null,
        )
        rememberSearches(entry, found)
        return found.mapNotNull { it.list }
    }

    /** Returns [manga]'s library entry once linked, and the number of new sources linked in for it. */
    private suspend fun linkMatches(
        manga: Manga,
        sources: List<HttpSource>,
        searches: Searches,
        skipRecentSearches: Boolean,
        timeLimit: Duration?,
    ): Pair<Manga, Int> {
        // Merged by number, a later season would hide behind the first one
        if (manga.source != MERGED_SOURCE_ID &&
            chooseMergedSources.restartsNumbering(getChaptersByMangaId.await(manga.id))
        ) {
            return manga to 0
        }

        val linkedManga = linkedManga(manga)
        val linkedSourceIds = linkedManga.mapTo(mutableSetOf()) { it.source }
        val recentlySearchedSourceIds = if (skipRecentSearches) {
            mangaMergeRepository.getAutoMergeSearchedSourceIds(manga.id, since = Clock.System.now() - SEARCH_MEMORY)
        } else {
            emptySet()
        }
        // Asking for one manga means looking everywhere, and that's quicker where it was found before
        val known = if (skipRecentSearches) emptyList() else knownMatches(manga)
        val knownSourceIds = known.mapTo(mutableSetOf()) { it.source }
        val toSearch = sources.filterNot {
            it.id in linkedSourceIds || it.id in recentlySearchedSourceIds || it.id in knownSourceIds
        }

        val deadline = timeLimit?.let { TimeSource.Monotonic.markNow() + it }
        val found = search(matchTitles(manga, linkedManga), toSearch, searches, deadline)
        val lists = open(known) + found.mapNotNull { it.list }
        if (lists.isEmpty()) {
            rememberSearches(manga, found)
            return manga to 0
        }
        val result = settleMergedSources.await(manga, lists)
        rememberSearches(result.entry, found)
        return result.entry to result.sourcesAdded
    }

    private fun matchTitles(manga: Manga, linkedManga: List<Manga>): List<String> {
        // A title in another script normalizes to nothing, and would match every other such title
        return (listOf(manga.title) + linkedManga.map { it.title })
            .distinctBy { it.normalizedForMatch() }
            .filter { it.normalizedForMatch().isNotEmpty() }
    }

    /** Searches [sources] for [titles], if there are any, and opens the chapter list of each match. */
    private suspend fun search(
        titles: List<String>,
        sources: List<HttpSource>,
        searches: Searches,
        deadline: TimeMark?,
    ): List<Search> = supervisorScope {
        sources.takeIf { titles.isNotEmpty() }.orEmpty()
            .map { source ->
                async {
                    // The site's own limit first, so a search waiting on it doesn't hold a shared slot
                    searches.siteLimits.forSource(source.id).withSlot {
                        searches.slots.withPermit {
                            val search = findMatch(source, titles, searches, deadline)
                            if (search.match == null) return@withPermit search
                            val list = openList(search.match)
                            search.copy(list = list, answered = list != null)
                        }
                    }
                }
            }
            .awaitAll()
    }

    private suspend fun open(manga: List<Manga>): List<SourceChapterList> = supervisorScope {
        manga.map { async { openList(it) } }.awaitAll().filterNotNull()
    }

    private suspend fun openList(manga: Manga): SourceChapterList? {
        return try {
            withTimeoutOrNull(OPEN_TIMEOUT) { openSourceChapters.await(manga) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Couldn't open ${manga.title} on source ${manga.source}" }
            null
        }
    }

    /** Only searches that got an answer, so a source that was down is searched again next time. */
    private suspend fun rememberSearches(entry: Manga, searches: List<Search>) {
        mangaMergeRepository.recordAutoMergeSearches(
            mangaId = entry.id,
            matchesBySource = searches.filter { it.answered }.associate { it.sourceId to it.match?.id },
            searchedAt = Clock.System.now(),
        )
    }

    /** The manga known to be [entry]'s on sources that aren't checked for it: resting ones, and ones never linked. */
    private suspend fun knownMatches(entry: Manga): List<Manga> {
        val references = mangaMergeRepository.getReferencesByMergeId(entry.id)
        val checkedMangaIds = references.filter { it.getChapterUpdates }.map { it.mangaId }.toSet()
        val matchIds = references.map { it.mangaId } + mangaMergeRepository.getAutoMergeMatches(entry.id)
        return (matchIds.toSet() - checkedMangaIds).mapNotNull { getManga.await(it) }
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
                if (e is HttpException && e.code in BLOCKING_HTTP_CODES) {
                    return Search(source.id, answered = false, match = null, blocked = true)
                }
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

    /** @param list what [match] lists on the source, once opened. */
    private data class Search(
        val sourceId: Long,
        val answered: Boolean,
        val match: Manga?,
        val blocked: Boolean = false,
        val list: SourceChapterList? = null,
    )

    private class Searches(preferenceStore: PreferenceStore) {
        // Shared by every manga searched at once, so one waiting on its slowest sources leaves the rest to the others
        val slots = Semaphore(SEARCH_PARALLELISM)
        val failingSources = FailingSources()
        val siteLimits = SiteLimits(preferenceStore)
    }

    private fun String.normalizedForMatch(): String {
        return lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
    }

    private class SiteLimits(private val preferenceStore: PreferenceStore) {
        private val limits = ConcurrentHashMap<Long, SiteLimit>()

        fun forSource(sourceId: Long): SiteLimit {
            return limits.getOrPut(sourceId) {
                SiteLimit(
                    limitPreference = preferenceStore.getInt(
                        Preference.appStateKey("auto_merge_manga_limit_$sourceId"),
                        SITE_START_LIMIT,
                    ),
                    cappedPreference = preferenceStore.getBoolean(
                        Preference.appStateKey("auto_merge_manga_limit_capped_$sourceId"),
                    ),
                )
            }
        }
    }

    /**
     * How many manga one site is searched for at once. It starts low and goes up while the site keeps answering.
     * When the site turns searches away, it goes back down to the last number that worked and stays there, down to
     * one at a time. Both are kept, so the next run starts where this one ended.
     */
    private class SiteLimit(
        private val limitPreference: Preference<Int>,
        private val cappedPreference: Preference<Boolean>,
    ) {
        private data class State(val running: Int, val limit: Int, val capped: Boolean, val answersAtLimit: Int)

        private val state = MutableStateFlow(
            State(
                running = 0,
                limit = limitPreference.get().coerceIn(1, MANGA_PARALLELISM),
                capped = cappedPreference.get(),
                answersAtLimit = 0,
            ),
        )

        suspend fun withSlot(search: suspend () -> Search): Search {
            val limitWhenStarted = acquire()
            val result = try {
                search()
            } finally {
                state.update { it.copy(running = it.running - 1) }
            }
            record(result, limitWhenStarted)
            return result
        }

        private suspend fun acquire(): Int {
            while (true) {
                val current = state.value
                if (current.running >= current.limit) {
                    val _ = state.first { it.running < it.limit }
                    continue
                }
                if (state.compareAndSet(current, current.copy(running = current.running + 1))) return current.limit
            }
        }

        private fun record(search: Search, limitWhenStarted: Int) {
            val updated = state.updateAndGet { current ->
                when {
                    // Searches started together are turned away together, so only the first one lowers the limit
                    search.blocked && current.limit == limitWhenStarted -> current.copy(
                        limit = (current.limit - 1).coerceAtLeast(1),
                        capped = true,
                        answersAtLimit = 0,
                    )
                    search.answered && !current.capped && current.limit < MANGA_PARALLELISM -> {
                        val answers = current.answersAtLimit + 1
                        if (answers >= RAMP_UP_AFTER_ANSWERS) {
                            current.copy(limit = current.limit + 1, answersAtLimit = 0)
                        } else {
                            current.copy(answersAtLimit = answers)
                        }
                    }
                    else -> current
                }
            }
            if (updated.limit != limitPreference.get()) limitPreference.set(updated.limit)
            if (updated.capped != cappedPreference.get()) cappedPreference.set(updated.capped)
        }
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
private const val MANGA_PARALLELISM = 6
private const val SITE_START_LIMIT = 2
private const val RAMP_UP_AFTER_ANSWERS = 3

// Too many requests, forbidden and unavailable, the answers a site gives an app it's turning away
private val BLOCKING_HTTP_CODES = setOf(403, 429, 503)
private val SEARCH_TIMEOUT = 8.seconds
private val OPEN_TIMEOUT = 20.seconds

// Long enough that most runs search only what's new, short enough that a title a source adds later is still found
private val SEARCH_MEMORY = 30.days
private const val FAILURES_BEFORE_SKIPPING = 3
private val MANGA_TIME_LIMIT = 60.seconds
