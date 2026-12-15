package com.safeweb.browser.policy

import java.util.Locale

/**
 * A bait word in front of a domain that has nothing to do with it.
 *
 * He described the shape himself: the name feels like one thing stacked on top of another. A
 * proxy list cannot invent a domain every day, so it puts a word the filter is looking for in
 * front of whatever domain it has: education.lotossutra.at, help.linkeducationproject.org. The
 * word is not part of that domain's name, which is the whole tell.
 *
 * Why it sits with the permanent classes rather than with the soft ones: a bait label is the
 * shape he named as a hidden door, and the password he holds himself is only a speed bump at
 * the moment he is least able to refuse it. A legitimate site that trips this goes on the
 * allowlist in the next build, which is a worse outcome than the door being open, and that
 * trade was made deliberately.
 *
 * The allowlist, the essentials and the vetted namespaces are asked first, so classroom.google.com,
 * mail.google.com, learn.microsoft.com, help.github.com and education.gov.eg are never touched:
 * the word is either in the rest of the host or the host is already open. Only a bait label on
 * a domain nobody knows reaches this rule.
 */
object BaitWordRule {

    /**
     * The vocabulary these lists use. Built from the live corpus and from how the pages name
     * themselves, not from memory. Ordinary host prefixes (mail, docs, cdn, news, chat) are
     * deliberately absent: they are real subdomains on real sites and would cost pages for
     * nothing. help is in, because the corpus carries it in exactly this shape.
     */
    private val WORDS = setOf(
        "education", "learn", "learning", "school", "classroom", "study", "homework",
        "unblocked", "unblock", "proxy", "games", "game", "math", "science", "exams",
        "exam", "class", "teacher", "student", "courses", "academy", "library", "portal",
        "help",
    )

    /** The bait word, or null when the leftmost label is not one. */
    fun hit(host: String): String? {
        val h = host.lowercase(Locale.US).trimEnd('.')
        if (h.isEmpty()) return null
        val label = h.substringBefore('.')
        // A bare domain's leftmost label is its own name, not something stacked on top, and the
        // same is true of a two-label address like education.com. There has to be a domain
        // underneath the word for the word to be in front of anything.
        if (label == h) return null
        if (h.count { it == '.' } < 2) return null
        if (label !in WORDS) return null
        // The word has to be absent from the rest of the host, in any position: a domain that
        // calls itself something containing the word is not bait, it is the site's own name.
        val rest = h.removePrefix("$label.").replace('-', '.')
        val flat = rest.replace(".", "")
        if (rest.split('.').contains(label)) return null
        if (flat.contains(label)) return null
        return label
    }

    /**
     * The same word inside the registrable domain itself, which is the Fast & Sleek shape:
     * the front end is served from a domain whose own name carries the word, so the leftmost
     * label is innocent and the rule above never fires. A domain that is nothing but the word
     * (education.com, school.net) is left alone, because that is the site's own name and not
     * something stacked on top of anything.
     */
    fun hitRegistrable(host: String): String? {
        val h = host.lowercase(Locale.US).trimEnd('.')
        val labels = h.split('.')
        if (labels.size < 2) return null
        val name = labels.takeLast(2)
        if (labels.size == 2 && name.first() in WORDS) return null
        for (label in name) {
            for (token in label.split('-', '_')) {
                if (token in WORDS) return token
            }
        }
        return null
    }
}
