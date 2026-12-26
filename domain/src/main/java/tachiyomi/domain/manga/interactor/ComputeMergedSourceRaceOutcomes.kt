package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.chapter.model.Chapter

/**
 * PigluReader customization: works out, from one library update, which of a merged manga's
 * linked sources were first to have each new chapter number - "first seen by the app", since a
 * source's claimed upload date can be wrong. A source only "wins" a chapter number once another
 * source is later found to also have it; crediting it the moment it's the only one would count
 * chapters no other source has even raced for yet.
 */
@Inject
class ComputeMergedSourceRaceOutcomes {

    data class Outcome(
        val wins: Long = 0,
        val races: Long = 0,
        val hadOnlyPlaceholders: Boolean? = null,
    )

    /**
     * @param chaptersBeforeByManga every linked source's chapters known before this update, including sources not
     * checked this time, so a late arrival can still be compared against what another source already had.
     * @param newChaptersByManga the chapters each checked source fetched just now.
     */
    fun await(
        chaptersBeforeByManga: Map<Long, List<Chapter>>,
        newChaptersByManga: Map<Long, List<Chapter>>,
    ): Map<Long, Outcome> {
        val numbersHeldBefore = chaptersBeforeByManga.mapValues { (_, chapters) ->
            chapters.filter { it.isRecognizedNumber }.mapTo(mutableSetOf()) { it.chapterNumber }
        }
        val outcomes = mutableMapOf<Long, Outcome>()
        fun update(mangaId: Long, block: (Outcome) -> Outcome) {
            outcomes[mangaId] = block(outcomes[mangaId] ?: Outcome())
        }

        newChaptersByManga.forEach { (mangaId, newChapters) ->
            val recognized = newChapters.filter { it.isRecognizedNumber }
            if (recognized.isNotEmpty()) {
                val hadOnlyPlaceholders = recognized.all { it.isPlaceholder }
                update(mangaId) { it.copy(hadOnlyPlaceholders = hadOnlyPlaceholders) }
            }
            recognized.forEach { chapter ->
                val priorHolders = numbersHeldBefore
                    .filterKeys { it != mangaId }
                    .filterValues { chapter.chapterNumber in it }
                    .keys
                if (priorHolders.isEmpty()) {
                    return@forEach
                }
                priorHolders.forEach { holder ->
                    update(holder) { it.copy(wins = it.wins + 1, races = it.races + 1) }
                }
                update(mangaId) { it.copy(races = it.races + 1) }
            }
        }
        return outcomes
    }
}
