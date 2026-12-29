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
$protocolWireCodecPath = Join-Path $sectorBourseRoot 'src\main\java\org\sectorbourse\protocol\ProtocolWireFrameCodecV1.java'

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
  $normalized = $text.Replace("`r`n", "`n").Replace("`r", "`n").TrimEnd("`r", "`n") + "`n"
  $encoding = New-Object System.Text.UTF8Encoding($false)
  [IO.File]::WriteAllText($Path, $normalized, $encoding)
}

function Get-ProtocolFingerprintHex {
  param([string]$Path)
  $source = [IO.File]::ReadAllBytes($Path)
  $domain = [Text.Encoding]::ASCII.GetBytes("SXB-PROTOCOL-FINGERPRINT-V1`0")
  $digest = [Security.Cryptography.SHA256]::Create()
  try {
    $normalized = New-Object System.Collections.Generic.List[byte]
    for ($index = 0; $index -lt $source.Length; $index++) {
      $byte = $source[$index]
      if ($byte -eq 13) {
        $normalized.Add(10)
        if ($index + 1 -lt $source.Length -and $source[$index + 1] -eq 10) {
          $index++
        }
      } else {
        $normalized.Add($byte)
      }
    }
    $payload = New-Object byte[] ($domain.Length + $normalized.Count)
    [Array]::Copy($domain, 0, $payload, 0, $domain.Length)
    $normalized.CopyTo($payload, $domain.Length)
    $hash = $digest.ComputeHash($payload)
    return (($hash | ForEach-Object { $_.ToString('x2') }) -join '')
  } finally {
    $digest.Dispose()
  }
}

function Update-ProtocolWireCodecFingerprint {
  param(
    [string]$Path,
    [string]$Fingerprint
  )
  if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
    throw "protocol wire codec is missing: $Path"
  }
  $text = [IO.File]::ReadAllText($Path)
  $pattern = '(?m)(private static final String PROTOCOL_FINGERPRINT_HEX =\s*\r?\n\s*")[0-9a-f]{64}(";)'
  $matches = [regex]::Matches($text, $pattern)
  if ($matches.Count -ne 1) {
    throw "protocol wire codec fingerprint declaration must occur exactly once: $Path"
  }
  $updated = [regex]::Replace(
    $text,
    $pattern,
    [System.Text.RegularExpressions.MatchEvaluator] {
      param($match)
      $match.Groups[1].Value + $Fingerprint + $match.Groups[2].Value
    }
  )
  if ($updated -ne $text) {
    $encoding = New-Object System.Text.UTF8Encoding($false)
    [IO.File]::WriteAllText($Path, $updated, $encoding)
  }
}

function Sync-HandshakeGoldenFingerprint {
  param(
    [string]$Path,
    [string]$Fingerprint,
    [switch]$Check
  )
  # 握手 golden 内嵌 32 字节 schema 指纹。生成模式必须先用旧 Java 常量在当前 golden 中
  # 唯一定位旧指纹，再原子替换为新值；检查模式只验证目标指纹已出现，绝不写工作树。
  # 任何长度、非十六进制、无法唯一定位或多处命中都失败关闭，避免悄悄改坏冻结向量。
  if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
    throw "handshake golden vector is missing: $Path"
  }
  $raw = [IO.File]::ReadAllText($Path)
  $hex = ($raw -replace '\s', '').ToLowerInvariant()
  if ($hex.Length -eq 0 -or $hex.Length % 2 -ne 0 -or $hex -notmatch '^[0-9a-f]+$') {
    throw "handshake golden vector is not canonical hex: $Path"
  }
  $fingerprintLower = $Fingerprint.ToLowerInvariant()
  if ($Check) {
    if (-not $hex.Contains($fingerprintLower)) {
      throw "handshake golden fingerprint is stale; run generate.ps1 and verify again."
    }
    return
  }
  if ($hex.Contains($fingerprintLower)) {
    return
  }
  # 当前 golden 仍是上一版指纹时，以 Java 常量作为唯一可信旧值；定位失败说明工作树
  # 处于半更新状态，必须人工恢复一致后再生成，不能猜测替换位置。
  $codecText = [IO.File]::ReadAllText($protocolWireCodecPath)
  $pattern = '(?m)private static final String PROTOCOL_FINGERPRINT_HEX =\s*\r?\n\s*"([0-9a-f]{64})";'
  $matches = [regex]::Matches($codecText, $pattern)
  if ($matches.Count -ne 1) {
    throw "protocol wire codec fingerprint declaration must occur exactly once: $protocolWireCodecPath"
  }
  $oldFingerprint = $matches[0].Groups[1].Value
  $occurrences = ([regex]::Matches($hex, [regex]::Escape($oldFingerprint))).Count
  if ($occurrences -ne 1) {
    throw "cannot uniquely locate the previous fingerprint in handshake golden: occurrences=$occurrences"
  }
  $updatedHex = $hex.Replace($oldFingerprint, $fingerprintLower)
  $encoding = New-Object System.Text.UTF8Encoding($false)
  [IO.File]::WriteAllText($Path, $updatedHex, $encoding)
}

$expectedFingerprint = Get-ProtocolFingerprintHex -Path $schemaPath
$handshakeGoldenPath = Join-Path $protocolDirectory 'golden/handshake_v1.hex'

