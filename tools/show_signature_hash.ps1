$ErrorActionPreference = 'Stop'
$java = $env:JAVA_HOME
if (-not $java) { $java = 'C:\Program Files\Android\Android Studio\jbr' }
$keytool = Join-Path $java 'bin\keytool.exe'
$keystore = Join-Path $env:USERPROFILE '.android\debug.keystore'
if (-not (Test-Path $keystore)) {
    Write-Host 'debug.keystore not found. Run build_install.bat once first, then try again.'
    exit 1
}
$der = Join-Path $env:TEMP 'mistdemo_cert.der'
& $keytool -exportcert -alias androiddebugkey -keystore $keystore -storepass android -file $der | Out-Null
$sha1 = [System.Security.Cryptography.SHA1]::Create().ComputeHash([System.IO.File]::ReadAllBytes($der))
Remove-Item $der
$hash = [Convert]::ToBase64String($sha1)
Write-Host ''
Write-Host 'Package name   : jp.demo.mistlocation'
Write-Host "Signature hash : $hash"
Write-Host ''
Write-Host 'Enter both values in Entra ID > App registrations > Authentication > Add a platform > Android.'
Write-Host 'Also add this line to secrets.properties:'
Write-Host "ms.signatureHash=$hash"
