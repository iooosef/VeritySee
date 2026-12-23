package com.example.annotator.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * [SafFiles.isLocalProvider] gates which "recent folders" entries are safe to auto-remove when
 * they fail an existence check: local/SD storage is a filesystem call that can't go transiently
 * unreachable, cloud providers can. Getting the authority parse wrong here would either leave
 * genuinely deleted local folders stuck in the list forever, or -- far worse -- auto-delete a
 * cloud folder entry just because the network blipped.
 */
class SafFilesAuthorityTest {

    @Test
    fun `local storage tree uri is recognized`() {
        val uri = "content://com.android.externalstorage.documents/tree/primary%3ADATASET"
        assertTrue(SafFiles.isLocalProvider(uri))
    }

    @Test
    fun `sd card tree uri under the same authority is recognized`() {
        val uri = "content://com.android.externalstorage.documents/tree/1234-5678%3ADATASET"
        assertTrue(SafFiles.isLocalProvider(uri))
    }

    @Test
    fun `google drive tree uri is not treated as local`() {
        val uri = "content://com.google.android.apps.docs.storage/tree/abc123"
        assertFalse(SafFiles.isLocalProvider(uri))
    }

    @Test
    fun `an unparseable string is not treated as local`() {
        assertFalse(SafFiles.isLocalProvider("not-a-uri-at-all"))
        assertFalse(SafFiles.isLocalProvider(""))
    }

    @Test
    fun `authorityOf extracts just the authority segment`() {
        assertEquals(
            "com.android.externalstorage.documents",
            SafFiles.authorityOf("content://com.android.externalstorage.documents/tree/primary%3ADATASET"),
        )
    }

    @Test
    fun `authorityOf returns null when there is no scheme separator`() {
        assertEquals(null, SafFiles.authorityOf("primary%3ADATASET"))
    }
}
