package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.MergedSourceRankStat
import kotlin.math.floor

/**
 * PigluReader customization: decides which sources a merged manga needs next to its first one: the single source
 * with the newest chapters, and, only for a chapter both of them skipped, another source for just that chapter.
 *
 * Everything is compared by whole chapter number, so a source splitting chapter 89 into 89.1 and 89.2 isn't ahead
 * of one that has 89, and placeholders count as missing.
 */
@Inject
class ChooseMergedSources {

    /** @param chapters everything known to be on the source, which for a source just opened is its whole list. */
    data class Candidate(
        val mangaId: Long,
        val chapters: List<Chapter>,
        val stat: MergedSourceRankStat = MergedSourceRankStat(mangaId = mangaId),
    )

    /**
     * @param newestMangaId the source to check on every update next to the first one, or null if none is needed.
     * @param gapFillers the whole chapter numbers to take from each further source.
     */
    data class Choice(
        val newestMangaId: Long?,
        val gapFillers: Map<Long, Set<Int>>,
    )

    /**
     * @param kept the first source, and any the user pinned or moved to the top. They're always checked, so another
     * source is only needed if it gets further than these.
     * @param current the source chosen earlier. It's only replaced by one that gets further, or once it keeps failing.
     * @param others the sources to choose from.
     * @param shown every chapter the merged manga already shows, from any source.
     * @param keepOne whether to settle on one of [others] even if none gets as far as [kept].
     */
    fun await(
        kept: List<Candidate>,
        current: Candidate?,
        others: List<Candidate>,
        shown: List<Chapter>,
        keepOne: Boolean = false,
    ): Choice {
        // A source that starts over at 1 for each season doesn't mean the same chapter by the same number
        val comparable = others.filterNot { restartsNumbering(it.chapters) }
        val trusted = trustedNumbers(
            (kept + listOfNotNull(current) + others).flatMap { it.chapters } + shown,
        )
        fun Candidate.highest(): Int = chapters.wholeNumbers().filter { it in trusted }.maxOrNull() ?: NONE

        val keptHighest = kept.maxOfOrNull { it.highest() } ?: NONE
        val missingFromKept = trusted - kept.flatMapTo(mutableSetOf()) { it.chapters.wholeNumbers() }
        val bestFirst = compareByDescending<Candidate> { it.highest() }
            .then(betterRecord)
            .thenByDescending { candidate -> candidate.chapters.wholeNumbers().count { it in missingFromKept } }
            .thenBy { it.stat.avgFetchMs }
        val best = comparable.sortedWith(bestFirst).firstOrNull()

        val newest = when {
            best == null -> current
            current != null -> {
                val isCurrentFailing = current.stat.consecutiveFailures >= FAILURES_BEFORE_REPLACING
                val isBestAhead = best.highest() > current.highest()
                best.takeIf { isBestAhead || (isCurrentFailing && best.highest() == current.highest()) } ?: current
            }
            keepOne -> best
            // Level with the first source is enough, as either of them can be first with the next chapter. One the
            // user chose already does that job.
            kept.size > 1 -> best.takeIf { it.highest() > keptHighest }
            else -> best.takeIf { it.highest() != NONE && it.highest() >= keptHighest }
        }

        val present = (kept + listOfNotNull(newest)).flatMapTo(mutableSetOf()) { it.chapters.wholeNumbers() } +
            shown.wholeNumbers()
        return Choice(
            newestMangaId = newest?.mangaId,
            gapFillers = fillGaps(gapsIn(present, trusted), comparable.filter { it.mangaId != newest?.mangaId }),
        )
    }

    /** The chapters skipped between the first and the newest of [chapters], by whole number. */
    fun gaps(chapters: List<Chapter>): Set<Int> = gapsIn(chapters.wholeNumbers(), trustedNumbers(chapters))

    /** The newest whole chapter number in [chapters] that isn't a stray wrong one, or null if there is none. */
    fun newestNumber(chapters: List<Chapter>): Int? = trustedNumbers(chapters).maxOrNull()

