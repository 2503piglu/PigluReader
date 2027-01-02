package tachiyomi.domain.collect.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.TriState
import tachiyomi.domain.collect.model.CollectedManga
import tachiyomi.domain.collect.service.CollectedMangaFilter.Sort

class CollectedMangaFilterTest {

    private fun manga(
        title: String,
        chapters: Int? = null,
        genres: List<String> = emptyList(),
        status: Long = 1,
        type: String? = null,
        rank: Int? = null,
        isInLibrary: Boolean = false,
    ) = CollectedManga(
        sourceId = 1,
        url = "/$title",
        title = title,
        author = null,
        artist = null,
        genres = genres,
        status = status,
        type = type,
        thumbnailUrl = null,
        popularRank = rank,
        totalChapters = chapters,
        newestChapter = null,
        newestChapterAt = null,
        firstChapterAt = null,
        usualDaysBetween = null,
        missingChapters = null,
        scanlators = null,
        isRead = chapters != null,
        isFailed = false,
        isInLibrary = isInLibrary,
    )

    private val a = manga("A", chapters = 50, genres = listOf("Action", "Comedy"), type = "Manhwa", rank = 3)
    private val b = manga("B", chapters = null, genres = listOf("Action"), rank = 1)
    private val c =
        manga("C", chapters = 200, genres = listOf("Drama"), status = 2, type = "Manga", isInLibrary = true)
    private val all = listOf(a, b, c)

    private fun CollectedMangaFilter.titles(found: Set<String>? = null) = apply(all, found).joinToString("") {
        it.title
    }

    @Test
    fun `manga without a number are last in both directions`() {
        val mostFirst = CollectedMangaFilter(Sort.TOTAL_CHAPTERS)
        mostFirst.titles() shouldBe "CAB"
        mostFirst.sortedBy(Sort.TOTAL_CHAPTERS).titles() shouldBe "ACB"
        CollectedMangaFilter(Sort.POPULARITY).titles() shouldBe "BAC"
        CollectedMangaFilter(Sort.ALPHABETICAL).titles() shouldBe "ABC"
    }

    @Test
    fun `filters work together with the sort and a search`() {
        val sort = CollectedMangaFilter(Sort.TOTAL_CHAPTERS)
        sort.copy(genres = mapOf("Action" to TriState.ENABLED_IS)).titles() shouldBe "AB"
        sort.copy(genres = mapOf("Action" to TriState.ENABLED_IS, "Comedy" to TriState.ENABLED_NOT))
            .titles() shouldBe "B"
        sort.copy(inLibrary = TriState.ENABLED_NOT).titles() shouldBe "AB"
        sort.copy(statuses = setOf(2)).titles() shouldBe "C"
        sort.copy(types = setOf("Manga", "Manhwa")).titles() shouldBe "CA"
        sort.copy(minChapters = 50).titles() shouldBe "CA"
        sort.copy(minChapters = 10, maxChapters = 100).titles() shouldBe "A"
        sort.copy(genres = mapOf("Action" to TriState.ENABLED_IS)).titles(found = setOf("/A", "/C")) shouldBe "A"
    }

    @Test
    fun `reset keeps the sort`() {
        val filter = CollectedMangaFilter(Sort.TOTAL_CHAPTERS, minChapters = 5)
        filter.isFiltering shouldBe true
        filter.withoutFilters() shouldBe CollectedMangaFilter(Sort.TOTAL_CHAPTERS)
        filter.withoutFilters().isFiltering shouldBe false
    }
}
