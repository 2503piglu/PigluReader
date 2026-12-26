package tachiyomi.domain.manga.interactor

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.manga.model.MergedSourceRankStat
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

@Execution(ExecutionMode.CONCURRENT)
class SelectMergedSourcesToCheckTest {

    private val interactor = SelectMergedSourcesToCheck()
    private val now = Instant.fromEpochMilliseconds(30.days.inWholeMilliseconds)

    @Test
    fun `an empty ranking checks nothing`() {
        interactor.await(emptyList(), emptyMap(), now) shouldBe emptySet()
    }

    @Test
    fun `with fewer sources than the regular count, every one is checked`() {
        val result = interactor.await(listOf(1L, 2L), emptyMap(), now, regularCount = 3)

        result shouldBe setOf(1L, 2L)
    }

    @Test
    fun `only the top sources are checked when none of them are due or unhealthy`() {
        val ranked = listOf(1L, 2L, 3L, 4L, 5L)
        val stats = (4L..5L).associateWith { MergedSourceRankStat(mangaId = it, lastCheckedAt = now) }

        val result = interactor.await(ranked, stats, now, regularCount = 3)

        result shouldBe setOf(1L, 2L, 3L)
    }

    @Test
    fun `a non-top source never checked before is due`() {
        val ranked = listOf(1L, 2L, 3L, 4L)

        val result = interactor.await(ranked, emptyMap(), now, regularCount = 3)

        result shouldBe setOf(1L, 2L, 3L, 4L)
    }

    @Test
    fun `a non-top source checked recently is skipped, one checked over a week ago is due`() {
        val ranked = listOf(1L, 2L, 3L, 4L, 5L)
        val stats = mapOf(
            4L to MergedSourceRankStat(mangaId = 4, lastCheckedAt = now - 1.days),
            5L to MergedSourceRankStat(mangaId = 5, lastCheckedAt = now - 8.days),
        )

        val result = interactor.await(ranked, stats, now, regularCount = 3, weeklyInterval = 7.days)

        result shouldBe setOf(1L, 2L, 3L, 5L)
    }

    @Test
    fun `when every top source is failing, every linked source is checked at once`() {
        val ranked = listOf(1L, 2L, 3L, 4L, 5L)
        val stats = mapOf(
            1L to MergedSourceRankStat(mangaId = 1, consecutiveFailures = 1, lastCheckedAt = now),
            2L to MergedSourceRankStat(mangaId = 2, consecutiveFailures = 2, lastCheckedAt = now),
            3L to MergedSourceRankStat(mangaId = 3, consecutiveFailures = 1, lastCheckedAt = now),
            4L to MergedSourceRankStat(mangaId = 4, lastCheckedAt = now),
            5L to MergedSourceRankStat(mangaId = 5, lastCheckedAt = now),
        )

        val result = interactor.await(ranked, stats, now, regularCount = 3)

        result shouldBe setOf(1L, 2L, 3L, 4L, 5L)
    }

    @Test
    fun `only some of the top sources failing does not trigger checking everything`() {
        val ranked = listOf(1L, 2L, 3L, 4L, 5L)
        val stats = mapOf(
            1L to MergedSourceRankStat(mangaId = 1, consecutiveFailures = 1, lastCheckedAt = now),
            4L to MergedSourceRankStat(mangaId = 4, lastCheckedAt = now),
            5L to MergedSourceRankStat(mangaId = 5, lastCheckedAt = now),
        )

        val result = interactor.await(ranked, stats, now, regularCount = 3)

        result shouldBe setOf(1L, 2L, 3L)
    }
}
