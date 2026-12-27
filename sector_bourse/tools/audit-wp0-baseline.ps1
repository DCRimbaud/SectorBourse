[CmdletBinding()]
param(
    [string]$StarsectorDir = '',
    [string]$OutputPath = '',
    [switch]$VerifyOnly,
    [switch]$AllowUnclassified
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($StarsectorDir)) {
    $StarsectorDir = [Environment]::GetEnvironmentVariable('STARSECTOR_DIR')
}
if ([string]::IsNullOrWhiteSpace($StarsectorDir)) {
    throw 'Pass -StarsectorDir or set STARSECTOR_DIR to the Starsector installation directory.'
}

$repoRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($OutputPath)) {
    $OutputPath = Join-Path $repoRoot 'docs\verification\wp0-baseline.json'
}

function Invoke-RequiredTool {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [Parameter(Mandatory = $true)][string[]]$Arguments,
        [Parameter(Mandatory = $true)][string]$Description
    )

    $raw = & $FilePath @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "$Description failed with exit code $LASTEXITCODE."
    }
    return @(
        $raw |
            ForEach-Object { [string]$_ } |
            Where-Object { -not [string]::IsNullOrWhiteSpace($_) }
    )
}

function Get-StableSha256Hex {
    param([Parameter(Mandatory = $true)][string]$Text)

    $algorithm = [System.Security.Cryptography.SHA256]::Create()
    try {
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($Text)
        $hash = $algorithm.ComputeHash($bytes)
        return ([System.BitConverter]::ToString($hash) -replace '-', '').ToLowerInvariant()
    } finally {
        $algorithm.Dispose()
    }
}

function Get-JavapLines {
    param(
        [Parameter(Mandatory = $true)][string]$ClassName,
        [Parameter(Mandatory = $true)][bool]$IncludeCode,
        [Parameter(Mandatory = $true)][string]$ClassPath,
        [Parameter(Mandatory = $true)][string]$ClassPathFingerprint,
        [Parameter(Mandatory = $true)][string]$Root
    )

    $mode = if ($IncludeCode) { 'code' } else { 'signatures' }
    $safeName = $ClassName -replace '[^A-Za-z0-9_.-]', '_'
    $cacheDir = Join-Path $Root "build\wp0-cache\$ClassPathFingerprint"
    $cacheFile = Join-Path $cacheDir "$safeName.$mode.javap.txt"
    if (Test-Path -LiteralPath $cacheFile -PathType Leaf) {
        return @([System.IO.File]::ReadAllLines($cacheFile, [System.Text.Encoding]::UTF8))
    }

    $javapArgs = @('-classpath', $ClassPath, '-p', '-s', '-constants')
    if ($IncludeCode) {
        $javapArgs = @('-classpath', $ClassPath, '-p', '-c', '-s', '-constants')
    }
    $javapArgs += $ClassName
    $lines = @(Invoke-RequiredTool -FilePath 'javap' -Arguments $javapArgs -Description "javap $ClassName")
    if (-not (Test-Path -LiteralPath $cacheDir)) {
        New-Item -ItemType Directory -Path $cacheDir -Force | Out-Null
    }
    [System.IO.File]::WriteAllLines($cacheFile, $lines, [System.Text.UTF8Encoding]::new($false))
    return $lines
}

function Get-TrackedJar {
    param(
        [Parameter(Mandatory = $true)][string]$Id,
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$CacheRoot
    )

    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw "Required JAR is missing for ${Id}: $Path"
    }

    $file = Get-Item -LiteralPath $Path
    $hash = Get-FileHash -LiteralPath $Path -Algorithm SHA256
    $entriesDir = Join-Path $CacheRoot 'jar-entries'
    $entriesFile = Join-Path $entriesDir "$($hash.Hash.ToLowerInvariant()).txt"
    if (Test-Path -LiteralPath $entriesFile -PathType Leaf) {
        $entries = @([System.IO.File]::ReadAllLines($entriesFile, [System.Text.Encoding]::UTF8))
    } else {
        $entries = @(Invoke-RequiredTool -FilePath 'jar' -Arguments @('tf', $Path) -Description "jar tf $Path")
        if (-not (Test-Path -LiteralPath $entriesDir)) {
            New-Item -ItemType Directory -Path $entriesDir -Force | Out-Null
        }
        [System.IO.File]::WriteAllLines($entriesFile, $entries, [System.Text.UTF8Encoding]::new($false))
    }
    return [ordered]@{
        id = $Id
        path = $file.FullName
        bytes = $file.Length
        sha256 = $hash.Hash
        entryCount = $entries.Count
        entries = $entries
    }
}

function Find-LunaLibJar {
    param([Parameter(Mandatory = $true)][string]$Root)

    $modsRoot = Join-Path $Root 'mods'
    $matches = @(
        Get-ChildItem -LiteralPath $modsRoot -Directory -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -ieq 'Lunalib' } |
            ForEach-Object { Join-Path $_.FullName 'jars\LunaLib.jar' } |
            Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } |
            ForEach-Object { Get-Item -LiteralPath $_ }
    )
    if ($matches.Count -eq 0) {
        $matches = @(
            Get-ChildItem -LiteralPath $modsRoot -Recurse -File -Filter 'LunaLib.jar' -ErrorAction SilentlyContinue |
                Where-Object { $_.Directory.Name -ieq 'jars' }
        )
    }
    if ($matches.Count -ne 1) {
        $paths = ($matches | ForEach-Object { $_.FullName }) -join '; '
        throw "Expected exactly one LunaLib.jar under mods; found $($matches.Count): $paths"
    }
    return $matches[0].FullName
}

function Get-ClassJarId {
    param(
        [Parameter(Mandatory = $true)][string]$ClassName,
        [Parameter(Mandatory = $true)][object[]]$Jars
    )

    $entry = ($ClassName -replace '\.', '/') + '.class'
    foreach ($jar in $Jars) {
        if (@($jar.entries).Contains($entry)) {
            return $jar.id
        }
    }
    return 'missing'
}

