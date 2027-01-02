package mihon.feature.collected.components

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.browse.components.InLibraryBadge
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.presentation.library.components.CommonMangaItemDefaults
import eu.kanade.presentation.library.components.MangaComfortableGridItem
import eu.kanade.presentation.library.components.MangaCompactGridItem
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.util.formatChapterNumber
import tachiyomi.domain.collect.model.CollectedManga
import tachiyomi.domain.collect.service.CollectedMangaFilter.Sort
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.Badge
import tachiyomi.presentation.core.components.BadgeGroup
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.FastScrollLazyVerticalGrid
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.plus
import kotlin.time.Instant
import tachiyomi.domain.manga.model.MangaCover as MangaCoverModel

/** In a grid each cover has the number that [sort] goes by, and in a list there's room for everything. */
@Composable
fun CollectedMangaList(
    manga: List<CollectedManga>,
    sort: Sort,
    displayMode: LibraryDisplayMode,
    columns: GridCells,
    contentPadding: PaddingValues,
    onClick: (CollectedManga) -> Unit,
    onLongClick: (CollectedManga) -> Unit,
) {
    if (displayMode == LibraryDisplayMode.List) {
        FastScrollLazyColumn(contentPadding = contentPadding + PaddingValues(vertical = 8.dp)) {
            items(items = manga) { item ->
                CollectedMangaListItem(
                    manga = item,
                    onClick = { onClick(item) },
                    onLongClick = { onLongClick(item) },
                )
            }
        }
        return
    }

    FastScrollLazyVerticalGrid(
        columns = columns,
        contentPadding = contentPadding + PaddingValues(8.dp),
        topContentPadding = contentPadding.calculateTopPadding(),
        verticalArrangement = Arrangement.spacedBy(CommonMangaItemDefaults.GridVerticalSpacer),
        horizontalArrangement = Arrangement.spacedBy(CommonMangaItemDefaults.GridHorizontalSpacer),
    ) {
        items(items = manga) { item ->
            val coverAlpha = if (item.isInLibrary) CommonMangaItemDefaults.BrowseFavoriteCoverAlpha else 1f
            val coverBadgeStart: @Composable RowScope.() -> Unit = { InLibraryBadge(enabled = item.isInLibrary) }
            val coverBadgeEnd: @Composable RowScope.() -> Unit = { SortBadge(item, sort) }
            if (displayMode == LibraryDisplayMode.ComfortableGrid) {
                MangaComfortableGridItem(
                    title = item.title,
                    coverData = item.cover,
                    coverAlpha = coverAlpha,
                    coverBadgeStart = coverBadgeStart,
                    coverBadgeEnd = coverBadgeEnd,
                    onClick = { onClick(item) },
                    onLongClick = { onLongClick(item) },
                )
            } else {
                MangaCompactGridItem(
                    title = item.title,
                    coverData = item.cover,
                    coverAlpha = coverAlpha,
                    coverBadgeStart = coverBadgeStart,
                    coverBadgeEnd = coverBadgeEnd,
                    onClick = { onClick(item) },
                    onLongClick = { onLongClick(item) },
                )
            }
        }
    }
}

// Only its own address is needed to show a cover, as manga from here aren't known to the app before they're opened
private val CollectedManga.cover: MangaCoverModel
    get() = MangaCoverModel(
        mangaId = -1,
        sourceId = sourceId,
        isMangaFavorite = false,
        url = thumbnailUrl,
        lastModified = null,
    )

@Composable
private fun SortBadge(manga: CollectedManga, sort: Sort) {
    val text = when (sort) {
        Sort.TOTAL_CHAPTERS, Sort.ALPHABETICAL -> manga.totalChapters?.toString()
        Sort.NEWEST_UPDATE -> manga.newestChapterAt?.let { relativeDateText(it) }
        Sort.DAYS_BETWEEN -> manga.usualDaysBetween?.let {
            stringResource(MR.strings.collected_days_badge, formatChapterNumber(it))
        }
        Sort.POPULARITY -> manga.popularRank?.let { "#$it" }
    }
    if (text != null) Badge(text = text)
}

@Composable
private fun CollectedMangaListItem(
    manga: CollectedManga,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(
                horizontal = MaterialTheme.padding.medium,
                vertical = MaterialTheme.padding.small,
            ),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MangaCover.Book(
            modifier = Modifier
                .height(96.dp)
                .alpha(if (manga.isInLibrary) CommonMangaItemDefaults.BrowseFavoriteCoverAlpha else 1f),
            data = manga.cover,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = manga.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            DetailsText(
                listOfNotNull(
                    manga.type,
                    manga.author,
                    manga.artist?.takeIf { it != manga.author },
                    manga.popularRank?.let { "#$it" },
                ),
            )
            DetailsText(
                listOfNotNull(
                    manga.totalChapters?.let { stringResource(MR.strings.collected_total, it) },
                    manga.usualDaysBetween?.let {
                        stringResource(MR.strings.collected_every_days, formatChapterNumber(it))
                    },
                    manga.missingChapters?.let { stringResource(MR.strings.collected_missing, it) },
                ),
            )
            DetailsText(
                listOfNotNull(
                    newestChapterText(manga.newestChapter, manga.newestChapterAt)
                        ?.let { stringResource(MR.strings.collected_newest, it) },
                    manga.firstChapterAt?.let { stringResource(MR.strings.collected_first, relativeDateText(it)) },
                    manga.scanlators,
                ),
            )
        }
        BadgeGroup {
            InLibraryBadge(enabled = manga.isInLibrary)
        }
    }
}

@Composable
private fun newestChapterText(number: Double?, releasedAt: Instant?): String? {
    return listOfNotNull(number?.let(::formatChapterNumber), releasedAt?.let { relativeDateText(it) })
        .joinToString(", ")
        .ifEmpty { null }
}

@Composable
private fun DetailsText(details: List<String>) {
    if (details.isEmpty()) return
    Text(
        text = details.joinToString(" • "),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodySmall,
    )
}
