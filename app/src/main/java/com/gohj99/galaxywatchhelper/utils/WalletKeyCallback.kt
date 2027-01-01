package com.gohj99.galaxywatchhelper.utils

import android.view.KeyEvent
import java.lang.reflect.Method

internal object WalletKeyCallback {
    // Samsung moved the wallet branch into onKeyGesture on L315FXXU3CZK2.
    // Resolve lazily so older firmware never needs SingleKeyGestureEvent.
    fun resolve(rule: Class<*>): Method = try {
        rule.getDeclaredMethod("onLongPress", Long::class.javaPrimitiveType, KeyEvent::class.java)
    } catch (_: NoSuchMethodException) {
        val gesture = Class.forName("com.android.server.policy.SingleKeyGestureEvent", false, rule.classLoader)
        rule.getDeclaredMethod("onKeyGesture", gesture, KeyEvent::class.java)
    }

    fun isCaller(callback: Method, stack: Array<StackTraceElement>): Boolean =
        stack.any { it.className == callback.declaringClass.name && it.methodName == callback.name }
}
