#requires -Version 7.0
<#
Measures artist coverage using public metadata only. Pass a Soneth JSON export
or a list of artist names and MusicBrainz artist IDs. The requests send artist
names to MusicBrainz or Deezer and artist IDs to ListenBrainz. Normalized
MusicBrainz lookup can also use one recording title and duration for evidence.
Keep a separate checkpoint per source and library export. It contains artist
names and can be reused to retry failures without repeating successful calls.
#>
[CmdletBinding(DefaultParameterSetName='Library')]
param(
    [Parameter(Mandatory, ParameterSetName='Library')][string]$Library,
    [Parameter(Mandatory, ParameterSetName='Artists')][AllowEmptyString()][string[]]$Artist,
    [string]$Checkpoint,
    [ValidateSet('ListenBrainz','Deezer')][string]$Provider = 'ListenBrainz',
    [switch]$NormalizeMissing,
    [switch]$SampleMissing
)
$ErrorActionPreference = 'Stop'
$agent = 'Soneth-coverage/1.0 (https://github.com/PoviceProgrammer/NeDotify-Android)'
$nextRequest = @{}
$lastRadioHeaders = @{}
$lookupResults = @{}
$enhancedResults = @{}
$radioResults = @{}
if ($Checkpoint -and (Test-Path -LiteralPath $Checkpoint)) {
    foreach ($line in Get-Content -LiteralPath $Checkpoint -Encoding utf8) {
        $row = $line | ConvertFrom-Json -AsHashtable
        $cache = switch ($row.phase) {
            'lookup' { $lookupResults }
            'normalized' { $enhancedResults }
            'radio' { $radioResults }
        }
        $cache[$row.input] = $row
    }
}

function Save-Result([hashtable]$Cache, [string]$Phase, [string]$Name, [string]$Status, [string]$Value = '') {
    $row = @{phase=$Phase; input=$Name; status=$Status; value=$Value}
    $Cache[$Name] = $row
    if ($Checkpoint) { Add-Content -LiteralPath $Checkpoint -Encoding utf8 -Value ($row | ConvertTo-Json -Compress) }
}

function Read-Metadata([uri]$Uri) {
    for ($attempt = 0; $attempt -lt 3; $attempt++) {
        $wait = [double]$nextRequest[$Uri.Host] - [Environment]::TickCount64
        if ($wait -gt 0) { Start-Sleep -Milliseconds ([int][Math]::Ceiling($wait)) }
        $nextRequest[$Uri.Host] = [Environment]::TickCount64 + 1100
        try {
            $response = Invoke-WebRequest $Uri -UserAgent $agent -Headers @{Accept='application/json'} -TimeoutSec 20 -SkipHttpErrorCheck
        } catch {
            if ($attempt -eq 2) { throw }
            $nextRequest[$Uri.Host] = [Environment]::TickCount64 + 2000 * ($attempt + 1)
            continue
        }
        $headers = $response.Headers
        if ($Uri.Host -eq 'api.listenbrainz.org') {
            foreach ($name in 'Limit','Remaining','Reset-In','Reset') {
                $lastRadioHeaders[$name] = $headers["X-RateLimit-$name"] -join ''
            }
        }
        $seconds = 0
        if (($headers['X-RateLimit-Remaining'] -join '') -eq '0' -or $response.StatusCode -in 429,503) {
            [void][int]::TryParse(($headers['X-RateLimit-Reset-In'] -join ''), [ref]$seconds)
            $epoch = 0L
            if ($seconds -le 0 -and [long]::TryParse(($headers['X-RateLimit-Reset'] -join ''), [ref]$epoch)) {
                $seconds = [Math]::Max(0L, $epoch - [DateTimeOffset]::UtcNow.ToUnixTimeSeconds())
            }
        }
        if ($response.StatusCode -in 429,503) {
            $retryValue = $headers['Retry-After'] -join ''
            $retrySeconds = 0
            $retryDate = [DateTimeOffset]::MinValue
            if ([int]::TryParse($retryValue, [ref]$retrySeconds)) {
                $seconds = [Math]::Max($seconds, $retrySeconds)
            } elseif ([DateTimeOffset]::TryParse($retryValue, [ref]$retryDate)) {
                $seconds = [Math]::Max($seconds, [int][Math]::Ceiling(($retryDate - [DateTimeOffset]::UtcNow).TotalSeconds))
            }
        }
        if ($seconds -gt 0) {
            $nextRequest[$Uri.Host] = [Math]::Max([long]$nextRequest[$Uri.Host],
                [Environment]::TickCount64 + [long]$seconds * 1000)
        }
        if ($response.StatusCode -eq 204 -or ($response.StatusCode -eq 200 -and
            ($headers['Content-Type'] -join '') -like 'application/json*')) { return $response }
        if ($response.StatusCode -notin 200,429 -and $response.StatusCode -lt 500) { throw "HTTP $($response.StatusCode)" }
        if ($seconds -le 0) { $nextRequest[$Uri.Host] = [Environment]::TickCount64 + 2000 * ($attempt + 1) }
    }
    throw "Request budget exhausted (HTTP $($response.StatusCode))"
}

