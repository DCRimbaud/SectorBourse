# 职责：只读检查 Starsector 日志、运行时性能遥测和 Rust incident 存储，区分真实错误、启动过渡态与性能回退。
# 输入/输出：游戏安装/存档/诊断路径或合成离线夹具输出人读或 JSON 诊断报告；不启动、关闭或操控游戏。
# 边界：常规模式不写任何文件；-SelfTest 只在系统临时目录创建并清理合成夹具，不读取正式存档内容。
# 失败语义：错误级问题返回非零；-Strict 同时把性能/损坏警告提升为失败，诊断文件损坏不会触发修复或覆盖。

[CmdletBinding()]
param(
    [string]$GameRoot = '',
    [string]$LogPath = '',
    [string]$SavesPath = '',
    [string]$DiagnosticsRoot = '',
    [ValidateRange(1, 100)]
    [int]$TailSessions = 1,
    [ValidateRange(1, 240)]
    [double]$MinAverageFps = 58.0,
    [ValidateRange(1, 1000)]
    [double]$FrameP95WarnMs = 22.0,
    [ValidateRange(1, 1000)]
    [double]$FrameP99WarnMs = 35.0,
    [ValidateRange(1, 1000)]
    [double]$RenderP95WarnMs = 16.0,
    [ValidateRange(1, 10000)]
    [double]$JniP95WarnMs = 50.0,
    [ValidateRange(1, 60000)]
    [double]$PersistenceP95WarnMs = 3000.0,
    [ValidateRange(1, 60000)]
    [double]$DaySlowWarnMs = 250.0,
    [ValidateRange(1, 60000)]
    [double]$StageSlowWarnMs = 50.0,
    [switch]$IncludeHostErrors,
    [switch]$Offline,
    [switch]$Strict,
    [switch]$Json,
    [switch]$SelfTest
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

# 以下常量是 Rust 生产端只读格式的上限契约：
# - incidents.idx 固定大端索引，32 个包 / 16 MiB 与 StorePolicy 对齐；
# - 单包 16 MiB 只用于诊断传输，不能当作业务存档容量；
# - flight.sxb 的 magic 必须与 sxb-flight-recorder::SNAPSHOT_MAGIC 保持一致。
$IndexMagic = 'SXBINIDX'
$FlightMagic = 'SXBFR001'
$IncidentStoreMaxFiles = 32
$IncidentStoreMaxBytes = [int64]16777216
$IncidentPackageMaxBytes = [int64]16777216

function Add-ProbeIssue {
    param(
        [Parameter(Mandatory = $true)]$Report,
        [Parameter(Mandatory = $true)][ValidateSet('error', 'warning', 'info')][string]$Severity,
        [Parameter(Mandatory = $true)][string]$Code,
        [Parameter(Mandatory = $true)][string]$Source,
        [Parameter(Mandatory = $true)][string]$Message
    )
    $Report.Issues.Add(
        [pscustomobject]@{
            severity = $Severity
            code = $Code
            source = $Source
            message = $Message
        }
    )
}

function New-ProbeReport {
    param([string]$Mode)
    return [ordered]@{
        schema = 'sxb.runtime-probe.v1'
        generatedAt = [DateTimeOffset]::UtcNow.ToString('o')
        mode = $Mode
        process = [ordered]@{
            checked = $false
            running = $false
            processIds = @()
        }
        log = [ordered]@{}
        metrics = [ordered]@{}
        incidentStore = [ordered]@{}
        issues = New-Object 'System.Collections.Generic.List[object]'
    }
}

function Get-FullOrEmpty {
    param([string]$Value)
    if ([string]::IsNullOrWhiteSpace($Value)) {
        return ''
    }
    return [System.IO.Path]::GetFullPath($Value)
}

function Get-PropertyValue {
    param($Object, [string]$Name, $Default = $null)
    if ($null -eq $Object) {
        return $Default
    }
    $property = $Object.PSObject.Properties[$Name]
    if ($null -eq $property -or $null -eq $property.Value) {
        return $Default
    }
    return $property.Value
}

function Get-BEValue {
    param([byte[]]$Bytes, [int]$Offset, [int]$Width)
    [uint64]$value = 0
    for ($index = 0; $index -lt $Width; $index++) {
        $value = ($value * 256) + [uint64]$Bytes[$Offset + $index]
    }
    return $value
}

function Get-BytesHex {
    param([byte[]]$Bytes)
    return ([System.BitConverter]::ToString($Bytes) -replace '-', '').ToLowerInvariant()
}

function Test-BytesEqual {
    param([byte[]]$Left, [byte[]]$Right)
    if ($null -eq $Left -or $null -eq $Right -or $Left.Length -ne $Right.Length) {
        return $false
    }
    for ($index = 0; $index -lt $Left.Length; $index++) {
        if ($Left[$index] -ne $Right[$index]) {
            return $false
        }
    }
    return $true
}

function Get-Sha256Range {
    param([byte[]]$Bytes, [int]$Offset, [int]$Count)
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        return $sha.ComputeHash($Bytes, $Offset, $Count)
    } finally {
        $sha.Dispose()
    }
}

function Get-FileSha256Bytes {
    param([string]$Path)
    $sha = [System.Security.Cryptography.SHA256]::Create()
    $stream = [System.IO.File]::OpenRead($Path)
    try {
        return $sha.ComputeHash($stream)
    } finally {
        $stream.Dispose()
        $sha.Dispose()
    }
}

function Get-Percentile {
    param([double[]]$Values, [double]$Percentile)
    if ($null -eq $Values -or $Values.Count -eq 0) {
        return $null
    }
    $sorted = @($Values | Sort-Object)
    $position = ($sorted.Count - 1) * $Percentile
    $lower = [int][Math]::Floor($position)
    $upper = [int][Math]::Ceiling($position)
    if ($lower -eq $upper) {
        return [double]$sorted[$lower]
    }
    $weight = $position - $lower
    return [double]$sorted[$lower] * (1.0 - $weight) + [double]$sorted[$upper] * $weight
}

function Add-LogIssue {
    param(
        $Report,
        [string]$Severity,
        [string]$Code,
        [string]$Message
    )
    Add-ProbeIssue -Report $Report -Severity $Severity -Code $Code -Source 'log' -Message $Message
}

# 两遍顺序扫描 starsector.log：
# 1. 第一遍只定位启动标记行并计算本次启动切片，不把历史会话的旧异常混入当前结论；
# 2. 第二遍只解析该切片，分离 SXB 自身诊断、宿主其他 Mod 的 ERROR、性能样本和保存状态。
# 文件以 UTF-8 流式读取，忽略临时写入窗口中的半行文本；任何解析异常都只在报告里增加问题，
# 不修改日志、不触发游戏、也不把日志内容回写到存档目录。
function Open-SharedLogReader {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][System.Text.Encoding]$Encoding
    )
    # 游戏运行中的 Log4j 句柄会持续追加日志；File.ReadLines 只声明读共享，会与写句柄冲突。
    # 这里显式允许读写并发，保证挂机现场可以直接分析，不需要先退出游戏。
    $stream = [System.IO.FileStream]::new(
        $Path,
        [System.IO.FileMode]::Open,
        [System.IO.FileAccess]::Read,
        [System.IO.FileShare]::ReadWrite
    )
    return [System.IO.StreamReader]::new($stream, $Encoding, $true, 65536)
}

