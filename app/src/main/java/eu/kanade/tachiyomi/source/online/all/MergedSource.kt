package eu.kanade.tachiyomi.source.online.all

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import mihon.domain.chapter.interactor.FilterChaptersForDownload
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.MERGED_SOURCE_ID
import tachiyomi.domain.source.service.SourceManager

/**
 * PigluReader customization: a virtual source for a manga "merged" from several real sources
 * (see `merged.sq` / [GetMergedReferencesById]). The library updater refreshes every linked
 * source through [fetchChaptersAndSync] and the results are combined, so whichever source posts
 * a chapter first is the one that shows up, instead of being tied to a single source's schedule.
 */
@Inject
@SingleIn(AppScope::class)
class MergedSource(
    private val getManga: GetManga,
    private val getMergedReferencesById: GetMergedReferencesById,
    private val sourceManager: SourceManager,
    private val downloadManager: DownloadManager,
    private val filterChaptersForDownload: FilterChaptersForDownload,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
    private val getChaptersByMangaId: GetChaptersByMangaId,
) : HttpSource() {

    override val id: Long = ID
    override val baseUrl = ""
    override val lang = "all"
    override val supportsLatest = false
    override val name = "Merged"

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = SMangaUpdate(manga, chapters)

    override suspend fun getPageList(chapter: SChapter): List<Page> = throw UnsupportedOperationException()
    override suspend fun getImageUrl(page: Page): String = throw UnsupportedOperationException()
    override suspend fun getLatestUpdates(page: Int) = throw UnsupportedOperationException()
    override suspend fun getPopularManga(page: Int) = throw UnsupportedOperationException()
    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList) =
        throw UnsupportedOperationException()

    /**
     * Refreshes every real source linked to this merge and returns the combined new chapters.
     * Sources that fail are skipped rather than failing the whole merge.
     */
    @IgnorableReturnValue
    suspend fun fetchChaptersAndSync(merged: Manga, downloadChapters: Boolean = true): List<Chapter> {
        val references = getMergedReferencesById.await(merged.id).filter { it.getChapterUpdates }
        if (references.isEmpty()) return emptyList()

        val chaptersBefore = references.associate { it.mangaId to getChaptersByMangaId.await(it.mangaId) }
        val semaphore = Semaphore(3)
        val newChaptersByManga = supervisorScope {
            references
                .map { reference ->
                    async {
                        semaphore.withPermit {
                            try {
                                val childManga = getManga.await(reference.mangaId) ?: return@withPermit null
                                val source = sourceManager.getOrStub(childManga.source)
                                val newChapters = updateMangaFromRemote(
                                    source = source,
                                    manga = childManga,
                                    updateChapters = true,
                                ).getOrThrow().newChapters
                                childManga to newChapters
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                null
                            }
                        }
                    }
                }
                .awaitAll()
                .filterNotNull()
        }

        if (downloadChapters) {
            downloadNewChapters(merged, newChaptersByManga, chaptersBefore)
        }
        return newChaptersByManga.flatMap { (_, newChapters) -> newChapters }
    }

    /**
     * Downloads each chapter that's new to the whole merge once. A source's first fetch is its whole chapter list,
     * and a chapter number another linked source already had is one the merge already shows.
     */
    private suspend fun downloadNewChapters(
        merged: Manga,
        newChaptersByManga: List<Pair<Manga, List<Chapter>>>,
        chaptersBefore: Map<Long, List<Chapter>>,
    ) {
        val knownNumbers = chaptersBefore.values
            .flatten()
            .filter { it.isRecognizedNumber }
            .mapTo(mutableSetOf()) { it.chapterNumber }
        val queuedNumbers = mutableSetOf<Double>()
        newChaptersByManga
            .filter { (childManga, _) -> chaptersBefore[childManga.id].orEmpty().isNotEmpty() }
            .forEach { (childManga, newChapters) ->
                val unseen = newChapters.filter { chapter ->
                    !chapter.isRecognizedNumber ||
                        (chapter.chapterNumber !in knownNumbers && queuedNumbers.add(chapter.chapterNumber))
                }
                val toDownload = filterChaptersForDownload.await(merged, unseen)
                if (toDownload.isNotEmpty()) {
                    downloadManager.downloadChapters(childManga, toDownload)
                }
            }
    }

    companion object {
        const val ID = MERGED_SOURCE_ID
    }
}
