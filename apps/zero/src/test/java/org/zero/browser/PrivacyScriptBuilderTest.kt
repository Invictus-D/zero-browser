package org.zero.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyScriptBuilderTest {

    @Test
    fun emptyPolicyProducesEmptyScript() {
        val script = PrivacyScriptBuilder.build(
            PrivacyProtectionPolicy(
                gpcEnabled = false,
                dntEnabled = false,
                referrerProtectionEnabled = false,
                fingerprintingReductionEnabled = false,
                maskTimezoneEnabled = false,
                standardizeLanguageEnabled = false,
                webRtcMode = WebRtcPrivacyPolicy.MODE_ALLOW,
                blockDnsPrefetchInDom = false
            )
        )
        assertEquals("", script)
    }

    @Test
    fun defaultPolicyCoversAllAntiFingerprintingAndPrivacyApis() {
        val script = PrivacyScriptBuilder.build(PrivacyProtectionPolicy())

        // Signals & network hints
        assertTrue(script.contains("globalPrivacyControl"))
        assertTrue(script.contains("doNotTrack"))
        assertTrue(script.contains("strict-origin-when-cross-origin"))
        assertTrue(script.contains("dns-prefetch"))
        assertFalse(script.contains("new MutationObserver"))

        // Strict WebRTC disable
        assertTrue(script.contains("RTCPeerConnection"))

        // OffscreenCanvas + Worker protection (no blob Worker URL rewriting)
        assertTrue(script.contains("OffscreenCanvas"))
        assertTrue(script.contains("OffscreenCanvasRenderingContext2D"))
        assertTrue(script.contains("convertToBlob"))
        assertTrue(script.contains("transferToImageBitmap"))
        assertTrue(script.contains("window.Worker"))
        assertFalse(script.contains("importScripts("))

        // WebGL & readPixels
        assertTrue(script.contains("webgl_debug_renderer_info"))
        assertTrue(script.contains("readPixels"))

        // AudioBuffer + AudioAnalyser
        assertTrue(script.contains("AnalyserNode"))
        assertTrue(script.contains("getFloatFrequencyData"))
        assertTrue(script.contains("getByteFrequencyData"))
        assertTrue(script.contains("getFloatTimeDomainData"))
        assertTrue(script.contains("getByteTimeDomainData"))

        // Font enumeration & Canvas text metrics (without expensive getBoundingClientRect hook)
        assertTrue(script.contains("FontFaceSet"))
        assertTrue(script.contains("queryLocalFonts"))
        assertTrue(script.contains("measureText"))
        assertFalse(script.contains("getBoundingClientRect"))

        // Screen, Timezone, Language consistency
        assertTrue(script.contains("availWidth"))
        assertTrue(script.contains("getTimezoneOffset"))
        assertTrue(script.contains("Intl.DateTimeFormat"))
        assertTrue(script.contains("'en-US'"))

        // Battery, Network Information, SpeechSynthesis voices, Performance timer coarsening
        assertTrue(script.contains("getBattery"))
        assertTrue(script.contains("effectiveType"))
        assertTrue(script.contains("getVoices"))
        assertTrue(script.contains("Performance.prototype.now"))
    }

    @Test
    fun webRtcMaskModeFiltersLeakyCandidatesInsteadOfRemovingApi() {
        val script = PrivacyScriptBuilder.build(
            PrivacyProtectionPolicy(webRtcMode = WebRtcPrivacyPolicy.MODE_MASK_IP)
        )
        assertTrue(script.contains("iceTransportPolicy"))
        assertTrue(script.contains("onicecandidate"))
        assertTrue(script.contains("srflx"))
        assertFalse(script.contains("Object.defineProperty(window, key, { get: () => undefined"))
    }
}
