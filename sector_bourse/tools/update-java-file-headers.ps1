# 为显式指定的第一方 Java 文件维护中文文件头。
#
# 该工具只负责可识别的 SXB-FILE-HEADER 区块，不会根据包名或类名推断职责。
# 没有人工提供的具体职责时拒绝生成，避免再次产生机械模板。

param(
  [string[]] $Paths,
  [string] $Description,
  [string] $Boundary,
  [string] $Risk,
  [string] $Timestamp = (Get-Date -Format "yyyy-MM-dd HH:mm:ss zzz"),
  [switch] $RemoveManagedHeader
)

$ErrorActionPreference = "Stop"
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$Utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$HeaderPattern = "(?s)\A/\* =+\r?\n \* SXB-FILE-HEADER:BEGIN.*?SXB-FILE-HEADER:END\r?\n \* =+ \*/\r?\n?"
$PlaceholderPattern = "(?s)\A\s*/\*\s*\r?\n\s*\*\s*SXB placeholder header;.*?\*/\s*"
$ForbiddenPhrases = @(
  "本文件实现",
  "属于某层",
  "定义并维护",
  "执行当前层次允许",
  "负责处理逻辑"
)
$ForbiddenPatterns = @(
  "承接\s*Java(?:\s*业务)?",
  "Java\s*业务",
  "(?:旧|原)\s*Java",
  "Java\s*(?:旧|原)",
  "Java[- ]compatible",
  "Java\s+(?:parity|friendly)",
  "Java\s*(?:long|signed-long|字段顺序|枚举名称|生产权威|业务|状态机|codec)",
  "Java\s*/\s*Rust|Rust\s*/\s*Java",
  "(?:匹配|复现|遵循|对齐|保持一致)\s*Java",
  "对拍",
  "(?:兼容|对齐|同步|匹配|对拍)\s*(?:旧\s*)?Java",
  "与\s*(?:旧\s*)?Java\s*(?:实现|行为|输出|兼容|持久化|序列化|fixture|codec|审计|现金数学|订单|冲击|快照|重放|迁移|终止|版本|配置|合同|一致|对拍)",
  "(?:代码|实现|算法|模块|逻辑)?(?:移植|迁移|改写|改造|拷贝)\s*自",
  "(?:照搬|借鉴|参考).{0,24}(?:其他|别的|某|另一个)?\s*(?:Mod|mod|模组)",
  "(?:照搬|借鉴|参考).{0,12}(?:图|终端|代码)",
  "旧实现|原实现",
  "\b(?:ported\s+from|port\s+of|inspired\s+by|derived\s+from)\b"
)

