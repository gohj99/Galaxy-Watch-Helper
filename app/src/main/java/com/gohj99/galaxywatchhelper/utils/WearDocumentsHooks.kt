package com.gohj99.galaxywatchhelper.utils

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.gohj99.galaxywatchhelper.documents.GwhDocuments
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.reflect.Member
import java.util.concurrent.atomic.AtomicBoolean

/** Changes only the destination Intent. Result tokens and Android's URI permission machinery stay intact. */
internal object WearDocumentsHooks {
    private const val TAG = "GwhDocumentsHook"
    private val installed = AtomicBoolean(false)
    private val failureLogged = AtomicBoolean(false)
    private val systemPickers = setOf("com.google.android.wearable.frameworkpackagestubs",
        "com.android.documentsui", "com.google.android.documentsui")
    private const val DOCUMENTS_STUB = "com.google.android.wearable.frameworkpackagestubs.Stubs\$DocumentsStub"

    fun onSystemServerEntry(loader: ClassLoader) {
        if (!installed.compareAndSet(false, true)) return
        var count = 0
        for (name in listOf("com.android.server.wm.ActivityTaskManagerService", "com.android.server.am.ActivityManagerService")) {
            try {
                val type = Class.forName(name, false, loader)
                for (method in type.declaredMethods) {
                    if (method.name !in setOf("startActivity", "startActivityAsUser", "startActivityAsUserWithFeature",
                            "startActivityAsCaller", "startActivityAndWait")) continue
                    val index = method.parameterTypes.indexOf(Intent::class.java)
                    if (index < 1 || method.parameterTypes[index - 1] != String::class.java) continue
                    try {
                        XposedBridge::class.java.getMethod("deoptimizeMethod", Member::class.java).invoke(null, method)
                        XposedBridge.hookMethod(method, object : XC_MethodHook() {
                            override fun beforeHookedMethod(call: MethodHookParam) {
                                val original = call.args.getOrNull(index) as? Intent ?: return
                                if (original.action !in GwhDocuments.actions) return
                                // A contact cursor request is not a request to select a document.
                                if (original.action == Intent.ACTION_GET_CONTENT &&
                                    original.type?.startsWith("vnd.android.cursor.") == true) return
                                if (original.component?.packageName == GwhDocuments.PACKAGE) return
                                if (original.component?.packageName == "com.google.android.wearable.frameworkpackagestubs" &&
                                    original.component?.className != DOCUMENTS_STUB) return
                                // Respect an explicitly selected third-party picker.
                                if (original.component?.packageName?.let { it !in systemPickers } == true) return
                                if (original.`package`?.let { it !in systemPickers && it != GwhDocuments.PACKAGE } == true) return
                                try {
                                    val context = findContext(call.thisObject) ?: return
                                    val token = Binder.clearCallingIdentity()
                                    val available = try {
                                        if (!GwhDocuments.enabled(context)) false else {
                                            val info = context.packageManager.getActivityInfo(
                                                ComponentName(GwhDocuments.PACKAGE, GwhDocuments.ACTIVITY), 0)
                                            info.enabled && info.exported && info.applicationInfo.enabled
                                        }
                                    } finally { Binder.restoreCallingIdentity(token) }
                                    if (!available) return
                                    call.args[index] = Intent(original).setPackage(null)
                                        .setComponent(ComponentName(GwhDocuments.PACKAGE, GwhDocuments.ACTIVITY))
                                    val identity = Binder.clearCallingIdentity()
                                    try {
                                        val boot = Settings.Global.getInt(context.contentResolver, "boot_count", -1)
                                        Settings.Global.putString(context.contentResolver, GwhDocuments.HOOK_MARKER,
                                            "$boot:${SystemClock.elapsedRealtime()}")
                                    } finally { Binder.restoreCallingIdentity(identity) }
                                    Log.i(TAG, "Routed ${original.action} to GWH; Activity result chain preserved")
                                } catch (error: Throwable) {
                                    // Restore even if marker persistence failed after replacing the Intent.
                                    call.args[index] = original
                                    if (failureLogged.compareAndSet(false, true)) Log.e(TAG, "File picker request left unchanged", error)
                                }
                            }
                        })
                        count++
                    } catch (error: Throwable) { Log.w(TAG, "Could not hook $name.${method.name}", error) }
                }
            } catch (error: Throwable) { Log.w(TAG, "Activity service unavailable: $name", error) }
        }
        Log.i(TAG, "Installed $count file picker launch hooks; disabled until enabled in GWH")
    }

    private fun findContext(receiver: Any?): Context? {
        if (receiver == null) return null
        for (type in generateSequence(receiver.javaClass) { it.superclass }) {
            try { return type.getDeclaredField("mContext").apply { isAccessible = true }.get(receiver) as? Context }
            catch (_: NoSuchFieldException) { /* try parent */ }
        }
        return null
    }
}
