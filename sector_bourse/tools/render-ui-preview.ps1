$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $PSScriptRoot
$classes = Join-Path $root 'build\classes\java\main'
$frameworkClasses = Join-Path $root 'build\classes\java\uiFramework'
$previewClasses = Join-Path $root 'build\ui-preview-classes'
$compiledPreviewClasses = Join-Path $root 'build\classes\java\uiPreview'
$adapterResources = Join-Path $root 'src\starsectorAdapter\resources'
$outDir = Join-Path $root 'docs\verification'
$masterDir = Join-Path $outDir '1920x1080'
$derivedDir = Join-Path $outDir 'derived'

function Get-PreviewOutputPath([string]$fileName) {
    if ($fileName -match '(^|-)1920x1080\.png$') {
        if ($fileName -eq 'ui-preview-gutter-detail-1920x1080.png') {
            return Join-Path $derivedDir 'ui-preview-gutter-detail-crop.png'
        }
        return Join-Path $masterDir $fileName
    }
    return Join-Path $derivedDir $fileName
}

if (-not (Test-Path -LiteralPath $classes)) {
    throw "Main classes are missing. Run compileJava first: $classes"
}
if (-not (Test-Path -LiteralPath $frameworkClasses)) {
    throw "UI framework classes are missing. Run compileUiFrameworkJava first: $frameworkClasses"
}
if (-not (Test-Path -LiteralPath $compiledPreviewClasses)) {
    throw "Compiled preview classes are missing. Run compileUiPreviewJava first: $compiledPreviewClasses"
}

New-Item -ItemType Directory -Force -Path $previewClasses | Out-Null
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
New-Item -ItemType Directory -Force -Path $masterDir | Out-Null
New-Item -ItemType Directory -Force -Path $derivedDir | Out-Null

$classpath = "$compiledPreviewClasses;$previewClasses;$frameworkClasses;$classes;$adapterResources"
$previews = @(
    @(1280, 760, 'ui-preview-stress-min-1178x700.png'),
    @(1280, 960, 'ui-preview-1280x960.png'),
    @(1280, 1024, 'ui-preview-1280x1024.png'),
    @(1280, 1440, 'ui-preview-1280x1440.png'),
    @(1440, 900, 'ui-preview-1440x900.png'),
    @(1680, 1050, 'ui-preview-1680x1050.png'),
    @(1366, 768, 'ui-preview-1366x768.png'),
    @(1920, 1080, 'ui-preview-1920x1080.png'),
    @(2560, 1440, 'ui-preview-2560x1440.png')
)

