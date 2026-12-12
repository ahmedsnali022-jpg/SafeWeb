package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The ten object-storage addresses from the live corpus, plus the shapes that must not be
 * touched. The rule only names the endpoint; the caller blocks a main-frame navigation to it
 * when the response is a page, so an asset or a download from the same bucket still works.
 */
class ObjectStorageRuleTest {

    private val corpus = listOf(
        "s3.amazonaws.com",
        "s3.us-east-1.amazonaws.com",
        "s3.us-east-2.amazonaws.com",
        "s3.dualstack.us-east-1.amazonaws.com",
        "bullmwah.s3.amazonaws.com",
        "bullmwah.s3.us-east-1.amazonaws.com",
        "bullmwah.s3.dualstack.us-east-1.amazonaws.com",
        "bullproxmwah.s3.amazonaws.com",
        "bullproxmwah.s3.us-east-1.amazonaws.com",
        "bullproxmwah.s3.dualstack.us-east-1.amazonaws.com",
    )

    private val otherProviders = listOf(
        "storage.googleapis.com",
        "mybucket.storage.googleapis.com",
        "myaccount.blob.core.windows.net",
        "mybucket.r2.cloudflarestorage.com",
        "mybucket.fra1.digitaloceanspaces.com",
        "mybucket.s3.eu-central-1.wasabisys.com",
        "mybucket.backblazeb2.com",
    )

    /** Every one of these is a web page or an API, not a bucket, and none may be closed. */
    private val notStorage = listOf(
        "google.com",
        "aws.amazon.com",
        "docs.aws.amazon.com",
        "ec2.amazonaws.com",
        "s3.console.aws.amazon.com",
        "cloudfront.amazonaws.com",
        "www.youtube.com",
        "scontent.xx.fbcdn.net",
        "cdn.jsdelivr.net",
        "storage.cloud.google.com",
        "portal.azure.com",
        "myaccount.blob.example.com",
    )

    @Test
    fun theCorpusIsNamed() {
        for (host in corpus) assertNotNull(host, ObjectStorageRule.hit(host))
    }

    @Test
    fun theOtherProvidersAreNamed() {
        for (host in otherProviders) assertNotNull(host, ObjectStorageRule.hit(host))
    }

    @Test
    fun ordinaryHostsAreNotObjectStorage() {
        for (host in notStorage) assertNull(host, ObjectStorageRule.hit(host))
    }

    @Test
    fun aBucketIsToldApartFromABareEndpoint() {
        assertEquals("Amazon S3 bucket", ObjectStorageRule.hit("bullmwah.s3.amazonaws.com"))
        assertEquals("Amazon S3", ObjectStorageRule.hit("s3.us-east-1.amazonaws.com"))
        assertEquals("Amazon S3", ObjectStorageRule.hit("s3.dualstack.us-east-1.amazonaws.com"))
    }
}
