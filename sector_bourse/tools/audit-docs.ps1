[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent $PSScriptRoot
$docsRoot = Join-Path $repoRoot 'docs'
$errors = New-Object System.Collections.Generic.List[string]
$checkedReferences = 0

$privateDocsMarkers = @(
    'design\README.md',
    'verification\current-handoff.md',
    'reference\github-reference-matrix.md'
)
$presentPrivateDocs = @(
    $privateDocsMarkers |
        Where-Object { Test-Path -LiteralPath (Join-Path $docsRoot $_) -PathType Leaf }
)
$hasPrivateDocs = $presentPrivateDocs.Count -eq $privateDocsMarkers.Count
$hasPublicDocsEntry =
    (Test-Path -LiteralPath (Join-Path $docsRoot 'README.md') -PathType Leaf) -and
    (Test-Path -LiteralPath (Join-Path $docsRoot 'modding\README.md') -PathType Leaf)

if ($presentPrivateDocs.Count -ne 0 -and -not $hasPrivateDocs) {
    $errors.Add('docs must contain all of design, verification, and reference together, or none of them.')
}
if (-not $hasPublicDocsEntry) {
    $errors.Add('docs/README.md and docs/modding/README.md are required.')
}

$markdownFiles = @()
$rootReadme = Join-Path $repoRoot 'README.md'
if (Test-Path -LiteralPath $rootReadme -PathType Leaf) {
    $markdownFiles += Get-Item -LiteralPath $rootReadme
}
$markdownFiles += @(Get-ChildItem -LiteralPath $docsRoot -Recurse -Filter '*.md' -File)

foreach ($file in $markdownFiles) {
    $text = Get-Content -LiteralPath $file.FullName -Raw
    $matches = [regex]::Matches($text, '!?\[[^\]]*\]\(([^)]+)\)')
    $matches += [regex]::Matches($text, '(?m)^\s*-\s+"([^"]+\.md)"\s*$')

    foreach ($match in $matches) {
        $target = $match.Groups[1].Value.Trim()
        if ($target -match '^(https?:|mailto:|#)') {
            continue
        }

        $target = ($target -split '#', 2)[0]
        if ([string]::IsNullOrWhiteSpace($target)) {
            continue
        }

        $checkedReferences++
        $resolved = [System.IO.Path]::GetFullPath((Join-Path $file.DirectoryName $target))
        if (-not (Test-Path -LiteralPath $resolved)) {
            $relativeSource = $file.FullName.Substring($repoRoot.Length + 1)
            $errors.Add("$relativeSource -> $target")
        }
    }
}

if ($hasPrivateDocs) {
    $reviews = Join-Path $docsRoot 'design/reviews'
    if (Test-Path -LiteralPath $reviews) {
        $errors.Add('docs/design/reviews must stay deleted; use Git history for old reviews.')
    }

    $batchVerification = @(
        Get-ChildItem -LiteralPath (Join-Path $docsRoot 'verification') -Filter '*.md' -File |
            Where-Object { $_.Name -ne 'current-handoff.md' }
    )
    foreach ($file in $batchVerification) {
        $errors.Add("Unexpected verification document: $($file.Name)")
    }
}

if ($errors.Count -gt 0) {
    $errors | ForEach-Object { Write-Error $_ }
    exit 1
}

$mode = if ($hasPrivateDocs) { 'private' } else { 'public' }
Write-Output (
    "DOC_AUDIT=PASS mode={0} files={1} references={2}" -f
    $mode,
    $markdownFiles.Count,
    $checkedReferences)
