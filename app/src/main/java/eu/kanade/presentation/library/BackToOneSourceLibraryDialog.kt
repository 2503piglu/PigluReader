package eu.kanade.presentation.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.ui.library.LibraryViewModel
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.i18n.stringResource

/** PigluReader customization: what going back to one source changes for each of [manga], before it starts. */
@Composable
fun BackToOneSourceLibraryDialog(
    manga: List<LibraryViewModel.OneSourceChange>?,
    onDismissRequest: () -> Unit,
    onConfirm: (mangaIds: List<Long>) -> Unit,
) {
    var skipsLosingManga by remember { mutableStateOf(false) }
    val losingCount = manga.orEmpty().count { it.lostChapters > 0 }
    val included = manga.orEmpty().filter { it.lostChapters == 0 || !skipsLosingManga }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(MR.strings.action_back_to_one_source)) },
        text = {
            if (manga == null) {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                return@AlertDialog
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = stringResource(MR.strings.one_source_library_summary, included.size))
                LazyColumn(modifier = Modifier.heightIn(max = 280.dp)) {
                    items(items = included, key = { it.mangaId }) { MangaRow(it) }
                }
                if (losingCount > 0) {
                    LabeledCheckbox(
                        label = stringResource(MR.strings.one_source_library_skip, losingCount),
                        checked = skipsLosingManga,
                        onCheckedChange = { skipsLosingManga = it },
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        confirmButton = {
            TextButton(
                enabled = included.isNotEmpty(),
                onClick = {
                    onDismissRequest()
                    onConfirm(included.map { it.mangaId })
                },
            ) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )
}

@Composable
private fun MangaRow(change: LibraryViewModel.OneSourceChange) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
    ) {
        Text(text = change.title, style = MaterialTheme.typography.bodyMedium)
        val loses = if (change.lostChapters > 0) {
            stringResource(MR.strings.one_source_library_loses, change.lostChapters)
        } else {
            stringResource(MR.strings.one_source_library_loses_none)
        }
        Text(text = "${change.sourceName} • $loses", style = MaterialTheme.typography.bodySmall)
    }
}