function Invoke-LogProbe {
    param($Report, [hashtable]$Options)
    $path = $Options.LogPath
    $section = [ordered]@{
        path = $path
        available = $false
        sessionStarts = @()
        selectedStartLine = $null
        selectedLines = 0
        fatalCount = 0
        sxbIncidentCount = 0
        sxbWarningCount = 0
        hostErrorCount = 0
        hostErrorSamples = @()
        benignSxbCount = 0
        slowDays = [ordered]@{
            count = 0
            maxMs = $null
            p95Ms = $null
            top = @()
        }
        slowStages = [ordered]@{
            count = 0
            maxMs = $null
            p95Ms = $null
            top = @()
        }
        saveEvents = @()
        latestSaveEvent = $null
        extractedCodes = @()
    }
    $Report.log = $section
    if ([string]::IsNullOrWhiteSpace($path) -or -not (Test-Path -LiteralPath $path -PathType Leaf)) {
        Add-LogIssue $Report 'warning' 'SXB-PROBE-LOG-MISSING' "starsector.log not found: $path"
        return
    }
    $section.available = $true
    $utf8 = New-Object System.Text.UTF8Encoding($false)
    $sessionStarts = New-Object 'System.Collections.Generic.List[int]'
    $lineIndex = 0
    $reader = Open-SharedLogReader -Path $path -Encoding $utf8
    try {
        while ($null -ne ($line = $reader.ReadLine())) {
            if ($line -match 'StarfarerLauncher\s+-') {
                $sessionStarts.Add($lineIndex)
            }
            $lineIndex++
        }
    } finally {
        $reader.Dispose()
    }
    if ($sessionStarts.Count -eq 0) {
        $sessionStarts.Add(0)
    }
    $section.sessionStarts = @($sessionStarts | ForEach-Object { $_ + 1 })
    $take = [Math]::Min($Options.TailSessions, $sessionStarts.Count)
    $selectedStart = $sessionStarts[$sessionStarts.Count - $take]
    $section.selectedStartLine = $selectedStart + 1
    $section.selectedLines = [Math]::Max(0, $lineIndex - $selectedStart)

    $fatalLines = New-Object 'System.Collections.Generic.List[string]'
    $incidentLines = New-Object 'System.Collections.Generic.List[string]'
    $warningLines = New-Object 'System.Collections.Generic.List[string]'
    $hostSamples = New-Object 'System.Collections.Generic.List[string]'
    $slowDayValues = New-Object 'System.Collections.Generic.List[double]'
    $slowDayTop = New-Object 'System.Collections.Generic.List[object]'
    $slowStageValues = New-Object 'System.Collections.Generic.List[double]'
    $slowStageTop = New-Object 'System.Collections.Generic.List[object]'
    $saveEvents = New-Object 'System.Collections.Generic.List[object]'

    $lineIndex = 0
    $lastSaveEvent = $null
    $stackFrames = 0
    $reader = Open-SharedLogReader -Path $path -Encoding $utf8
    try {
        while ($null -ne ($line = $reader.ReadLine())) {
            if ($lineIndex -lt $selectedStart) {
                $lineIndex++
                continue
            }
        $displayLine = $lineIndex + 1
        $lineIndex++

        $isSxb = $line -match '\[SXB\]|org\.sectorbourse|SectorBourse'
        $benign =
            $isSxb -and (
                $line -match '\[SXB\]\[FUND\] Fund initialization deferred' -or
                $line -match '\[SXB\]\[CATALOG\] rejected ' -or
                $line -match '\[SXB\]\[DEV\].*event=GAME_LOAD status=UNAVAILABLE' -or
                $line -match '\[SXB\]\[SAVE\] event=GAME_LOAD status=UNAVAILABLE' -or
                $line -match '\[SXB\]\[DEV\].*CAMPAIGN-LISTENER;ctx=result=REPAIRED' -or
                $line -match '\[SXB\]\[SAVE\].*diagnostic=none' -or
                $line -match 'SXB-DEV-(?:DAY|STAGE)-SLOW' -or
                $line -match '\[SXB\]\[SAVE\] Fresh runtime bootstrap deferred' -or
                $line -match '\[SXB\] Terminal ability registration deferred' -or
                $line -match '\[SXB\]\[SAVE\] Deferred fresh runtime bootstrap completed' -or
                $line -match '\[SXB\]\[DEV\].*Bootstrap;ctx=attempt='
            )
        if ($benign) {
            $section.benignSxbCount++
        }

        if ($line -match 'OutOfMemoryError|StackOverflowError|Exception in thread|A fatal error has been detected|# A fatal error|hs_err_pid|Uncaught (?:exception|error)') {
            $section.fatalCount++
            if ($fatalLines.Count -lt 12) {
                $fatalLines.Add("L${displayLine}: $line")
            }
        }
        if ($line -match '^\s*at (?:app//)?org\.sectorbourse\.') {
            $stackFrames++
        }

        if ($line -match 'SXB-DEV-DAY-SLOW') {
            $totalMatch = [regex]::Match($line, 'totalUs=(\d+)')
            if ($totalMatch.Success) {
                $ms = [double]$totalMatch.Groups[1].Value / 1000.0
                $slowDayValues.Add($ms)
                $dayMatch = [regex]::Match($line, 'day=(\d+)')
                $slowDayTop.Add(
                    [pscustomobject]@{
                        line = $displayLine
                        day = if ($dayMatch.Success) { [int64]$dayMatch.Groups[1].Value } else { $null }
                        totalMs = [Math]::Round($ms, 3)
                        context = $line.Trim()
                    }
                )
            }
        }
        if ($line -match 'SXB-DEV-STAGE-SLOW') {
            $totalMatch = [regex]::Match($line, 'elapsedUs=(\d+)')
            if ($totalMatch.Success) {
                $ms = [double]$totalMatch.Groups[1].Value / 1000.0
                $slowStageValues.Add($ms)
                $contextMatch = [regex]::Match($line, 'ctx=([A-Za-z0-9_.-]+)')
                $slowStageTop.Add(
                    [pscustomobject]@{
                        line = $displayLine
                        context = if ($contextMatch.Success) { $contextMatch.Groups[1].Value } else { '' }
                        elapsedMs = [Math]::Round($ms, 3)
                    }
                )
            }
        }

        if ($line -match '\[SXB\]\[SAVE\] event=([A-Z_]+).*?status=([A-Z_]+).*?diagnostic=([^\s]+)') {
            $event = [pscustomobject]@{
                line = $displayLine
                eventName = $Matches[1]
                status = $Matches[2]
                diagnostic = $Matches[3]
                raw = $line.Trim()
            }
            $saveEvents.Add($event)
            $lastSaveEvent = $event
            $expectedUnboundLoad =
                $Matches[1] -eq 'GAME_LOAD' -and $Matches[3] -eq 'SXB-RUNTIME-NOT-BOUND'
            if ($Matches[3] -ne 'none' -and -not $expectedUnboundLoad) {
                Add-LogIssue $Report 'error' 'SXB-PROBE-SAVE-DIAGNOSTIC' "L${displayLine}: save event reports diagnostic $($Matches[3])"
            }
        }

        if ($isSxb) {
            $sxbError =
                $line -match '\[SXB\]\[DIAG\]' -or
                $line -match 'SXB-[A-Z0-9-]+-FAIL\b' -or
                $line -match 'failure=(?!none\b)\S+' -or
                $line -match '\[SXB\]\[DIAG\].*SXB-[A-Z0-9-]+'
            if ($sxbError -and -not $benign) {
                $section.sxbIncidentCount++
                if ($incidentLines.Count -lt 20) {
                    $incidentLines.Add("L${displayLine}: $line")
                }
                Add-LogIssue $Report 'error' 'SXB-PROBE-SXB-INCIDENT' "L${displayLine}: $($line.Trim())"
            } elseif ($line -match '\b(ERROR|WARN)\b' -and -not $benign) {
                $section.sxbWarningCount++
                if ($warningLines.Count -lt 20) {
                    $warningLines.Add("L${displayLine}: $line")
                }
                Add-LogIssue $Report 'warning' 'SXB-PROBE-SXB-WARNING' "L${displayLine}: $($line.Trim())"
            }
        } elseif ($line -match '\bERROR\b') {
            $section.hostErrorCount++
            if ($hostSamples.Count -lt 8) {
                $hostSamples.Add("L${displayLine}: $line")
            }
            if ($Options.IncludeHostErrors) {
                Add-LogIssue $Report 'warning' 'SXB-PROBE-HOST-ERROR' "L${displayLine}: $($line.Trim())"
            }
        }
        }
    } finally {
        $reader.Dispose()
    }

    $section.hostErrorSamples = @($hostSamples)
    $section.saveEvents = @($saveEvents | Select-Object -Last 8)
    $section.latestSaveEvent = $lastSaveEvent
    if ($slowDayValues.Count -gt 0) {
        $section.slowDays.count = $slowDayValues.Count
        $section.slowDays.maxMs = [Math]::Round(($slowDayValues | Measure-Object -Maximum).Maximum, 3)
        $section.slowDays.p95Ms = [Math]::Round((Get-Percentile $slowDayValues.ToArray() 0.95), 3)
        $section.slowDays.top = @($slowDayTop | Sort-Object totalMs -Descending | Select-Object -First 5)
        if ($section.slowDays.maxMs -ge $Options.DaySlowWarnMs) {
            Add-LogIssue $Report 'warning' 'SXB-PROBE-DAY-SLOW' "Slow market/day boundary: max=$($section.slowDays.maxMs)ms p95=$($section.slowDays.p95Ms)ms samples=$($slowDayValues.Count)"
        }
    }
    if ($slowStageValues.Count -gt 0) {
        $section.slowStages.count = $slowStageValues.Count
        $section.slowStages.maxMs = [Math]::Round(($slowStageValues | Measure-Object -Maximum).Maximum, 3)
        $section.slowStages.p95Ms = [Math]::Round((Get-Percentile $slowStageValues.ToArray() 0.95), 3)
        $section.slowStages.top = @($slowStageTop | Sort-Object elapsedMs -Descending | Select-Object -First 5)
        if ($section.slowStages.maxMs -ge $Options.StageSlowWarnMs) {
            Add-LogIssue $Report 'warning' 'SXB-PROBE-STAGE-SLOW' "Slow runtime stage: max=$($section.slowStages.maxMs)ms p95=$($section.slowStages.p95Ms)ms samples=$($slowStageValues.Count)"
        }
    }
    if ($stackFrames -gt 0 -and $section.sxbIncidentCount -eq 0) {
        Add-LogIssue $Report 'error' 'SXB-PROBE-SXB-STACK' "Found $stackFrames Sector Bourse stack frame(s) without a captured SXB incident line"
    }

    $codes = New-Object 'System.Collections.Generic.HashSet[string]'
    foreach ($line in $incidentLines) {
        foreach ($match in [regex]::Matches($line, 'SXB-[A-Z0-9-]{4,}')) {
            [void]$codes.Add($match.Value.TrimEnd('-'))
        }
    }
    $section.extractedCodes = @($codes | Sort-Object)
}

