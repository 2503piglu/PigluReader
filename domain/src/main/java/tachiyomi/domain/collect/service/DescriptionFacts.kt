package tachiyomi.domain.collect.service

/**
 * PigluReader customization: details that sources have no field for, so extensions write them into the description or
 * between the genres. Only what's written there with its label counts.
 */
object DescriptionFacts {

    private val knownTypes = listOf("Manga", "Manhwa", "Manhua", "Webtoon", "Comic", "Novel")

    // Labels may be in bold, e.g. **Type:** Manhwa
    private val typeLine = Regex("""^[\s*_>\-•]*(?:type|format)[\s*_]*:[\s*_]*(\w+)""", RegexOption.IGNORE_CASE)

    private val otherTitlesLine = Regex(
        """^[\s*_>\-•#]*""" +
            """(?:(?:alternat(?:iv)?e|alt\.?|associated|other)\s+(?:names?|titles?)(?:\(s\))?|also known as)""" +
            """[\s*_]*:[\s*_]*(.*)$""",
        RegexOption.IGNORE_CASE,
    )

    private val bullet = Regex("""^[\s*_>\-•]+""")

    fun type(genres: List<String>, description: String?): String? {
        val labelled = description?.lineSequence()?.firstNotNullOfOrNull { typeLine.find(it)?.groupValues?.get(1) }
        return knownTypes.firstOrNull { it.equals(labelled, ignoreCase = true) }
            ?: knownTypes.firstOrNull { type -> genres.any { it.equals(type, ignoreCase = true) } }
    }

    /** The other titles, on one line each or as the source separates them. */
    fun otherTitles(description: String?): String? {
        val lines = description?.lines() ?: return null
        val index = lines.indexOfFirst { otherTitlesLine.matches(it) }
        if (index == -1) return null

        val sameLine = otherTitlesLine.matchEntire(lines[index])!!.groupValues[1].trim()
        if (sameLine.isNotEmpty()) return sameLine
        return lines.drop(index + 1)
            .takeWhile { it.isNotBlank() }
            .joinToString("\n") { it.replace(bullet, "").trim() }
            .ifEmpty { null }
    }
}
