package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.manga.model.MergedSourceRankStat
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * PigluReader customization: picks which of a merged manga's linked sources the library updater
 * should check this time - the point of ranking sources at all. A normal update checks only the
 * top few; the rest are checked about once a week, spread over days by how long it's actually
 * been since each was last checked, so a source that gets faster can still rise. If every one of
 * the top sources is currently failing or stuck, every linked source is checked at once instead,
 * since there's no point trusting a top few that aren't delivering.
 */
@Inject
class SelectMergedSourcesToCheck {

    fun await(
        rankedMangaIds: List<Long>,
        stats: Map<Long, MergedSourceRankStat>,
        now: Instant,
        regularCount: Int = REGULAR_COUNT,
        weeklyInterval: kotlin.time.Duration = 7.days,
    ): Set<Long> {
        if (rankedMangaIds.isEmpty()) return emptySet()
        val top = rankedMangaIds.take(regularCount)
        val allTopUnhealthy = top.isNotEmpty() && top.all { (stats[it]?.consecutiveFailures ?: 0) > 0 }
        if (allTopUnhealthy) return rankedMangaIds.toSet()

        val due = rankedMangaIds.drop(regularCount).filter { mangaId ->
            val lastCheckedAt = stats[mangaId]?.lastCheckedAt
            lastCheckedAt == null || now - lastCheckedAt >= weeklyInterval
        }
        return (top + due).toSet()
    }

    companion object {
        const val REGULAR_COUNT = 3
    }
}
