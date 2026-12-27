package mihon.domain.manga.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.ui.manga.ChapterSourceOption

/**
 * PigluReader customization: when several of a merged manga's chapters are selected at once, works out, for
 * each of their linked sources, how many of the selected chapters it has a copy of - the counts the batch
 * "choose source" dialog shows next to each source, e.g. "3 of 5".
 */
@Inject
class BuildChapterSourceBatchOptions {

    data class Option(val mangaId: Long, val sourceName: String, val available: Int, val total: Int)

    fun await(allOptionsByChapter: Map<Double, List<ChapterSourceOption>>): List<Option> {
        val total = allOptionsByChapter.size
        val sourceNameByMangaId = linkedMapOf<Long, String>()
        val availableCountByMangaId = mutableMapOf<Long, Int>()
        allOptionsByChapter.values.forEach { options ->
            options.distinctBy { it.mangaId }.forEach { option ->
                sourceNameByMangaId.putIfAbsent(option.mangaId, option.sourceName)
                availableCountByMangaId.merge(option.mangaId, 1, Int::plus)
            }
        }
        return sourceNameByMangaId.map { (mangaId, sourceName) ->
            Option(mangaId, sourceName, availableCountByMangaId.getValue(mangaId), total)
        }
    }
}
