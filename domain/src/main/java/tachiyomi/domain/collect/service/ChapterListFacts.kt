package tachiyomi.domain.collect.service

import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.countTotalChapters
import kotlin.math.floor
import kotlin.time.Instant

/**
 * What a chapter list tells about a manga. Everything that can't be told from it is null or empty.
 *
 * @param newestChapter the number of the chapter released last, which isn't always the highest one.
 * @param usualDaysBetween the median number of days between the latest releases.
 * @param missingChapters the whole numbers missing between the lowest and the highest chapter.
 */
data class ChapterListFacts(
    val totalChapters: Int? = null,
    val newestChapter: Double? = null,
    val newestChapterAt: Instant? = null,
    val firstChapterAt: Instant? = null,
    val usualDaysBetween: Double? = null,
    val missingChapters: List<IntRange> = emptyList(),
    val scanlators: List<String> = emptyList(),
) {
    companion object {
        fun of(listedChapters: List<Chapter>): ChapterListFacts {
            if (listedChapters.isEmpty()) return ChapterListFacts()
            val chapters = listedChapters.filterNot { it.isPlaceholder }.ifEmpty { listedChapters }

            // Sources list the newest chapter first
            val newest = chapters.minWith(
                compareByDescending<Chapter> { it.dateUpload ?: Instant.DISTANT_PAST }.thenBy { it.sourceOrder },
            )
            return ChapterListFacts(
                totalChapters = chapters.map { it.chapterNumber }.countTotalChapters(),
                newestChapter = newest.chapterNumber.takeIf { newest.isRecognizedNumber },
                newestChapterAt = newest.dateUpload,
                firstChapterAt = chapters.mapNotNull { it.dateUpload }.minOrNull(),
                usualDaysBetween = usualDaysBetween(chapters),
                missingChapters = missingChapters(chapters),
                scanlators = chapters.mapNotNull { it.scanlator?.trim()?.ifEmpty { null } }.distinct(),
            )
        }

        /** Chapters put up on the same day, like a whole backlog at once, are one release. */
        private fun usualDaysBetween(chapters: List<Chapter>): Double? {
            val releaseDays = chapters
                .mapNotNull { it.dateUpload?.epochSeconds?.floorDiv(SECONDS_PER_DAY) }
                .distinct()
                .sorted()
                .takeLast(RELEASES_TO_COMPARE)
            if (releaseDays.size < MIN_RELEASES) return null

            val gaps = releaseDays.zipWithNext { earlier, later -> later - earlier }.sorted()
            val middle = gaps.size / 2
            return if (gaps.size % 2 == 1) gaps[middle].toDouble() else (gaps[middle - 1] + gaps[middle]) / 2.0
        }

        private fun missingChapters(chapters: List<Chapter>): List<IntRange> {
            return chapters
                .filter { it.isRecognizedNumber }
                .map { floor(it.chapterNumber).toInt() }
                .distinct()
                .sorted()
                .zipWithNext { lower, higher -> lower + 1..<higher }
                .filterNot { it.isEmpty() }
        }

        private const val SECONDS_PER_DAY = 86_400L

        // The latest ones, since a manga that was weekly for years may be monthly now
        private const val RELEASES_TO_COMPARE = 21
        private const val MIN_RELEASES = 3
    }
}
