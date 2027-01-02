package tachiyomi.domain.manga.model

/**
 * PigluReader customization: what each linked source does for a merged manga.
 *
 * @param first the source the manga was added from, whose chapters always stay.
 * @param chosenByUser the sources the user pinned or moved to the top of the ranking.
 * @param newest the source picked for having the newest chapters. There are several only in a merge made before
 * one was picked, until its next update.
 * @param resting the rest. They keep the chapters they have, and are only looked at now and then.
 */
data class MergedSourceRoles(
    val first: Long?,
    val chosenByUser: Set<Long>,
    val newest: Set<Long>,
    val resting: Set<Long>,
) {
    /** Checked on every update, whatever the newest source is. */
    val kept: Set<Long> = setOfNotNull(first) + chosenByUser

    val isSettled: Boolean = newest.size <= 1

    companion object {
        fun of(
            references: List<MergedMangaReference>,
            stats: Map<Long, MergedSourceRankStat>,
        ): MergedSourceRoles {
            val first = references.firstSourceMangaId()
            val movedToTop = references
                .filter { stats[it.mangaId]?.manualOrder != null }
                .minByOrNull { stats.getValue(it.mangaId).manualOrder!! }
            val chosenByUser = (references.filter { stats[it.mangaId]?.pinned == true } + listOfNotNull(movedToTop))
                .mapTo(mutableSetOf()) { it.mangaId } - setOfNotNull(first)
            val (checked, resting) = references
                .filterNot { it.mangaId == first || it.mangaId in chosenByUser }
                .partition { it.getChapterUpdates }
            return MergedSourceRoles(
                first = first,
                chosenByUser = chosenByUser,
                newest = checked.mapTo(mutableSetOf()) { it.mangaId },
                resting = resting.mapTo(mutableSetOf()) { it.mangaId },
            )
        }
    }
}

/** The source a merged manga was first added from, out of all its references. */
fun List<MergedMangaReference>.firstSourceMangaId(): Long? {
    return (firstOrNull { it.isInfoManga } ?: minByOrNull { it.id })?.mangaId
}
