package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.manga.model.MergedSourceRankStat
import kotlin.time.Instant

/**
 * PigluReader customization: orders a merged manga's linked sources by how well each has done at
 * surfacing new chapters first, with working pages, quickly - so the library updater can check
 * only the best few instead of every one (see [SelectMergedSourcesToCheck]) and downloads can
 * prefer the best copy of a chapter.
 *
 * Until enough races have been seen across the merge's sources, there's nothing to learn from
 * yet, so every source is ranked by its newest known chapter, then that chapter's date, instead.
 */
@Inject
class RankMergedSources {

    data class Candidate(
        val mangaId: Long,
        val stat: MergedSourceRankStat,
        val latestChapterNumber: Double? = null,
        val latestChapterDate: Instant? = null,
    )

    data class Ranked(
        val mangaId: Long,
        val reason: Reason,
    )

    enum class Reason {
        PINNED,
        MOVED,
        PAGES_FAILING,
        PLACEHOLDER_ONLY,
        NOT_ENOUGH_HISTORY,
        FASTEST_WITH_NEW_CHAPTERS,
        RELIABLE_PAGES,
        CHECKED_REGULARLY,
    }

    fun await(candidates: List<Candidate>): List<Ranked> {
        if (candidates.isEmpty()) return emptyList()
        val hasEnoughHistory = candidates.any { it.stat.races >= MIN_RACES_FOR_HISTORY }
        val fallbackComparator = compareByDescending<Candidate> { it.latestChapterNumber ?: -1.0 }
            .thenByDescending { it.latestChapterDate ?: Instant.DISTANT_PAST }
        val learnedComparator = compareByDescending<Candidate> { it.stat.winRate }
            .thenByDescending { it.stat.realPageRate }
            .thenBy { it.stat.avgFetchMs }
        val automaticComparator = compareByDescending<Candidate> { !it.stat.isDemoted }
            .then(if (hasEnoughHistory) learnedComparator else fallbackComparator)
        val overallComparator = compareByDescending<Candidate> { it.stat.pinned }
            .thenBy(nullsLast()) { it.stat.manualOrder }
            .then(automaticComparator)

        return candidates
            .sortedWith(overallComparator)
            .map { Ranked(it.mangaId, reasonFor(it, hasEnoughHistory)) }
    }

    private fun reasonFor(candidate: Candidate, hasEnoughHistory: Boolean): Reason = when {
        candidate.stat.pinned -> Reason.PINNED
        candidate.stat.manualOrder != null -> Reason.MOVED
        candidate.stat.consecutiveFailures > 0 -> Reason.PAGES_FAILING
        candidate.stat.lastCheckHadOnlyPlaceholders -> Reason.PLACEHOLDER_ONLY
        !hasEnoughHistory -> Reason.NOT_ENOUGH_HISTORY
        candidate.stat.races > 0 && candidate.stat.winRate >= 0.5 -> Reason.FASTEST_WITH_NEW_CHAPTERS
        candidate.stat.realPageChecks > 0 && candidate.stat.realPageRate >= 0.9 -> Reason.RELIABLE_PAGES
        else -> Reason.CHECKED_REGULARLY
    }

    companion object {
        /** Races seen across the merge's sources before switching from the newest-chapter fallback to learned ranks. */
        const val MIN_RACES_FOR_HISTORY = 3
    }
}
