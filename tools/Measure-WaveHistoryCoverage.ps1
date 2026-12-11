#requires -Version 7.0
param(
    [Parameter(Mandatory)][string]$Library,
    [Parameter(Mandatory)][string]$ListenBrainzCheckpoint,
    [Parameter(Mandatory)][string]$DeezerCheckpoint,
    [string]$AnalysisInput
)
$ErrorActionPreference = 'Stop'
$backup = Get-Content -LiteralPath $Library -Raw -Encoding utf8 | ConvertFrom-Json -AsHashtable
if ($backup.format -ne 'nedotify-library') { throw 'Expected a Soneth library export' }

function Read-Checkpoint([string]$Path) {
    $result = @{}
    foreach ($line in Get-Content -LiteralPath $Path -Encoding utf8) {
        $row = $line | ConvertFrom-Json -AsHashtable
        $result["$($row.phase) $($row.input)"] = $row
    }
    return $result
}

function Artist-Names([string]$Credit) {
    foreach ($part in ($Credit -split '(?i)\s+(?:feat(?:uring)?|ft)\.?\s+|\s*;\s*')) {
        $name = (($part -replace '(?i)\s+-\s+Topic\s*$','').Normalize('FormKC') -replace '\s+',' ').Trim().ToLowerInvariant()
        if ($name -notin '', 'unknown', 'unknown artist', '<unknown>', 'неизвестный исполнитель', 'various artists') { $name }
    }
}

$lb = Read-Checkpoint $ListenBrainzCheckpoint
$dz = Read-Checkpoint $DeezerCheckpoint
$tracks = @{}
$artists = @{}
foreach ($track in $backup.tracks) {
    $track.artists = @(Artist-Names $track.artist)
    $tracks[$track.id] = $track
    foreach ($name in $track.artists) {
        if ($artists[$name]) { continue }
        $row = $lb["lookup $name"]
        if ($row.status -ne 'matched') { $row = $lb["normalized $name"] }
        $mbid = if ($row.status -in 'matched','normalized-label','verified-recording') { $row.value } else { '' }
        $radio = $lb["radio $mbid"]
        $listenBrainz = $radio.status -eq 'counted' -and [int]$radio.value -ge 10
        $deezer = $dz["lookup $name"].status -eq 'counted' -and [int]$dz["lookup $name"].value -ge 10
        $artists[$name] = @{name=$name; mbid=$mbid; listenBrainz=$listenBrainz; deezer=$deezer; plays=0; covered=($listenBrainz -or $deezer)}
    }
}

function Eligible-Track($Listen) {
    $track = $tracks[$Listen.trackId]
    if (!$track -or $Listen.id -like 'desktop:*') { return }
    $threshold = if ($track.durationMs -gt 0) { [Math]::Min(30000,[Math]::Max(3000,[long]$track.durationMs -shr 1)) } else { 30000 }
    if ($Listen.listenedMs -ge $threshold) { $track }
}

$history = @($backup.history | Sort-Object startedAt)
$meaningful = @($history | Where-Object { Eligible-Track $_ })
foreach ($listen in $meaningful) {
    foreach ($name in $tracks[$listen.trackId].artists) { $artists[$name].plays++ }
}
$qualified = @($meaningful | Where-Object {
    @($tracks[$_.trackId].artists | Where-Object { $artists[$_].covered }).Count -gt 0
})
$uncovered = @($artists.Values | Where-Object { !$_.covered } | Sort-Object name)
$neighborTracks = @{}
foreach ($artist in $artists.Values) { $neighborTracks[$artist.name] = [Collections.Generic.HashSet[string]]::new() }
function Add-Neighbors($Anchor,[object[]]$Neighbors) {
    if (!$Anchor) { return }
    foreach ($name in $Anchor.artists) {
        if (!$neighborTracks.ContainsKey($name)) { continue }
        foreach ($candidate in $Neighbors) {
            if (!$candidate -or !$candidate.artists.Count -or $name -in $candidate.artists) { continue }
            $key = "$($candidate.artists[0])|$($candidate.title.Normalize('FormKC').Trim().ToLowerInvariant())"
            [void]$neighborTracks[$name].Add($key)
        }
    }
}
for ($i = 0; $i -lt $meaningful.Count; $i++) {
    $anchor = $meaningful[$i]
    $nearby = @(for ($j = [Math]::Max(0,$i-5); $j -le [Math]::Min($i+5,$meaningful.Count-1); $j++) {
        if ($i -ne $j -and [Math]::Abs([long]$anchor.startedAt - [long]$meaningful[$j].startedAt) -le 1800000) {
            $tracks[$meaningful[$j].trackId]
        }
    })
    Add-Neighbors $tracks[$anchor.trackId] $nearby
}
$historyReady = @($uncovered | Where-Object { $neighborTracks[$_.name].Count -ge 10 }).Count
foreach ($playlist in $backup.playlists) {
    $ids = $playlist.trackIds
    for ($i = 0; $i -lt $ids.Count; $i++) {
        $nearby = @(for ($j = [Math]::Max(0,$i-5); $j -le [Math]::Min($i+5,$ids.Count-1); $j++) {
            if ($i -ne $j) { $tracks[$ids[$j]] }
        })
        Add-Neighbors $tracks[$ids[$i]] $nearby
    }
}
$covered = @($artists.Values | Where-Object covered).Count
$groups = $artists.Values | Group-Object {
    @(
        if ($_.listenBrainz) { 'ListenBrainz' }
        if ($_.deezer) { 'Deezer' }
        if ($neighborTracks[$_.name].Count -ge 10) { 'History' }
    ) -join '+'
}
$union = @($artists.Values | Where-Object { $_.covered -or $neighborTracks[$_.name].Count -ge 10 }).Count
$unionListens = @($history | Where-Object {
    $_.listenedMs -gt 0 -and @($tracks[$_.trackId].artists | Where-Object {
        $artists[$_].covered -or $neighborTracks[$_].Count -ge 10
    }).Count -gt 0
}).Count
$qualifiedAll = @($history | Where-Object {
    $_.listenedMs -gt 0 -and @($tracks[$_.trackId].artists | Where-Object { $artists[$_].covered }).Count -gt 0
}).Count
if ($AnalysisInput) {
    $sourceSeeds = @($tracks.Values | Where-Object { $_.artists.Count -and $_.sourceId } | Sort-Object id |
        ForEach-Object { @{source=$_.source; id=$_.sourceId; name=$_.artists[0]; title=$_.title; durationMs=$_.durationMs} })
    @{artists=@($artists.Values | Sort-Object name); seeds=$sourceSeeds} | ConvertTo-Json -Depth 4 |
        Set-Content -LiteralPath $AnalysisInput -Encoding utf8
}
[pscustomobject]@{
    Artists=$artists.Count; CoveredArtists=$covered; Listens=$history.Count; CoveredAllListens=$qualifiedAll
    MeaningfulListens=$meaningful.Count; CoveredListens=$qualified.Count; UncoveredArtists=$uncovered.Count
    LocalHistory=$historyReady; LocalHistoryAndPlaylists=@($uncovered | Where-Object { $neighborTracks[$_.name].Count -ge 10 }).Count
    UncoveredWithMBID=@($uncovered | Where-Object mbid).Count
    UnionArtists=$union; UnionListens=$unionListens
    CoverageGroups=@($groups | ForEach-Object { @{Sources=$_.Name; Artists=$_.Count} })
}
