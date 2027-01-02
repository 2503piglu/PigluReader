package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject

/**
 * PigluReader customization: "find another source" picks the next-best ranked linked source that still has a
 * copy of the chapter and hasn't already been rejected for it, so pressing it again moves on instead of
 * offering a copy already found broken.
 */
@Inject
class SelectNextChapterSourceCandidate {

    data class Copy(val mangaId: Long, val chapterUrl: String)

    fun await(
        copies: List<Copy>,
        rankedMangaIds: List<Long>,
        rejectedMangaIds: Set<Long>,
        currentMangaId: Long,
    ): Copy? {
        val rank = rankedMangaIds.withIndex().associate { (index, mangaId) -> mangaId to index }
        return copies
            .filter { it.mangaId != currentMangaId && it.mangaId !in rejectedMangaIds }
            .minByOrNull { rank[it.mangaId] ?: Int.MAX_VALUE }
    }
}
