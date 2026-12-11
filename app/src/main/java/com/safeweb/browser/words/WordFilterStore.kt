package com.safeweb.browser.words

import android.content.Context
import com.cookiegames.smartcookie.preference.UserPreferences

/**
 * Keeps one parsed [WordFilter] around and rebuilds it only when the settings behind it change.
 *
 * The bundled list lives in assets/words/adult-keywords.txt. Group H is the medium-confidence
 * group and is off unless the user turns it on.
 */
object WordFilterStore {

    private const val ASSET = "words/adult-keywords.txt"
    private const val ASSET_INTL_HARD = "words/adult-keywords-intl-hard.txt"
    private const val ASSET_INTL_SOFT = "words/adult-keywords-intl-soft.txt"

    @Volatile
    private var cached: WordFilter? = null

    @Volatile
    private var cacheKey: String? = null

    fun filter(context: Context, preferences: UserPreferences): WordFilter {
        val medium = preferences.wordFilterMedium
        val custom = preferences.wordFilterCustom
        val key = "$medium|$custom"
        cached?.let { if (cacheKey == key) return it }
        return synchronized(this) {
            cached?.let { if (cacheKey == key) return it }
            val listText = runCatching {
                context.assets.open(ASSET).bufferedReader().use { it.readText() }
            }.getOrDefault("")
            val intlHard = runCatching {
                context.assets.open(ASSET_INTL_HARD).bufferedReader().use { it.readText() }
            }.getOrDefault("")
            val intlSoft = runCatching {
                context.assets.open(ASSET_INTL_SOFT).bufferedReader().use { it.readText() }
            }.getOrDefault("")
            val built = WordFilter.build(listText, medium, custom, intlHard, intlSoft)
            cached = built
            cacheKey = key
            built
        }
    }

    fun reset() {
        synchronized(this) {
            cached = null
            cacheKey = null
        }
    }
}
