package com.gohj99.galaxywatchhelper.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewStatusTest {
    private val module = """
        0
        id=wearos_webview
        version=0.4.2
        webviewProtocol=1
        CONTROL=1
        MODULE_APK=1
    """.trimIndent()
    private val data = "package:/data/app/~~id/com.android.webview-id/base.apk"

    @Test fun stagedModuleCanBeEnabledWithoutAnInstalledPackage() {
        val status = WebViewStatus.parse("$module\nPENDING=1")
        assertTrue(status.canEnable)
        assertEquals("0.4.2", status.version)
        assertFalse(status.enhanced)
    }

    @Test fun packageAloneOrIncompleteModuleCannotEnable() {
        for (invalid in listOf("0", module.replaceFirst("0", "2000"),
            module.replace("wearos_webview", "other"), module.replace("webviewProtocol=1", ""),
            module.replace("CONTROL=1", ""), module.replace("MODULE_APK=1", ""),
            "$module\nMODULE_DISABLED=1")) {
            val status = WebViewStatus.parse("$invalid\nREQUESTED_MODE=enhanced\n$data")
            assertFalse(status.canEnable)
            assertFalse(status.enhanced)
        }
    }

    @Test fun requiresBothExplicitModeAndVerifiedDataLocation() {
        val requested = "$module\nREQUESTED_MODE=enhanced"
        assertFalse(WebViewStatus.parse("$module\n$data").enhanced)
        assertFalse(WebViewStatus.parse("$requested\npackage:/system/app/WebView.apk").enhanced)
        assertFalse(WebViewStatus.parse("$requested\nLEGACY_AUTO=1\n$data").enhanced)
        assertTrue(WebViewStatus.parse("$requested\nPENDING=1\n$data").enhanced)
    }

    @Test fun progressReportsActualBytesOnly() {
        val start = WebViewInstallProgress(WebViewInstallStage.DOWNLOADING, totalBytes = 400)
        assertEquals(0f, start.fraction)
        assertEquals(.25f, start.copy(downloadedBytes = 100).fraction)
        assertEquals(1f, start.copy(downloadedBytes = 400).fraction)
        assertNull(start.copy(totalBytes = null).fraction)
        assertNull(start.copy(totalBytes = 0).fraction)
    }
}