function Get-SignatureRecords {
    param(
        [Parameter(Mandatory = $true)][string[]]$Lines,
        [Parameter(Mandatory = $true)][string]$Pattern
    )

    $records = New-Object System.Collections.Generic.List[object]
    for ($i = 0; $i -lt $Lines.Count; $i++) {
        $line = $Lines[$i]
        if ($line -notmatch '^  \S' -or $line -match '\bCode:$') {
            continue
        }
        if ($line -notmatch $Pattern) {
            continue
        }
        $descriptor = ''
        if (($i + 1) -lt $Lines.Count -and $Lines[$i + 1] -match '^\s+descriptor:\s+(.+)$') {
            $descriptor = $Matches[1].Trim()
        }
        $records.Add([ordered]@{
            declaration = $line.Trim()
            descriptor = $descriptor
        })
    }
    return @($records | Sort-Object { $_.declaration }, { $_.descriptor })
}

function Get-MethodBlock {
    param(
        [Parameter(Mandatory = $true)][string[]]$Lines,
        [Parameter(Mandatory = $true)][string]$HeaderContains
    )

    $start = -1
    for ($i = 0; $i -lt $Lines.Count; $i++) {
        if ($Lines[$i].StartsWith('  ') -and $Lines[$i].Contains($HeaderContains)) {
            $start = $i
            break
        }
    }
    if ($start -lt 0) {
        throw "Method not found: $HeaderContains"
    }

    $end = $Lines.Count
    for ($i = $start + 1; $i -lt $Lines.Count; $i++) {
        if ($Lines[$i] -match '^  (public|protected|private|static|final|synchronized|abstract|default).+\(.*\);$') {
            $end = $i
            break
        }
    }
    return @($Lines[$start..($end - 1)])
}

function Require-Match {
    param(
        [Parameter(Mandatory = $true)][string[]]$Lines,
        [Parameter(Mandatory = $true)][string]$Pattern,
        [Parameter(Mandatory = $true)][string]$Description
    )

    $matches = @($Lines | Where-Object { $_ -match $Pattern })
    if ($matches.Count -eq 0) {
        throw "Required bytecode evidence missing: $Description ($Pattern)"
    }
    return $matches
}

function New-BytecodeFact {
    param(
        [Parameter(Mandatory = $true)][string]$Id,
        [Parameter(Mandatory = $true)][string]$Statement,
        [Parameter(Mandatory = $true)][string[]]$Evidence
    )

    $clean = @(
        $Evidence |
            ForEach-Object { $_.Trim() } |
            Where-Object { -not [string]::IsNullOrWhiteSpace($_) } |
            Select-Object -Unique |
            Select-Object -First 10
    )
    return [ordered]@{
        id = $Id
        statement = $Statement
        evidence = $clean
    }
}

function Get-InstructionOffset {
    param([Parameter(Mandatory = $true)][string]$Line)

    if ($Line -match '^\s*(\d+):') {
        return [int]$Matches[1]
    }
    throw "Cannot parse bytecode offset from: $Line"
}

function Get-NormalizedRelativePath {
    param(
        [Parameter(Mandatory = $true)][string]$Root,
        [Parameter(Mandatory = $true)][string]$Path
    )

    return ([System.IO.Path]::GetRelativePath($Root, $Path) -replace '\\', '/')
}

