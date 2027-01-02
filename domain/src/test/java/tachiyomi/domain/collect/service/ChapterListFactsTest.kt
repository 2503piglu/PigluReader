package tachiyomi.domain.collect.service

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

class ChapterListFactsTest {

    private val start = Instant.fromEpochSeconds(1_750_000_000)

    /** Listed like a source does, the newest first. */
    private fun chapters(vararg releases: Pair<Double, Int?>, scanlator: String? = null): List<Chapter> {
        return releases.reversed().mapIndexed { index, (number, day) ->
            Chapter.create().copy(
                chapterNumber = number,
                name = "Chapter $number",
                dateUpload = day?.let { start + it.days },
                sourceOrder = index.toLong(),
                scanlator = scanlator,
            )
        }
    }

    @Test
    fun `reads the newest and first release and the usual days between`() {
        val facts = ChapterListFacts.of(
            chapters(1.0 to 0, 2.0 to 7, 3.0 to 14, 3.5 to 15, 4.0 to 21, 5.0 to 28, 6.0 to 60, scanlator = "Group"),
        )

        facts.totalChapters shouldBe 6
        facts.newestChapter shouldBe 6.0
        facts.newestChapterAt shouldBe start + 60.days
        facts.firstChapterAt shouldBe start
        facts.usualDaysBetween shouldBe 7.0
        facts.missingChapters.shouldBeEmpty()
        facts.scanlators shouldBe listOf("Group")
    }

    @Test
    fun `chapters put up together are one release, and two releases aren't enough`() {
        ChapterListFacts.of(chapters(1.0 to 0, 2.0 to 0, 3.0 to 0, 4.0 to 9)).usualDaysBetween shouldBe null
        ChapterListFacts.of(chapters(1.0 to 0, 2.0 to 0, 3.0 to 4, 4.0 to 14)).usualDaysBetween shouldBe 7.0
    }

    @Test
    fun `lists the missing chapters in between`() {
        ChapterListFacts.of(chapters(1.0 to 0, 3.0 to 1, 3.5 to 2, 8.0 to 3)).missingChapters shouldBe
            listOf(2..2, 4..7)
    }

    @Test
    fun `leaves empty what the source doesn't tell`() {
        ChapterListFacts.of(emptyList()) shouldBe ChapterListFacts()

        val facts = ChapterListFacts.of(chapters(1.0 to null, 2.0 to null, -1.0 to null))
        facts.totalChapters shouldBe 3
        facts.newestChapter shouldBe null
        facts.newestChapterAt shouldBe null
        facts.firstChapterAt shouldBe null
        facts.usualDaysBetween shouldBe null
    }

    @Test
    fun `the newest chapter is the last one released, not a wrong high number`() {
        ChapterListFacts.of(chapters(1.0 to 0, 723.0 to 1, 2.0 to 2)).newestChapter shouldBe 2.0
    }
}
