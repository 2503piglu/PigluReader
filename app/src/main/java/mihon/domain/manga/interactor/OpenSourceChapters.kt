package mihon.domain.manga.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.source.model.SChapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.measureTimedValue

/** What a source lists for [manga] right now. None of it is saved yet. */
class SourceChapterList(
    val manga: Manga,
    val chapters: List<Chapter>,
    val rawChapters: List<SChapter>,
    val fetchDuration: Duration,
)

/**
 * PigluReader customization: opens a manga's chapter list on its source without saving it, so sources can be compared
 * before one is linked, and then saves all of it or only the chapters that are needed from it.
 */
@Inject
class OpenSourceChapters(
    private val sourceManager: SourceManager,
    private val syncChaptersWithSource: SyncChaptersWithSource,
    private val chapterRepository: ChapterRepository,
) {

    suspend fun await(manga: Manga): SourceChapterList = withContext(Dispatchers.IO) {
        val source = sourceManager.getOrStub(manga.source)
        val (rawChapters, fetchDuration) = measureTimedValue {
            source.getMangaUpdate(
                manga = manga.toSManga(),
                // Not the saved ones, which for a source used for single chapters are only part of its list
                chapters = emptyList(),
                fetchDetails = false,
                fetchChapters = true,
            ).chapters
        }
        if (rawChapters.isEmpty()) throw NoChaptersException()
        SourceChapterList(
            manga = manga,
            chapters = syncChaptersWithSource.recognize(rawChapters, manga, source),
            rawChapters = rawChapters,
            fetchDuration = fetchDuration,
        )
    }

    /** Saves the whole [list], and returns the chapters that weren't saved before. */
    suspend fun saveAll(list: SourceChapterList): List<Chapter> {
        return syncChaptersWithSource.await(
            rawSourceChapters = list.rawChapters,
            manga = list.manga,
            source = sourceManager.getOrStub(list.manga.source),
        )
    }

    /** Saves just [chapters] out of a [SourceChapterList], and returns them as saved. */
    suspend fun save(chapters: List<Chapter>): List<Chapter> {
        val now = Clock.System.now()
        return chapters
            .groupBy { it.mangaId }
            .flatMap { (mangaId, mangaChapters) ->
                val savedByUrl = chapterRepository.getChapterByMangaId(mangaId).associateBy { it.url }
                val (alreadySaved, toAdd) = mangaChapters.partition { it.url in savedByUrl }
                val added = chapterRepository.updateFromRemote(
                    removedIds = emptyList(),
                    added = toAdd.map { it.copy(dateUpload = it.dateUpload ?: now, dateFetch = now) },
                    updated = emptyList(),
                )
                alreadySaved.map { savedByUrl.getValue(it.url) } + added
            }
    }
}
