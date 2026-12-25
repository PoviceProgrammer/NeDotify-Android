param([string]$StagingProject='build\audit-skip\project')
$ErrorActionPreference='Stop'
Set-Location "$PSScriptRoot\..\.."
$dest=$StagingProject
if(Test-Path $dest){throw 'Use a fresh staging directory'}
New-Item -ItemType Directory "$dest\app" | Out-Null
Copy-Item gradle,gradlew.bat,gradle.properties,*.gradle,*.lockfile,local.properties,lint.xml $dest -Recurse
Copy-Item app/src,app/schemas,app/build.gradle,app/gradle.lockfile,app/proguard-rules.pro "$dest\app" -Recurse
$base="$dest\app\src\main\java\ru\nedotify\app"
$f=Resolve-Path "$base\player\PlaybackService.kt"
$t=[IO.File]::ReadAllText((Resolve-Path app/src/main/java/ru/nedotify/app/player/PlaybackService.kt))
$t=$t.Replace('super.onCreate()', 'super.onCreate(); Probe.service=this').Replace('val track=repository.track(it.mediaId)', 'val track=Probe.track(it.mediaId)?:repository.track(it.mediaId)')
$t=$t.Replace('ready ?: repository.resolveWaveAudio(track, waveAccess.audioSources)', 'ready ?: Probe.resolve(track,"wave") ?: repository.resolveWaveAudio(track, waveAccess.audioSources)')
$t=$t.Replace('repository.recoverPlayback(track,retry.failedSource) else repository.resolve(track)', '(Probe.resolve(track,retry.failedSource)?:repository.recoverPlayback(track,retry.failedSource)) else (Probe.resolve(track,null)?:repository.resolve(track))')
$t=$t.Replace('override fun onPlayerError(error:PlaybackException) {','override fun onPlayerError(error:PlaybackException) { Probe.log("error "+error.errorCodeName+" pos="+player.currentPosition)')
$i=$t.IndexOf('override fun onCreate()')
$t=$t.Insert($i,@'
fun auditStart(wave:Boolean) {
    restore?.cancel()
    decks.setMediaItems(Probe.items(wave))
    if(wave) waveRun=newWave(SystemClock.elapsedRealtime()).apply {
        initialized=true
        nextPool=Long.MAX_VALUE
        nextAttempt=Long.MAX_VALUE
    }
    decks.prepare()
    decks.play()
}
fun auditState()=listOf(player.currentMediaItem?.mediaId,player.currentPosition,player.playbackState,player.isPlaying,player.duration).joinToString(" ")
    
'@)
[IO.File]::WriteAllText($f,$t)
$f=Resolve-Path "$base\data\Sources.kt"
[IO.File]::WriteAllText($f,[IO.File]::ReadAllText($f).Replace('MediaHttp.playbackClient(mediaHttp)','MediaHttp.playbackClient(mediaHttp.newBuilder().addInterceptor(ru.nedotify.app.player.Probe).build())'))
Copy-Item "$PSScriptRoot\Probe.kt" "$base\player"
Copy-Item "$PSScriptRoot\SkipProbe.kt" "$dest\app\src\androidTest\java"