function Get-MaxBoundaryRecords {
    param([Parameter(Mandatory = $true)][string]$Root)

    $sourceRoots = @(
        (Join-Path $Root 'src\main\java'),
        (Join-Path $Root 'src\starsectorAdapter\java'),
        (Join-Path $Root 'rust\crates'),
        (Join-Path $Root 'tools\training')
    )

    $files = New-Object System.Collections.Generic.List[System.IO.FileInfo]
    foreach ($sourceRoot in $sourceRoots) {
        if (-not (Test-Path -LiteralPath $sourceRoot)) {
            continue
        }
        $extensions = if ($sourceRoot.EndsWith('rust\crates')) { @('.rs') } elseif ($sourceRoot.EndsWith('tools\training')) { @('.py') } else { @('.java') }
        Get-ChildItem -LiteralPath $sourceRoot -Recurse -File | Where-Object {
            $extensions -contains $_.Extension -and
            ($sourceRoot -notlike '*rust\crates*' -or $_.FullName -match '[\\/]src[\\/]')
        } | ForEach-Object { $files.Add($_) }
    }

    $records = New-Object System.Collections.Generic.List[object]
    foreach ($file in $files) {
        $relative = Get-NormalizedRelativePath -Root $Root -Path $file.FullName
        $lineNumber = 0
        foreach ($line in [System.IO.File]::ReadLines($file.FullName)) {
            $lineNumber++
            $symbol = $null
            $value = $null
            if ($file.Extension -eq '.java') {
                if ($line -cmatch '^\s*(?:(?:public|private|protected)\s+)?(?:(?:static|final)\s+)*(?:long|int|float|double|short|byte)\s+((?:MAX|[A-Z][A-Z0-9_]*MAX)[A-Z0-9_]*)\s*=\s*(.+?);') {
                    $symbol = $Matches[1]
                    $value = $Matches[2].Trim()
                }
            } elseif ($file.Extension -eq '.rs') {
                if ($line -cmatch '^\s*(?:pub(?:\([^)]*\))?\s+)?const\s+((?:MAX|[A-Z][A-Z0-9_]*MAX)[A-Z0-9_]*)\s*:\s*([^=]+?)\s*=\s*(.+?);') {
                    $symbol = $Matches[1]
                    $value = $Matches[3].Trim()
                }
            } elseif ($file.Extension -eq '.py') {
                if ($line -cmatch '^\s*((?:MAX|[A-Z][A-Z0-9_]*MAX)[A-Z0-9_]*)\s*=\s*(.+?)(?:\s+#.*)?$') {
                    $symbol = $Matches[1]
                    $value = $Matches[2].Trim()
                }
            }
            if ($null -eq $symbol) {
                continue
            }

            $classification = ''
            $reason = ''
            $pathAndName = "$relative::$symbol"

            $isUiPath = $relative -match '(^|/)(ui|uireadmodel|ui/framework)/|adapters/starsector/ui/|preview/'

            if ($pathAndName -match 'PersistentTextCompressionV1\.java::MAX_(MATCH|CHAIN)$') {
                $classification = 'transport'
                $reason = 'Compression codec window constants bound one encoded block, not business collection size.'
            } elseif (
                $pathAndName -match 'src/main/java/org/sectorbourse/diagnostics/CompactFailureDiagnosticV1\.java::MAX_FAILURE_TYPE_NODES$'
            ) {
                $classification = 'transport'
                $reason = 'This bounds the flattened Throwable cause chain carried in one ABI140 failure diagnostic request; it never limits stored business state.'
            } elseif (
                $pathAndName -match 'rust/crates/sxb-incident/src/(codec|redaction)\.rs::MAX_(SECTIONS|ACTION_RING_CAPACITY)$' -or
                $pathAndName -match 'rust/crates/sxb-protocol/src/fragment\.rs::DEFAULT_MAX_CHUNKS$' -or
                $pathAndName -match 'rust/crates/sxb-protocol/src/generated/sxb_protocol_generated\.rs::(ENUM_MAX[A-Z0-9_]*|VT_MAX_SUPPORTED_SCHEMA_VERSION)$' -or
                $pathAndName -match 'rust/crates/sxb-protocol/src/lib\.rs::MAX_SUPPORTED_SCHEMA_VERSION$'
            ) {
                $classification = 'transport'
                $reason = 'This bounds one diagnostic wire package, one explicit fragment-transfer decode session, or the supported generated protocol schema range.'
            } elseif ($pathAndName -match 'rust/crates/sxb-application/src/company_catalog_lifecycle_migration\.rs::MAX_COMPANY_ID_LENGTH$') {
                $classification = 'domain-policy'
                $reason = 'This validates one company identifier field rather than capping a stored company collection.'
            } elseif (
                $pathAndName -match 'rust/crates/sxb-application/src/(participant_market_bootstrap\.rs::MAX_SIGNAL_EXPIRY_DAYS|participant_derived_tick_projection\.rs::MAX_SIGNAL_EXPIRY_DAYS|game_observation_source_projection\.rs::MAX_(CONDITION_ID_LENGTH|PRICE_ID_LENGTH|STRUCTURED_TEXT_UTF16|EVIDENCE_SOURCE_ID_LENGTH)|pending_public_events\.rs::MAX_(STABLE_ID_LENGTH|COMMODITY_ID_LENGTH)|public_market_signal_sources\.rs::RATE_UNIT_MAX)$' -or
                $pathAndName -match 'rust/crates/sxb-legacy-snapshot-import/src/legacy_participant_context\.rs::(UNIT_INTERVAL_MAX|QUANTITY_MAX)$' -or
                $pathAndName -match 'src/main/java/org/sectorbourse/ui/PriceChartCalculationNativeAdapterV1\.java::MAX_RATIO_BITS$' -or
                $pathAndName -match 'src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/LiveRuntimeOperationContextV1\.java::MAX_U32$'
            ) {
                $classification = 'domain-policy'
                $reason = 'This validates one gameplay duration, identifier, rate, quantity, floating-point ratio, or protocol counter field rather than a retained business collection.'
            } elseif ($pathAndName -match 'rust/crates/sxb-sim/src/domain\.rs::(DEFAULT_MAX_ACTIVE_ORDERS|MAX_SIM_PRICE_RAW)$') {
                $classification = 'domain-policy'
                $reason = 'This is an explicit offline simulation scenario parameter or input-price validity boundary, not a retained production-state cap.'
            } elseif (
                $relative -match '^rust/crates/sxb-application/src/(market_day_open_derivation|market_wave_dynamics|player_settings_policy|wallet_credit_limit_policy)\.rs$' -or
                $relative -match '^rust/crates/sxb-sim/src/(sim_market|margin_short_dividend)\.rs$' -or
                $pathAndName -match '^rust/crates/sxb-sim/src/domain\.rs::DEFAULT_MAX_ACTIVE_ORDERS$' -or
                $pathAndName -match '^rust/crates/sxb-(abi|application)/src/(live_runtime_termination|live_market_price_history)\.rs::MAX_(ACCOUNT|INSTRUMENT)_IDENTIFIER_LENGTH$' -or
                $pathAndName -match '^rust/crates/sxb-abi/src/live_runtime_termination\.rs::MAX_IDEMPOTENCY_KEY_LENGTH$' -or
                $pathAndName -match '^rust/crates/sxb-positions/src/lib\.rs::MAX_POSITION_VERSION$' -or
                $pathAndName -match '^rust/crates/sxb-legacy-snapshot-import/src/legacy_sealed_market_codec\.rs::MAX_MULTIPLIER_PPM$'
            ) {
                $classification = 'domain-policy'
                $reason = 'This is a configured runtime, market-model, simulation-scenario, version, or single-field validation boundary rather than a retained collection total.'
            } elseif ($symbol -in @('POSITION_CLOSE_MAX_PERCENT', 'MAX_OFFICIAL_CLOSE_TICKS_PER_DAY')) {
                $classification = 'domain-policy'
                $reason = 'This is a gameplay input percentage or configured per-day tick bound, not a stored collection cap.'
            } elseif ($symbol -in @('MAX_SECTOR_CODE_LENGTH', 'POLICY_VERSION_MAXIMUM_CODE_UNITS')) {
                $classification = 'domain-policy'
                $reason = 'This bounds a stable sector-code or policy-version input field rather than total business state.'
            } elseif (
                $pathAndName -match 'rust/crates/sxb-application/src/price_chart_viewports\.rs::(PRICE_CHART_PRICE_VIEWPORT_MAX_ZOOM|MAX_CENTER_OFFSET_RATIO)$'
            ) {
                $classification = 'viewport'
                $reason = 'This bounds one transient chart viewport zoom or center offset; it does not cap or truncate market history.'
            } elseif (
                $pathAndName -match 'src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/diagnostics/StarsectorCampaignDiagnosticsV1\.java::MAX_EMITTED_DETAILS$'
            ) {
                $classification = 'viewport'
                $reason = 'This bounds a clearable in-memory diagnostic deduplication window and never truncates authoritative business state.'
            } elseif ($symbol -match '^(MAX_VISIBLE_|MAX_INDUSTRY_NAMES_PER_MARKET_LIMIT$)' -or (
                    $isUiPath -and $symbol -match '(VISIBLE|ROWS|COLS|WIDTH|HEIGHT|SPACING|ZOOM|TOAST|GRID|COLUMN|FILTERS|TICKS|HISTORY_DAYS|EVENTS|SOURCES|CENTER_OFFSET|MAX_BODY|VOLUME_BAR|NAMES|TARGET_COMPANIES|CORNER_RADIUS|TOP_MAX|BOTTOM_MAX|GLASS_.*ALPHA|HISTORY_SIZE|INDEX_LEVELS|PRICE_HISTORY|VALUE_LENGTH|TOOLTIP_LENGTH|MAX_EVENTS)' -or
                    $symbol -match '^(MAX_TABS|MAX_CONTROLS|MAX_ROW_CELLS|MAX_RECENT_CLEAN_MARKS|MAX_RECENT_PRICE_SAMPLES|MAX_DISPLAY_HISTORY_SAMPLES|MAX_TARGET_COMPANIES|MAX_INDEX_LEVELS|MAX_PRICE_HISTORY|MAX_PRICE_HISTORY_READ_SAMPLES|MAX_PRICE_HISTORY_PAGE_SAMPLES|MAX_CORNER_RADIUS|TOP_MAX|BOTTOM_MAX)$')
            ) {
                $classification = 'viewport'
                $reason = 'This caps one transient viewport, read projection, or retained layout; complete data must remain scrollable or paged.'
            } elseif ($symbol -match '^(MAX_TOTAL_JAVA_CHARS|DEFAULT_MAX_TOTAL_JAVA_CHARS)$') {
                $classification = 'forbidden-business-capacity'
                $reason = 'This is the four-million-character total save rejection budget scheduled for deletion.'
            } elseif (
                $pathAndName -match 'src/main/java/org/sectorbourse/ui/PriceChartCalculationNativeAdapterV1\.java::MAX_JSON_DEPTH$'
            ) {
                $classification = 'transport'
                $reason = 'This bounds one strict JSON response parser nesting depth rather than business data retention.'
            } elseif ($symbol -match '^MAX_(DIVIDEND_(ACTIONS|CLAIMS|PAYMENT_RECEIPTS|PAYMENT_ITEMS|RECEIPTS)|ORDERS|RECORDS|NAV_SNAPSHOTS_PER_FUND|FUNDS|COMMODITY_(POSITIONS|INTENTS|RECEIPTS|MARKS|EXPIRIES)|QUOTE_(READ_SERIES|MARKETS_PER_OBSERVATION|COMMODITIES|HISTORY_DAYS)|CIRCUIT_BREAKER_EVIDENCE|INDEX_COMPONENTS|INTENTS|IPO_APPLICATION_BOOK_APPLICATIONS|PRODUCT_INDEX_DEFINITIONS|CURRENT_COMMODITY_CONTRACTS|MARK_CONTRACTS|FACILITIES|SIGNALS|SOURCES|ENTRIES|ACCOUNT_IDENTITIES|COMPONENTS)(_V1)?$') {
                $classification = 'forbidden-business-capacity'
                $reason = 'This bounds a persistent business, participant, market, or historical collection total and is migration debt unless later proven to be a transport chunk.'
            } elseif ($symbol -match '(CANONICAL_(BYTES|CHARS)|UTF8|UTF16|_BYTES$|_CHARS$|_CHARACTERS$|JSON_CHARACTERS|JSON_UTF8|PAYLOAD|RESPONSE|REQUEST|BUFFER|DECOMPRESSED|PART_BYTES|SNAPSHOT_BYTES|SOURCE_UTF|NESTING_DEPTH|NUMBER_TOKEN_LENGTH|ABSOLUTE_SCALE|MAX_DEPTH$|MAX_CAUSE_DEPTH$|MAX_PLAN_WRITE_COUNT$|MAX_REGISTRY_ENTRIES$|MAX_UI_COMMAND_CLOCK_ALIGNMENT_ROUNDS$|MAX_ATTEMPTS$|MAX_EMITTED$|MAX_QUOTE_HISTORY_DAYS_PER_READ$|DEFAULT_MAX_LENGTH$)') {
                $classification = 'transport'
                $reason = 'This bounds one encoded representation, frame, compression block, parser operation, callback retry, or transient handle registry unit.'
            } elseif (
                $symbol -match '(CODE_POINTS$|^MAX_COMPANY_ID_CHARACTERS$|^UNIT_INTERVAL_MAX_PPM$|^AUTO_BATCH_MAX_PARTICIPATION_BPS$|^IPO_MAX_FLOAT_PPM$|^GENERATION_MAX_VALUE$|^RATE_(BPS|PPM)_MAX$)' -or
                $symbol -match '^MAX_(QUANTITY_UNITS|PRICE_RAW|MAX_RAW|WHOLE_CREDITS|LEVERAGE_HALF_UNITS|HALF_UNITS|DAYS|HORIZON_DAYS|WINDOW_DAYS|TICKS_PER_DAY|TICKS_PER_FRAME|PERCENT_BPS|PERCENT|REFERENCE_STALENESS_DAYS|MARKET_CAP_ANCHOR_CREDITS|BASE_SPREAD_BPS|STRESS_SPREAD_BPS|TOTAL_SPREAD_BPS|BOOTSTRAP_SHARES|BOOTSTRAP_FALLBACK_PRICE|TEXT_LENGTH|EVENT_TAGS|LEVERAGE_INITIAL_MARGIN_PPM|VOLATILITY_SAMPLES|IDENTIFIER_LENGTH|DISPLAY_NAME_LENGTH|STOCKS|RAW|UNITS|MINOR_UNITS|PPM|SUPPORTED_ACTIVE_ORDERS|ACTIVE_ORDERS|ECONOMIC_DAYS|VALUE|ACTIVITY_MULTIPLIER_PPM|PULSE_PPM|SUPPORTED_INSTRUMENTS|ORDER_QUANTITY|LENGTH)$' -or
                $symbol -match '^(MAX_PRESSURE_BPS_RAW|MAX_SOURCE_WEIGHT_PPM|MARKET_PERIOD_MAX_REFERENCE_STALENESS_DAYS|DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS|QUANTITY_MAX_UNITS|ECONOMIC_DAYS_MAX|EXPIRES_AFTER_DAYS_MAX)$' -or
                $relative -match '(^|/)(contracts|sxb-types/src|sxb-risk/src|sxb-market/src|sxb-corporate/src|modules|tools/training)/|Starsector(Company|MarketRuntime|ProductIndex|CommodityContract|Order).*Settings\.java$|StarsectorMarketDayOpenSource\.java$' -or
                $symbol -match '^(MAX_SMOKE_DURATION|MAXIMUM_|DEFAULT_MAXIMUM_|ORIGINAL_MAX_WHOLE_CREDITS|EXTENDED_MAX_WHOLE_CREDITS|MAX_LEVERAGE_INITIAL_MARGIN_PPM)'
            ) {
                $classification = 'domain-policy'
                $reason = 'This is a gameplay, accounting, market, input-validation, configured runtime, or analysis-horizon policy boundary rather than a hidden total-state cap.'
            }

            if ([string]::IsNullOrWhiteSpace($classification)) {
                $classification = 'UNCLASSIFIED'
                $reason = 'requires explicit WP0 review'
            }

            $records.Add([ordered]@{
                path = $relative
                line = $lineNumber
                symbol = $symbol
                value = $value
                classification = $classification
                reason = $reason
            })
        }
    }

    return @($records | Sort-Object { $_.path }, { $_.line }, { $_.symbol })
}

