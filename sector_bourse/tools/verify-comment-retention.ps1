# 对比 HEAD 与工作树的实质性注释数量，防止中文整理时删除详细说明。
#
# 工具忽略机械文件头、纯字段复述和独立的 SXB-*-EN 重复说明，只比较解释契约、算法、
# 不变量、失败恢复、线程、持久化、ABI、兼容和风险的长注释块。

param(
  [string[]] $Paths,
  [double] $MaximumReductionRatio = 0.50
)

$ErrorActionPreference = "Stop"
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$GitRoot = (& git -C $RepoRoot rev-parse --show-toplevel).Trim()
function Get-RepositoryRelativePath {
  param([string] $FullPath)

  $Resolved = (Resolve-Path -LiteralPath $FullPath).Path
  $Relative = [System.IO.Path]::GetRelativePath($RepoRoot, $Resolved).Replace("\", "/")
  if ($Relative.StartsWith("../") -or $Relative -eq "..") {
    throw "路径不在仓库内：$Resolved"
  }
  return $Relative
}

function Get-GitRelativePath {
  param([string] $FullPath)

  return [System.IO.Path]::GetRelativePath($GitRoot, $FullPath).Replace("\", "/")
}

function Get-HeadText {
  param([string] $FullPath)

  $Relative = Get-GitRelativePath $FullPath
  $Result = & git -C $GitRoot show "HEAD:$Relative" 2>$null
  if ($LASTEXITCODE -ne 0) {
    return $null
  }
  return ($Result -join "`n") + "`n"
}

function Get-CommentBlocks {
  param(
    [string] $Text,
    [bool] $IsRust
  )

  $Blocks = [System.Collections.Generic.List[object]]::new()
  $Buffer = [System.Text.StringBuilder]::new()
  $State = "Normal"
  $StringDelimiter = [char]0
  $Escaped = $false
  $RawHashCount = 0
  $DoubleQuote = [char]34
  $Line = 1
  $StartLine = 1

  function Flush-Block {
    if ($Buffer.Length -eq 0) {
      return
    }
    $Blocks.Add([pscustomobject]@{
      line = $StartLine
      text = $Buffer.ToString()
    })
    [void] $Buffer.Clear()
  }

  for ($Index = 0; $Index -lt $Text.Length; $Index++) {
    $Char = $Text[$Index]
    $Next = if (($Index + 1) -lt $Text.Length) { $Text[$Index + 1] } else { [char]0 }
    $NextNext = if (($Index + 2) -lt $Text.Length) { $Text[$Index + 2] } else { [char]0 }

    if ($Char -eq "`n") {
      if ($State -eq "LineComment") {
        Flush-Block
        $State = "Normal"
      }
      $Line++
      continue
    }

    if ($State -eq "LineComment") {
      [void] $Buffer.Append($Char)
      continue
    }

    if ($State -eq "BlockComment") {
      if ($Char -eq "*" -and $Next -eq "/") {
        Flush-Block
        $State = "Normal"
        $Index++
      } else {
        [void] $Buffer.Append($Char)
      }
      continue
    }

    if ($State -eq "TextBlock") {
      if ($Char -eq $DoubleQuote -and $Next -eq $DoubleQuote -and $NextNext -eq $DoubleQuote) {
        $Index += 2
        $State = "Normal"
      }
      continue
    }

    if ($State -eq "CharLiteral") {
      if ($Escaped) {
        $Escaped = $false
      } elseif ($Char -eq "\") {
        $Escaped = $true
      } elseif ($Char -eq [char]39) {
        $State = "Normal"
      }
      continue
    }

    if ($State -eq "String") {
      if ($Escaped) {
        $Escaped = $false
      } elseif ($Char -eq "\") {
        $Escaped = $true
      } elseif ($Char -eq $StringDelimiter) {
        $State = "Normal"
      }
      continue
    }

    if ($State -eq "RawString") {
      if ($Char -eq $DoubleQuote -and
          ($Index + $RawHashCount) -lt $Text.Length) {
        $Matched = $true
        for ($HashIndex = 0; $HashIndex -lt $RawHashCount; $HashIndex++) {
          if ($Text[$Index + 1 + $HashIndex] -ne "#") {
            $Matched = $false
            break
          }
        }
        if ($Matched) {
          $Index += $RawHashCount
          $State = "Normal"
        }
      }
      continue
    }

    if ($Char -eq "/" -and $Next -eq "/") {
      $State = "LineComment"
      $StartLine = $Line
      $Index += 2
      continue
    }
    if ($Char -eq "/" -and $Next -eq "*") {
      $State = "BlockComment"
      $StartLine = $Line
      $Index += 1
      continue
    }

    if ($Char -eq $DoubleQuote) {
      if ($Next -eq $DoubleQuote -and $NextNext -eq $DoubleQuote) {
        $Index += 2
        $State = "TextBlock"
      } else {
        $State = "String"
        $StringDelimiter = $DoubleQuote
      }
      continue
    }

    if ($Char -eq "'" -and (($Next -eq "\") -or ($NextNext -eq "'"))) {
      $State = "CharLiteral"
      $Escaped = $false
      continue
    }

    if ($IsRust -and $Char -eq "r") {
      $HashIndex = $Index + 1
      while ($HashIndex -lt $Text.Length -and $Text[$HashIndex] -eq "#") {
        $HashIndex++
      }
      if ($HashIndex -lt $Text.Length -and $Text[$HashIndex] -eq $DoubleQuote) {
        $RawHashCount = $HashIndex - ($Index + 1)
        $Index = $HashIndex
        $State = "RawString"
      }
    }
  }

  Flush-Block
  return @($Blocks)
}

function Get-CommentLineCount {
  param(
    [string] $Text,
    [bool] $IsRust
  )

  $Count = 0
  foreach ($Block in (Get-CommentBlocks $Text $IsRust)) {
    $Normalized = $Block.text
    if ($Normalized -match "SXB-(?:RUST-)?FILE-HEADER:BEGIN") {
      continue
    }
    $Lines = $Normalized -split "\r?\n" |
      ForEach-Object { ($_ -replace "^\s*\*?\s?", "").Trim() } |
      Where-Object {
        $_.Length -gt 0 -and
        $_ -notmatch "^SXB-[A-Z-]+-EN(?::|$)" -and
        $_ -notmatch "^(?:@param|@return|@throws)\s+\S+$"
      }
    $Count += $Lines.Count
  }
  return $Count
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
    $Item = Get-Item -LiteralPath $Absolute
    if ($Item.PSIsContainer) {
      Get-ChildItem -LiteralPath $Item.FullName -Recurse -File |
        Where-Object { $_.Extension -in @(".java", ".rs") } |
        Where-Object {
          $_.FullName -notmatch "[\\/](?:build|target|\.gradle|node_modules|vendor)[\\/]"
        } |
        ForEach-Object { $Files.Add($_.FullName) }
    } else {
      $Files.Add($Item.FullName)
    }
  }
  return @($Files | Sort-Object -Unique)
}

if ($Paths -and $Paths.Count -gt 0) {
  $TargetFiles = Resolve-TargetFiles $Paths
} else {
  $RepoPrefix = [System.IO.Path]::GetRelativePath($GitRoot, $RepoRoot).Replace("\", "/") + "/"
  $Raw = & git -C $RepoRoot diff --name-only --diff-filter=AM -- . 2>$null
  $TargetFiles = $Raw |
    Where-Object { $_.StartsWith($RepoPrefix) -and $_ -match "\.(?:java|rs)$" } |
    ForEach-Object { Join-Path $RepoRoot $_.Substring($RepoPrefix.Length) } |
    Sort-Object -Unique
}

$Failures = [System.Collections.Generic.List[object]]::new()
$Checked = 0
foreach ($Target in $TargetFiles) {
  $HeadText = Get-HeadText $Target
  if ($null -eq $HeadText) {
    $Failures.Add([pscustomobject]@{
      file = Get-RepositoryRelativePath $Target
      head = 0
      working = 0
      reason = "HEAD 中不存在"
    })
    continue
  }
  $IsRust = $Target.EndsWith(".rs", [System.StringComparison]::OrdinalIgnoreCase)
  $HeadCount = Get-CommentLineCount $HeadText $IsRust
  $WorkingCount = Get-CommentLineCount ([System.IO.File]::ReadAllText($Target)) $IsRust
  $Checked++
  if ($WorkingCount -ge $HeadCount) {
    continue
  }
  $Reduction = ($HeadCount - $WorkingCount) / [Math]::Max(1, $HeadCount)
  if ($Reduction -gt $MaximumReductionRatio) {
    $Failures.Add([pscustomobject]@{
      file = Get-RepositoryRelativePath $Target
      head = $HeadCount
      working = $WorkingCount
      reason = "注释正文减少 $([Math]::Round($Reduction * 100, 1))%"
    })
  }
}

if ($Failures.Count -gt 0) {
  Write-Host "注释保留检查失败：$($Failures.Count) 个文件。"
  foreach ($Failure in $Failures) {
    Write-Host "  $($Failure.file): HEAD=$($Failure.head), WORK=$($Failure.working), $($Failure.reason)"
  }
  exit 1
}

Write-Host "注释保留检查通过：$Checked 个 Java/Rust 文件。"
