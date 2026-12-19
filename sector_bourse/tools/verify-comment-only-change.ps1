# 验证 Java/Rust 改动只涉及注释和代码空白。
#
# 工具分别读取 HEAD 与工作树文本，词法扫描时跳过行注释、块注释和字符串外的空白，
# 保留代码 token、字符串、字符字面量和 Rust 原始字符串，再比较规范化文本哈希。

param(
  [string[]] $Paths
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

function Get-CodeOnlyText {
  param(
    [string] $Text,
    [bool] $IsRust
  )

  $Output = [System.Text.StringBuilder]::new($Text.Length)
  $State = "Normal"
  $StringDelimiter = [char]0
  $Escaped = $false
  $RawHashCount = 0
  $DoubleQuote = [char]34

  for ($Index = 0; $Index -lt $Text.Length; $Index++) {
    $Char = $Text[$Index]
    $Next = if (($Index + 1) -lt $Text.Length) { $Text[$Index + 1] } else { [char]0 }
    $NextNext = if (($Index + 2) -lt $Text.Length) { $Text[$Index + 2] } else { [char]0 }

    if ($State -eq "LineComment") {
      if ($Char -eq "`n") {
        $State = "Normal"
      }
      continue
    }

    if ($State -eq "BlockComment") {
      if ($Char -eq "*" -and $Next -eq "/") {
        $State = "Normal"
        $Index++
      }
      continue
    }

    if ($State -eq "TextBlock") {
      [void] $Output.Append($Char)
      if ($Char -eq $DoubleQuote -and $Next -eq $DoubleQuote -and $NextNext -eq $DoubleQuote) {
        [void] $Output.Append($Next)
        [void] $Output.Append($NextNext)
        $Index += 2
        $State = "Normal"
      }
      continue
    }

    if ($State -eq "CharLiteral") {
      [void] $Output.Append($Char)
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
      [void] $Output.Append($Char)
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
      [void] $Output.Append($Char)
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
          for ($HashIndex = 0; $HashIndex -lt $RawHashCount; $HashIndex++) {
            [void] $Output.Append($Text[$Index + 1 + $HashIndex])
          }
          $Index += $RawHashCount
          $State = "Normal"
        }
      }
      continue
    }

    if ($Char -eq "/" -and $Next -eq "/") {
      $State = "LineComment"
      $Index++
      continue
    }
    if ($Char -eq "/" -and $Next -eq "*") {
      $State = "BlockComment"
      $Index++
      continue
    }

    if ([char]::IsWhiteSpace($Char)) {
      continue
    }

    if ($Char -eq $DoubleQuote) {
      if ($Next -eq $DoubleQuote -and $NextNext -eq $DoubleQuote) {
        [void] $Output.Append($Char)
        [void] $Output.Append($Next)
        [void] $Output.Append($NextNext)
        $Index += 2
        $State = "TextBlock"
      } else {
        [void] $Output.Append($Char)
        $State = "String"
        $StringDelimiter = $DoubleQuote
      }
      continue
    }

    if ($Char -eq "'" -and (($Next -eq "\") -or ($NextNext -eq "'"))) {
      [void] $Output.Append($Char)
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
        $PrefixLength = ($HashIndex - $Index) + 1
        [void] $Output.Append($Text.Substring($Index, $PrefixLength))
        $RawHashCount = $HashIndex - ($Index + 1)
        $Index = $HashIndex
        $State = "RawString"
        continue
      }
    }

    [void] $Output.Append($Char)
  }

  if ($State -in @("BlockComment", "TextBlock", "RawString")) {
    throw "源码词法状态未闭合：$State"
  }
  return $Output.ToString()
}

function Get-Sha256 {
  param([string] $Text)

  $Bytes = [System.Text.Encoding]::UTF8.GetBytes($Text)
  $Algorithm = [System.Security.Cryptography.SHA256]::Create()
  try {
    $Hash = $Algorithm.ComputeHash($Bytes)
    return ([System.BitConverter]::ToString($Hash)).Replace("-", "")
  } finally {
    $Algorithm.Dispose()
  }
}

