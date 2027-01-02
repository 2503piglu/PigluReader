package tachiyomi.domain.chapter.interactor

import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.repository.MangaMergeRepository
import kotlin.time.Instant

@Execution(ExecutionMode.CONCURRENT)
class GetMergedChaptersByMangaIdTest {

    private val interactor = GetMergedChaptersByMangaId(
        mangaMergeRepository = mockk<MangaMergeRepository>(),
        chapterRepository = mockk<ChapterRepository>(),
    )

    private fun chapter(
        id: Long,
        mangaId: Long,
        name: String = "Chapter 1",
        chapterNumber: Double = 1.0,
        read: Boolean = false,
        dateUpload: Instant? = null,
    ) = Chapter.create().copy(
        id = id,
        mangaId = mangaId,
        name = name,
        chapterNumber = chapterNumber,
        read = read,
        dateUpload = dateUpload,
    )

    @Test
    fun `placeholder loses to a real copy even when the placeholder is downloaded`() {
        val placeholder = chapter(id = 1, mangaId = 10, name = "Ch.29 : placeholder")
        val real = chapter(id = 2, mangaId = 20, name = "Chapter 29")

        // The placeholder is the downloaded/preferred copy, yet the real copy must still win.
        val result = interactor.dedupe(
            listOf(placeholder, real),
            firstMangaId = null,
            preferredIds = setOf(placeholder.id),
        )

        result shouldBe listOf(real)
    }

    @Test
    fun `placeholder loses to a real copy even when the placeholder is read`() {
        val placeholder = chapter(id = 1, mangaId = 10, name = "Ch.29 : placeholder", read = true)
        val real = chapter(id = 2, mangaId = 20, name = "Chapter 29", read = false)

        val result = interactor.dedupe(listOf(placeholder, real), firstMangaId = null)

        // The real copy wins, but keeps the read mark the placeholder had.
        result shouldBe listOf(real.copy(read = true))
    }

    @Test
    fun `placeholder as the only copy is kept and stays a placeholder`() {
        val placeholder = chapter(id = 1, mangaId = 10, name = "Ch.29 : placeholder")

        val result = interactor.dedupe(listOf(placeholder), firstMangaId = null)

        result shouldBe listOf(placeholder)
        result.single().isPlaceholder shouldBe true
    }

    @Test
    fun `non-placeholder copies are never hidden behind a placeholder's download or read state`() {
        val placeholder = chapter(id = 1, mangaId = 10, name = "placeholder", read = true)
        val realA = chapter(id = 2, mangaId = 20, name = "Chapter 29", dateUpload = Instant.fromEpochMilliseconds(2))
        val realB = chapter(id = 3, mangaId = 30, name = "Chapter 29", dateUpload = Instant.fromEpochMilliseconds(1))

        // Among the real copies, the earliest upload still wins, same as before placeholders existed.
        val result = interactor.dedupe(listOf(placeholder, realA, realB), firstMangaId = null)

        result shouldBe listOf(realB.copy(read = true))
    }

    @Test
    fun `a remembered pick wins even over a placeholder`() {
        val real = chapter(id = 1, mangaId = 10, name = "Chapter 29")
        val pickedPlaceholder = chapter(id = 2, mangaId = 20, name = "Ch.29 : placeholder")

        val result = interactor.dedupe(
            listOf(real, pickedPlaceholder),
            firstMangaId = null,
            pickedMangaIds = mapOf(1.0 to pickedPlaceholder.mangaId),
        )

        result shouldBe listOf(pickedPlaceholder)
    }

    @Test
    fun `a remembered pick is used over the automatic download and read preference`() {
        val downloaded = chapter(id = 1, mangaId = 10, name = "Chapter 29 Group A")
        val picked = chapter(id = 2, mangaId = 20, name = "Chapter 29 Group B")

        val result = interactor.dedupe(
            listOf(downloaded, picked),
            firstMangaId = null,
            preferredIds = setOf(downloaded.id),
            pickedMangaIds = mapOf(1.0 to picked.mangaId),
        )

        result shouldBe listOf(picked)
    }

    @Test
    fun `a remembered pick that no longer matches any copy falls back to the automatic choice`() {
        val downloaded = chapter(id = 1, mangaId = 10, name = "Chapter 29")
        val other = chapter(id = 2, mangaId = 20, name = "Chapter 29")

        val result = interactor.dedupe(
            listOf(downloaded, other),
            firstMangaId = null,
            preferredIds = setOf(downloaded.id),
            pickedMangaIds = mapOf(1.0 to 999L),
        )

        result shouldBe listOf(downloaded)
    }