$starfarerApi = Join-Path $StarsectorDir 'starsector-core\starfarer.api.jar'
$starfarerImpl = Join-Path $StarsectorDir 'starsector-core\starfarer_obf.jar'
$fsCommon = Join-Path $StarsectorDir 'starsector-core\fs.common_obf.jar'
$lwjgl = Join-Path $StarsectorDir 'starsector-core\lwjgl.jar'
$lwjglUtil = Join-Path $StarsectorDir 'starsector-core\lwjgl_util.jar'
$xstream = Join-Path $StarsectorDir 'starsector-core\xstream-1.4.10.jar'
$lunaLib = Find-LunaLibJar -Root $StarsectorDir

$jarSpecs = @(
    @{ id = 'starsector-api'; path = $starfarerApi },
    @{ id = 'starsector-impl'; path = $starfarerImpl },
    @{ id = 'starsector-common'; path = $fsCommon },
    @{ id = 'starsector-lwjgl'; path = $lwjgl },
    @{ id = 'starsector-lwjgl-util'; path = $lwjglUtil },
    @{ id = 'starsector-xstream'; path = $xstream },
    @{ id = 'lunalib'; path = $lunaLib }
)

$jarCacheRoot = Join-Path $repoRoot 'build\wp0-cache'
$jars = @($jarSpecs | ForEach-Object { Get-TrackedJar -Id $_.id -Path $_.path -CacheRoot $jarCacheRoot })
$classpath = ($jars | ForEach-Object { $_.path }) -join ';'
$classpathFingerprint = Get-StableSha256Hex -Text (($jars | ForEach-Object { "$($_.id):$($_.sha256)" }) -join '|')

