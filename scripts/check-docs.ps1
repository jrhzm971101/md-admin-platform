$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$forbiddenDirectories = @(
    (Join-Path $root ".docs"),
    (Join-Path $root "agent-platform/docs"),
    (Join-Path $root "data-platform/docs")
)

foreach ($directory in $forbiddenDirectories) {
    if (Test-Path -LiteralPath $directory) {
        throw "Legacy documentation directory is not allowed: $directory"
    }
}

$brokenLinks = @()
Get-ChildItem -LiteralPath $root -Recurse -File -Filter "*.md" |
    Where-Object { $_.FullName -notmatch "\\target\\|\\node_modules\\|\\.git\\" } |
    ForEach-Object {
        $file = $_
        $content = [IO.File]::ReadAllText($file.FullName)
        foreach ($match in [regex]::Matches($content, "\[[^\]]*\]\(([^)]+)\)")) {
            $target = $match.Groups[1].Value.Trim()
            if ($target -match "^(https?:|mailto:|#)") {
                continue
            }

            $target = $target.Split("#")[0]
            if ([string]::IsNullOrWhiteSpace($target)) {
                continue
            }

            $resolved = [IO.Path]::GetFullPath(
                (Join-Path $file.DirectoryName ([Uri]::UnescapeDataString($target)))
            )
            if (-not (Test-Path -LiteralPath $resolved)) {
                $brokenLinks += [pscustomobject]@{
                    File = $file.FullName.Substring($root.Length + 1)
                    Target = $target
                }
            }
        }
    }

if ($brokenLinks.Count -gt 0) {
    $brokenLinks | Format-Table -AutoSize | Out-String | Write-Error
    throw "Found $($brokenLinks.Count) broken Markdown links."
}

Write-Host "Documentation checks passed."
