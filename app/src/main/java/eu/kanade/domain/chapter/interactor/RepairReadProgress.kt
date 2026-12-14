package eu.kanade.domain.chapter.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.source.model.MERGED_SOURCE_ID

/**
 * PigluReader customization: rebuilds read states across the library from what's on disk and in the
 * reading history, for when merging sources mixed them up.
 *
 * Downloads are taken as the unread chapters, since reading deleted the ones before, so every chapter
 * numbered below the first downloaded one counts as read. An entry without downloads counts every
 * chapter numbered below its most recently read one as read. Chapters are matched by number, so every
 * source's copy of a chapter in a merged entry gets the same state.
 */
@Inject
class RepairReadProgress(
    private val getLibraryManga: GetLibraryManga,
    private val getManga: GetManga,
    private val mangaMergeRepository: MangaMergeRepository,
    private val chapterRepository: ChapterRepository,
    private val historyRepository: HistoryRepository,
    private val downloadCache: DownloadCache,
    private val downloadManager: DownloadManager,
) {

    suspend fun plan(): List<Change> {
        downloadCache.awaitScanned()
        return getLibraryManga.await()
            .mapNotNull { planFor(it.manga) }
            .filter { it.chaptersToMarkRead.isNotEmpty() || it.chaptersToMarkUnread.isNotEmpty() }
            .sortedBy { it.manga.title.lowercase() }
    }

    suspend fun apply(changes: List<Change>) {
        val updates = changes.flatMap { change ->
            val markRead = change.chaptersToMarkRead.map { ChapterUpdate(it.id) { read = true } }
            val markUnread = change.chaptersToMarkUnread.map { ChapterUpdate(it.id) { read = false } }
            markRead + markUnread
        }
        chapterRepository.updateAll(updates)
    }

    private suspend fun planFor(manga: Manga): Change? {
        val sourceManga = if (manga.source == MERGED_SOURCE_ID) {
            mangaMergeRepository.getMangaIdsByMergeId(manga.id).mapNotNull { getManga.await(it) }
        } else {
            listOf(manga)
        }
        val chaptersByMangaId = chapterRepository.getChaptersByMangaIds(sourceManga.map { it.id })
        val chapters = chaptersByMangaId.values.flatten().filter { it.isRecognizedNumber }
        if (chapters.isEmpty()) return null

        val downloadedNumbers = getDownloadedChapterIds(manga, sourceManga, chaptersByMangaId)
            .let { downloadedIds -> chapters.filter { it.id in downloadedIds } }
            .mapTo(HashSet()) { it.chapterNumber }

        if (downloadedNumbers.isNotEmpty()) {
            val firstDownloaded = downloadedNumbers.min()
            return Change(
                manga = manga,
                basis = Basis.DOWNLOADS,
                chaptersToMarkRead = chapters.filter { !it.read && it.chapterNumber < firstDownloaded },
                chaptersToMarkUnread = chapters.filter { it.read && it.chapterNumber in downloadedNumbers },
            )
        }

        val lastRead = getLastReadChapter(sourceManga, chapters) ?: return null
        return Change(
            manga = manga,
            basis = Basis.LAST_READ,
            chaptersToMarkRead = chapters.filter { !it.read && it.chapterNumber < lastRead.chapterNumber },
            chaptersToMarkUnread = emptyList(),
        )
    }

    /**
     * Download folders are named after the title a manga had when it was downloaded, which can differ from its
     * title now or between sources, so every title known for the entry is tried against each source.
     */
    private fun getDownloadedChapterIds(
        manga: Manga,
        sourceManga: List<Manga>,
        chaptersByMangaId: Map<Long, List<Chapter>>,
    ): Set<Long> {
        val knownTitles = (sourceManga.map { it.title } + manga.title).distinct()
        return sourceManga.flatMapTo(HashSet()) { candidate ->
            val candidateChapters = chaptersByMangaId[candidate.id].orEmpty()
            knownTitles.flatMap { title ->
                downloadManager.getDownloadedChapterIds(candidateChapters, candidate.copy(title = title))
            }
        }
    }

    /** The chapter read most recently going by history, or the highest-numbered read one without history. */
    private suspend fun getLastReadChapter(sourceManga: List<Manga>, chapters: List<Chapter>): Chapter? {
        val chaptersById = chapters.associateBy { it.id }
        val lastReadFromHistory = historyRepository.getHistoryByMangaIds(sourceManga.map { it.id })
            .values
            .flatten()
            .filter { it.chapterId in chaptersById }
            .mapNotNull { history -> history.readAt?.let { readAt -> history.chapterId to readAt } }
            .maxByOrNull { (_, readAt) -> readAt }
            ?.let { (chapterId, _) -> chaptersById.getValue(chapterId) }
        return lastReadFromHistory ?: chapters.filter { it.read }.maxByOrNull { it.chapterNumber }
    }

    data class Change(
        val manga: Manga,
        val basis: Basis,
        val chaptersToMarkRead: List<Chapter>,
        val chaptersToMarkUnread: List<Chapter>,
    )

    enum class Basis {
        DOWNLOADS,
        LAST_READ,
    }
}
