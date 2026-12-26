package mihon.domain.manga.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.source.service.SourceManager

/**
 * PigluReader customization: fetches a chapter's page list from the linked source it came from and tries to
 * actually load its first page, to prove this copy of the chapter works before [FindAnotherChapterSource]
 * switches to it.
 */
@Inject
class VerifyMergedChapterPages(
    private val getManga: GetManga,
    private val sourceManager: SourceManager,
) {
    suspend fun await(mangaId: Long, chapter: Chapter): Boolean {
        return try {
            val manga = getManga.await(mangaId) ?: return false
            val source = sourceManager.getOrStub(manga.source) as? HttpSource ?: return false
            withContext(Dispatchers.IO) {
                val pages = source.getPageList(chapter.toSChapter())
                val firstPage = pages.firstOrNull() ?: return@withContext false
                val imageUrl = source.getImageUrl(firstPage)
                source.client.newCall(GET(imageUrl, source.headers)).execute().use { it.isSuccessful }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }
}
