package com.safeweb.browser.download

/**
 * The check a finished download gets before anything opens it.
 *
 * A download is judged three ways at once, because each one alone is easy to lie about: the
 * extension in its name, the MIME type the server claimed, and the magic bytes at the start of
 * the file itself (with the zip entry names, so an APK is told apart from a plain zip by its
 * AndroidManifest.xml). A file that disagrees with itself — a ".pdf" that is really a program,
 * a "report.pdf.apk" double extension, an APK the server called a picture — is the disguise
 * this exists to catch, and it is warned about even when the settings toggle is off.
 *
 * Two tiers, deliberately. HIGH is anything that installs or runs native code (APK, exe, msi,
 * ELF, Mach-O, a disguised or mismatched file): opening it always asks first, and the toggle
 * cannot silence that. MEDIUM is a script or page type (sh, bat, ps1, js, jar, html...): it
 * asks while the toggle is on, which is the default, and the toggle may quiet only these.
 * Nothing here opens, blocks or deletes a file; it only says what was found, so the screen
 * can ask. It never weakens the domain policy: a blocked host's file never downloads at all.
 *
 * Pure logic with no Android types, so the byte fixtures in the unit tests are the whole
 * contract. Reading the head and tail of the real file is [DownloadSafetyGate]'s job.
 */
object DownloadSafety {

    /** The settings key, shared by the settings screen and the gate. Default on. */
    const val PREF_KEY = "download_safety_check"

    /** What the bytes at the start of the file say it is. */
    enum class Detected {
        APK, ZIP, PDF, PE, ELF, MACHO, DEX, OLE, SCRIPT, HTML, PNG, JPEG, GIF, UNKNOWN,
    }

    /** One reason the user is being asked. The screen turns each into a sentence. */
    enum class Finding {
        RISKY_EXTENSION,
        SCRIPT_EXTENSION,
        DOUBLE_EXTENSION,
        EXTENSION_MISMATCH,
        MIME_MISMATCH,
        RISKY_MIME,
        EXECUTABLE_CONTENT,
        APK_CONTENT,
        SCRIPT_CONTENT,
        HTML_CONTENT,
    }

    enum class Tier { NONE, MEDIUM, HIGH }

    data class Assessment(
        val extension: String,
        val innerExtension: String?,
        val detected: Detected,
        val findings: Set<Finding>,
        val tier: Tier,
    ) {
        /**
         * Whether opening must ask first. HIGH always asks: the toggle is a way to quiet the
         * routine script warnings, never a way to make an app, a program or a disguised file
         * open silently.
         */
        fun requiresConfirmation(checkEnabled: Boolean): Boolean =
            tier == Tier.HIGH || (checkEnabled && tier == Tier.MEDIUM)
    }

    /** Installs or runs native code. Opening one always asks. */
    private val HIGH_EXTENSIONS = setOf(
        "apk", "aab", "xapk", "apks", "exe", "msi", "scr", "com", "elf", "bin", "run",
        "appimage", "dmg", "pkg", "deb", "rpm", "dex", "class", "so", "dll", "sys", "ocx",
        "cpl", "lnk", "dylib",
    )

    /** A script, an interpreter file or a page: it can run commands in something else. */
    private val MEDIUM_EXTENSIONS = setOf(
        "bat", "cmd", "sh", "bash", "zsh", "fish", "ps1", "psm1", "js", "mjs", "cjs", "jse",
        "vbs", "vbe", "wsf", "wsh", "hta", "jar", "war", "reg", "url", "html", "htm", "xhtml",
        "svg", "php", "py", "pyw", "pl", "rb", "scpt", "msc", "gadget", "inf", "ins", "isp",
        "job", "pif", "application", "appref-ms", "xbap",
    )

