# Only for a disposable SkipAudit36 emulator with the diagnostic APKs already installed.
param(
 [string]$LogDirectory='build\audit-skip',
 [string[]]$Cases=@('youtube-once-yes','youtube-once-no','youtube-deny-no','youtube-deny-yes','youtube-ok-no','youtube-ok-yes')
)
$ErrorActionPreference='Stop'
Set-Location "$PSScriptRoot\..\.."
$root=(Resolve-Path -LiteralPath $LogDirectory).Path
$serial='emulator-5592'
$adb=Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
if((& $adb -s $serial emu avd name | Select-Object -First 1) -ne 'SkipAudit36'){throw 'wrong AVD'}

foreach($case in $Cases){
 if($case -notmatch '^youtube-(once|deny|ok)-(yes|no)$'){throw "Unknown case $case"}
 $provider,$mode,$wave=$case.Split('-')
 $file=Join-Path $root "$case.log"
 & $adb -s $serial shell am instrument -w -r -e provider $provider -e mode $mode -e wave $wave -e class ru.nedotify.app.player.SkipProbe ru.nedotify.app.debug.test/ru.nedotify.app.testing.WaveRestartTestRunner > $file
 Write-Output $case
 Get-Content $file | Select-String 'audit=|Exception|Failure|Error|FAILURES|OK ' | Select-Object -Last 25
 if(!(Select-String 'OK \(1 test\)' $file -Quiet)){throw "Playback check failed in $case"}
}
