package com.safeweb.browser.policy

import java.util.Locale

/**
 * The medical and education families, admitted by name, and only through the cover.
 *
 * His decision, 2026-12-12: a real exam-prep site such as usmlepreps.com will never appear on
 * an official registry, so a registry-only list blocks it forever. The name is the only signal
 * left, and a name is content the site controls, which is exactly why this rule does not open
 * anything by itself: a hit here only means the page is allowed to load *behind the cover* so
 * the inspector can judge it. A clean page is revealed, a page that defines a framework global
 * or has the shape of a shell is closed before it is ever shown.
 *
 * The measured cost of the relaxation, from the 2026-12-12 sweep: of 252 proxy deployments that
 * named themselves with one of these words, 172 would reach the cover. The cover, not this
 * rule, is what stops them.
 */
object NameAdmitRule {

    /** Medicine. Five characters or more, so a stray two-letter fragment cannot match. */
    private val MEDICAL = setOf(
        "usmle", "medical", "medicine", "nurse", "nursing", "anatomy", "pharma", "pharmacy",
        "physician", "clinic", "clinical", "dental", "dentistry", "radiolog", "surgery",
        "surgical", "pediatric", "cardio", "oncology", "pathology", "pharmacolog", "medschool",
        "medstudent", "medico", "mbbs", "mcat", "nclex", "plab",
    )

    /** Education. */
    private val EDUCATION = setOf(
        "exam", "exams", "prep", "study", "learn", "learning", "school", "math", "maths",
        "academy", "tutor", "tutoring", "homework", "class", "classes", "course", "courses",
        "college", "university", "student", "students", "teacher", "teachers", "lesson",
        "lessons", "quiz", "revision", "pastpaper", "pastpapers", "syllabus", "curriculum",
        "kindergarten", "preschool", "kindy",
    )

    /**
     * Four letters, and still unambiguous inside a longer label. `math` has to be here or
     * mathgenius never matches. `med` and `exam` deliberately are not: they fuse into media,
     * medium, medley and, in the case that caught this in CI, example.
     */
    private val SHORT_FUSABLE = setOf("math", "prep", "quiz")

    /** The word that admitted this host, or null. */
    fun hit(host: String): String? {
        val h = host.lowercase(Locale.US).trimEnd('.')
        if (h.isEmpty()) return null
        // Each label is read on its own, and a label is split on its own punctuation, so
        // `usmle-prep.com` reads as two words and `sussex.com` never reads as `sex`.
        for (label in h.split('.')) {
            if (label.isEmpty()) continue
            for (word in label.split('-', '_')) {
                if (word in MEDICAL || word in EDUCATION) return word
            }
            // A word fused into a longer label, which is how these sites usually name
            // themselves: usmlepreps, mathgenius, nursetutor. Five letters is the general rule
            // because a shorter fragment fuses into ordinary words; the four-letter ones below
            // are distinctive enough to be read inside a label.
            for (word in MEDICAL) if (word.length >= 5 && label.contains(word)) return word
            for (word in EDUCATION) if (word.length >= 5 && label.contains(word)) return word
            for (word in SHORT_FUSABLE) if (label.contains(word)) return word
        }
        return null
    }
}
