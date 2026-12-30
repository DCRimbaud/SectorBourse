[CmdletBinding()]
param()

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent $PSScriptRoot
$errors = New-Object System.Collections.Generic.List[string]
$privateDocsMarkers = @(
    'design\README.md',
    'verification\current-handoff.md',
    'reference\github-reference-matrix.md'
)
$presentPrivateDocs = @(
    $privateDocsMarkers |
        Where-Object { Test-Path -LiteralPath (Join-Path $repoRoot "docs\$($_)") -PathType Leaf }
)
$hasPrivateDocs = $presentPrivateDocs.Count -eq $privateDocsMarkers.Count
$hasPublicDocsEntry =
    (Test-Path -LiteralPath (Join-Path $repoRoot 'docs\README.md') -PathType Leaf) -and
    (Test-Path -LiteralPath (Join-Path $repoRoot 'docs\modding\README.md') -PathType Leaf)

function Get-RelativePath {
    param([Parameter(Mandatory = $true)][string]$Path)
    return ([System.IO.Path]::GetRelativePath($repoRoot, $Path) -replace '\\', '/')
}

function Add-MissingAndUnexpected {
    param(
        [Parameter(Mandatory = $true)][string]$Label,
        [Parameter(Mandatory = $true)][string[]]$Expected,
        [Parameter(Mandatory = $true)][string[]]$Actual
    )

    $expectedSet = @($Expected | Sort-Object -Unique)
    $actualSet = @($Actual | Sort-Object -Unique)
    foreach ($item in (Compare-Object $expectedSet $actualSet)) {
        if ($item.SideIndicator -eq '<=') {
            $errors.Add("$Label missing: $($item.InputObject)")
        } else {
            $errors.Add("$Label unexpected: $($item.InputObject)")
        }
    }
}

