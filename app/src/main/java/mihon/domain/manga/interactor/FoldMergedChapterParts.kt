package mihon.domain.manga.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.repository.MangaMergeRepository
import kotlin.math.floor

/**
 * PigluReader customization: when a merged manga's chapter [baseChapterNumber] is picked, switched or sent back
 * to Automatic, folds its split parts - chapter numbers between it and the next whole number that another
 * linked source posted separately - into its row, so a source that posts the chapter whole doesn't leave the
 * old parts behind as extra chapters. Always recomputes from scratch, so a part that arrives afterwards from
 * another source is never folded without a source change of its own.
 */
@Inject
class FoldMergedChapterParts(
    private val mangaMergeRepository: MangaMergeRepository,
    private val getMergedReferencesById: GetMergedReferencesById,
    private val getChaptersByMangaId: GetChaptersByMangaId,
) {

    /**
     * @param newMangaId the linked source [baseChapterNumber] was just picked for, or null for Automatic.
     * @return the part chapter numbers now folded into [baseChapterNumber], if any.
     */
    suspend fun await(mergeId: Long, baseChapterNumber: Double, newMangaId: Long?): Set<Double> {
        mangaMergeRepository.clearChapterFold(mergeId, baseChapterNumber)
        if (newMangaId == null) return emptySet()

        val mangaIds = getMergedReferencesById.await(mergeId).map { it.mangaId }
        val chaptersByManga = mangaIds.associateWith { getChaptersByMangaId.await(it) }

        val keptPartNumbers = chaptersByManga[newMangaId].orEmpty()
            .filter { it.isPartOf(baseChapterNumber) }
            .mapTo(mutableSetOf()) { it.chapterNumber }

        val partNumbers = chaptersByManga.values.flatten()
            .filter { it.isPartOf(baseChapterNumber) }
            .mapTo(mutableSetOf()) { it.chapterNumber }
        val toFold = partNumbers - keptPartNumbers

        if (toFold.isNotEmpty()) {
            mangaMergeRepository.foldChapterParts(mergeId, baseChapterNumber, toFold)
        }
        return toFold
    }

    private fun Chapter.isPartOf(baseChapterNumber: Double): Boolean {
        val nextWholeChapterNumber = floor(baseChapterNumber) + 1
        return chapterNumber > baseChapterNumber && chapterNumber < nextWholeChapterNumber
    }
}
