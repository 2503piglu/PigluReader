package mihon.domain.manga.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaMergeRepository

/**
 * PigluReader customization: takes a merged library entry back to one of its sources. That source's manga takes the
 * entry's place in the library, with its read marks, history, categories, notes and tracking. The links and the other
 * sources' chapters and downloads stay, so [mergeAgain] brings the merged entry back as it was.
 */
@Inject
class BackToOneSource(
    private val mangaMergeRepository: MangaMergeRepository,
    private val getManga: GetManga,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val getMergedChaptersByMangaId: GetMergedChaptersByMangaId,
    private val openSourceChapters: OpenSourceChapters,
    private val updateManga: UpdateManga,
    private val coverCache: CoverCache,
) {

    /**
     * A linked source to go back to.
     *
     * @param isFirst whether the manga was added from this source, or if that isn't known, whether it has the most
     * chapters.
     * @param isComplete whether every chapter the source has is known. A source that isn't checked on every update
     * may only have a few of its chapters saved.
     * @param lostChapters how many of the merged manga's chapters this source doesn't have.
     */
    data class Option(
        val manga: Manga,
        val isFirst: Boolean,
        val isComplete: Boolean,
        val chapterCount: Int,
        val newestChapter: Double?,
        val lostChapters: Int,
    )

    /** [mergeId]'s linked sources, the first one on top and then the ones with the most chapters. */
    suspend fun getOptions(mergeId: Long): List<Option> {
        val references = mangaMergeRepository.getReferencesByMergeId(mergeId)
        val numbersByManga = references.associate { it.mangaId to getChaptersByMangaId.await(it.mangaId).numbers() }
        val firstMangaId = references.firstOrNull { it.isInfoManga }?.mangaId
            ?: numbersByManga.maxByOrNull { (_, numbers) -> numbers.size }?.key
        val shownNumbers = numbersByManga.values.flatten().toSet() -
            getMergedChaptersByMangaId.getFoldedPartNumbers(mergeId)
        return references
            .mapNotNull { reference ->
                val numbers = numbersByManga.getValue(reference.mangaId)
                Option(
                    manga = getManga.await(reference.mangaId) ?: return@mapNotNull null,
                    isFirst = reference.mangaId == firstMangaId,
                    isComplete = reference.mangaId == firstMangaId || reference.getChapterUpdates,
                    chapterCount = numbers.size,
                    newestChapter = numbers.maxOrNull(),
                    lostChapters = (shownNumbers - numbers).size,
                )
            }
            .sortedWith(compareByDescending<Option> { it.isFirst }.thenByDescending { it.chapterCount })
    }

    /** Saves [option]'s whole chapter list, and returns the option again. Returns null if the source can't be opened. */
    suspend fun complete(mergeId: Long, option: Option): Option? {
        if (option.isComplete) return option
        try {
            val _ = openSourceChapters.saveAll(openSourceChapters.await(option.manga))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Couldn't open ${option.manga.title} to go back to it" }
            return null
        }
        return getOptions(mergeId).find { it.manga.id == option.manga.id }?.copy(isComplete = true)
    }

    suspend fun await(entry: Manga, keptManga: Manga) {
        copyCustomCover(from = entry, to = keptManga)
        mangaMergeRepository.split(entry.id, keptManga.id)
    }

    /** Returns the merged entry [manga] is part of again, or null if it wasn't taken back to one source. */
    suspend fun mergeAgain(manga: Manga): Long? = mangaMergeRepository.undoSplit(manga.id)

    private suspend fun copyCustomCover(from: Manga, to: Manga) {
        if (!coverCache.hasCustomCover(from.id)) return
        coverCache.getCustomCoverFile(from.id).inputStream().use { coverCache.setCustomCoverToCache(to, it) }
        updateManga.awaitUpdateCoverLastModified(to.id)
    }

    private fun List<Chapter>.numbers(): Set<Double> {
        return filter { it.isRecognizedNumber && !it.isPlaceholder }.mapTo(mutableSetOf()) { it.chapterNumber }
    }
}
