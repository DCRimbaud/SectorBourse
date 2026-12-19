[CmdletBinding()]
param(
  [string]$JavacPath,
  [string]$CacheDirectory
)

$ErrorActionPreference = 'Stop'

$flatcVersion = '26.12.11'
$sourceUrl = "https://github.com/google/flatbuffers/archive/refs/tags/v$flatcVersion.zip"
$sourceSha256 = '7eefcb763e8bb200a92559334f6b508eb1635332a1caab9bc8f5aba94d438db7'

$protocolDirectory = $PSScriptRoot
$generatedDirectory = Join-Path $protocolDirectory 'generated\java'

if ([string]::IsNullOrWhiteSpace($CacheDirectory)) {
  if (-not [string]::IsNullOrWhiteSpace($env:CARGO_TARGET_DIR)) {
    $CacheDirectory = Join-Path $env:CARGO_TARGET_DIR 'wp3-protocol-tools'
  } else {
    $CacheDirectory = Join-Path $env:LOCALAPPDATA 'sector-bourse-tools\wp3-protocol'
  }
}

function Resolve-Javac {
  if (-not [string]::IsNullOrWhiteSpace($JavacPath)) {
    if (-not (Test-Path -LiteralPath $JavacPath -PathType Leaf)) {
      throw "javac does not exist: $JavacPath"
    }
    return (Resolve-Path -LiteralPath $JavacPath).Path
  }
  $command = Get-Command javac -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($null -eq $command) {
    throw "javac is not available on PATH"
  }
  return $command.Source
}

$javac = Resolve-Javac
$versionOutput = (& $javac -version | Out-String).Trim()
if ($LASTEXITCODE -ne 0) {
  throw "javac version check failed"
}

$sourceCache = Join-Path $CacheDirectory "flatbuffers-src-v$flatcVersion"
$sourceRoot = Join-Path $sourceCache "flatbuffers-$flatcVersion"
$runtimeDirectory = Join-Path $sourceRoot 'java\src\main\java\com\google\flatbuffers'
if (-not (Test-Path -LiteralPath $runtimeDirectory -PathType Container)) {
  New-Item -ItemType Directory -Force -Path $sourceCache | Out-Null
  $archivePath = Join-Path $sourceCache "flatbuffers-v$flatcVersion.zip"
  if (-not (Test-Path -LiteralPath $archivePath -PathType Leaf)) {
    Invoke-WebRequest -Uri $sourceUrl -OutFile $archivePath
  }
  $actualHash = (Get-FileHash -LiteralPath $archivePath -Algorithm SHA256).Hash.ToLowerInvariant()
  if ($actualHash -ne $sourceSha256) {
    throw "FlatBuffers source archive SHA-256 mismatch: expected $sourceSha256, actual $actualHash"
  }
  Expand-Archive -LiteralPath $archivePath -DestinationPath $sourceCache -Force
}

$runtimeSources = @(Get-ChildItem -LiteralPath $runtimeDirectory -Filter '*.java' -File | Sort-Object Name | ForEach-Object FullName)
$generatedSources = @(Get-ChildItem -LiteralPath $generatedDirectory -Filter '*.java' -File -Recurse | Sort-Object FullName | ForEach-Object FullName)
if ($runtimeSources.Count -eq 0 -or $generatedSources.Count -eq 0) {
  throw "Java sources are missing"
}

$outputRoot = Join-Path $CacheDirectory 'java-compile'
$classes8 = Join-Path $outputRoot 'release8'
$classes17 = Join-Path $outputRoot 'release17'
New-Item -ItemType Directory -Force -Path $classes8, $classes17 | Out-Null

& $javac --release 8 -d $classes8 @runtimeSources @generatedSources
if ($LASTEXITCODE -ne 0) {
  throw "javac --release 8 failed with exit code $LASTEXITCODE"
}
& $javac --release 17 -d $classes17 @runtimeSources @generatedSources
if ($LASTEXITCODE -ne 0) {
  throw "javac --release 17 failed with exit code $LASTEXITCODE"
}

$classes8Count = @(Get-ChildItem -LiteralPath $classes8 -Filter '*.class' -File -Recurse).Count
$classes17Count = @(Get-ChildItem -LiteralPath $classes17 -Filter '*.class' -File -Recurse).Count
Write-Output "javac: $versionOutput"
Write-Output "runtime sources: $($runtimeSources.Count)"
Write-Output "generated sources: $($generatedSources.Count)"
Write-Output "release 8 classes: $classes8Count"
Write-Output "release 17 classes: $classes17Count"
