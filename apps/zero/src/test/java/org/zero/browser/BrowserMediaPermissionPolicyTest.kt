package org.zero.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wpewebkit.wpeview.WPEPermissionRequest

class BrowserMediaPermissionPolicyTest {

    @Test
    fun cameraAndMicrophoneMapToTheirAndroidRuntimePermissions() {
        assertEquals(
            listOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO"),
            BrowserMediaPermissionPolicy.requiredAndroidPermissions(
                setOf(
                    WPEPermissionRequest.RESOURCE_CAMERA,
                    WPEPermissionRequest.RESOURCE_MICROPHONE
                )
            )
        )
    }

    @Test
    fun cameraOnlyDoesNotRequestMicrophone() {
        assertEquals(
            listOf("android.permission.CAMERA"),
            BrowserMediaPermissionPolicy.requiredAndroidPermissions(
                setOf(WPEPermissionRequest.RESOURCE_CAMERA)
            )
        )
    }

    @Test
    fun combinedRequestIsBlockedWhenAnyResourceWasBlocked() {
        assertTrue(
            BrowserMediaPermissionPolicy.isExplicitlyBlocked(
                mapOf(
                    WPEPermissionRequest.RESOURCE_CAMERA to true,
                    WPEPermissionRequest.RESOURCE_MICROPHONE to false
                )
            )
        )
        assertFalse(
            BrowserMediaPermissionPolicy.isExplicitlyAllowed(
                mapOf(
                    WPEPermissionRequest.RESOURCE_CAMERA to true,
                    WPEPermissionRequest.RESOURCE_MICROPHONE to false
                )
            )
        )
    }

    @Test
    fun combinedRequestRequiresEveryResourceToBeExplicitlyAllowed() {
        assertTrue(
            BrowserMediaPermissionPolicy.isExplicitlyAllowed(
                mapOf(
                    WPEPermissionRequest.RESOURCE_CAMERA to true,
                    WPEPermissionRequest.RESOURCE_MICROPHONE to true
                )
            )
        )
        assertFalse(
            BrowserMediaPermissionPolicy.isExplicitlyAllowed(
                mapOf(
                    WPEPermissionRequest.RESOURCE_CAMERA to true,
                    WPEPermissionRequest.RESOURCE_MICROPHONE to null
                )
            )
        )
    }
}
