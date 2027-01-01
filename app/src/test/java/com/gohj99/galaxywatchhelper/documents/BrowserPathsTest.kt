package com.gohj99.galaxywatchhelper.documents

import java.io.FileNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BrowserPathsTest {
    private val storage = "/storage/emulated/10"

    @Test fun pickerStopsAtInternalStorage() {
        assertEquals("primary:", BrowserPaths.parent("primary:Music", null))
        assertNull(BrowserPaths.parent("primary:", null))
        assertThrows(FileNotFoundException::class.java) { GwhDocuments.relative("/system") }
        assertThrows(FileNotFoundException::class.java) { GwhDocuments.relative("primary:../../system") }
    }

    @Test fun browserCanClimbToRootAndReenterTheCurrentUsersStorage() {
        assertEquals("/storage/emulated", BrowserPaths.parent("primary:", storage))
        assertEquals("/storage", BrowserPaths.parent("/storage/emulated", storage))
        assertEquals("/", BrowserPaths.parent("/storage", storage))
        assertNull(BrowserPaths.parent("/", storage))
        assertEquals("/storage", BrowserPaths.child("/", "storage", storage))
        assertEquals("primary:", BrowserPaths.child("/storage/emulated", "10", storage))
        assertEquals("/storage/emulated/0", BrowserPaths.child("/storage/emulated", "0", storage))
        assertEquals("primary:Download", BrowserPaths.child("primary:", "Download", storage))
        assertEquals("primary:Download/data.txt", BrowserPaths.child("primary:Download", "data.txt", storage))
    }
}
