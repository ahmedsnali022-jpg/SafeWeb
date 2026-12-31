package com.safeweb.browser.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The guard script's shape, pinned without a WebView: the seed is the only thing that
 * changes between sessions, the protections that were promised are present, and the
 * surfaces that were deliberately left truthful stay untouched — a later edit that
 * starts faking the timezone or writing into live audio samples should fail here first
 * and be argued about, not shipped quietly.
 */
class FingerprintGuardTest {

    @Test
    fun theSeedIsSubstitutedAndIsTheOnlyDifference() {
        val one = FingerprintGuard.script(123456789L)
        val two = FingerprintGuard.script(-987654321L)
        assertTrue(one.contains("var SEED = 123456789;"))
        assertTrue(two.contains("var SEED = -987654321;"))
        assertEquals(
            one.replace("123456789", "SEED"),
            two.replace("-987654321", "SEED"),
        )
        assertFalse(one.contains("__SAFEWEB_FP_SEED__"))
    }

    @Test
    fun thePromisedSurfacesAreGuarded() {
        val script = FingerprintGuard.script(1L)
        // Canvas readbacks and font-measurement rounding.
        assertTrue(script.contains("getImageData"))
        assertTrue(script.contains("toDataURL"))
        assertTrue(script.contains("toBlob"))
        assertTrue(script.contains("measureText"))
        // WebGL identity and readback.
        assertTrue(script.contains("37445"))
        assertTrue(script.contains("37446"))
        assertTrue(script.contains("webgl_debug_renderer_info"))
        assertTrue(script.contains("readPixels"))
        // Audio analyser readbacks.
        assertTrue(script.contains("getFloatFrequencyData"))
        assertTrue(script.contains("getByteTimeDomainData"))
        // Navigator normalization and reduced client hints.
        assertTrue(script.contains("hardwareConcurrency"))
        assertTrue(script.contains("deviceMemory"))
        assertTrue(script.contains("getHighEntropyValues"))
        assertTrue(script.contains("getBattery"))
    }

    @Test
    fun theTruthfulSurfacesStayTruthful() {
        val script = FingerprintGuard.script(1L)
        // Live audio samples are never written into.
        assertFalse(script.contains("getChannelData"))
        // Timezone, language and screen size are laid out and scheduled from.
        assertFalse(script.contains("timeZone"))
        assertFalse(script.contains("getTimezoneOffset"))
        assertFalse(script.contains("'language'"))
        assertFalse(script.contains("availWidth"))
        // The guard has no network or storage reach of its own.
        assertFalse(script.contains("fetch("))
        assertFalse(script.contains("localStorage"))
        assertFalse(script.contains("document.cookie"))
    }

    @Test
    fun theScriptIsIdempotentAndSelfGuarding() {
        val script = FingerprintGuard.script(1L)
        assertTrue(script.contains("__safewebPrivacyGuard"))
        assertTrue(script.trimStart().startsWith("(function () {"))
        assertTrue(script.trimEnd().endsWith("})();"))
    }
}
