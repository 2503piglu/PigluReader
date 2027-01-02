package tachiyomi.domain.manga.interactor

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.MergedSourceRankStat

@Execution(ExecutionMode.CONCURRENT)
class ChooseMergedSourcesTest {

    private val interactor = ChooseMergedSources()

    private val first = 1L
    private val sourceB = 2L
    private val sourceC = 3L
    private val sourceD = 4L

    /** @param numbers oldest first, the other way round from a source's list. */
    private fun chapters(mangaId: Long, numbers: List<Double>, name: String = "Chapter"): List<Chapter> {
        return numbers.mapIndexed { index, number ->
            Chapter.create().copy(
                mangaId = mangaId,
                name = name,
                chapterNumber = number,
                sourceOrder = numbers.size - index.toLong(),
            )
        }
    }

    private fun source(
        mangaId: Long,
        numbers: IntRange,
        without: Set<Int> = emptySet(),
        extra: List<Double> = emptyList(),
        stat: MergedSourceRankStat = MergedSourceRankStat(mangaId),
    ): ChooseMergedSources.Candidate {
        val all = (numbers - without).map { it.toDouble() } + extra
        return ChooseMergedSources.Candidate(mangaId, chapters(mangaId, all.sorted()), stat)
    }

    private fun choose(
        main: ChooseMergedSources.Candidate,
        vararg others: ChooseMergedSources.Candidate,
        current: ChooseMergedSources.Candidate? = null,
        keepOne: Boolean = false,
    ) = interactor.await(
        kept = listOf(main),
        current = current,
        others = others.toList(),
        shown = main.chapters + current?.chapters.orEmpty(),
        keepOne = keepOne,
    )

    @Test
    fun `only the source with the newest chapters is chosen`() {
        val choice = choose(source(first, 1..100), source(sourceB, 1..120), source(sourceC, 1..132))

        choice shouldBe ChooseMergedSources.Choice(newestMangaId = sourceC, gapFillers = emptyMap())
    }

    @Test
    fun `a chapter both sources skipped comes from a third, and only that chapter`() {
        val choice = choose(
            source(first, 1..100, without = setOf(57)),
            source(sourceB, 1..132, without = setOf(57, 120)),
            source(sourceC, 1..119),
            source(sourceD, 110..125),
        )

        choice.newestMangaId shouldBe sourceB
        choice.gapFillers shouldBe mapOf(sourceC to setOf(57), sourceD to setOf(120))
    }

    @Test
    fun `one source takes every gap it can before another is used`() {
        val choice = choose(
            source(first, 1..100, without = setOf(20, 30)),
            source(sourceB, 1..132, without = setOf(20, 30)),
            source(sourceC, 1..25),
            source(sourceD, 1..90),
        )

        choice.gapFillers shouldBe mapOf(sourceD to setOf(20, 30))
    }

    @Test
    fun `a wrong number far above the rest doesn't make a source the newest`() {
        val choice = choose(
            source(first, 1..130),
            source(sourceB, 1..131, extra = listOf(222.0, 301.0, 316.0, 723.0)),
            source(sourceC, 1..132),
        )

        choice.newestMangaId shouldBe sourceC
        choice.gapFillers shouldBe emptyMap()
    }

    @Test
    fun `a wrong number on the first source doesn't hide that another is ahead`() {
        val choice = choose(source(first, 1..130, extra = listOf(723.0)), source(sourceB, 1..132))

        choice shouldBe ChooseMergedSources.Choice(newestMangaId = sourceB, gapFillers = emptyMap())
    }

    @Test
    fun `chapters far ahead count once a second source has them too`() {
        val main = source(first, 1..50)

        choose(main, source(sourceB, 60..150)).newestMangaId shouldBe null
        choose(main, source(sourceB, 60..150), source(sourceC, 60..149)).newestMangaId shouldBe sourceB
    }

    @Test
    fun `split parts and extras aren't newer than the whole chapter`() {
        val main = source(first, 1..89)
        val split = source(sourceB, 1..88, extra = listOf(89.1, 89.2, 89.3))
        val ahead = source(sourceC, 1..90, extra = listOf(10.5))

        choose(main, split, ahead).newestMangaId shouldBe sourceC
        // Level with the first source, which is enough to be the one that might be first next time
        choose(main, split) shouldBe ChooseMergedSources.Choice(newestMangaId = sourceB, gapFillers = emptyMap())
    }

