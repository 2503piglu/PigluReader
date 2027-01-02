package mihon.domain.collect

import dev.zacsweers.metro.Inject
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.domain.manga.model.toDomainManga
import mihon.domain.source.service.BLOCKING_HTTP_CODES
import mihon.domain.source.service.SiteLimit
import mihon.domain.source.service.SiteLimits
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.collect.model.CollectedDetails
import tachiyomi.domain.collect.model.CollectedSource
import tachiyomi.domain.collect.repository.CollectedMangaRepository
import tachiyomi.domain.collect.service.ChapterListFacts
import tachiyomi.domain.collect.service.DescriptionFacts
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * PigluReader customization: goes through everything one source lists and saves what it gives for each manga. Each
 * page and each manga is saved as soon as it's read, so a run that's interrupted carries on where it was. It's
 * stopped by cancelling it.
 */
@Inject
class CollectSourceDetails(
    private val sourceManager: SourceManager,
    private val repository: CollectedMangaRepository,
    private val syncChaptersWithSource: SyncChaptersWithSource,
    preferenceStore: PreferenceStore,
) {

    private val siteLimits = SiteLimits(preferenceStore, maxAtOnce = MAX_AT_ONCE)

    /** Returns [CollectedSource.Status.DONE] or [CollectedSource.Status.NO_ANSWER]. */
    suspend fun await(collected: CollectedSource): CollectedSource.Status {
        val result = try {
            val source = sourceManager.get(collected.id) ?: throw NoAnswerException()
            Run(source, collected).await()
            CollectedSource.Status.DONE
        } catch (e: NoAnswerException) {
            CollectedSource.Status.NO_ANSWER
        }
        if (result == CollectedSource.Status.DONE) {
            repository.finish(collected.id)
        } else {
            repository.changeStatus(collected.id, from = setOf(CollectedSource.Status.RUNNING), to = result)
        }
        return result
    }

    private inner class Run(private val source: Source, private val collected: CollectedSource) {
        private val siteLimit = siteLimits.forSource(source.id)
        private var pausesInARow = 0

        suspend fun await() {
            val steps = CollectedSource.Step.entries
                .filter { it != CollectedSource.Step.LATEST || collected.isRefresh }
                .dropWhile { it != collected.step }
            steps.forEachIndexed { index, step ->
                if (index > 0) repository.saveStep(source.id, step, page = 1)
                val firstPage = if (index == 0) collected.page else 1
                when (step) {
                    CollectedSource.Step.POPULAR -> {
                        list(step, firstPage, MAX_REPEATED_POPULAR_PAGES) { source.getPopularManga(it) }
                        repository.clearOldPopularity(source.id, collected.startedAt)
                    }
                    CollectedSource.Step.CATALOGUE -> {
                        list(step, firstPage, MAX_REPEATED_CATALOGUE_PAGES) {
                            source.getSearchManga(it, "", source.getFilterList())
                        }
                    }
                    CollectedSource.Step.LATEST -> readLatest()
                    CollectedSource.Step.DETAILS -> readWaiting()
                }
            }
        }

        /** @param maxRepeatedPages how many pages in a row without a new manga mean that the list has ended. */
        private suspend fun list(
            step: CollectedSource.Step,
            firstPage: Int,
            maxRepeatedPages: Int,
            request: suspend (page: Int) -> MangasPage,
        ) {
            var page = firstPage
            var repeatedPages = 0
            while (true) {
                val result = askForPage { request(page) } ?: return
                val newlyListed = saveListed(result, isPopularList = step == CollectedSource.Step.POPULAR)
                repeatedPages = if (newlyListed > 0) 0 else repeatedPages + 1
                if (!result.hasNextPage || repeatedPages >= maxRepeatedPages) return
                page++
                repository.saveStep(source.id, step, page)
            }
        }

        private suspend fun saveListed(page: MangasPage, isPopularList: Boolean): Int {
            return repository.saveListed(
                sourceId = source.id,
                manga = page.mangas.map { it.toDomainManga(source.id) },
                isPopularList = isPopularList,
                runStartedAt = collected.startedAt,
                listedAt = Clock.System.now(),
            )
        }

        /** Returns null at the end of the list, or when the source doesn't have this list. */
        private suspend fun askForPage(request: suspend () -> MangasPage): MangasPage? {
            while (true) {
                val page = try {
                    withTimeoutOrNull(REQUEST_TIMEOUT) { request() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.WARN, e) { "Couldn't list ${source.name}" }
                    if (!e.isSiteProblem) return null
                    null
                }
                if (page == null) {
                    pauseOrGiveUp()
                    continue
                }
                pausesInARow = 0
                return page.takeIf { it.mangas.isNotEmpty() }
            }
        }

        /** The list starts with what was updated last, so after enough manga without news the rest have none either. */
        private suspend fun readLatest() {
            if (!source.supportsLatest) {
                repository.readUnfinishedAgain(source.id)
                return
            }
            var page = 1
            var unchangedInARow = 0
            while (page <= MAX_LATEST_PAGES) {
                val result = askForPage { source.getLatestUpdates(page) } ?: return
                val listed = result.mangas.map { it.toDomainManga(source.id) }.distinctBy { it.url }
                val _ = saveListed(result, isPopularList = false)
                // Read before this run was interrupted, so they tell nothing about the ones after them
                val alreadyRead = repository.getReadSince(source.id, listed.map { it.url }, collected.startedAt)
                val batch = read(listed.filterNot { it.url in alreadyRead })
                if (batch.hadOutage) continue

                for (manga in listed) {
                    if (manga.url in alreadyRead) continue
                    unchangedInARow = if (manga.url in batch.unchangedUrls) unchangedInARow + 1 else 0
                    if (unchangedInARow >= UNCHANGED_BEFORE_STOPPING) return
                }
                if (!result.hasNextPage) return
                page++
            }
        }

        private suspend fun readWaiting() {
            while (true) {
                val waiting = repository.getWaiting(source.id, BATCH_SIZE)
                if (waiting.isEmpty()) return
                val _ = read(waiting)
            }
        }

        private suspend fun read(manga: List<Manga>): Batch {
            val failuresInARow = AtomicInteger(0)
            val readings = coroutineScope {
                manga
                    .map { item ->
                        async {
                            siteLimit.withSlot(Reading::siteAnswer) {
                                if (failuresInARow.get() >= FAILURES_BEFORE_PAUSING) return@withSlot Reading.Skipped
                                val reading = read(item)
                                if (reading.siteAnswer == SiteLimit.Answer.ANSWERED) {
                                    failuresInARow.set(0)
                                } else {
                                    val _ = failuresInARow.incrementAndGet()
                                }
                                reading
                            }
                        }
                    }
                    .awaitAll()
            }
            if (readings.any { it is Reading.Saved }) pausesInARow = 0

            val hadOutage = failuresInARow.get() >= FAILURES_BEFORE_PAUSING
            manga.zip(readings).forEach { (item, reading) ->
                // While the whole site is down, not opening says nothing about a manga
                if (reading is Reading.NotOpened || (reading is Reading.NoAnswer && !hadOutage)) {
                    repository.saveFailure(source.id, item.url, MAX_TRIES)
                }
            }
            if (hadOutage) pauseOrGiveUp()

            val unchangedUrls = manga.zip(readings)
                .filter { (_, reading) -> reading is Reading.Saved && !reading.isChanged }
                .mapTo(mutableSetOf()) { (item, _) -> item.url }
            return Batch(unchangedUrls, hadOutage)
        }

        private suspend fun read(manga: Manga): Reading {
            return try {
                val update = withTimeoutOrNull(REQUEST_TIMEOUT) {
                    source.getMangaUpdate(
                        manga = manga.toSManga(),
                        chapters = emptyList(),
                        fetchDetails = true,
                        fetchChapters = true,
                    )
                } ?: return Reading.NoAnswer(isBlocked = false)

                val detailed = manga.withDetails(update.manga)
                val details = CollectedDetails(
                    manga = detailed,
                    otherTitles = DescriptionFacts.otherTitles(detailed.description),
                    type = DescriptionFacts.type(detailed.genre.orEmpty(), detailed.description),
                    link = linkOf(detailed),
                    chapters = ChapterListFacts.of(syncChaptersWithSource.recognize(update.chapters, detailed, source)),
                )
                Reading.Saved(isChanged = repository.saveDetails(details, readAt = Clock.System.now()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Couldn't read ${manga.title} on ${source.name}" }
                if (e.isSiteProblem) {
                    Reading.NoAnswer(isBlocked = e is HttpException && e.code in BLOCKING_HTTP_CODES)
                } else {
                    Reading.NotOpened
                }
            }
        }

        private fun Manga.withDetails(details: SManga): Manga {
            // Extensions don't have to set the title again
            val newTitle = try {
                details.title
            } catch (_: UninitializedPropertyAccessException) {
                ""
            }
            return copy(
                title = newTitle.ifBlank { title },
                author = details.author?.ifBlank { null },
                artist = details.artist?.ifBlank { null },
                description = details.description?.ifBlank { null },
                genre = details.getGenres(),
                status = details.status.toLong(),
                thumbnailUrl = details.thumbnail_url?.ifBlank { null } ?: thumbnailUrl,
                memo = details.memo.ifEmpty { memo },
            )
        }

        private fun linkOf(manga: Manga): String? {
            return try {
                (source as? HttpSource)?.getMangaUrl(manga.toSManga())
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "${source.name} has no link for ${manga.title}" }
                null
            }
        }

        private suspend fun pauseOrGiveUp() {
            val pause = PAUSES.getOrNull(pausesInARow) ?: throw NoAnswerException()
            pausesInARow++
            delay(pause)
        }
    }

    private class Batch(val unchangedUrls: Set<String>, val hadOutage: Boolean)

    private sealed interface Reading {
        val siteAnswer: SiteLimit.Answer

        data class Saved(val isChanged: Boolean) : Reading {
            override val siteAnswer = SiteLimit.Answer.ANSWERED
        }

        /** The site answered, but this manga is gone or can't be read. */
        data object NotOpened : Reading {
            override val siteAnswer = SiteLimit.Answer.ANSWERED
        }

        data class NoAnswer(val isBlocked: Boolean) : Reading {
            override val siteAnswer = if (isBlocked) SiteLimit.Answer.BLOCKED else SiteLimit.Answer.NO_ANSWER
        }

        data object Skipped : Reading {
            override val siteAnswer = SiteLimit.Answer.NO_ANSWER
        }
    }

    private class NoAnswerException : Exception()

    private val Exception.isSiteProblem: Boolean
        get() = this is IOException || (this is HttpException && (code in BLOCKING_HTTP_CODES || code >= 500))

    private companion object {
        // Half of what a library search may use, so reading and downloading from the same site still get through
        const val MAX_AT_ONCE = 3
        const val BATCH_SIZE = 30
        const val MAX_TRIES = 2
        const val FAILURES_BEFORE_PAUSING = 6

        // A page is listed again when a run was interrupted right after saving it
        const val MAX_REPEATED_POPULAR_PAGES = 3
        const val MAX_REPEATED_CATALOGUE_PAGES = 10

        // Some were updated and read while the last run was still going, with others after them that it missed
        const val UNCHANGED_BEFORE_STOPPING = 25
        const val MAX_LATEST_PAGES = 200
        val REQUEST_TIMEOUT = 45.seconds
        val PAUSES = listOf(30.seconds, 2.minutes, 5.minutes)
    }
}
