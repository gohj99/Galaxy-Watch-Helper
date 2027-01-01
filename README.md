# Galaxy Watch Helper

**Settings → App hooks** lists installed apps, including system apps. It requires
root and GWH enabled in Vector. Include Android System in the scope and reboot
the watch after installing or updating GWH.

- **Block launches** rejects activity launches and opening the app from Recents.
- **Block services** rejects new service starts, bindings and automatic restarts.
- Selecting both also blocks background starts, including broadcasts and content
  provider requests. Android System observes saved changes for subsequent requests.
  Existing processes and connections can continue. GWH leaves package state and
  data intact. The current launcher, GWH, System UI, settings storage and the
  Android framework are protected so users can recover.
- **Block swipe to go back** keeps the Back key working. Custom or obfuscated
  gesture handlers may still handle swipes.
- **Custom DPI** accepts 72–1000. Leave it blank to follow the system.

Only swipe and DPI overrides add the selected package to the Vector scope for
the current user. They take effect when that app process restarts. Restoring
defaults clears all four settings and removes only a scope added by this feature.

**Settings → File management provider** enables GWH's root-backed storage provider
and Xposed routing for opening files, saving documents and selecting folders.
The page includes **Open file manager**, which opens a separate Wear Material 3
Activity with folder navigation, file sharing, rename/delete and folder creation.
Other apps receive standard Android file or persistent tree URI permissions for
the selected content. The feature is off by default and uses GWH's existing
Android System scope; reboot after installing/updating GWH to load the hook.
No separate DocumentsUI APK or system role reassignment is required. Source and
implementation notes are in [the DocumentsUI investigation](docs/wear-documentsui-analysis.md).
Local debug assembly, all 27 unit tests and Android lint pass. On-device Xposed
routing, proxy file descriptors and persistent SAF grants still need validation.

The Wear OS app bundles the Magic Mount-rs v4.2.0-980, NeoZygisk v2.4-289 and
Vector v2.2-3080 KernelSU release ZIPs in `app/src/main/assets`. The GWH APK itself is also the Xposed
module: it contains the **Side Key Hook** and optional **App Freeze Fix**
diagnostics, and declares Android System plus its own package as its Vector scopes.

**Settings → WebView support** downloads WearOS-Webview from the
[`gohj99/WearOS-Webview` GitHub Releases](https://github.com/gohj99/WearOS-Webview/releases).
GWH verifies the release checksum and module protocol, installs through KernelSU,
and configures enhanced mode in the staged module before its first reboot. Only
the normal module activation reboot is needed; no extra mode-selection reboot.
The WebView ZIP, APK, native bridges and helper JAR are not bundled in GWH.
The module automatically installs its provider as a system-app update in
`/data/app` after boot. The page can retry this installation, switch modes, and
show diagnostics. Standalone module installation retains basic mode and requires
disabling app module unmount. See [implementation and validation status](docs/wear-webview.md).

Every successful signed Actions build uploads its APK and version metadata as a
30-day artifact, including builds whose `versionName` or `versionCode` already
appears in a GitHub Release. Those duplicate versions do not create or overwrite
a Release. A new version publishes a Release after uploading the same artifact.

The installer provides two separate buttons using `/data/adb/ksud module install`:

1. Install Magic Mount-rs, then reboot the watch.
2. Install NeoZygisk and Vector (including Vector's manager APK), then reboot again.

After the second installation and reboot, enable GWH in Vector, then reboot once
more. The installer shows these reboot instructions below the installation and
enable buttons. All three ZIPs are bundled for offline installation and checked
with SHA-256 before installation.

**Settings → NFC tools** provides two offline installers:

- **Install NFC provider** installs the bundled, unmodified
  [`galaxy_watch_nfc_provide` v1.0.8](https://github.com/gohj99/galaxy_watch_nfc_provide/releases/tag/v1.0.8)
  ZIP through KernelSU. Install the base frameworks (including Magic Mount-rs)
  first, and reboot the watch after installing or upgrading the NFC provider.
- **Install WearNFC** installs the bundled
  [WearNFC v2.5 watch APK](https://github.com/gohj99/WearNFC/releases/tag/v2.5)
  through root using `pm install -r`, preserving existing app data. Grant WearNFC
  root access when first opening it. The phone companion APK is not bundled.

Both installers verify the bundled asset with SHA-256, report installation
errors, and remove their temporary files. The original release assets are in
`app/src/main/assets`; their GPL v3 license, release links, exact hashes, and
corresponding source links are under `app/src/main/assets/licenses`.

Magic Mount-rs uses the unmodified universal ZIP from the
[official v4.2.0 release](https://github.com/Tools-cx-app/meta-magic_mount-rs/releases/tag/v4.2.0),
which includes arm64 and armv7 binaries for different watch generations.
Its GPL v3 license and source links are included under `app/src/main/assets/licenses`.

After installing GWH, open Vector and enable **GalaxyWatchHelper** for
**Android System** and **GalaxyWatchHelper**, then reboot. The app can set `gw_wallet_redirect_target`
from a package name and switch redirection with `gw_wallet_hook_enabled`.
If the standalone **GW Wallet Hook** module was installed before, disable it
in Vector to avoid loading the same hook twice.

The App Freeze Fix setting enables handling of `LAUNCH_TIMEOUT_MSG` only while
the launching-activity wake lock is held. A separate logging switch writes one
file per event under `/data/system/app_freecess_timeout/`, named with the event
time; the log viewer lists and opens those files through root access.

The Settings page also includes **Enable GWH in Vector**. It runs these commands
through root, displays the scope readback, then asks the user to reboot:

```sh
/data/adb/modules/zygisk_vector/cli modules enable com.gohj99.galaxywatchhelper
/data/adb/modules/zygisk_vector/cli scope add com.gohj99.galaxywatchhelper system/0 com.gohj99.galaxywatchhelper/0
/data/adb/modules/zygisk_vector/cli scope ls com.gohj99.galaxywatchhelper
```

`system/0` covers the side-key, Freecess, VPN backend, and VPN consent hooks in
system_server. `com.gohj99.galaxywatchhelper/0` enables the self-injection probe.
No VPN application scope is required.
VPN applications use the restored Binder service and need their own VPN
authorization; they do not need to be added to the Xposed scope.

The combined hook implementation lives at
`app/src/main/java/com/gohj99/galaxywatchhelper/utils/SystemServerHook.kt` and
is loaded by Vector through `app/src/main/assets/xposed_init`.

The settings include an experimental **Restore Wear OS VPN management** option,
off by default. The consent prompt is enabled by default but only takes effect
when this VPN provider switch is enabled. The backend and consent prompt have no model,
firmware, or Android API version whitelist. GWH restores
the app VpnService backend inside system_server using the retained platform JNI
and Connectivity APIs. GWH also reuses its application picker to grant or revoke
ACTIVATE_VPN for one selected VPN app through root, with readback verification.
Reboot is required for service restoration; platform/legacy profiles and lockdown
are unsupported. Device tunnel/network validation remains pending.
See [the implementation, evidence and recovery notes](docs/wear-vpn-restoration.md).
