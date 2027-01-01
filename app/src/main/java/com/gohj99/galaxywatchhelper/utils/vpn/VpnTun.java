package com.gohj99.galaxywatchhelper.utils.vpn;

import android.net.LinkAddress;
import android.os.ParcelFileDescriptor;

import java.io.IOException;
import java.util.List;

/** A TUN belongs to its file descriptor. Transfer both to the session together. */
abstract class VpnTun {
    static final class Opened {
        final ParcelFileDescriptor fd;
        final String name;

        Opened(ParcelFileDescriptor fd, String name) {
            this.fd = fd;
            this.name = name;
        }
    }

    static VpnTun resolve(ClassLoader system, ClassLoader connectivity, Object netd)
            throws ReflectiveOperationException {
        try {
            return new NativeVpnBridge(system);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException legacyFailure) {
            try {
                return new ConnectivityVpnBridge(system, connectivity, netd);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
                failure.addSuppressed(legacyFailure);
                throw failure;
            }
        }
    }

    static void closeFailedOpen(ParcelFileDescriptor fd, Throwable error) {
        try { fd.close(); } catch (IOException cleanup) { error.addSuppressed(cleanup); }
    }

    abstract Opened open(int mtu);
    abstract void configure(String iface, List<LinkAddress> addresses);
    abstract boolean isUp(String iface);
    abstract void reset(String iface);
    abstract boolean address(boolean add, String iface, String address, int prefix);
}
