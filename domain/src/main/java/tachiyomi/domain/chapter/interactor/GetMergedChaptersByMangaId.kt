package tachiyomi.domain.chapter.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.repository.MangaMergeRepository
import kotlin.time.Instant

/**
 * PigluReader customization: the chapter list for a "merged" manga, combined live from every
 * linked source's own chapters. When two sources post the same chapter number, only one copy is
 * kept, so a merge reads as one timeline instead of one row per source.
 */
@Inject
class GetMergedChaptersByMangaId(
    private val mangaMergeRepository: MangaMergeRepository,
    private val chapterRepository: ChapterRepository,
) {

    suspend fun subscribe(mergeId: Long): Flow<List<Chapter>> {
        return subscribeAllCopies(mergeId).map { dedupe(it) }
    }

    /** Every linked source's chapters, before [dedupe] picks one copy per chapter number. */
    suspend fun subscribeAllCopies(mergeId: Long): Flow<List<Chapter>> {
        val childMangaIds = mangaMergeRepository.getMangaIdsByMergeId(mergeId)
        if (childMangaIds.isEmpty()) return flowOf(emptyList())

        val childChapterFlows = childMangaIds.map { chapterRepository.getChapterByMangaIdAsFlow(it) }
        return combine(childChapterFlows) { chapterLists -> chapterLists.asList().flatten() }
    }

    /**
     * Keeps one copy per chapter number: a copy in [preferredIds] if there is one, so a chapter
     * already downloaded from one source isn't hidden behind another source's copy, then a copy
     * already read, so a chapter read on one source doesn't show as unread from another, then the
     * one uploaded first.
     */
    fun dedupe(chapters: List<Chapter>, preferredIds: Set<Long> = emptySet()): List<Chapter> {
        return chapters.groupBy { it.chapterNumber }
            .map { (_, copies) -> copies.pick(preferredIds) }
            .sortedByDescending { it.chapterNumber }
    }

    private fun List<Chapter>.pick(preferredIds: Set<Long>): Chapter {
        val preferred = filter { it.id in preferredIds }.ifEmpty { this }
        val readFirst = preferred.filter { it.read }.ifEmpty { preferred }
        return readFirst.minByOrNull { it.dateUpload ?: Instant.DISTANT_FUTURE } ?: first()
    }
}
