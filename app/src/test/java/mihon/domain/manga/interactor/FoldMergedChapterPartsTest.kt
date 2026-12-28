package mihon.domain.manga.interactor

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.repository.MangaMergeRepository

class FoldMergedChapterPartsTest {

    private val mergeId = 100L
    private val baseChapterNumber = 89.0
    private val sourceSplit = 1L
    private val sourceWhole = 2L

    private fun chapter(mangaId: Long, number: Double) = Chapter.create().copy(
        id = mangaId * 1000 + (number * 10).toLong(),
        mangaId = mangaId,
        chapterNumber = number,
    )

    private fun interactor(chaptersBySource: Map<Long, List<Chapter>>): FoldMergedChapterParts {
        val mangaMergeRepository = mockk<MangaMergeRepository>(relaxed = true)
        val getMergedReferencesById = mockk<GetMergedReferencesById>()
        coEvery { getMergedReferencesById.await(mergeId) } returns chaptersBySource.keys.map {
            MergedMangaReference(
                id = it,
                mergeId = mergeId,
                mangaId = it,
                getChapterUpdates = true,
                isInfoManga = false,
            )
        }
        val getChaptersByMangaId = mockk<GetChaptersByMangaId>()
        coEvery { getChaptersByMangaId.await(any()) } answers { chaptersBySource.getValue(firstArg<Long>()) }
        return FoldMergedChapterParts(mangaMergeRepository, getMergedReferencesById, getChaptersByMangaId)
    }

    @Test
    fun `folds split parts not covered by the newly picked source`() = runTest {
        val chaptersBySource = mapOf(
            sourceSplit to listOf(
                chapter(sourceSplit, baseChapterNumber),
                chapter(sourceSplit, 89.1),
                chapter(sourceSplit, 89.2),
            ),
            sourceWhole to listOf(chapter(sourceWhole, baseChapterNumber)),
        )
        val folded = interactor(chaptersBySource).await(mergeId, baseChapterNumber, newMangaId = sourceWhole)

        folded shouldBe setOf(89.1, 89.2)
    }

    @Test
    fun `keeps parts as normal rows when the newly picked source has them too`() = runTest {
        val chaptersBySource = mapOf(
            sourceSplit to listOf(chapter(sourceSplit, baseChapterNumber), chapter(sourceSplit, 89.1)),
        )
        val folded = interactor(chaptersBySource).await(mergeId, baseChapterNumber, newMangaId = sourceSplit)

        folded shouldBe emptySet()
    }

    @Test
    fun `picking Automatic only unfolds, without folding anything new`() = runTest {
        val mangaMergeRepository = mockk<MangaMergeRepository>(relaxed = true)
        val interactor = FoldMergedChapterParts(
            mangaMergeRepository,
            mockk(relaxed = true),
            mockk(relaxed = true),
        )

        val folded = interactor.await(mergeId, baseChapterNumber, newMangaId = null)

        folded shouldBe emptySet()
        coVerify(exactly = 1) { mangaMergeRepository.clearChapterFold(mergeId, baseChapterNumber) }
        coVerify(exactly = 0) { mangaMergeRepository.foldChapterParts(any(), any(), any()) }
    }

    @Test
    fun `a part that doesn't exist yet when folding isn't swept in, even if it arrives later`() = runTest {
        val chaptersBySource = mutableMapOf(
            sourceSplit to listOf(chapter(sourceSplit, baseChapterNumber), chapter(sourceSplit, 89.1)),
            sourceWhole to listOf(chapter(sourceWhole, baseChapterNumber)),
        )
        val interactor = interactor(chaptersBySource)

        // Only 89.1 exists when the source is picked, so only 89.1 is folded.
        val firstFold = interactor.await(mergeId, baseChapterNumber, newMangaId = sourceWhole)
        firstFold shouldBe setOf(89.1)

        // sourceSplit now also posts 89.2, after the fold above was computed and stored; without the source
        // being picked again, that stored fold never changes, so dedupe (see GetMergedChaptersByMangaIdTest)
        // shows 89.2 as an ordinary new chapter rather than treating it as already folded.
        //
        // Re-picking the same source afterwards is itself a new source change, so it's expected to fold 89.2
        // too this time, same as any other pick.
        chaptersBySource[sourceSplit] = chaptersBySource.getValue(sourceSplit) + chapter(sourceSplit, 89.2)
        val secondFold = interactor.await(mergeId, baseChapterNumber, newMangaId = sourceWhole)
        secondFold shouldBe setOf(89.1, 89.2)
    }

    @Test
    fun `a fractional base chapter never folds the next whole chapter or its own parts`() = runTest {
        val fractionalBase = 112.7
        val chaptersBySource = mapOf(
            sourceSplit to listOf(
                chapter(sourceSplit, 112.5),
                chapter(sourceSplit, 112.6),
                chapter(sourceSplit, fractionalBase),
                chapter(sourceSplit, 112.8),
                chapter(sourceSplit, 113.0),
                chapter(sourceSplit, 113.3),
            ),
            sourceWhole to listOf(chapter(sourceWhole, fractionalBase)),
        )
        val folded = interactor(chaptersBySource).await(mergeId, fractionalBase, newMangaId = sourceWhole)

        folded shouldBe setOf(112.8)
    }
}
