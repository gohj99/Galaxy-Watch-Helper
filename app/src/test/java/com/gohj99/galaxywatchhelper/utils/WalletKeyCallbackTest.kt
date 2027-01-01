package com.gohj99.galaxywatchhelper.utils

import android.view.KeyEvent
import com.android.server.policy.SingleKeyGestureEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@Suppress("UNUSED_PARAMETER")
class WalletKeyCallbackTest {
    private class Legacy {
        fun onLongPress(time: Long, key: KeyEvent) {}
    }

    private class Current {
        fun onKeyGesture(gesture: SingleKeyGestureEvent, key: KeyEvent) {}
    }

    private class Unsupported {
        fun onKeyGesture(time: Long, key: KeyEvent) {}
    }

    @Test fun matchesOnlyTheResolvedCallback() {
        val old = WalletKeyCallback.resolve(Legacy::class.java)
        val current = WalletKeyCallback.resolve(Current::class.java)
        assertEquals("onLongPress", old.name)
        assertEquals("onKeyGesture", current.name)
        val oldFrame = StackTraceElement(Legacy::class.java.name, "onLongPress", null, 1)
        val gesture = StackTraceElement(Current::class.java.name, "onKeyGesture", null, 1)
        val otherRule = StackTraceElement(Legacy::class.java.name, "onKeyGesture", null, 1)
        val otherMethod = StackTraceElement(Current::class.java.name, "onKeyDown", null, 1)
        assertTrue(WalletKeyCallback.isCaller(old, arrayOf(oldFrame)))
        assertTrue(WalletKeyCallback.isCaller(current, arrayOf(otherMethod, gesture)))
        assertFalse(WalletKeyCallback.isCaller(current, arrayOf(otherRule, otherMethod, oldFrame)))
        assertFalse(WalletKeyCallback.isCaller(old, arrayOf(gesture)))
    }

    @Test(expected = NoSuchMethodException::class)
    fun rejectsUnrecognizedOverload() {
        WalletKeyCallback.resolve(Unsupported::class.java)
    }
}
