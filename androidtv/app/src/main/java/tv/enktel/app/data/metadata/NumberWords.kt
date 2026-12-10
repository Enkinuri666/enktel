package tv.enktel.app.data.metadata

/**
 * Numbers written as words, turned back into digits.
 *
 * Provider catalogues spell numbers both ways and inconsistently —
 * `the_threehundred`, `Ocean's Eleven`, `Se7en`, `Fast Five` — and a title
 * search that treats "three hundred" and "300" as unrelated strings finds
 * neither film. One side has to be converted, and digits are the smaller,
 * better-defined target.
 *
 * Deliberately small. It covers nought to twenty, the tens, hundred and
 * thousand, which between them cover essentially every number that appears in
 * a film or series title. Nothing here attempts ordinals, fractions or years
 * written out in full: those are rare enough in titles that the cost of a
 * wrong conversion outweighs the benefit of a right one.
 */
internal object NumberWords {

    private val units = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4,
        "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9,
        "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13,
        "fourteen" to 14, "fifteen" to 15, "sixteen" to 16, "seventeen" to 17,
        "eighteen" to 18, "nineteen" to 19,
    )

    private val tens = mapOf(
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50,
        "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90,
    )

    private val scales = mapOf("hundred" to 100, "thousand" to 1000)

    /**
     * Longest first, so `seventeen` is never read as `seven` followed by a
     * stray `teen`, and `sixty` is never read as `six`.
     */
    private val words: List<String> =
        (units.keys + tens.keys + scales.keys + "and")
            .sortedByDescending { it.length }

    /**
     * Read [token] as a number, or null when it is not one.
     *
     * Works on a glued token as well as a spaced phrase, because the glued
     * form is the one that needs it: `threehundred` arrives as a single word
     * and is the reason this exists. Every character has to be consumed —
     * `seventeenth` and `oneness` both start with a number word and are not
     * numbers, so a partial read returns null rather than a guess.
     */
    fun parse(token: String): Int? {
        val s = token.lowercase().filter { it.isLetter() }
        if (s.isBlank()) return null
        var i = 0
        var total = 0
        var group = 0
        var sawNumber = false
        while (i < s.length) {
            val word = words.firstOrNull { s.startsWith(it, i) } ?: return null
            i += word.length
            when {
                word == "and" -> Unit
                units.containsKey(word) -> { group += units.getValue(word); sawNumber = true }
                tens.containsKey(word) -> { group += tens.getValue(word); sawNumber = true }
                else -> {
                    val scale = scales.getValue(word)
                    sawNumber = true
                    if (scale == 1000) {
                        total += (if (group == 0) 1 else group) * 1000
                        group = 0
                    } else {
                        group = (if (group == 0) 1 else group) * 100
                    }
                }
            }
        }
        if (!sawNumber) return null
        return total + group
    }

    /**
     * Replace every word-number in [text] with its digits, leaving the rest
     * of the text alone.
     *
     * Applied word by word and then over adjacent runs, so `three hundred`
     * becomes `300` rather than `3 100`. A word that is not a number is
     * untouched, which is the only behaviour that keeps `Se7en`, `Five Easy
     * Pieces` and `One Flew Over the Cuckoo's Nest` intact — the last two do
     * get their numbers converted, and that is correct: TMDB finds them
     * either way, and the conversion is what makes the glued forms findable.
     */
    fun digitise(text: String): String {
        val tokens = text.split(' ').filter { it.isNotBlank() }
        if (tokens.isEmpty()) return text
        val out = mutableListOf<String>()
        var i = 0
        while (i < tokens.size) {
            // Greedily take the longest run of adjacent tokens that together
            // read as one number, so "one hundred and one" is a single 101.
            var best = -1
            var bestValue = 0
            for (end in minOf(i + 4, tokens.size) downTo i + 1) {
                val run = tokens.subList(i, end).joinToString("")
                val value = parse(run)
                if (value != null) { best = end; bestValue = value; break }
            }
            if (best > i) {
                out += bestValue.toString()
                i = best
            } else {
                out += tokens[i]
                i++
            }
        }
        return out.joinToString(" ")
    }
}
