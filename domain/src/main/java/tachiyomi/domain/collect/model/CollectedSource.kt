package tachiyomi.domain.collect.model

import kotlin.time.Instant

/**
 * PigluReader customization: a source whose details the user asked to collect, and how far that got.
 *
 * @param page the next page of [step]'s list.
 * @param isRefresh whether it was collected before, so only what changed since is read again.
 * @param startedAt when this run started, kept when it carries on after a pause or a closed app.
 * @param collectedAt when the last run that got to the end started, so what's saved isn't older. Null if none did.
 */
data class CollectedSource(
    val id: Long,
    val name: String,
    val status: Status,
    val step: Step,
    val page: Int,
    val isRefresh: Boolean,
    val startedAt: Instant,
    val collectedAt: Instant?,
) {
    enum class Status {
        RUNNING,
        PAUSED,
        STOPPED,

        /** The site kept failing, so it was left alone until the user carries on. */
        NO_ANSWER,
        DONE,
    }

    /** What a run does, in this order. [LATEST] is only for a refresh. */
    enum class Step {
        /** Lists the manga by popularity, which on most sources is all of them. */
        POPULAR,

        /** Lists what an empty search finds, for sources whose popular list isn't complete. */
        CATALOGUE,

        /** Goes through the latest updates until it's back at what was already known. */
        LATEST,

        /** Opens each manga that's waiting for its details. */
        DETAILS,
    }
}

data class CollectedCounts(
    val waiting: Int,
    val read: Int,
    val failed: Int,
) {
    val total get() = waiting + read + failed
}
