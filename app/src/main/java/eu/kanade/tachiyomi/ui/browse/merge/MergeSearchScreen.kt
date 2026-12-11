package eu.kanade.tachiyomi.ui.browse.merge

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.presentation.browse.GlobalSearchScreen
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute

/**
 * PigluReader customization: searches every installed source for [mangaId]'s title and links the
 * chosen result into its library entry (see [MergeSearchViewModel]).
 */
@Composable
fun MergeSearchScreen(mangaId: Long) {
    val navigator = LocalNavigator.current

    val viewModel =
        assistedMetroViewModel<MergeSearchViewModel, MergeSearchViewModel.Factory> { create(mangaId = mangaId) }
    val state by viewModel.state.collectAsState()
    val mergedMangaId by viewModel.mergedMangaId.collectAsState()

    LaunchedEffect(mergedMangaId) {
        mergedMangaId?.let { navigator.replace(MangaRoute(it)) }
    }

    GlobalSearchScreen(
        state = state,
        navigateUp = navigator::pop,
        onChangeSearchQuery = viewModel::updateSearchQuery,
        onSearch = { viewModel.search() },
        getManga = { viewModel.getManga(it) },
        onChangeSearchFilter = viewModel::setSourceFilter,
        onToggleResults = viewModel::toggleFilterResults,
        onClickSource = {},
        onClickItem = { viewModel.mergeWith(it) },
        onLongClickItem = { navigator.push(MangaRoute(it.id, true)) },
    )
}