    /**
     * Whether [chapters] count up, go back to the start and count up again, like a list of several seasons. Merged
     * by number, a later season's chapters would hide behind the first season's.
     */
    fun restartsNumbering(chapters: List<Chapter>): Boolean {
        val oldestFirst = chapters
            .filter { it.isRecognizedNumber }
            .sortedByDescending { it.sourceOrder }
            .map { it.wholeNumber }
            .fold(mutableListOf<Int>()) { numbers, number ->
                if (numbers.lastOrNull() != number) numbers += number
                numbers
            }
        var highest = NONE
        oldestFirst.forEachIndexed { index, number ->
            val isBackAtStart = number <= RESTART_AT_MOST && highest >= RESTART_AFTER
            if (isBackAtStart) {
                val next = oldestFirst.subList(index, minOf(index + RESTART_RUN, oldestFirst.size))
                val countsUp = next.size == RESTART_RUN && next.zipWithNext().all { (a, b) -> b - a in 1..2 }
                if (countsUp) return true
            }
            highest = maxOf(highest, number)
        }
        return false
    }

    /** As few sources as possible, each taking the most gaps that are left. */
    private fun fillGaps(gaps: Set<Int>, candidates: List<Candidate>): Map<Long, Set<Int>> {
        val left = gaps.toMutableSet()
        val fillers = mutableMapOf<Long, Set<Int>>()
        while (left.isNotEmpty()) {
            val best = candidates
                .map { it to it.chapters.wholeNumbers().intersect(left) }
                .filter { (_, numbers) -> numbers.isNotEmpty() }
                .minWithOrNull(
                    compareByDescending<Pair<Candidate, Set<Int>>> { it.second.size }
                        .then(compareBy(betterRecord) { it.first })
                        .thenBy { it.first.stat.avgFetchMs },
                )
                ?: break
            val (filler, numbers) = best
            fillers[filler.mangaId] = numbers
            left -= numbers
        }
        return fillers
    }

    private fun gapsIn(present: Set<Int>, trusted: Set<Int>): Set<Int> {
        val known = present.filter { it in trusted }
        if (known.isEmpty()) return emptySet()
        return (known.min()..known.max()).filterTo(mutableSetOf()) { it !in present }
    }

    /**
     * The whole chapter numbers that carry on from the ones before them, or that a second source has too. A source
     * can list a wrong number far above its real newest chapter, such as 723 after 132, and it isn't ahead for it.
     */
    private fun trustedNumbers(chapters: List<Chapter>): Set<Int> {
        val sourcesByNumber = chapters
            .filter { it.isReal }
            .groupBy({ it.wholeNumber }, { it.mangaId })
            .mapValues { (_, mangaIds) -> mangaIds.toSet() }
        val trusted = mutableSetOf<Int>()
        var previous: Int? = null
        sourcesByNumber.toSortedMap().forEach { (number, mangaIds) ->
            val carriesOn = previous.let { it == null || number - it <= LARGEST_STEP }
            if (carriesOn || mangaIds.size > 1) {
                trusted += number
                previous = number
            }
        }
        return trusted
    }

    private fun List<Chapter>.wholeNumbers(): Set<Int> = filter { it.isReal }.mapTo(mutableSetOf()) { it.wholeNumber }

    private val Chapter.isReal: Boolean get() = isRecognizedNumber && !isPlaceholder
    private val Chapter.wholeNumber: Int get() = floor(chapterNumber).toInt()

    private val betterRecord = compareBy<Candidate> { it.stat.isDemoted }
        .thenByDescending { it.stat.realPageRate }
        .thenByDescending { it.stat.winRate }

    companion object {
        const val FAILURES_BEFORE_REPLACING = 3

        private const val NONE = -1
        private const val LARGEST_STEP = 5
        private const val RESTART_AFTER = 10
        private const val RESTART_AT_MOST = 1
        private const val RESTART_RUN = 3
    }
}
