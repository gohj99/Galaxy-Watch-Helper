# Run immediately after a physical long press. Reads settings and buffered logs
# only. No root, simulated keys, log clearing, or changes to the watch.
param([string]$Serial)

$ErrorActionPreference = 'Stop'
$deviceArgs = @()
if ($Serial) { $deviceArgs = @('-s', $Serial) }

function Read-WatchAdb([string[]]$Command) {
    $result = & adb @deviceArgs @Command
    if ($LASTEXITCODE -ne 0) { throw "adb $($Command[0]) failed. Check 'adb devices -l' and use -Serial for multiple devices." }
    $result
}

if ((Read-WatchAdb @('get-state')) -ne 'device') { throw 'Watch is not online.' }
foreach ($prop in 'ro.product.model','ro.build.version.release','ro.build.version.sdk','ro.build.version.incremental') {
    "$prop = $(Read-WatchAdb @('shell','getprop',$prop))"
}
$settings = @{}
foreach ($key in 'boot_count','gw_gwh_system_hook_marker','gw_wallet_hook_enabled','gw_wallet_redirect_target') {
    $settings[$key] = Read-WatchAdb @('shell','settings','get','global',$key)
    "$key = $($settings[$key])"
}
if ($settings.gw_wallet_hook_enabled -eq '0') { 'Redirect is switched off.' }
if ($settings.gw_wallet_redirect_target -notmatch '^[^/]+/[^/]+$') { 'No valid target component saved.' }
if ($settings.gw_gwh_system_hook_marker -match '^(\d+):\d+$' -and
    $settings.boot_count -match '^[0-9]+$') {
    $markerBoot = $settings.gw_gwh_system_hook_marker.Split(':')[0]
    if ($markerBoot -ne $settings.boot_count) { 'Boot counter differs. Early startup can record the previous count. Check the side-key logs.' }
}

'--- GWH side-key registration and errors (buffered) ---'
$hook = @(Read-WatchAdb @('logcat','-d','-v','threadtime','-s','GWSystemServerHook:V') |
    Where-Object { $_ -match 'side-key hook|BackKeyRule|PhoneWindowManagerExt|deoptimizeMethod|NoSuch(Method|Field)|ClassNotFound|LinkageError' } |
    Select-Object -Last 15)
if ($hook.Count) { $hook } else { 'No registration evidence in buffer. This alone is inconclusive.' }

'--- Recent key and wallet events (check timestamps) ---'
$events = @(Read-WatchAdb @('logcat','-d','-v','threadtime','-s','GWSystemServerHook:V',
    'SingleKeyGesture:V','PhoneWindowManagerExt:V','PhoneWindowManager:V','ActivityTaskManager:V',
    'ActivityManager:V','SamsungPayManager:V') |
    Where-Object { $_ -match 'Side-key shortcut|KEYCODE_STEM_PRIMARY|keyCode\s*=\s*264\b|BackKeyRule|PhoneWindowManager\S*\.startActivityAsUser|samsung pay state|CHECK_AND_LAUNCH_WALLET|WalletLaunchReceiver|ActivityTaskManager: START .*samsungpay\.gear' } |
    Select-Object -Last 30)
if ($events.Count) {
    $events -replace '\b(dat|clip|extras)=\S+', '$1=[redacted]'
} else { 'No matching events. Reproduce the long press and run again immediately.' }
