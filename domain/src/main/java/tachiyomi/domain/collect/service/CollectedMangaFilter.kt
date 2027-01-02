package tachiyomi.domain.collect.service

import tachiyomi.core.common.preference.TriState
import tachiyomi.domain.collect.model.CollectedManga

/**
 * PigluReader customization: how the collected page is sorted and filtered.
 *
 * @param genres the genres that have to be there, or can't be.
 */
data class CollectedMangaFilter(
    val sort: Sort = Sort.POPULARITY,
    val descending: Boolean = sort.startsDescending,
    val genres: Map<String, TriState> = emptyMap(),
    val statuses: Set<Long> = emptySet(),
    val types: Set<String> = emptySet(),
    val minChapters: Int? = null,
    val maxChapters: Int? = null,
    val inLibrary: TriState = TriState.DISABLED,
) {
    enum class Sort(val startsDescending: Boolean) {
        TOTAL_CHAPTERS(true),
        NEWEST_UPDATE(true),
        DAYS_BETWEEN(false),
        POPULARITY(false),
        ALPHABETICAL(false),
    }

    val isFiltering: Boolean
        get() = this != CollectedMangaFilter(sort, descending)

    fun sortedBy(newSort: Sort): CollectedMangaFilter {
        return copy(
            sort = newSort,
            descending = if (newSort == sort) !descending else newSort.startsDescending,
        )
    }

    fun withoutFilters(): CollectedMangaFilter = CollectedMangaFilter(sort, descending)

    /** @param found the urls a search found, or null when there's none. */
    fun apply(manga: List<CollectedManga>, found: Set<String>? = null): List<CollectedManga> {
        val included = genres.filterValues { it == TriState.ENABLED_IS }.keys
        val excluded = genres.filterValues { it == TriState.ENABLED_NOT }.keys
        val matching = manga.filter { item ->
            (found == null || item.url in found) &&
                item.genres.containsAll(included) &&
                item.genres.none { it in excluded } &&
                (statuses.isEmpty() || item.status in statuses) &&
                (types.isEmpty() || item.type in types) &&
                (minChapters == null || (item.totalChapters ?: -1) >= minChapters) &&
                (maxChapters == null || (item.totalChapters ?: Int.MAX_VALUE) <= maxChapters) &&
                when (inLibrary) {
                    TriState.DISABLED -> true
                    TriState.ENABLED_IS -> item.isInLibrary
                    TriState.ENABLED_NOT -> !item.isInLibrary
                }
        }
        return when (sort) {
            Sort.TOTAL_CHAPTERS -> matching.sortedByKnown { it.totalChapters }
            Sort.NEWEST_UPDATE -> matching.sortedByKnown { it.newestChapterAt }
            Sort.DAYS_BETWEEN -> matching.sortedByKnown { it.usualDaysBetween }
            Sort.POPULARITY -> matching.sortedByKnown { it.popularRank }
            Sort.ALPHABETICAL -> matching.sortedByKnown { it.title.lowercase() }
        }
    }

    /** Manga the source gave nothing to sort by are last in both directions, not left out. */
    private fun <T : Comparable<T>> List<CollectedManga>.sortedByKnown(
        value: (CollectedManga) -> T?,
    ): List<CollectedManga> {
        val (known, unknown) = partition { value(it) != null }
        val byValue = compareBy<CollectedManga> { value(it) }
        return known.sortedWith(if (descending) byValue.reversed() else byValue) + unknown
    }
}
