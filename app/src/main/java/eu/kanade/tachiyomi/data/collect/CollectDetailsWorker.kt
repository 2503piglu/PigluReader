package eu.kanade.tachiyomi.data.collect

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.core.metro.metroGraph
import mihon.domain.collect.CollectSourceDetails
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.collect.model.CollectedCounts
import tachiyomi.domain.collect.model.CollectedSource
import tachiyomi.domain.collect.repository.CollectedMangaRepository
import tachiyomi.i18n.MR
import kotlin.time.Duration.Companion.seconds
import mihon.icons.materialsymbols.R as MaterialSymbolsR

/**
 * PigluReader customization: works through the sources whose details the user asked to collect, one after another.
 * What to do is saved in the database, so a job that's started again after a closed app, a restart or a lost
 * connection carries on where the last one was.
 */
class CollectDetailsWorker(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject private lateinit var collectSourceDetails: CollectSourceDetails

    @Inject private lateinit var repository: CollectedMangaRepository

    override suspend fun doWork(): Result {
        graph.inject(this)
        // Another job already did what this one was queued for
        if (repository.getRunningSource() == null) return Result.success()
        setForegroundSafely()

        return withContext(Dispatchers.IO) {
            try {
                while (true) {
                    val source = repository.getRunningSource() ?: break
                    collect(source)
                    showResult(source.id)
                }
                Result.success()
            } finally {
                context.cancelNotification(Notifications.ID_COLLECT_DETAILS_PROGRESS)
            }
        }
    }

    private suspend fun collect(source: CollectedSource) = coroutineScope {
        dismissResult(context)
        val collecting = launch {
            try {
                val _ = collectSourceDetails.await(source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Couldn't collect the details of ${source.name}" }
                // Otherwise it would be tried again forever
                val _ = repository.changeStatus(
                    sourceId = source.id,
                    from = setOf(CollectedSource.Status.RUNNING),
                    to = CollectedSource.Status.NO_ANSWER,
                )
            }
        }
        val watching = launch {
            val _ = repository.getSourceAsFlow(source.id).first { it?.status != CollectedSource.Status.RUNNING }
            // Paused, stopped or deleted
            collecting.cancel()
        }
        val showing = launch {
            combine(
                repository.getSourceAsFlow(source.id).filterNotNull(),
                repository.getCountsAsFlow(source.id),
                ::Pair,
            )
                .conflate()
                .collect { (current, counts) ->
                    showProgress(current, counts)
                    delay(1.seconds)
                }
        }
        collecting.join()
        watching.cancel()
        showing.cancel()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_COLLECT_DETAILS_PROGRESS,
            progressNotificationBuilder().build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    private fun progressNotificationBuilder(): NotificationCompat.Builder {
        return context.notificationBuilder(Notifications.CHANNEL_LIBRARY_PROGRESS) {
            setContentTitle(context.stringResource(MR.strings.action_collect_details))
            setSmallIcon(MaterialSymbolsR.drawable.rounded_refresh)
            setOngoing(true)
            setOnlyAlertOnce(true)
        }
    }

    private fun showProgress(source: CollectedSource, counts: CollectedCounts) {
        if (source.status != CollectedSource.Status.RUNNING) return
        val done = counts.read + counts.failed
        val isReading = source.step == CollectedSource.Step.DETAILS
        val notification = progressNotificationBuilder()
            .setContentTitle(source.name)
            .setContentText(
                when (source.step) {
                    CollectedSource.Step.POPULAR, CollectedSource.Step.CATALOGUE ->
                        context.stringResource(MR.strings.collect_details_listing, counts.total)
                    CollectedSource.Step.LATEST -> context.stringResource(MR.strings.collect_details_updates)
                    CollectedSource.Step.DETAILS ->
                        context.stringResource(MR.strings.collect_details_reading, done, counts.total)
                },
            )
            .setProgress(counts.total, done, !isReading)
            .addAction(
                MaterialSymbolsR.drawable.rounded_filled_pause,
                context.stringResource(MR.strings.action_pause),
                NotificationReceiver.pauseCollectingPendingBroadcast(context, source.id),
            )
            .addStopAction(source.id)
            .build()
        context.notify(Notifications.ID_COLLECT_DETAILS_PROGRESS, notification)
    }

    private suspend fun showResult(sourceId: Long) {
        val source = repository.getSource(sourceId) ?: return
        val counts = repository.getCountsAsFlow(sourceId).first()
        val done = counts.read + counts.failed
        val message = when (source.status) {
            CollectedSource.Status.DONE -> context.stringResource(MR.strings.collect_details_done, counts.total)
            CollectedSource.Status.PAUSED ->
                context.stringResource(MR.strings.collect_details_paused, done, counts.total)
            CollectedSource.Status.NO_ANSWER ->
                context.stringResource(MR.strings.collect_details_no_answer, done, counts.total)
            CollectedSource.Status.STOPPED, CollectedSource.Status.RUNNING -> return
        }
        context.notify(Notifications.ID_COLLECT_DETAILS_RESULT, Notifications.CHANNEL_LIBRARY_PROGRESS) {
            setContentTitle(source.name)
            setContentText(message)
            setStyle(NotificationCompat.BigTextStyle().bigText(message))
            setSmallIcon(MaterialSymbolsR.drawable.rounded_refresh)
            setAutoCancel(true)
            if (source.status != CollectedSource.Status.DONE) {
                addAction(
                    MaterialSymbolsR.drawable.rounded_filled_play_arrow,
                    context.stringResource(MR.strings.action_resume),
                    NotificationReceiver.resumeCollectingPendingBroadcast(context, source.id),
                )
                addStopAction(source.id)
            }
        }
    }

    private fun NotificationCompat.Builder.addStopAction(sourceId: Long): NotificationCompat.Builder {
        return addAction(
            MaterialSymbolsR.drawable.rounded_close,
            context.stringResource(MR.strings.action_stop),
            NotificationReceiver.stopCollectingPendingBroadcast(context, sourceId),
        )
    }

    companion object {
        private const val WORK_NAME = "CollectDetails"

        /** One queue, so a source started while another is collected comes after it. */
        fun start(workManager: WorkManager) {
            val request = OneTimeWorkRequestBuilder<CollectDetailsWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .addTag(WORK_NAME)
                .build()
            workManager.enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        fun dismissResult(context: Context) {
            context.cancelNotification(Notifications.ID_COLLECT_DETAILS_RESULT)
        }
    }
}