foreach ($preview in $previews) {
    $output = Get-PreviewOutputPath $preview[2]
    & java -cp $classpath org.sectorbourse.preview.TradingWorkstationPreview `
        $preview[0] $preview[1] $output TRADING
    if ($LASTEXITCODE -ne 0) {
        throw "UI preview rendering failed: $output"
    }
}

$chartHoverOutput = Get-PreviewOutputPath 'ui-preview-chart-hover-1920x1080.png'
& java "-Dsxb.preview.chartHover=true" -cp $classpath `
    org.sectorbourse.preview.TradingWorkstationPreview 1920 1080 $chartHoverOutput TRADING
if ($LASTEXITCODE -ne 0) {
    throw "Chart hover preview rendering failed: $chartHoverOutput"
}

$secondaryPreviews = @(
    @(1366, 768, 'input', 'ui-preview-input-1366x768.png'),
    @(1920, 1080, 'input', 'ui-preview-input-1920x1080.png'),
    @(1366, 768, 'exit-plan', 'ui-preview-exit-plan-1366x768.png'),
    @(1920, 1080, 'exit-plan', 'ui-preview-exit-plan-1920x1080.png'),
    @(1366, 768, 'company-migration', 'ui-preview-company-migration-1366x768.png'),
    @(1920, 1080, 'company-migration', 'ui-preview-company-migration-1920x1080.png'),
    @(
        1366,
        768,
        'company-migration-blocked',
        'ui-preview-company-migration-blocked-1366x768.png'
    ),
    @(
        1920,
        1080,
        'company-migration-blocked',
        'ui-preview-company-migration-blocked-1920x1080.png'
    ),
    @(
        1366,
        768,
        'company-migration-failed',
        'ui-preview-company-migration-failed-1366x768.png'
    ),
    @(
        1920,
        1080,
        'company-migration-failed',
        'ui-preview-company-migration-failed-1920x1080.png'
    ),
    @(1366, 768, 'markets', 'ui-preview-markets-1366x768.png'),
    @(1920, 1080, 'markets', 'ui-preview-markets-1920x1080.png'),
    @(1366, 768, 'orders', 'ui-preview-orders-1366x768.png'),
    @(1920, 1080, 'orders', 'ui-preview-orders-1920x1080.png'),
    @(1366, 768, 'account', 'ui-preview-account-1366x768.png'),
    @(1920, 1080, 'account', 'ui-preview-account-1920x1080.png'),
    @(1366, 768, 'company', 'ui-preview-company-1366x768.png'),
    @(1920, 1080, 'company', 'ui-preview-company-1920x1080.png'),
    @(2560, 1440, 'company', 'ui-preview-company-2560x1440.png'),
    @(1366, 768, 'company-candidate', 'ui-preview-company-candidate-1366x768.png'),
    @(1920, 1080, 'company-candidate', 'ui-preview-company-candidate-1920x1080.png'),
    @(1366, 768, 'diagnostics', 'ui-preview-diagnostics-1366x768.png'),
    @(1920, 1080, 'diagnostics', 'ui-preview-diagnostics-1920x1080.png')
)

foreach ($preview in $secondaryPreviews) {
    $output = Get-PreviewOutputPath $preview[3]
    & java -cp $classpath org.sectorbourse.preview.TradingWorkstationPreview `
        $preview[0] $preview[1] $output $preview[2]
    if ($LASTEXITCODE -ne 0) {
        throw "secondary workspace preview rendering failed: $output"
    }
}

$companySectionPreviews = @(
    @(1366, 768, 'overview', 'ui-schematic-company-tabs-overview-1366x768.png'),
    @(1366, 768, 'operations_assets', 'ui-schematic-company-tabs-operations-1366x768.png'),
    @(1366, 768, 'financials', 'ui-schematic-company-tabs-financials-1366x768.png'),
    @(1366, 768, 'ownership', 'ui-schematic-company-tabs-ownership-1366x768.png'),
    @(1366, 768, 'news', 'ui-schematic-company-tabs-news-1366x768.png'),
    @(1920, 1080, 'overview', 'ui-schematic-company-tabs-overview-1920x1080.png'),
    @(1920, 1080, 'news', 'ui-schematic-company-tabs-news-1920x1080.png')
)

foreach ($preview in $companySectionPreviews) {
    $output = Get-PreviewOutputPath $preview[3]
    & java "-Dsxb.preview.companySection=$($preview[2])" -cp $classpath `
        org.sectorbourse.preview.TradingWorkstationPreview `
        $preview[0] $preview[1] $output company
    if ($LASTEXITCODE -ne 0) {
        throw "company section schematic rendering failed: $output"
    }
}

$orderHistoryPreviews = @(
    @(1366, 768, 'ui-preview-orders-history-1366x768.png'),
    @(1920, 1080, 'ui-preview-orders-history-1920x1080.png')
)

foreach ($preview in $orderHistoryPreviews) {
    $output = Get-PreviewOutputPath $preview[2]
    & java -cp $classpath org.sectorbourse.preview.TradingWorkstationPreview `
        $preview[0] $preview[1] $output orders history
    if ($LASTEXITCODE -ne 0) {
        throw "order history preview rendering failed: $output"
    }
}

$groupedPreviews = @(
    @(1366, 768, 'ui-preview-markets-grouped-1366x768.png'),
    @(1920, 1080, 'ui-preview-markets-grouped-1920x1080.png')
)

foreach ($preview in $groupedPreviews) {
    $output = Get-PreviewOutputPath $preview[2]
    & java -cp $classpath org.sectorbourse.preview.TradingWorkstationPreview `
        $preview[0] $preview[1] $output markets grouped
    if ($LASTEXITCODE -ne 0) {
        throw "grouped market preview rendering failed: $output"
    }
}

$marketHeatmapPreviews = @(
    @(1366, 768, 'ui-preview-markets-heatmap-1366x768.png'),
    @(1920, 1080, 'ui-preview-markets-heatmap-1920x1080.png')
)

foreach ($preview in $marketHeatmapPreviews) {
    $output = Get-PreviewOutputPath $preview[2]
    & java "-Dsxb.preview.marketView=heatmap" -cp $classpath `
        org.sectorbourse.preview.TradingWorkstationPreview `
        $preview[0] $preview[1] $output markets
    if ($LASTEXITCODE -ne 0) {
        throw "market heatmap preview rendering failed: $output"
    }
}

$drawerPreview = Get-PreviewOutputPath 'ui-preview-trading-inspector-closed-1366x768.png'
& java -cp $classpath org.sectorbourse.preview.TradingWorkstationPreview `
    1366 768 $drawerPreview trading drawer-closed
if ($LASTEXITCODE -ne 0) {
    throw "compact drawer preview rendering failed: $drawerPreview"
}

$staleInspectorPreviews = @(
    @(1366, 768, 'ui-preview-stale-inspector-1366x768.png'),
    @(1920, 1080, 'ui-preview-stale-inspector-1920x1080.png')
)

foreach ($preview in $staleInspectorPreviews) {
    $output = Get-PreviewOutputPath $preview[2]
    & java -cp $classpath org.sectorbourse.preview.TradingWorkstationPreview `
        $preview[0] $preview[1] $output trading stale-inspector
    if ($LASTEXITCODE -ne 0) {
        throw "stale inspector preview rendering failed: $output"
    }
}

Add-Type -AssemblyName System.Drawing

$entryDir = Join-Path $root 'build\ui-preview-entry'
New-Item -ItemType Directory -Force -Path $entryDir | Out-Null
$entryTimesMillis = @(0, 130, 260, 520)
$entryFrames = @()
foreach ($millis in $entryTimesMillis) {
    $frame = Join-Path $entryDir ("entry-crossfade-{0}.png" -f $millis)
    & java "-Dsxb.preview.entryMillis=$millis" -cp $classpath `
        org.sectorbourse.preview.TradingWorkstationPreview 1920 1080 $frame trading
    if ($LASTEXITCODE -ne 0) {
        throw "Entry crossfade preview frame failed: $frame"
    }
    $entryFrames += $frame
}

$entrySheetPath = Get-PreviewOutputPath 'ui-preview-entry-crossfade-1920x1080.png'
$entrySheet = New-Object System.Drawing.Bitmap 1920, 1080
$entrySheetGraphics = [System.Drawing.Graphics]::FromImage($entrySheet)
try {
    $entrySheetGraphics.Clear([System.Drawing.Color]::Black)
    $entrySheetGraphics.InterpolationMode =
        [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    for ($index = 0; $index -lt $entryFrames.Count; $index++) {
        $frameImage = [System.Drawing.Image]::FromFile($entryFrames[$index])
        try {
            $x = ($index % 2) * 960
            $y = [Math]::Floor($index / 2) * 540
            $entrySheetGraphics.DrawImage($frameImage, $x, $y, 960, 540)
        } finally {
            $frameImage.Dispose()
        }
    }
    $entrySheet.Save($entrySheetPath, [System.Drawing.Imaging.ImageFormat]::Png)
} finally {
    $entrySheetGraphics.Dispose()
    $entrySheet.Dispose()
}

$fullPreview = Get-PreviewOutputPath 'ui-preview-1920x1080.png'
$detailPreview = Get-PreviewOutputPath 'ui-preview-gutter-detail-1920x1080.png'
$sourceImage = [System.Drawing.Bitmap]::FromFile($fullPreview)
try {
    $cropBounds = New-Object System.Drawing.Rectangle 350, 80, 100, 840
    $detailImage = $sourceImage.Clone($cropBounds, $sourceImage.PixelFormat)
    try {
        $detailImage.Save($detailPreview, [System.Drawing.Imaging.ImageFormat]::Png)
    } finally {
        $detailImage.Dispose()
    }
} finally {
    $sourceImage.Dispose()
}

$manifestPath = Join-Path $outDir 'MANIFEST.sha256'
$utcGeneratedAt = [DateTimeOffset]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ')
$manifestLines = @(
    "# generated_at_utc=$utcGeneratedAt",
    '# renderer=tools/render-ui-preview.ps1',
    '# verify=Get-FileHash -Algorithm SHA256'
)
$previewFiles =
    Get-ChildItem -LiteralPath $outDir -Recurse -File -Filter '*.png' |
        Where-Object { $_.FullName -ne $manifestPath } |
        Sort-Object FullName
foreach ($file in $previewFiles) {
    $relativePath = [System.IO.Path]::GetRelativePath($outDir, $file.FullName).Replace('\', '/')
    $hash = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    $manifestLines += "$hash  $relativePath"
}
[System.IO.File]::WriteAllLines(
    $manifestPath,
    $manifestLines,
    (New-Object System.Text.UTF8Encoding($false))
)
$masterCount =
    @(Get-ChildItem -LiteralPath $masterDir -File -Filter '*.png').Count
$derivedCount =
    @(Get-ChildItem -LiteralPath $derivedDir -File -Filter '*.png').Count
Write-Output "preview-manifest=$manifestPath masters=$masterCount derived=$derivedCount"
