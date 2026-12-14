# Create the release signing key for distribution (run once).
# The key and passwords stay on this PC (%USERPROFILE%\.mist-demo). Never send them in chat.
$ErrorActionPreference = 'Stop'
$java = $env:JAVA_HOME
if (-not $java) { $java = 'C:\Program Files\Android\Android Studio\jbr' }
$keytool = Join-Path $java 'bin\keytool.exe'
$dir = Join-Path $env:USERPROFILE '.mist-demo'
New-Item -ItemType Directory -Force $dir | Out-Null
$jks = Join-Path $dir 'release.jks'
if (Test-Path $jks) { Write-Host "Already exists: $jks  (delete it first if you really want a new key)"; exit 1 }

$alias = 'mistdemo'
$bytes = New-Object byte[] 24
[System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
$pass = [Convert]::ToBase64String($bytes) -replace '[+/=]', 'x'

& $keytool -genkeypair -keystore $jks -alias $alias -keyalg RSA -keysize 2048 -validity 10000 `
    -storepass $pass -keypass $pass -dname 'CN=Mist Location Demo' | Out-Null

$der = Join-Path $env:TEMP 'mistdemo_release.der'
& $keytool -exportcert -alias $alias -keystore $jks -storepass $pass -file $der | Out-Null
$hash = [Convert]::ToBase64String([System.Security.Cryptography.SHA1]::Create().ComputeHash([System.IO.File]::ReadAllBytes($der)))
Remove-Item $der

$b64File = Join-Path $dir 'release.jks.base64.txt'
[System.IO.File]::WriteAllText($b64File, [Convert]::ToBase64String([System.IO.File]::ReadAllBytes($jks)))
$info = Join-Path $dir 'release-key-info.txt'
@"
GitHub > Settings > Secrets and variables > Actions

[Secrets]
ANDROID_KEYSTORE_BASE64 = (contents of $b64File)
ANDROID_KEYSTORE_PASSWORD = $pass
ANDROID_KEY_ALIAS = $alias
ANDROID_KEY_PASSWORD = $pass

[Not secret] Signature hash for Entra ID (Android platform) and config.properties:
ms.signatureHash=$hash
"@ | Set-Content -Path $info -Encoding UTF8

Write-Host ''
Write-Host "Created: $jks"
Write-Host "Signature hash (NOT secret, OK to share): $hash"
Write-Host "Passwords and GitHub settings were saved to: $info"
Write-Host 'Back up release.jks somewhere safe. If it is lost, the app must be re-registered.'
Start-Process notepad.exe $info
