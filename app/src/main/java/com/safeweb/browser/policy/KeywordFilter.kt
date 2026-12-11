package com.safeweb.browser.policy

import java.text.Normalizer

/**
 * The on-page text scorer.
 *
 * The keyword data is shipped folded: every term in assets/policy/adult-keywords-folded.txt
 * has already been through [Fold]. Page text is folded here with the identical rules, and
 * the two must stay identical or nothing matches. The fold order is the contract:
 * NFKC, drop combining marks, drop tatweel and zero-width and bidi marks, fold alef
 * variants, ta marbuta to ha, alef maqsura to ya, hamza carriers, Persian and Urdu letter
 * variants to Arabic, Arabic-Indic digits to ASCII, Latin/Cyrillic/Greek homoglyphs to
 * ASCII, lowercase, collapse whitespace, strip. One extra rule on top: if every token is a
 * single character they are joined, so "س ك س" folds to "سكس".
 *
 * Two tricks live in the matcher, not the data, because a table cannot express them:
 * doubled letters ("seeex") and digit-for-letter substitution ("s3x", "n1k"). Each token is
 * tested as itself, de-doubled, and digit-substituted. Folding those into the data would
 * break real words ("class") and destroy the Arabizi entries that legitimately contain digits.
 *
 * Nothing here decides anything on its own: it returns a verdict with its evidence, and the
 * gate turns a closed verdict into the content block page. A single hit never closes a page.
 */
object Fold {

    private val INVISIBLE = intArrayOf(
        0x0640, // tatweel
        0x200B, 0x200C, 0x200D, 0x200E, 0x200F, // zero width, LRM, RLM
        0x2060, 0xFEFF, // word joiner, BOM
        0x061C, // Arabic letter mark
        0x00AD, // soft hyphen
    ).map { it.toChar() }.toSet()

    private val ARABIC_FOLDS = mapOf(
        'أ' to 'ا', 'إ' to 'ا', 'آ' to 'ا', 'ٱ' to 'ا',
        'ة' to 'ه',
        'ى' to 'ي',
        'ؤ' to 'و', 'ئ' to 'ي', 'ء' to '\u0000',
        'ک' to 'ك', 'ڪ' to 'ك',
        'ی' to 'ي', 'ے' to 'ي',
        'گ' to 'ك', 'پ' to 'ب', 'چ' to 'ج', 'ژ' to 'ز', 'ڤ' to 'ف', 'ڨ' to 'ق', 'ٹ' to 'ت',
    )

    private val HOMOGLYPHS = mapOf(
        'а' to 'a', 'е' to 'e', 'о' to 'o', 'р' to 'p', 'с' to 'c', 'у' to 'y', 'х' to 'x',
        'і' to 'i', 'ѕ' to 's', 'ј' to 'j', 'ԁ' to 'd', 'ԛ' to 'q', 'ԝ' to 'w',
        'α' to 'a', 'ε' to 'e', 'ι' to 'i', 'κ' to 'k', 'ο' to 'o', 'ρ' to 'p', 'τ' to 't',
        'υ' to 'u', 'χ' to 'x', 'ν' to 'v', 'ѵ' to 'v', 'ү' to 'y',
    )

    /** Arabic-Indic and Eastern Arabic-Indic digits to ASCII. */
    private fun digits(c: Char): Char = when (c) {
        in '٠'..'٩' -> '0' + (c - '٠')
        in '۰'..'۹' -> '0' + (c - '۰')
        else -> c
    }

