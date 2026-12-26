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
        val picks = mangaMergeRepository.getChapterPicks(mergeId)
        return subscribeAllCopies(mergeId).map { dedupe(it, pickedMangaIds = picks) }
    }

    /** Every linked source's chapters, before [dedupe] picks one copy per chapter number. */
    suspend fun subscribeAllCopies(mergeId: Long): Flow<List<Chapter>> {
        val childMangaIds = mangaMergeRepository.getMangaIdsByMergeId(mergeId)
        if (childMangaIds.isEmpty()) return flowOf(emptyList())

        val childChapterFlows = childMangaIds.map { chapterRepository.getChapterByMangaIdAsFlow(it) }
        return combine(childChapterFlows) { chapterLists -> chapterLists.asList().flatten() }
    }

    /**
     * Keeps one copy per chapter number:
     * - The copy from [pickedMangaIds]' manga for that chapter number, if the user chose one and it's present.
     * - Else, a copy in [preferredIds] if there is one, so a chapter already downloaded from one source isn't
     *   hidden behind another source's copy, then a copy already read, so a chapter read on one source doesn't
     *   show as unread from another, then the one uploaded first — a copy whose name marks it a placeholder
     *   loses to any other copy, so a placeholder never hides real content, even if it's the downloaded or read
     *   one. It only wins when every copy of that chapter number is a placeholder.
     *
     * The result keeps a read mark from any copy of the chapter, placeholder included, so switching away from a
     * read placeholder never turns the chapter unread again.
     */
    fun dedupe(
        chapters: List<Chapter>,
        preferredIds: Set<Long> = emptySet(),
        pickedMangaIds: Map<Double, Long> = emptyMap(),
    ): List<Chapter> {
        return chapters.groupBy { it.chapterNumber }
            .map { (chapterNumber, copies) -> copies.pick(preferredIds, pickedMangaIds[chapterNumber]) }
            .sortedByDescending { it.chapterNumber }
    }

    /**
     * Every one of [allCopies] whose chapter number matches one of [chapters], so a mark (read, unread, ...)
     * applied only to the copies [chapters] shown can be applied to every linked copy of the same chapter
     * number instead - needed because [dedupe] keeps a read mark from any copy, so marking only the shown copy
     * unread would not stick while another copy is still marked read.
     */
    fun copiesMatching(allCopies: List<Chapter>, chapters: List<Chapter>): List<Chapter> {
        val chapterNumbers = chapters.map { it.chapterNumber }.toSet()
        return allCopies.filter { it.chapterNumber in chapterNumbers }
    }

    private fun List<Chapter>.pick(preferredIds: Set<Long>, pickedMangaId: Long?): Chapter {
        val winner = pickedMangaId?.let { id -> find { it.mangaId == id } } ?: run {
            val realCopies = filterNot { it.isPlaceholder }.ifEmpty { this }
            val preferred = realCopies.filter { it.id in preferredIds }.ifEmpty { realCopies }
            val readFirst = preferred.filter { it.read }.ifEmpty { preferred }
            readFirst.minByOrNull { it.dateUpload ?: Instant.DISTANT_FUTURE } ?: first()
        }
        val readAnywhere = any { it.read }
        return if (readAnywhere && !winner.read) winner.copy(read = true) else winner
    }
}
