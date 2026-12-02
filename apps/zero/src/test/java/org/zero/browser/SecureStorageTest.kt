package org.zero.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SecureStorageTest {

    @Test
    fun decryptPreservesLegacyPlaintextAndHandlesNullOrEmpty() {
        assertNull(SecureStorage.decrypt(null))
        assertEquals("", SecureStorage.decrypt(""))
        assertEquals("[{\"url\":\"https://example.com\"}]", SecureStorage.decrypt("[{\"url\":\"https://example.com\"}]"))
    }
}
