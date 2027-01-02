package eu.kanade.tachiyomi.data.library

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.icerock.moko.resources.StringResource
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.isRunning
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.core.metro.metroGraph
import mihon.domain.manga.interactor.AutoMergeLibraryForLatestUpdates
import mihon.domain.manga.interactor.BackToOneSource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.MERGED_SOURCE_ID
import tachiyomi.i18n.MR
import mihon.icons.materialsymbols.R as MaterialSymbolsR

/**
 * PigluReader customization: runs [AutoMergeLibraryForLatestUpdates] as a job of its own, so a search across a
 * whole library and every enabled source can finish with the app in the background, shows how far it got, and
 * reports what it linked once it's done. Taking many manga back to one source, and merging them again, runs here too.
 */
class AutoMergeWorker(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject private lateinit var autoMergeLibraryForLatestUpdates: AutoMergeLibraryForLatestUpdates

    @Inject private lateinit var backToOneSource: BackToOneSource

    @Inject private lateinit var getManga: GetManga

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
                val backToOneSourceIds = inputData.getLongArray(KEY_BACK_TO_ONE_SOURCE_IDS)
                val mergeAgainIds = inputData.getLongArray(KEY_MERGE_AGAIN_IDS)
                when {
                    backToOneSourceIds != null -> goBackToOneSource(backToOneSourceIds)
                    mergeAgainIds != null -> mergeAgain(mergeAgainIds)
                    else -> autoMerge()
                }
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

    private suspend fun autoMerge() {
        val mangaId = inputData.getLong(KEY_MANGA_ID, NO_MANGA_ID).takeIf { it != NO_MANGA_ID }
        val result = autoMergeLibraryForLatestUpdates.await(mangaId) { done, total, manga ->
            showProgress(MR.strings.auto_merge_library_progress, done, total, manga.title)
        }
        val message = if (result.sourcesAdded > 0) {
            context.stringResource(
                MR.strings.auto_merge_library_result,
                result.sourcesAdded,
                result.mergedManga.size,
            )
        } else {
            context.stringResource(MR.strings.auto_merge_library_no_matches)
        }
        showResult(MR.strings.action_auto_merge_library, message)
    }

    /** Each manga is done in one go, so stopping halfway leaves the rest merged, and a next run carries on. */
    private suspend fun goBackToOneSource(mangaIds: LongArray) {
        progressNotificationBuilder.setContentTitle(context.stringResource(MR.strings.action_back_to_one_source))
        val changed = forEachManga(mangaIds) { entry ->
            if (entry.source != MERGED_SOURCE_ID) return@forEachManga false
            val first = backToOneSource.getOptions(entry.id).firstOrNull() ?: return@forEachManga false
            backToOneSource.await(entry, first.manga)
            true
        }
        val message = context.stringResource(MR.strings.one_source_library_result, changed)
        showResult(MR.strings.action_back_to_one_source, message)
    }

    private suspend fun mergeAgain(mangaIds: LongArray) {
        progressNotificationBuilder.setContentTitle(context.stringResource(MR.strings.action_merge_again))
        val changed = forEachManga(mangaIds) { backToOneSource.mergeAgain(it) != null }
        showResult(MR.strings.action_merge_again, context.stringResource(MR.strings.merge_again_result, changed))
    }

    /** Returns how many of [mangaIds] in the library [change] changed. */
    private suspend fun forEachManga(mangaIds: LongArray, change: suspend (Manga) -> Boolean): Int {
        return mangaIds.withIndex().count { (index, mangaId) ->
            currentCoroutineContext().ensureActive()
            val manga = getManga.await(mangaId)?.takeIf { it.favorite } ?: return@count false
            showProgress(MR.strings.one_source_library_progress, index, mangaIds.size, manga.title)
            try {
                change(manga)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logcat(LogPriority.ERROR, e) { "Couldn't change the sources of ${manga.title}" }
                false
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

    private fun showProgress(text: StringResource, done: Int, total: Int, title: String) {
        val progressText = context.stringResource(text, done + 1, total)
        progressNotificationBuilder
            .setContentText(progressText)
            .setProgress(total, done, false)
        if (!securityPreferences.hideNotificationContent.get()) {
            progressNotificationBuilder.setStyle(NotificationCompat.BigTextStyle().bigText("$progressText\n$title"))
        }
        context.notify(Notifications.ID_AUTO_MERGE_PROGRESS, progressNotificationBuilder.build())
    }

    private fun showResult(title: StringResource, message: String) {
        context.notify(Notifications.ID_AUTO_MERGE_RESULT, Notifications.CHANNEL_LIBRARY_PROGRESS) {
            setContentTitle(context.stringResource(title))
            setContentText(message)
            setStyle(NotificationCompat.BigTextStyle().bigText(message))
            setSmallIcon(MaterialSymbolsR.drawable.rounded_refresh)
            setAutoCancel(true)
        }
    }

    companion object {
        private const val WORK_NAME = "AutoMergeLibrary"
        private const val KEY_MANGA_ID = "manga_id"
        private const val NO_MANGA_ID = -1L
        private const val KEY_BACK_TO_ONE_SOURCE_IDS = "back_to_one_source_ids"
        private const val KEY_MERGE_AGAIN_IDS = "merge_again_ids"

        // A job's input can't be larger than 10 KB
        private const val MANGA_PER_JOB = 1000

        /** Returns false if it was already running. */
        suspend fun startNow(workManager: WorkManager): Boolean {
            if (workManager.isRunning(WORK_NAME)) return false

            enqueue(workManager, OneTimeWorkRequestBuilder<AutoMergeWorker>())
            return true
        }

        /** Searches for just the library entry [mangaId], after any search already running or queued. */
        fun startForManga(workManager: WorkManager, mangaId: Long) {
            val request = OneTimeWorkRequestBuilder<AutoMergeWorker>()
                .setInputData(workDataOf(KEY_MANGA_ID to mangaId))
            enqueue(workManager, request)
        }

        /** Takes each merged entry in [mangaIds] back to the source it was first added from. */
        fun startBackToOneSource(workManager: WorkManager, mangaIds: List<Long>) {
            enqueueForEach(workManager, KEY_BACK_TO_ONE_SOURCE_IDS, mangaIds)
        }

        /** Undoes [startBackToOneSource] for the manga now in the library in the merged entries' place. */
        fun startMergeAgain(workManager: WorkManager, mangaIds: List<Long>) {
            enqueueForEach(workManager, KEY_MERGE_AGAIN_IDS, mangaIds)
        }

        private fun enqueueForEach(workManager: WorkManager, key: String, mangaIds: List<Long>) {
            mangaIds.chunked(MANGA_PER_JOB).forEach { jobMangaIds ->
                val request = OneTimeWorkRequestBuilder<AutoMergeWorker>()
                    .setInputData(workDataOf(key to jobMangaIds.toLongArray()))
                enqueue(workManager, request)
            }
        }

        // One queue for every run, so two never share the progress notification or link the same manga at once
        private fun enqueue(workManager: WorkManager, request: OneTimeWorkRequest.Builder) {
            workManager.enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                request.addTag(WORK_NAME).build(),
            )
        }
    }
}
