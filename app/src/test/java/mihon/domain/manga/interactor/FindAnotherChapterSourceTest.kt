package mihon.domain.manga.interactor

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.interactor.RankMergedSources
import tachiyomi.domain.manga.interactor.SelectNextChapterSourceCandidate
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.source.service.SourceManager
import kotlin.time.Duration

class FindAnotherChapterSourceTest {

    private val mergeId = 100L
    private val chapterNumber = 1.0
    private val sourceA = 1L
    private val sourceB = 2L
    private val sourceC = 3L

    private val openSourceChapters = mockk<OpenSourceChapters>()
    private val createMerge = mockk<CreateMerge>(relaxed = true)

    private fun chapter(mangaId: Long, number: Double = chapterNumber) = Chapter.create().copy(
        id = mangaId * 10 + number.toLong(),
        mangaId = mangaId,
        url = "$mangaId/$number",
        chapterNumber = number,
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
            foldMergedChapterParts = mockk(relaxed = true),
            openSourceChapters = openSourceChapters,
            createMerge = createMerge,
        )

        val aToB = findAnotherChapterSource.await(mergeId, chapterNumber, currentMangaId = sourceA)
        aToB shouldBe FindAnotherChapterSource.Result.Switched(sourceB, chapter(sourceB))
        rejected shouldBe setOf(sourceA)

