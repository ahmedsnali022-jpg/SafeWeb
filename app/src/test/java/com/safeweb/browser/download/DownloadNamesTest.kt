package com.safeweb.browser.download

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The name he saw in the list was "PG_M.S.W._Social%20Work_....pdf": the percent codes were never
 * decoded, so the file on disk carried them too. These are the cases that decoding has to get
 * right, and the cases where trusting the server's name would be dangerous.
 */
class DownloadNamesTest {

    @Test
    fun decodesThePercentCodesHeSaw() {
        assertEquals(
            "PG_M.S.W._Social Work_ chapter 3.pdf",
            DownloadNames.decode("PG_M.S.W._Social%20Work_%20chapter%203.pdf"),
        )
    }

    @Test
    fun decodesTwiceEncodedNames() {
        assertEquals("report final.pdf", DownloadNames.decode("report%2520final.pdf"))
    }

    @Test
    fun decodesUtf8Names() {
        assertEquals("تقرير المدرسة.pdf", DownloadNames.decode("%D8%AA%D9%82%D8%B1%D9%8A%D8%B1%20%D8%A7%D9%84%D9%85%D8%AF%D8%B1%D8%B3%D8%A9.pdf"))
    }

    @Test
    fun neverLetsANameEscapeTheFolder() {
        val name = DownloadNames.decode("..%2F..%2Fdata%2Fsecret.db")
        assertEquals(false, name.contains("/"))
        assertEquals(false, name.contains("\\"))
        assertEquals(".._.._data_secret.db", name)
    }

    @Test
    fun keepsTheExtensionWhenTheNameIsLong() {
        val long = "a".repeat(400) + ".pdf"
        val name = DownloadNames.decode(long)
        assertEquals(true, name.length <= 180)
        assertEquals(true, name.endsWith(".pdf"))
    }

    @Test
    fun anEmptyNameStillProducesAFile() {
        assertEquals("download", DownloadNames.decode(""))
        assertEquals("download", DownloadNames.decode("%20%20"))
    }

    @Test
    fun aPlainNameIsLeftAlone() {
        assertEquals("school work.pdf", DownloadNames.decode("school work.pdf"))
    }
}
