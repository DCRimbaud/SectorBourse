param(
    [ValidateSet('all', 'zh-CN', 'en-US')]
    [string]$Locale = 'all',
    [ValidateSet('all', 'light', 'dark')]
    [string]$Theme = 'all',
    [string[]]$JobName = @(),
    [switch]$SkipCompile
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
# 预览产物只允许落在仓库内唯一的滚动目录；目录名不绑定版本号，避免代码已经继续演进、
# 预览路径却仍被误读成某个旧版本的专属素材。禁止用参数或临时目录分散输出。
$OutDir = Join-Path $root 'docs\assets\previews\current'
$classpath = @(
    (Join-Path $root 'build\classes\java\uiPreview'),
    (Join-Path $root 'build\ui-preview-classes'),
    (Join-Path $root 'build\classes\java\uiFramework'),
    (Join-Path $root 'build\classes\java\main'),
    (Join-Path $root 'src\starsectorAdapter\resources')
) -join ';'

# 默认先编译预览源集，防止只改源码却重复渲染上一批 class 造成“预览没更新”的假证据。
if (-not $SkipCompile) {
    & (Join-Path $root 'gradlew.bat') compileUiPreviewJava --no-daemon
    if ($LASTEXITCODE -ne 0) {
        throw "compileUiPreviewJava failed."
    }
}

$catalogMain = 'org.sectorbourse.preview.PreviewScenarioCatalogV1'
& java -cp $classpath $catalogMain --self-test
if ($LASTEXITCODE -ne 0) {
    throw 'Preview scenario catalog self-test failed.'
}
$catalogLines = @(& java -cp $classpath $catalogMain --print-tsv)
if ($LASTEXITCODE -ne 0) {
    throw 'Preview scenario catalog export failed.'
}
$jobs = @()
foreach ($line in $catalogLines) {
    if ([string]::IsNullOrWhiteSpace($line)) {
        continue
    }
    $columns = $line -split "`t", 4
    if ($columns.Count -ne 4) {
        throw "Invalid preview scenario catalog line: $line"
    }
    $propertyList =
        if ($columns[3] -eq '-') { @() } else { @($columns[3] -split ';') }
    $job = @{ name = $columns[0]; workspace = $columns[1]; props = $propertyList }
    if ($columns[2] -ne '-') {
        $job.extra = @($columns[2] -split ';')
    }
    $jobs += $job
}
if ($jobs.Count -eq 0) {
    throw 'Preview scenario catalog returned no jobs.'
}

$locales = if ($Locale -eq 'all') { @('zh-CN', 'en-US') } else { @($Locale) }
$themes = if ($Theme -eq 'all') { @('light', 'dark') } else { @($Theme) }
$selectedJobs =
    if ($JobName.Count -gt 0) {
        $jobs | Where-Object { $JobName -contains $_.name }
    } else {
        $jobs
    }
if ($selectedJobs.Count -eq 0) {
    throw "No preview jobs selected."
}
$allDiagnostics = [System.Collections.Generic.List[string]]::new()

foreach ($theme in $themes) {
    foreach ($locale in $locales) {
        $localeDirName = if ($locale -eq 'zh-CN') { 'zh-Hans' } else { 'en-US' }
        $themeDir = Join-Path $OutDir $theme
        $localeDir = Join-Path $themeDir $localeDirName
        New-Item -ItemType Directory -Force -Path $localeDir | Out-Null
        $localeLog = [System.Collections.Generic.List[string]]::new()
        $logStem = "$theme-$locale"
        foreach ($job in $selectedJobs) {
            $output = Join-Path $localeDir ("{0}.png" -f $job.name)
            $arguments = @(
                '-Dsxb.preview.redesign=true',
                '-Dsxb.preview.animationTimeNanos=2100000000',
                "-Dsxb.preview.locale=$locale",
                "-Dsxb.preview.themeMode=$theme",
                '-Dfile.encoding=UTF-8',
                '-Dstdout.encoding=UTF-8',
                '-Dstderr.encoding=UTF-8'
            )
            foreach ($property in $job.props) {
                $arguments += "-D$property"
            }

            # 使用参数集合启动 JVM，避免路径或预览属性中的空格被拼接破坏，并同时收集截断证据。
            $startInfo = [System.Diagnostics.ProcessStartInfo]::new()
            $startInfo.FileName = 'java'
            $startInfo.UseShellExecute = $false
            $startInfo.RedirectStandardOutput = $true
            $startInfo.RedirectStandardError = $true
            $startInfo.StandardOutputEncoding = [System.Text.UTF8Encoding]::new($false)
            $startInfo.StandardErrorEncoding = [System.Text.UTF8Encoding]::new($false)
            foreach ($argument in $arguments) {
                [void]$startInfo.ArgumentList.Add($argument)
            }
            [void]$startInfo.ArgumentList.Add('-cp')
            [void]$startInfo.ArgumentList.Add($classpath)
            [void]$startInfo.ArgumentList.Add('org.sectorbourse.preview.TradingWorkstationPreview')
            [void]$startInfo.ArgumentList.Add('1920')
            [void]$startInfo.ArgumentList.Add('1080')
            [void]$startInfo.ArgumentList.Add($output)
            [void]$startInfo.ArgumentList.Add($job.workspace)
            if ($job.ContainsKey('extra')) {
                foreach ($extraArgument in $job.extra) {
                    [void]$startInfo.ArgumentList.Add($extraArgument)
                }
            }

            $process = [System.Diagnostics.Process]::Start($startInfo)
            $stdoutTask = $process.StandardOutput.ReadToEndAsync()
            $stderrTask = $process.StandardError.ReadToEndAsync()
            $process.WaitForExit()
            $stdout = $stdoutTask.GetAwaiter().GetResult()
            $stderr = $stderrTask.GetAwaiter().GetResult()
            $combined = ($stdout + "`n" + $stderr).Trim()
            if ($process.ExitCode -ne 0) {
                if (-not [string]::IsNullOrWhiteSpace($combined)) {
                    [void]$localeLog.Add($combined)
                }
                $localeLog | Set-Content -Path (Join-Path $OutDir ("render-{0}.log" -f $logStem)) -Encoding utf8
                throw "Redesign preview rendering failed: $output"
            }
            if (-not [string]::IsNullOrWhiteSpace($combined)) {
                [void]$localeLog.Add("[$($job.name)]")
                foreach ($line in ($combined -split "`r?`n")) {
                    if ([string]::IsNullOrWhiteSpace($line)) {
                        continue
                    }
                    [void]$localeLog.Add($line)
                    if ($line -match '^(MISSING_PREVIEW_COPY|TRUNCATED_PREVIEW_TEXT)=') {
                        [void]$allDiagnostics.Add("$theme/$locale/$($job.name): $line")
                    }
                }
            }
        }
        $localeLogPath = Join-Path $OutDir ("render-{0}.log" -f $logStem)
        if ($localeLog.Count -eq 0) {
            Set-Content -Path $localeLogPath -Value 'DIAGNOSTIC_COUNT=0' -Encoding utf8
        } else {
            $localeLog.Add("DIAGNOSTIC_COUNT=$(@($allDiagnostics | Where-Object { $_ -like "$theme/$locale/*" }).Count)")
            $localeLog | Set-Content -Path $localeLogPath -Encoding utf8
        }
    }
}

$summaryPath = Join-Path $OutDir 'preview-diagnostics.log'
$summary = @("DIAGNOSTIC_COUNT=$($allDiagnostics.Count)")
$summary += $allDiagnostics
$summary | Set-Content -Path $summaryPath -Encoding utf8
if ($allDiagnostics.Count -gt 0) {
    $allDiagnostics | Select-Object -First 40 | ForEach-Object { Write-Host $_ }
    throw "Preview diagnostics found: $($allDiagnostics.Count). See $summaryPath"
}
$selectedNames = ($selectedJobs | ForEach-Object { $_.name }) -join ','
& java -cp $classpath $catalogMain --verify-artifacts $OutDir --jobs $selectedNames
if ($LASTEXITCODE -ne 0) {
    throw 'Preview artifact verification failed.'
}
Write-Host "Rendered $($themes.Count * $locales.Count * $selectedJobs.Count) redesign previews with 0 diagnostics."
