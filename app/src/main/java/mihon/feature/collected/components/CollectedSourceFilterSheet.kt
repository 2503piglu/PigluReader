package mihon.feature.collected.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.TabbedDialog
import eu.kanade.presentation.components.TabbedDialogPaddings
import eu.kanade.tachiyomi.source.model.SManga
import mihon.feature.collected.CollectedSourceViewModel
import tachiyomi.core.common.preference.TriState
import tachiyomi.domain.collect.service.CollectedMangaFilter
import tachiyomi.domain.collect.service.CollectedMangaFilter.Sort
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.CheckboxItem
import tachiyomi.presentation.core.components.CollapsibleBox
import tachiyomi.presentation.core.components.SortItem
import tachiyomi.presentation.core.components.TextItem
import tachiyomi.presentation.core.components.TriStateItem
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun CollectedSourceFilterSheet(
    filter: CollectedMangaFilter,
    options: CollectedSourceViewModel.Options,
    onDismissRequest: () -> Unit,
    onChange: (CollectedMangaFilter) -> Unit,
) {
    TabbedDialog(
        onDismissRequest = onDismissRequest,
        tabTitles = listOf(
            stringResource(MR.strings.action_sort),
            stringResource(MR.strings.action_filter),
        ),
    ) { page ->
        Column(
            modifier = Modifier
                .padding(vertical = TabbedDialogPaddings.Vertical)
                .verticalScroll(rememberScrollState()),
        ) {
            when (page) {
                0 -> SortPage(filter, onChange)
                1 -> FilterPage(filter, options, onChange)
            }
        }
    }
}

@Composable
private fun SortPage(
    filter: CollectedMangaFilter,
    onChange: (CollectedMangaFilter) -> Unit,
) {
    listOf(
        MR.strings.action_sort_total to Sort.TOTAL_CHAPTERS,
        MR.strings.collected_sort_newest to Sort.NEWEST_UPDATE,
        MR.strings.collected_sort_days_between to Sort.DAYS_BETWEEN,
        MR.strings.collected_sort_popularity to Sort.POPULARITY,
        MR.strings.action_sort_alpha to Sort.ALPHABETICAL,
    ).forEach { (label, sort) ->
        SortItem(
            label = stringResource(label),
            sortDescending = filter.descending.takeIf { filter.sort == sort },
            onClick = { onChange(filter.sortedBy(sort)) },
        )
    }
}

@Composable
private fun FilterPage(
    filter: CollectedMangaFilter,
    options: CollectedSourceViewModel.Options,
    onChange: (CollectedMangaFilter) -> Unit,
) {
    // The text fields keep their own text, so they only empty when they're new
    var resets by remember { mutableIntStateOf(0) }

    TextButton(
        onClick = {
            resets++
            onChange(filter.withoutFilters())
        },
        modifier = Modifier.padding(horizontal = 12.dp),
    ) {
        Text(text = stringResource(MR.strings.action_reset))
    }
    TriStateItem(
        label = stringResource(MR.strings.collected_in_library),
        state = filter.inLibrary,
        onClick = { onChange(filter.copy(inLibrary = it)) },
    )
    key(resets) {
        ChapterCountItem(
            label = stringResource(MR.strings.collected_min_chapters),
            count = filter.minChapters,
            onChange = { onChange(filter.copy(minChapters = it)) },
        )
        ChapterCountItem(
            label = stringResource(MR.strings.collected_max_chapters),
            count = filter.maxChapters,
            onChange = { onChange(filter.copy(maxChapters = it)) },
        )
    }
    if (options.statuses.isNotEmpty()) {
        CollapsibleBox(heading = stringResource(MR.strings.status)) {
            Column {
                options.statuses.forEach { status ->
                    CheckboxItem(
                        label = statusText(status),
                        checked = status in filter.statuses,
                        onClick = { onChange(filter.copy(statuses = filter.statuses.toggled(status))) },
                    )
                }
            }
        }
    }
    if (options.types.isNotEmpty()) {
        CollapsibleBox(heading = stringResource(MR.strings.collected_type)) {
            Column {
                options.types.forEach { type ->
                    CheckboxItem(
                        label = type,
                        checked = type in filter.types,
                        onClick = { onChange(filter.copy(types = filter.types.toggled(type))) },
                    )
                }
            }
        }
    }
    if (options.genres.isNotEmpty()) {
        CollapsibleBox(heading = stringResource(MR.strings.collected_genres)) {
            Column {
                options.genres.forEach { genre ->
                    val state = filter.genres[genre] ?: TriState.DISABLED
                    TriStateItem(
                        label = genre,
                        state = state,
                        onClick = { newState ->
                            val genres = if (newState == TriState.DISABLED) {
                                filter.genres - genre
                            } else {
                                filter.genres + (genre to newState)
                            }
                            onChange(filter.copy(genres = genres))
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ChapterCountItem(
    label: String,
    count: Int?,
    onChange: (Int?) -> Unit,
) {
    TextItem(
        label = label,
        initialValue = count?.toString().orEmpty(),
        onChange = { onChange(it.trim().toIntOrNull()) },
    )
}

@Composable
private fun statusText(status: Long): String {
    return when (status.toInt()) {
        SManga.ONGOING -> stringResource(MR.strings.ongoing)
        SManga.COMPLETED -> stringResource(MR.strings.completed)
        SManga.LICENSED -> stringResource(MR.strings.licensed)
        SManga.PUBLISHING_FINISHED -> stringResource(MR.strings.publishing_finished)
        SManga.CANCELLED -> stringResource(MR.strings.cancelled)
        SManga.ON_HIATUS -> stringResource(MR.strings.on_hiatus)
        else -> stringResource(MR.strings.unknown)
    }
}

private fun <T> Set<T>.toggled(item: T): Set<T> = if (item in this) this - item else this + item