function Add-MetricsIssue {
    param($Report, [string]$Severity, [string]$Code, [string]$Message)
    Add-ProbeIssue -Report $Report -Severity $Severity -Code $Code -Source 'runtimeMetrics' -Message $Message
}

# 读取终端最近一次写出的只读运行时遥测并对照阈值。
# schemaVersion 小于 4 只代表样本来自旧构建，按 warning 报告而不是伪造当前性能结论；
# generatedAt 只用于判断陈旧度，所有数值保持原始单位（毫秒、MB），不参与业务计算。
function Invoke-MetricsProbe {
    param($Report, [hashtable]$Options)
    $root = $Options.DiagnosticsRoot
    $candidates = @()
    if (-not [string]::IsNullOrWhiteSpace($root)) {
        $candidates += Join-Path $root 'latest-runtime-metrics.json.data'
        $candidates += Join-Path $root 'latest-runtime-metrics.json'
    }
    $path = $candidates | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
    $section = [ordered]@{
        path = ''
        available = $false
        schemaVersion = $null
        generatedAt = ''
        ageMinutes = $null
        samplingWindowMs = $null
        frame = $null
        render = $null
        jni = $null
        persistence = $null
        jvm = $null
        display = $null
    }
    $Report.metrics = $section
    if ($null -eq $path) {
        Add-MetricsIssue $Report 'info' 'SXB-PROBE-METRICS-MISSING' 'runtime metrics file not found; open/close the trading terminal to generate one'
        return
    }
    $section.path = [string]$path
    try {
        $raw = [System.IO.File]::ReadAllText($path, [System.Text.Encoding]::UTF8)
        $data = $raw | ConvertFrom-Json
    } catch {
        Add-MetricsIssue $Report 'error' 'SXB-PROBE-METRICS-INVALID' "Cannot parse runtime metrics: $($_.Exception.Message)"
        return
    }
    $section.available = $true
    $section.schemaVersion = Get-PropertyValue $data 'schemaVersion'
    $section.generatedAt = [string](Get-PropertyValue $data 'generatedAt' '')
    $section.samplingWindowMs = Get-PropertyValue $data 'samplingWindowMs'
    $section.frame = Get-PropertyValue $data 'frame'
    $section.render = Get-PropertyValue $data 'render'
    $section.jni = Get-PropertyValue $data 'jni'
    $section.persistence = Get-PropertyValue $data 'persistence'
    $section.jvm = Get-PropertyValue $data 'jvm'
    $section.display = Get-PropertyValue $data 'display'

    if ($null -eq $section.schemaVersion) {
        Add-MetricsIssue $Report 'warning' 'SXB-PROBE-METRICS-SCHEMA' 'runtime metrics has no schemaVersion'
    } elseif ([int]$section.schemaVersion -lt 4) {
        Add-MetricsIssue $Report 'warning' 'SXB-PROBE-METRICS-SCHEMA' "runtime metrics schema is $($section.schemaVersion); current producer emits schema 4"
    }

    if (-not [string]::IsNullOrWhiteSpace($section.generatedAt)) {
        try {
            $generated = [DateTimeOffset]::Parse($section.generatedAt, [Globalization.CultureInfo]::InvariantCulture)
            $age = ([DateTimeOffset]::UtcNow - $generated.ToUniversalTime()).TotalMinutes
            $section.ageMinutes = [Math]::Round($age, 1)
            $running = [bool]$Report.process.running
            if ($age -gt 1440 -and -not $running) {
                Add-MetricsIssue $Report 'info' 'SXB-PROBE-METRICS-STALE' "runtime metrics are $($section.ageMinutes) minutes old"
            } elseif ($age -gt 2 -and $running) {
                Add-MetricsIssue $Report 'warning' 'SXB-PROBE-METRICS-STALE' "game is running but runtime metrics are $($section.ageMinutes) minutes old"
            }
        } catch {
            Add-MetricsIssue $Report 'warning' 'SXB-PROBE-METRICS-TIME' 'generatedAt is not a valid ISO timestamp'
        }
    }

    $frame = $section.frame
    if ($null -ne $frame) {
        $samples = [int](Get-PropertyValue $frame 'samples' 0)
        $fps = Get-PropertyValue $frame 'averageFps'
        $p95 = Get-PropertyValue $frame 'p95Ms'
        $p99 = Get-PropertyValue $frame 'p99Ms'
        if ($samples -gt 0 -and $null -ne $fps -and [double]$fps -lt $Options.MinAverageFps) {
            Add-MetricsIssue $Report 'warning' 'SXB-PROBE-FPS' "averageFps=$fps below threshold $($Options.MinAverageFps)"
        }
        if ($samples -gt 0 -and $null -ne $p95 -and [double]$p95 -gt $Options.FrameP95WarnMs) {
            Add-MetricsIssue $Report 'warning' 'SXB-PROBE-FRAME-P95' "frame p95=$p95 ms above threshold $($Options.FrameP95WarnMs) ms"
        }
        if ($samples -gt 0 -and $null -ne $p99 -and [double]$p99 -gt $Options.FrameP99WarnMs) {
            Add-MetricsIssue $Report 'warning' 'SXB-PROBE-FRAME-P99' "frame p99=$p99 ms above threshold $($Options.FrameP99WarnMs) ms"
        }
    }
    $render = $section.render
    if ($null -ne $render) {
        $samples = [int](Get-PropertyValue $render 'samples' 0)
        $p95 = Get-PropertyValue $render 'p95Ms'
        if ($samples -gt 0 -and $null -ne $p95 -and [double]$p95 -gt $Options.RenderP95WarnMs) {
            Add-MetricsIssue $Report 'warning' 'SXB-PROBE-RENDER-P95' "render p95=$p95 ms above threshold $($Options.RenderP95WarnMs) ms"
        }
    }
    if ($null -ne $section.jni) {
        foreach ($stage in $section.jni.PSObject.Properties) {
            $p95 = Get-PropertyValue $stage.Value 'p95Ms'
            $samples = [int](Get-PropertyValue $stage.Value 'samples' 0)
            if ($samples -gt 0 -and $null -ne $p95 -and [double]$p95 -gt $Options.JniP95WarnMs) {
                Add-MetricsIssue $Report 'warning' 'SXB-PROBE-JNI-P95' "JNI $($stage.Name) p95=$p95 ms above threshold $($Options.JniP95WarnMs) ms"
            }
        }
    }
    if ($null -ne $section.persistence) {
        foreach ($stage in $section.persistence.PSObject.Properties) {
            $p95 = Get-PropertyValue $stage.Value 'p95Ms'
            $samples = [int](Get-PropertyValue $stage.Value 'samples' 0)
            if ($samples -gt 0 -and $null -ne $p95 -and [double]$p95 -gt $Options.PersistenceP95WarnMs) {
                Add-MetricsIssue $Report 'warning' 'SXB-PROBE-PERSIST-P95' "Persistence $($stage.Name) p95=$p95 ms above threshold $($Options.PersistenceP95WarnMs) ms"
            }
        }
    }
    if ($null -ne $section.jvm) {
        $used = Get-PropertyValue $section.jvm 'heapUsedMb'
        $maximum = Get-PropertyValue $section.jvm 'heapMaxMb'
        if ($null -ne $used -and $null -ne $maximum -and [double]$maximum -gt 0) {
            $ratio = [double]$used / [double]$maximum
            if ($ratio -ge 0.92) {
                Add-MetricsIssue $Report 'warning' 'SXB-PROBE-HEAP' "Heap use is $([Math]::Round($ratio * 100.0, 1))% ($used / $maximum MB)"
            }
        }
    }
}

