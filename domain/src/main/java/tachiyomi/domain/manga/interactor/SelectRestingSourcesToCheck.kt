package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.MergedSourceRankStat
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * PigluReader customization: picks which of the sources a merged manga isn't using should be looked at again. That's
 * about once a month while all is well. It's soon after the manga's chapters stop coming for clearly longer than
 * usual, its newest source keeps failing, or a chapter was skipped, and then ever less often the longer that lasts,
 * so a finished series costs next to nothing.
 */
@Inject
class SelectRestingSourcesToCheck(
    private val chooseMergedSources: ChooseMergedSources,
) {

    /**
     * @param shown every chapter the merged manga shows, from any source.
     * @param newestStat the record of the source chosen for its newest chapters, if there is one.
     */
    fun await(
        restingMangaIds: Collection<Long>,
        shown: List<Chapter>,
        newestStat: MergedSourceRankStat?,
        stats: Map<Long, MergedSourceRankStat>,
        now: Instant,
    ): Set<Long> {
        if (restingMangaIds.isEmpty()) return emptySet()
        val troubleSince = listOfNotNull(quietSince(shown, newestStat, now), skippedSince(shown)).maxOrNull()
        val interval = troubleSince
            ?.let { ((now - it) / 2).coerceIn(SHORTEST_INTERVAL, LONGEST_INTERVAL) }
            ?: LONGEST_INTERVAL
        return restingMangaIds.filterTo(mutableSetOf()) { mangaId ->
            val lastCheckedAt = stats[mangaId]?.lastCheckedAt ?: return@filterTo true
            now - lastCheckedAt >= interval || (troubleSince != null && lastCheckedAt < troubleSince)
        }
    }

    /** When the newest chapter came out, if that's too long ago or its source is failing. */
    private fun quietSince(shown: List<Chapter>, newestStat: MergedSourceRankStat?, now: Instant): Instant? {
        val releases = shown
            .filter { it.isRecognizedNumber && !it.isPlaceholder }
            .groupBy { it.chapterNumber }
            .mapNotNull { (_, copies) -> copies.mapNotNull { it.dateUpload }.minOrNull() }
            .filter { it <= now }
            .sortedDescending()
        val newestRelease = releases.firstOrNull() ?: return null
        val isFailing = (newestStat?.consecutiveFailures ?: 0) >= ChooseMergedSources.FAILURES_BEFORE_REPLACING
        val isQuiet = now - newestRelease > usualGap(releases) * QUIET_FACTOR + QUIET_MARGIN
        return newestRelease.takeIf { isFailing || isQuiet }
    }

    /** When the app first saw that the last skipped chapter was skipped. */
    private fun skippedSince(shown: List<Chapter>): Instant? {
        val lastSkipped = chooseMergedSources.gaps(shown).maxOrNull() ?: return null
        return shown.filter { it.chapterNumber > lastSkipped && !it.isPlaceholder }.minOfOrNull { it.dateFetch }
    }

    private fun usualGap(releasesNewestFirst: List<Instant>): Duration {
        val gaps = releasesNewestFirst.take(RECENT_RELEASES).zipWithNext { newer, older -> newer - older }.sorted()
        if (gaps.size < 3) return UNKNOWN_GAP
        return gaps[gaps.size / 2].coerceIn(1.days, 30.days)
    }

    private companion object {
        val SHORTEST_INTERVAL = 3.days
        val LONGEST_INTERVAL = 30.days
        val QUIET_MARGIN = 2.days
        val UNKNOWN_GAP = 7.days
        const val QUIET_FACTOR = 1.5
        const val RECENT_RELEASES = 11
    }
}
