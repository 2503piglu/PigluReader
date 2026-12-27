package mihon.domain.manga.interactor

import eu.kanade.tachiyomi.ui.manga.ChapterSourceOption
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class BuildChapterSourceBatchOptionsTest {

    private fun option(mangaId: Long, sourceName: String) = ChapterSourceOption(
        chapter = Chapter.create(),
        mangaId = mangaId,
        mangaTitle = "Title $mangaId",
        sourceName = sourceName,
    )

    @Test
    fun `counts how many of the selected chapters each linked source has`() {
        val allOptionsByChapter = mapOf(
            1.0 to listOf(option(mangaId = 1, sourceName = "A"), option(mangaId = 2, sourceName = "B")),
            2.0 to listOf(option(mangaId = 1, sourceName = "A")),
        )

        val options = BuildChapterSourceBatchOptions().await(allOptionsByChapter)

        options shouldBe listOf(
            BuildChapterSourceBatchOptions.Option(mangaId = 1, sourceName = "A", available = 2, total = 2),
            BuildChapterSourceBatchOptions.Option(mangaId = 2, sourceName = "B", available = 1, total = 2),
        )
    }

    @Test
    fun `counts a chapter with only one source too, so it's not left out of the batch dialog`() {
        val allOptionsByChapter = mapOf(
            1.0 to listOf(option(mangaId = 1, sourceName = "A")),
        )

        val options = BuildChapterSourceBatchOptions().await(allOptionsByChapter)

        options shouldBe listOf(
            BuildChapterSourceBatchOptions.Option(mangaId = 1, sourceName = "A", available = 1, total = 1),
        )
    }
}
