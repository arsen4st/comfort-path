param([Parameter(Mandatory=$true)][string]$Serial)
$ErrorActionPreference='Stop'
$adb = if ($env:ANDROID_HOME) { "$env:ANDROID_HOME/platform-tools/adb.exe" } else { "$env:LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe" }
$package='kg.comfort.path'
$dir=Join-Path (Split-Path $PSScriptRoot -Parent) ('dist/profile-'+(Get-Date -Format yyyyMMdd-HHmmss))
New-Item -ItemType Directory -Force $dir | Out-Null
function Invoke-Device([string[]]$Arguments) {
    $result=& $adb -s $Serial @Arguments
    if ($LASTEXITCODE) { throw "ADB failed: $($Arguments[0])" }
    $result
}
Invoke-Device @('shell','getprop','ro.product.model') | Out-File "$dir/device.txt"
Invoke-Device @('shell','dumpsys','display') | Out-File "$dir/display.txt"
Invoke-Device @('shell','am','force-stop',$package)
Invoke-Device @('shell','am','start','-W','-n',"$package/.MainActivity") | Tee-Object "$dir/startup.txt"
Invoke-Device @('shell','dumpsys','gfxinfo',$package,'reset') | Out-Null
Write-Host 'В течение 20 секунд перемещайте и масштабируйте карту, запустите расчёт и откройте фотоместо.'
Invoke-Device @('shell','perfetto','-o','/data/misc/perfetto-traces/comfort-path.pftrace','-t','20s','gfx','view','sched','freq') | Out-Null
Invoke-Device @('pull','/data/misc/perfetto-traces/comfort-path.pftrace',"$dir/map.pftrace")
Invoke-Device @('shell','dumpsys','gfxinfo',$package,'framestats') | Out-File "$dir/frames.txt"
Write-Host $dir
