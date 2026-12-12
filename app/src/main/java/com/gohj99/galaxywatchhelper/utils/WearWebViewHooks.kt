package com.gohj99.galaxywatchhelper.utils

import android.annotation.SuppressLint
import android.content.pm.PackageInfo
import android.util.Log
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge

/** Observe the platform's existing service/provider lifecycle without weakening its validation. */
internal object WearWebViewHooks {
    private const val TAG = "GWSystemServerHook"

    // Only called after the Xposed entry verifies system_server/UID 1000. This injected
    // platform diagnostic is outside app hidden-API enforcement; missing members are caught.
    @SuppressLint("SoonBlockedPrivateApi")
    fun onSystemServerEntry(loader: ClassLoader) {
        try {
            val service = Class.forName("com.android.server.webkit.WebViewUpdateService", false, loader)
            XposedBridge.hookMethod(service.getDeclaredMethod("onStart"), object : XC_MethodHook() {
                override fun afterHookedMethod(call: MethodHookParam) {
                    if (!call.hasThrowable()) Log.i(TAG, "[WebView] platform update service started")
                }
            })
            val factory = Class.forName("android.webkit.WebViewFactory", false, loader)
            XposedBridge.hookMethod(factory.getDeclaredMethod("onWebViewProviderChanged", PackageInfo::class.java), object : XC_MethodHook() {
                override fun afterHookedMethod(call: MethodHookParam) {
                    if (call.hasThrowable()) return
                    val pkg = call.args[0] as? PackageInfo ?: return
                    Log.i(TAG, "[WebView] provider=${pkg.packageName} path=${pkg.applicationInfo?.sourceDir}; rendering requires an app test")
                }
            })
        } catch (error: Throwable) {
            Log.w(TAG, "[WebView] lifecycle diagnostics unavailable; platform behavior preserved", error)
        }
    }
}
