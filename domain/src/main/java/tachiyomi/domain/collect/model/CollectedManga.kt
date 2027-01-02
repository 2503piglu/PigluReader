package tachiyomi.domain.collect.model

import tachiyomi.domain.collect.service.ChapterListFacts
import tachiyomi.domain.manga.model.Manga
import kotlin.time.Instant

/**
 * PigluReader customization: one manga of a [CollectedSource] as the collected page shows it. Everything the source
 * didn't give is null or empty.
 *
 * @param type manga, manhwa and so on.
 * @param popularRank its place in the source's popular list, from 1.
 * @param missingChapters the whole numbers missing between the lowest and the highest chapter, e.g. "12, 20-24".
 * @param isRead whether the details were read, and not just its place in a list.
 */
data class CollectedManga(
    val sourceId: Long,
    val url: String,
    val title: String,
    val author: String?,
    val artist: String?,
    val genres: List<String>,
    val status: Long,
    val type: String?,
    val thumbnailUrl: String?,
    val popularRank: Int?,
    val totalChapters: Int?,
    val newestChapter: Double?,
    val newestChapterAt: Instant?,
    val firstChapterAt: Instant?,
    val usualDaysBetween: Double?,
    val missingChapters: String?,
    val scanlators: String?,
    val isRead: Boolean,
    val isFailed: Boolean,
    val isInLibrary: Boolean,
)

/**
 * What a source gave for one manga.
 *
 * @param link the address of its page.
 */
data class CollectedDetails(
    val manga: Manga,
    val otherTitles: String?,
    val type: String?,
    val link: String?,
    val chapters: ChapterListFacts,
)
