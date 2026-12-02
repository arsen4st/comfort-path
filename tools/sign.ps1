$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$jdk = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { 'C:/Program Files/Android/Android Studio/jbr' }
$env:JAVA_HOME = $jdk
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA/Android/Sdk" }
$private = Join-Path $env:LOCALAPPDATA 'ComfortPath/signing'
New-Item -Force -ItemType Directory $private | Out-Null
$key = Join-Path $private 'comfort-release.jks'
$secret = Join-Path $private 'credential.xml'
if (!(Test-Path $key) -and !(Test-Path $secret)) {
    $bytes = New-Object byte[] 32
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    $rng.GetBytes($bytes)
    $rng.Dispose()
    $secure = ConvertTo-SecureString ([Convert]::ToBase64String($bytes)) -AsPlainText -Force
    (New-Object PSCredential('comfort', $secure)) | Export-Clixml $secret
}
$env:COMFORT_SIGN_PASS = (Import-Clixml $secret).GetNetworkCredential().Password
try {
    if (!(Test-Path $key)) {
        & "$jdk/bin/keytool" -genkeypair -keystore $key -alias comfort -storetype PKCS12 -keyalg RSA -keysize 3072 -validity 9125 -dname 'CN=Comfort Path University Project' -storepass:env COMFORT_SIGN_PASS
        if ($LASTEXITCODE) { throw 'Key generation failed' }
    }
    $signer = "$sdk/build-tools/36.0.0/apksigner.bat"
    $out = Join-Path $root 'dist'
    New-Item -ItemType Directory -Force $out | Out-Null
    $apk = Join-Path $out 'ComfortPath.apk'
    & $signer sign --ks $key --ks-key-alias comfort --ks-pass env:COMFORT_SIGN_PASS --out $apk "$root/app/build/outputs/apk/release/app-release-unsigned.apk"
    if ($LASTEXITCODE) { throw 'Signing failed' }
    & $signer verify --verbose $apk
    if ($LASTEXITCODE) { throw 'Signature verification failed' }
} finally {
    Remove-Item Env:COMFORT_SIGN_PASS
}
