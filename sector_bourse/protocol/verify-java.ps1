[CmdletBinding()]
param(
  [string]$JavacPath,
  [string]$JavaPath,
  [string]$CacheDirectory
)

$ErrorActionPreference = 'Stop'

$flatcVersion = '26.12.11'
$sourceUrl = "https://github.com/google/flatbuffers/archive/refs/tags/v$flatcVersion.zip"
$sourceSha256 = '7eefcb763e8bb200a92559334f6b508eb1635332a1caab9bc8f5aba94d438db7'

$protocolDirectory = $PSScriptRoot
$generatedDirectory = Join-Path $protocolDirectory 'generated\java'
$testDirectory = Join-Path $protocolDirectory 'tests\java'
$schemaPath = Join-Path $protocolDirectory 'sxb_protocol.fbs'
$goldenDirectory = Join-Path $protocolDirectory 'golden'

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

function Resolve-Java {
  if (-not [string]::IsNullOrWhiteSpace($JavaPath)) {
    if (-not (Test-Path -LiteralPath $JavaPath -PathType Leaf)) {
      throw "java does not exist: $JavaPath"
    }
    return (Resolve-Path -LiteralPath $JavaPath).Path
  }

  $javacDirectory = Split-Path -Parent $javac
  foreach ($candidate in @((Join-Path $javacDirectory 'java.exe'), (Join-Path $javacDirectory 'java'))) {
    if (Test-Path -LiteralPath $candidate -PathType Leaf) {
      return (Resolve-Path -LiteralPath $candidate).Path
    }
  }

  $command = Get-Command java -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($null -eq $command) {
    throw "java is not available on PATH or beside javac"
  }
  return $command.Source
}

function Get-ClassMajorVersion {
  param([string]$ClassPath)
  if (-not (Test-Path -LiteralPath $ClassPath -PathType Leaf)) {
    throw "compiled class is missing: $ClassPath"
  }
  $bytes = [IO.File]::ReadAllBytes($ClassPath)
  if ($bytes.Length -lt 8 -or $bytes[0] -ne 0xca -or $bytes[1] -ne 0xfe -or $bytes[2] -ne 0xba -or $bytes[3] -ne 0xbe) {
    throw "invalid class header: $ClassPath"
  }
  return ([int]$bytes[6] * 256) + [int]$bytes[7]
}

$javac = Resolve-Javac
$versionOutput = (& $javac -version | Out-String).Trim()
if ($LASTEXITCODE -ne 0) {
  throw "javac version check failed"
}
$java = Resolve-Java
$javaVersionOutput = ((& $java -version 2>&1) | Select-Object -First 1 | Out-String).Trim()
if ($LASTEXITCODE -ne 0) {
  throw "java version check failed"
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
$testSources = @(Get-ChildItem -LiteralPath $testDirectory -Filter '*.java' -File -Recurse | Sort-Object FullName | ForEach-Object FullName)
if ($runtimeSources.Count -eq 0 -or $generatedSources.Count -eq 0 -or $testSources.Count -eq 0) {
  throw "Java sources are missing"
}

$outputRoot = Join-Path $CacheDirectory 'java-compile'
$classes8 = Join-Path $outputRoot 'release8'
$classes17 = Join-Path $outputRoot 'release17'
New-Item -ItemType Directory -Force -Path $classes8, $classes17 | Out-Null

function Invoke-JavacSources {
  param(
    [string]$Release,
    [string]$Destination,
    [string[]]$Sources
  )
  $argfile = Join-Path $outputRoot "javac-release-$Release.args"
  $arguments = @('-encoding', 'UTF-8', '--release', $Release, '-d', $Destination) + $Sources
  $encoding = New-Object System.Text.UTF8Encoding($false)
  [IO.File]::WriteAllLines($argfile, $arguments, $encoding)
  & $javac "@$argfile"
  if ($LASTEXITCODE -ne 0) {
    throw "javac --release $Release failed with exit code $LASTEXITCODE"
  }
}

$allSources = $runtimeSources + $generatedSources + $testSources
Invoke-JavacSources -Release '8' -Destination $classes8 -Sources $allSources
Invoke-JavacSources -Release '17' -Destination $classes17 -Sources $allSources

$classes8Count = @(Get-ChildItem -LiteralPath $classes8 -Filter '*.class' -File -Recurse).Count
$classes17Count = @(Get-ChildItem -LiteralPath $classes17 -Filter '*.class' -File -Recurse).Count
$testClassRelativePath = Join-Path 'sxb\protocol' 'ProtocolSliceSelfTest.class'
$major8 = Get-ClassMajorVersion -ClassPath (Join-Path $classes8 $testClassRelativePath)
$major17 = Get-ClassMajorVersion -ClassPath (Join-Path $classes17 $testClassRelativePath)
if ($major8 -ne 52 -or $major17 -ne 61) {
  throw "unexpected class major version: release 8=$major8, release 17=$major17"
}

& $java -cp $classes8 'sxb.protocol.ProtocolSliceSelfTest' $schemaPath $goldenDirectory
if ($LASTEXITCODE -ne 0) {
  throw "Java protocol self-test failed for release 8 bytecode with exit code $LASTEXITCODE"
}
& $java -cp $classes17 'sxb.protocol.ProtocolSliceSelfTest' $schemaPath $goldenDirectory
if ($LASTEXITCODE -ne 0) {
  throw "Java protocol self-test failed for release 17 bytecode with exit code $LASTEXITCODE"
}

Write-Output "javac: $versionOutput"
Write-Output "java runtime: $javaVersionOutput"
Write-Output "runtime sources: $($runtimeSources.Count)"
Write-Output "generated sources: $($generatedSources.Count)"
Write-Output "test sources: $($testSources.Count)"
Write-Output "release 8 classes: $classes8Count"
Write-Output "release 17 classes: $classes17Count"
Write-Output "class major versions: release 8=$major8, release 17=$major17"
