package tachiyomi.domain.collect.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class DescriptionFactsTest {

    @Test
    fun `reads other titles after their label`() {
        DescriptionFacts.otherTitles("A story.\n\nAlternative Names: Na Honja, 나 혼자\n\nMore") shouldBe
            "Na Honja, 나 혼자"
        DescriptionFacts.otherTitles("**Associated Name(s):**\n- One\n- Two\n\nA story.") shouldBe "One\nTwo"
        DescriptionFacts.otherTitles("He goes by other names, and hides.") shouldBe null
        DescriptionFacts.otherTitles("Alternative titles:") shouldBe null
        DescriptionFacts.otherTitles(null) shouldBe null
    }

    @Test
    fun `reads the type from its label or the genres, and never guesses`() {
        DescriptionFacts.type(listOf("Action", "manhwa"), null) shouldBe "Manhwa"
        DescriptionFacts.type(listOf("Manga"), "**Type:** Manhua") shouldBe "Manhua"
        DescriptionFacts.type(listOf("Action"), "A manga about a manhwa artist") shouldBe null
        DescriptionFacts.type(emptyList(), "Type: Unknown") shouldBe null
    }
}