function Add-StoreIssue {
    param($Report, [string]$Severity, [string]$Code, [string]$Message)
    Add-ProbeIssue -Report $Report -Severity $Severity -Code $Code -Source 'incidentStore' -Message $Message
}

# 从已脱敏二进制 incident 包中提取稳定 SXB 错误码。
# 该扫描只做 ASCII 字节匹配，不解释或回显诊断正文，也不把非 UTF-8 字段转成宿主文本；
# 共享基础设施自身的 SXB-DIAG-INCIDENT 标签被排除，只保留真正的事件原因码。
function Get-AsciiErrorCodes {
    param([byte[]]$Bytes)
    $latin1 = [System.Text.Encoding]::GetEncoding(28591)
    $text = $latin1.GetString($Bytes)
    $codes = New-Object 'System.Collections.Generic.HashSet[string]'
    foreach ($match in [regex]::Matches($text, 'SXB-[A-Z0-9-]{4,}')) {
        $code = $match.Value.TrimEnd('-')
        if ($code -ne 'SXB-DIAG-INCIDENT') {
            [void]$codes.Add($code)
        }
    }
    return @($codes | Sort-Object)
}

# 校验 flight.sxb 的固定大端头与尾部 SHA-256。
# 偏移与 rust/crates/sxb-flight-recorder/src/codec.rs 的 v1 编码一致：
# magic(8) + version(2) + headerBytes(2) + capacity(8) + retained(8)，
# 随后为 accepted/dropped 计数和 payloadLength；这里只核对边界、计数和完整性，不替代 Rust 记录解析器。
function Invoke-FlightSnapshotCheck {
    param($Report, [string]$Path)
    $result = [ordered]@{
        path = $Path
        available = $false
        valid = $false
        bytes = 0
        capacity = $null
        retained = $null
        sha256 = ''
    }
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        return $result
    }
    $result.available = $true
    try {
        $bytes = [System.IO.File]::ReadAllBytes($Path)
        $result.bytes = $bytes.Length
        if ($bytes.Length -lt 100) {
            Add-StoreIssue $Report 'error' 'SXB-PROBE-FLIGHT-TRUNCATED' "flight.sxb is too short: $($bytes.Length) bytes"
            return $result
        }
        $magic = [System.Text.Encoding]::ASCII.GetString($bytes, 0, 8)
        $version = Get-BEValue $bytes 8 2
        $headerBytes = Get-BEValue $bytes 10 2
        $capacity = Get-BEValue $bytes 12 8
        $retained = Get-BEValue $bytes 20 8
        $payloadBytes = Get-BEValue $bytes 60 8
        $result.capacity = $capacity
        $result.retained = $retained
        if ($magic -ne $FlightMagic -or $version -ne 1 -or $headerBytes -ne 68) {
            Add-StoreIssue $Report 'error' 'SXB-PROBE-FLIGHT-HEADER' "flight.sxb header is invalid (magic=$magic version=$version header=$headerBytes)"
            return $result
        }
        $expectedLength = [int64]$headerBytes + [int64]$payloadBytes + 32
        if ($expectedLength -ne $bytes.Length) {
            Add-StoreIssue $Report 'error' 'SXB-PROBE-FLIGHT-LENGTH' "flight.sxb length mismatch: expected=$expectedLength actual=$($bytes.Length)"
            return $result
        }
        $checksumOffset = $bytes.Length - 32
        $computed = Get-Sha256Range $bytes 0 $checksumOffset
        $supplied = New-Object byte[] 32
        [System.Array]::Copy($bytes, $checksumOffset, $supplied, 0, 32)
        if (-not (Test-BytesEqual $computed $supplied)) {
            Add-StoreIssue $Report 'error' 'SXB-PROBE-FLIGHT-CHECKSUM' 'flight.sxb checksum mismatch'
            return $result
        }
        if ($capacity -eq 0 -or $retained -gt $capacity) {
            Add-StoreIssue $Report 'error' 'SXB-PROBE-FLIGHT-COUNTS' "flight.sxb counters are invalid (capacity=$capacity retained=$retained)"
            return $result
        }
        $result.sha256 = Get-BytesHex $computed
        $result.valid = $true
    } catch {
        Add-StoreIssue $Report 'error' 'SXB-PROBE-FLIGHT-READ' "Cannot read flight.sxb: $($_.Exception.Message)"
    }
    return $result
}