$classSpecs = @(
    @{ name = 'com.fs.starfarer.api.ModPlugin'; code = $false; include = 'beforeGameSave|afterGameSave|onGameSaveFailed|onGameLoad|onNewGame|onEnabled'; required = @('beforeGameSave', 'afterGameSave', 'onGameSaveFailed') },
    @{ name = 'com.fs.starfarer.api.BaseModPlugin'; code = $false; include = 'beforeGameSave|afterGameSave|onGameSaveFailed|onGameLoad|onNewGame'; required = @('beforeGameSave', 'afterGameSave', 'onGameSaveFailed') },
    @{ name = 'com.fs.starfarer.api.campaign.SectorAPI'; code = $false; include = 'getPersistentData|getEconomy|getClock|getCurrentLocation|getMemory|setPaused|isPaused'; required = @('getPersistentData') },
    @{ name = 'com.fs.starfarer.campaign.ModAndPluginData'; code = $true; include = 'persistentData|getPersistentData|clone\(|writeReplace|readResolve|getPlugins'; required = @('persistentData', 'getPersistentData', 'writeReplace') },
    @{ name = 'com.fs.starfarer.campaign.CampaignEngine'; code = $true; include = 'modAndPluginData|getModAndPluginData|getPersistentData|registerPlugin|unregisterPlugin'; required = @('getPersistentData', 'getModAndPluginData') },
    @{ name = 'com.fs.starfarer.campaign.save.CampaignGameManager'; code = $true; include = 'o00000\(|new\(java\.lang\.String\)|renameTo|beforeGameSave|afterGameSave|onGameSaveFailed|toXML|campaign\.xml'; required = @('o00000', 'new') },
    @{ name = 'com.fs.starfarer.campaign.CampaignState'; code = $true; include = 'cmdSave|cmdSaveAndExit|quickLoad|advanceAutosave|doubleRender'; required = @('cmdSave', 'cmdSaveAndExit') },
    @{ name = 'com.fs.starfarer.campaign.save.SaveGameData'; code = $false; include = 'getGameVersion|setGameVersion|getSaveFileVersion|setSaveFileVersion|getSaveDir|setSaveDir'; required = @('getGameVersion', 'setGameVersion') },
    @{ name = 'com.fs.starfarer.api.campaign.econ.EconomyAPI'; code = $false; include = 'getMarket\(|getMarketsCopy|getCommoditySpec|getMarkets\(|nextStep|tripleStep|advance\('; required = @('getMarket', 'getMarketsCopy') },
    @{ name = 'com.fs.starfarer.api.campaign.econ.MarketAPI'; code = $false; include = 'getId|getName|getFactionId|getConditions|getIndustries|getCommodityData|getSubmarketsCopy|getMemory'; required = @('getId', 'getConditions', 'getIndustries') },
    @{ name = 'com.fs.starfarer.api.campaign.econ.Industry'; code = $false; include = 'getId|getMarket|isFunctional|isDisrupted|getDisruptedDays|setDisrupted|getIncome|getUpkeep'; required = @('getDisruptedDays', 'setDisrupted', 'isFunctional') },
    @{ name = 'com.fs.starfarer.api.campaign.econ.MonthlyReport'; code = $false; include = 'getRoot|getAllNodes|getNode|getMarketNode|getDebtNode|computeTotals'; required = @('getRoot', 'getAllNodes') },
    @{ name = 'com.fs.starfarer.api.campaign.CustomUIPanelPlugin'; code = $false; include = 'positionChanged|renderBelow|render\(|advance\(|processInput|buttonPressed'; required = @('render', 'processInput', 'advance') },
    @{ name = 'com.fs.starfarer.api.ui.CustomPanelAPI'; code = $false; include = 'createCustomPanel|createUIElement|addUIElement|getPlugin|updateUIElementSizeAndMakeItProcessInput'; required = @('createCustomPanel', 'createUIElement', 'addUIElement') },
    @{ name = 'com.fs.starfarer.api.ui.PositionAPI'; code = $false; include = 'setLocation|setSize|getX|getY|getWidth|getHeight|inButton'; required = @('setLocation', 'setSize') },
    @{ name = 'org.lwjgl.opengl.Display'; code = $false; include = 'setVSyncEnabled|makeCurrent|update|setLocation'; required = @('setVSyncEnabled', 'makeCurrent') },
    @{ name = 'org.lwjgl.opengl.GL11'; code = $false; include = 'glPushAttrib|glPopAttrib|glBegin\(|glEnd\(|glBindTexture|glTexCoord2f|glVertex2f|glColor4f|glScissor|glEnable\(|glDisable\(|glBlendFunc'; required = @('glPushAttrib', 'glPopAttrib', 'glBegin', 'glBindTexture') },
    @{ name = 'lunalib.lunaSettings.LunaSettings'; code = $false; include = 'addSettingsListener|removeSettingsListener|reportSettingsChanged|getInt|getDouble|getFloat|getBoolean|getString|getColor'; required = @('getInt', 'getDouble', 'getBoolean', 'addSettingsListener') },
    @{ name = 'lunalib.lunaSettings.LunaSettingsListener'; code = $false; include = 'settingsChanged'; required = @('settingsChanged') }
)

