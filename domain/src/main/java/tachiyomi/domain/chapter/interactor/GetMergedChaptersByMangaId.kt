package tachiyomi.domain.chapter.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.repository.MangaMergeRepository
import kotlin.time.Instant

/**
 * PigluReader customization: the chapter list for a "merged" manga, combined live from every
 * linked source's own chapters. When two sources post the same chapter number, only the one
 * uploaded first is kept, so a merge reads as one timeline instead of one row per source.
 */
@Inject
class GetMergedChaptersByMangaId(
    private val mangaMergeRepository: MangaMergeRepository,
    private val chapterRepository: ChapterRepository,
) {

    suspend fun subscribe(mergeId: Long): Flow<List<Chapter>> {
        val childMangaIds = mangaMergeRepository.getMangaIdsByMergeId(mergeId)
        if (childMangaIds.isEmpty()) return flowOf(emptyList())

        val childChapterFlows = childMangaIds.map { chapterRepository.getChapterByMangaIdAsFlow(it) }
        return combine(childChapterFlows) { chapterLists ->
            chapterLists.asList().flatten().dedupeByChapterNumber()
        }
    }

    private fun List<Chapter>.dedupeByChapterNumber(): List<Chapter> {
        return groupBy { it.chapterNumber }
            .map { (_, duplicates) -> duplicates.earliestOrFirst() }
            .sortedByDescending { it.chapterNumber }
    }

    private fun List<Chapter>.earliestOrFirst(): Chapter {
        return minByOrNull { it.dateUpload ?: Instant.DISTANT_FUTURE } ?: first()
    }
}
