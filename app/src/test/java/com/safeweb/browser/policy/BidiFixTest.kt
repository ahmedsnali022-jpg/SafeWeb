package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Test

/** Direction detection: the cases mixed Arabic/English pages actually produce. */
class BidiFixTest {

    @Test
    fun arabicParagraphIsRtl() {
        assertEquals(
            BidiFix.Direction.RTL,
            BidiFix.detect("هذا نص عربي طويل يشرح الفكرة بالتفصيل"),
        )
    }

    @Test
    fun englishParagraphIsLtr() {
        assertEquals(
            BidiFix.Direction.LTR,
            BidiFix.detect("This is a long English paragraph explaining the idea"),
        )
    }

    @Test
    fun mixedStartingWithEnglishWordStillRtlWhenArabicDominates() {
        assertEquals(
            BidiFix.Direction.RTL,
            BidiFix.detect("ChatGPT هو نموذج ذكاء اصطناعي يرد على الأسئلة بالعربية"),
        )
    }

    @Test
    fun englishWithOneArabicWordStaysLtr() {
        assertEquals(
            BidiFix.Direction.LTR,
            BidiFix.detect("The Arabic word for peace is سلام and it is used in greetings everywhere"),
        )
    }

    @Test
    fun numbersAndPunctuationAloneAreNeutral() {
        assertEquals(BidiFix.Direction.NEUTRAL, BidiFix.detect("12345 ... (2026)"))
        assertEquals(BidiFix.Direction.NEUTRAL, BidiFix.detect(""))
    }

    @Test
    fun composerFollowsFirstStrongCharacter() {
        assertEquals(BidiFix.Direction.RTL, BidiFix.composerDirection("  مرحبا hello"))
        assertEquals(BidiFix.Direction.LTR, BidiFix.composerDirection("123 hello مرحبا"))
        assertEquals(BidiFix.Direction.NEUTRAL, BidiFix.composerDirection("123 ..."))
    }
}