# 只读检查 incident 存储的完整性：
# - incidents.idx = magic(8) + version(2) + count(4) + 每条 sequence(8,大端) / size(8,大端) / sha256(32) + 尾部 SHA-256；
# - 每条索引必须单调递增、包大小受限、文件实际长度与哈希完全匹配；
# - 剩余包只作为孤儿告警，残留 .tmp 文件只报告，不自动修复或删除任何诊断产物。
function Invoke-IncidentStoreProbe {
    param($Report, [hashtable]$Options)
    $root = $Options.DiagnosticsRoot
    $incidentRoot = if ([string]::IsNullOrWhiteSpace($root)) { '' } else { Join-Path $root 'incidents' }
    $section = [ordered]@{
        root = $incidentRoot
        available = $false
        indexExists = $false
        indexValid = $false
        packageCount = 0
        referencedPackageCount = 0
        totalBytes = 0
        flight = $null
        latestPackages = @()
        packageCodes = @()
        orphanPackages = @()
        temporaryFiles = @()
    }
    $Report.incidentStore = $section
    if ([string]::IsNullOrWhiteSpace($incidentRoot) -or -not (Test-Path -LiteralPath $incidentRoot -PathType Container)) {
        return
    }
    $section.available = $true
    $indexPath = Join-Path $incidentRoot 'incidents.idx'
    $packageFiles = @(Get-ChildItem -LiteralPath $incidentRoot -File -Filter 'incident-*.sxbi' | Sort-Object Name)
    $section.packageCount = $packageFiles.Count
    $section.temporaryFiles = @(
        @('incidents.idx.tmp', 'incident.tmp', 'flight.sxb.tmp') |
            ForEach-Object {
                $candidate = Join-Path $incidentRoot $_
                if (Test-Path -LiteralPath $candidate -PathType Leaf) { $_ }
            }
    )
    foreach ($temp in $section.temporaryFiles) {
        Add-StoreIssue $Report 'warning' 'SXB-PROBE-STORE-TEMP' "Interrupted diagnostic write artifact remains: $temp"
    }
    $flightPath = Join-Path $incidentRoot 'flight.sxb'
    if (-not (Test-Path -LiteralPath $flightPath -PathType Leaf)) {
        $legacyFlightPath = Join-Path $root 'flight.sxb'
        if (Test-Path -LiteralPath $legacyFlightPath -PathType Leaf) {
            $flightPath = $legacyFlightPath
        }
    }
    $section.flight = Invoke-FlightSnapshotCheck $Report $flightPath

    if (-not (Test-Path -LiteralPath $indexPath -PathType Leaf)) {
        if ($packageFiles.Count -gt 0) {
            Add-StoreIssue $Report 'error' 'SXB-PROBE-INDEX-MISSING' "incidents.idx is missing while $($packageFiles.Count) package(s) exist"
        }
        return
    }
    $section.indexExists = $true
    try {
        $bytes = [System.IO.File]::ReadAllBytes($indexPath)
        if ($bytes.Length -lt 46) {
            Add-StoreIssue $Report 'error' 'SXB-PROBE-INDEX-TRUNCATED' "incidents.idx is too short: $($bytes.Length)"
            return
        }
        $magic = [System.Text.Encoding]::ASCII.GetString($bytes, 0, 8)
        $version = Get-BEValue $bytes 8 2
        [uint64]$countValue = Get-BEValue $bytes 10 4
        if ($magic -ne $IndexMagic -or $version -ne 1) {
            Add-StoreIssue $Report 'error' 'SXB-PROBE-INDEX-HEADER' "incidents.idx header is invalid (magic=$magic version=$version)"
            return
        }
        if ($countValue -gt $IncidentStoreMaxFiles) {
            Add-StoreIssue $Report 'error' 'SXB-PROBE-STORE-POLICY' "incident package count $countValue exceeds policy $IncidentStoreMaxFiles"
            return
        }
        $count = [int]$countValue
        $expectedLength = 14 + ($count * 48) + 32
        if ($expectedLength -ne $bytes.Length) {
            Add-StoreIssue $Report 'error' 'SXB-PROBE-INDEX-LENGTH' "incidents.idx length mismatch: expected=$expectedLength actual=$($bytes.Length)"
            return
        }
        $checksumOffset = $bytes.Length - 32
        $computed = Get-Sha256Range $bytes 0 $checksumOffset
        $supplied = New-Object byte[] 32
        [System.Array]::Copy($bytes, $checksumOffset, $supplied, 0, 32)
        if (-not (Test-BytesEqual $computed $supplied)) {
            Add-StoreIssue $Report 'error' 'SXB-PROBE-INDEX-CHECKSUM' 'incidents.idx checksum mismatch'
            return
        }
        $expectedNames = New-Object 'System.Collections.Generic.HashSet[string]'
        $offset = 14
        [uint64]$previous = 0
        [int64]$totalBytes = 0
        $validEntries = $true
        for ($entry = 0; $entry -lt $count; $entry++) {
            [uint64]$sequence = Get-BEValue $bytes $offset 8
            [uint64]$packageBytes = Get-BEValue $bytes ($offset + 8) 8
            $digest = New-Object byte[] 32
            [System.Array]::Copy($bytes, $offset + 16, $digest, 0, 32)
            $offset += 48
            if ($sequence -eq 0 -or $sequence -le $previous) {
                Add-StoreIssue $Report 'error' 'SXB-PROBE-INDEX-SEQUENCE' "incident index sequence is non-increasing at entry $entry"
                $validEntries = $false
            }
            if ($packageBytes -eq 0 -or [int64]$packageBytes -gt $IncidentPackageMaxBytes) {
                Add-StoreIssue $Report 'error' 'SXB-PROBE-INDEX-PACKAGE-SIZE' "incident $sequence declares invalid package size $packageBytes"
                $validEntries = $false
            }
            $totalBytes += [int64]$packageBytes
            $name = 'incident-{0:x16}.sxbi' -f $sequence
            [void]$expectedNames.Add($name)
            $packagePath = Join-Path $incidentRoot $name
            if (-not (Test-Path -LiteralPath $packagePath -PathType Leaf)) {
                Add-StoreIssue $Report 'error' 'SXB-PROBE-INDEX-PACKAGE-MISSING' "Indexed incident package is missing: $name"
                $validEntries = $false
            } else {
                $section.referencedPackageCount++
                $fileInfo = Get-Item -LiteralPath $packagePath
                if ([int64]$fileInfo.Length -ne [int64]$packageBytes) {
                    Add-StoreIssue $Report 'error' 'SXB-PROBE-INDEX-PACKAGE-LENGTH' "$name size mismatch: index=$packageBytes file=$($fileInfo.Length)"
                    $validEntries = $false
                }
                $actualDigest = Get-FileSha256Bytes $packagePath
                if (-not (Test-BytesEqual $actualDigest $digest)) {
                    Add-StoreIssue $Report 'error' 'SXB-PROBE-INDEX-PACKAGE-HASH' "$name SHA-256 differs from index"
                    $validEntries = $false
                }
            }
            $previous = $sequence
        }
        $section.totalBytes = $totalBytes
        if ($totalBytes -gt $IncidentStoreMaxBytes) {
            Add-StoreIssue $Report 'error' 'SXB-PROBE-STORE-POLICY' "incident package bytes $totalBytes exceed policy $IncidentStoreMaxBytes"
        }
        $section.orphanPackages = @($packageFiles | Where-Object { -not $expectedNames.Contains($_.Name) } | ForEach-Object { $_.Name })
        if ($section.orphanPackages.Count -gt 0) {
            Add-StoreIssue $Report 'warning' 'SXB-PROBE-ORPHAN-PACKAGE' "Unindexed incident package(s): $($section.orphanPackages -join ', ')"
        }
        $section.indexValid = $validEntries

        $codes = New-Object 'System.Collections.Generic.HashSet[string]'
        $latest = $packageFiles | Select-Object -Last 8
        foreach ($file in $latest) {
            $fileCodes = @(Get-AsciiErrorCodes ([System.IO.File]::ReadAllBytes($file.FullName)))
            foreach ($code in $fileCodes) {
                [void]$codes.Add($code)
            }
            $section.latestPackages += [pscustomobject]@{
                name = $file.Name
                bytes = $file.Length
                lastWriteTime = $file.LastWriteTimeUtc.ToString('o')
                codes = $fileCodes
            }
        }
        $section.packageCodes = @($codes | Sort-Object)
    } catch {
        Add-StoreIssue $Report 'error' 'SXB-PROBE-INDEX-READ' "Cannot inspect incident store: $($_.Exception.Message)"
    }
}