    fun fold(raw: String): String {
        if (raw.isEmpty()) return ""
        // 1. NFKC, then drop combining marks.
        var s = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        val decomposed = Normalizer.normalize(s, Normalizer.Form.NFD)
        val noMarks = StringBuilder(decomposed.length)
        var prev = '\u0000'
        for (c in decomposed) {
            val type = Character.getType(c)
            val isMark = type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.ENCLOSING_MARK.toInt() ||
                type == Character.COMBINING_SPACING_MARK.toInt()
            // A mark is dropped only where it decorates a Latin or Arabic letter. Kana
            // dakuten, Thai vowels, Hebrew niqqud and Indic matras change the word itself:
            // stripping them turned アダルト into アタルト and เซ็กส์ into เซกส.
            val latinOrArabic = prev != '\u0000' &&
                ((prev.code < 128 && prev.isLetter()) || prev in '\u0600'..'\u06ff')
            if (isMark && latinOrArabic) continue
            noMarks.append(c)
            if (type != Character.NON_SPACING_MARK.toInt()) prev = c
        }
        s = Normalizer.normalize(noMarks.toString(), Normalizer.Form.NFC)

        val out = StringBuilder(s.length)
        for (c0 in s) {
            // 2. invisible characters go.
            if (c0 in INVISIBLE) continue
            // 3. Arabic letter folds, then 5. homoglyphs, then 4. digits, then 6. lowercase.
            var c = ARABIC_FOLDS[c0] ?: c0
            if (c == '\u0000') continue
            c = digits(c)
            if (c.isWhitespace()) {
                out.append(' ')
            } else {
                out.append(c.lowercaseChar())
            }
        }

        val collapsed = out.toString().replace(Regex(" +"), " ").trim()
        // Homoglyph folding is per token and only for a token that is already Latin: it
        // exists to catch "porn" typed with a Cyrillic o, not to turn real Cyrillic or Greek
        // words into nonsense.
        val folded = collapsed.split(' ').joinToString(" ") { token ->
            if (token.any { it in 'a'..'z' }) token.map { HOMOGLYPHS[it] ?: it }.joinToString("") else token
        }
        return joinSingleCharacters(folded)
    }

    /**
     * "س ك س" folds to "سكس". Only when every token is one character, so ordinary text with
     * single-letter words is untouched.
     */
    private fun joinSingleCharacters(text: String): String {
        if (text.isEmpty()) return text
        val tokens = text.split(' ')
        if (tokens.size < 3) return text
        if (tokens.any { it.length != 1 }) return text
        return tokens.joinToString("")
    }
}

/** One verdict, with the evidence that produced it, so a wrong one is diagnosable. */
class TextVerdict(
    val closed: Boolean,
    val terms: List<String>,
    val density: Double,
    val signals: List<String>,
)

/**
 * Every threshold lives here and nowhere else, so tuning is an edit to these numbers and
 * never a hunt through the scorer.
 */
object Scoring {
    /** Group H: medium confidence, off by default. Terms most likely to close a page about something else. */
    const val INCLUDE_GROUP_H = false

    /** No single hit ever closes a page, high-signal or not. */
    const val MIN_WEIGHT = 2.0

    /** Two distinct terms at this density close the page. */
    const val DENSITY_TWO = 0.005

    /** Three or more distinct terms close at this density. */
    const val DENSITY_THREE = 0.003

    /**
     * A high-signal term counts for this much toward distinctness. It is a weight, not a
     * rule: one high-signal term alone is worth two, which is not enough on its own.
     */
    const val HIGH_SIGNAL_WEIGHT = 2.0

    /** Field weights: a page names itself in the title, the address and the metadata. */
    const val TITLE_WEIGHT = 3.0
    const val URL_WEIGHT = 2.0
    const val META_WEIGHT = 2.0
    const val BODY_WEIGHT = 1.0

    /** Shortest folded text worth scoring at all. */
    const val MIN_TEXT_LENGTH = 40
}

