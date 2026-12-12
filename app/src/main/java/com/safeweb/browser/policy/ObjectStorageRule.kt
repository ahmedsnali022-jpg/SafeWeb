package com.safeweb.browser.policy

import java.util.Locale

/**
 * Static object storage: a bucket is not a website.
 *
 * The proxy in his corpus is a static site in an Amazon S3 bucket, ten addresses of it, in
 * both the path style and the virtual-host style. The popularity list will carry
 * amazonaws.com, so under default deny those addresses would open. This rule names the shape
 * of the endpoint instead of the provider's brand.
 *
 * What it answers: is this host an object-storage endpoint, or a bucket on one? It says
 * nothing about the request. The caller decides, and the caller's rule is main frame only and
 * only when the response is a web page, so a picture, script, font or video on the same
 * bucket keeps loading and a download link still downloads. That is what keeps a real site
 * from breaking: most of the web keeps its assets in a bucket somewhere.
 *
 * What it cannot tell you: whether the object served is a page or a file. That is a property
 * of the response, not of the address, which is why this returns a name and not a verdict.
 */
object ObjectStorageRule {

    /**
     * The bare endpoints. A page is never served from these on purpose: they are the
     * API surface, and in the path style the bucket name is the first path segment.
     */
    private val ENDPOINTS = setOf(
        "s3.amazonaws.com",
        "s3-external-1.amazonaws.com",
        "storage.googleapis.com",
        "blob.core.windows.net",
        "r2.cloudflarestorage.com",
        "digitaloceanspaces.com",
        "wasabisys.com",
        "backblazeb2.com",
        "linodeobjects.com",
        "scw.cloud",
    )

    /** Suffixes where a label in front of the suffix is a bucket, not a service name. */
    private val BUCKET_SUFFIXES = listOf(
        ".s3.amazonaws.com",
        ".storage.googleapis.com",
        ".blob.core.windows.net",
        ".r2.cloudflarestorage.com",
        ".digitaloceanspaces.com",
        ".wasabisys.com",
        ".backblazeb2.com",
        ".linodeobjects.com",
    )

    private val REGION = Regex("^[a-z]{2}(-[a-z]+)+-[0-9]+$")

    /** The provider, or null when this host is not object storage. */
    fun hit(host: String): String? {
        val h = host.lowercase(Locale.US).trimEnd('.')
        if (h.isEmpty()) return null
        if (h in ENDPOINTS) return provider(h)

        // Amazon: <bucket>.s3.amazonaws.com, <bucket>.s3.<region>.amazonaws.com,
        // <bucket>.s3.dualstack.<region>.amazonaws.com, and the bare endpoint forms
        // s3.<region>.amazonaws.com and s3.dualstack.<region>.amazonaws.com.
        if (h.endsWith(".amazonaws.com")) {
            val labels = h.removeSuffix(".amazonaws.com").split('.')
            val s3 = labels.indexOf("s3")
            if (s3 < 0) return null
            val rest = labels.drop(s3 + 1)
            val bare = s3 == 0 && rest.all { it == "dualstack" || REGION.matches(it) }
            return if (bare) "Amazon S3" else "Amazon S3 bucket"
        }
        for (suffix in BUCKET_SUFFIXES) {
            if (h.endsWith(suffix) && h.length > suffix.length) {
                return provider(h.removeSuffix(suffix))
            }
        }
        return null
    }

    private fun provider(host: String): String = when {
        host.contains("amazonaws") -> "Amazon S3 bucket"
        host.contains("googleapis") -> "Google Cloud Storage bucket"
        host.contains("blob.core.windows.net") -> "Azure blob bucket"
        host.contains("r2.cloudflarestorage") -> "Cloudflare R2 bucket"
        host.contains("digitaloceanspaces") -> "DigitalOcean Spaces bucket"
        host.contains("wasabisys") -> "Wasabi bucket"
        host.contains("backblazeb2") -> "Backblaze bucket"
        host.contains("linodeobjects") -> "Linode bucket"
        else -> "object storage bucket"
    }
}
