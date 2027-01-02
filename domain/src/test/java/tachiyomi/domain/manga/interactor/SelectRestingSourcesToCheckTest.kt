package tachiyomi.domain.manga.interactor

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.MergedSourceRankStat
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

@Execution(ExecutionMode.CONCURRENT)
class SelectRestingSourcesToCheckTest {

    private val interactor = SelectRestingSourcesToCheck(ChooseMergedSources())
    private val now = Instant.fromEpochSeconds(1_800_000_000)
    private val resting = 9L

    /** Weekly chapters 1 to [count], the newest [newestAge] old. */
    private fun weekly(newestAge: Duration, count: Int = 30, without: Int? = null): List<Chapter> {
        return (1..count).filter { it != without }.map { number ->
            val releasedAt = now - newestAge - ((count - number) * 7).days
            Chapter.create().copy(chapterNumber = number.toDouble(), dateUpload = releasedAt, dateFetch = releasedAt)
        }
    }

    private fun isDue(shown: List<Chapter>, lastChecked: Duration?, newestFailures: Long = 0): Boolean {
        val stat = MergedSourceRankStat(resting, lastCheckedAt = lastChecked?.let { now - it })
        val newest = MergedSourceRankStat(mangaId = 2, consecutiveFailures = newestFailures)
        return resting in interactor.await(listOf(resting), shown, newest, mapOf(resting to stat), now)
    }

    @Test
    fun `while chapters keep coming, a resting source is checked once a month`() {
        isDue(weekly(newestAge = 2.days), lastChecked = 29.days) shouldBe false
        isDue(weekly(newestAge = 2.days), lastChecked = 31.days) shouldBe true
    }

    @Test
    fun `a source never looked at is due`() {
        isDue(weekly(newestAge = 2.days), lastChecked = null) shouldBe true
    }

    @Test
    fun `a week late is usual for weekly chapters, two weeks is not`() {
        isDue(weekly(newestAge = 9.days), lastChecked = 20.days) shouldBe false
        isDue(weekly(newestAge = 14.days), lastChecked = 20.days) shouldBe true
    }

    @Test
    fun `the longer nothing comes, the less often it's checked`() {
        isDue(weekly(newestAge = 14.days), lastChecked = 8.days) shouldBe true
        isDue(weekly(newestAge = 40.days), lastChecked = 8.days) shouldBe false
        isDue(weekly(newestAge = 40.days), lastChecked = 21.days) shouldBe true
        isDue(weekly(newestAge = 400.days), lastChecked = 29.days) shouldBe false
        isDue(weekly(newestAge = 400.days), lastChecked = 31.days) shouldBe true
    }

    @Test
    fun `a newest source that keeps failing doesn't wait for the silence to last`() {
        isDue(weekly(newestAge = 4.days), lastChecked = 6.days, newestFailures = 1) shouldBe false
        isDue(weekly(newestAge = 4.days), lastChecked = 6.days, newestFailures = 3) shouldBe true
        isDue(weekly(newestAge = 4.days), lastChecked = 1.days, newestFailures = 3) shouldBe false
    }

    @Test
    fun `a chapter just skipped is looked for soon, an old gap is not`() {
        isDue(weekly(newestAge = 1.days, without = 29), lastChecked = 5.days) shouldBe true
        isDue(weekly(newestAge = 1.days, without = 29), lastChecked = 0.days) shouldBe false
        isDue(weekly(newestAge = 1.days, without = 3), lastChecked = 20.days) shouldBe false
    }
}
