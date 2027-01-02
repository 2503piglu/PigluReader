package tachiyomi.domain.manga.model

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

@Execution(ExecutionMode.CONCURRENT)
class MergedSourceRolesTest {

    private fun reference(mangaId: Long, checked: Boolean = true, isFirst: Boolean = false) = MergedMangaReference(
        id = mangaId,
        mergeId = 100,
        mangaId = mangaId,
        getChapterUpdates = checked,
        isInfoManga = isFirst,
    )

    @Test
    fun `a merge made before one newest source was picked isn't settled`() {
        val roles = MergedSourceRoles.of(
            listOf(reference(3), reference(1, isFirst = true), reference(2)),
            stats = emptyMap(),
        )

        roles.first shouldBe 1
        roles.newest shouldBe setOf(2L, 3L)
        roles.isSettled shouldBe false
    }

    @Test
    fun `pinned and top sources are kept even while resting`() {
        val roles = MergedSourceRoles.of(
            listOf(reference(1, isFirst = true), reference(2), reference(3, checked = false), reference(4, false)),
            stats = mapOf(
                3L to MergedSourceRankStat(3, pinned = true),
                4L to MergedSourceRankStat(4, manualOrder = 0),
            ),
        )

        roles.kept shouldBe setOf(1L, 3L, 4L)
        roles.newest shouldBe setOf(2L)
        roles.resting shouldBe emptySet()
        roles.isSettled shouldBe true
    }

    @Test
    fun `without a marked first source, the one linked first is it`() {
        listOf(reference(5), reference(4)).firstSourceMangaId() shouldBe 4
    }
}
