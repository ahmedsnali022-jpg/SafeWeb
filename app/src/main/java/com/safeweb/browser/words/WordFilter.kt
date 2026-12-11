package com.safeweb.browser.words

/**
 * Matches page text against the bundled adult keyword list and the words the user added.
 *
 * Rules come from the list's own header, and they matter more than the list:
 *  - normalise first: strip Arabic diacritics and tatweel, unify alef forms (أ إ آ -> ا),
 *    ى -> ي, ة -> ه, lowercase Latin, collapse whitespace;
 *  - match whole tokens, never raw substrings, so "sex" does not fire on Essex, Sussex or
 *    sexism, and "نيك" does not fire on نيكولاس;
 *  - for Arabic, allow the clitics ال و ب ل ف ك يا ها in front of a term, so السكس matches سكس;
 *  - terms shorter than five characters never match inside a longer word (token matching
 *    already guarantees this);
 *  - anything the user adds is treated the same way.
 *
 * Group H (medium confidence) is parsed but only used when the caller asks for it.
 */
class WordFilter private constructor(
    private val singleWord: Set<String>,
    private val multiWord: Map<String, String>,
    private val shortTerms: Set<String>,
    /** CJK, Cyrillic and Thai terms: those scripts do not space words, so they match inside one. */
    private val substringTerms: Set<String> = emptySet()
) {

    /** @return the term that matched, or null when the text is clean. */
    fun firstMatch(text: String): String? {
        if (text.isEmpty()) return null
        val normalised = normalise(text)
        if (normalised.isEmpty()) return null

        val tokens = TOKEN_SPLIT.split(normalised).filter { it.isNotEmpty() }
        for (i in tokens.indices) {
            val token = tokens[i]
            matchToken(token)?.let { return it }
            // Two and three word terms: "sex video", "سكس عربي".
            if (i + 1 < tokens.size) {
                val pair = token + " " + tokens[i + 1]
                multiWord[pair]?.let { return it }
                if (i + 2 < tokens.size) {
                    val triple = pair + " " + tokens[i + 2]
                    multiWord[triple]?.let { return it }
                }
            }
        }
        for (term in substringTerms) {
            if (normalised.contains(term)) return term
        }
        return null
    }

    fun matches(text: String): Boolean = firstMatch(text) != null

    private fun matchToken(token: String): String? {
        if (singleWord.contains(token)) return token
        if (!containsArabic(token)) return null
        for (prefix in CLITICS) {
            if (token.length > prefix.length && token.startsWith(prefix)) {
                val stripped = token.substring(prefix.length)
                if (singleWord.contains(stripped)) return stripped
                // و + ال + term, ب + ال + term, and the like.
                for (second in CLITICS) {
                    if (stripped.length > second.length && stripped.startsWith(second)) {
                        val twice = stripped.substring(second.length)
                        if (singleWord.contains(twice)) return twice
                    }
                }
            }
        }
        return null
    }

    companion object {

        private val CLITICS = listOf("ال", "و", "ب", "ل", "ف", "ك", "يا", "ها", "لل", "وال", "بال", "كال", "فال")

        private val TOKEN_SPLIT = Regex("[^\\p{L}\\p{M}]+")

        private val ARABIC_DIACRITICS = Regex("[\\u064B-\\u065F\\u0670\\u06D6-\\u06ED\\u0640]")

        private const val SHORT_TERM_LENGTH = 5

        /**
         * Build a filter from the bundled list plus the user's own words.
         *
         * @param listText the bundled list file, group headers and all
         * @param includeMedium whether the medium-confidence group is active
         * @param extraTerms words the user added, one per line
         */
        fun build(
            listText: String,
            includeMedium: Boolean,
            extraTerms: String = "",
            intlHardText: String = "",
            intlSoftText: String = ""
        ): WordFilter {
            val single = HashSet<String>()
            val multi = HashMap<String, String>()
            val short = HashSet<String>()
            val substrings = HashSet<String>()

            fun add(raw: String) {
                val term = normalise(raw)
                if (term.isEmpty()) return
                if (term.contains(' ')) {
                    multi[term] = term
                } else {
                    single.add(term)
                    if (term.length < SHORT_TERM_LENGTH) short.add(term)
                    if (needsSubstringMatch(term)) substrings.add(term)
                }
            }

            var inMediumGroup = false
            for (line in listText.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                if (trimmed.startsWith("#")) {
                    // Group headers look like "# === H. ..." or "# === A. ...".
                    if (GROUP_HEADER.containsMatchIn(trimmed)) {
                        inMediumGroup = trimmed.contains("H.")
                    }
                    continue
                }
                if (inMediumGroup && !includeMedium) continue
                add(trimmed)
            }
            for (line in extraTerms.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                add(trimmed)
            }
            // The non-English lists: hard terms always, soft ones only with the medium group on.
            for (line in intlHardText.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                add(trimmed)
            }
            if (includeMedium) {
                for (line in intlSoftText.lineSequence()) {
                    val trimmed = line.trim()
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                    add(trimmed)
                }
            }
            return WordFilter(single, multi, short, substrings)
        }

        private val GROUP_HEADER = Regex("^#\\s*===")

        /** Lowercase (Latin, Cyrillic and Greek too), strip Arabic diacritics and tatweel, unify the letter forms, collapse spaces. */
        fun normalise(input: String): String {
            if (input.isEmpty()) return ""
            val stripped = ARABIC_DIACRITICS.replace(input, "")
            val builder = StringBuilder(stripped.length)
            var lastWasSpace = true
            for (ch in stripped) {
                val mapped = when (ch) {
                    'أ', 'إ', 'آ', 'ٱ' -> 'ا'
                    'ى', 'ئ' -> 'ي'
                    'ة' -> 'ه'
                    'ؤ' -> 'و'
                    else -> ch
                }
                val lower = Character.toLowerCase(mapped)
                if (lower == ' ' || lower == '\n' || lower == '\t' || lower == '\u00A0' || lower == '\u200F' || lower == '\u200E') {
                    if (!lastWasSpace) {
                        builder.append(' ')
                        lastWasSpace = true
                    }
                } else {
                    builder.append(lower)
                    lastWasSpace = false
                }
            }
            return builder.toString().trim()
        }

        /** CJK, Cyrillic and Thai do not put spaces between words, so those terms match as substrings. */
        private fun needsSubstringMatch(term: String): Boolean {
            for (ch in term) {
                val code = ch.code
                if (code in 0x0400..0x04FF) return true          // Cyrillic
                if (code in 0x0E00..0x0E7F) return true          // Thai
                if (code in 0x3040..0x30FF) return true          // Hiragana, Katakana
                if (code in 0x4E00..0x9FFF) return true          // CJK unified ideographs
                if (code in 0xAC00..0xD7AF) return true          // Hangul
            }
            return false
        }

        private fun containsArabic(text: String): Boolean {
            for (ch in text) {
                if (ch in '\u0600'..'\u06FF' || ch in '\u0750'..'\u077F' || ch in '\uFB50'..'\uFDFF' || ch in '\uFE70'..'\uFEFF') {
                    return true
                }
            }
            return false
        }
    }
}
