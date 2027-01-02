package mihon.feature.collected.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import eu.kanade.presentation.components.relativeDateText
import tachiyomi.domain.collect.model.CollectedCounts
import tachiyomi.domain.collect.model.CollectedSource
import tachiyomi.domain.collect.model.CollectedSource.Status
import tachiyomi.domain.collect.model.CollectedSource.Step
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

/** How far collecting got, with what can be done about it. */
@Composable
fun CollectedSourceProgress(
    source: CollectedSource,
    counts: CollectedCounts,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onRefresh: () -> Unit,
    onRetryFailed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val done = counts.read + counts.failed
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        StatusRow(
            text = when (source.status) {
                Status.RUNNING -> when (source.step) {
                    Step.POPULAR, Step.CATALOGUE -> stringResource(MR.strings.collect_details_listing, counts.total)
                    Step.LATEST -> stringResource(MR.strings.collect_details_updates)
                    Step.DETAILS -> stringResource(MR.strings.collect_details_reading, done, counts.total)
                }
                Status.PAUSED -> stringResource(MR.strings.collect_details_paused, done, counts.total)
                Status.STOPPED -> stringResource(MR.strings.collect_details_stopped, done, counts.total)
                Status.NO_ANSWER -> stringResource(MR.strings.collect_details_no_answer, done, counts.total)
                Status.DONE -> stringResource(
                    MR.strings.collect_details_collected_on,
                    counts.total,
                    relativeDateText(source.collectedAt),
                )
            },
        ) {
            when (source.status) {
                Status.RUNNING -> {
                    ActionButton(stringResource(MR.strings.action_pause), onPause)
                    ActionButton(stringResource(MR.strings.action_stop), onStop)
                }
                Status.PAUSED, Status.STOPPED, Status.NO_ANSWER -> {
                    ActionButton(stringResource(MR.strings.action_resume), onResume)
                }
                Status.DONE -> ActionButton(stringResource(MR.strings.action_refresh_details), onRefresh)
            }
        }
        if (counts.failed > 0 && source.status != Status.RUNNING) {
            StatusRow(text = stringResource(MR.strings.collect_details_failed, counts.failed)) {
                ActionButton(stringResource(MR.strings.action_retry), onRetryFailed)
            }
        }
        when {
            source.status != Status.RUNNING -> HorizontalDivider()
            source.step == Step.DETAILS && counts.total > 0 -> LinearProgressIndicator(
                progress = { done.toFloat() / counts.total },
                modifier = Modifier.fillMaxWidth(),
            )
            else -> LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun StatusRow(
    text: String,
    actions: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier.padding(start = MaterialTheme.padding.medium, end = MaterialTheme.padding.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
        )
        actions()
    }
}

@Composable
private fun ActionButton(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Text(text = label)
    }
}