$classResults = New-Object System.Collections.Generic.List[object]
$disassemblyByClass = @{}
foreach ($spec in $classSpecs) {
    $jarId = Get-ClassJarId -ClassName $spec.name -Jars $jars
    if ($jarId -eq 'missing') {
        throw "Target class is missing from tracked JARs: $($spec.name)"
    }

    $lines = Get-JavapLines -ClassName $spec.name -IncludeCode ([bool]$spec.code) -ClassPath $classpath -ClassPathFingerprint $classpathFingerprint -Root $repoRoot
    $disassemblyByClass[$spec.name] = $lines

    $signatures = @(Get-SignatureRecords -Lines $lines -Pattern $spec.include)
    $signatureText = ($signatures | ForEach-Object { $_.declaration }) -join "`n"
    foreach ($required in $spec.required) {
        if ($signatureText -notmatch [regex]::Escape($required)) {
            throw "Required signature '$required' is missing from $($spec.name)."
        }
    }
    $classResults.Add([ordered]@{
        name = $spec.name
        jarId = $jarId
        bytecodeInspected = [bool]$spec.code
        signatures = $signatures
    })
}

$modData = $disassemblyByClass['com.fs.starfarer.campaign.ModAndPluginData']
$modCtor = Get-MethodBlock -Lines $modData -HeaderContains 'com.fs.starfarer.campaign.ModAndPluginData();'
$getPersistent = Get-MethodBlock -Lines $modData -HeaderContains 'getPersistentData();'
$writeReplace = Get-MethodBlock -Lines $modData -HeaderContains 'writeReplace();'
$engine = $disassemblyByClass['com.fs.starfarer.campaign.CampaignEngine']
$engineGetPersistent = Get-MethodBlock -Lines $engine -HeaderContains 'getPersistentData();'
$manager = $disassemblyByClass['com.fs.starfarer.campaign.save.CampaignGameManager']
$saveMethod = Get-MethodBlock -Lines $manager -HeaderContains 'CampaignEngine$o, long, boolean);'
$renameMethod = Get-MethodBlock -Lines $manager -HeaderContains 'o00000(java.io.File, java.io.File)'
$managerNoArg = Get-MethodBlock -Lines $manager -HeaderContains 'o00000(com.fs.starfarer.campaign.CampaignEngine$o);'
$state = $disassemblyByClass['com.fs.starfarer.campaign.CampaignState']
$cmdSave = Get-MethodBlock -Lines $state -HeaderContains 'cmdSave();'
$cmdSaveAndExit = Get-MethodBlock -Lines $state -HeaderContains 'cmdSaveAndExit();'

$facts = New-Object System.Collections.Generic.List[object]
$facts.Add((New-BytecodeFact -Id 'persistent-map-field' -Statement 'ModAndPluginData owns a private non-transient Map<String,Object> persistentData field.' -Evidence (Require-Match -Lines $modData -Pattern 'private java\.util\.Map<java\.lang\.String, java\.lang\.Object> persistentData;|descriptor:\s+Ljava/util/Map;' -Description 'persistentData field')))
$facts.Add((New-BytecodeFact -Id 'persistent-map-initialization' -Statement 'The ModAndPluginData constructor initializes persistentData with java.util.HashMap.' -Evidence ((Require-Match -Lines $modCtor -Pattern 'class java/util/HashMap|XStream\.toXML' -Description 'HashMap constructor') + (Require-Match -Lines $modCtor -Pattern 'putfield\s+.+persistentData' -Description 'persistentData field write'))))
$facts.Add((New-BytecodeFact -Id 'persistent-map-accessor' -Statement 'getPersistentData returns that same persistentData map without copying or replacing it.' -Evidence ((Require-Match -Lines $getPersistent -Pattern 'getfield\s+.+persistentData' -Description 'persistentData read') + (Require-Match -Lines $getPersistent -Pattern 'areturn' -Description 'getPersistentData return'))))
$facts.Add((New-BytecodeFact -Id 'transient-plugins-removed-before-serialization' -Statement 'ModAndPluginData.writeReplace clones the container and removes CampaignPlugin instances whose isTransient() returns true, while leaving persistentData in the replacement object.' -Evidence ((Require-Match -Lines $writeReplace -Pattern 'invokevirtual\s+.+clone|CampaignPlugin\.isTransient|Iterator\.remove' -Description 'writeReplace transient removal'))))
$facts.Add((New-BytecodeFact -Id 'campaign-engine-delegates-map' -Statement 'CampaignEngine.getPersistentData delegates directly to ModAndPluginData.getPersistentData.' -Evidence ((Require-Match -Lines $engineGetPersistent -Pattern 'getfield\s+.+modAndPluginData' -Description 'engine field read') + (Require-Match -Lines $engineGetPersistent -Pattern 'ModAndPluginData\.getPersistentData' -Description 'engine delegate call'))))

