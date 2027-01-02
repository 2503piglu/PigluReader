package mihon.domain.manga.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.manga.interactor.UpdateManga
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.manga.interactor.InsertMergedReference
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.model.MERGED_SOURCE_ID
import kotlin.time.Clock

/**
 * PigluReader customization: links [target] into [current]'s library entry, for the chapters
 * [current]'s own source doesn't have (see `MergedSource`).
 * The first call for a manga creates the virtual "merged" entry, carries over its categories and
 * moves favorite status onto it; a further call on an already-merged entry just adds another
 * linked source. A manga the user took back to one source gets its earlier merge back first.
 */
@Inject
class CreateMerge(
    private val mangaRepository: MangaRepository,
    private val mangaMergeRepository: MangaMergeRepository,
    private val insertMergedReference: InsertMergedReference,
    private val getCategories: GetCategories,
    private val setMangaCategories: SetMangaCategories,
    private val updateManga: UpdateManga,
) {
    /** @param getChapterUpdates whether [target] is checked on every update, or only used for the chapters it has now. */
    suspend fun await(current: Manga, target: Manga, getChapterUpdates: Boolean = true): Manga {
        val mergedManga = if (current.source == MERGED_SOURCE_ID) {
            current
        } else {
            mangaMergeRepository.undoSplit(current.id)?.let { mangaRepository.getMangaById(it) }
                ?: createMergedEntryFor(current)
        }

        insertMergedReference.await(
            MergedMangaReference(
                id = -1,
                mergeId = mergedManga.id,
                mangaId = target.id,
                getChapterUpdates = getChapterUpdates,
                isInfoManga = false,
            ),
        )

        return mergedManga
    }

    private suspend fun createMergedEntryFor(current: Manga): Manga {
        val categoryIds = getCategories.await(current.id).map { it.id }

        val mergedManga = mangaRepository.insertNetworkManga(
            listOf(
                Manga.create().copy(
                    url = "merge/${current.id}",
                    title = current.title,
                    source = MERGED_SOURCE_ID,
                    favoriteAt = Clock.System.now(),
                    thumbnailUrl = current.thumbnailUrl,
                    author = current.author,
                    artist = current.artist,
                    description = current.description,
                    genre = current.genre,
                    status = current.status,
                    initialized = true,
                ),
            ),
        ).single()
        // An entry merged before and then removed from the library still exists, and isn't a favorite any more
        if (!mergedManga.favorite) updateManga.awaitUpdateFavorite(mergedManga.id, true)

        if (categoryIds.isNotEmpty()) {
            setMangaCategories.await(mergedManga.id, categoryIds)
        }
        updateManga.awaitUpdateFavorite(current.id, false)

        insertMergedReference.await(
            MergedMangaReference(
                id = -1,
                mergeId = mergedManga.id,
                mangaId = current.id,
                getChapterUpdates = true,
                isInfoManga = true,
            ),
        )

        return mergedManga
    }
}
