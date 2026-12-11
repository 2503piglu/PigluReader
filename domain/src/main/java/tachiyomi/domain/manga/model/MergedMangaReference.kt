package tachiyomi.domain.manga.model

/**
 * PigluReader customization: one link between a virtual "merged" library entry ([mergeId], a
 * [Manga] whose source is `MergedSource.ID`) and a real manga ([mangaId]) from an actual source.
 * A merge has one reference per linked source.
 */
data class MergedMangaReference(
    val id: Long,
    val mergeId: Long,
    val mangaId: Long,
    val getChapterUpdates: Boolean,
    val isInfoManga: Boolean,
)
