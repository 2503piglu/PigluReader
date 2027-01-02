package mihon.feature.collected

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.navigation3.runtime.result.ResultEffect
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.presentation.browse.components.DeleteDetailsDialog
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.components.SearchToolbar
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSearchEvent
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceMangaDialogs
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel
import kotlinx.coroutines.launch
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import mihon.feature.collected.components.CollectedMangaList
import mihon.feature.collected.components.CollectedSourceFilterSheet
import mihon.feature.collected.components.CollectedSourceProgress
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.FilterList
import tachiyomi.domain.collect.model.CollectedSource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.theme.active

@Composable
fun CollectedSourceScreen(
    sourceId: Long,
    sortByTotalChapters: Boolean,
) {
    val viewModel =
        assistedMetroViewModel<CollectedSourceViewModel, CollectedSourceViewModel.Factory> {
            create(sourceId = sourceId, sortByTotalChapters = sortByTotalChapters)
        }
    // For what a long press does and how the list looks, which are the same as where the source itself is browsed
    val browseViewModel =
        assistedMetroViewModel<BrowseSourceViewModel, BrowseSourceViewModel.Factory> {
            create(sourceId = sourceId, listingQuery = null)
        }

    val progress by viewModel.progress.collectAsState()
    val manga by viewModel.manga.collectAsState()
    val filter by viewModel.filter.collectAsState()
    val options by viewModel.options.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val browseState by browseViewModel.state.collectAsState()

    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var isFilterSheetOpen by rememberSaveable { mutableStateOf(false) }
    var isDeleteDialogOpen by rememberSaveable { mutableStateOf(false) }

    val sourceName = progress?.source?.name.orEmpty()
    val isRunning = progress?.source?.status == CollectedSource.Status.RUNNING

    Scaffold(
        topBar = { scrollBehavior ->
            Column {
                SearchToolbar(
                    titleContent = { AppBarTitle(sourceName) },
                    searchQuery = searchQuery,
                    onChangeSearchQuery = viewModel::search,
                    navigateUp = { if (searchQuery != null) viewModel.search(null) else navigator.pop() },
                    actions = {
                        AppBarActions(
                            actions = buildList {
                                add(
                                    AppBar.Action(
                                        title = stringResource(MR.strings.action_filter),
                                        icon = MaterialSymbols.Rounded.FilterList,
                                        iconTint = MaterialTheme.colorScheme.active.takeIf { filter.isFiltering },
                                        onClick = { isFilterSheetOpen = true },
                                    ),
                                )
                                if (!isRunning) {
                                    add(
                                        AppBar.OverflowAction(
                                            title = stringResource(MR.strings.action_refresh_details),
                                            onClick = viewModel::refresh,
                                        ),
                                    )
                                }
                                add(
                                    AppBar.OverflowAction(
                                        title = stringResource(MR.strings.action_delete_details),
                                        onClick = { isDeleteDialogOpen = true },
                                    ),
                                )
                            },
                        )
                    },
                    scrollBehavior = scrollBehavior,
                )
                progress?.let {
                    CollectedSourceProgress(
                        source = it.source,
                        counts = it.counts,
                        onPause = viewModel::pause,
                        onResume = viewModel::resume,
                        onStop = viewModel::stop,
                        onRefresh = viewModel::refresh,
                        onRetryFailed = viewModel::retryFailed,
                    )
                }
            }
        },
    ) { contentPadding ->
        val items = manga
        when {
            items == null -> LoadingScreen(Modifier.padding(contentPadding))
            items.isEmpty() -> EmptyScreen(
                stringRes = MR.strings.no_results_found,
                modifier = Modifier.padding(contentPadding),
            )
            // Another order starts at its top again
            else -> key(filter.sort, filter.descending) {
                CollectedMangaList(
                    manga = items,
                    sort = filter.sort,
                    displayMode = browseViewModel.displayMode,
                    columns = browseViewModel.getColumnsPreference(LocalConfiguration.current.orientation),
                    contentPadding = contentPadding,
                    onClick = { item ->
                        scope.launch {
                            viewModel.getManga(item)?.let { navigator.push(MangaRoute(it.id, true)) }
                        }
                    },
                    onLongClick = { item ->
                        scope.launch {
                            viewModel.getManga(item)?.let { browseViewModel.addOrAskAbout(it) }
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                    },
                )
            }
        }
    }

    if (isFilterSheetOpen) {
        CollectedSourceFilterSheet(
            filter = filter,
            options = options,
            onDismissRequest = { isFilterSheetOpen = false },
            onChange = viewModel::setFilter,
        )
    }
    if (isDeleteDialogOpen) {
        DeleteDetailsDialog(
            sourceName = sourceName,
            onDismissRequest = { isDeleteDialogOpen = false },
            onConfirm = {
                viewModel.delete()
                navigator.pop()
            },
        )
    }
    BrowseSourceMangaDialogs(
        viewModel = browseViewModel,
        dialog = browseState.dialog,
        onDismissRequest = { browseViewModel.setDialog(null) },
    )

    // Sent by a manga's page when one of its genres or names is pressed
    ResultEffect<BrowseSearchEvent> {
        if (it.genre) viewModel.filterByGenre(it.query) else viewModel.search(it.query)
    }
}
