param(
    [Parameter(Mandatory=$true)][string]$Serial,
    [string]$Output = 'dist/shade-benchmark.csv'
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$jdk = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { 'C:/Program Files/Android/Android Studio/jbr' }
$env:JAVA_HOME = $jdk
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA/Android/Sdk" }
$gradleCache = Join-Path $env:USERPROFILE '.gradle/caches/modules-2/files-2.1'
$classes = Join-Path $root 'app/build/tmp/kotlin-classes/release'
if (!(Test-Path "$classes/kg/comfort/path/Shadow.class")) { throw 'Build :app:assembleRelease first' }
$stdlib = (Get-ChildItem "$gradleCache/org.jetbrains.kotlin/kotlin-stdlib/2.2.10" -Recurse -Filter 'kotlin-stdlib-2.2.10.jar' | Select-Object -First 1).FullName
$gson = (Get-ChildItem "$gradleCache/com.google.code.gson/gson/2.11.0" -Recurse -Filter 'gson-2.11.0.jar' | Select-Object -First 1).FullName
$runId = [guid]::NewGuid().ToString('N')
$work = Join-Path $env:TEMP "comfort-shade-$runId"
New-Item -ItemType Directory $work | Out-Null
& "$jdk/bin/javac.exe" --release 8 -classpath "$classes;$stdlib;$gson" -d $work "$PSScriptRoot/ComfortShadeBench.java"
if ($LASTEXITCODE) { throw 'javac failed' }
$core = Get-ChildItem "$classes/kg/comfort/path" -Filter '*.class' |
    Where-Object Name -Match '^(Answer|Trip|Summary|Leg|Point|Walk|Obstacle|Sun|Shadow|ShadowKt)(\$.*)?\.class$' |
    Select-Object -Expand FullName
$artifact = Join-Path $work 'shade.jar'
& "$sdk/build-tools/36.0.0/d8.bat" --min-api 26 --lib "$sdk/platforms/android-36/android.jar" --output $artifact "$work/ComfortShadeBench.class" @core $stdlib $gson
if ($LASTEXITCODE) { throw 'd8 failed' }
$remote = "/data/local/tmp/comfort-shade-$runId"
$adb = "$sdk/platform-tools/adb.exe"
& $adb -s $Serial shell mkdir -p $remote
if ($LASTEXITCODE) { throw 'mkdir failed' }
& $adb -s $Serial push $artifact "$root/app/src/main/assets/objects.json" "$root/app/src/test/resources/walking-candidates.json" "$remote/"
if ($LASTEXITCODE) { throw 'adb push failed' }
& $adb -s $Serial shell chmod 444 "$remote/shade.jar"
if ($LASTEXITCODE) { throw 'chmod failed' }
$parent = Split-Path $Output -Parent
if ($parent) { New-Item -ItemType Directory -Force $parent | Out-Null }
& $adb -s $Serial shell "CLASSPATH=$remote/shade.jar app_process /system/bin ComfortShadeBench $remote/objects.json $remote/walking-candidates.json" | Tee-Object $Output
if ($LASTEXITCODE) { throw 'shade benchmark failed' }
