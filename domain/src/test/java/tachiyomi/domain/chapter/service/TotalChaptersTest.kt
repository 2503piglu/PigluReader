package tachiyomi.domain.chapter.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TotalChaptersTest {

    @Test
    fun `parts count as their chapter`() {
        listOf(126.0, 127.0, 127.1, 127.2).countTotalChapters() shouldBe 2
        listOf(127.1).countTotalChapters() shouldBe 1
    }

    @Test
    fun `a prologue and its parts are one chapter`() {
        listOf(0.0, 0.5, 1.0).countTotalChapters() shouldBe 2
    }

    @Test
    fun `each chapter without a number counts`() {
        listOf(-1.0, -1.0, -2.0, 1.0).countTotalChapters() shouldBe 4
    }

    @Test
    fun `a wrong number counts once instead of up to itself`() {
        ((1..132).map { it.toDouble() } + 723.0).countTotalChapters() shouldBe 133
    }

    @Test
    fun `the same chapter from several groups counts once`() {
        listOf(5.0, 5.0, 5.0).countTotalChapters() shouldBe 1
        emptyList<Double>().countTotalChapters() shouldBe 0
    }
}
