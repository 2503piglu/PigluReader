package mihon.domain.manga.interactor

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.repository.MangaMergeRepository
import java.io.IOException

class BackToOneSourceTest {

    private val mergeId = 100L
    private val first = 1L
    private val newest = 2L
    private val resting = 3L

    private val mangaMergeRepository = mockk<MangaMergeRepository>(relaxed = true)
    private val getManga = mockk<GetManga>()
    private val getChaptersByMangaId = mockk<GetChaptersByMangaId>()
    private val getMergedChaptersByMangaId = mockk<GetMergedChaptersByMangaId>()
    private val openSourceChapters = mockk<OpenSourceChapters>()

    private val backToOneSource = BackToOneSource(
        mangaMergeRepository = mangaMergeRepository,
        getManga = getManga,
        getChaptersByMangaId = getChaptersByMangaId,
        getMergedChaptersByMangaId = getMergedChaptersByMangaId,
        openSourceChapters = openSourceChapters,
        updateManga = mockk(relaxed = true),
        coverCache = mockk(relaxed = true),
    )

    private fun merge(firstMangaId: Long?, numbersByManga: Map<Long, IntRange>) {
        coEvery { mangaMergeRepository.getReferencesByMergeId(mergeId) } returns numbersByManga.keys.map {
            MergedMangaReference(
                id = it,
                mergeId = mergeId,
                mangaId = it,
                getChapterUpdates = it != resting,
                isInfoManga = it == firstMangaId,
            )
        }
        coEvery { getManga.await(any()) } answers { Manga.create().copy(id = firstArg()) }
        coEvery { getMergedChaptersByMangaId.getFoldedPartNumbers(mergeId) } returns emptySet()
        coEvery { getChaptersByMangaId.await(any()) } answers {
            val mangaId = firstArg<Long>()
            numbersByManga.getValue(mangaId).map {
                Chapter.create().copy(
                    id = mangaId * 1000 + it,
                    mangaId = mangaId,
                    url = "$mangaId/$it",
                    chapterNumber = it.toDouble(),
                )
            }
        }
    }

    @Test
    fun `lists the first source on top and how many chapters each one lacks`() = runTest {
        merge(firstMangaId = first, mapOf(resting to 7..7, newest to 1..12, first to 1..10))

        val options = backToOneSource.getOptions(mergeId)

        options.map { it.manga.id } shouldBe listOf(first, newest, resting)
        options.map { it.lostChapters } shouldBe listOf(2, 0, 11)
        options.map { it.newestChapter } shouldBe listOf(10.0, 12.0, 7.0)
        options.map { it.isComplete } shouldBe listOf(true, true, false)
    }

    @Test
    fun `takes the source with the most chapters as the first one when that isn't known`() = runTest {
        merge(firstMangaId = null, mapOf(first to 1..10, newest to 1..12))

        backToOneSource.getOptions(mergeId).first().run { manga.id to isFirst } shouldBe (newest to true)
    }

    @Test
    fun `changes nothing when a source whose chapters aren't known can't be opened`() = runTest {
        merge(firstMangaId = first, mapOf(first to 1..10, resting to 7..7))
        coEvery { openSourceChapters.await(any()) } throws IOException()

        val option = backToOneSource.getOptions(mergeId).last()

        backToOneSource.complete(mergeId, option) shouldBe null
        coVerify(exactly = 0) { mangaMergeRepository.split(any(), any()) }
    }
}
