package mihon.domain.collect

import android.content.Context
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.collect.CollectDetailsWorker
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.util.system.workManager
import tachiyomi.domain.collect.model.CollectedSource
import tachiyomi.domain.collect.model.CollectedSource.Status
import tachiyomi.domain.collect.model.CollectedSource.Step
import tachiyomi.domain.collect.repository.CollectedMangaRepository
import kotlin.time.Clock

/**
 * PigluReader customization: starts and stops collecting a source's details. It only ever changes the source it's
 * asked about, and the job that does the work follows what's saved here.
 */
@Inject
class CollectedSourceControl(
    private val context: Context,
    private val repository: CollectedMangaRepository,
) {

    suspend fun start(source: Source) {
        val newRun = CollectedSource(
            id = source.id,
            name = source.name,
            status = Status.RUNNING,
            step = Step.POPULAR,
            page = 1,
            isRefresh = false,
            startedAt = Clock.System.now(),
            collectedAt = null,
        )
        // Collected before means that only what changed has to be read
        run(repository.getSource(source.id)?.asRefresh() ?: newRun)
    }

    suspend fun refresh(sourceId: Long) {
        repository.getSource(sourceId)?.let { run(it.asRefresh()) }
    }

    suspend fun pause(sourceId: Long) {
        val _ = repository.changeStatus(sourceId, from = setOf(Status.RUNNING), to = Status.PAUSED)
    }

    suspend fun resume(sourceId: Long) {
        val isResumed = repository.changeStatus(
            sourceId = sourceId,
            from = setOf(Status.PAUSED, Status.STOPPED, Status.NO_ANSWER),
            to = Status.RUNNING,
        )
        if (isResumed) CollectDetailsWorker.start(context.workManager)
    }

    suspend fun stop(sourceId: Long) {
        val _ = repository.changeStatus(
            sourceId = sourceId,
            from = setOf(Status.RUNNING, Status.PAUSED, Status.NO_ANSWER),
            to = Status.STOPPED,
        )
        CollectDetailsWorker.dismissResult(context)
    }

    suspend fun retryFailed(sourceId: Long) {
        repository.retryFailed(sourceId)
        repository.getSource(sourceId)?.let { run(it.copy(status = Status.RUNNING, step = Step.DETAILS, page = 1)) }
    }

    suspend fun delete(sourceId: Long) {
        repository.deleteSource(sourceId)
        CollectDetailsWorker.dismissResult(context)
    }

    private fun CollectedSource.asRefresh() = copy(
        status = Status.RUNNING,
        step = Step.POPULAR,
        page = 1,
        isRefresh = collectedAt != null,
        startedAt = Clock.System.now(),
    )

    private suspend fun run(source: CollectedSource) {
        repository.saveSource(source)
        CollectDetailsWorker.start(context.workManager)
    }
}
