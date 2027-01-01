# VPN compile-only platform signatures

These four handwritten Java declarations let GWH compile its concrete
`GwhNetworkAgent` subclass against the hidden platform constructor and override
`onNetworkUnwanted()`. Both signatures were checked against the Android 16 BZF4
and Android 17 CZK2 versions of `framework-connectivity.jar`. These files contain
no firmware code.

`compileVpnApiStubs` and `vpnApiStubsJar` build a temporary JAR under `app/build/`.
It is a `compileOnly` dependency and must never be packaged into the APK. At
runtime, the superclass and argument types come from the device boot classpath.
The module still uses the existing traditional Xposed API 82 entrypoint.

`NetworkAgent` is abstract even though its callback methods have implementations.
Do not instantiate it directly with reflection; instantiate `GwhNetworkAgent`.
