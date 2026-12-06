param(
    [Parameter(Mandatory=$true)][string]$Serial,
    [ValidateSet('manual','startup','warm-map','active-route')][string]$Mode='manual',
    [int[]]$BuildButton,
    [string]$OutputDirectory
)
$ErrorActionPreference='Stop'
$adb = if ($env:ANDROID_HOME) { "$env:ANDROID_HOME/platform-tools/adb.exe" } else { "$env:LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe" }
$package='kg.comfort.path'
$dir=if ($OutputDirectory) { $OutputDirectory } else { Join-Path (Split-Path $PSScriptRoot -Parent) ('dist/profile-'+(Get-Date -Format yyyyMMdd-HHmmss)) }
New-Item -ItemType Directory -Force $dir | Out-Null
function Invoke-Device([string[]]$Arguments) {
    $result=& $adb -s $Serial @Arguments
    if ($LASTEXITCODE) { throw "ADB failed: $($Arguments[0])" }
    $result
}
Invoke-Device @('shell','getprop','ro.product.model') | Out-File "$dir/device.txt"
Invoke-Device @('shell','dumpsys','display') | Out-File "$dir/display.txt"
Invoke-Device @('shell','dumpsys','battery') | Out-File "$dir/battery.txt"
Invoke-Device @('shell','getprop','ro.build.version.release') | Out-File "$dir/android.txt"
if ($Mode -eq 'startup') {
    for ($i=0; $i -lt 5; $i++) {
        Invoke-Device @('shell','am','force-stop',$package) | Out-Null
        Start-Sleep -Milliseconds 750
        Invoke-Device @('shell','am','start','-W','-n',"$package/.MainActivity") | Tee-Object "$dir/startup.txt" -Append
        Start-Sleep -Seconds 2
    }
    exit
}
if ($Mode -ne 'manual') {
    Invoke-Device @('shell','am','start','-W','-n',"$package/.MainActivity") | Out-Null
    $size=Invoke-Device @('shell','wm','size') | Select-Object -Last 1
    if ($size -notmatch '(\d+)x(\d+)') { throw 'Could not read display size' }
    $width=[int]$Matches[1]
    $height=[int]$Matches[2]
    $left=[int]($width*.29)
    $right=[int]($width*.71)
    $y=[int]($height*.39)
    if ($Mode -eq 'active-route') {
        if ($BuildButton.Count -ne 2) { throw 'Pass the build-route button coordinates with -BuildButton' }
    } else {
        Start-Sleep -Seconds 4
    }
    $layers=Invoke-Device @('shell','dumpsys','SurfaceFlinger','--list')
    $layer=$layers | Where-Object { $_ -like 'SurfaceView*kg.comfort.path*BLAST*' } | Select-Object -First 1
    $remote="/data/misc/perfetto-traces/comfort-path-$Mode.pftrace"
    $traceJob=Start-Job -ArgumentList $adb,$Serial,$remote -ScriptBlock {
        param($tool,$device,$path)
        $ErrorActionPreference='Continue'
        & $tool -s $device shell perfetto -o $path -t 14s gfx view sched freq -a kg.comfort.path 2>&1 | ForEach-Object { "$_" }
        if ($LASTEXITCODE) { throw 'Perfetto failed' }
    }
    Start-Sleep -Seconds 2
    try {
        if ($Mode -eq 'active-route') {
            Invoke-Device @('shell','input','tap',"$($BuildButton[0])","$($BuildButton[1])") | Out-Null
        }
        Invoke-Device @('shell','dumpsys','gfxinfo',$package,'reset') | Out-Null
        for ($i=0; $i -lt 5; $i++) {
            $start,$end=if ($i % 2) { $right,$left } else { $left,$right }
            if ($layer) { Invoke-Device @('shell',('dumpsys SurfaceFlinger --latency-clear "'+$layer+'"')) | Out-Null }
            Invoke-Device @('shell','input','swipe',"$start","$y","$end","$y",'900') | Out-Null
            if ($layer) { Invoke-Device @('shell',('dumpsys SurfaceFlinger --latency "'+$layer+'"')) | Out-File "$dir/map-$i.tsv" }
        }
        Invoke-Device @('shell','dumpsys','gfxinfo',$package,'framestats') | Out-File "$dir/frames.txt"
        Invoke-Device @('shell','dumpsys','display') | Out-File "$dir/display-after.txt"
        try {
            Receive-Job -Job $traceJob -Wait
            Invoke-Device @('pull',$remote,"$dir/map.pftrace")
        } catch {
            Write-Warning "Trace unavailable: $_"
        }
    } finally {
        Remove-Job -Job $traceJob -Force
    }
    exit
}
Invoke-Device @('shell','am','force-stop',$package)
Invoke-Device @('shell','am','start','-W','-n',"$package/.MainActivity") | Tee-Object "$dir/startup.txt"
Invoke-Device @('shell','dumpsys','gfxinfo',$package,'reset') | Out-Null
Write-Host 'В течение 20 секунд перемещайте и масштабируйте карту, запустите расчёт и откройте фотоместо.'
Invoke-Device @('shell','perfetto','-o','/data/misc/perfetto-traces/comfort-path.pftrace','-t','20s','gfx','view','sched','freq') | Out-Null
Invoke-Device @('pull','/data/misc/perfetto-traces/comfort-path.pftrace',"$dir/map.pftrace")
Invoke-Device @('shell','dumpsys','gfxinfo',$package,'framestats') | Out-File "$dir/frames.txt"
Write-Host $dir
