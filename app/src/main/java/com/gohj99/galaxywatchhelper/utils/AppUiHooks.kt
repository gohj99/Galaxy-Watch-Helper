package com.gohj99.galaxywatchhelper.utils

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Rect
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.MotionEvent
import android.view.View
import android.view.Window
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import kotlin.math.roundToInt

/** Only installed in a scoped app process. Read once, before the app creates any windows. */
internal object AppUiHooks {
    private const val TAG = "GWHAppUi"

    fun install(packageName: String, loader: ClassLoader) {
        safely("Application.attach for $packageName") {
            XposedHelpers.findAndHookMethod(
                Application::class.java, "attach", Context::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(call: MethodHookParam) {
                        val context = call.args[0] as? Context ?: return
                        if (context.packageName != packageName) return
                        val rule = try {
                            AppHookRule.readUi(context, packageName)
                        } catch (error: RuntimeException) {
                            Log.w(TAG, "Cannot read UI settings for $packageName", error)
                            return
                        }
                        if (rule.blockSwipe) disableSwipe(loader)
                        rule.dpi?.let { dpi -> applyDensity(context, loader, dpi) }
                    }
                },
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun disableSwipe(loader: ClassLoader) {
        // Wear OS reports full-screen swipes to System UI from DecorView. Leave the back
        // dispatcher and KEYCODE_BACK alone, including the predictive back handler used by keys.
        optionalClass(loader, "com.android.internal.policy.WearGestureInterceptionDetector") {
            XposedHelpers.findAndHookMethod(
                it, "isEnabled", Context::class.java, XC_MethodReplacement.returnConstant(false),
            )
        }
        // Legacy Wear windows request the swipe layout while applying the activity theme.
        optionalClass(loader, "com.android.internal.policy.PhoneWindow") { window ->
            XposedHelpers.findAndHookMethod(
                window, "requestFeature", Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(call: MethodHookParam) {
                        if (call.args[0] == Window.FEATURE_SWIPE_TO_DISMISS) call.result = false
                    }
                },
            )
        }
        // Exclude each window from system back gestures, including edge gestures on newer Wear.
        optionalClass(loader, "com.android.internal.policy.DecorView") { decor ->
            XposedBridge.hookAllMethods(decor, "onLayout", object : XC_MethodHook() {
                override fun afterHookedMethod(call: MethodHookParam) {
                    val view = call.thisObject as View
                    if (view.width <= 0 || view.height <= 0) return
                    val bounds = Rect(0, 0, view.width, view.height)
                    if (view.systemGestureExclusionRects.singleOrNull() != bounds) {
                        view.systemGestureExclusionRects = listOf(bounds)
                    }
                }
            })
        }
        // Older platform layouts and the Wear support library recognize swipes themselves.
        for (name in listOf(
            "com.android.internal.widget.SwipeDismissLayout",
            "android.support.wearable.view.SwipeDismissFrameLayout",
            "androidx.wear.widget.SwipeDismissFrameLayout",
            "androidx.wear.widget.DismissibleFrameLayout",
        )) {
            optionalClass(loader, name) { layout ->
                for (method in layout.declaredMethods) {
                    if ((method.name == "onInterceptTouchEvent" || method.name == "onTouchEvent") &&
                        method.parameterTypes.contentEquals(arrayOf(MotionEvent::class.java))
                    ) {
                        XposedBridge.hookMethod(method, XC_MethodReplacement.returnConstant(false))
                    }
                }
            }
        }
        disableComposeSwipe(loader, "androidx.wear.compose.foundation.BasicSwipeToDismissBoxKt", "BasicSwipeToDismissBox")
        disableComposeSwipe(loader, "androidx.wear.compose.material.SwipeToDismissBoxKt", "SwipeToDismissBox")
    }

    private fun disableComposeSwipe(loader: ClassLoader, className: String, function: String) {
        optionalClass(loader, className) { box ->
            for (method in box.declaredMethods) {
                if (method.name.substringBefore('-') != function) continue
                val types = method.parameterTypes
                val index = types.indices.singleOrNull { types[it] == Boolean::class.javaPrimitiveType }
                    ?: continue
                // These overloads end with Composer, changed bits and a default-argument mask.
                // Disable only userSwipeEnabled (hasBackground in older Material versions).
                if (types.size < 3 || types[types.size - 3].name != "androidx.compose.runtime.Composer" ||
                    types.last() != Int::class.javaPrimitiveType
                ) continue
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(call: MethodHookParam) {
                        call.args[index] = false
                        val mask = call.args.last() as Int
                        call.args[call.args.lastIndex] = mask and (1 shl index).inv()
                    }
                })
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun applyDensity(context: Context, loader: ClassLoader, dpi: Int) {
        safely("ResourcesImpl") {
            val impl = Class.forName("android.content.res.ResourcesImpl", false, loader)
            // Both construction and later configuration changes pass through this method.
            val methods = impl.declaredMethods.filter {
                (it.name == "updateConfigurationImpl" || it.name == "updateConfiguration") &&
                    it.parameterTypes.firstOrNull() == Configuration::class.java
            }
            val update = methods.firstOrNull { it.name == "updateConfigurationImpl" }
                ?: methods.first { it.name == "updateConfiguration" }
            XposedBridge.hookMethod(update, object : XC_MethodHook() {
                override fun beforeHookedMethod(call: MethodHookParam) {
                    val config = call.args[0] as? Configuration ?: return
                    call.args[0] = withDensity(config, dpi)
                }
            })
        }
        // The initial Context and process-local system resources predate Application.attach.
        for (resources in listOf(context.resources, Resources.getSystem())) {
            safely("initial resources") {
                resources.updateConfiguration(withDensity(resources.configuration, dpi), resources.displayMetrics)
            }
        }
        for (name in listOf("getMetrics", "getRealMetrics")) {
            safely("Display.$name") {
                XposedHelpers.findAndHookMethod(
                    Display::class.java, name, DisplayMetrics::class.java,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(call: MethodHookParam) {
                            val metrics = call.args[0] as? DisplayMetrics ?: return
                            if (call.hasThrowable() || metrics.density <= 0f) return
                            val density = dpi.toFloat() / DisplayMetrics.DENSITY_DEFAULT
                            metrics.scaledDensity *= density / metrics.density
                            metrics.density = density
                            metrics.densityDpi = dpi
                        }
                    },
                )
            }
        }
    }

    // Never modify the framework's shared input object or rescale an already adjusted config.
    private fun withDensity(source: Configuration, dpi: Int): Configuration {
        val old = source.densityDpi
        if (old == dpi) return source
        return Configuration(source).apply {
            densityDpi = dpi
            if (old > 0) {
                val ratio = old.toFloat() / dpi
                screenWidthDp = (screenWidthDp * ratio).roundToInt()
                screenHeightDp = (screenHeightDp * ratio).roundToInt()
                smallestScreenWidthDp = (smallestScreenWidthDp * ratio).roundToInt()
            }
        }
    }

    private inline fun optionalClass(loader: ClassLoader, name: String, block: (Class<*>) -> Unit) {
        safely(name) {
            val type = XposedHelpers.findClassIfExists(name, loader) ?: return
            block(type)
        }
    }

    private inline fun safely(name: String, action: () -> Unit) {
        try {
            action()
        } catch (error: Throwable) {
            Log.w(TAG, "Unable to apply $name", error)
        }
    }
}