function Artist-Key([string]$Name) {
    ($Name.Normalize([Text.NormalizationForm]::FormKC) -replace '\s+', ' ').Trim().ToLowerInvariant()
}

function Credit-Names([string]$Credit) {
    foreach ($part in ($Credit -split '(?i)\s+(?:feat(?:uring)?|ft)\.?\s+|\s*;\s*')) {
        $name = Artist-Key ($part -replace '(?i)\s+-\s+Topic\s*$', '')
        if ($name -notin '', 'unknown', 'unknown artist', '<unknown>', 'неизвестный исполнитель', 'various artists') {
            $name
        }
    }
}

function Artist-SearchText([string]$Text) {
    $clean = $Text -replace '[\p{Cf}\uFE0E\uFE0F]', ''
    $clean = $clean -replace '(?i)\s*(?:[-–—]\s*|[[(])(?:official artist channel|official channel|official|vevo)[\])]?$',''
    $clean = $clean -replace '(?<![([])[([]$',''
    $clean = $clean -replace '^@(?=[\p{L}\p{N}])',''
    Artist-Key $clean
}

function Label-Key([string]$Text) {
    $clean = Artist-SearchText $Text
    $clean = ($clean.Normalize([Text.NormalizationForm]::FormD) -replace '([a-z])\p{M}+', '$1').
        Normalize([Text.NormalizationForm]::FormC)
    $key = $clean -replace 'ё','е' -replace '[^\p{L}\p{N}]+',''
    if ($key.Length -lt 3) { return $clean }
    $key
}

$translit = @{
    'а'='a';'б'='b';'в'='v';'г'='g';'д'='d';'е'='e';'ё'='yo';'ж'='zh';'з'='z';'и'='i';'й'='y'
    'к'='k';'л'='l';'м'='m';'н'='n';'о'='o';'п'='p';'р'='r';'с'='s';'т'='t';'у'='u';'ф'='f'
    'х'='kh';'ц'='ts';'ч'='ch';'ш'='sh';'щ'='shch';'ъ'='';'ы'='y';'ь'='';'э'='e';'ю'='yu';'я'='ya'
    'і'='i';'ї'='yi';'є'='ye';'ґ'='g'
}

function Latin-Variant([string]$Name) {
    -join @(foreach ($letter in $Name.ToCharArray()) {
        $value = [string]$letter
        if ($translit.ContainsKey($value)) { $translit[$value] } else { $value }
    })
}

$cyrillic = @{
    shch='щ';yo='ё';zh='ж';kh='х';ts='ц';ch='ч';sh='ш';yu='ю';ya='я';ye='е'
    a='а';b='б';c='к';d='д';e='е';f='ф';g='г';h='х';i='и';j='й';k='к';l='л';m='м'
    n='н';o='о';p='п';q='к';r='р';s='с';t='т';u='у';v='в';w='в';x='кс';y='й';z='з'
}