class KeywordFilter(
    private val tokens: Set<String>,
    private val phrases: List<String>,
    private val highSignal: Set<String> = emptySet(),
    /** Terms he added himself, so a verdict can say the term was his. */
    private val userTerms: Set<String> = emptySet(),
) {

    /**
     * Scores folded page text, and only the text. Pictures and video are not evidence here:
     * a page full of images with no explicit words has to open, so the painted ratio and the
     * media counts are not consulted. The painted ratio still feeds the cloaked-shell rule,
     * which is a different question and needs unlisted scripts or frames as well.
     */
    fun score(foldedText: String): TextVerdict = score(title = "", urlText = "", meta = "", body = foldedText)

    /**
     * Four layers, weighted. A page names itself in its title, its address and its metadata, so
     * those count for more than body text; a page about the harms of porn writes the words in
     * a sentence, and sentences are body text with ordinary words around them.
     */
    fun score(title: String, urlText: String, meta: String, body: String): TextVerdict {
        val fields = listOf(
            Field(Fold.fold(title), Scoring.TITLE_WEIGHT),
            Field(Fold.fold(urlText), Scoring.URL_WEIGHT),
            Field(Fold.fold(meta), Scoring.META_WEIGHT),
            Field(Fold.fold(body), Scoring.BODY_WEIGHT),
        )
        val weighted = scoreFields(fields)
        if (weighted.closed) return weighted
        // A title that is nothing but explicit terms, with no ordinary word in it, closes the
        // page on its own. A title that is a sentence does not: it carries ordinary words and
        // its density stays low.
        val titleOnly = pureTitle(fields.first())
        return titleOnly ?: weighted
    }

    private class Field(val text: String, val weight: Double) {
        val words: List<String> = text.split(' ').filter { it.isNotEmpty() }
    }

    private fun scoreFields(fields: List<Field>): TextVerdict {
        val matched = LinkedHashSet<String>()
        var hits = 0.0
        var total = 0.0
        for (field in fields) {
            if (field.words.isEmpty()) continue
            total += field.words.size * field.weight
            for (word in field.words) {
                if (variants(word).any { tokens.contains(it) }) {
                    hits += field.weight
                    variants(word).firstOrNull { tokens.contains(it) }?.let { matched.add(it) }
                }
            }
        }
        for (phrase in phrases) {
            for (field in fields) {
                if (field.text.contains(phrase)) matched.add(phrase)
            }
        }
        if (total <= 0.0 || matched.isEmpty()) return TextVerdict(false, emptyList(), 0.0, emptyList())
        val density = hits / total
        val weight = matched.sumOf { if (highSignal.contains(it)) Scoring.HIGH_SIGNAL_WEIGHT else 1.0 }
        val signals = ArrayList<String>(3)
        signals.add("terms=${matched.size}")
        if (weight > matched.size) signals.add("weight=${"%.1f".format(weight)}")
        if (matched.any { userTerms.contains(it) }) signals.add("user=1")
        val closed = when {
            weight >= 3.0 -> density >= Scoring.DENSITY_THREE
            weight >= Scoring.MIN_WEIGHT -> density >= Scoring.DENSITY_TWO
            else -> false
        }
        return TextVerdict(closed, matched.toList(), density, signals)
    }

    /**
     * The title-only rule, with one guard I added and will flag: the title's matched terms
     * must include a high-signal one. Otherwise a page titled "محارم" (mahram, ordinary
     * Islamic family law) would close on a word that is in the list only as a hard term.
     */
    private fun pureTitle(title: Field): TextVerdict? {
        if (title.words.isEmpty()) return null
        val matched = ArrayList<String>()
        for (word in title.words) {
            val hit = variants(word).firstOrNull { tokens.contains(it) } ?: return null
            matched.add(hit)
        }
        if (matched.none { highSignal.contains(it) }) return null
        val signals = arrayListOf("title-only", "terms=${matched.size}")
        if (matched.any { userTerms.contains(it) }) signals.add("user=1")
        return TextVerdict(true, matched, 1.0, signals)
    }

/**
     * The token itself, its de-doubled form and its digit-substituted form. "seeex" and
     * "سسكس" match; "s3x" and "n1k" match without touching the data.
     */
    private fun variants(word: String): List<String> {
        val out = ArrayList<String>(3)
        out.add(word)
        val dedoubled = dedouble(word)
        if (dedoubled != word) out.add(dedoubled)
        val desubstituted = desubstitute(word)
        if (desubstituted != word) out.add(desubstituted)
        return out
    }

    private fun dedouble(word: String): String {
        val sb = StringBuilder(word.length)
        var last = '\u0000'
        for (c in word) {
            if (c == last && sb.isNotEmpty()) continue
            sb.append(c)
            last = c
        }
        return sb.toString()
    }

    /** The Arabizi digits, mapped the way people type them. */
    private fun desubstitute(word: String): String {
        if (word.none { it in "0123456789" }) return word
        val map = mapOf(
            '3' to 'e', '4' to 'a', '1' to 'i', '0' to 'o', '5' to 's', '7' to 't', '9' to 'g', '2' to 'z',
        )
        val sb = StringBuilder(word.length)
        for (c in word) sb.append(map[c] ?: c)
        return sb.toString()
    }
}