# 组合所有只读探针；-Offline 只跳过进程探测，不改变文件解析结果。
# 所有路径在调用前已解析为绝对路径，输出仅在内存中汇总，由调用方决定人类文本或 JSON。
function Invoke-Probe {
    param([hashtable]$Options)
    $mode = if ($Options.Offline) { 'offline' } else { 'runtime-snapshot' }
    $report = New-ProbeReport $mode
    if (-not $Options.Offline) {
        $report.process.checked = $true
        try {
            $processes = @(Get-Process -Name 'starsector' -ErrorAction SilentlyContinue)
            $report.process.running = $processes.Count -gt 0
            $report.process.processIds = @($processes | ForEach-Object { $_.Id })
        } catch {
            $report.process.checked = $false
        }
    }
    if (-not [string]::IsNullOrWhiteSpace($Options.GameRoot)) {
        if ([string]::IsNullOrWhiteSpace($Options.LogPath)) {
            $Options.LogPath = Join-Path $Options.GameRoot 'starsector-core\starsector.log'
        }
        if ([string]::IsNullOrWhiteSpace($Options.SavesPath)) {
            $Options.SavesPath = Join-Path $Options.GameRoot 'saves'
        }
    }
    if (-not [string]::IsNullOrWhiteSpace($Options.SavesPath) -and [string]::IsNullOrWhiteSpace($Options.DiagnosticsRoot)) {
        $Options.DiagnosticsRoot = Join-Path $Options.SavesPath 'common\sector_bourse\diagnostics'
    }
    Invoke-LogProbe -Report $report -Options $Options
    Invoke-MetricsProbe -Report $report -Options $Options
    Invoke-IncidentStoreProbe -Report $report -Options $Options
    return $report
}

function Get-ProbeCounts {
    param($Report)
    $errors = @($Report.issues | Where-Object { $_.severity -eq 'error' }).Count
    $warnings = @($Report.issues | Where-Object { $_.severity -eq 'warning' }).Count
    return [pscustomobject]@{ errors = $errors; warnings = $warnings }
}