function Get-FileSha256 {
    param([Parameter(Mandatory = $true)][string]$Path)
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

$toolsRoot = Join-Path $repoRoot 'tools'
$expectedToolScripts = @(
    'audit-docs.ps1',
    'audit-host-adapter-evidence.ps1',
    'audit-java-boundary-inventory.ps1',
    'audit-repository-hygiene.ps1',
    'audit-source-comments.ps1',
    'audit-wp0-baseline.ps1',
    'generate-training-replay.ps1',
    'probe-runtime.ps1',
    'render-redesign-preview.ps1',
    'render-ui-preview.ps1',
    'update-java-file-headers.ps1',
    'update-rust-file-headers.ps1',
    'verify-comment-only-change.ps1',
    'verify-comment-retention.ps1',
    'wp7-mutation-gate.ps1'
)
$actualToolScripts = @(
    Get-ChildItem -LiteralPath $toolsRoot -File -Filter '*.ps1' |
        ForEach-Object { $_.Name }
)
Add-MissingAndUnexpected -Label 'root tool script' -Expected $expectedToolScripts -Actual $actualToolScripts

$expectedToolDirectories = @('native_probe', 'naming', 'training', 'training_replay', 'ui_preview')
$actualToolDirectories = @(
    Get-ChildItem -LiteralPath $toolsRoot -Directory |
        Where-Object {
            Get-ChildItem -LiteralPath $_.FullName -Recurse -File |
                Select-Object -First 1
        } |
        ForEach-Object { $_.Name }
)
Add-MissingAndUnexpected -Label 'tool directory' -Expected $expectedToolDirectories -Actual $actualToolDirectories

if ($presentPrivateDocs.Count -ne 0 -and -not $hasPrivateDocs) {
    $errors.Add('docs must contain all of design, verification, and reference together, or none of them.')
}
if (-not $hasPublicDocsEntry) {
    $errors.Add('docs/README.md and docs/modding/README.md are required.')
}

$previewCount = 0
$candidateHashCount = 0

if ($hasPrivateDocs) {
    $verificationRoot = Join-Path $repoRoot 'docs\verification'
    $verificationFiles = @(Get-ChildItem -LiteralPath $verificationRoot -File)
    $candidateHashes = @($verificationFiles | Where-Object Name -Like 'install-candidate-*.sha256')
    $candidateHashCount = $candidateHashes.Count
    if ($candidateHashes.Count -gt 1) {
        $errors.Add(
            "candidate hash files must be replaced in place; found $($candidateHashes.Count)"
        )
    }
    foreach ($file in $verificationFiles) {
        $allowed =
            $file.Name -in @(
                'MANIFEST.sha256',
                'current-handoff.md',
                'host-adapter-evidence.json',
                'java-boundary-inventory.json',
                'wp0-baseline.json'
            ) -or
            $file.Name -like 'install-candidate-*.sha256'
        if (-not $allowed) {
            $errors.Add("unexpected verification root file: $(Get-RelativePath $file.FullName)")
        }
    }

    $expectedVerificationDirectories = @('1920x1080', 'derived')
    $actualVerificationDirectories = @(
        Get-ChildItem -LiteralPath $verificationRoot -Directory |
            ForEach-Object { $_.Name }
    )
    Add-MissingAndUnexpected -Label 'verification directory' `
        -Expected $expectedVerificationDirectories `
        -Actual $actualVerificationDirectories

    $manifestPath = Join-Path $verificationRoot 'MANIFEST.sha256'
    if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
        $errors.Add('docs/verification/MANIFEST.sha256 is missing')
    } else {
        $manifestHashes = @{}
        foreach ($line in Get-Content -LiteralPath $manifestPath) {
            if ([string]::IsNullOrWhiteSpace($line) -or $line.StartsWith('#')) {
                continue
            }
            if ($line -notmatch '^([0-9a-fA-F]{64})\s{2}(.+)$') {
                $errors.Add("invalid MANIFEST.sha256 line: $line")
                continue
            }
            $hash = $Matches[1].ToLowerInvariant()
            $relative = $Matches[2] -replace '\\', '/'
            if ($manifestHashes.ContainsKey($relative)) {
                $errors.Add("duplicate MANIFEST.sha256 entry: $relative")
            } else {
                $manifestHashes[$relative] = $hash
            }
        }

        $actualPreviewPaths = @(
            foreach ($directory in $expectedVerificationDirectories) {
                $path = Join-Path $verificationRoot $directory
                if (Test-Path -LiteralPath $path) {
                    Get-ChildItem -LiteralPath $path -Recurse -File -Filter '*.png' |
                        ForEach-Object {
                            [System.IO.Path]::GetRelativePath($verificationRoot, $_.FullName) -replace '\\', '/'
                        }
                }
            }
        )
        $actualPreviewPaths = @($actualPreviewPaths | Sort-Object)
        Add-MissingAndUnexpected -Label 'preview manifest entry' `
            -Expected @($manifestHashes.Keys) `
            -Actual $actualPreviewPaths

        foreach ($relative in $manifestHashes.Keys) {
            $path = Join-Path $verificationRoot ($relative -replace '/', '\')
            if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
                continue
            }
            $actualHash = Get-FileSha256 -Path $path
            if ($actualHash -ne $manifestHashes[$relative]) {
                $errors.Add("preview hash mismatch: $relative")
            }
        }
    }

    $docsReferenceRoot = Join-Path $repoRoot 'docs\reference'
    $docsReferenceEntries = @(Get-ChildItem -LiteralPath $docsReferenceRoot -Force)
    foreach ($entry in $docsReferenceEntries) {
        if ($entry.PSIsContainer) {
            if (Get-ChildItem -LiteralPath $entry.FullName -Recurse -File | Select-Object -First 1) {
                $errors.Add("dated reference copy must stay deleted: $(Get-RelativePath $entry.FullName)")
            }
        } elseif ($entry.Name -ne 'github-reference-matrix.md') {
            $errors.Add("unexpected docs/reference file: $(Get-RelativePath $entry.FullName)")
        }
    }

    $docLimits = [ordered]@{
        'docs/verification/current-handoff.md' = 20000
        'docs/design/27-implementation-gap-register.md' = 40000
        'docs/reference/github-reference-matrix.md' = 40000
    }
    foreach ($relative in $docLimits.Keys) {
        $path = Join-Path $repoRoot ($relative -replace '/', '\')
        if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
            $errors.Add("required current document is missing: $relative")
            continue
        }
        $text = Get-Content -LiteralPath $path -Raw
        if ($text.Length -gt $docLimits[$relative]) {
            $errors.Add(
                "$relative is $($text.Length) chars; limit is $($docLimits[$relative]); replace current facts instead of appending history"
            )
        }
        if ($text -match '(?m)^##\s+\d+\.\s+2026-' -or $text -match '(?m)^###\s+\d+\.\d+\s+.*回执') {
            $errors.Add("$relative contains an append-only dated review heading")
        }
    }

    $matrixPath = Join-Path $repoRoot 'docs\reference\github-reference-matrix.md'
    if (Test-Path -LiteralPath $matrixPath) {
        $matrix = Get-Content -LiteralPath $matrixPath -Raw
        if ($matrix -match '(?m)^###\s+2\.\d+\s+') {
            $errors.Add('github-reference-matrix.md contains per-change append-only subsections')
        }
    }

    $reviews = Join-Path $repoRoot 'docs\design\reviews'
    if (Test-Path -LiteralPath $reviews) {
        if (Get-ChildItem -LiteralPath $reviews -Recurse -File | Select-Object -First 1) {
            $errors.Add('docs/design/reviews must stay deleted')
        }
    }

    $previewCount = @(
        Get-ChildItem -LiteralPath (Join-Path $verificationRoot '1920x1080') -File -Filter '*.png'
    ).Count + @(
        Get-ChildItem -LiteralPath (Join-Path $verificationRoot 'derived') -File -Filter '*.png'
    ).Count
}

$referenceRoot = Join-Path $repoRoot 'reference'
if (Test-Path -LiteralPath $referenceRoot) {
    $referenceFiles = @(Get-ChildItem -LiteralPath $referenceRoot -Recurse -File)
    if ($referenceFiles.Count -gt 0) {
        $errors.Add('root reference/ must not retain copied Mod archives or resources')
    }
}

foreach ($forbidden in @('*.jar', '*.zip')) {
    foreach ($file in Get-ChildItem -LiteralPath (Join-Path $repoRoot 'docs') -Recurse -File -Filter $forbidden) {
        $errors.Add("archive asset must not be committed under docs: $(Get-RelativePath $file.FullName)")
    }
}

if (Test-Path -LiteralPath (Join-Path $repoRoot '.git')) {
    $stashes = @(& git -C $repoRoot stash list)
    if ($LASTEXITCODE -ne 0) {
        $errors.Add('git stash list failed')
    } elseif ($stashes.Count -gt 0) {
        $errors.Add("worktree must not keep long-lived stashes: $($stashes.Count)")
    }
}

if ($errors.Count -gt 0) {
    $errors | ForEach-Object { Write-Error $_ }
    exit 1
}

$mode = if ($hasPrivateDocs) { 'private' } else { 'public' }
Write-Output (
    "REPOSITORY_HYGIENE=PASS mode={0} tools={1} dirs={2} previews={3} candidate_hashes={4}" -f
    $mode,
    $actualToolScripts.Count,
    $actualToolDirectories.Count,
    $previewCount,
    $candidateHashCount
)
