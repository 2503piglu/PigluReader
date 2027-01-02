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
import mihon.domain.manga.interactor.OpenSourceChapters
import mihon.domain.manga.interactor.SettleMergedSources
import mihon.domain.manga.interactor.SourceChapterList
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.ChooseMergedSources
import tachiyomi.domain.manga.interactor.ComputeMergedSourceRaceOutcomes
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.interactor.RankMergedSources
import tachiyomi.domain.manga.interactor.SelectMergedSourcesToCheck
import tachiyomi.domain.manga.interactor.SelectRestingSourcesToCheck
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.model.MergedSourceRankStat
import tachiyomi.domain.manga.model.MergedSourceRoles
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.source.model.MERGED_SOURCE_ID
import tachiyomi.domain.source.service.SourceManager
import kotlin.math.floor
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.TimeSource

/**
 * PigluReader customization: a virtual source for a manga "merged" from several real sources
 * (see `merged.sq` / [GetMergedReferencesById]). The library updater refreshes it through
 * [fetchChaptersAndSync], and its chapter list combines every linked source's chapters.
 *
 * Only the manga's first source and the one with the newest chapters are checked on every update
 * (see [MergedSourceRoles]), as checking every linked source doesn't scale. The others rest, and are
 * looked at now and then in case one of them has got ahead (see [SelectRestingSourcesToCheck]).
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
    private val chooseMergedSources: ChooseMergedSources,
    private val selectRestingSourcesToCheck: SelectRestingSourcesToCheck,
    private val openSourceChapters: OpenSourceChapters,
    private val settleMergedSources: SettleMergedSources,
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
     * Refreshes the sources [merged] uses and returns the new chapters.
     * A source that isn't checked this time keeps whatever chapters it already contributed - nothing already
     * known is ever dropped, whether or not its source was checked just now.
     */
    @IgnorableReturnValue
    suspend fun fetchChaptersAndSync(merged: Manga, downloadChapters: Boolean = true): List<Chapter> {
        val references = getMergedReferencesById.await(merged.id)
        if (references.isEmpty()) return emptyList()

        val chaptersBefore = chaptersOf(references)
        val stats = mangaMergeRepository.getRankStats(merged.id).associateBy { it.mangaId }
        val rankedMangaIds = rank(references, chaptersBefore, stats)
        val roles = MergedSourceRoles.of(references, stats)
        val now = Clock.System.now()
        val toCheck = if (roles.isSettled) {
            roles.kept + roles.newest
        } else {
            // One last round of the earlier way of checking, so the newest source is picked from fresh chapters
            roles.kept + selectMergedSourcesToCheck.await(rankedMangaIds.filter { it in roles.newest }, stats, now)
        }

        val semaphore = Semaphore(PARALLEL_CHECKS)
        val checked = supervisorScope {
            toCheck
                .map { mangaId ->
                    async {
                        semaphore.withPermit { checkOneSource(merged.id, mangaId, now) }
                    }
                }
                .awaitAll()
                .filterNotNull()
        }

        recordRaceOutcomes(merged.id, chaptersBefore, checked, now)
        val newFromMoreSources = settleSources(merged, references)

        // A source's first fetch is its whole chapter list, which isn't news
        val newChapters = checked
            .filter { (childManga, _, _) -> chaptersBefore.getValue(childManga.id).isNotEmpty() }
            .map { (childManga, chapters, _) -> childManga to chapters } + newFromMoreSources
        if (downloadChapters) {
            downloadNewChapters(merged, newChapters, chaptersBefore, downloadOrder(rankedMangaIds, roles, stats))
        }
        return newChapters.flatMap { (_, chapters) -> chapters }
    }

    private suspend fun chaptersOf(references: List<MergedMangaReference>): Map<Long, List<Chapter>> {
        return references.associate { it.mangaId to getChaptersByMangaId.await(it.mangaId) }
    }

    private fun rank(
        references: List<MergedMangaReference>,
        chaptersByManga: Map<Long, List<Chapter>>,
        stats: Map<Long, MergedSourceRankStat>,
    ): List<Long> {
        val candidates = references.map { reference ->
            val knownChapters = chaptersByManga.getValue(reference.mangaId)
            RankMergedSources.Candidate(
                mangaId = reference.mangaId,
                stat = stats[reference.mangaId] ?: MergedSourceRankStat(mangaId = reference.mangaId),
                latestChapterNumber = knownChapters.filter { it.isRecognizedNumber }
                    .maxOfOrNull { it.chapterNumber },
                latestChapterDate = knownChapters.mapNotNull { it.dateUpload }.maxOrNull(),
            )
        }
        return rankMergedSources.await(candidates).map { it.mangaId }
    }

    /** The user's pinned sources first, then the manga's own first source, then the rest by rank. */
    private fun downloadOrder(
        rankedMangaIds: List<Long>,
        roles: MergedSourceRoles,
        stats: Map<Long, MergedSourceRankStat>,
    ): List<Long> {
        return rankedMangaIds.sortedByDescending { mangaId ->
            when {
                stats[mangaId]?.pinned == true -> 2
                mangaId == roles.first -> 1
                else -> 0
            }
        }
    }

    /**
     * Picks the newest source of a merge that doesn't have one yet, or looks at the resting sources that are due and
     * moves to one that's ahead or takes a skipped chapter from it.
     *
     * @return the chapters this brought in that are newer than any the merge had.
     */
    private suspend fun settleSources(
        merged: Manga,
        references: List<MergedMangaReference>,
    ): List<Pair<Manga, List<Chapter>>> {
        val stats = mangaMergeRepository.getRankStats(merged.id).associateBy { it.mangaId }
        val roles = MergedSourceRoles.of(references, stats)
        if (!roles.isSettled) {
            settleMergedSources.await(merged, opened = emptyList())
            return emptyList()
        }

        val linkedMangaIds = references.map { it.mangaId }.toSet()
        val foundEarlier = mangaMergeRepository.getAutoMergeMatches(merged.id) - linkedMangaIds
        val shown = chaptersOf(references).values.flatten()
        val due = selectRestingSourcesToCheck.await(
            restingMangaIds = roles.resting + foundEarlier,
            shown = shown,
            newestStat = roles.newest.singleOrNull()?.let(stats::get),
            stats = stats,
            now = Clock.System.now(),
        )
        val opened = openSources(merged.id, due)
        if (opened.isEmpty()) return emptyList()

        val newestBefore = chooseMergedSources.newestNumber(shown) ?: return emptyList()
        return settleMergedSources.await(merged, opened).newChapters.map { (childManga, chapters) ->
            childManga to chapters.filter { floor(it.chapterNumber) > newestBefore }
        }
    }

    private suspend fun openSources(mergeId: Long, mangaIds: Set<Long>): List<SourceChapterList> {
        val semaphore = Semaphore(PARALLEL_CHECKS)
        return supervisorScope {
            mangaIds
                .map { mangaId ->
                    async {
                        semaphore.withPermit {
                            try {
                                getManga.await(mangaId)?.let { openSourceChapters.await(it) }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                mangaMergeRepository.recordSourceCheckFailure(mergeId, mangaId, Clock.System.now())
                                null
                            }
                        }
                    }
                }
                .awaitAll()
                .filterNotNull()
        }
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
     * best one's copy is only a placeholder. A chapter number another linked source already had is one the merge
     * already shows.
     */
    private suspend fun downloadNewChapters(
        merged: Manga,
        newChaptersByManga: List<Pair<Manga, List<Chapter>>>,
        chaptersBefore: Map<Long, List<Chapter>>,
        mangaIdsInOrder: List<Long>,
    ) {
        val knownNumbers = chaptersBefore.values
            .flatten()
            .filter { it.isRecognizedNumber }
            .mapTo(mutableSetOf()) { it.chapterNumber }
        val rankIndex = mangaIdsInOrder.withIndex().associate { (index, mangaId) -> mangaId to index }

        val bestCopyPerNumber = newChaptersByManga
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

        (bestCopyPerNumber + unrecognizedNumberCopies(newChaptersByManga))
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
    ): List<Pair<Manga, Chapter>> {
        return newChaptersByManga
            .flatMap { (childManga, chapters) ->
                chapters.filterNot { it.isRecognizedNumber }.map { childManga to it }
            }
    }

    companion object {
        const val ID = MERGED_SOURCE_ID

        private const val PARALLEL_CHECKS = 3
    }
}