$before = @(Require-Match -Lines $saveMethod -Pattern 'ModPlugin\.beforeGameSave' -Description 'beforeGameSave callback')
$toXml = @(Require-Match -Lines $saveMethod -Pattern 'XStream\.toXML:\(Ljava/lang/Object;Ljava/io/OutputStream;\)V' -Description 'XStream.toXML')
$zip = @(Require-Match -Lines $saveMethod -Pattern 'java/util/zip/ZipOutputStream|String campaign\.xml' -Description 'campaign.xml zip path')
$failed = @(Require-Match -Lines $saveMethod -Pattern 'ModPlugin\.onGameSaveFailed' -Description 'onGameSaveFailed callback')
$after = @(Require-Match -Lines $saveMethod -Pattern 'ModPlugin\.afterGameSave' -Description 'afterGameSave callback')
$rename = @(Require-Match -Lines $renameMethod -Pattern 'java/io/File\.renameTo' -Description 'renameTo')
$beforeOffset = Get-InstructionOffset -Line $before[0]
$serializeOffset = Get-InstructionOffset -Line $toXml[0]
$failedOffset = Get-InstructionOffset -Line $failed[0]
$afterOffset = Get-InstructionOffset -Line $after[0]
if (-not ($beforeOffset -lt $serializeOffset -and $serializeOffset -lt $failedOffset -and $failedOffset -lt $afterOffset)) {
    throw 'Save callback bytecode order changed: expected beforeGameSave < toXML < onGameSaveFailed < afterGameSave.'
}
$facts.Add((New-BytecodeFact -Id 'save-callback-order' -Statement 'The save entry path calls every enabled ModPlugin.beforeGameSave before serialization, calls onGameSaveFailed on the failure path, and calls afterGameSave only after successful save work.' -Evidence ($before + $zip + $toXml + $failed + $after)))
$facts.Add((New-BytecodeFact -Id 'xstream-campaign-serialization' -Statement 'CampaignGameManager serializes CampaignEngine with XStream; campaign data is written as campaign.xml and optionally through ZipOutputStream.' -Evidence ($toXml + $zip)))
$inprogress = @(Require-Match -Lines $saveMethod -Pattern 'String .*inprogress|o00000:\(Ljava/io/File;Ljava/io/File;\)V' -Description 'in-progress rename calls')
$facts.Add((New-BytecodeFact -Id 'inprogress-rename-path' -Statement 'The save path writes in-progress files and moves them through File.renameTo; rename failure throws instead of silently succeeding.' -Evidence ($inprogress + $rename + @(Require-Match -Lines $renameMethod -Pattern 'new\s+#\d+\s+// class com/fs/starfarer/util/E|athrow' -Description 'rename failure path'))))
$saveCall = @(Require-Match -Lines $cmdSave -Pattern 'CampaignGameManager\.o00000:\(Lcom/fs/starfarer/campaign/CampaignEngine\$o;\)Ljava/lang/String;' -Description 'cmdSave manager call')
$saveExitCall = @(Require-Match -Lines $cmdSaveAndExit -Pattern 'CampaignGameManager\.o00000:\(Lcom/fs/starfarer/campaign/CampaignEngine\$o;\)Ljava/lang/String;' -Description 'cmdSaveAndExit manager call')
$wrapperCall = @(Require-Match -Lines $managerNoArg -Pattern 'o00000:\(Lcom/fs/starfarer/campaign/CampaignEngine\$o;JZ\)Ljava/lang/String;' -Description 'CampaignGameManager save wrapper call')
$facts.Add((New-BytecodeFact -Id 'campaign-state-save-entry' -Statement 'CampaignState.cmdSave and cmdSaveAndExit both call CampaignGameManager with the CampaignEngine owner; the no-argument manager entry delegates to the long/boolean save implementation.' -Evidence ($saveCall + $saveExitCall + $wrapperCall)))

$aliasEvidence = @()
for ($i = 0; $i -lt $manager.Count; $i++) {
    if ($manager[$i] -match 'String ModAndPluginData') {
        $from = [Math]::Max(0, $i - 2)
        $to = [Math]::Min($manager.Count - 1, $i + 3)
        $aliasEvidence += $manager[$from..$to]
        break
    }
}
if ($aliasEvidence.Count -eq 0 -or (($aliasEvidence -join "`n") -notmatch 'XStream\.alias:\(Ljava/lang/String;Ljava/lang/Class;\)V')) {
    throw 'Required XStream alias evidence for ModAndPluginData is missing.'
}
$facts.Add((New-BytecodeFact -Id 'mod-data-alias' -Statement 'XStream explicitly registers a class alias for ModAndPluginData; persistentData remains an ordinary non-transient field on that class.' -Evidence $aliasEvidence))

$gameVersionEvidence = @()
for ($i = 0; $i -lt $saveMethod.Count; $i++) {
    if ($saveMethod[$i] -match 'SaveGameData\.setGameVersion') {
        $from = [Math]::Max(0, $i - 3)
        $to = [Math]::Min($saveMethod.Count - 1, $i + 1)
        $gameVersionEvidence += $saveMethod[$from..$to]
        break
    }
}
$versionMatch = @($gameVersionEvidence | Where-Object { $_ -match 'String\s+([0-9]+\.[0-9A-Za-z.-]+)' })
if ($versionMatch.Count -eq 0) {
    throw 'Cannot extract the save-game version literal near SaveGameData.setGameVersion.'
}
$null = $versionMatch[0] -match 'String\s+([0-9]+\.[0-9A-Za-z.-]+)'
$saveGameVersionLiteral = $Matches[1]

