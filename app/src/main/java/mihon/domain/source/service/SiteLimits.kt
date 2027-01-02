package mihon.domain.source.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import java.util.concurrent.ConcurrentHashMap

/** @param maxAtOnce how many manga a site is ever asked for at once, however well it answers. */
class SiteLimits(private val preferenceStore: PreferenceStore, private val maxAtOnce: Int) {
    private val limits = ConcurrentHashMap<Long, SiteLimit>()

    fun forSource(sourceId: Long): SiteLimit {
        return limits.getOrPut(sourceId) {
            SiteLimit(
                limitPreference = preferenceStore.getInt(
                    Preference.appStateKey("auto_merge_manga_limit_$sourceId"),
                    SITE_START_LIMIT,
                ),
                cappedPreference = preferenceStore.getBoolean(
                    Preference.appStateKey("auto_merge_manga_limit_capped_$sourceId"),
                ),
                maxAtOnce = maxAtOnce,
            )
        }
    }
}

/**
 * How many manga one site is asked for at once. It starts low and goes up while the site keeps answering.
 * When the site turns requests away, it goes back down to the last number that worked and stays there, down to
 * one at a time. Both are kept, so the next run starts where this one ended.
 */
class SiteLimit(
    private val limitPreference: Preference<Int>,
    private val cappedPreference: Preference<Boolean>,
    private val maxAtOnce: Int,
) {
    enum class Answer { ANSWERED, NO_ANSWER, BLOCKED }

    private data class State(val running: Int, val limit: Int, val capped: Boolean, val answersAtLimit: Int)

    private val state = MutableStateFlow(
        State(
            running = 0,
            limit = limitPreference.get().coerceIn(1, maxAtOnce),
            capped = cappedPreference.get(),
            answersAtLimit = 0,
        ),
    )

    suspend fun <T> withSlot(answerOf: (T) -> Answer, request: suspend () -> T): T {
        val limitWhenStarted = acquire()
        val result = try {
            request()
        } finally {
            state.update { it.copy(running = it.running - 1) }
        }
        record(answerOf(result), limitWhenStarted)
        return result
    }

    private suspend fun acquire(): Int {
        while (true) {
            val current = state.value
            if (current.running >= current.limit) {
                val _ = state.first { it.running < it.limit }
                continue
            }
            if (state.compareAndSet(current, current.copy(running = current.running + 1))) return current.limit
        }
    }

    private fun record(answer: Answer, limitWhenStarted: Int) {
        var isChanged = false
        val updated = state.updateAndGet { current ->
            val next = when {
                // Requests started together are turned away together, so only the first one lowers the limit
                answer == Answer.BLOCKED && current.limit == limitWhenStarted -> current.copy(
                    limit = (current.limit - 1).coerceAtLeast(1),
                    capped = true,
                    answersAtLimit = 0,
                )
                answer == Answer.ANSWERED && !current.capped && current.limit < maxAtOnce -> {
                    val answers = current.answersAtLimit + 1
                    if (answers >= RAMP_UP_AFTER_ANSWERS) {
                        current.copy(limit = current.limit + 1, answersAtLimit = 0)
                    } else {
                        current.copy(answersAtLimit = answers)
                    }
                }
                else -> current
            }
            isChanged = next.limit != current.limit || next.capped != current.capped
            next
        }
        // Only what changed, as a lower maxAtOnce isn't something the site asked for
        if (isChanged) {
            limitPreference.set(updated.limit)
            cappedPreference.set(updated.capped)
        }
    }
}

private const val SITE_START_LIMIT = 2
private const val RAMP_UP_AFTER_ANSWERS = 3

// Too many requests, forbidden and unavailable, the answers a site gives an app it's turning away
val BLOCKING_HTTP_CODES = setOf(403, 429, 503)
