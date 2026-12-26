package tachiyomi.domain.manga.interactor

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.manga.model.MergedSourceRankStat
import kotlin.time.Instant

@Execution(ExecutionMode.CONCURRENT)
class RankMergedSourcesTest {

    private val interactor = RankMergedSources()

    private fun candidate(
        mangaId: Long,
        stat: MergedSourceRankStat = MergedSourceRankStat(mangaId = mangaId),
        latestChapterNumber: Double? = null,
        latestChapterDate: Instant? = null,
    ) = RankMergedSources.Candidate(mangaId, stat, latestChapterNumber, latestChapterDate)

    @Test
    fun `a pinned source always ranks first`() {
        val pinned = candidate(1, MergedSourceRankStat(mangaId = 1, pinned = true))
        val fastest = candidate(
            2,
            MergedSourceRankStat(mangaId = 2, firstSeenWins = 10, races = 10),
        )

        val result = interactor.await(listOf(fastest, pinned))

        result.map { it.mangaId } shouldBe listOf(1L, 2L)
        result.first().reason shouldBe RankMergedSources.Reason.PINNED
    }

    @Test
    fun `a manually moved source ranks above the automatic order but below a pin`() {
        val pinned = candidate(1, MergedSourceRankStat(mangaId = 1, pinned = true))
        val moved = candidate(2, MergedSourceRankStat(mangaId = 2, manualOrder = 0))
        val automatic = candidate(3)

        val result = interactor.await(listOf(automatic, moved, pinned))

        result.map { it.mangaId } shouldBe listOf(1L, 2L, 3L)
        result[1].reason shouldBe RankMergedSources.Reason.MOVED
    }

    @Test
    fun `without enough race history, the newest known chapter wins`() {
        val stale = candidate(1, latestChapterNumber = 5.0)
        val fresh = candidate(2, latestChapterNumber = 9.0)

        val result = interactor.await(listOf(stale, fresh))

        result.map { it.mangaId } shouldBe listOf(2L, 1L)
        result.first().reason shouldBe RankMergedSources.Reason.NOT_ENOUGH_HISTORY
    }

    @Test
    fun `tied chapter numbers fall back to the latest upload date`() {
        val older = candidate(1, latestChapterNumber = 5.0, latestChapterDate = Instant.fromEpochMilliseconds(1))
        val newer = candidate(2, latestChapterNumber = 5.0, latestChapterDate = Instant.fromEpochMilliseconds(2))

        val result = interactor.await(listOf(older, newer))

        result.map { it.mangaId } shouldBe listOf(2L, 1L)
    }

    @Test
    fun `once there is enough history, the source that wins races most often ranks first`() {
        val reliable = candidate(10, MergedSourceRankStat(mangaId = 10, firstSeenWins = 9, races = 10))
        val unreliable = candidate(11, MergedSourceRankStat(mangaId = 11, firstSeenWins = 1, races = 10))

        val result = interactor.await(listOf(reliable, unreliable))

        result.first().mangaId shouldBe 10L
        result.first().reason shouldBe RankMergedSources.Reason.FASTEST_WITH_NEW_CHAPTERS
    }

    @Test
    fun `a source failing pages is demoted below one that is not, even if it used to win races`() {
        val usedToWin = candidate(
            10,
            MergedSourceRankStat(mangaId = 10, firstSeenWins = 10, races = 10, consecutiveFailures = 1),
        )
        val steady = candidate(11, MergedSourceRankStat(mangaId = 11, firstSeenWins = 5, races = 10))

        val result = interactor.await(listOf(usedToWin, steady))

        result.first().mangaId shouldBe 11L
        result.last().mangaId shouldBe 10L
        result.last().reason shouldBe RankMergedSources.Reason.PAGES_FAILING
    }

    @Test
    fun `a source whose last check was only placeholders is demoted`() {
        val placeholderOnly = candidate(
            10,
            MergedSourceRankStat(mangaId = 10, firstSeenWins = 10, races = 10, lastCheckHadOnlyPlaceholders = true),
        )
        val steady = candidate(11, MergedSourceRankStat(mangaId = 11, firstSeenWins = 5, races = 10))

        val result = interactor.await(listOf(placeholderOnly, steady))

        result.first().mangaId shouldBe 11L
        result.last().mangaId shouldBe 10L
        result.last().reason shouldBe RankMergedSources.Reason.PLACEHOLDER_ONLY
    }

    @Test
    fun `an empty candidate list ranks to nothing`() {
        interactor.await(emptyList()) shouldBe emptyList()
    }
}
