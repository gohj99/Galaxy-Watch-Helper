param(
    [string]$OutputZip = "bugreport-watch-latest.zip"
)

$ErrorActionPreference = "Stop"
$devices = @(& adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\sdevice\s*$" })
if (-not $devices) {
    throw "No online adb device found. Run 'adb devices -l' first."
}

$zipPath = [IO.Path]::GetFullPath($OutputZip)
if (Test-Path -LiteralPath $zipPath) {
    Remove-Item -LiteralPath $zipPath -Force
}

Write-Host "Collecting bugreport to $zipPath ..."
& adb bugreport $zipPath
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $zipPath)) {
    throw "adb bugreport failed"
}

$logPath = [IO.Path]::ChangeExtension($zipPath, ".kernel.log")
$patterns = '(?i)KernelSU|vmap|fixmap|watchdog|panic|dfroot|insmod|unknown symbol|vermagic|invalid module|module loading|BakaSU'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [IO.Compression.ZipFile]::OpenRead($zipPath)
try {
    $output = New-Object Text.StringBuilder
    $entries = $archive.Entries | Where-Object {
        $_.FullName -eq "FS/log/dumpstate_debug_history.lst" -or
        $_.FullName -match '^FS/cache/recovery/last_kmsg(\.\d+)?$'
    }
    foreach ($entry in $entries) {
        [void]$output.AppendLine("===== $($entry.FullName) =====")
        $reader = [IO.StreamReader]::new($entry.Open())
        try {
            $lines = @($reader.ReadToEnd() -split "`n")
            for ($i = 0; $i -lt $lines.Count; $i++) {
                if ($lines[$i] -notmatch $patterns) { continue }
                $start = [Math]::Max(0, $i - 1)
                $end = [Math]::Min($lines.Count - 1, $i + 1)
                for ($j = $start; $j -le $end; $j++) {
                    [void]$output.AppendLine(('{0,6}: {1}' -f ($j + 1), $lines[$j].TrimEnd("`r")))
                }
                [void]$output.AppendLine("...")
            }
        } finally {
            $reader.Dispose()
        }
    }
} finally {
    $archive.Dispose()
}

[IO.File]::WriteAllText($logPath, $output.ToString(), [Text.Encoding]::UTF8)
Write-Host "Filtered kernel diagnostics: $logPath"
Get-Content -LiteralPath $logPath