function Get-RepositoryRelativePath {
  param([string] $FullPath)

  $Resolved = (Resolve-Path -LiteralPath $FullPath).Path
  $Relative = [System.IO.Path]::GetRelativePath($RepoRoot, $Resolved).Replace("\", "/")
  if ($Relative.StartsWith("../") -or $Relative -eq "..") {
    throw "路径不在仓库内：$Resolved"
  }
  return $Relative
}

function Assert-SpecificChineseText {
  param(
    [string] $Value,
    [string] $FieldName
  )

  if ([string]::IsNullOrWhiteSpace($Value)) {
    throw "$FieldName 不能为空。"
  }
  if ($Value -notmatch "[\u4e00-\u9fff]") {
    throw "$FieldName 必须包含中文说明。"
  }
  if ($Value.Trim().Length -lt 8) {
    throw "$FieldName 过短，不能说明真实契约。"
  }
  foreach ($Phrase in $ForbiddenPhrases) {
    if ($Value.Contains($Phrase)) {
      throw "$FieldName 包含空泛模板短语：$Phrase"
    }
  }
  foreach ($Pattern in $ForbiddenPatterns) {
    if ($Value -match $Pattern) {
      throw "$FieldName 包含来源或迁移叙述：$Pattern"
    }
  }
}

function Add-WrappedChineseLine {
  param(
    [System.Collections.Generic.List[string]] $Lines,
    [string] $Prefix,
    [string] $Text
  )

  $Remaining = $Text.Trim()
  $Continuation = " *       "
  $CurrentPrefix = $Prefix
  $Width = 100
  while (($CurrentPrefix.Length + $Remaining.Length) -gt $Width) {
    $Available = [Math]::Max(8, $Width - $CurrentPrefix.Length)
    $SplitAt = [Math]::Min($Available, $Remaining.Length)
    $Lines.Add($CurrentPrefix + $Remaining.Substring(0, $SplitAt).TrimEnd())
    $Remaining = $Remaining.Substring($SplitAt).TrimStart()
    $CurrentPrefix = $Continuation
  }
  $Lines.Add($CurrentPrefix + $Remaining)
}

function Get-PackageName {
  param([string] $Text)

  $Match = [regex]::Match($Text, "(?m)^package\s+([A-Za-z0-9_.]+);")
  if ($Match.Success) {
    return $Match.Groups[1].Value
  }
  return "默认包"
}

function Get-PrimaryTypeName {
  param(
    [string] $Text,
    [string] $FileName
  )

  $Match = [regex]::Match(
    $Text,
    "(?m)^public\s+(?:(?:final|abstract|sealed|non-sealed)\s+)*(?:class|interface|enum|record)\s+([A-Za-z0-9_]+)"
  )
  if ($Match.Success) {
    return $Match.Groups[1].Value
  }
  return [System.IO.Path]::GetFileNameWithoutExtension($FileName)
}

function Remove-ManagedHeader {
  param([string] $Text)

  $WithoutHeader = [regex]::Replace($Text, $HeaderPattern, "")
  return [regex]::Replace($WithoutHeader, $PlaceholderPattern, "")
}

function New-JavaHeader {
  param(
    [string] $FileName,
    [string] $PackageName,
    [string] $PrimaryType
  )

  $Lines = [System.Collections.Generic.List[string]]::new()
  $Lines.Add("/*")
  $Lines.Add(" * SXB-FILE-HEADER:BEGIN")
  $Lines.Add(" * 文件：$FileName")
  $Lines.Add(" * 模块：$PackageName")
  $Lines.Add(" * 主要类型：$PrimaryType")
  $Lines.Add(" *")
  $Lines.Add(" * 职责：")
  Add-WrappedChineseLine $Lines " *   " $Description
  if (-not [string]::IsNullOrWhiteSpace($Boundary)) {
    $Lines.Add(" *")
    $Lines.Add(" * 边界与不变量：")
    Add-WrappedChineseLine $Lines " *   " $Boundary
  }
  if (-not [string]::IsNullOrWhiteSpace($Risk)) {
    $Lines.Add(" *")
    $Lines.Add(" * 已知风险：")
    Add-WrappedChineseLine $Lines " *   " $Risk
  }
  $Lines.Add(" *")
  $Lines.Add(" * 最近修改：$Timestamp")
  $Lines.Add(" * SXB-FILE-HEADER:END")
  $Lines.Add(" */")
  return ($Lines -join "`n")
}

function Resolve-TargetFiles {
  param([string[]] $InputPaths)

  $Files = [System.Collections.Generic.List[string]]::new()
  foreach ($InputPath in $InputPaths) {
    $Absolute = if ([System.IO.Path]::IsPathRooted($InputPath)) {
      $InputPath
    } else {
      Join-Path $RepoRoot $InputPath
    }
    if (-not (Test-Path -LiteralPath $Absolute)) {
      throw "路径不存在：$InputPath"
    }
    $Item = Get-Item -LiteralPath $Absolute
    if ($Item.PSIsContainer) {
      Get-ChildItem -LiteralPath $Item.FullName -Recurse -File -Filter "*.java" |
        Where-Object {
          $_.FullName -notmatch "[\\/](?:build|target|\.gradle|node_modules|vendor)[\\/]"
        } |
        ForEach-Object { $Files.Add($_.FullName) }
    } elseif ($Item.Extension -eq ".java") {
      $Files.Add($Item.FullName)
    } else {
      throw "仅支持 Java 文件：$InputPath"
    }
  }
  return @($Files | Sort-Object -Unique)
}

if (-not $Paths -or $Paths.Count -eq 0) {
  throw "必须通过 -Paths 显式指定 Java 文件或目录；不再支持全库无描述生成。"
}
if (-not $RemoveManagedHeader) {
  Assert-SpecificChineseText $Description "Description"
  if (-not [string]::IsNullOrWhiteSpace($Boundary)) {
    Assert-SpecificChineseText $Boundary "Boundary"
  }
  if (-not [string]::IsNullOrWhiteSpace($Risk)) {
    Assert-SpecificChineseText $Risk "Risk"
  }
}

$Updated = 0
foreach ($Target in (Resolve-TargetFiles $Paths)) {
  $RelativePath = Get-RepositoryRelativePath $Target
  $Original = [System.IO.File]::ReadAllText($Target)
  $WithoutHeader = Remove-ManagedHeader $Original

  if ($RemoveManagedHeader) {
    $NewText = $WithoutHeader.TrimStart("`r", "`n")
  } else {
    $PackageName = Get-PackageName $WithoutHeader
    $PrimaryType = Get-PrimaryTypeName $WithoutHeader ([System.IO.Path]::GetFileName($Target))
    $Header = New-JavaHeader ([System.IO.Path]::GetFileName($Target)) $PackageName $PrimaryType
    $NewText = $Header + "`n" + $WithoutHeader.TrimStart("`r", "`n")
  }

  if ($NewText -ne $Original) {
    [System.IO.File]::WriteAllText($Target, $NewText, $Utf8NoBom)
    $Updated++
  }
  Write-Host "$(if ($RemoveManagedHeader) { 'Removed' } else { 'Updated' }): $RelativePath"
}

Write-Host "Java header operation completed: $Updated file(s)"
