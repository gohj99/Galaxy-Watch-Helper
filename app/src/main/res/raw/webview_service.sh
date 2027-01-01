#!/system/bin/sh
MODDIR=${0%/*}
BASE="$MODDIR/system/app/WearOSWebview/WearOSWebview.apk"

available() {
  [ -s "$BASE" ] && [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ]
}
enabled() {
  available && [ "$(cat "$MODDIR/mode" 2>/dev/null)" = enhanced ]
}
in_data() {
  path=$(cmd package path --user 0 com.android.webview 2>/dev/null)
  case "$path" in package:/data/app/*) return 0 ;; *) return 1 ;; esac
}

# The settings switch requests an immediate install. At boot, basic mode
# should do no package work, and a working update needs no JVM or timer.
if [ "$1" = --install ]; then
  available || exit 1
  in_data && exit 0
else
  enabled || exit 0
  attempt=0
  while [ "$(getprop sys.boot_completed)" != 1 ]; do
    attempt=$((attempt + 1))
    [ "$attempt" -lt 120 ] || exit 1
    sleep 2
  done
  enabled || exit 0
  in_data && exit 0
  sleep 60
  enabled || exit 0
  in_data && exit 0
  exec > "$MODDIR/provider-install.log" 2>&1
fi

if [ -n "$path" ]; then
  # A scanned system base can use the module's signer/version checks.
  sh "$MODDIR/install-provider.sh" || exit 1
else
  # Before the first mount, PackageManager may not know the package yet.
  # Only install the ABI-selected APK that passed module preflight.
  hash=$(sha256sum "$BASE") || exit 1
  grep -Eq "^${hash%% *}  payload/webview-(arm|arm64)\.apk$" "$MODDIR/payload.sha256" || exit 1
  size=$(stat -c %s "$BASE") && [ "$size" -gt 0 ] || exit 1
  cat "$BASE" | pm install -r --user 0 -S "$size" || exit 1
fi
in_data || { echo 'WebView missing from /data/app after installation' >&2; exit 1; }
