package com.gohj99.galaxywatchhelper.utils.vpn;

import android.net.LinkAddress;
import android.os.ParcelFileDescriptor;
import android.system.Os;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.List;

/** Connectivity APEX TUN primitive for systems that removed the server-side Vpn class. */
final class ConnectivityVpnBridge extends VpnTun {
    private final Object netd;
    private final Method create, up, down, setMtu, addAddress, delAddress;
    private int nextIndex;

    ConnectivityVpnBridge(ClassLoader system, ClassLoader connectivity, Object netd)
            throws ReflectiveOperationException {
        this.netd = netd;
        // Use the running service's loader. Loading a second copy of the APEX breaks JNI binding.
        Class<?> jni = Class.forName(
                "android.net.connectivity.com.android.net.module.util.ServiceConnectivityJni",
                false, connectivity);
        create = nativeMethod(jni, "createTunTap", int.class,
                boolean.class, boolean.class, boolean.class, String.class);
        up = nativeMethod(jni, "bringUpInterface", void.class, String.class);
        Class<?> api = Class.forName("android.net.INetd", false, system);
        if (!api.isInstance(netd)) throw new IllegalStateException("INetd class loader mismatch");
        setMtu = api.getMethod("interfaceSetMtu", String.class, int.class);
        addAddress = api.getMethod("interfaceAddAddress", String.class, String.class, int.class);
        delAddress = api.getMethod("interfaceDelAddress", String.class, String.class, int.class);
        down = Class.forName("com.android.net.module.util.NetdUtils", false, system)
                .getMethod("setInterfaceDown", api, String.class);
        if (!Modifier.isStatic(down.getModifiers()) || down.getReturnType() != void.class) {
            throw new NoSuchMethodException("NetdUtils.setInterfaceDown ABI mismatch");
        }
        if (!isUp("lo")) throw new IllegalStateException("Connectivity loopback preflight failed");
    }

    static Method nativeMethod(Class<?> type, String name, Class<?> result, Class<?>... args)
            throws NoSuchMethodException {
        Method method = type.getDeclaredMethod(name, args);
        if (!Modifier.isNative(method.getModifiers()) || !Modifier.isStatic(method.getModifiers())
                || method.getReturnType() != result) throw new NoSuchMethodException(name + " ABI mismatch");
        method.setAccessible(true);
        return method;
    }

    @Override synchronized Opened open(int mtu) {
        String name;
        do {
            name = "tun" + Integer.toUnsignedString(nextIndex++);
        } while (Os.if_nametoindex(name) != 0);
        // Same three flags as TestNetworkManager.createTunInterface on CZK2. Only allocate
        // the TUN here. The existing VPN NetworkAgent owns routing and user isolation.
        int raw = (Integer) VpnPlatform.invoke(create, null, true, true, true, name);
        if (raw < 0) throw new IllegalStateException("Connectivity returned an invalid TUN descriptor");
        ParcelFileDescriptor fd = ParcelFileDescriptor.adoptFd(raw);
        try {
            if (Os.if_nametoindex(name) == 0) throw new IllegalStateException("Missing TUN " + name);
            if (mtu > 0) VpnPlatform.invoke(setMtu, netd, name, mtu);
            return new Opened(fd, name);
        } catch (RuntimeException | Error failure) {
            closeFailedOpen(fd, failure);
            throw failure;
        }
    }

    @Override void configure(String iface, List<LinkAddress> addresses) {
        for (LinkAddress link : addresses) {
            address(true, iface, link.getAddress().getHostAddress(), link.getPrefixLength());
        }
        VpnPlatform.invoke(up, null, iface);
        if (!isUp(iface)) throw new IllegalStateException("TUN did not come up: " + iface);
    }

    @Override boolean address(boolean add, String iface, String address, int prefix) {
        VpnPlatform.invoke(add ? addAddress : delAddress, netd, iface, address, prefix);
        return true;
    }

    @Override boolean isUp(String iface) {
        try {
            NetworkInterface device = NetworkInterface.getByName(iface);
            return device != null && device.isUp();
        } catch (SocketException error) {
            if (Os.if_nametoindex(iface) == 0) return false;
            throw new IllegalStateException("Cannot inspect " + iface, error);
        }
    }

    @Override void reset(String iface) {
        if (Os.if_nametoindex(iface) != 0) VpnPlatform.invoke(down, null, netd, iface);
    }
}
