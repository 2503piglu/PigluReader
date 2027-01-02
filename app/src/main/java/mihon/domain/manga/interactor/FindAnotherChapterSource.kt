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
import kotlin.math.floor
import kotlin.time.Clock

/**
 * PigluReader customization: "find another source", for a merged manga's chapter whose current copy turned out
 * broken. It tries the next-best ranked linked source with this chapter, proving its first pages actually load
 * before switching to it, then does the same across the other sources known to have the title, and last across every
 * source the user has enabled. A source found that way is linked for just the chapters it was needed for. Pressing it
 * again moves past whatever it already rejected; nothing already linked is ever dropped, even a source every copy of
 * which keeps failing. [awaitBatch] does the same for several chapters at once, opening and searching the other
 * sources once for all of them instead of repeating it per chapter.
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
    private val foldMergedChapterParts: FoldMergedChapterParts,
    private val openSourceChapters: OpenSourceChapters,
    private val createMerge: CreateMerge,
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
        val rejected = rejectCurrentAndGetRejections(mergeId, chapterNumber, currentMangaId)
        val result = tryCandidate(mergeId, chapterNumber, currentMangaId, chaptersByManga, rejected)
            ?: tryOtherSources(mergeId, chapterNumber, currentMangaId, OtherSources(mergeId), rejected)
            ?: return Result.NoneLeft
        foldMergedChapterParts.await(mergeId, chapterNumber, result.mangaId)
        return result
    }

    /**
     * Finds another source for every chapter in [items] at once. Every linked source is tried for each chapter
     * first; only once none of them works for a chapter are the user's other sources opened and searched, at most
     * once for the whole batch rather than once per chapter.
     *
     * A chapter processed before one of its own split parts (see [FoldMergedChapterParts]) is tried first, so
     * that when it switches and folds its parts, those parts are skipped here as covered instead of failing.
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
        val orderedItems = reorderPartsAfterTheirBase(items)

        var switched = 0
        var done = 0
        val failed = mutableListOf<Double>()
        val foldedAway = mutableSetOf<Double>()
        val otherSources = OtherSources(mergeId)

        for (item in orderedItems) {
            if (item.chapterNumber in foldedAway) {
                done++
                onProgress(done, items.size)
                continue
            }

            val rejected = rejectCurrentAndGetRejections(mergeId, item.chapterNumber, item.currentMangaId)
            val result = tryCandidate(mergeId, item.chapterNumber, item.currentMangaId, chaptersByManga, rejected)
                ?: tryOtherSources(mergeId, item.chapterNumber, item.currentMangaId, otherSources, rejected)

            if (result != null) {
                switched++
                foldedAway += foldMergedChapterParts.await(mergeId, item.chapterNumber, result.mangaId)
            } else {
                failed += item.chapterNumber
            }
            done++
            onProgress(done, items.size)
        }

        return BatchResult(switched, failed)
    }

    /**
     * [items] in an order where a chapter is processed before any of its own split parts that are also in
     * [items], so that a switch that folds those parts (see [FoldMergedChapterParts]) reaches them before they'd
     * otherwise be tried and possibly fail on their own.
     */
    private fun reorderPartsAfterTheirBase(items: List<BatchItem>): List<BatchItem> {
        val numbersInBatch = items.mapTo(mutableSetOf()) { it.chapterNumber }
        val (deferredParts, rest) = items.partition { item ->
            val base = floor(item.chapterNumber)
            item.chapterNumber != base && base in numbersInBatch
        }
        return rest + deferredParts
    }

    /** Forgets every rejection for this chapter, so the next call starts over from the top of the ranking. */
    suspend fun startOver(mergeId: Long, chapterNumber: Double) {
        mangaMergeRepository.clearChapterRejections(mergeId, chapterNumber)
    }

    /**
     * The chapter lists of sources that aren't used for this merge, opened when first needed: the ones known to have
     * the title, and after those every other source the user has enabled.
     */
    private inner class OtherSources(private val mergeId: Long) {
        private val openedBySearch = mutableMapOf<Boolean, Map<Long, List<Chapter>>>()

        suspend fun open(searchEverySource: Boolean): Map<Long, List<Chapter>> {
            return openedBySearch.getOrPut(searchEverySource) {
                val entry = getManga.await(mergeId) ?: return@getOrPut emptyMap()
                autoMergeLibraryForLatestUpdates.openOtherSources(entry, searchEverySource)
                    .associate { it.manga.id to it.chapters }
            }
        }
    }

    private suspend fun tryOtherSources(
        mergeId: Long,
        chapterNumber: Double,
        currentMangaId: Long,
        otherSources: OtherSources,
        rejected: MutableSet<Long>,
    ): Result.Switched? {
        return tryCandidate(mergeId, chapterNumber, currentMangaId, otherSources.open(false), rejected)
            ?: tryCandidate(mergeId, chapterNumber, currentMangaId, otherSources.open(true), rejected)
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
        chaptersByManga: Map<Long, List<Chapter>>,
        rejected: MutableSet<Long>,
    ): Result.Switched? {
        val stats = mangaMergeRepository.getRankStats(mergeId).associateBy { it.mangaId }
        val ranked = rankMergedSources.await(
            chaptersByManga.map { (mangaId, known) ->
                RankMergedSources.Candidate(
                    mangaId = mangaId,
                    stat = stats[mangaId] ?: MergedSourceRankStat(mangaId = mangaId),
                    latestChapterNumber = known.filter { it.isRecognizedNumber }.maxOfOrNull { it.chapterNumber },
                    latestChapterDate = known.mapNotNull { it.dateUpload }.maxOrNull(),
                )
            },
        ).map { it.mangaId }

        while (true) {
            val copies = chaptersByManga.flatMap { (mangaId, chapters) ->
                chapters
                    .filter { it.chapterNumber == chapterNumber }
                    .map { chapter -> SelectNextChapterSourceCandidate.Copy(mangaId, chapter.url) }
            }
            val next = selectNextChapterSourceCandidate.await(copies, ranked, rejected, currentMangaId)
                ?: return null
            val chapter = chaptersByManga.getValue(next.mangaId).first { it.url == next.chapterUrl }
            val verified = verifyMergedChapterPages.await(next.mangaId, chapter)
            mangaMergeRepository.recordPageResult(mergeId, next.mangaId, verified)
            if (verified) {
                val savedChapter = linkForChapter(mergeId, chapter, chaptersByManga.getValue(next.mangaId))
                mangaMergeRepository.setChapterPick(mergeId, chapterNumber, next.mangaId)
                replaceBrokenDownload(currentMangaId, chapterNumber, next.mangaId, savedChapter)
                return Result.Switched(next.mangaId, savedChapter)
            }
            mangaMergeRepository.addChapterRejection(mergeId, chapterNumber, next.mangaId, Clock.System.now())
            rejected += next.mangaId
        }
    }

    /**
     * Links [chapter]'s source for just that chapter if it isn't saved yet, along with any split parts it lists next
     * to it, and returns the saved chapter.
     */
    private suspend fun linkForChapter(mergeId: Long, chapter: Chapter, sourceChapters: List<Chapter>): Chapter {
        val isSaved = chapter.id > 0
        if (isSaved) return chapter

        val sameWholeNumber = sourceChapters.filter { floor(it.chapterNumber) == floor(chapter.chapterNumber) }
        val savedChapter = openSourceChapters.save(sameWholeNumber).first { it.url == chapter.url }
        val isLinked = getMergedReferencesById.await(mergeId).any { it.mangaId == chapter.mangaId }
        if (!isLinked) {
            val entry = getManga.await(mergeId)!!
            val source = getManga.await(chapter.mangaId)!!
            createMerge.await(entry, source, getChapterUpdates = false)
        }
        return savedChapter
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
