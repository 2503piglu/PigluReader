package tachiyomi.domain.source.model

/**
 * PigluReader customization: id of the virtual "merged manga" source (`MergedSource` in the app
 * module). Kept here, rather than in `app`, so domain-layer code (e.g. [tachiyomi.domain.manga.interactor.GetMangaWithChapters])
 * can recognize a merged manga without depending on the app module. Real extension ids are
 * always non-negative, so this never collides with one.
 */
const val MERGED_SOURCE_ID = -1L
