package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.model.MERGED_SOURCE_ID

@Inject
class GetMangaWithChapters(
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val getMergedChaptersByMangaId: GetMergedChaptersByMangaId,
) {

    /**
     * @param keepMergedCopies for a merged manga, returns every linked source's copy of each chapter
     * so the caller can choose between them with [GetMergedChaptersByMangaId.dedupe].
     */
    suspend fun subscribe(
        id: Long,
        applyScanlatorFilter: Boolean = false,
        keepMergedCopies: Boolean = false,
    ): Flow<Pair<Manga, List<Chapter>>> {
        return mangaRepository.getMangaByIdAsFlow(id).flatMapLatest { manga ->
            val chapters = when {
                manga.source != MERGED_SOURCE_ID ->
                    chapterRepository.getChapterByMangaIdAsFlow(id, applyScanlatorFilter)
                keepMergedCopies -> getMergedChaptersByMangaId.subscribeAllCopies(manga.id)
                else -> getMergedChaptersByMangaId.subscribe(manga.id)
            }
            chapters.map { manga to it }
        }
    }

    suspend fun awaitManga(id: Long): Manga {
        return mangaRepository.getMangaById(id)
    }
}
