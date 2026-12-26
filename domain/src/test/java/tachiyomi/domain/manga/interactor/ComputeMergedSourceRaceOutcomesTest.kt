package tachiyomi.domain.manga.interactor

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.chapter.model.Chapter

@Execution(ExecutionMode.CONCURRENT)
class ComputeMergedSourceRaceOutcomesTest {

    private val interactor = ComputeMergedSourceRaceOutcomes()

    private fun chapter(mangaId: Long, chapterNumber: Double, name: String = "Chapter") = Chapter.create().copy(
        mangaId = mangaId,
        chapterNumber = chapterNumber,
        name = name,
    )

    @Test
    fun `a chapter number no other source has yet credits no one`() {
        val result = interactor.await(
            chaptersBeforeByManga = mapOf(10L to emptyList(), 20L to emptyList()),
            newChaptersByManga = mapOf(10L to listOf(chapter(10, 5.0))),
        )

        result[10L]?.races ?: 0 shouldBe 0
    }

    @Test
    fun `a source that already has the chapter number is credited a win once another catches up`() {
        val result = interactor.await(
            chaptersBeforeByManga = mapOf(
                10L to listOf(chapter(10, 5.0)),
                20L to emptyList(),
            ),
            newChaptersByManga = mapOf(20L to listOf(chapter(20, 5.0))),
        )

        result[10L] shouldBe ComputeMergedSourceRaceOutcomes.Outcome(wins = 1, races = 1)
        result[20L] shouldBe ComputeMergedSourceRaceOutcomes.Outcome(wins = 0, races = 1, hadOnlyPlaceholders = false)
    }

    @Test
    fun `several prior holders of the same chapter number are all credited the win`() {
        val result = interactor.await(
            chaptersBeforeByManga = mapOf(
                10L to listOf(chapter(10, 5.0)),
                20L to listOf(chapter(20, 5.0)),
                30L to emptyList(),
            ),
            newChaptersByManga = mapOf(30L to listOf(chapter(30, 5.0))),
        )

        result[10L] shouldBe ComputeMergedSourceRaceOutcomes.Outcome(wins = 1, races = 1)
        result[20L] shouldBe ComputeMergedSourceRaceOutcomes.Outcome(wins = 1, races = 1)
        result[30L] shouldBe ComputeMergedSourceRaceOutcomes.Outcome(wins = 0, races = 1, hadOnlyPlaceholders = false)
    }

    @Test
    fun `an unrecognized chapter number never races`() {
        val result = interactor.await(
            chaptersBeforeByManga = mapOf(10L to listOf(chapter(10, -1.0))),
            newChaptersByManga = mapOf(20L to listOf(chapter(20, -1.0))),
        )

        result.values.sumOf { it.races } shouldBe 0
    }

    @Test
    fun `a check that only turned up placeholders is marked as such`() {
        val result = interactor.await(
            chaptersBeforeByManga = emptyMap(),
            newChaptersByManga = mapOf(10L to listOf(chapter(10, 5.0, name = "Ch.5 placeholder"))),
        )

        result[10L]?.hadOnlyPlaceholders shouldBe true
    }

    @Test
    fun `a check that turned up at least one real chapter is not marked placeholder-only`() {
        val result = interactor.await(
            chaptersBeforeByManga = emptyMap(),
            newChaptersByManga = mapOf(
                10L to listOf(chapter(10, 5.0, name = "Ch.5 placeholder"), chapter(10, 6.0, name = "Chapter 6")),
            ),
        )

        result[10L]?.hadOnlyPlaceholders shouldBe false
    }

    @Test
    fun `no new chapters means no outcome at all for that source`() {
        val result = interactor.await(
            chaptersBeforeByManga = mapOf(10L to listOf(chapter(10, 5.0))),
            newChaptersByManga = emptyMap(),
        )

        result[10L] shouldBe null
    }
}
