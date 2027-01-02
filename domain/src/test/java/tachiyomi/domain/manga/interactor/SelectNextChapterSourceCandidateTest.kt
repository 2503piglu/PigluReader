package tachiyomi.domain.manga.interactor

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

@Execution(ExecutionMode.CONCURRENT)
class SelectNextChapterSourceCandidateTest {

    private val interactor = SelectNextChapterSourceCandidate()

    private fun copy(mangaId: Long, chapterUrl: String = "$mangaId") =
        SelectNextChapterSourceCandidate.Copy(mangaId, chapterUrl)

    @Test
    fun `picks the best-ranked copy that is not the current source`() {
        val copies = listOf(copy(1), copy(2), copy(3))

        val result = interactor.await(
            copies = copies,
            rankedMangaIds = listOf(3L, 1L, 2L),
            rejectedMangaIds = emptySet(),
            currentMangaId = 3L,
        )

        result shouldBe copy(1)
    }

    @Test
    fun `never offers the current source again`() {
        val copies = listOf(copy(1))

        val result = interactor.await(
            copies = copies,
            rankedMangaIds = listOf(1L),
            rejectedMangaIds = emptySet(),
            currentMangaId = 1L,
        )

        result shouldBe null
    }

    @Test
    fun `never offers a source already rejected for this chapter`() {
        val copies = listOf(copy(1), copy(2), copy(3))

        val result = interactor.await(
            copies = copies,
            rankedMangaIds = listOf(1L, 2L, 3L),
            rejectedMangaIds = setOf(1L),
            currentMangaId = 3L,
        )

        result shouldBe copy(2)
    }

    @Test
    fun `returns null once every candidate is either current or rejected`() {
        val copies = listOf(copy(1), copy(2))

        val result = interactor.await(
            copies = copies,
            rankedMangaIds = listOf(1L, 2L),
            rejectedMangaIds = setOf(1L),
            currentMangaId = 2L,
        )

        result shouldBe null
    }

    @Test
    fun `a copy with no known rank is tried last`() {
        val copies = listOf(copy(1), copy(2))

        val result = interactor.await(
            copies = copies,
            rankedMangaIds = listOf(2L),
            rejectedMangaIds = emptySet(),
            currentMangaId = 3L,
        )

        result shouldBe copy(2)
    }
}