function Get-FirstDifferenceDescription {
  param(
    [string] $Left,
    [string] $Right
  )

  $Limit = [Math]::Min($Left.Length, $Right.Length)
  $Offset = 0
  while ($Offset -lt $Limit -and $Left[$Offset] -eq $Right[$Offset]) {
    $Offset++
  }
  $Start = [Math]::Max(0, $Offset - 40)
  $Length = [Math]::Min(80, $Limit - $Start)
  $LeftSnippet = if ($Length -gt 0) { $Left.Substring($Start, $Length) } else { "" }
  $RightSnippet = if ($Length -gt 0) { $Right.Substring($Start, $Length) } else { "" }
  return "首个差异偏移 $Offset；HEAD=[$LeftSnippet]；WORK=[$RightSnippet]"
}

function Get-HeadText {
  param([string] $FullPath)

  $GitRelative = [System.IO.Path]::GetRelativePath($GitRoot, $FullPath).Replace("\", "/")
  $Result = & git -C $GitRoot show "HEAD:$GitRelative" 2>$null
  if ($LASTEXITCODE -ne 0) {
    return $null
  }
  return ($Result -join "`n") + "`n"
}

$TargetFiles = if ($Paths -and $Paths.Count -gt 0) {
  $Resolved = foreach ($Path in $Paths) {
    $Absolute = if ([System.IO.Path]::IsPathRooted($Path)) {
      $Path
    } else {
      Join-Path $RepoRoot $Path
    }
    $Item = Get-Item -LiteralPath $Absolute
    if ($Item.PSIsContainer) {
      Get-ChildItem -LiteralPath $Item.FullName -Recurse -File |
        Where-Object { $_.Extension -in @(".java", ".rs") } |
        Where-Object {
          $_.FullName -notmatch "[\\/](?:build|target|\.gradle|node_modules|vendor)[\\/]"
        } |
        ForEach-Object { $_.FullName }
    } else {
      $Item.FullName
    }
  }
  $Resolved | Sort-Object -Unique
} else {
  $RepoPrefix = [System.IO.Path]::GetRelativePath($GitRoot, $RepoRoot).Replace("\", "/") + "/"
  $Raw = & git -C $RepoRoot diff --name-only --diff-filter=AM -- . 2>$null
  $Raw |
    Where-Object { $_.StartsWith($RepoPrefix) -and $_ -match "\.(?:java|rs)$" } |
    ForEach-Object { Join-Path $RepoRoot $_.Substring($RepoPrefix.Length) } |
    Sort-Object -Unique
}

$Failures = [System.Collections.Generic.List[object]]::new()
$Checked = 0
foreach ($Target in $TargetFiles) {
  if ($Target -notmatch "\.(?:java|rs)$") {
    continue
  }
  $Relative = Get-RepositoryRelativePath $Target
  $HeadText = Get-HeadText $Target
  if ($null -eq $HeadText) {
    $Failures.Add([pscustomobject]@{
      file = $Relative
      reason = "工作树文件在 HEAD 中不存在；注释批次不得新增源码"
    })
    continue
  }

  $IsRust = $Target.EndsWith(".rs", [System.StringComparison]::OrdinalIgnoreCase)
  try {
    $HeadCode = Get-CodeOnlyText $HeadText $IsRust
    $WorkingCode = Get-CodeOnlyText ([System.IO.File]::ReadAllText($Target)) $IsRust
    $HeadHash = Get-Sha256 $HeadCode
    $WorkingHash = Get-Sha256 $WorkingCode
    if ($HeadHash -ne $WorkingHash) {
      $Failures.Add([pscustomobject]@{
        file = $Relative
        reason = "剔除注释和空白后的代码 token 哈希不一致；" +
          (Get-FirstDifferenceDescription $HeadCode $WorkingCode)
      })
    }
    $Checked++
  } catch {
    $Failures.Add([pscustomobject]@{
      file = $Relative
      reason = $_.Exception.Message
    })
  }
}

if ($Failures.Count -gt 0) {
  Write-Host "注释批次代码等价检查失败：$($Failures.Count) 个文件。"
  foreach ($Failure in $Failures) {
    Write-Host "  $($Failure.file): $($Failure.reason)"
  }
  exit 1
}

Write-Host "注释批次代码等价检查通过：$Checked 个 Java/Rust 文件。"
