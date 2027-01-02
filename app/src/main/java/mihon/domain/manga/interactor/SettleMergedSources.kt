package mihon.domain.manga.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.ChooseMergedSources
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergedSourceRankStat
import tachiyomi.domain.manga.model.MergedSourceRoles
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.source.model.MERGED_SOURCE_ID
import kotlin.math.floor
import kotlin.time.Clock

/**
 * PigluReader customization: puts [ChooseMergedSources]' choice into effect for a library entry. The chosen source is
 * linked and checked from then on, a source filling a gap is linked for just those chapters, and the others rest.
 * Nothing is unlinked and no chapter is removed.
 */
@Inject
class SettleMergedSources(
    private val mangaMergeRepository: MangaMergeRepository,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val chooseMergedSources: ChooseMergedSources,
    private val createMerge: CreateMerge,
    private val openSourceChapters: OpenSourceChapters,
) {

    /**
     * @param entry the library entry once settled, which is a new merged one if [await] linked its first source.
     * @param newChapters the chapters it got from sources just opened.
     */
    data class Result(val entry: Manga, val sourcesAdded: Int, val newChapters: List<Pair<Manga, List<Chapter>>>)

    /** @param opened the sources to choose from, besides the ones already in use. */
    suspend fun await(entry: Manga, opened: List<SourceChapterList>): Result {
        val references = if (entry.source == MERGED_SOURCE_ID) {
            mangaMergeRepository.getReferencesByMergeId(entry.id)
        } else {
            emptyList()
        }
        val linkedMangaIds = references.mapTo(mutableSetOf()) { it.mangaId }
        val stats = mangaMergeRepository.getRankStats(entry.id).associateBy { it.mangaId }
        val roles = MergedSourceRoles.of(references, stats)
        val savedChapters = linkedMangaIds.ifEmpty { setOf(entry.id) }.associateWith { getChaptersByMangaId.await(it) }
        val openedByMangaId = opened.associateBy { it.manga.id }
        val statsBySource = if (opened.any { it.manga.id !in stats }) {
            mangaMergeRepository.getRankStatsBySource()
        } else {
            emptyMap()
        }

        fun candidate(mangaId: Long): ChooseMergedSources.Candidate {
            val list = openedByMangaId[mangaId]
            return ChooseMergedSources.Candidate(
                mangaId = mangaId,
                chapters = list?.chapters ?: savedChapters.getValue(mangaId),
                stat = stats[mangaId]
                    ?: list?.let { statsBySource[it.manga.source] }
                    ?: MergedSourceRankStat(mangaId = mangaId),
            )
        }

        val kept = roles.kept.ifEmpty { setOf(entry.id) }
        val current = roles.newest.singleOrNull()
        val others = openedByMangaId.keys + (if (roles.isSettled) emptySet() else roles.newest) - kept -
            setOfNotNull(current)
        val choice = chooseMergedSources.await(
            kept = kept.map(::candidate),
            current = current?.let(::candidate),
            others = others.map(::candidate),
            shown = savedChapters.values.flatten(),
            keepOne = !roles.isSettled && roles.chosenByUser.isEmpty(),
        )

        var settledEntry = entry
        val newChapters = mutableListOf<Pair<Manga, List<Chapter>>>()
        val newest = choice.newestMangaId?.let(openedByMangaId::get)
        if (newest != null) {
            // Saved before it's linked, so stopping halfway leaves the entry as it was
            newChapters += newest.manga to openSourceChapters.saveAll(newest)
            settledEntry = createMerge.await(settledEntry, newest.manga)
        }
        roles.newest
            .filter { it != choice.newestMangaId }
            .forEach { mangaMergeRepository.setChapterUpdates(settledEntry.id, it, getChapterUpdates = false) }
        val gapFillers = choice.gapFillers.mapNotNull { (mangaId, numbers) ->
            openedByMangaId[mangaId]?.let { it to numbers }
        }
        for ((filler, numbers) in gapFillers) {
            val chapters = filler.chapters.filter { floor(it.chapterNumber).toInt() in numbers && !it.isPlaceholder }
            newChapters += filler.manga to openSourceChapters.save(chapters)
            if (filler.manga.id !in linkedMangaIds) {
                settledEntry = createMerge.await(settledEntry, filler.manga, getChapterUpdates = false)
            }
        }

        if (settledEntry.source == MERGED_SOURCE_ID) {
            recordChecks(settledEntry.id, opened)
        }
        val addedMangaIds = (listOfNotNull(newest) + gapFillers.map { it.first }).map { it.manga.id } - linkedMangaIds
        return Result(settledEntry, addedMangaIds.size, newChapters)
    }

    private suspend fun recordChecks(mergeId: Long, opened: List<SourceChapterList>) {
        val now = Clock.System.now()
        opened.forEach { list ->
            mangaMergeRepository.recordSourceCheck(
                mergeId = mergeId,
                mangaId = list.manga.id,
                wins = 0,
                races = 0,
                hadOnlyPlaceholders = list.chapters.all { it.isPlaceholder },
                fetchDurationMs = list.fetchDuration.inWholeMilliseconds,
                checkedAt = now,
            )
        }
    }
}
