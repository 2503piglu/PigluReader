package mihon.domain.manga.interactor

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.interactor.RankMergedSources
import tachiyomi.domain.manga.interactor.SelectNextChapterSourceCandidate
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.source.service.SourceManager

class FindAnotherChapterSourceTest {

    private val mergeId = 100L
    private val chapterNumber = 1.0
    private val sourceA = 1L
    private val sourceB = 2L
    private val sourceC = 3L

    private fun chapter(mangaId: Long) = Chapter.create().copy(
        id = mangaId,
        mangaId = mangaId,
        chapterNumber = chapterNumber,
    )

    @Test
    fun `moves from A to B to C and never offers A again`() = runTest {
        val rejected = mutableSetOf<Long>()
        val mangaMergeRepository = mockk<MangaMergeRepository>(relaxed = true)
        coEvery { mangaMergeRepository.getChapterRejections(mergeId, chapterNumber) } answers { rejected.toSet() }
        coEvery {
            mangaMergeRepository.addChapterRejection(mergeId, chapterNumber, any(), any())
        } answers { rejected += thirdArg<Long>() }

        val getMergedReferencesById = mockk<GetMergedReferencesById>()
        coEvery { getMergedReferencesById.await(mergeId) } returns listOf(sourceA, sourceB, sourceC).map {
            MergedMangaReference(
                id = it,
                mergeId = mergeId,
                mangaId = it,
                getChapterUpdates = true,
                isInfoManga = false,
            )
        }

        val getChaptersByMangaId = mockk<GetChaptersByMangaId>()
        coEvery { getChaptersByMangaId.await(any()) } answers { listOf(chapter(firstArg<Long>())) }

        val verifyMergedChapterPages = mockk<VerifyMergedChapterPages>()
        coEvery { verifyMergedChapterPages.await(any(), any()) } returns true

        val findAnotherChapterSource = FindAnotherChapterSource(
            mangaMergeRepository = mangaMergeRepository,
            getManga = mockk<GetManga>(relaxed = true),
            getMergedReferencesById = getMergedReferencesById,
            getChaptersByMangaId = getChaptersByMangaId,
            rankMergedSources = RankMergedSources(),
            selectNextChapterSourceCandidate = SelectNextChapterSourceCandidate(),
            sourceManager = mockk<SourceManager>(relaxed = true),
            downloadManager = mockk(relaxed = true),
            autoMergeLibraryForLatestUpdates = mockk(relaxed = true),
            verifyMergedChapterPages = verifyMergedChapterPages,
        )

        val aToB = findAnotherChapterSource.await(mergeId, chapterNumber, currentMangaId = sourceA)
        aToB shouldBe FindAnotherChapterSource.Result.Switched(sourceB, chapter(sourceB))
        rejected shouldBe setOf(sourceA)

        val bToC = findAnotherChapterSource.await(mergeId, chapterNumber, currentMangaId = sourceB)
        bToC shouldBe FindAnotherChapterSource.Result.Switched(sourceC, chapter(sourceC))
        rejected shouldBe setOf(sourceA, sourceB)
    }
}