function Write-ProbeHuman {
    param($Report, [bool]$FailWarnings)
    $counts = Get-ProbeCounts $Report
    [Console]::Out.WriteLine('SXB_RUNTIME_PROBE')
    [Console]::Out.WriteLine("mode=$($Report.mode) errors=$($counts.errors) warnings=$($counts.warnings)")
    if ($Report.process.checked) {
        [Console]::Out.WriteLine("game_running=$($Report.process.running) pids=$(@($Report.process.processIds) -join ',')")
    }
    if ($Report.log.available) {
        [Console]::Out.WriteLine("log_sessions=$(@($Report.log.sessionStarts).Count) selected_start_line=$($Report.log.selectedStartLine) selected_lines=$($Report.log.selectedLines)")
        [Console]::Out.WriteLine("log_incidents=$($Report.log.sxbIncidentCount) sxb_warnings=$($Report.log.sxbWarningCount) fatal=$($Report.log.fatalCount) host_errors=$($Report.log.hostErrorCount)")
        if ($null -ne $Report.log.slowDays.maxMs) {
            [Console]::Out.WriteLine("day_slow_samples=$($Report.log.slowDays.count) max_ms=$($Report.log.slowDays.maxMs) p95_ms=$($Report.log.slowDays.p95Ms)")
        }
        if ($null -ne $Report.log.slowStages.maxMs) {
            [Console]::Out.WriteLine("stage_slow_samples=$($Report.log.slowStages.count) max_ms=$($Report.log.slowStages.maxMs) p95_ms=$($Report.log.slowStages.p95Ms)")
        }
        if ($null -ne $Report.log.latestSaveEvent) {
            [Console]::Out.WriteLine("latest_save_event=$($Report.log.latestSaveEvent.eventName) status=$($Report.log.latestSaveEvent.status) diagnostic=$($Report.log.latestSaveEvent.diagnostic)")
        }
    }
    if ($Report.metrics.available) {
        [Console]::Out.WriteLine("metrics_schema=$($Report.metrics.schemaVersion) fps=$(Get-PropertyValue $Report.metrics.frame 'averageFps') frame_p95=$(Get-PropertyValue $Report.metrics.frame 'p95Ms') frame_p99=$(Get-PropertyValue $Report.metrics.frame 'p99Ms')")
    }
    if ($Report.incidentStore.available) {
        [Console]::Out.WriteLine("incident_index=$($Report.incidentStore.indexExists)/$($Report.incidentStore.indexValid) packages=$($Report.incidentStore.packageCount) referenced=$($Report.incidentStore.referencedPackageCount) total_bytes=$($Report.incidentStore.totalBytes)")
        if ($null -ne $Report.incidentStore.flight) {
            [Console]::Out.WriteLine("flight_snapshot=$($Report.incidentStore.flight.valid) bytes=$($Report.incidentStore.flight.bytes)")
        }
        if (@($Report.incidentStore.packageCodes).Count -gt 0) {
            [Console]::Out.WriteLine("incident_codes=$(@($Report.incidentStore.packageCodes) -join ',')")
        }
    }
    foreach ($issue in $Report.issues) {
        [Console]::Out.WriteLine(("[{0}] {1} ({2}) {3}" -f $issue.severity.ToUpperInvariant(), $issue.code, $issue.source, $issue.message))
    }
    $failed = if ($FailWarnings) { ($counts.errors + $counts.warnings) -gt 0 } else { $counts.errors -gt 0 }
    return $failed
}

function ConvertTo-BEBytes {
    param([uint64]$Value, [int]$Width)
    $bytes = New-Object byte[] $Width
    for ($index = $Width - 1; $index -ge 0; $index--) {
        $bytes[$index] = [byte]($Value -band 0xFF)
        $Value = $Value -shr 8
    }
    return ,$bytes
}

function Write-SelfTestStore {
    param([string]$Root, [bool]$CorruptIndex = $false)
    $incidentRoot = Join-Path $Root 'incidents'
    [void][System.IO.Directory]::CreateDirectory($incidentRoot)
    $package = [System.Text.Encoding]::ASCII.GetBytes('SXBINCDP-offline-probe-fixture-SXB-UI-CHAIN-MISMATCH-')
    [System.IO.File]::WriteAllBytes((Join-Path $incidentRoot 'incident-0000000000000001.sxbi'), $package)
    $digest = Get-Sha256Range $package 0 $package.Length
    $payload = New-Object 'System.Collections.Generic.List[byte]'
    $payload.AddRange([byte[]][System.Text.Encoding]::ASCII.GetBytes($IndexMagic))
    $payload.AddRange([byte[]](ConvertTo-BEBytes 1 2))
    $payload.AddRange([byte[]](ConvertTo-BEBytes 1 4))
    $payload.AddRange([byte[]](ConvertTo-BEBytes 1 8))
    $payload.AddRange([byte[]](ConvertTo-BEBytes ([uint64]$package.Length) 8))
    $payload.AddRange([byte[]]$digest)
    $payloadBytes = $payload.ToArray()
    $checksum = Get-Sha256Range $payloadBytes 0 $payloadBytes.Length
    if ($CorruptIndex) {
        $payloadBytes[$payloadBytes.Length - 1] = $payloadBytes[$payloadBytes.Length - 1] -bxor 0xFF
    }
    $index = New-Object byte[] ($payloadBytes.Length + $checksum.Length)
    [System.Array]::Copy($payloadBytes, 0, $index, 0, $payloadBytes.Length)
    [System.Array]::Copy($checksum, 0, $index, $payloadBytes.Length, $checksum.Length)
    [System.IO.File]::WriteAllBytes((Join-Path $incidentRoot 'incidents.idx'), $index)

    $flight = New-Object byte[] 100
    [System.Array]::Copy([System.Text.Encoding]::ASCII.GetBytes($FlightMagic), 0, $flight, 0, 8)
    [System.Array]::Copy([byte[]](ConvertTo-BEBytes 1 2), 0, $flight, 8, 2)
    [System.Array]::Copy([byte[]](ConvertTo-BEBytes 68 2), 0, $flight, 10, 2)
    [System.Array]::Copy([byte[]](ConvertTo-BEBytes 512 8), 0, $flight, 12, 8)
    $flightChecksum = Get-Sha256Range $flight 0 68
    [System.Array]::Copy($flightChecksum, 0, $flight, 68, 32)
    [System.IO.File]::WriteAllBytes((Join-Path $incidentRoot 'flight.sxb'), $flight)
}