$runtimeFacts = [ordered]@{
    persistenceMap = [ordered]@{
        api = 'java.util.Map<String,Object>'
        implementationContainer = 'com.fs.starfarer.campaign.ModAndPluginData.persistentData'
        backingMap = 'java.util.HashMap'
        containerDecodedFrom = 'CampaignEngine.modAndPluginData'
        serializedField = 'persistentData'
    }
    saveCallbacks = [ordered]@{
        before = 'all enabled ModPlugin.beforeGameSave()'
        failure = 'all enabled ModPlugin.onGameSaveFailed()'
        after = 'all enabled ModPlugin.afterGameSave() on successful path'
        saveEntry = 'CampaignGameManager.o00000(CampaignEngine$o,long,boolean)'
        xmlContainer = 'campaign.xml or campaign.xml.zip entry'
    }
    runtimeDecision = [ordered]@{
        storageChoice = 'single-key-default'
        manifestAllowedOnlyAfter = 'player-run disposable save proves single sector_bourse.save String key cannot serialize or reload within actual game behavior'
        runtimeProbeStatus = 'PENDING_PLAYER_BATCH'
        runtimeProbes = @(
            [ordered]@{
                id = 'single-key-large-string'
                setup = 'In a disposable campaign, write only sector_bourse.save with deterministic UTF-16 String sizes 1, 4, 16, 64 and 128 MiB in ascending separate saves.'
                observe = @('save return value', 'campaign.xml or campaign.xml.zip byte size', 'wall-clock duration', 'save success or exact exception stage', 'exit and reload success', 'reloaded UTF-16 length and boundary hash')
            },
            [ordered]@{
                id = 'multi-key-map'
                setup = 'In a separate disposable campaign, write sixteen deterministic map keys whose total UTF-16 size exceeds four million characters.'
                observe = @('all keys survive one save', 'key order in memory is not treated as disk order', 'reload exposes identical key/value set', 'campaign.xml byte size and duration')
            },
            [ordered]@{
                id = 'save-callback-and-thread'
                setup = 'Register a passive probe ModPlugin and log callback name, thread name, map marker, and sequence during normal save, save-and-exit, and reload.'
                observe = @('beforeGameSave precedes serialization', 'afterGameSave appears only on success', 'all callbacks run on the expected host thread', 'probe map markers match the serialized generation')
            },
            [ordered]@{
                id = 'save-failure-retention'
                setup = 'In a disposable save directory only, cause the expected save replacement or serialization step to fail without touching any real save; record which old and temporary files remain.'
                observe = @('old complete save remains loadable or the failure is explicit', 'no partial file is accepted as complete', 'onGameSaveFailed callback count and order', 'exception and temporary file names')
            },
            [ordered]@{
                id = 'exit-reload-replacement'
                setup = 'Write deterministic marker A, save, exit to title screen, write marker B only in memory, save again, exit, restart, and reload the newest slot.'
                observe = @('reloaded marker is the newest committed value only', 'old map keys are replaced rather than merged', 'no duplicate callback or duplicate data application occurs')
            }
        )
    }
    staticLimit = 'These bytecode facts do not prove runtime map implementation, allocation limits, write ordering, failure cleanup, or reload replacement; those remain batched player evidence.'
}

$maxBoundaries = @(Get-MaxBoundaryRecords -Root $repoRoot)
$unclassified = @($maxBoundaries | Where-Object { $_.classification -eq 'UNCLASSIFIED' })
$classificationCounts = [ordered]@{}
foreach ($group in ($maxBoundaries | Group-Object { $_.classification } | Sort-Object Name)) {
    $classificationCounts[$group.Name] = $group.Count
}

$versionJsonPath = Join-Path $StarsectorDir 'starsector-core\localization_version.json'
$reportedGameVersion = $null
if (Test-Path -LiteralPath $versionJsonPath -PathType Leaf) {
    $reportedGameVersion = (Get-Content -LiteralPath $versionJsonPath -Raw -Encoding UTF8 | ConvertFrom-Json).game_version
}
if (-not [string]::IsNullOrWhiteSpace($reportedGameVersion) -and $reportedGameVersion -ne $saveGameVersionLiteral) {
    throw "Reported game version '$reportedGameVersion' disagrees with save bytecode literal '$saveGameVersionLiteral'."
}

$jarsForOutput = @(
    $jars | ForEach-Object {
        [ordered]@{
            id = $_.id
            path = $_.path
            bytes = $_.bytes
            sha256 = $_.sha256
            entryCount = $_.entryCount
        }
    }
)

$baseline = [ordered]@{}
$baseline['schemaVersion'] = 1
$baseline['scope'] = 'WP0-static-host-baseline'
$baseline['generatedBy'] = 'tools/audit-wp0-baseline.ps1'
$baseline['sourceGame'] = [ordered]@{
    root = (Get-Item -LiteralPath $StarsectorDir).FullName
    reportedGameVersion = $reportedGameVersion
    saveCodeGameVersionLiteral = $saveGameVersionLiteral
}
$baseline['jars'] = @($jarsForOutput)
$baseline['inspectedClasses'] = $classResults.ToArray()
$baseline['bytecodeFacts'] = $facts.ToArray()
$baseline['persistenceSemantics'] = $runtimeFacts
$baseline['maxBoundarySummary'] = [ordered]@{
    totalDefinitions = $maxBoundaries.Count
    unclassifiedDefinitions = $unclassified.Count
    classifications = $classificationCounts
}
$baseline['maxBoundaries'] = @($maxBoundaries)

$json = (($baseline | ConvertTo-Json -Depth 12) -replace "`r`n", "`n") + "`n"
if ($unclassified.Count -gt 0 -and -not $AllowUnclassified) {
    $details = ($unclassified | ForEach-Object { "$($_.path):$($_.line) $($_.symbol)" }) -join "`n"
    throw "WP0 baseline has $($unclassified.Count) unclassified MAX definitions. Review them before writing evidence.`n$details"
}

if ($VerifyOnly) {
    if (-not (Test-Path -LiteralPath $OutputPath -PathType Leaf)) {
        throw "Committed WP0 baseline is missing: $OutputPath"
    }
    $existing = ([System.IO.File]::ReadAllText($OutputPath, [System.Text.Encoding]::UTF8) -replace "`r`n", "`n")
    if ($existing -ne $json) {
        throw "Committed WP0 baseline is stale. Re-run tools/audit-wp0-baseline.ps1."
    }
    Write-Output (
        "WP0_BASELINE_VERIFY=PASS jars={0} classes={1} facts={2} max={3} unclassified={4}" -f
        $jars.Count, $classResults.Count, $facts.Count, $maxBoundaries.Count, $unclassified.Count
    )
    exit 0
}

$parent = Split-Path -Parent $OutputPath
if (-not (Test-Path -LiteralPath $parent)) {
    New-Item -ItemType Directory -Path $parent -Force | Out-Null
}
[System.IO.File]::WriteAllText($OutputPath, $json, [System.Text.UTF8Encoding]::new($false))
Write-Output (
    "WP0_BASELINE_WRITE=PASS jars={0} classes={1} facts={2} max={3} unclassified={4} output={5}" -f
    $jars.Count, $classResults.Count, $facts.Count, $maxBoundaries.Count, $unclassified.Count, $OutputPath
)
