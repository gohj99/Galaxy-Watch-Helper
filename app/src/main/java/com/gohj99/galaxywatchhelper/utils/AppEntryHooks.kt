package com.gohj99.galaxywatchhelper.utils

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/** Reject new component requests in system_server. Never change package state or kill a process. */
internal object AppEntryHooks {
    private const val TAG = "GWHAppEntry"
    private const val AM = "com.android.server.am."
    private const val WM = "com.android.server.wm."
    private const val FIREWALL = "com.android.server.firewall.IntentFirewall"
    private const val START_CANCELED = -96 // ActivityManager.START_CANCELED
    private val installed = AtomicBoolean()
    private val observing = AtomicBoolean()

    private data class Snapshot(
        val rules: Map<String, AppEntryRule> = emptyMap(),
        val broadcastUids: Set<Int> = emptySet(),
        val authorities: Set<String> = emptySet(),
    ) {
        fun rule(info: ApplicationInfo?) = info?.let { rules["${it.packageName}/${it.uid / 100_000}"] }
    }

    @Volatile private var snapshot = Snapshot()

    fun onSystemServerEntry(loader: ClassLoader) {
        if (!installed.compareAndSet(false, true)) return
        // System providers are available at this point, before normal boot broadcasts.
        hook(loader, AM + "ActivityManagerService", "systemReady", always = true) { call, _ ->
            val context = XposedHelpers.getObjectField(call.thisObject, "mContext") as Context
            if (!observing.compareAndSet(false, true)) return@hook
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) = reload(context)
            }
            context.contentResolver.registerContentObserver(
                Settings.Global.getUriFor(AppEntryRule.SETTING), false, observer,
            )
            reload(context)
            // UIDs may be reused after an uninstall. Refresh the resolved broadcast and
            // provider targets when packages change, even if the saved rules haven't.
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            context.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (snapshot.rules.isNotEmpty()) reload(context)
                }
            }, filter)
        }

        // Android has resolved implicit intents and aliases here. Returning false uses its
        // normal aborted-launch path, including cancellation of startActivityForResult.
        hook(loader, FIREWALL, "checkStartActivity", returns = Boolean::class.javaPrimitiveType) { call, rules ->
            val info = call.args.lastOrNull() as? ApplicationInfo
            if (rules.rule(info)?.blockLaunch == true) call.result = false
        }
        // The short firewall check can be inlined into ActivityStarter by ART.
        runCatching {
            val deopt = XposedBridge::class.java.getMethod("deoptimizeMethod", Member::class.java)
            Class.forName(WM + "ActivityStarter", false, loader).declaredMethods
                .filter { it.name == "executeRequest" }.forEach { deopt.invoke(null, it) }
        }.onFailure { Log.w(TAG, "Cannot deoptimize activity launch check", it) }
        hookRecents(loader)
        hookServices(loader)
        hookBackground(loader)
    }

    private fun reload(context: Context) {
        try {
            val configured = AppEntryRule.read(context)
            val home = if (configured.isEmpty()) null else AppEntryRule.homePackage(context)
            val rules = configured.filterKeys { AppEntryRule.canRestrict(it.substringBefore('/'), home) }
            val uids = mutableSetOf<Int>()
            val authorities = mutableSetOf<String>()
            for ((target, rule) in rules) {
                if (!rule.blockBackground) continue
                val user = target.substringAfter('/').toIntOrNull() ?: continue
                val pkg = target.substringBefore('/')
                try {
                    val userContext = if (user == 0) context else XposedHelpers.callMethod(
                        context, "createContextAsUser", UserHandle.getUserHandleForUid(user * 100_000), 0,
                    ) as Context
                    val pm = userContext.packageManager
                    val info = pm.getPackageInfo(pkg, PackageManager.GET_PROVIDERS or
                        PackageManager.MATCH_DIRECT_BOOT_AWARE or PackageManager.MATCH_DIRECT_BOOT_UNAWARE)
                    val uid = info.applicationInfo?.uid ?: continue
                    // Implicit broadcasts expose only the destination UID. Never match a sibling
                    // package sharing the UID, including other components running as system.
                    if (pm.getPackagesForUid(uid)?.singleOrNull() == pkg) uids.add(uid)
                    for (provider in info.providers.orEmpty()) {
                        for (authority in provider.authority.orEmpty().split(';')) {
                            if (authority.isNotBlank()) authorities.add("$authority/$user")
                        }
                    }
                } catch (_: PackageManager.NameNotFoundException) {
                    // The package may have been uninstalled since the rule was saved.
                } catch (error: Throwable) {
                    Log.w(TAG, "Cannot resolve components for $target", error)
                }
            }
            snapshot = Snapshot(rules, uids, authorities)
        } catch (error: Throwable) {
            Log.w(TAG, "Unable to reload entry rules", error)
        }
    }

    private fun hookRecents(loader: ClassLoader) {
        // Bringing an existing task forward can bypass ActivityStarter entirely.
        for ((type, name) in listOf(
            WM + "ActivityTaskSupervisor" to "startActivityFromRecents",
            WM + "ActivityTaskManagerService" to "moveTaskToFront",
        )) {
            val recents = name == "startActivityFromRecents"
            hook(loader, type, name, returns = if (recents) Int::class.javaPrimitiveType else Void.TYPE) { call, rules ->
                val taskId = call.args.getOrNull(2) as? Int ?: return@hook
                val owner = call.thisObject
                val service = if (recents) XposedHelpers.getObjectField(owner, "mService") else owner
                val lock = XposedHelpers.getObjectField(service, "mGlobalLock") ?: return@hook
                synchronized(lock) {
                    val recentTasks = XposedHelpers.getObjectField(owner, "mRecentTasks") ?: return@synchronized
                    val task = XposedHelpers.callMethod(recentTasks, "getTask", taskId) ?: return@synchronized
                    val component = XposedHelpers.getObjectField(task, "realActivity") as? ComponentName
                        ?: return@synchronized
                    val user = XposedHelpers.getIntField(task, "mUserId")
                    if (rules.rules["${component.packageName}/$user"]?.blockLaunch == true) {
                        call.result = if (recents) START_CANCELED else null
                    }
                }
            }
        }
    }

    private fun hookServices(loader: ClassLoader) {
        val services = AM + "ActiveServices"
        val creationFlags = mutableMapOf<Member, Int>()
        fun blocked(record: Any?, rules: Snapshot): Boolean {
            if (record == null) return false
            val info = XposedHelpers.getObjectField(record, "appInfo") as? ApplicationInfo
            return rules.rule(info)?.blockServices == true
        }
        // Both startService and bindService handle a missing lookup result. Do not turn a
        // rejected bind into a SecurityException in the app that requested it.
        hook(loader, services, "retrieveServiceLocked", after = true,
            matches = { method ->
                // callingPid, callingUid, userId, createIfNeeded. The leading parameters
                // changed between Android releases. A stop/peek lookup passes false.
                val types = method.parameterTypes
                val flag = (3 until types.size).firstOrNull { index ->
                    types[index] == Boolean::class.javaPrimitiveType &&
                        (index - 3 until index).all { types[it] == Int::class.javaPrimitiveType }
                }
                if (flag != null) creationFlags[method] = flag
                flag != null && method.returnType.simpleName == "ServiceLookupResult"
            },
        ) { call, rules ->
            val create = creationFlags[call.method] ?: return@hook
            if (call.args[create] != true) return@hook
            val lookup = call.result ?: return@hook
            if (blocked(XposedHelpers.getObjectField(lookup, "record"), rules)) call.result = null
        }
        hook(loader, services, "scheduleServiceRestartLocked", returns = Boolean::class.javaPrimitiveType) { call, rules ->
            if (blocked(call.args.firstOrNull(), rules)) call.result = false
        }
        hook(loader, services, "bringUpServiceLocked", returns = String::class.java) { call, rules ->
            if (blocked(call.args.firstOrNull(), rules)) call.result = "Service start blocked by GWH"
        }
    }

    private fun hookBackground(loader: ClassLoader) {
        // Only the combination of both restrictions blocks other background entry points.
        hook(loader, FIREWALL, "checkBroadcast", returns = Boolean::class.javaPrimitiveType) { call, rules ->
            val uid = call.args.lastOrNull() as? Int ?: return@hook
            val intent = call.args.firstOrNull() as? Intent ?: return@hook
            val target = intent.component?.packageName ?: intent.`package`
            if (uid in rules.broadcastUids ||
                (target != null && rules.rules["$target/${uid / 100_000}"]?.blockBackground == true)
            ) call.result = false
        }
        for (type in listOf(AM + "ContentProviderHelper", AM + "ActivityManagerService")) {
            hook(loader, type, "getContentProviderImpl", matches = {
                it.returnType.name == "android.app.ContentProviderHolder" &&
                    it.parameterTypes.getOrNull(1) == String::class.java &&
                    it.parameterTypes.lastOrNull() == Int::class.javaPrimitiveType
            }) { call, rules ->
                if (rules.authorities.isEmpty()) return@hook
                if ("${call.args[1]}/${call.args.last()}" in rules.authorities) call.result = null
            }
        }
        // Last check before creation of a fresh process, including providers, alarms, jobs
        // and explicitly scheduled restarts. Only use overloads with a defined failure result.
        hook(loader, AM + "ProcessList", "startProcessLocked", matches = {
            it.returnType.name == AM + "ProcessRecord" && it.parameterTypes.getOrNull(1) == ApplicationInfo::class.java
        }) { call, rules ->
            val info = call.args[1] as? ApplicationInfo ?: return@hook
            val rule = rules.rule(info) ?: return@hook
            if (rule.blockBackground) {
                call.result = null
                return@hook
            }
            val hosting = call.args.firstOrNull { it?.javaClass?.name == AM + "HostingRecord" } ?: return@hook
            val reason = XposedHelpers.callMethod(hosting, "getType") as? String ?: return@hook
            if ((rule.blockServices && reason == "service") ||
                (rule.blockLaunch && (reason == "activity" || reason.endsWith("-activity")))
            ) call.result = null
        }
        // Restarts with an existing ProcessRecord bypass the package-name overload.
        hook(loader, AM + "ProcessList", "startProcessLocked", returns = Boolean::class.javaPrimitiveType,
            matches = { it.parameterTypes.firstOrNull()?.name == AM + "ProcessRecord" },
        ) { call, rules ->
            val info = XposedHelpers.getObjectField(call.args[0], "info") as? ApplicationInfo
            if (rules.rule(info)?.blockBackground == true) call.result = false
        }
    }

    private fun hook(
        loader: ClassLoader,
        type: String,
        name: String,
        returns: Class<*>? = null,
        always: Boolean = false,
        after: Boolean = false,
        matches: (Method) -> Boolean = { true },
        action: (MethodHookParam, Snapshot) -> Unit,
    ) {
        try {
            val owner = Class.forName(type, false, loader)
            val callback = object : XC_MethodHook() {
                private val reported = AtomicBoolean()
                private fun apply(call: MethodHookParam) {
                    val rules = snapshot
                    if (!always && rules.rules.isEmpty()) return
                    try {
                        action(call, rules)
                    } catch (error: Throwable) {
                        if (reported.compareAndSet(false, true)) Log.w(TAG, "Skipped $type.$name", error)
                    }
                }

                override fun beforeHookedMethod(call: MethodHookParam) {
                    if (!after) apply(call)
                }

                override fun afterHookedMethod(call: MethodHookParam) {
                    if (after && !call.hasThrowable()) apply(call)
                }
            }
            for (method in owner.declaredMethods) {
                if (method.name == name && (returns == null || method.returnType == returns) && matches(method)) {
                    XposedBridge.hookMethod(method, callback)
                }
            }
        } catch (_: ClassNotFoundException) {
            // ContentProviderHelper moved out of ActivityManagerService on newer Android.
        } catch (error: Throwable) {
            Log.w(TAG, "Could not hook $type.$name", error)
        }
    }
}
