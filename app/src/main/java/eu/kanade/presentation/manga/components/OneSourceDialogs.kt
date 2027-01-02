package eu.kanade.presentation.manga.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.tachiyomi.ui.manga.OneSourceOption
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** PigluReader customization: a merged manga's linked sources, to choose the one it goes back to. */
@Composable
fun KeepOneSourceDialog(
    options: List<OneSourceOption>,
    onDismissRequest: () -> Unit,
    onChoose: (OneSourceOption) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(MR.strings.action_back_to_one_source)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(text = stringResource(MR.strings.one_source_choose))
                options.forEach { option ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onChoose(option) }
                            .padding(vertical = 12.dp),
                    ) {
                        Text(text = option.sourceName, style = MaterialTheme.typography.bodyLarge)
                        Text(text = descriptionOf(option), style = MaterialTheme.typography.bodySmall)
                    }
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

@Composable
private fun descriptionOf(option: OneSourceOption): String {
    val source = option.option
    if (!source.isComplete) return stringResource(MR.strings.one_source_incomplete)
    return listOfNotNull(
        stringResource(MR.strings.one_source_first).takeIf { source.isFirst },
        source.newestChapter?.let {
            stringResource(MR.strings.one_source_chapters, source.chapterCount, formatChapterNumber(it))
        },
    ).joinToString(" • ")
}

/** PigluReader customization: says what going back to [option] changes, before it's done. */
@Composable
fun ConfirmOneSourceDialog(
    option: OneSourceOption,
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
) {
    val lostChapters = option.option.lostChapters
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(MR.strings.one_source_confirm, option.sourceName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = if (lostChapters > 0) {
                        stringResource(MR.strings.one_source_loses, lostChapters)
                    } else {
                        stringResource(MR.strings.one_source_loses_none)
                    },
                )
                Text(text = stringResource(MR.strings.one_source_stays))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )
}
