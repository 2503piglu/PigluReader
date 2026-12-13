package eu.kanade.tachiyomi.data.library

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.source.online.all.MergedSource
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.isRunning
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.core.metro.metroGraph
import mihon.domain.manga.interactor.AutoMergeLibraryForLatestUpdates
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import mihon.icons.materialsymbols.R as MaterialSymbolsR

/**
 * PigluReader customization: runs [AutoMergeLibraryForLatestUpdates] as a job of its own, so a search across a
 * whole library and every enabled source can finish with the app in the background, shows how far it got, and
 * reports what it linked once it's done.
 */
class AutoMergeWorker(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject private lateinit var autoMergeLibraryForLatestUpdates: AutoMergeLibraryForLatestUpdates

    @Inject private lateinit var mergedSource: MergedSource

    @Inject private lateinit var securityPreferences: SecurityPreferences

    private val progressNotificationBuilder by lazy {
        context.notificationBuilder(Notifications.CHANNEL_LIBRARY_PROGRESS) {
            setContentTitle(context.stringResource(MR.strings.action_auto_merge_library))
            setSmallIcon(MaterialSymbolsR.drawable.rounded_refresh)
            setOngoing(true)
            setOnlyAlertOnce(true)
            addAction(
                MaterialSymbolsR.drawable.rounded_close,
                context.stringResource(MR.strings.action_cancel),
                context.workManager.createCancelPendingIntent(this@AutoMergeWorker.id),
            )
        }
    }

    override suspend fun doWork(): Result {
        graph.inject(this)
        setForegroundSafely()

        return withContext(Dispatchers.IO) {
            try {
                val result = autoMergeLibraryForLatestUpdates.await { done, total, manga ->
                    showProgress(done, total, manga.title)
                }
                // Until the newly linked sources are checked, a merged entry shows no more chapters than before
                result.mergedManga.forEach { mergedSource.fetchChaptersAndSync(it, downloadChapters = false) }
                showResult(result)
                Result.success()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logcat(LogPriority.ERROR, e)
                Result.failure()
            } finally {
                context.cancelNotification(Notifications.ID_AUTO_MERGE_PROGRESS)
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_AUTO_MERGE_PROGRESS,
            progressNotificationBuilder.build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    private fun showProgress(done: Int, total: Int, title: String) {
        val progressText = context.stringResource(MR.strings.auto_merge_library_progress, done + 1, total)
        progressNotificationBuilder
            .setContentText(progressText)
            .setProgress(total, done, false)
        if (!securityPreferences.hideNotificationContent.get()) {
            progressNotificationBuilder.setStyle(NotificationCompat.BigTextStyle().bigText("$progressText\n$title"))
        }
        context.notify(Notifications.ID_AUTO_MERGE_PROGRESS, progressNotificationBuilder.build())
    }

    private fun showResult(result: AutoMergeLibraryForLatestUpdates.Result) {
        val message = if (result.sourcesAdded > 0) {
            context.stringResource(
                MR.strings.auto_merge_library_result,
                result.sourcesAdded,
                result.mergedManga.size,
            )
        } else {
            context.stringResource(MR.strings.auto_merge_library_no_matches)
        }
        context.notify(Notifications.ID_AUTO_MERGE_RESULT, Notifications.CHANNEL_LIBRARY_PROGRESS) {
            setContentTitle(context.stringResource(MR.strings.action_auto_merge_library))
            setContentText(message)
            setStyle(NotificationCompat.BigTextStyle().bigText(message))
            setSmallIcon(MaterialSymbolsR.drawable.rounded_refresh)
            setAutoCancel(true)
        }
    }

    companion object {
        private const val WORK_NAME = "AutoMergeLibrary"

        /** Returns false if it was already running. */
        suspend fun startNow(workManager: WorkManager): Boolean {
            if (workManager.isRunning(WORK_NAME)) return false

            val request = OneTimeWorkRequestBuilder<AutoMergeWorker>()
                .addTag(WORK_NAME)
                .build()
            workManager.enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
            return true
        }
    }
}
