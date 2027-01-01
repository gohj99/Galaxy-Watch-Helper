param(
    [string]$Package = "com.gohj99.galaxywatchhelper"
)

$ErrorActionPreference = "Stop"
$devices = @(& adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\sdevice\s*$" })
if (-not $devices) {
    throw "No online adb device found. Run 'adb devices -l' first."
}
$serial = ($devices[0] -split "\s+")[0]
$raw = & adb -s $serial shell service call clipboard 2 s16 $Package null i32 0 2>&1 | Out-String
$parcelTooLarge = $raw -match '(?is)Allocation of size .* above allowed limit|TransactionTooLargeException'

# `service call` prints each UTF-16 pair as one little-endian 32-bit word.
# Decode the parcel words and discard the Binder header before printing the
# selected text. This works on the watch image where cmd clipboard is absent.
$decoded = New-Object System.Text.StringBuilder
if (-not $parcelTooLarge) {
    foreach ($line in ($raw -split "`r?`n")) {
        $colon = $line.IndexOf(':')
        if ($colon -lt 0) { continue }
        $payload = $line.Substring($colon + 1)
        foreach ($token in [regex]::Matches($payload, '(?i)\b[0-9a-f]{8}\b')) {
            $word = [Convert]::ToUInt32($token.Value, 16)
            $bytes = [BitConverter]::GetBytes($word)
            [void]$decoded.Append([Text.Encoding]::Unicode.GetString($bytes))
        }
    }
}
$text = $decoded.ToString()
$text = [regex]::Replace($text, '[\x00-\x08\x0b\x0c\x0e-\x1f]', '')
$text = $text.Trim()
$parcelTooLarge = $parcelTooLarge -or $text -match '(?i)Allocation of size .* above allowed limit'
if ($text -and -not $parcelTooLarge) {
    $text
    exit 0
}

# Some Wear builds reject a large ClipData parcel. Read the current screen so
# the log page stays open and its selectable Compose text remains available.
$remote = "/sdcard/gwh-window.xml"
$local = Join-Path ([IO.Path]::GetTempPath()) "gwh-window-$PID.xml"
try {
    $lastText = $null
    $deadline = [DateTime]::UtcNow.AddSeconds(12)
    do {
        Start-Sleep -Milliseconds 500
        & adb -s $serial shell uiautomator dump $remote *> $null
        & adb -s $serial pull $remote $local *> $null
        if (Test-Path $local) {
            # Read raw XML attributes to preserve Compose text and line breaks.
            $xmlText = Get-Content $local -Raw
            $texts = foreach ($match in [regex]::Matches($xmlText, 'text="([^"]+)"')) {
                $value = [Net.WebUtility]::HtmlDecode($match.Groups[1].Value)
                if ($value -and $value.Trim()) { $value }
            }
            if ($texts) {
                $lastText = $texts -join "`n"
                if ($lastText -match '(?i)=== run started|helper exit:|Root was not detected|Root is available') {
                    $lastText
                    exit 0
                }
            }
        }
    } while ([DateTime]::UtcNow -lt $deadline)

    if ($lastText) { throw "Clipboard was too large and the current screen has no root-run log. Open the GWH run log and retry. Current UI text: $lastText" }
    throw "Clipboard was too large and no selectable GWH run log was available on screen."
} finally {
    Remove-Item $local -Force -ErrorAction SilentlyContinue
}
