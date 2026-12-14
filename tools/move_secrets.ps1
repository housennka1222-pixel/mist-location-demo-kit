$ErrorActionPreference = 'Stop'
$src = Join-Path (Split-Path $PSScriptRoot -Parent) 'local.properties'
$dir = Join-Path $env:USERPROFILE '.mist-demo'
$dst = Join-Path $dir 'secrets.properties'
New-Item -ItemType Directory -Force $dir | Out-Null
if (-not (Test-Path $src)) { Write-Host 'local.properties not found.'; exit 1 }

$utf8 = New-Object System.Text.UTF8Encoding($false)   # UTF-8 without BOM
$lines = [System.IO.File]::ReadAllLines($src, $utf8)
$pattern = '^\s*(mist|ms|demo)\.'
$secret = @($lines | Where-Object { $_ -match $pattern })
$rest = @($lines | Where-Object { $_ -notmatch $pattern })

if ($secret.Count -eq 0) {
    Write-Host 'Nothing to move. local.properties has no mist./ms./demo. lines.'
} else {
    $existing = @()
    if (Test-Path $dst) { $existing = [System.IO.File]::ReadAllLines($dst, $utf8) }
    [System.IO.File]::WriteAllLines($dst, [string[]]($existing + $secret), $utf8)
    [System.IO.File]::WriteAllLines($src, [string[]]$rest, $utf8)
    Write-Host "Moved $($secret.Count) line(s) to $dst"
}
Write-Host ''
Write-Host 'From now on, edit this file for tokens and IDs:'
Write-Host "  $dst"
Write-Host 'Opening it in Notepad...'
if (-not (Test-Path $dst)) { [System.IO.File]::WriteAllText($dst, '', $utf8) }
Start-Process notepad.exe $dst
