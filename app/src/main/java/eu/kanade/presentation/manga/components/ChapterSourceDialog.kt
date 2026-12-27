package eu.kanade.presentation.manga.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.tachiyomi.ui.manga.ChapterSourceOption
import mihon.domain.manga.interactor.BuildChapterSourceBatchOptions
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun ChapterSourceDialog(
    options: List<ChapterSourceOption>,
    pickedMangaId: Long?,
    onDismissRequest: () -> Unit,
    onChoose: (mangaId: Long) -> Unit,
    onUseAutomatic: () -> Unit,
    onFindAnotherSource: () -> Unit,
) {
    var selection by remember(pickedMangaId) { mutableStateOf(pickedMangaId) }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(MR.strings.choose_chapter_source_title)) },
        text = {
            Column {
                ChapterSourceRow(
                    label = stringResource(MR.strings.chapter_source_automatic),
                    subtitle = null,
                    selected = selection == null,
                    onClick = { selection = null },
                )
                options.forEach { option ->
                    ChapterSourceRow(
                        label = option.sourceName,
                        subtitle = listOfNotNull(
                            option.mangaTitle,
                            option.chapter.scanlator?.takeIf { it.isNotBlank() },
                            relativeDateText(option.chapter.dateUpload),
                        ).joinToString(" • "),
                        selected = selection == option.mangaId,
                        onClick = { selection = option.mangaId },
                    )
                }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onFindAnotherSource) {
                    Text(text = stringResource(MR.strings.action_find_another_source))
                }
                TextButton(onClick = onDismissRequest) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val picked = selection
                    if (picked == null) onUseAutomatic() else onChoose(picked)
                },
            ) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )
}

/** The "choose source" dialog for several selected chapters at once; see [ChapterSourceDialog] for one. */
@Composable
fun ChapterSourceBatchDialog(
    totalChapters: Int,
    sourceOptions: List<BuildChapterSourceBatchOptions.Option>,
    onDismissRequest: () -> Unit,
    onChoose: (mangaId: Long) -> Unit,
    onUseAutomatic: () -> Unit,
    onFindAnotherSource: () -> Unit,
) {
    var selection by remember { mutableStateOf<Long?>(null) }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(MR.strings.choose_chapter_source_batch_title, totalChapters)) },
        text = {
            Column {
                ChapterSourceRow(
                    label = stringResource(MR.strings.chapter_source_automatic),
                    subtitle = null,
                    selected = selection == null,
                    onClick = { selection = null },
                )
                sourceOptions.forEach { option ->
                    ChapterSourceRow(
                        label = option.sourceName,
                        subtitle = stringResource(
                            MR.strings.chapter_source_batch_count,
                            option.available,
                            option.total,
                        ),
                        selected = selection == option.mangaId,
                        onClick = { selection = option.mangaId },
                    )
                }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onFindAnotherSource) {
                    Text(text = stringResource(MR.strings.action_find_another_source))
                }
                TextButton(onClick = onDismissRequest) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val picked = selection
                    if (picked == null) onUseAutomatic() else onChoose(picked)
                },
            ) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )
}

/** Shown while "find another source" works through a batch's chapters one by one. */
@Composable
fun FindAnotherSourceProgressDialog(done: Int, total: Int) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(text = stringResource(MR.strings.action_find_another_source)) },
        text = {
            Column {
                Text(text = stringResource(MR.strings.find_another_source_progress, done, total))
                LinearProgressIndicator(
                    progress = { if (total == 0) 0f else done / total.toFloat() },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
        confirmButton = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    )
}

@Composable
private fun ChapterSourceRow(
    label: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onClick)
            .minimumInteractiveComponentSize(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(text = label, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(text = subtitle, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
