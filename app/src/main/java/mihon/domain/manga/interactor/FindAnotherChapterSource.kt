package mihon.domain.manga.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.download.DownloadManager
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.interactor.RankMergedSources
import tachiyomi.domain.manga.interactor.SelectNextChapterSourceCandidate
import tachiyomi.domain.manga.model.MergedSourceRankStat
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.source.service.SourceManager
import kotlin.time.Clock

/**
 * PigluReader customization: "find another source", for a merged manga's chapter whose current copy turned out
 * broken. It tries the next-best ranked linked source with this chapter, proving its first pages actually load
 * before switching to it, then does the same across the other sources the user has enabled for the same title
 * once every linked source has been tried. Pressing it again moves past whatever it already rejected; nothing
 * already linked is ever dropped, even a source every copy of which keeps failing. [awaitBatch] does the same for
 * several chapters at once, sharing the one wide search across all of them instead of repeating it per chapter.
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
    private val verifyMergedChapterPages: VerifyMergedChapterPages,
) {

    sealed interface Result {
        data class Switched(val mangaId: Long, val chapter: Chapter) : Result
        data object NoneLeft : Result
    }

    /** One chapter to find another source for, in a batch. */
    data class BatchItem(val chapterNumber: Double, val currentMangaId: Long)

    /**
     * @param switched how many of the batch's chapters moved to another source.
     * @param failed the rest, by chapter number.
     */
    data class BatchResult(val switched: Int, val failed: List<Double>)

    /**
     * @param mergeId the merged library entry's id.
     * @param chapterNumber the chapter to find another source for.
     * @param currentMangaId the linked source its currently shown copy comes from, replaced by [downloadManager]
     * if it was downloaded.
     */
    suspend fun await(mergeId: Long, chapterNumber: Double, currentMangaId: Long): Result {
        val references = getMergedReferencesById.await(mergeId).map { it.mangaId }
        val chaptersByManga = references.associateWith { getChaptersByMangaId.await(it) }
        return awaitOne(mergeId, chapterNumber, currentMangaId, references, chaptersByManga)
    }

    /**
     * Finds another source for every chapter in [items] at once. Every linked source is tried for each chapter
     * first; only once none of them works for a chapter does the wide search across the user's other enabled
     * sources run, and it runs at most once for the whole batch rather than once per chapter.
     *
     * @param onProgress called after each chapter is settled, with how many of [items] are done so far.
     */
    suspend fun awaitBatch(
        mergeId: Long,
        items: List<BatchItem>,
        onProgress: suspend (done: Int, total: Int) -> Unit,
    ): BatchResult {
        val references = getMergedReferencesById.await(mergeId).map { it.mangaId }
        val chaptersByManga = references.associateWith { getChaptersByMangaId.await(it) }

        var switched = 0
        var done = 0
        val needsWideSearch = mutableListOf<Pair<BatchItem, MutableSet<Long>>>()
        for (item in items) {
            val rejected = rejectCurrentAndGetRejections(mergeId, item.chapterNumber, item.currentMangaId)
            val result = tryCandidate(
                mergeId,
                item.chapterNumber,
                item.currentMangaId,
                references,
                chaptersByManga,
                rejected,
            )
            if (result != null) {
                switched++
                done++
                onProgress(done, items.size)
            } else {
                needsWideSearch += item to rejected
            }
        }

        if (needsWideSearch.isEmpty()) return BatchResult(switched, emptyList())

        // Every linked source has either been rejected or doesn't have these chapters: search the user's other
        // enabled sources for the same title, same as "Auto-merge this manga", once for the whole batch.
        val searched = autoMergeLibraryForLatestUpdates.await(mangaId = mergeId) { _, _, _ -> }
        val newlyLinked = if (searched.sourcesAdded == 0) {
            emptyList()
        } else {
            getMergedReferencesById.await(mergeId).map { it.mangaId } - references.toSet()
        }
        val newChaptersByManga = newlyLinked.associateWith { getChaptersByMangaId.await(it) }

        val failed = mutableListOf<Double>()
        for ((item, rejected) in needsWideSearch) {
            val result = if (newlyLinked.isEmpty()) {
                null
            } else {
                tryCandidate(
                    mergeId,
                    item.chapterNumber,
                    item.currentMangaId,
                    newlyLinked,
                    newChaptersByManga,
                    rejected,
                )
            }
            if (result != null) switched++ else failed += item.chapterNumber
            done++
            onProgress(done, items.size)
        }

        return BatchResult(switched, failed)
    }

    /** Forgets every rejection for this chapter, so the next call starts over from the top of the ranking. */
    suspend fun startOver(mergeId: Long, chapterNumber: Double) {
        mangaMergeRepository.clearChapterRejections(mergeId, chapterNumber)
    }

    private suspend fun awaitOne(
        mergeId: Long,
        chapterNumber: Double,
        currentMangaId: Long,
        references: List<Long>,
        chaptersByManga: Map<Long, List<Chapter>>,
    ): Result {
        val rejected = rejectCurrentAndGetRejections(mergeId, chapterNumber, currentMangaId)
        tryCandidate(mergeId, chapterNumber, currentMangaId, references, chaptersByManga, rejected)?.let { return it }

        // Every linked source has either been rejected or doesn't have this chapter: search the user's other
        // enabled sources for the same title, same as "Auto-merge this manga".
        val searched = autoMergeLibraryForLatestUpdates.await(mangaId = mergeId) { _, _, _ -> }
        if (searched.sourcesAdded == 0) return Result.NoneLeft

        val newReferences = getMergedReferencesById.await(mergeId).map { it.mangaId }
        val newlyLinked = newReferences - references.toSet()
        if (newlyLinked.isEmpty()) return Result.NoneLeft
        val newChaptersByManga = newlyLinked.associateWith { getChaptersByMangaId.await(it) }

        return tryCandidate(mergeId, chapterNumber, currentMangaId, newlyLinked, newChaptersByManga, rejected)
            ?: Result.NoneLeft
    }

    private suspend fun rejectCurrentAndGetRejections(
        mergeId: Long,
        chapterNumber: Double,
        currentMangaId: Long,
    ): MutableSet<Long> {
        val rejected = mangaMergeRepository.getChapterRejections(mergeId, chapterNumber).toMutableSet()
        if (rejected.add(currentMangaId)) {
            mangaMergeRepository.addChapterRejection(mergeId, chapterNumber, currentMangaId, Clock.System.now())
        }
        return rejected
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
            val verified = verifyMergedChapterPages.await(next.mangaId, chapter)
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
