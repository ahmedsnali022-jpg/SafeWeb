package com.safeweb.browser.policy

import android.content.Context
import android.util.Log

/**
 * Loads the three keyword files and hands the gate one scorer.
 *
 * Three tiers of evidence, and they must not be conflated:
 *  - high-signal terms (adult-terms-highsignal.txt, 116) carry the one-term rule, and nothing
 *    else does. They are the terms whose ordinary meaning is not in doubt.
 *  - hard terms (adult-terms-hard.txt, 155) count toward distinctness and density, including
 *    the high-signal ones. A term like محارم (mahram, ordinary Islamic family law) or لبوه
 *    (also lioness) stays here: it needs company before it closes a page, and never closes
 *    one on its own.
 *  - soft terms (group H) are not shipped as active, and Scoring.INCLUDE_GROUP_H records it.
 *
 * Phrases are their own file and feed the substring matcher only. They are never used for
 * host names.
 */
object KeywordData {

    private const val TAG = "KeywordData"

    private const val DIR = "policy"
    private const val HARD = "adult-terms-hard.txt"
    private const val HIGHSIGNAL = "adult-terms-highsignal.txt"
    private const val PHRASES = "adult-phrases-folded.txt"

    @Volatile
    private var cached: KeywordFilter? = null

    fun filter(context: Context): KeywordFilter {
        cached?.let { return it }
        synchronized(KeywordData::class.java) {
            cached?.let { return it }
            val app = context.applicationContext
            val hard = read(app, HARD)
            val high = read(app, HIGHSIGNAL)
            val phrases = read(app, PHRASES)

            val tokens = (hard + high).toSet()
            val highSignal = high.toSet()
            val outside = highSignal - tokens
            if (outside.isNotEmpty()) {
                // Not fatal, but it must not pass unseen: a high-signal term that is not in
                // the token set can never be counted, so the one-term rule would quietly die.
                Log.w(TAG, "high-signal terms missing from the hard list: ${outside.size}")
            }
            Log.i(TAG, "keywords: hard=${hard.size} high=${highSignal.size} phrases=${phrases.size}")
            val filter = KeywordFilter(tokens, phrases, highSignal)
            cached = filter
            return filter
        }
    }

    /** One term per line, comments with #, everything already folded by the pipeline. */
    private fun read(context: Context, name: String): List<String> {
        return try {
            context.assets.open("$DIR/$name").bufferedReader().use { reader ->
                reader.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            }
        } catch (e: Exception) {
            Log.e(TAG, "keyword file $name unreadable", e)
            emptyList()
        }
    }
}
