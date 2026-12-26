package tachiyomi.domain.manga.model

import kotlin.time.Instant

/**
 * PigluReader customization: how well a linked source ([mangaId]) of a merged manga ([mergeId])
 * has performed, so [tachiyomi.domain.manga.interactor.RankMergedSources] can rank it instead of
 * checking every linked source on every library update.
 */
data class MergedSourceRankStat(
    val mangaId: Long,
    val firstSeenWins: Long = 0,
    val races: Long = 0,
    val realPageSuccesses: Long = 0,
    val realPageChecks: Long = 0,
    val totalFetchMs: Long = 0,
    val fetchCount: Long = 0,
    val consecutiveFailures: Long = 0,
    val lastCheckHadOnlyPlaceholders: Boolean = false,
    val lastCheckedAt: Instant? = null,
    val pinned: Boolean = false,
    val manualOrder: Long? = null,
) {
    val winRate: Double get() = if (races > 0) firstSeenWins.toDouble() / races else 0.0
    val realPageRate: Double get() = if (realPageChecks > 0) realPageSuccesses.toDouble() / realPageChecks else 1.0
    val avgFetchMs: Double get() = if (fetchCount > 0) totalFetchMs.toDouble() / fetchCount else Double.MAX_VALUE

    /** Placeholders and failed pages push a source down the ranking. */
    val isDemoted: Boolean get() = consecutiveFailures > 0 || lastCheckHadOnlyPlaceholders
}