function Cyrillic-Variant([string]$Name) {
    [regex]::Replace($Name, 'shch|yo|zh|kh|ts|ch|sh|yu|ya|ye|[a-z]', {
        param($letter)
        $cyrillic[$letter.Value]
    })
}

function Search-Literal([string]$Value) {
    '"' + $Value.Replace('\','\\').Replace('"','\"') + '"'
}

function Read-MusicianSearch([string]$Entity, [string]$Query, [int]$Limit) {
    $encoded = [uri]::EscapeDataString($Query)
    $response = Read-Metadata "https://musicbrainz.org/ws/2/${Entity}/?query=$encoded&fmt=json&limit=$Limit"
    $response.Content | ConvertFrom-Json -AsHashtable
}

function Recording-Title([string]$Title, [string]$Name) {
    $titleParts = $Title -split '\s+[-–—|]\s+',2
    if ($titleParts.Count -eq 2 -and (Label-Key $titleParts[0]) -ceq (Label-Key $Name)) { $Title = $titleParts[1] }
    $cleaned = $Title -replace '(?i)\s*(?:[[(](?:official(?: music video| video| audio)?|lyrics?|visualizer)[\])]|[-–—|]\s*(?:official (?:music video|video|audio)|lyrics?|visualizer))\s*$',''
    Artist-Key $cleaned
}

function Find-NormalizedArtist([string]$Name, [object[]]$Tracks) {
    $clean = Artist-SearchText $Name
    $primary = ($clean -split '(?:\s*[,;&]\s*|\s+(?:x|×|feat\.?|ft\.?)\s+|\s+\((?:feat\.?|ft\.?)\s+)',2)[0].Trim()
    $roman = @(Latin-Variant $clean; Latin-Variant ($clean.Replace('ё','е')))
    $cleanWords = ($clean -replace '[^\p{L}\p{N}\s]',' ').Trim() -replace '\s+',' '
    $alternate = @($roman)
    if ($clean -match '[a-z]' -and $clean -notmatch '[\u0400-\u052F]' -and
        @($Tracks | Where-Object title -match '[\u0400-\u052F]').Count) {
        $alternate += Cyrillic-Variant $clean
    }
    $forms = @((@($clean,$cleanWords) + $alternate) | Where-Object { $_ -match '[\p{L}\p{N}]' } | Sort-Object -Unique)
    if (!$forms.Count) { return @{status='unmatched';value=''} }
    $query = ($forms | ForEach-Object {
        $literal = Search-Literal $_
        "(artist:$literal OR alias:$literal)"
    }) -join ' OR '
    $result = Read-MusicianSearch artist $query 60
    if ($null -eq $result.artists) { throw 'Invalid normalized artist search response' }
    $key = Label-Key $clean
    $exact = @($result.artists | Where-Object {
        $labels = @($_.name) + @($_.aliases | ForEach-Object { $_.name })
        @($labels | Where-Object { $_ -and (Label-Key $_) -ceq $key }).Count -gt 0
    } | ForEach-Object { $_.id } | Sort-Object -Unique)
    if ($result.count -le $result.artists.Count -and $exact.Count -eq 1) {
        return @{status='normalized-label'; value=$exact[0]}
    }

    $evidence = $Tracks | Where-Object { $_.durationMs -gt 0 } | ForEach-Object {
        @{title=(Recording-Title $_.title $Name); duration=$_.durationMs}
    } | Where-Object { $_.title -match '[\p{L}\p{N}]{3}' } |
        Sort-Object { $_.title.Length } -Descending | Select-Object -First 1
    if ($evidence) {
        $creditForms = @($forms + @($primary,(Latin-Variant $primary)) |
            Where-Object { $_ -match '[\p{L}\p{N}]' } | Sort-Object -Unique)
        $creditKeys = @($creditForms | ForEach-Object { Label-Key $_ } | Sort-Object -Unique)
        $creditQuery = ($creditForms | ForEach-Object {
            $literal = Search-Literal $_
            "(artistname:$literal OR creditname:$literal)"
        }) -join ' OR '
        $title = Search-Literal $evidence.title
        $recordings = Read-MusicianSearch recording "recording:$title AND ($creditQuery)" 40
        if ($null -eq $recordings.recordings) { throw 'Invalid recording search response' }
        $corroborated = @(foreach ($recording in $recordings.recordings) {
            if (!$recording.length -or [Math]::Abs([long]$recording.length - [long]$evidence.duration) -gt 5000) { continue }
            if ((Recording-Title $recording.title $Name) -cne $evidence.title) { continue }
            $credit = $recording['artist-credit'] | Select-Object -First 1
            if ($credit.artist.id -and ((Label-Key $credit.name) -cin $creditKeys -or
                (Label-Key $credit.artist.name) -cin $creditKeys)) { $credit.artist.id }
        })
        $unique = @($corroborated | Sort-Object -Unique)
        if ($recordings.count -le $recordings.recordings.Count -and $unique.Count -eq 1) {
            return @{status='verified-recording'; value=$unique[0]}
        }
        if ($unique.Count -gt 1) { return @{status='ambiguous'; value=''} }
    }
    $status = if ($exact.Count -gt 0) { 'ambiguous' } else { 'unmatched' }
    @{status=$status;value=''}
}

$trackEvidence = @{}
if ($PSCmdlet.ParameterSetName -eq 'Library') {
    $backup = Get-Content -LiteralPath $Library -Raw -Encoding utf8 | ConvertFrom-Json -AsHashtable
    if ($backup.format -ne 'nedotify-library' -or $null -eq $backup.tracks) { throw 'Expected a Soneth library export' }
    $Artist = @($backup.tracks | ForEach-Object { $_.artist })
    if ($NormalizeMissing -or $SampleMissing) {
        foreach ($track in $backup.tracks) {
            foreach ($name in (Credit-Names $track.artist)) {
                if (!$trackEvidence.ContainsKey($name)) { $trackEvidence[$name] = [Collections.Generic.List[object]]::new() }
                $trackEvidence[$name].Add($track)
            }
        }
    }
}
$names = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
foreach ($credit in $Artist) {
    # Split explicit featured credits. Slashes and commas can belong to a band name.
    foreach ($name in (Credit-Names $credit)) { [void]$names.Add($name) }
}
if ($names.Count -eq 0) { throw 'No artist names in the supplied library' }

if ($SampleMissing) {
    if ($Provider -ne 'ListenBrainz' -or @($names | Where-Object { !$lookupResults.ContainsKey($_) }).Count) {
        throw 'Run the full baseline before sampling its unmatched artist names.'
    }
    $missing = @($names | Where-Object { $lookupResults[$_].status -eq 'unmatched' } | Sort-Object)
    if ($missing.Count -lt 30) { throw 'The baseline contains fewer than 30 unmatched artist names.' }
    $sample = @($missing | Get-Random -Count 30 -SetSeed 20261209)
    foreach ($name in $sample) {
        try {
            $match = Find-NormalizedArtist $name $trackEvidence[$name]
            Save-Result $enhancedResults normalized $name $match.status $match.value
        } catch {
            Save-Result $enhancedResults normalized $name error $_.Exception.Message
        }
        [pscustomobject]@{
            Artist = $name
            Cyrillic = $name -match '[\u0400-\u052F]'
            Collaboration = @($trackEvidence[$name] | Where-Object { $_.artist -match '(?i)\b(feat\.?|ft\.?|featuring)\s|[,;]|\s(?:x|×|&)\s' }).Count -gt 0
            Decoration = $name -match '^@|[\p{Cf}\uFE0E\uFE0F\p{So}†<>_]|\bofficial\b|nightcore'
            Result = $enhancedResults[$name].status
        }
    }
    return
}

if ($Provider -eq 'Deezer') {
    function Read-Deezer([string]$Path) {
        $response = Read-Metadata "https://api.deezer.com$Path"
        $body = $response.Content | ConvertFrom-Json -AsHashtable
        if ($body.error) { throw "Deezer API error $($body.error.code)" }
        if ($null -eq $body.data) { throw 'Invalid Deezer response' }
        $body.data
    }

    foreach ($name in ($names | Sort-Object)) {
        if ($lookupResults[$name] -and $lookupResults[$name].status -ne 'error') { continue }
        try {
            $query = [uri]::EscapeDataString($name)
            $matches = @(Read-Deezer "/search/artist?q=$query&limit=25" |
                Where-Object { (Artist-Key $_.name) -ceq $name } | Sort-Object id -Unique)
            if ($matches.Count -ne 1) {
                $status = if ($matches.Count) { 'ambiguous' } else { 'unmatched' }
                Save-Result $lookupResults lookup $name $status
                continue
            }
            $seedId = $matches[0].id
            $tracks = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
            $failedRelated = $false
            foreach ($related in (Read-Deezer "/artist/$seedId/related?limit=10" | Select-Object -First 10)) {
                if (!$related.id -or $related.id -eq $seedId) { continue }
                try {
                    foreach ($track in (Read-Deezer "/artist/$($related.id)/top?limit=5" | Select-Object -First 5)) {
                        if ($track.id -and $track.artist.id -and $track.artist.id -ne $seedId -and $track.title) {
                            [void]$tracks.Add("$($track.artist.id):$(Artist-Key $track.title)")
                        }
                    }
                } catch { $failedRelated = $true }
                if ($tracks.Count -ge 10) { break }
            }
            if ($failedRelated -and $tracks.Count -lt 10) { throw 'At least one related artist track list failed' }
            Save-Result $lookupResults lookup $name counted $tracks.Count
        } catch {
            Save-Result $lookupResults lookup $name error $_.Exception.Message
        }
    }

    $matched = @($names | Where-Object { $lookupResults[$_].status -eq 'counted' }).Count
    $covered = @($names | Where-Object { $lookupResults[$_].status -eq 'counted' -and [int]$lookupResults[$_].value -ge 10 }).Count
    $errors = @($names | Where-Object { $lookupResults[$_].status -eq 'error' }).Count
    [pscustomobject]@{
        Artists = $names.Count; Matched = $matched; WithTenSimilar = $covered; Errors = $errors
        Ambiguous = @($names | Where-Object { $lookupResults[$_].status -eq 'ambiguous' }).Count
        Unmatched = @($names | Where-Object { $lookupResults[$_].status -eq 'unmatched' }).Count
        CoverageLowerPercent = [Math]::Round(100 * $covered / $names.Count, 2)
        CoverageUpperPercent = [Math]::Round(100 * ($covered + $errors) / $names.Count, 2)
    }
    return
}

$ids = [Collections.Generic.HashSet[string]]::new()
$unmatched = $ambiguous = $lookupErrors = $radioErrors = $covered = 0
foreach ($name in ($names | Sort-Object)) {
    $previous = $lookupResults[$name]
    if ($previous -and $previous.status -ne 'error') {
        switch ($previous.status) {
            'matched' { [void]$ids.Add($previous.value) }
            'ambiguous' { $ambiguous++ }
            'unmatched' { $unmatched++ }
        }
        continue
    }
    $artistId = [Guid]::Empty
    if ($PSCmdlet.ParameterSetName -eq 'Artists' -and [Guid]::TryParseExact($name, 'D', [ref]$artistId)) {
        $id = $artistId.ToString('D')
        Save-Result $lookupResults lookup $name matched $id
        [void]$ids.Add($id)
        continue
    }
    $query = [Uri]::EscapeDataString('artist:"' + $name.Replace('\','\\').Replace('"','\"') + '"')
    try {
        $response = Read-Metadata "https://musicbrainz.org/ws/2/artist/?query=$query&fmt=json&limit=100"
        $result = $response.Content | ConvertFrom-Json -AsHashtable
        if ($null -eq $result.artists) { throw 'Invalid artist search response' }
        $matchesById = @($result.artists | Where-Object {
            $labels = @($_.name) + @($_.aliases | ForEach-Object { $_.name })
            @($labels | Where-Object { $_ -and (Artist-Key $_) -eq $name }).Count -gt 0
        } | ForEach-Object { $_.id } | Sort-Object -Unique)
        if ($result.count -gt $result.artists.Count -or $matchesById.Count -gt 1) {
            Save-Result $lookupResults lookup $name ambiguous
            $ambiguous++
            continue
        }
        if ($matchesById.Count -eq 0) {
            Save-Result $lookupResults lookup $name unmatched
            $unmatched++
            continue
        }
        Save-Result $lookupResults lookup $name matched $matchesById[0]
        [void]$ids.Add($matchesById[0])
    } catch {
        Write-Verbose "MusicBrainz lookup failed: $($_.Exception.Message)"
        Save-Result $lookupResults lookup $name error $_.Exception.Message
        $lookupErrors++
    }
}

if ($NormalizeMissing) {
    $lookupErrors = $unmatched = $ambiguous = 0
    foreach ($name in ($names | Sort-Object)) {
        if ($lookupResults[$name].status -eq 'matched') { continue }
        $previous = $enhancedResults[$name]
        if (!$previous -or $previous.status -eq 'error' -or
            ($previous.status -eq 'unmatched' -and $lookupResults[$name].status -eq 'error')) {
            try {
                $match = Find-NormalizedArtist $name $trackEvidence[$name]
                Save-Result $enhancedResults normalized $name $match.status $match.value
            } catch {
                Save-Result $enhancedResults normalized $name error $_.Exception.Message
            }
        }
        $current = $enhancedResults[$name]
        switch ($current.status) {
            'normalized-label' { [void]$ids.Add($current.value) }
            'verified-recording' { [void]$ids.Add($current.value) }
            'ambiguous' { $ambiguous++ }
            'unmatched' {
                if ($lookupResults[$name].status -eq 'error') { $lookupErrors++ } else { $unmatched++ }
            }
            'error' { $lookupErrors++ }
        }
    }
}
foreach ($id in ($ids | Sort-Object)) {
    $previous = $radioResults[$id]
    if ($previous -and $previous.status -eq 'counted') { continue }
    try {
        $response = Read-Metadata "https://api.listenbrainz.org/1/lb-radio/artist/${id}?mode=easy&max_similar_artists=10&max_recordings_per_artist=5&pop_begin=0&pop_end=100"
        $recordings = [Collections.Generic.HashSet[string]]::new()
        if ($response.StatusCode -eq 200) {
            $groups = $response.Content | ConvertFrom-Json -AsHashtable
            if ($groups -isnot [Collections.IDictionary] -or $groups.Contains('error')) { throw 'Invalid radio response' }
            foreach ($rows in $groups.Values) {
                foreach ($row in $rows) {
                    if ($row.similar_artist_mbid -and $row.similar_artist_mbid -ne $id -and $row.recording_mbid) {
                        [void]$recordings.Add($row.recording_mbid)
                    }
                }
            }
        }
        Save-Result $radioResults radio $id counted $recordings.Count
    } catch {
        Write-Verbose "ListenBrainz radio failed: $($_.Exception.Message)"
        Save-Result $radioResults radio $id error $_.Exception.Message
    }
}
$total = $names.Count
$matchedNames = 0
foreach ($name in $names) {
    $result = $lookupResults[$name]
    if ($NormalizeMissing -and $result.status -ne 'matched') { $result = $enhancedResults[$name] }
    if ($result.status -notin 'matched','normalized-label','verified-recording') { continue }
    $matchedNames++
    $radio = $radioResults[$result.value]
    if ($radio.status -eq 'error') { $radioErrors++ }
    if ($radio.status -eq 'counted' -and [int]$radio.value -ge 10) { $covered++ }
}
[pscustomobject]@{
    Names = $names.Count; Artists = $total; MatchedNames = $matchedNames; MatchedMBIDs = $ids.Count
    Unmatched = $unmatched; Ambiguous = $ambiguous
    LookupErrors = $lookupErrors; RadioErrors = $radioErrors; WithTenSimilar = $covered
    CoverageLowerPercent = [Math]::Round(100 * $covered / $total, 2)
    CoverageUpperPercent = [Math]::Round(100 * ($covered + $lookupErrors + $radioErrors) / $total, 2)
    LastRateLimitHeaders = $lastRadioHeaders
}
