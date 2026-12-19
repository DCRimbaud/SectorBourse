param(
    [string]$Output = 'build/training-replay/market-training.csv',
    [int]$Stocks = 20,
    [int]$Days = 366,
    [string[]]$Seeds = @('1', '2', '3'),
    [ValidateSet('mixed', 'bull', 'bear', 'sideways', 'pulse')]
    [string]$Scenario = 'mixed'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$mainClasses = Join-Path $root 'build/classes/java/main'
$toolClasses = Join-Path $root 'build/training-replay-classes'
$sourceRoot = Join-Path $root 'tools/training_replay'
$seedArgument = ($Seeds -join ',')

if (-not (Test-Path -LiteralPath $mainClasses)) {
    throw 'Main classes are missing. Run compileJava first.'
}

New-Item -ItemType Directory -Force -Path $toolClasses | Out-Null
$sources = @(Get-ChildItem -LiteralPath $sourceRoot -Recurse -Filter '*.java' |
    ForEach-Object { $_.FullName })
if ($sources.Count -eq 0) {
    throw 'No training replay probe sources found.'
}

& javac -encoding UTF-8 -cp $mainClasses -d $toolClasses $sources
if ($LASTEXITCODE -ne 0) {
    throw 'Training replay probe compilation failed.'
}

& java -cp "$toolClasses;$mainClasses" `
    org.sectorbourse.training.TrainingReplayExportProbe `
    --output $Output --stocks $Stocks --days $Days --seeds $seedArgument `
    --scenario $Scenario
if ($LASTEXITCODE -ne 0) {
    throw 'Training replay export failed.'
}