# 在系统临时目录构造最小只读夹具，覆盖日志会话切片、慢样本、性能阈值、
# 正常/损坏索引、flight 校验与稳定错误码提取。清理范围严格限定在以
# sector-bourse-probe- 开头的临时目录，不接触正式存档或游戏安装目录。
function Invoke-SelfTest {
    $tempRoot = Join-Path ([System.IO.Path]::GetTempPath()) ('sector-bourse-probe-' + [Guid]::NewGuid().ToString('N'))
    try {
        [void][System.IO.Directory]::CreateDirectory($tempRoot)
        $logPath = Join-Path $tempRoot 'starsector.log'
        $diagnosticsRoot = Join-Path $tempRoot 'diagnostics'
        [void][System.IO.Directory]::CreateDirectory($diagnosticsRoot)
        $logText = @(
            '1 [main] INFO com.fs.starfarer.StarfarerLauncher - launch one',
            '2 [Thread-3] ERROR old failure should be excluded OutOfMemoryError',
            '3 [main] INFO com.fs.starfarer.StarfarerLauncher - launch two',
            '4 [Thread-3] INFO org.sectorbourse.adapters.starsector.SectorBourseModPlugin - [SXB][FUND] Fund initialization deferred until product catalog and quotes are available: day=1',
            '5 [Thread-3] INFO org.sectorbourse.adapters.starsector.market.StarsectorMarketDayOpenSource - [SXB][DEV] code=SXB-DEV-DAY-SLOW;ctx=ctx=day-inputs day=2 totalUs=310000 economyUs=100',
            '6 [Thread-3] WARN org.sectorbourse.adapters.starsector.SectorBourseModPlugin - [SXB][DIAG] incidentId=x SXB-UI-CHAIN-MISMATCH'
        ) -join [Environment]::NewLine
        [System.IO.File]::WriteAllText($logPath, $logText, (New-Object System.Text.UTF8Encoding($false)))
        $metrics = [ordered]@{
            schemaVersion = 4
            generatedAt = [DateTimeOffset]::UtcNow.ToString('o')
            samplingWindowMs = 1000
            frame = [ordered]@{ samples = 100; averageFps = 48.0; p95Ms = 30.0; p99Ms = 50.0 }
            render = [ordered]@{ samples = 100; p95Ms = 2.0 }
            jni = [ordered]@{ OBS = [ordered]@{ samples = 2; p95Ms = 10.0 } }
            persistence = [ordered]@{ RST = [ordered]@{ samples = 1; p95Ms = 100.0 } }
            jvm = [ordered]@{ heapUsedMb = 100.0; heapMaxMb = 1000.0 }
        }
        [System.IO.File]::WriteAllText(
            (Join-Path $diagnosticsRoot 'latest-runtime-metrics.json.data'),
            ($metrics | ConvertTo-Json -Depth 8),
            (New-Object System.Text.UTF8Encoding($false))
        )
        Write-SelfTestStore -Root $diagnosticsRoot
        $options = @{
            GameRoot = ''
            LogPath = $logPath
            SavesPath = ''
            DiagnosticsRoot = $diagnosticsRoot
            TailSessions = 1
            Offline = $true
            IncludeHostErrors = $false
            MinAverageFps = 58.0
            FrameP95WarnMs = 22.0
            FrameP99WarnMs = 35.0
            RenderP95WarnMs = 16.0
            JniP95WarnMs = 50.0
            PersistenceP95WarnMs = 3000.0
            DaySlowWarnMs = 250.0
            StageSlowWarnMs = 50.0
        }
        $report = Invoke-Probe -Options $options
        $codes = @($report.issues | ForEach-Object { $_.code })
        if ($report.log.fatalCount -ne 0) {
            throw 'Self-test failed: fatal line from an older session leaked into the selected slice.'
        }
        if ($report.log.sxbIncidentCount -ne 1) {
            throw "Self-test failed: expected one SXB incident, got $($report.log.sxbIncidentCount)."
        }
        if ($null -eq $report.log.slowDays.maxMs -or [double]$report.log.slowDays.maxMs -ne 310.0) {
            throw 'Self-test failed: slow-day metric was not parsed.'
        }
        if (-not ($codes -contains 'SXB-PROBE-DAY-SLOW') -or -not ($codes -contains 'SXB-PROBE-FPS')) {
            throw 'Self-test failed: slow-day or FPS warning was not raised.'
        }
        if (-not $report.incidentStore.indexValid) {
            throw 'Self-test failed: valid incident index was rejected.'
        }
        if (-not $report.incidentStore.flight.valid) {
            throw 'Self-test failed: valid flight snapshot was rejected.'
        }
        if (-not (@($report.incidentStore.packageCodes) -contains 'SXB-UI-CHAIN-MISMATCH')) {
            throw 'Self-test failed: incident package code was not extracted.'
        }

        $corruptRoot = Join-Path $tempRoot 'corrupt-diagnostics'
        [void][System.IO.Directory]::CreateDirectory($corruptRoot)
        Write-SelfTestStore -Root $corruptRoot -CorruptIndex $true
        $corruptOptions = $options.Clone()
        $corruptOptions.DiagnosticsRoot = $corruptRoot
        $corruptReport = Invoke-Probe -Options $corruptOptions
        $corruptCodes = @($corruptReport.issues | ForEach-Object { $_.code })
        if ($corruptReport.incidentStore.indexValid -or -not ($corruptCodes -contains 'SXB-PROBE-INDEX-CHECKSUM')) {
            throw 'Self-test failed: corrupted incident index was not rejected.'
        }
        Write-Output 'RUNTIME_PROBE_SELF_TEST=PASS'
    } finally {
        $resolvedTemp = [System.IO.Path]::GetFullPath([System.IO.Path]::GetTempPath())
        $resolvedRoot = [System.IO.Path]::GetFullPath($tempRoot)
        if ($resolvedRoot.StartsWith($resolvedTemp, [System.StringComparison]::OrdinalIgnoreCase) -and
            (Split-Path -Leaf $resolvedRoot) -like 'sector-bourse-probe-*') {
            Remove-Item -LiteralPath $resolvedRoot -Recurse -Force -ErrorAction SilentlyContinue
        }
    }
}

if ($SelfTest) {
    Invoke-SelfTest
    exit 0
}

$resolvedGameRoot = Get-FullOrEmpty $GameRoot
$resolvedLogPath = Get-FullOrEmpty $LogPath
$resolvedSavesPath = Get-FullOrEmpty $SavesPath
$resolvedDiagnosticsRoot = Get-FullOrEmpty $DiagnosticsRoot
if ([string]::IsNullOrWhiteSpace($resolvedGameRoot) -and
    [string]::IsNullOrWhiteSpace($resolvedLogPath) -and
    [string]::IsNullOrWhiteSpace($resolvedDiagnosticsRoot)) {
    # 安装包内的脚本位于 <Starsector>/mods/sector_bourse/tools；从该位置直接反推游戏根目录，
    # 让没有源码仓库的测试者双击/执行脚本即可，不必手填 -GameRoot。仓库构建目录下的同名
    # 脚本不具备 mods/<id>/tools 结构，不会误猜路径，仍要求显式传入目标目录。
    $modRoot = Split-Path -Parent $PSScriptRoot
    $modsRoot = Split-Path -Parent $modRoot
    $packagedGameRoot = Split-Path -Parent $modsRoot
    if ((Split-Path -Leaf $modsRoot) -ieq 'mods' -and
        (Test-Path -LiteralPath (Join-Path $packagedGameRoot 'starsector-core') -PathType Container)) {
        $resolvedGameRoot = Get-FullOrEmpty $packagedGameRoot
    }
}
if ([string]::IsNullOrWhiteSpace($resolvedGameRoot) -and
    [string]::IsNullOrWhiteSpace($resolvedLogPath) -and
    [string]::IsNullOrWhiteSpace($resolvedDiagnosticsRoot)) {
    Write-Error 'Specify -GameRoot, or both -LogPath and -DiagnosticsRoot, or use -SelfTest.'
    exit 2
}

$options = @{
    GameRoot = $resolvedGameRoot
    LogPath = $resolvedLogPath
    SavesPath = $resolvedSavesPath
    DiagnosticsRoot = $resolvedDiagnosticsRoot
    TailSessions = $TailSessions
    Offline = [bool]$Offline
    IncludeHostErrors = [bool]$IncludeHostErrors
    MinAverageFps = $MinAverageFps
    FrameP95WarnMs = $FrameP95WarnMs
    FrameP99WarnMs = $FrameP99WarnMs
    RenderP95WarnMs = $RenderP95WarnMs
    JniP95WarnMs = $JniP95WarnMs
    PersistenceP95WarnMs = $PersistenceP95WarnMs
    DaySlowWarnMs = $DaySlowWarnMs
    StageSlowWarnMs = $StageSlowWarnMs
}
$report = Invoke-Probe -Options $options
if ($Json) {
    $report | ConvertTo-Json -Depth 10
    $counts = Get-ProbeCounts $report
    $failed = if ($Strict) { ($counts.errors + $counts.warnings) -gt 0 } else { $counts.errors -gt 0 }
    if ($failed) { exit 1 }
    exit 0
}
$failed = Write-ProbeHuman -Report $report -FailWarnings ([bool]$Strict)
if ($failed) { exit 1 }
exit 0
