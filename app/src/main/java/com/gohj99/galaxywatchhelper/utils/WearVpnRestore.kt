package com.gohj99.galaxywatchhelper.utils

import android.content.Context
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import com.gohj99.galaxywatchhelper.utils.vpn.WearVpnService
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/** Boot callbacks are independent. Never require a particular R8-generated name to install them. */
internal object WearVpnRestore {
    const val ENABLED_SETTING = "gw_wear_vpn_restore_enabled"
    const val CONSENT_ENABLED_SETTING = "gw_wear_vpn_consent_enabled"
    private const val TAG = "GWSystemServerHook"
    private const val INITIALIZER = "com.android.server.ConnectivityServiceInitializer"
    private const val VPN = "vpn_management"
    private val entered = AtomicBoolean(false)
    private var service: WearVpnService? = null

    fun onSystemServerEntry(loader: ClassLoader) {
        if (!entered.compareAndSet(false, true)) return
        try {
            Boot(loader).install()
        } catch (error: Throwable) {
            Log.e(TAG, "[WearVpn] cannot install boot callbacks", error)
        }
    }

    private class Boot(private val loader: ClassLoader) {
        private val sm = Class.forName("android.os.ServiceManager", false, loader)
        private val check = sm.getMethod("checkService", String::class.java)
        private val hooks = mutableListOf<XC_MethodHook.Unhook>()
        private var manager: Any? = null
        private var finished = false

        private fun lookup(name: String) = check.invoke(null, name) as? IBinder

        fun install() {
            if (lookup("activity") != null) {
                Log.w(TAG, "[WearVpn] late injection; boot restoration skipped")
                return
            }
            val type = Class.forName("com.android.server.SystemServiceManager", false, loader)
            // Capture the live manager, including its standalone APEX services. Phase 600
            // also supplies it if the initializer call was inlined or moved.
            hook("connectivity initializer", {
                type.getDeclaredMethod("startServiceFromJar", String::class.java, String::class.java)
            }, object : XC_MethodHook() {
                override fun afterHookedMethod(call: MethodHookParam) {
                    if (!call.hasThrowable() && call.args[0] == INITIALIZER) manager = call.thisObject
                }
            })
            // Connectivity is ready by phase 600 on both Samsung builds. The enclosing
            // SystemServer callback is a fallback if ART inlined the phase dispatch.
            val fallback = installServerFallback()
            val phase = hook("boot phase", {
                val timing = Class.forName(VpnBootSignature.TIMINGS, false, loader)
                type.getDeclaredMethod("startBootPhase", timing, Int::class.javaPrimitiveType)
            }, object : XC_MethodHook() {
                override fun beforeHookedMethod(call: MethodHookParam) {
                    when (call.args[1]) {
                        550 -> manager = call.thisObject
                        600 -> {
                            manager = call.thisObject
                            restore("phase 600", finalAttempt = !fallback)
                        }
                    }
                }
            })
            if (!fallback && !phase) {
                finish()
                Log.e(TAG, "[WearVpn] no compatible readiness callback")
                return
            }
            Log.i(TAG, "[WearVpn] boot callbacks installed, phase=$phase serverFallback=$fallback")
        }

        private fun installServerFallback(): Boolean = try {
            val server = Class.forName(VpnBootSignature.SERVER, false, loader)
            val methods = server.declaredMethods.filter { it.returnType == Void.TYPE }
            methods.firstOrNull {
                it.name == "startOtherServices" && it.parameterTypes.singleOrNull()?.name == VpnBootSignature.TIMINGS
            }?.let(::deoptimize)
            val caller = methods.singleOrNull {
                Modifier.isStatic(it.modifiers) && VpnBootSignature.isReadyCaller(it.parameterTypes.map { p -> p.name })
            }
            if (caller == null) {
                Log.w(TAG, "[WearVpn] no unique SystemServer ready callback")
                false
            } else {
                val contextIndex = caller.parameterTypes.indexOf(Context::class.java)
                deoptimize(caller)
                hook("SystemServer ready", { caller }, object : XC_MethodHook() {
                    override fun afterHookedMethod(call: MethodHookParam) {
                        if (call.hasThrowable()) {
                            finish()
                            return
                        }
                        restore("SystemServer ready", finalAttempt = true, call.args.getOrNull(contextIndex) as? Context)
                    }
                })
            }
        } catch (error: Throwable) {
            Log.w(TAG, "[WearVpn] SystemServer fallback unavailable", error)
            false
        }