        val bToC = findAnotherChapterSource.await(mergeId, chapterNumber, currentMangaId = sourceB)
        bToC shouldBe FindAnotherChapterSource.Result.Switched(sourceC, chapter(sourceC))
        rejected shouldBe setOf(sourceA, sourceB)
    }

    @Test
    fun `batch skips the wide search when every chapter's linked sources already work`() = runTest {
        val chapterOne = 1.0
        val chapterTwo = 2.0
        val rejectedByChapter = mutableMapOf<Double, MutableSet<Long>>()
        val mangaMergeRepository = mockk<MangaMergeRepository>(relaxed = true)
        coEvery { mangaMergeRepository.getChapterRejections(mergeId, any()) } answers {
            rejectedByChapter.getOrPut(secondArg<Double>()) { mutableSetOf() }.toSet()
        }
        coEvery { mangaMergeRepository.addChapterRejection(mergeId, any(), any(), any()) } answers {
            rejectedByChapter.getOrPut(secondArg<Double>()) { mutableSetOf() } += thirdArg<Long>()
        }

        val getMergedReferencesById = mockk<GetMergedReferencesById>()
        coEvery { getMergedReferencesById.await(mergeId) } returns listOf(sourceA, sourceB).map {
            MergedMangaReference(
                id = it,
                mergeId = mergeId,
                mangaId = it,
                getChapterUpdates = true,
                isInfoManga = false,
            )
        }

        val getChaptersByMangaId = mockk<GetChaptersByMangaId>()
        coEvery { getChaptersByMangaId.await(any()) } answers {
            val mangaId = firstArg<Long>()
            listOf(chapter(mangaId, chapterOne), chapter(mangaId, chapterTwo))
        }

        val verifyMergedChapterPages = mockk<VerifyMergedChapterPages>()
        coEvery { verifyMergedChapterPages.await(any(), any()) } returns true

        val autoMergeLibraryForLatestUpdates = mockk<AutoMergeLibraryForLatestUpdates>(relaxed = true)
        val findAnotherChapterSource = FindAnotherChapterSource(
            mangaMergeRepository = mangaMergeRepository,
            getManga = mockk<GetManga>(relaxed = true),
            getMergedReferencesById = getMergedReferencesById,
            getChaptersByMangaId = getChaptersByMangaId,
            rankMergedSources = RankMergedSources(),
            selectNextChapterSourceCandidate = SelectNextChapterSourceCandidate(),
            sourceManager = mockk<SourceManager>(relaxed = true),
            downloadManager = mockk(relaxed = true),
            autoMergeLibraryForLatestUpdates = autoMergeLibraryForLatestUpdates,
            verifyMergedChapterPages = verifyMergedChapterPages,
            foldMergedChapterParts = mockk(relaxed = true),
            openSourceChapters = openSourceChapters,
            createMerge = createMerge,
        )

        val progress = mutableListOf<Pair<Int, Int>>()
        val result = findAnotherChapterSource.awaitBatch(
            mergeId,
            listOf(
                FindAnotherChapterSource.BatchItem(chapterOne, currentMangaId = sourceA),
                FindAnotherChapterSource.BatchItem(chapterTwo, currentMangaId = sourceA),
            ),
        ) { done, total -> progress += done to total }

        result shouldBe FindAnotherChapterSource.BatchResult(switched = 2, failed = emptyList())
        progress shouldBe listOf(1 to 2, 2 to 2)
        coVerify(exactly = 0) { autoMergeLibraryForLatestUpdates.openOtherSources(any(), any()) }
    }

    @Test
    fun `batch runs the wide search at most once and never drops a chapter that found nothing`() = runTest {
        val chapterOne = 1.0
        val chapterTwo = 2.0
        val chapterThree = 3.0
        val rejectedByChapter = mutableMapOf<Double, MutableSet<Long>>()
        val mangaMergeRepository = mockk<MangaMergeRepository>(relaxed = true)
        coEvery { mangaMergeRepository.getChapterRejections(mergeId, any()) } answers {
            rejectedByChapter.getOrPut(secondArg<Double>()) { mutableSetOf() }.toSet()
        }
        coEvery { mangaMergeRepository.addChapterRejection(mergeId, any(), any(), any()) } answers {
            rejectedByChapter.getOrPut(secondArg<Double>()) { mutableSetOf() } += thirdArg<Long>()
        }

        val getMergedReferencesById = mockk<GetMergedReferencesById>()
        coEvery { getMergedReferencesById.await(mergeId) } answers {
            listOf(sourceA, sourceB).map {
                MergedMangaReference(
                    id = it,
                    mergeId = mergeId,
                    mangaId = it,
                    getChapterUpdates = true,
                    isInfoManga = false,
                )
            }
        }

        val allChapters = listOf(chapterOne, chapterTwo, chapterThree)
        val chaptersBySource = mapOf(
            sourceA to allChapters.map { chapter(sourceA, it) },
            sourceB to allChapters.map { chapter(sourceB, it) },
        )
        val getChaptersByMangaId = mockk<GetChaptersByMangaId>()
        coEvery { getChaptersByMangaId.await(any()) } answers { chaptersBySource.getValue(firstArg<Long>()) }

        val verifyMergedChapterPages = mockk<VerifyMergedChapterPages>()
        coEvery { verifyMergedChapterPages.await(sourceB, match { it.chapterNumber == chapterOne }) } returns true
        coEvery { verifyMergedChapterPages.await(sourceB, match { it.chapterNumber == chapterTwo }) } returns false
        coEvery { verifyMergedChapterPages.await(sourceB, match { it.chapterNumber == chapterThree }) } returns false
        coEvery { verifyMergedChapterPages.await(sourceC, match { it.chapterNumber == chapterTwo }) } returns true
        coEvery { verifyMergedChapterPages.await(sourceC, match { it.chapterNumber == chapterThree }) } returns false

        val autoMergeLibraryForLatestUpdates = mockk<AutoMergeLibraryForLatestUpdates>()
        val notLinkedYet = Manga.create().copy(id = sourceC)
        coEvery { autoMergeLibraryForLatestUpdates.openOtherSources(any(), false) } returns emptyList()
        coEvery { autoMergeLibraryForLatestUpdates.openOtherSources(any(), true) } returns listOf(
            SourceChapterList(
                manga = notLinkedYet,
                chapters = allChapters.drop(1).map { chapter(sourceC, it).copy(id = -1) },
                rawChapters = emptyList(),
                fetchDuration = Duration.ZERO,
            ),
        )
        coEvery { openSourceChapters.save(any()) } answers {
            firstArg<List<Chapter>>().map { it.copy(id = 99) }
        }
        val getManga = mockk<GetManga>(relaxed = true)
        coEvery { getManga.await(sourceC) } returns notLinkedYet

        val findAnotherChapterSource = FindAnotherChapterSource(
            mangaMergeRepository = mangaMergeRepository,
            getManga = getManga,
            getMergedReferencesById = getMergedReferencesById,
            getChaptersByMangaId = getChaptersByMangaId,
            rankMergedSources = RankMergedSources(),
            selectNextChapterSourceCandidate = SelectNextChapterSourceCandidate(),
            sourceManager = mockk<SourceManager>(relaxed = true),
            downloadManager = mockk(relaxed = true),
            autoMergeLibraryForLatestUpdates = autoMergeLibraryForLatestUpdates,
            verifyMergedChapterPages = verifyMergedChapterPages,
            foldMergedChapterParts = mockk(relaxed = true),
            openSourceChapters = openSourceChapters,
            createMerge = createMerge,
        )

        val progress = mutableListOf<Pair<Int, Int>>()
        val result = findAnotherChapterSource.awaitBatch(
            mergeId,
            listOf(
                FindAnotherChapterSource.BatchItem(chapterOne, currentMangaId = sourceA),
                FindAnotherChapterSource.BatchItem(chapterTwo, currentMangaId = sourceA),
                FindAnotherChapterSource.BatchItem(chapterThree, currentMangaId = sourceA),
            ),
        ) { done, total -> progress += done to total }

        result shouldBe FindAnotherChapterSource.BatchResult(switched = 2, failed = listOf(chapterThree))
        progress shouldBe listOf(1 to 3, 2 to 3, 3 to 3)
        coVerify(exactly = 1) { autoMergeLibraryForLatestUpdates.openOtherSources(any(), true) }
        // Linked for the one chapter it was needed for, and not checked for more
        coVerify(exactly = 1) { openSourceChapters.save(match { it.single().chapterNumber == chapterTwo }) }
        coVerify(exactly = 1) { createMerge.await(any(), notLinkedYet, getChapterUpdates = false) }
    }

    @Test
    fun `batch processes a base chapter before its own split part and counts the folded part as covered`() = runTest {
        val base = 89.0
        val part = 89.1
        fun splitChapter(mangaId: Long, number: Double) = Chapter.create().copy(
            id = mangaId * 1000 + (number * 10).toLong(),
            mangaId = mangaId,
            url = "$mangaId/$number",
            chapterNumber = number,
        )
        val rejectedByChapter = mutableMapOf<Double, MutableSet<Long>>()
        val mangaMergeRepository = mockk<MangaMergeRepository>(relaxed = true)
        coEvery { mangaMergeRepository.getChapterRejections(mergeId, any()) } answers {
            rejectedByChapter.getOrPut(secondArg<Double>()) { mutableSetOf() }.toSet()
        }
        coEvery { mangaMergeRepository.addChapterRejection(mergeId, any(), any(), any()) } answers {
            rejectedByChapter.getOrPut(secondArg<Double>()) { mutableSetOf() } += thirdArg<Long>()
        }

        val getMergedReferencesById = mockk<GetMergedReferencesById>()
        coEvery { getMergedReferencesById.await(mergeId) } returns listOf(sourceA, sourceB).map {
            MergedMangaReference(
                id = it,
                mergeId = mergeId,
                mangaId = it,
                getChapterUpdates = true,
                isInfoManga = false,
            )
        }

        val getChaptersByMangaId = mockk<GetChaptersByMangaId>()
        coEvery { getChaptersByMangaId.await(sourceA) } returns listOf(splitChapter(sourceA, base))
        coEvery { getChaptersByMangaId.await(sourceB) } returns listOf(
            splitChapter(sourceB, base),
            splitChapter(sourceB, part),
        )

        val verifyMergedChapterPages = mockk<VerifyMergedChapterPages>()
        coEvery { verifyMergedChapterPages.await(any(), any()) } returns true

        val foldMergedChapterParts = mockk<FoldMergedChapterParts>()
        coEvery { foldMergedChapterParts.await(mergeId, base, sourceB) } returns setOf(part)

        val autoMergeLibraryForLatestUpdates = mockk<AutoMergeLibraryForLatestUpdates>(relaxed = true)
        val findAnotherChapterSource = FindAnotherChapterSource(
            mangaMergeRepository = mangaMergeRepository,
            getManga = mockk<GetManga>(relaxed = true),
            getMergedReferencesById = getMergedReferencesById,
            getChaptersByMangaId = getChaptersByMangaId,
            rankMergedSources = RankMergedSources(),
            selectNextChapterSourceCandidate = SelectNextChapterSourceCandidate(),
            sourceManager = mockk<SourceManager>(relaxed = true),
            downloadManager = mockk(relaxed = true),
            autoMergeLibraryForLatestUpdates = autoMergeLibraryForLatestUpdates,
            verifyMergedChapterPages = verifyMergedChapterPages,
            foldMergedChapterParts = foldMergedChapterParts,
            openSourceChapters = openSourceChapters,
            createMerge = createMerge,
        )

        val progress = mutableListOf<Pair<Int, Int>>()
        val result = findAnotherChapterSource.awaitBatch(
            mergeId,
            // The part is listed before its base, but the base must still be tried first.
            listOf(
                FindAnotherChapterSource.BatchItem(part, currentMangaId = sourceA),
                FindAnotherChapterSource.BatchItem(base, currentMangaId = sourceA),
            ),
        ) { done, total -> progress += done to total }

        result shouldBe FindAnotherChapterSource.BatchResult(switched = 1, failed = emptyList())
        progress shouldBe listOf(1 to 2, 2 to 2)
        coVerify(exactly = 0) { autoMergeLibraryForLatestUpdates.openOtherSources(any(), any()) }
    }
}