    /** The innocent-looking half of a double extension: "report.pdf.apk", "photo.jpg.exe". */
    private val BENIGN_EXTENSIONS = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf", "txt",
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "mp3", "mp4", "m4a", "mov", "avi", "mkv",
        "zip", "rar", "7z", "gz", "tar", "epub", "csv",
    )

    /** MIME types that mean "this runs", whatever the name says. */
    private val RISKY_MIME = setOf(
        "application/vnd.android.package-archive",
        "application/x-msdownload",
        "application/x-msdos-program",
        "application/x-executable",
        "application/x-elf",
        "application/x-mach-binary",
        "application/x-sh",
        "application/x-shellscript",
        "text/x-shellscript",
        "text/javascript",
        "application/javascript",
        "application/ecmascript",
        "application/x-java-archive",
        "application/x-msi",
        "text/html",
        "application/xhtml+xml",
    )

    private val APK_MIME = "application/vnd.android.package-archive"

    /**
     * Judges one downloaded file. [head] is its first bytes (empty when they could not be
     * read, which is treated as unknown rather than as a mismatch), [zipEntryNames] the entry
     * names found in it when it is a zip, and [mime] what the server claimed.
     */
    fun assess(
        fileName: String,
        mime: String?,
        head: ByteArray,
        zipEntryNames: List<String> = emptyList(),
    ): Assessment {
        val extensions = extensionsOf(fileName)
        val extension = extensions.lastOrNull().orEmpty()
        val inner = if (extensions.size >= 2) extensions[extensions.size - 2] else null
        val detected = detect(head, zipEntryNames)
        val findings = LinkedHashSet<Finding>()

        if (extension in HIGH_EXTENSIONS) findings.add(Finding.RISKY_EXTENSION)
        if (extension in MEDIUM_EXTENSIONS) findings.add(Finding.SCRIPT_EXTENSION)

        // A double extension is a disguise when one half looks harmless and the other runs,
        // in either order: "report.pdf.apk" hides the app, "setup.apk.pdf" hides it the other
        // way. "archive.tar.gz" is neither half risky, so it is left alone.
        if (inner != null &&
            ((inner in BENIGN_EXTENSIONS && isRisky(extension)) ||
                (isRisky(inner) && extension in BENIGN_EXTENSIONS))
        ) {
            findings.add(Finding.DOUBLE_EXTENSION)
        }

        when (detected) {
            Detected.APK -> findings.add(Finding.APK_CONTENT)
            Detected.PE, Detected.ELF, Detected.MACHO, Detected.DEX ->
                findings.add(Finding.EXECUTABLE_CONTENT)
            Detected.SCRIPT -> findings.add(Finding.SCRIPT_CONTENT)
            Detected.HTML -> findings.add(Finding.HTML_CONTENT)
            else -> Unit
        }

        if (extensionMismatch(extension, detected, head.isNotEmpty())) {
            findings.add(Finding.EXTENSION_MISMATCH)
        }
        if (mimeMismatch(extension, mime, detected)) {
            findings.add(Finding.MIME_MISMATCH)
        }
        val cleanMime = cleanMime(mime)
        if (cleanMime in RISKY_MIME && !isRisky(extension)) {
            findings.add(Finding.RISKY_MIME)
        }

        val tier = when {
            extension in HIGH_EXTENSIONS ||
                detected == Detected.APK || detected == Detected.PE ||
                detected == Detected.ELF || detected == Detected.MACHO ||
                detected == Detected.DEX ||
                Finding.DOUBLE_EXTENSION in findings ||
                Finding.EXTENSION_MISMATCH in findings ||
                Finding.MIME_MISMATCH in findings -> Tier.HIGH
            extension in MEDIUM_EXTENSIONS ||
                detected == Detected.SCRIPT || detected == Detected.HTML ||
                Finding.RISKY_MIME in findings -> Tier.MEDIUM
            else -> Tier.NONE
        }
        return Assessment(extension, inner, detected, findings, tier)
    }

    fun isRisky(extension: String): Boolean =
        extension in HIGH_EXTENSIONS || extension in MEDIUM_EXTENSIONS

    /** Every extension in the name, lowercased: "report.PDF.apk" is [pdf, apk]. */
    fun extensionsOf(fileName: String): List<String> {
        val name = fileName.substringAfterLast('/').substringAfterLast('\\').trim()
        val parts = name.split('.')
        if (parts.size < 2) return emptyList()
        // A leading dot is a hidden file, not an extension: ".apk" has no name before it, so
        // its one part after the dot still counts as the extension it claims to be.
        return parts.drop(1)
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() || c == '-' } }
    }

    fun extensionOf(fileName: String): String = extensionsOf(fileName).lastOrNull().orEmpty()

    /** The host a download came from, for the warning, or null when the URL has none. */
    fun sourceHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val afterScheme = url.substringAfter("://", "")
        if (afterScheme.isEmpty()) return null
        val authority = afterScheme.takeWhile { it != '/' && it != '?' && it != '#' }
        val hostPort = authority.substringAfterLast('@')
        val host = if (hostPort.startsWith("[")) {
            hostPort.substringBefore(']').removePrefix("[")
        } else {
            hostPort.substringBefore(':')
        }
        return host.trim().lowercase().trimEnd('.').takeIf { it.isNotEmpty() }
    }

    /**
     * Whether [bytes] contain a zip entry called [entryName]. The gate reads the tail of the
     * file, where the zip central directory lists every entry name, so this finds
     * AndroidManifest.xml without unpacking a whole APK to look for it.
     */
    fun containsEntryName(bytes: ByteArray, entryName: String): Boolean {
        val needle = entryName.toByteArray(Charsets.US_ASCII)
        if (needle.isEmpty() || bytes.size < needle.size) return false
        outer@ for (start in 0..bytes.size - needle.size) {
            for (offset in needle.indices) {
                if (bytes[start + offset] != needle[offset]) continue@outer
            }
            return true
        }
        return false
    }

    /** What the magic bytes say, with the zip entries settling APK against plain zip. */
    fun detect(head: ByteArray, zipEntryNames: List<String> = emptyList()): Detected {
        if (head.isEmpty()) return Detected.UNKNOWN
        if (startsWith(head, 0x50, 0x4B, 0x03, 0x04) ||
            startsWith(head, 0x50, 0x4B, 0x05, 0x06) ||
            startsWith(head, 0x50, 0x4B, 0x07, 0x08)
        ) {
            val apk = zipEntryNames.any {
                it == "AndroidManifest.xml" || it.endsWith("/AndroidManifest.xml")
            }
            return if (apk) Detected.APK else Detected.ZIP
        }
        if (startsWithText(head, "%PDF-")) return Detected.PDF
        if (startsWith(head, 0x4D, 0x5A)) return Detected.PE // "MZ"
        if (startsWith(head, 0x7F, 0x45, 0x4C, 0x46)) return Detected.ELF
        if (startsWith(head, 0xFE, 0xED, 0xFA, 0xCE) ||
            startsWith(head, 0xFE, 0xED, 0xFA, 0xCF) ||
            startsWith(head, 0xCE, 0xFA, 0xED, 0xFE) ||
            startsWith(head, 0xCF, 0xFA, 0xED, 0xFE) ||
            startsWith(head, 0xCA, 0xFE, 0xBA, 0xBE) // Mach-O fat, or a Java class: both run
        ) {
            return Detected.MACHO
        }
        if (startsWithText(head, "dex\n")) return Detected.DEX
        if (startsWith(head, 0xD0, 0xCF, 0x11, 0xE0)) return Detected.OLE
        if (startsWith(head, 0x89, 0x50, 0x4E, 0x47)) return Detected.PNG
        if (startsWith(head, 0xFF, 0xD8, 0xFF)) return Detected.JPEG
        if (startsWithText(head, "GIF8")) return Detected.GIF

        // Text formats have no magic number, so only their unmistakable openings count. A
        // script that does not open one of these ways is caught by its extension instead.
        val text = head.decodeToString().trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val lower = text.lowercase()
        if (text.startsWith("#!") || lower.startsWith("<?php") || lower.startsWith("<script")) {
            return Detected.SCRIPT
        }
        if (lower.startsWith("<!doctype html") || lower.startsWith("<html")) {
            return Detected.HTML
        }
        return Detected.UNKNOWN
    }

    private fun extensionMismatch(
        extension: String,
        detected: Detected,
        headKnown: Boolean,
    ): Boolean {
        if (!headKnown || detected == Detected.UNKNOWN) {
            // The one claim that can be judged with no known magic: an APK or a zip that is
            // not a zip at all. Unknown text in a .sh is ordinary, so scripts pass here.
            return headKnown && extension in setOf("apk", "aab", "xapk", "apks", "zip", "jar")
        }
        // Runnable content under a name that does not admit to it.
        val admits = when (detected) {
            Detected.APK -> extension in setOf("apk", "aab", "xapk", "apks")
            Detected.PE -> extension in setOf("exe", "scr", "dll", "sys", "ocx", "cpl", "com")
            Detected.ELF -> extension in setOf("elf", "so", "bin", "run", "appimage")
            Detected.MACHO -> extension in setOf("dylib", "bin", "run", "class")
            Detected.DEX -> extension == "dex"
            Detected.SCRIPT, Detected.HTML -> extension in MEDIUM_EXTENSIONS ||
                extension == "txt" || extension.isEmpty()
            else -> true
        }
        if (!admits) return true
        // A strong claim in the name that the bytes contradict.
        return when (extension) {
            "pdf" -> detected != Detected.PDF
            "png" -> detected != Detected.PNG
            "jpg", "jpeg" -> detected != Detected.JPEG
            "gif" -> detected != Detected.GIF
            "apk", "aab", "xapk", "apks", "zip", "jar", "war", "docx", "xlsx", "pptx",
            "odt", "ods", "odp", "epub" -> detected != Detected.ZIP && detected != Detected.APK
            "exe", "scr", "dll", "sys", "ocx", "cpl" -> detected != Detected.PE
            "msi", "doc", "xls", "ppt" -> detected != Detected.OLE && detected != Detected.ZIP
            "elf", "so", "appimage" -> detected != Detected.ELF
            else -> false
        }
    }

    private fun mimeMismatch(extension: String, mime: String?, detected: Detected): Boolean {
        val clean = cleanMime(mime)
        if (clean.isEmpty() || clean == "application/octet-stream") return false
        // The server said "app" and the name says something else, or the other way round.
        if (clean == APK_MIME && extension !in setOf("apk", "aab", "xapk", "apks")) return true
        if (extension == "apk" && clean != APK_MIME && clean !in RISKY_MIME) return true
        // The server claimed a document or a picture and the bytes run code.
        val claimedHarmless = clean == "application/pdf" || clean.startsWith("image/") ||
            clean.startsWith("audio/") || clean.startsWith("video/") ||
            clean == "text/plain"
        if (claimedHarmless && detected in setOf(
                Detected.APK, Detected.PE, Detected.ELF, Detected.MACHO, Detected.DEX,
                Detected.SCRIPT, Detected.HTML,
            )
        ) {
            return true
        }
        // The server claimed a document and the name admits to a program.
        if ((clean == "application/pdf" || clean.startsWith("image/")) &&
            extension in HIGH_EXTENSIONS
        ) {
            return true
        }
        return false
    }

    private fun cleanMime(mime: String?): String =
        mime.orEmpty().substringBefore(';').trim().lowercase()

    private fun startsWith(head: ByteArray, vararg bytes: Int): Boolean {
        if (head.size < bytes.size) return false
        for (index in bytes.indices) {
            if ((head[index].toInt() and 0xFF) != bytes[index]) return false
        }
        return true
    }

    private fun startsWithText(head: ByteArray, text: String): Boolean =
        startsWith(head, *text.map { it.code }.toIntArray())
}
