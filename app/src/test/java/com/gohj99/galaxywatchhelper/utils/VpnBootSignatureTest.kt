package com.gohj99.galaxywatchhelper.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnBootSignatureTest {
    private val parameters = listOf(
        "com.android.server.SystemServer",
        "com.android.server.utils.TimingsTraceAndSlog",
        "com.android.server.devicepolicy.DevicePolicyManagerService\$Lifecycle",
        "android.content.Context", "boolean", "android.net.ConnectivityManager",
        "com.android.server.net.NetworkManagementService",
        "com.android.server.net.NetworkPolicyManagerService",
        "com.android.server.HsumBootUserInitializer",
        "android.os.IBinder", "android.os.IBinder", "com.android.server.CountryDetectorService",
        "com.android.server.timedetector.NetworkTimeUpdateService",
        "com.android.server.TelephonyRegistry", "com.android.server.media.MediaRouterService",
        "com.android.server.MmsServiceBroker",
    )

    @Test fun acceptsBothSamsungBootSignaturesAndChangesToOptionalCaptures() {
        assertTrue(VpnBootSignature.isReadyCaller(parameters))
        val czk2 = parameters.map { it.replace("server.Hsum", "server.pm.Hsum") }
        assertTrue(VpnBootSignature.isReadyCaller(czk2))
        assertTrue(VpnBootSignature.isReadyCaller(czk2.dropLast(1)))
    }

    @Test fun rejectsOtherServerCallbacks() {
        assertFalse(VpnBootSignature.isReadyCaller(emptyList()))
        assertFalse(VpnBootSignature.isReadyCaller(parameters.drop(1)))
        assertFalse(VpnBootSignature.isReadyCaller(parameters - "android.net.ConnectivityManager"))
        assertFalse(VpnBootSignature.isReadyCaller(parameters - "android.content.Context"))
        assertFalse(VpnBootSignature.isReadyCaller(parameters + "android.content.Context"))
        assertFalse(VpnBootSignature.isReadyCaller(parameters - "com.android.server.net.NetworkPolicyManagerService"))
    }
}
