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
import mihon.domain.manga.model.toDomainManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.source.model.MERGED_SOURCE_ID
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal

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

    suspend fun await(): Result {
        val sources = candidateSources()
        if (sources.isEmpty()) return Result(mangaLinked = 0, sourcesAdded = 0)

        var mangaLinked = 0
        var sourcesAdded = 0

        val libraryManga = getLibraryManga.await()
            .map { it.manga }
            .distinctBy { it.id }
            .filterNot { it.isLocal() }

        for (manga in libraryManga) {
            val addedForThisManga = linkMatches(manga, sources)
            if (addedForThisManga > 0) {
                mangaLinked++
                sourcesAdded += addedForThisManga
            }
        }

        return Result(mangaLinked, sourcesAdded)
    }

    private suspend fun candidateSources(): List<HttpSource> {
        val enabledLanguages = sourcePreferences.enabledLanguages.get()
        val disabledSources = sourcePreferences.disabledSources.get()
        return sourceManager.getOnlineSources()
            .filter { it.id != MERGED_SOURCE_ID && it.lang in enabledLanguages && "${it.id}" !in disabledSources }
    }

    /** Returns the number of new sources linked in for [manga]. */
    private suspend fun linkMatches(manga: Manga, sources: List<HttpSource>): Int {
        val alreadyLinked = linkedSourceIds(manga).toMutableSet()
        val toSearch = sources.filterNot { it.id in alreadyLinked }
        if (toSearch.isEmpty()) return 0

        val semaphore = Semaphore(3)
        val matches = supervisorScope {
            toSearch
                .map { source ->
                    async {
                        semaphore.withPermit { findMatch(source, manga.title) }
                    }
                }
                .awaitAll()
        }.filterNotNull()

        var current = manga
        var added = 0
        for (match in matches) {
            current = createMerge.await(current, match)
            added++
        }
        return added
    }

    private suspend fun linkedSourceIds(manga: Manga): Set<Long> {
        if (manga.source != MERGED_SOURCE_ID) return setOf(manga.source)
        return mangaMergeRepository.getMangaIdsByMergeId(manga.id)
            .mapNotNullTo(mutableSetOf()) { getManga.await(it)?.source }
    }

    private suspend fun findMatch(source: HttpSource, title: String): Manga? {
        return try {
            val page = source.getSearchManga(1, title, source.getFilterList())
            val target = title.normalizedForMatch()
            val match = page.mangas.firstOrNull { it.title.normalizedForMatch() == target } ?: return null
            networkToLocalManga(match.toDomainManga(source.id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private fun String.normalizedForMatch(): String {
        return lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
    }

    data class Result(val mangaLinked: Int, val sourcesAdded: Int)
}
