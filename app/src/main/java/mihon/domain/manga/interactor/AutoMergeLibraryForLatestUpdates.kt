package mihon.domain.manga.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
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
import kotlin.time.Duration.Companion.seconds

/**
 * PigluReader customization: for every favorited manga, searches each of the user's enabled
 * sources by title and links any confident match in as another merge source (see [CreateMerge]),
 * so the whole library benefits from "whichever source posts first" without merging titles
 * one at a time. Only an exact (normalized) title match is linked, to avoid merging the wrong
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
    private val createMerge: CreateMerge,
) {

    /**
     * @param mangaId the one library entry to search for, or null for the whole library.
     * @param onProgress called before each manga is searched for, with how many came before it and how many there are.
     */
    suspend fun await(
        mangaId: Long? = null,
        onProgress: suspend (done: Int, total: Int, manga: Manga) -> Unit,
    ): Result {
        val sources = candidateSources()
        if (sources.isEmpty()) return Result(mergedManga = emptyList(), sourcesAdded = 0)

        val mergedManga = mutableListOf<Manga>()
        var sourcesAdded = 0
        val failingSources = FailingSources()

        val libraryManga = getLibraryManga.await()
            .map { it.manga }
            .distinctBy { it.id }
            .filterNot { it.isLocal() }
            .filter { mangaId == null || it.id == mangaId }

        libraryManga.forEachIndexed { index, manga ->
            onProgress(index, libraryManga.size, manga)
            val (merged, addedForThisManga) = try {
                linkMatches(manga, sources.filterNot(failingSources::isFailing), failingSources)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // One manga that can't be merged shouldn't stop the rest of the library
                logcat(LogPriority.ERROR, e) { "Couldn't auto-merge ${manga.title}" }
                manga to 0
            }
            if (addedForThisManga > 0) {
                mergedManga += merged
                sourcesAdded += addedForThisManga
            }
        }

        return Result(mergedManga, sourcesAdded)
    }

    private suspend fun candidateSources(): List<HttpSource> {
        val enabledLanguages = sourcePreferences.enabledLanguages.get()
        val disabledSources = sourcePreferences.disabledSources.get()
        return sourceManager.getOnlineSources()
            .filter { it.id != MERGED_SOURCE_ID && it.lang in enabledLanguages && "${it.id}" !in disabledSources }
    }

    /** Returns [manga]'s library entry once linked, and the number of new sources linked in for it. */
    private suspend fun linkMatches(
        manga: Manga,
        sources: List<HttpSource>,
        failingSources: FailingSources,
    ): Pair<Manga, Int> {
        val alreadyLinked = linkedSourceIds(manga)
        val toSearch = sources.filterNot { it.id in alreadyLinked }
        if (toSearch.isEmpty()) return manga to 0

        val searchSlots = Semaphore(SEARCH_PARALLELISM)
        val matches = supervisorScope {
            toSearch
                .map { source ->
                    async {
                        searchSlots.withPermit { findMatch(source, manga.title, failingSources) }
                    }
                }
                .awaitAll()
        }.filterNotNull()

        var current = manga
        for (match in matches) {
            current = createMerge.await(current, match)
        }
        return current to matches.size
    }

    private suspend fun linkedSourceIds(manga: Manga): Set<Long> {
        if (manga.source != MERGED_SOURCE_ID) return setOf(manga.source)
        return mangaMergeRepository.getMangaIdsByMergeId(manga.id)
            .mapNotNullTo(mutableSetOf()) { getManga.await(it)?.source }
    }

    private suspend fun findMatch(source: HttpSource, title: String, failingSources: FailingSources): Manga? {
        val page = try {
            // A source stuck behind a captcha or down can hang far longer than its search is worth waiting for
            withTimeoutOrNull(SEARCH_TIMEOUT) { source.getSearchManga(1, title, source.getFilterList()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (page == null) {
            failingSources.recordFailure(source.id)
            return null
        }
        failingSources.recordSuccess(source.id)

        val target = title.normalizedForMatch()
        val match = page.mangas.firstOrNull { it.title.normalizedForMatch() == target } ?: return null
        return networkToLocalManga(match.toDomainManga(source.id))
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

private const val SEARCH_PARALLELISM = 8
private val SEARCH_TIMEOUT = 20.seconds
private const val FAILURES_BEFORE_SKIPPING = 3