$flatc = Resolve-Flatc
$versionOutput = (& $flatc --version | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $versionOutput -notmatch [regex]::Escape($flatcVersion)) {
  throw "flatc version mismatch: expected $flatcVersion, actual '$versionOutput'"
}

$stagingRoot = Join-Path $CacheDirectory ("generated-run-v$flatcVersion-" + [guid]::NewGuid().ToString('N'))
$stagingRust = Join-Path $stagingRoot 'rust'
$stagingJava = Join-Path $stagingRoot 'java'
New-Item -ItemType Directory -Force -Path $stagingRust, $stagingJava | Out-Null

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

$python = Get-Command python -ErrorAction Stop
$normalizeScript = Join-Path $protocolDirectory 'normalize_generated.py'
& $python.Source $normalizeScript $stagingJava
if ($LASTEXITCODE -ne 0) {
  throw "generated Java normalization failed with exit code $LASTEXITCODE"
}

$operationBindingScript = Join-Path $protocolDirectory 'generate_java_operation_bindings.py'
& $python.Source $operationBindingScript $stagingJava
if ($LASTEXITCODE -ne 0) {
  throw "generated Java operation binding creation failed with exit code $LASTEXITCODE"
}

$generatedRust = Join-Path $stagingRust 'sxb_protocol_generated.rs'
Normalize-LineEndings -Path $generatedRust
Get-ChildItem -LiteralPath $stagingJava -Filter '*.java' -File -Recurse | ForEach-Object {
  Normalize-LineEndings -Path $_.FullName
}

$wireBindingScript = Join-Path $protocolDirectory 'generate_wire_bindings.py'
$wireBindingArguments = @($generatedRust)
if ($Check) {
  $wireBindingArguments += '--check'
}
& $python.Source $wireBindingScript @wireBindingArguments
if ($LASTEXITCODE -ne 0) {
  throw "typed wire binding generation failed with exit code $LASTEXITCODE"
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
  $wireCodecText = [IO.File]::ReadAllText($protocolWireCodecPath)
  $fingerprintPattern = '(?m)private static final String PROTOCOL_FINGERPRINT_HEX =\s*\r?\n\s*"([0-9a-f]{64})";'
  $fingerprintMatch = [regex]::Match($wireCodecText, $fingerprintPattern)
  if (-not $fingerprintMatch.Success -or $fingerprintMatch.Groups[1].Value -ne $expectedFingerprint) {
    throw "Java protocol fingerprint is stale; run generate.ps1 and verify again."
  }
  Sync-HandshakeGoldenFingerprint -Path $handshakeGoldenPath -Fingerprint $expectedFingerprint -Check
  Write-Output "Generated files are current: flatc $flatcVersion"
} else {
  New-Item -ItemType Directory -Force -Path $rustOutputDirectory, $javaOutputDirectory | Out-Null
  Copy-Item -LiteralPath $generatedRust -Destination $rustOutputPath -Force
  $protocolRootFull = [IO.Path]::GetFullPath($protocolDirectory)
  $javaOutputFull = [IO.Path]::GetFullPath($javaOutputDirectory)
  if (-not $javaOutputFull.StartsWith($protocolRootFull, [StringComparison]::OrdinalIgnoreCase)) {
    throw "refusing to clean Java output outside protocol directory: $javaOutputFull"
  }
  $stagingJavaPrefix = $stagingJava.TrimEnd('\') + '\'
  $expectedJavaFiles = New-Object 'System.Collections.Generic.HashSet[string]' ([StringComparer]::OrdinalIgnoreCase)
  $stagedJavaFiles = Get-ChildItem -LiteralPath $stagingJava -Filter '*.java' -File -Recurse
  # 先覆盖写入全部 staging 文件，最后才清理过期文件，避免中断时留下大面积删除。
  foreach ($stagedFile in $stagedJavaFiles) {
    $sourceRelative = $stagedFile.FullName.Substring($stagingJavaPrefix.Length)
    $destination = Join-Path $javaOutputDirectory $sourceRelative
    $destinationDirectory = Split-Path -Parent $destination
    New-Item -ItemType Directory -Force -Path $destinationDirectory | Out-Null
    Copy-Item -LiteralPath $stagedFile.FullName -Destination $destination -Force
    [void]$expectedJavaFiles.Add($sourceRelative)
  }
  $javaOutputPrefix = $javaOutputFull.TrimEnd('\') + '\'
  Get-ChildItem -LiteralPath $javaOutputDirectory -Filter '*.java' -File -Recurse | ForEach-Object {
    $relative = $_.FullName.Substring($javaOutputPrefix.Length)
    if (-not $expectedJavaFiles.Contains($relative)) {
      Remove-Item -LiteralPath $_.FullName -Force
    }
  }
  Sync-HandshakeGoldenFingerprint -Path $handshakeGoldenPath -Fingerprint $expectedFingerprint
  Update-ProtocolWireCodecFingerprint -Path $protocolWireCodecPath -Fingerprint $expectedFingerprint
  Write-Output "Generated Rust: $rustOutputPath"
  Write-Output "Generated Java: $javaOutputDirectory"
  Write-Output "Updated Java protocol fingerprint: $expectedFingerprint"
}
