#requires -Version 7.0
param(
    [Parameter(Mandatory)][string]$AnalysisInput,
    [Parameter(Mandatory)][string]$FixturePath
)
$ErrorActionPreference = 'Stop'
$inputData = Get-Content -LiteralPath $AnalysisInput -Raw -Encoding utf8 | ConvertFrom-Json -AsHashtable
$agent = 'Soneth-coverage/1.0 (https://github.com/PoviceProgrammer/NeDotify-Android)'
$next = @{}
$errors = @{ListenBrainz=0; Deezer=0}

function Read-Provider([uri]$Uri) {
    for ($attempt=0; $attempt -lt 3; $attempt++) {
        $wait = [double]$next[$Uri.Host] - [Environment]::TickCount64
        if ($wait -gt 0) { Start-Sleep -Milliseconds ([int][Math]::Ceiling($wait)) }
        $next[$Uri.Host] = [Environment]::TickCount64 + 1100
        try {
            $response = Invoke-WebRequest $Uri -Headers @{Accept='application/json'} -UserAgent $agent -TimeoutSec 15 -SkipHttpErrorCheck
            if ($response.StatusCode -eq 204) { return @{} }
            if ($response.StatusCode -eq 200 -and ($response.Headers['Content-Type'] -join '') -like 'application/json*') {
                $body = $response.Content | ConvertFrom-Json -AsHashtable
                if (!$body.error) { return $body }
            }
        } catch { $response = $null }
        $seconds = 0
        $retry = 0
        if ($response) {
            [void][int]::TryParse(($response.Headers['X-RateLimit-Reset-In'] -join ''), [ref]$seconds)
            [void][int]::TryParse(($response.Headers['Retry-After'] -join ''), [ref]$retry)
        }
        $next[$Uri.Host] = [Environment]::TickCount64 + 1000 * [Math]::Max((2 * ($attempt+1)),[Math]::Max($seconds,$retry))
    }
    throw "Provider response exhausted for $($Uri.Host)"
}

$radio = @{}
function Radio-For([string]$Id) {
    if (!$radio.ContainsKey($Id)) {
        $body = Read-Provider "https://api.listenbrainz.org/1/lb-radio/artist/${Id}?mode=easy&max_similar_artists=10&max_recordings_per_artist=5&pop_begin=0&pop_end=100"
        $radio[$Id] = @($body.Values | ForEach-Object { $_ } | Where-Object { $_.recording_mbid -and $_.similar_artist_mbid -ne $Id })
    }
    $radio[$Id]
}

$uncovered = @($inputData.artists | Where-Object { !$_.covered } | Sort-Object name)
$hopCovered = $hopErrors = $noNeighbors = 0
foreach ($seed in ($uncovered | Where-Object mbid)) {
    try {
        $first = @(Radio-For $seed.mbid)
        if (!$first.Count) { $noNeighbors++; continue }
        $second = @(foreach ($id in ($first.similar_artist_mbid | Select-Object -Unique -First 2)) {
            Radio-For $id | Where-Object similar_artist_mbid -ne $seed.mbid
        })
        if (@($second.recording_mbid | Sort-Object -Unique).Count -ge 10) { $hopCovered++ }
    } catch { $hopErrors++ }
}

$candidates = [Collections.Generic.List[object]]::new()
$recordings = [Collections.Generic.HashSet[string]]::new()
$coveredListened = @($inputData.artists | Where-Object { $_.plays -gt 0 } | Sort-Object name)
$lbSeeds = @($coveredListened | Where-Object listenBrainz | Get-Random -Count 6 -SetSeed 20261210)
$dzSeeds = @($coveredListened | Where-Object deezer | Get-Random -Count 6 -SetSeed 20261211)
$recordingIds = @(foreach ($seed in $lbSeeds) {
    try {
        $rows = @(Radio-For $seed.mbid | Sort-Object recording_mbid -Unique)
        $rows | Get-Random -Count 2 | ForEach-Object { $_.recording_mbid }
    } catch { $errors.ListenBrainz++ }
}) | Sort-Object -Unique
if (@($recordingIds).Count) {
    try {
        $body = Read-Provider ('https://api.listenbrainz.org/1/metadata/recording/?inc=artist&recording_mbids=' + ($recordingIds -join ','))
        foreach ($id in $recordingIds) {
            $row = $body[$id]
            if (!$row.recording.name -or !$row.artist.name) { $errors.ListenBrainz++; continue }
            $key = "$($row.artist.name)|$($row.recording.name)".ToLowerInvariant()
            if ($recordings.Add($key)) {
                $candidates.Add(@{provider='ListenBrainz'; id=$id; title=$row.recording.name; artist=$row.artist.name; durationMs=([long]$row.recording.length)})
            }
        }
    } catch { $errors.ListenBrainz++ }
}
foreach ($seed in $dzSeeds) {
    try {
        $search = Read-Provider ('https://api.deezer.com/search/artist?limit=25&q=' + [uri]::EscapeDataString($seed.name))
        $matched = @($search.data | Where-Object { $_.name.Trim().Normalize('FormKC').ToLowerInvariant() -eq $seed.name } | Sort-Object id -Unique)
        if ($matched.Count -ne 1) { $errors.Deezer++; continue }
        $id = $matched[0].id
        $related = Read-Provider "https://api.deezer.com/artist/$id/related?limit=10"
        foreach ($rel in ($related.data | Where-Object { $_.id -ne $id } | Get-Random -Count 2)) {
            $tracks = Read-Provider "https://api.deezer.com/artist/$($rel.id)/top?limit=5"
            $candidate = $tracks.data | Where-Object { $_.artist.id -ne $id } | Get-Random -Count 1
            if (!$candidate) { continue }
            $key = "$($candidate.artist.name)|$($candidate.title)".ToLowerInvariant()
            if ($recordings.Add($key)) {
                $candidates.Add(@{provider='Deezer'; id=[string]$candidate.id; title=$candidate.title; artist=$candidate.artist.name; durationMs=([long]$candidate.duration * 1000)})
            }
        }
    } catch { $errors.Deezer++ }
}
$fallback = @(foreach ($seed in ($uncovered | Get-Random -Count 24 -SetSeed 20261212)) {
    $track = $inputData.seeds | Where-Object { $_.name -eq $seed.name } |
        Sort-Object { $_.source -ne 'youtube' } | Select-Object -First 1
    @{id=$track.id; source=$track.source; title=$track.title; artist=$seed.name; durationMs=$track.durationMs}
})
@{candidates=$candidates; seeds=$fallback} | ConvertTo-Json -Depth 4 -Compress | Set-Content -LiteralPath $FixturePath -Encoding utf8
[pscustomobject]@{
    Uncovered=$uncovered.Count; HopEligible=@($uncovered | Where-Object mbid).Count
    SecondHop=$hopCovered; HopErrors=$hopErrors; NoNeighbors=$noNeighbors
    ListenBrainzCandidates=@($candidates | Where-Object provider -eq ListenBrainz).Count
    DeezerCandidates=@($candidates | Where-Object provider -eq Deezer).Count
    MetadataErrors=$errors; YouTubeSeedSample=$fallback.Count
}
