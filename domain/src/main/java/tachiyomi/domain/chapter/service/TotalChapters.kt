package tachiyomi.domain.chapter.service

import kotlin.math.floor

/**
 * How many chapters these chapter numbers are, with the parts of a chapter counted as that chapter: 127, 127.1 and
 * 127.2 are one. A chapter without a recognized number counts as one of its own. Same as `wholeChapterCount` in
 * libraryView.
 */
fun List<Double>.countTotalChapters(): Int {
    val (numbered, unnumbered) = partition { it >= 0.0 }
    return numbered.mapTo(mutableSetOf()) { floor(it).toInt() }.size + unnumbered.size
}
