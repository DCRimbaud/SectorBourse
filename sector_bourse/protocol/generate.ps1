[CmdletBinding()]
param(
  [string]$FlatcPath,
  [string]$CacheDirectory,
  [switch]$Check
)

$ErrorActionPreference = 'Stop'

$flatcVersion = '26.12.11'
$releaseUrl = "https://github.com/google/flatbuffers/releases/download/v$flatcVersion/Windows.flatc.binary.zip"
$releaseSha256 = '941472ec6cddf8c08ffca6ad93d7b2894bfa58c57bac658ac3f059ecd148bb2f'

$protocolDirectory = $PSScriptRoot
$sectorBourseRoot = Split-Path -Parent $protocolDirectory
$schemaPath = Join-Path $protocolDirectory 'sxb_protocol.fbs'
$rustOutputDirectory = Join-Path $sectorBourseRoot 'rust\crates\sxb-protocol\src\generated'
$rustOutputPath = Join-Path $rustOutputDirectory 'sxb_protocol_generated.rs'
$javaOutputDirectory = Join-Path $protocolDirectory 'generated\java'

if ([string]::IsNullOrWhiteSpace($CacheDirectory)) {
  if (-not [string]::IsNullOrWhiteSpace($env:CARGO_TARGET_DIR)) {
    $CacheDirectory = Join-Path $env:CARGO_TARGET_DIR 'wp3-protocol-tools'
  } else {
    $CacheDirectory = Join-Path $env:LOCALAPPDATA 'sector-bourse-tools\wp3-protocol'
  }
}

function Resolve-Flatc {
  if (-not [string]::IsNullOrWhiteSpace($FlatcPath)) {
    if (-not (Test-Path -LiteralPath $FlatcPath -PathType Leaf)) {
      throw "flatc does not exist: $FlatcPath"
    }
    return (Resolve-Path -LiteralPath $FlatcPath).Path
  }

  if (-not [string]::IsNullOrWhiteSpace($env:FLATC) -and (Test-Path -LiteralPath $env:FLATC -PathType Leaf)) {
    return (Resolve-Path -LiteralPath $env:FLATC).Path
  }

  $toolDirectory = Join-Path $CacheDirectory "flatc-v$flatcVersion"
  $flatcExecutable = Join-Path $toolDirectory 'flatc.exe'
  if (Test-Path -LiteralPath $flatcExecutable -PathType Leaf) {
    return $flatcExecutable
  }

  New-Item -ItemType Directory -Force -Path $toolDirectory | Out-Null
  $archivePath = Join-Path $toolDirectory 'Windows.flatc.binary.zip'
  if (-not (Test-Path -LiteralPath $archivePath -PathType Leaf)) {
    Invoke-WebRequest -Uri $releaseUrl -OutFile $archivePath
  }

  $actualHash = (Get-FileHash -LiteralPath $archivePath -Algorithm SHA256).Hash.ToLowerInvariant()
  if ($actualHash -ne $releaseSha256) {
    throw "flatc archive SHA-256 mismatch: expected $releaseSha256, actual $actualHash"
  }

  Expand-Archive -LiteralPath $archivePath -DestinationPath $toolDirectory -Force
  if (-not (Test-Path -LiteralPath $flatcExecutable -PathType Leaf)) {
    throw "flatc archive did not contain flatc.exe: $flatcExecutable"
  }
  return $flatcExecutable
}

function Invoke-Flatc {
  param([string]$Executable, [string[]]$Arguments)
  & $Executable @Arguments
  if ($LASTEXITCODE -ne 0) {
    throw "flatc failed with exit code $LASTEXITCODE`: $Executable $($Arguments -join ' ')"
  }
}

function Normalize-LineEndings {
  param([string]$Path)
  if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
    throw "generated file is missing: $Path"
  }
  $text = [IO.File]::ReadAllText($Path)
  $normalized = $text.Replace("`r`n", "`n").Replace("`r", "`n")
  $encoding = New-Object System.Text.UTF8Encoding($false)
  [IO.File]::WriteAllText($Path, $normalized, $encoding)
}

$flatc = Resolve-Flatc
$versionOutput = (& $flatc --version | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $versionOutput -notmatch [regex]::Escape($flatcVersion)) {
  throw "flatc version mismatch: expected $flatcVersion, actual '$versionOutput'"
}

if ($Check) {
  $stagingRoot = Join-Path $CacheDirectory "generated-check-v$flatcVersion"
  $stagingRust = Join-Path $stagingRoot 'rust'
  $stagingJava = Join-Path $stagingRoot 'java'
  New-Item -ItemType Directory -Force -Path $stagingRust, $stagingJava | Out-Null
} else {
  New-Item -ItemType Directory -Force -Path $rustOutputDirectory, $javaOutputDirectory | Out-Null
  $stagingRust = $rustOutputDirectory
  $stagingJava = $javaOutputDirectory
}

Invoke-Flatc -Executable $flatc -Arguments @(
  '-o', $stagingRust,
  '--rust',
  '--gen-object-api',
  '--gen-compare',
  $schemaPath
)

Invoke-Flatc -Executable $flatc -Arguments @(
  '-o', $stagingJava,
  '--java',
  '--gen-object-api',
  $schemaPath
)

$generatedRust = Join-Path $stagingRust 'sxb_protocol_generated.rs'
Normalize-LineEndings -Path $generatedRust
Get-ChildItem -LiteralPath $stagingJava -Filter '*.java' -File -Recurse | ForEach-Object {
  Normalize-LineEndings -Path $_.FullName
}

if ($Check) {
  if (-not (Test-Path -LiteralPath $rustOutputPath -PathType Leaf)) {
    throw "checked-in Rust generated file is missing: $rustOutputPath"
  }
  $actualRustHash = (Get-FileHash -LiteralPath $generatedRust -Algorithm SHA256).Hash
  $checkedRustHash = (Get-FileHash -LiteralPath $rustOutputPath -Algorithm SHA256).Hash
  if ($actualRustHash -ne $checkedRustHash) {
    throw "Rust generated file is stale; run generate.ps1 and verify again."
  }

  $expectedJavaFiles = Get-ChildItem -LiteralPath $stagingJava -File -Recurse | ForEach-Object {
    [pscustomobject]@{
      RelativePath = $_.FullName.Substring($stagingJava.Length).TrimStart('\')
      Hash = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash
    }
  }
  $checkedJavaFiles = if (Test-Path -LiteralPath $javaOutputDirectory) {
    Get-ChildItem -LiteralPath $javaOutputDirectory -File -Recurse | ForEach-Object {
      [pscustomobject]@{
        RelativePath = $_.FullName.Substring($javaOutputDirectory.Length).TrimStart('\')
        Hash = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash
      }
    }
  } else {
    @()
  }
  $expectedSummary = $expectedJavaFiles | Sort-Object RelativePath | ForEach-Object { "$($_.RelativePath)=$($_.Hash)" }
  $checkedSummary = $checkedJavaFiles | Sort-Object RelativePath | ForEach-Object { "$($_.RelativePath)=$($_.Hash)" }
  if ((Compare-Object -ReferenceObject $expectedSummary -DifferenceObject $checkedSummary).Count -ne 0) {
    throw "Java generated files are stale; run generate.ps1 and verify again."
  }
  Write-Output "Generated files are current: flatc $flatcVersion"
} else {
  Write-Output "Generated Rust: $rustOutputPath"
  Write-Output "Generated Java: $javaOutputDirectory"
}
