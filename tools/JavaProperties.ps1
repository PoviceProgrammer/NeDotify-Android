# Decode java.util.Properties escapes in machine-generated SDK paths.
function ConvertFrom-JavaPropertyValue([string]$Value) {
    $result = [Text.StringBuilder]::new()
    for ($i = 0; $i -lt $Value.Length; $i++) {
        $character = $Value[$i]
        if ($character -ne '\') { [void]$result.Append($character); continue }
        $i++
        if ($i -ge $Value.Length) { throw 'Incomplete Java property escape.' }
        switch -CaseSensitive ($Value[$i]) {
            'u' {
                if ($i + 4 -ge $Value.Length -or $Value.Substring($i + 1, 4) -notmatch '^[0-9a-fA-F]{4}$') {
                    throw 'Invalid Java property Unicode escape.'
                }
                [void]$result.Append([char][Convert]::ToInt32($Value.Substring($i + 1, 4), 16))
                $i += 4
            }
            't' { [void]$result.Append("`t") }
            'r' { [void]$result.Append("`r") }
            'n' { [void]$result.Append("`n") }
            'f' { [void]$result.Append([char]12) }
            default { [void]$result.Append($Value[$i]) }
        }
    }
    return $result.ToString()
}
