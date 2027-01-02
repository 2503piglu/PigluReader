package tachiyomi.domain.history.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.source.model.MERGED_SOURCE_ID
import kotlin.math.max

@Inject
class GetNextChapters(
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val getManga: GetManga,
    private val historyRepository: HistoryRepository,
    private val mangaMergeRepository: MangaMergeRepository,
    private val getMergedChaptersByMangaId: GetMergedChaptersByMangaId,
) {

    suspend fun await(onlyUnread: Boolean = true): List<Chapter> {
        val history = historyRepository.getLastHistory() ?: return emptyList()
        return await(history.mangaId, history.chapterId, onlyUnread)
    }

    suspend fun await(mangaId: Long, onlyUnread: Boolean = true): List<Chapter> {
        return readingOrder(mangaId, onlyUnread, keptChapterId = null)
    }

    /** @param keptChapterId the copy of its chapter kept when a merged entry's linked sources have several. */
    private suspend fun readingOrder(mangaId: Long, onlyUnread: Boolean, keptChapterId: Long?): List<Chapter> {
        val manga = getManga.await(mangaId) ?: return emptyList()
        val entry = mergedEntryOf(manga) ?: manga
        val entryChapters = if (entry.source == MERGED_SOURCE_ID) {
            val allCopies = getMergedChaptersByMangaId.subscribeAllCopies(entry.id).first()
            val picks = mangaMergeRepository.getChapterPicks(entry.id)
            val keptChapter = keptChapterId?.let { id -> allCopies.find { it.id == id } }
            val pickedMangaIds = if (keptChapter != null) {
                picks + (keptChapter.chapterNumber to keptChapter.mangaId)
            } else {
                picks
            }
            val foldedPartNumbers = getMergedChaptersByMangaId.getFoldedPartNumbers(entry.id)
            getMergedChaptersByMangaId.dedupe(
                allCopies,
                firstMangaId = getMergedChaptersByMangaId.getFirstMangaId(entry.id),
                preferredIds = setOfNotNull(keptChapterId),
                pickedMangaIds = pickedMangaIds,
                foldedPartNumbers = foldedPartNumbers,
                alwaysShowNumbers = setOfNotNull(keptChapter?.chapterNumber),
            )
        } else {
            getChaptersByMangaId.await(entry.id, applyScanlatorFilter = true)
        }
        val chapters = entryChapters.sortedWith(getChapterSort(entry, sortDescending = false))

        return if (onlyUnread) {
            chapters.filterNot { it.read }
        } else {
            chapters
        }
    }

    suspend fun await(
        mangaId: Long,
        fromChapterId: Long,
        onlyUnread: Boolean = true,
    ): List<Chapter> {
        val chapters = readingOrder(mangaId, onlyUnread, keptChapterId = fromChapterId)
        val currChapterIndex = chapters.indexOfFirst { it.id == fromChapterId }
        val nextChapters = chapters.subList(max(0, currChapterIndex), chapters.size)

        if (onlyUnread) {
            return nextChapters
        }

        // The "next chapter" is either:
        // - The current chapter if it isn't completely read
        // - The chapters after the current chapter if the current one is completely read
        val fromChapter = chapters.getOrNull(currChapterIndex)
        return if (fromChapter != null && !fromChapter.read) {
            nextChapters
        } else {
            nextChapters.drop(1)
        }
    }

    /** The merged entry in the library that [manga] is linked into, as its chapters are read as part of it. */
    private suspend fun mergedEntryOf(manga: Manga): Manga? {
        if (manga.source == MERGED_SOURCE_ID) return manga
        val mergeId = mangaMergeRepository.getMergeIdByMangaId(manga.id) ?: return null
        return getManga.await(mergeId)?.takeIf { it.favorite }
    }
}
