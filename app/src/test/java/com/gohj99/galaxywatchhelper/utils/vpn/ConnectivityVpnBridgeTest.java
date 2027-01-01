package com.gohj99.galaxywatchhelper.utils.vpn;

import org.junit.Test;

import static org.junit.Assert.*;

public class ConnectivityVpnBridgeTest {
    private static class Jni {
        public static native int createTunTap(boolean tun, boolean carrier, boolean up, String name);
        public static native void bringUpInterface(String name);
        public native int instance(String name);
        public static int javaMethod(String name) { return -1; }
    }

    @Test public void acceptsOnlyVerifiedStaticNativeSignatures() throws Exception {
        assertEquals("createTunTap", ConnectivityVpnBridge.nativeMethod(Jni.class, "createTunTap",
                int.class, boolean.class, boolean.class, boolean.class, String.class).getName());
        assertEquals("bringUpInterface", ConnectivityVpnBridge.nativeMethod(Jni.class,
                "bringUpInterface", void.class, String.class).getName());
        for (String name : new String[] {"instance", "javaMethod", "bringUpInterface", "missing"}) {
            assertThrows(NoSuchMethodException.class,
                    () -> ConnectivityVpnBridge.nativeMethod(Jni.class, name, int.class, String.class));
        }
    }

    @Test public void missingBackendsKeepBothFailureCauses() {
        ClassLoader empty = new ClassLoader(null) {};
        ClassNotFoundException failure = assertThrows(ClassNotFoundException.class,
                () -> VpnTun.resolve(empty, empty, new Object()));
        assertTrue(failure.getMessage().endsWith("ServiceConnectivityJni"));
        assertEquals(1, failure.getSuppressed().length);
        assertTrue(failure.getSuppressed()[0].getMessage().endsWith("connectivity.Vpn"));
    }
}
