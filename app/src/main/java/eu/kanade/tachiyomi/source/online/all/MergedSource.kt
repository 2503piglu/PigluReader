package eu.kanade.tachiyomi.source.online.all

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import mihon.domain.chapter.interactor.FilterChaptersForDownload
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.ComputeMergedSourceRaceOutcomes
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.interactor.RankMergedSources
import tachiyomi.domain.manga.interactor.SelectMergedSourcesToCheck
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergedSourceRankStat
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.source.model.MERGED_SOURCE_ID
import tachiyomi.domain.source.service.SourceManager
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.TimeSource

/**
 * PigluReader customization: a virtual source for a manga "merged" from several real sources
 * (see `merged.sq` / [GetMergedReferencesById]). The library updater refreshes every linked
 * source through [fetchChaptersAndSync] and the results are combined, so whichever source posts
 * a chapter first is the one that shows up, instead of being tied to a single source's schedule.
 *
 * Checking every linked source on every update doesn't scale once a library has many merged
 * manga with several sources each, so only the best-ranked few are checked regularly; the rest
 * are checked occasionally instead (see [SelectMergedSourcesToCheck]), and what's learned from
 * each check feeds back into [MangaMergeRepository]'s ranking (see [RankMergedSources]).
 */
@Inject
@SingleIn(AppScope::class)
class MergedSource(
    private val getManga: GetManga,
    private val getMergedReferencesById: GetMergedReferencesById,
    private val sourceManager: SourceManager,
    private val downloadManager: DownloadManager,
    private val filterChaptersForDownload: FilterChaptersForDownload,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val mangaMergeRepository: MangaMergeRepository,
    private val rankMergedSources: RankMergedSources,
    private val selectMergedSourcesToCheck: SelectMergedSourcesToCheck,
    private val computeMergedSourceRaceOutcomes: ComputeMergedSourceRaceOutcomes,
) : HttpSource() {

    override val id: Long = ID
    override val baseUrl = ""
    override val lang = "all"
    override val supportsLatest = false
    override val name = "Merged"

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = SMangaUpdate(manga, chapters)

    override suspend fun getPageList(chapter: SChapter): List<Page> = throw UnsupportedOperationException()
    override suspend fun getImageUrl(page: Page): String = throw UnsupportedOperationException()
    override suspend fun getLatestUpdates(page: Int) = throw UnsupportedOperationException()
    override suspend fun getPopularManga(page: Int) = throw UnsupportedOperationException()
    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList) =
        throw UnsupportedOperationException()

    /**
     * Refreshes the best-ranked of every real source linked to this merge and returns the combined new chapters.
     * A source that isn't checked this time keeps whatever chapters it already contributed - nothing already
     * known is ever dropped, whether or not its source was checked just now.
     */
    @IgnorableReturnValue
    suspend fun fetchChaptersAndSync(merged: Manga, downloadChapters: Boolean = true): List<Chapter> {
        val references = getMergedReferencesById.await(merged.id).filter { it.getChapterUpdates }
        if (references.isEmpty()) return emptyList()

        val chaptersBefore = references.associate { it.mangaId to getChaptersByMangaId.await(it.mangaId) }
        val stats = mangaMergeRepository.getRankStats(merged.id).associateBy { it.mangaId }
        val ranked = rankMergedSources.await(
            references.map { reference ->
                val knownChapters = chaptersBefore[reference.mangaId].orEmpty()
                RankMergedSources.Candidate(
                    mangaId = reference.mangaId,
                    stat = stats[reference.mangaId] ?: MergedSourceRankStat(mangaId = reference.mangaId),
                    latestChapterNumber = knownChapters.filter { it.isRecognizedNumber }
                        .maxOfOrNull { it.chapterNumber },
                    latestChapterDate = knownChapters.mapNotNull { it.dateUpload }.maxOrNull(),
                )
            },
        )
        val rankedMangaIds = ranked.map { it.mangaId }
        val now = Clock.System.now()
        val toCheck = selectMergedSourcesToCheck.await(rankedMangaIds, stats, now)
        val referencesToCheck = references.filter { it.mangaId in toCheck }

        val semaphore = Semaphore(3)
        val checked = supervisorScope {
            referencesToCheck
                .map { reference ->
                    async {
                        semaphore.withPermit { checkOneSource(merged.id, reference.mangaId, now) }
                    }
                }
                .awaitAll()
                .filterNotNull()
        }

        recordRaceOutcomes(merged.id, chaptersBefore, checked, now)

        val newChaptersByManga = checked.map { (childManga, newChapters, _) -> childManga to newChapters }
        if (downloadChapters) {
            downloadNewChapters(merged, newChaptersByManga, chaptersBefore, rankedMangaIds)
        }
        return newChaptersByManga.flatMap { (_, newChapters) -> newChapters }
    }

    private suspend fun checkOneSource(
        mergeId: Long,
        mangaId: Long,
        checkedAt: Instant,
    ): Triple<Manga, List<Chapter>, Long>? {
        val mark = TimeSource.Monotonic.markNow()
        return try {
            val childManga = getManga.await(mangaId) ?: return null
            val source = sourceManager.getOrStub(childManga.source)
            val newChapters = updateMangaFromRemote(
                source = source,
                manga = childManga,
                updateChapters = true,
            ).getOrThrow().newChapters
            Triple(childManga, newChapters, mark.elapsedNow().inWholeMilliseconds)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            mangaMergeRepository.recordSourceCheckFailure(mergeId, mangaId, checkedAt)
            null
        }
    }

    /** Credits whichever source was first to have each new chapter number, [ComputeMergedSourceRaceOutcomes]. */
    private suspend fun recordRaceOutcomes(
        mergeId: Long,
        chaptersBefore: Map<Long, List<Chapter>>,
        checked: List<Triple<Manga, List<Chapter>, Long>>,
        checkedAt: Instant,
    ) {
        val outcomes = computeMergedSourceRaceOutcomes.await(
            chaptersBeforeByManga = chaptersBefore,
            newChaptersByManga = checked.associate { (childManga, newChapters, _) -> childManga.id to newChapters },
        )
        val checkedMangaIds = checked.map { it.first.id }.toSet()
        outcomes.forEach { (mangaId, outcome) ->
            if (mangaId !in checkedMangaIds) {
                mangaMergeRepository.creditSourceRace(mergeId, mangaId, outcome.wins, outcome.races)
            }
        }
        checked.forEach { (childManga, _, elapsedMs) ->
            val outcome = outcomes[childManga.id] ?: ComputeMergedSourceRaceOutcomes.Outcome()
            mangaMergeRepository.recordSourceCheck(
                mergeId = mergeId,
                mangaId = childManga.id,
                wins = outcome.wins,
                races = outcome.races,
                hadOnlyPlaceholders = outcome.hadOnlyPlaceholders ?: false,
                fetchDurationMs = elapsedMs,
                checkedAt = checkedAt,
            )
        }
    }

    /**
     * Downloads each chapter that's new to the whole merge once, from whichever checked source ranks best and
     * actually has real content for it, falling back to another checked source with that chapter number if the
     * best one's copy is only a placeholder. A source's first fetch is its whole chapter list, and a chapter
     * number another linked source already had is one the merge already shows.
     */
    private suspend fun downloadNewChapters(
        merged: Manga,
        newChaptersByManga: List<Pair<Manga, List<Chapter>>>,
        chaptersBefore: Map<Long, List<Chapter>>,
        rankedMangaIds: List<Long>,
    ) {
        val knownNumbers = chaptersBefore.values
            .flatten()
            .filter { it.isRecognizedNumber }
            .mapTo(mutableSetOf()) { it.chapterNumber }
        val rankIndex = rankedMangaIds.withIndex().associate { (index, mangaId) -> mangaId to index }

        val bestCopyPerNumber = newChaptersByManga
            .filter { (childManga, _) -> chaptersBefore[childManga.id].orEmpty().isNotEmpty() }
            .flatMap { (childManga, chapters) ->
                chapters.filter { it.isRecognizedNumber && it.chapterNumber !in knownNumbers }
                    .map { chapter -> childManga to chapter }
            }
            .groupBy { (_, chapter) -> chapter.chapterNumber }
            .values
            .map { copies ->
                copies.minWith(
                    compareBy(
                        { (_, chapter) -> chapter.isPlaceholder },
                        { (childManga, _) -> rankIndex[childManga.id] ?: Int.MAX_VALUE },
                    ),
                )
            }

        (bestCopyPerNumber + unrecognizedNumberCopies(newChaptersByManga, chaptersBefore))
            .groupBy({ it.first }, { it.second })
            .forEach { (childManga, chapters) ->
                val toDownload = filterChaptersForDownload.await(merged, chapters)
                if (toDownload.isNotEmpty()) {
                    downloadManager.downloadChapters(childManga, toDownload)
                }
            }
    }

    /** Chapters without a recognized number can't be deduped by number, so every copy is downloaded as before. */
    private fun unrecognizedNumberCopies(
        newChaptersByManga: List<Pair<Manga, List<Chapter>>>,
        chaptersBefore: Map<Long, List<Chapter>>,
    ): List<Pair<Manga, Chapter>> {
        return newChaptersByManga
            .filter { (childManga, _) -> chaptersBefore[childManga.id].orEmpty().isNotEmpty() }
            .flatMap { (childManga, chapters) ->
                chapters.filterNot { it.isRecognizedNumber }.map { childManga to it }
            }
    }

    companion object {
        const val ID = MERGED_SOURCE_ID
    }
}