    @Test
    fun `a missing extra such as 10,5 isn't a gap`() {
        val choice = choose(
            source(first, 1..20),
            source(sourceB, 1..21),
            source(sourceC, 1..20, extra = listOf(10.5)),
        )

        choice.gapFillers shouldBe emptyMap()
    }

    @Test
    fun `a source that only has placeholders for the newest chapters isn't ahead`() {
        val placeholders = ChooseMergedSources.Candidate(
            sourceB,
            source(sourceB, 1..130).chapters + chapters(sourceB, listOf(131.0, 132.0), name = "placeholder"),
        )

        choose(source(first, 1..130), placeholders, source(sourceC, 1..131)).newestMangaId shouldBe sourceC
    }

    @Test
    fun `a source that starts over for each season isn't compared by number`() {
        val seasons = ChooseMergedSources.Candidate(
            sourceB,
            chapters(sourceB, ((1..140) + (1..30)).map { it.toDouble() }),
        )

        interactor.restartsNumbering(seasons.chapters) shouldBe true
        interactor.restartsNumbering(source(sourceC, 0..200, extra = listOf(10.5)).chapters) shouldBe false
        choose(source(first, 1..130), seasons, source(sourceC, 1..131)).newestMangaId shouldBe sourceC
    }

    @Test
    fun `a list the source gives oldest first isn't taken for seasons`() {
        val oldestFirst = (1..100).map { number ->
            Chapter.create().copy(mangaId = sourceB, chapterNumber = number.toDouble(), sourceOrder = number.toLong())
        }

        interactor.restartsNumbering(oldestFirst) shouldBe false
    }

    @Test
    fun `sources behind the first one aren't linked, unless an older merge has to settle on one`() {
        val main = source(first, 1..132)
        val behind = source(sourceB, 1..120)

        choose(main, behind).newestMangaId shouldBe null
        choose(main, behind, source(sourceC, 1..121), keepOne = true).newestMangaId shouldBe sourceC
    }

    @Test
    fun `no match at all changes nothing`() {
        choose(source(first, 1..10)) shouldBe ChooseMergedSources.Choice(null, emptyMap())
    }

    @Test
    fun `on a tie the source with the better record is chosen`() {
        val failingPages = MergedSourceRankStat(sourceB, realPageChecks = 10, realPageSuccesses = 5)
        val slow = MergedSourceRankStat(sourceC, fetchCount = 1, totalFetchMs = 9000)
        val quick = MergedSourceRankStat(sourceD, fetchCount = 1, totalFetchMs = 900)

        val choice = choose(
            source(first, 1..100),
            source(sourceB, 1..110, stat = failingPages),
            source(sourceC, 1..110, stat = slow),
            source(sourceD, 1..110, stat = quick),
        )

        choice.newestMangaId shouldBe sourceD
    }

    @Test
    fun `the chosen source stays until another gets further`() {
        val main = source(first, 1..100)
        val current = source(sourceB, 1..110)

        choose(main, source(sourceC, 1..110), current = current).newestMangaId shouldBe sourceB
        choose(main, source(sourceC, 1..111), current = current).newestMangaId shouldBe sourceC
    }

    @Test
    fun `a chosen source that keeps failing makes way for one that's level`() {
        val failing = MergedSourceRankStat(sourceB, consecutiveFailures = 3)
        val current = source(sourceB, 1..110, stat = failing)

        choose(source(first, 1..100), source(sourceC, 1..110), current = current).newestMangaId shouldBe sourceC
        choose(source(first, 1..100), source(sourceC, 1..109), current = current).newestMangaId shouldBe sourceB
    }

    @Test
    fun `a source the user pinned does the job unless another gets further`() {
        fun chooseWithPinned(other: ChooseMergedSources.Candidate) = interactor.await(
            kept = listOf(source(first, 1..100), source(sourceB, 1..110)),
            current = null,
            others = listOf(other),
            shown = emptyList(),
        )

        chooseWithPinned(source(sourceC, 1..110)).newestMangaId shouldBe null
        chooseWithPinned(source(sourceC, 1..111)).newestMangaId shouldBe sourceC
    }
}
