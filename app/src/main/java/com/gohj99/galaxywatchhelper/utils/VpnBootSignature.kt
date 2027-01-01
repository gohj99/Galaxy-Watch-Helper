package com.gohj99.galaxywatchhelper.utils

/** Both the R8 suffix and the captured helper classes can change between firmware builds. */
internal object VpnBootSignature {
    const val SERVER = "com.android.server.SystemServer"
    const val TIMINGS = "com.android.server.utils.TimingsTraceAndSlog"

    fun isReadyCaller(parameters: List<String>): Boolean =
        parameters.firstOrNull() == SERVER && parameters.getOrNull(1) == TIMINGS &&
            parameters.count { it == "android.content.Context" } == 1 &&
            "android.net.ConnectivityManager" in parameters &&
            "com.android.server.net.NetworkPolicyManagerService" in parameters
}
