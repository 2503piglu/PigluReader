package mihon.domain.manga.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.interactor.RankMergedSources
import tachiyomi.domain.manga.interactor.SelectNextChapterSourceCandidate
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergedSourceRankStat
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.source.service.SourceManager
import kotlin.time.Clock

/**
 * PigluReader customization: "find another source", for a merged manga's chapter whose current copy turned out
 * broken. It tries the next-best ranked linked source with this chapter, proving its first pages actually load
 * before switching to it, then does the same across the other sources the user has enabled for the same title
 * once every linked source has been tried. Pressing it again moves past whatever it already rejected; nothing
 * already linked is ever dropped, even a source every copy of which keeps failing.
 */
@Inject
class FindAnotherChapterSource(
    private val mangaMergeRepository: MangaMergeRepository,
    private val getManga: GetManga,
    private val getMergedReferencesById: GetMergedReferencesById,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val rankMergedSources: RankMergedSources,
    private val selectNextChapterSourceCandidate: SelectNextChapterSourceCandidate,
    private val sourceManager: SourceManager,
    private val downloadManager: DownloadManager,
    private val autoMergeLibraryForLatestUpdates: AutoMergeLibraryForLatestUpdates,
) {

    sealed interface Result {
        data class Switched(val mangaId: Long, val chapter: Chapter) : Result
        data object NoneLeft : Result
    }

    /**
     * @param mergeId the merged library entry's id.
     * @param chapterNumber the chapter to find another source for.
     * @param currentMangaId the linked source its currently shown copy comes from, replaced by [downloadManager]
     * if it was downloaded.
     */
    suspend fun await(mergeId: Long, chapterNumber: Double, currentMangaId: Long): Result {
        val rejected = mangaMergeRepository.getChapterRejections(mergeId, chapterNumber).toMutableSet()
        val references = getMergedReferencesById.await(mergeId).map { it.mangaId }
        var chaptersByManga = references.associateWith { getChaptersByMangaId.await(it) }

        tryCandidate(mergeId, chapterNumber, currentMangaId, references, chaptersByManga, rejected)?.let { return it }

        // Every linked source has either been rejected or doesn't have this chapter: search the user's other
        // enabled sources for the same title, same as "Auto-merge this manga".
        val searched = autoMergeLibraryForLatestUpdates.await(mangaId = mergeId) { _, _, _ -> }
        if (searched.sourcesAdded == 0) return Result.NoneLeft

        val newReferences = getMergedReferencesById.await(mergeId).map { it.mangaId }
        val newlyLinked = newReferences - references.toSet()
        if (newlyLinked.isEmpty()) return Result.NoneLeft
        chaptersByManga = newlyLinked.associateWith { getChaptersByMangaId.await(it) }

        return tryCandidate(mergeId, chapterNumber, currentMangaId, newlyLinked, chaptersByManga, rejected)
            ?: Result.NoneLeft
    }

    /** Forgets every rejection for this chapter, so the next call starts over from the top of the ranking. */
    suspend fun startOver(mergeId: Long, chapterNumber: Double) {
        mangaMergeRepository.clearChapterRejections(mergeId, chapterNumber)
    }

    private suspend fun tryCandidate(
        mergeId: Long,
        chapterNumber: Double,
        currentMangaId: Long,
        candidateMangaIds: List<Long>,
        chaptersByManga: Map<Long, List<Chapter>>,
        rejected: MutableSet<Long>,
    ): Result? {
        val stats = mangaMergeRepository.getRankStats(mergeId).associateBy { it.mangaId }
        val ranked = rankMergedSources.await(
            candidateMangaIds.map { mangaId ->
                val known = chaptersByManga[mangaId].orEmpty()
                RankMergedSources.Candidate(
                    mangaId = mangaId,
                    stat = stats[mangaId] ?: MergedSourceRankStat(mangaId = mangaId),
                    latestChapterNumber = known.filter { it.isRecognizedNumber }.maxOfOrNull { it.chapterNumber },
                    latestChapterDate = known.mapNotNull { it.dateUpload }.maxOrNull(),
                )
            },
        ).map { it.mangaId }

        while (true) {
            val copies = candidateMangaIds.flatMap { mangaId ->
                chaptersByManga[mangaId].orEmpty()
                    .filter { it.chapterNumber == chapterNumber }
                    .map { chapter -> SelectNextChapterSourceCandidate.Copy(mangaId, chapter.id) }
            }
            val next = selectNextChapterSourceCandidate.await(copies, ranked, rejected, currentMangaId)
                ?: return null
            val chapter = chaptersByManga.getValue(next.mangaId).first { it.id == next.chapterId }
            val verified = verifyPagesLoad(next.mangaId, chapter)
            mangaMergeRepository.recordPageResult(mergeId, next.mangaId, verified)
            if (verified) {
                mangaMergeRepository.setChapterPick(mergeId, chapterNumber, next.mangaId)
                replaceBrokenDownload(currentMangaId, chapterNumber, next.mangaId, chapter)
                return Result.Switched(next.mangaId, chapter)
            }
            mangaMergeRepository.addChapterRejection(mergeId, chapterNumber, next.mangaId, Clock.System.now())
            rejected += next.mangaId
        }
    }

    /** Fetches the chapter's page list and tries to actually load its first page, to prove this copy works. */
    private suspend fun verifyPagesLoad(mangaId: Long, chapter: Chapter): Boolean {
        return try {
            val manga = getManga.await(mangaId) ?: return false
            val source = sourceManager.getOrStub(manga.source) as? HttpSource ?: return false
            withContext(Dispatchers.IO) {
                val pages = source.getPageList(chapter.toSChapter())
                val firstPage = pages.firstOrNull() ?: return@withContext false
                val imageUrl = source.getImageUrl(firstPage)
                source.client.newCall(GET(imageUrl, source.headers)).execute().use { it.isSuccessful }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    private suspend fun replaceBrokenDownload(
        oldMangaId: Long,
        chapterNumber: Double,
        newMangaId: Long,
        newChapter: Chapter,
    ) {
        val oldManga = getManga.await(oldMangaId) ?: return
        val oldSource = sourceManager.getOrStub(oldManga.source)
        val oldChapter = getChaptersByMangaId.await(oldMangaId).find { it.chapterNumber == chapterNumber } ?: return
        val isDownloaded = downloadManager.isChapterDownloaded(
            oldChapter.name,
            oldChapter.scanlator,
            oldChapter.url,
            oldManga.title,
            oldManga.source,
        )
        if (isDownloaded) {
            downloadManager.deleteChapters(listOf(oldChapter), oldManga, oldSource)
            val newManga = getManga.await(newMangaId) ?: return
            downloadManager.downloadChapters(newManga, listOf(newChapter))
        }
    }
}
