package com.gohj99.galaxywatchhelper.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HookRuntimeStatusTest {
    @Test fun acceptsAtMostOneBootOfDifferenceInEitherDirection() {
        for (boot in 8..10) {
            assertTrue(HookRuntimeStatus.isCurrentSystemMarker("$boot:24658", 9, 12_908_810L))
        }
        for (boot in listOf(7, 11)) {
            assertFalse(HookRuntimeStatus.isCurrentSystemMarker("$boot:24658", 9, 12_908_810L))
        }
    }

    @Test fun stillChecksElapsedTimeAndMarkerFormat() {
        assertTrue(HookRuntimeStatus.isCurrentSystemMarker("8:30000", 9, 25_000L))
        for (marker in listOf("8:30001", "8:0", "8:-5", "", "null", "8:x", "-2:100")) {
            assertFalse(marker, HookRuntimeStatus.isCurrentSystemMarker(marker, 9, 25_000L))
        }
    }

    @Test fun unknownBootCountStillRequiresPlausibleUptime() {
        assertTrue(HookRuntimeStatus.isCurrentSystemMarker("-1:24658", 9, 25_000L))
        assertTrue(HookRuntimeStatus.isCurrentSystemMarker("8:24658", -1, 25_000L))
        assertFalse(HookRuntimeStatus.isCurrentSystemMarker("-1:30001", 9, 25_000L))
    }

    @Test fun documentRequestsStillRequireTheSameBoot() {
        assertFalse(HookRuntimeStatus.isCurrentSystemMarker("8:24658", 9, 25_000L, bootTolerance = 0))
        assertTrue(HookRuntimeStatus.isCurrentSystemMarker("9:24658", 9, 25_000L, bootTolerance = 0))
    }
}