        private fun hook(label: String, target: () -> Method, callback: XC_MethodHook): Boolean = try {
            hooks += XposedBridge.hookMethod(target(), callback)
            true
        } catch (error: Throwable) {
            Log.w(TAG, "[WearVpn] $label callback unavailable", error)
            false
        }

        private fun deoptimize(method: Method) {
            try {
                XposedBridge::class.java.getMethod("deoptimizeMethod", Member::class.java).invoke(null, method)
                Log.i(TAG, "[WearVpn] matched boot caller ${method.name}")
            } catch (error: Throwable) {
                Log.w(TAG, "[WearVpn] optional deoptimization failed: ${method.name}", error)
            }
        }

        private fun connectivityLoader(connectivity: IBinder): ClassLoader {
            // checkService normally returns the local ConnectivityService. If wrapped,
            // the initializer in mServices still has the original APEX class loader.
            val initializer = runCatching {
                val owner = manager ?: return@runCatching null
                val services = owner.javaClass.getDeclaredField("mServices").apply {
                    isAccessible = true
                }.get(owner) as List<*>
                services.firstOrNull { it?.javaClass?.name == INITIALIZER }
            }.getOrNull()
            return initializer?.javaClass?.classLoader ?: connectivity.javaClass.classLoader ?: loader
        }

        @Synchronized
        private fun restore(reason: String, finalAttempt: Boolean, capturedContext: Context? = null) {
            if (finished) return
            var candidate: WearVpnService? = null
            try {
                val context = capturedContext ?: checkNotNull(manager).let { owner ->
                    owner.javaClass.getDeclaredField("mContext").apply {
                        isAccessible = true
                    }.get(owner) as Context
                }
                HookRuntimeStatus.markSystemInjected(context)
                if (Settings.Global.getString(context.contentResolver, ENABLED_SETTING) != "1") {
                    Log.i(TAG, "[WearVpn] disabled at $reason")
                    finish()
                    return
                }
                if (lookup(VPN) != null) {
                    Log.i(TAG, "[WearVpn] preserving existing $VPN")
                    finish()
                    return
                }
                val connectivity = checkNotNull(lookup("connectivity")) { "connectivity not published" }
                candidate = WearVpnService(context, loader, connectivityLoader(connectivity))
                candidate.systemReady()
                val binder = candidate.asBinder()
                check(lookup(VPN) == null) { "platform published $VPN during setup" }
                sm.getMethod("addService", String::class.java, IBinder::class.java).invoke(null, VPN, binder)
                check(lookup(VPN) === binder) { "$VPN registration readback failed" }
                service = candidate
                candidate = null
                finish()
                Log.i(TAG, "[WearVpn] $VPN ready via $reason")
                WearVpnConfirmationRedirect.onVpnReady(context, loader)
            } catch (error: Throwable) {
                Log.e(TAG, "[WearVpn] startup failed at $reason", error)
            } finally {
                try { candidate?.shutdown() } catch (error: Throwable) {
                    Log.e(TAG, "[WearVpn] startup cleanup failed", error)
                }
                if (finalAttempt && !finished) finish()
            }
        }

        private fun finish() {
            finished = true
            for (hook in hooks) {
                try { hook.unhook() } catch (error: Throwable) {
                    Log.w(TAG, "[WearVpn] callback cleanup failed", error)
                }
            }
            hooks.clear()
            manager = null
        }
    }
}