    @Test
    fun `several chapter numbers are deduped independently and sorted descending`() {
        val chapter1 = chapter(id = 1, mangaId = 10, chapterNumber = 1.0)
        val chapter2A = chapter(id = 2, mangaId = 10, chapterNumber = 2.0, name = "placeholder")
        val chapter2B = chapter(id = 3, mangaId = 20, chapterNumber = 2.0)

        val result = interactor.dedupe(listOf(chapter1, chapter2A, chapter2B), firstMangaId = null)

        result shouldBe listOf(chapter2B, chapter1)
    }

    @Test
    fun `copiesMatching returns every linked copy of the given chapter numbers`() {
        val chapter1A = chapter(id = 1, mangaId = 10, chapterNumber = 1.0)
        val chapter1B = chapter(id = 2, mangaId = 20, chapterNumber = 1.0)
        val chapter2A = chapter(id = 3, mangaId = 10, chapterNumber = 2.0)
        val chapter2B = chapter(id = 4, mangaId = 20, chapterNumber = 2.0)

        val result = interactor.copiesMatching(
            allCopies = listOf(chapter1A, chapter1B, chapter2A, chapter2B),
            chapters = listOf(chapter1A),
        )

        result shouldBe listOf(chapter1A, chapter1B)
    }

    @Test
    fun `copiesMatching returns nothing for a chapter number with no copies`() {
        val chapter1A = chapter(id = 1, mangaId = 10, chapterNumber = 1.0)
        val unrelated = chapter(id = 2, mangaId = 20, chapterNumber = 2.0, name = "unrelated")

        val result = interactor.copiesMatching(
            allCopies = listOf(unrelated),
            chapters = listOf(chapter1A),
        )

        result shouldBe emptyList()
    }

    @Test
    fun `a chapter number folded into another is left out of dedupe`() {
        val base = chapter(id = 1, mangaId = 10, chapterNumber = 89.0)
        val part = chapter(id = 2, mangaId = 20, chapterNumber = 89.1)

        val result = interactor.dedupe(listOf(base, part), firstMangaId = null, foldedPartNumbers = setOf(89.1))

        result shouldBe listOf(base)
    }

    @Test
    fun `a folded chapter number is still shown when it's also in alwaysShowNumbers`() {
        val base = chapter(id = 1, mangaId = 10, chapterNumber = 89.0)
        val part = chapter(id = 2, mangaId = 20, chapterNumber = 89.1)

        val result = interactor.dedupe(
            listOf(base, part),
            firstMangaId = null,
            foldedPartNumbers = setOf(89.1),
            alwaysShowNumbers = setOf(89.1),
        )

        result shouldBe listOf(part, base)
    }

    @Test
    fun `foldedCopies returns one representative copy per folded chapter number`() {
        val base = chapter(id = 1, mangaId = 10, chapterNumber = 89.0)
        val part1A = chapter(id = 2, mangaId = 20, chapterNumber = 89.1, name = "placeholder")
        val part1B = chapter(id = 3, mangaId = 30, chapterNumber = 89.1)
        val part2 = chapter(id = 4, mangaId = 20, chapterNumber = 89.2)

        val result = interactor.foldedCopies(
            chapters = listOf(base, part1A, part1B, part2),
            firstMangaId = null,
            foldedPartNumbers = setOf(89.1, 89.2),
        )

        result shouldBe listOf(part1B, part2)
    }

    @Test
    fun `the first source keeps its copies whatever another source's upload dates are`() {
        val kept = chapter(id = 1, mangaId = 10, dateUpload = Instant.fromEpochMilliseconds(9))
        val uploadedFirst = chapter(id = 2, mangaId = 20, dateUpload = Instant.fromEpochMilliseconds(1))

        interactor.dedupe(listOf(uploadedFirst, kept), firstMangaId = 10) shouldBe listOf(kept)
    }

    @Test
    fun `a downloaded, started or bookmarked copy still wins over the first source's`() {
        val kept = chapter(id = 1, mangaId = 10)
        val other = chapter(id = 2, mangaId = 20)
        val started = other.copy(lastPageRead = 5)
        val bookmarked = other.copy(bookmark = true)

        interactor.dedupe(listOf(kept, other), firstMangaId = 10, preferredIds = setOf(2)) shouldBe listOf(other)
        interactor.dedupe(listOf(kept, started), firstMangaId = 10) shouldBe listOf(started)
        interactor.dedupe(listOf(kept, bookmarked), firstMangaId = 10) shouldBe listOf(bookmarked)
    }

    @Test
    fun `a source linked later doesn't replace another source's copy either`() {
        val present = chapter(id = 1, mangaId = 20, dateUpload = Instant.fromEpochMilliseconds(9))
            .copy(dateFetch = Instant.fromEpochMilliseconds(100))
        val linkedLater = chapter(id = 2, mangaId = 30, dateUpload = Instant.fromEpochMilliseconds(1))
            .copy(dateFetch = Instant.fromEpochMilliseconds(200))

        interactor.dedupe(listOf(linkedLater, present), firstMangaId = 10) shouldBe listOf(present)
    }
}
