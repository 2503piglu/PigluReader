package eu.kanade.presentation.manga.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import eu.kanade.tachiyomi.ui.manga.RankedSourceInfo
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.KeyboardArrowUp
import tachiyomi.domain.manga.interactor.RankMergedSources
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** PigluReader customization: the merged manga's linked sources, ranked, with a short reason and pin/move. */
@Composable
fun MergedSourceRankingDialog(
    sources: List<RankedSourceInfo>,
    onDismissRequest: () -> Unit,
    onTogglePinned: (mangaId: Long, pinned: Boolean) -> Unit,
    onMoveUp: (mangaId: Long) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(MR.strings.merged_source_ranking_title)) },
        text = {
            Column {
                sources.forEachIndexed { index, source ->
                    RankedSourceRow(
                        source = source,
                        canMoveUp = index > 0,
                        onTogglePinned = { onTogglePinned(source.mangaId, !source.pinned) },
                        onMoveUp = { onMoveUp(source.mangaId) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )
}

@Composable
private fun RankedSourceRow(
    source: RankedSourceInfo,
    canMoveUp: Boolean,
    onTogglePinned: () -> Unit,
    onMoveUp: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = source.sourceName, style = MaterialTheme.typography.bodyLarge)
            Text(text = reasonText(source.reason), style = MaterialTheme.typography.bodySmall)
        }
        if (canMoveUp) {
            IconButton(onClick = onMoveUp) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.KeyboardArrowUp,
                    contentDescription = stringResource(MR.strings.merged_source_ranking_move_up),
                )
            }
        }
        TextButton(onClick = onTogglePinned) {
            Text(
                text = stringResource(
                    if (source.pinned) MR.strings.merged_source_ranking_unpin else MR.strings.merged_source_ranking_pin,
                ),
            )
        }
    }
}

@Composable
private fun reasonText(reason: RankMergedSources.Reason): String = stringResource(
    when (reason) {
        RankMergedSources.Reason.PINNED -> MR.strings.merged_source_rank_reason_pinned
        RankMergedSources.Reason.MOVED -> MR.strings.merged_source_rank_reason_moved
        RankMergedSources.Reason.PAGES_FAILING -> MR.strings.merged_source_rank_reason_pages_failing
        RankMergedSources.Reason.PLACEHOLDER_ONLY -> MR.strings.merged_source_rank_reason_placeholder_only
        RankMergedSources.Reason.NOT_ENOUGH_HISTORY -> MR.strings.merged_source_rank_reason_not_enough_history
        RankMergedSources.Reason.FASTEST_WITH_NEW_CHAPTERS -> MR.strings.merged_source_rank_reason_fastest
        RankMergedSources.Reason.RELIABLE_PAGES -> MR.strings.merged_source_rank_reason_reliable_pages
        RankMergedSources.Reason.CHECKED_REGULARLY -> MR.strings.merged_source_rank_reason_checked_regularly
    },
)
