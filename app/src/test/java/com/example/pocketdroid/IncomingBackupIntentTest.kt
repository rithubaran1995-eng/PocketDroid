package com.example.pocketdroid

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IncomingBackupIntentTest {

    @Test
    fun actionViewReturnsDataUri() {
        val uri = "content://com.android.externalstorage.documents/document/primary%3ABackups%2Fn8n-backup.tar.gz"
        assertEquals(
            uri,
            resolveIncomingBackupUri(
                action = Intent.ACTION_VIEW,
                dataUri = uri,
                streamUri = null,
            ),
        )
    }

    @Test
    fun actionSendReturnsStreamUri() {
        val uri = "content://com.whatsapp.provider.media/item/42"
        assertEquals(
            uri,
            resolveIncomingBackupUri(
                action = Intent.ACTION_SEND,
                dataUri = null,
                streamUri = uri,
            ),
        )
    }

    @Test
    fun unrelatedAndBlankIntentsAreIgnored() {
        assertNull(
            resolveIncomingBackupUri(
                action = Intent.ACTION_MAIN,
                dataUri = "content://example/file.tar.gz",
                streamUri = "content://example/file.tar.gz",
            ),
        )
        assertNull(
            resolveIncomingBackupUri(
                action = Intent.ACTION_VIEW,
                dataUri = "   ",
                streamUri = null,
            ),
        )
        assertNull(
            resolveIncomingBackupUri(
                action = Intent.ACTION_SEND,
                dataUri = "content://ignored",
                streamUri = null,
            ),
        )
        assertNull(
            resolveIncomingBackupUri(
                action = null,
                dataUri = "content://ignored",
                streamUri = "content://ignored",
            ),
        )
        assertNull(
            resolveIncomingBackupUri(
                action = Intent.ACTION_VIEW,
                dataUri = "file:///data/user/0/io.github.rithubaran1995_eng.pocketdroid/files/secret",
                streamUri = null,
            ),
        )
        assertNull(
            resolveIncomingBackupUri(
                action = Intent.ACTION_SEND,
                dataUri = null,
                streamUri = "file:///sdcard/backup.tar.gz",
            ),
        )
        assertNull(
            resolveIncomingBackupUri(
                action = Intent.ACTION_VIEW,
                dataUri = "https://example.com/backup.tar.gz",
                streamUri = null,
            ),
        )
    }
}
