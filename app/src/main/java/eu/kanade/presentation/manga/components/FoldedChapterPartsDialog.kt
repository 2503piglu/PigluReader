package eu.kanade.presentation.manga.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.relativeDateText
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * PigluReader customization: lists the split-part chapters folded into another chapter's row (see
 * [mihon.domain.manga.interactor.FoldMergedChapterParts]), opened from that row's "N parts" label. Tapping a
 * part opens it in the reader, the same as tapping an ordinary chapter row does.
 */
@Composable
fun FoldedChapterPartsDialog(
    parts: List<Chapter>,
    onDismissRequest: () -> Unit,
    onChapterClicked: (Chapter) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(MR.strings.chapter_folded_parts_title)) },
        text = {
            Column {
                parts.forEach { part ->
                    Text(
                        text = "${part.name} • ${relativeDateText(part.dateUpload)}",
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onChapterClicked(part) }
                            .padding(vertical = 12.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}
