package com.safeweb.browser.policy

import android.content.Context
import android.util.Log
import org.json.JSONArray
import java.io.File
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Words he added himself, and cannot remove.
 *
 * Same threat model and the same mechanism as the lock state: written to app-private storage
 * and mirrored into the app's media directories (Android/media/<pkg>), which survive
 * Settings > Clear storage. Each file is `<hmac-hex>\n<json>`. A file whose signature does
 * not verify is not used, and the fact is recorded so the app can say the list was tampered
 * with rather than quietly starting empty and letting a cleared word come back to life.
 *
 * What is stored is the folded form, never what he typed, so a term matches page text that
 * has been through the same fold. A folded entry with a space in it is a phrase and goes to
 * the phrase list; everything else is a token. He is never asked which.
 *
 * There is no removal path in this class. That is deliberate: it is the point of the feature.
 */
class UserTermList private constructor(private val context: Context) {

    class AddResult(val folded: String, val isPhrase: Boolean, val alreadyThere: Boolean)

    private val tokens = LinkedHashSet<String>()
    private val phrases = LinkedHashSet<String>()

    @Volatile
    var tampered: Boolean = false
        private set

    @Synchronized
    fun load() {
        tokens.clear()
        phrases.clear()
        var sawBad = false
        var loadedAny = false
        for (file in files()) {
            if (!file.isFile) continue
            val parsed = readFile(file) ?: run { sawBad = true; null } ?: continue
            if (loadedAny) continue
            tokens.addAll(parsed.first)
            phrases.addAll(parsed.second)
            loadedAny = true
        }
        tampered = sawBad
        if (sawBad) Log.w(TAG, "a user term file failed its signature and was ignored")
        // A missing mirror with an intact private copy is not an error: rewrite it.
        if (loadedAny && files().any { !it.isFile }) persist()
    }

    fun tokens(): Set<String> = synchronized(this) { load(); tokens.toSet() }

    fun phrases(): List<String> = synchronized(this) { load(); phrases.toList() }

    fun count(): Int = synchronized(this) { load(); tokens.size + phrases.size }

    /** Folds what he typed, then routes it by shape. Folding happens here, once. */
    @Synchronized
    fun add(typed: String): AddResult? {
        load()
        val folded = Fold.fold(typed)
        if (folded.isEmpty()) return null
        val isPhrase = folded.contains(' ')
        val added = if (isPhrase) phrases.add(folded) else tokens.add(folded)
        if (added) persist()
        return AddResult(folded, isPhrase, !added)
    }

    private fun readFile(file: File): Pair<List<String>, List<String>>? {
        return try {
            val text = file.readText()
            val split = text.indexOf('\n')
            if (split <= 0) return null
            val sig = text.substring(0, split)
            val payload = text.substring(split + 1)
            if (sig != sign(payload)) return null
            val json = JSONArray(payload)
            val t = ArrayList<String>()
            val p = ArrayList<String>()
            for (i in 0 until json.length()) {
                val term = json.optString(i, "").trim()
                if (term.isEmpty()) continue
                if (term.contains(' ')) p.add(term) else t.add(term)
            }
            t to p
        } catch (e: Exception) {
            Log.w(TAG, "user term file unreadable: ${e.message}")
            null
        }
    }

    private fun persist() {
        val all = ArrayList<String>(tokens.size + phrases.size)
        all.addAll(tokens)
        all.addAll(phrases)
        val payload = JSONArray(all).toString()
        val signed = sign(payload) + "\n" + payload
        for (file in files()) {
            try {
                file.parentFile?.mkdirs()
                val temp = File(file.parentFile, file.name + ".tmp")
                temp.writeText(signed)
                if (file.exists()) file.delete()
                if (!temp.renameTo(file)) throw java.io.IOException("rename failed")
            } catch (e: Exception) {
                Log.w(TAG, "cannot write user terms to ${file.absolutePath}: ${e.message}")
            }
        }
        StateVault.requestSave(context)
    }

    private fun files(): List<File> {
        val out = mutableListOf(File(context.filesDir, FILE_NAME))
        context.getExternalMediaDirs()?.forEach { dir ->
            if (dir != null) out.add(File(dir, FILE_NAME))
        }
        return out
    }

    companion object {
        private const val TAG = "UserTermList"
        private const val FILE_NAME = "safeweb-user-terms.json"
        private const val HMAC_KEY = "safeweb-user-terms-v1-3b7d91e5c2a8"

        @Volatile
        private var instance: UserTermList? = null

        fun get(context: Context): UserTermList {
            instance?.let { return it }
            synchronized(UserTermList::class.java) {
                instance?.let { return it }
                return UserTermList(context.applicationContext).also {
                    it.load()
                    instance = it
                }
            }
        }

        private fun sign(payload: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(HMAC_KEY.toByteArray(), "HmacSHA256"))
            return mac.doFinal(payload.toByteArray()).joinToString("") { "%02x".format(it) }
        }
    }
}
