[CmdletBinding()]
param(
    [string]$OutputPath = '',
    [switch]$VerifyOnly,
    [switch]$AllowUnclassified
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent $PSScriptRoot
$pureContractEnumListPath = Join-Path $repoRoot 'tools\java-pure-contract-enums.txt'
if (-not (Test-Path -LiteralPath $pureContractEnumListPath -PathType Leaf)) {
    throw "Pure contract enum allowlist is missing: $pureContractEnumListPath"
}
$rustContractBoundaryListPath = Join-Path $repoRoot 'tools\java-rust-contract-boundaries.txt'
if (-not (Test-Path -LiteralPath $rustContractBoundaryListPath -PathType Leaf)) {
    throw "Rust contract boundary allowlist is missing: $rustContractBoundaryListPath"
}
$pureContractEnums = @(
    Get-Content -LiteralPath $pureContractEnumListPath |
        ForEach-Object { $_.Trim() } |
        Where-Object { -not [string]::IsNullOrWhiteSpace($_) -and -not $_.StartsWith('#') }
)
$rustContractBoundaries = @(
    Get-Content -LiteralPath $rustContractBoundaryListPath |
        ForEach-Object { $_.Trim() } |
        Where-Object { -not [string]::IsNullOrWhiteSpace($_) -and -not $_.StartsWith('#') }
)
$legacyDebtCategories = @('migrate-rust', 'delete-legacy', 'generated-dto-required')
$approvedLegacyDebtSplits = @{}
$outputPathExplicit = -not [string]::IsNullOrWhiteSpace($OutputPath)
if ([string]::IsNullOrWhiteSpace($OutputPath)) {
    $OutputPath = Join-Path $repoRoot 'docs\verification\java-boundary-inventory.json'
}

function Get-NormalizedRelativePath {
    param(
        [Parameter(Mandatory = $true)][string]$Root,
        [Parameter(Mandatory = $true)][string]$Path
    )

    return ([System.IO.Path]::GetRelativePath($Root, $Path) -replace '\\', '/')
}

function Get-PackageDeclaration {
    param([Parameter(Mandatory = $true)][string]$Path)

    foreach ($line in [System.IO.File]::ReadLines($Path)) {
        if ($line -match '^\s*package\s+([A-Za-z0-9_.]+)\s*;') {
            return $Matches[1]
        }
    }
    return '<default>'
}

function New-Decision {
    param(
        [Parameter(Mandatory = $true)][string]$Category,
        [Parameter(Mandatory = $true)][string]$Owner,
        [Parameter(Mandatory = $true)][string]$Reason
    )
    return [ordered]@{
        category = $Category
        owner = $Owner
        reason = $Reason
    }
}

function Get-LegacyDebtPaths {
    param(
        [Parameter(Mandatory = $true)][object[]]$Records
    )

    return @(
        $Records |
            Where-Object { $_.category -in $legacyDebtCategories } |
            ForEach-Object { [string]$_.path } |
            Sort-Object -Unique
    )
}

function Get-JavaBoundaryDecision {
    param(
        [Parameter(Mandatory = $true)][string]$RelativePath,
        [Parameter(Mandatory = $true)][string]$Package,
        [Parameter(Mandatory = $true)][string]$ClassName
    )

    $isMain = $RelativePath.StartsWith('src/main/java/')
    $isAdapter = $RelativePath.StartsWith('src/starsectorAdapter/java/')
    if (($isMain -or $isAdapter) -and ($pureContractEnums -contains "$Package.$ClassName")) {
        return New-Decision 'host-required' 'WP1/WP6' 'Pure constant enum mirrored only for Java host/UI typing; it has no methods, calculations, hashes, transitions, or retained authority state, while all domain rules live in Rust.'
    }

    if ($isMain) {
        if ($rustContractBoundaries -contains "$Package.$ClassName") {
            return New-Decision 'host-required' 'WP1' 'ABI154-156 contract boundary retains only immutable DTOs, pure enum metadata, narrow host ports, or generated typed mapping; all validation, ordering, formulas, hashes, and state transitions are single-sourced in Rust.'
        }
        if ($Package -eq 'org.sectorbourse.protocol') {
            if ($ClassName -eq 'ProtocolWireFrameCodecV1') {
                return New-Decision 'host-required' 'WP1/WP3' 'Java-side framing codec over generated FlatBuffers types only; it validates wire headers, fragments, and digests for JNI transport without interpreting domain fields or computing business results.'
            }
            return New-Decision 'migrate-rust' 'WP1/WP3' 'Handwritten protocol logic outside the generated types belongs in Rust.'
        }
        if ($Package -match '^org\.sectorbourse\.adapters\.persistence(\.|$)') {
            return New-Decision 'delete-legacy' 'WP2' 'Six-domain StateStore, projection, codec, or save-attempt path scheduled for deletion under transparent persistence.'
        }
        if ($Package -match '^org\.sectorbourse\.(compat\.legacy|compat)(\.|$)') {
            return New-Decision 'delete-legacy' 'WP1/WP2' 'Legacy Java parser or compatibility import path; any old save import moves to the Rust isolated importer.'
        }
        if ($Package -match '^org\.sectorbourse\.bootstrap(\.|$)') {
            if ($ClassName -eq 'TradingRuntimeSessionV1') {
                return New-Decision 'host-required' 'WP1' 'Read-only session interface and immutable DTO boundary only; all state transitions, calculations, and persistence authority live in Rust.'
            }
            return New-Decision 'delete-legacy' 'WP1/WP2' 'Java runtime bootstrap and state construction must be replaced by Rust authority initialization.'
        }
        if ($Package -eq 'org.sectorbourse.modules.participant') {
            $abi137Protocol = @(
                'ParticipantMarketContextTypedMappingV1',
                'ParticipantMarketBootstrapProtocolV1',
                'ParticipantMarketBootstrapServiceV1',
                'ParticipantMarketBootstrapTransportV1'
            )
            if ($abi137Protocol -contains $ClassName) {
                return New-Decision 'host-required' 'WP1' 'Strict ABI137 request serialization, native call binding, response parsing, and immutable DTO reconstruction only; signal selection, interpretation, planning, flow, conflict adaptation, and hashes live in Rust.'
            }
        }
        if ($Package -match '^org\.sectorbourse\.(application|domain|modules|diagnostics)(\.|$)') {
            return New-Decision 'migrate-rust' 'WP1' 'Domain, application, module, accounting, risk, market, or diagnostic business logic belongs in the Rust single authority.'
        }
        if ($Package -match '^org\.sectorbourse\.contracts(\.|$)') {
            if ($Package -eq 'org.sectorbourse.contracts.wallet') {
                $walletHostBoundary = @(
                    'GameWalletObservation',
                    'WalletCreditLimitPolicyV1',
                    'WalletFloatConversion',
                    'WalletFloatConverter',
                    'WalletObservationProtocolV1',
                    'WalletObservationTransportV1',
                    'WalletRecoverySnapshotV1',
                    'WalletRecoveryStatusV1',
                    'WalletSagaOutcome'
                )
                if ($walletHostBoundary -contains $ClassName) {
                    return New-Decision 'host-required' 'WP1/WP4' 'Wallet binary32 conversion, HALF_UP scaling, observation classification, canonical hashing, credit-limit policy, and recovery decisions live in Rust ABI125/127/128/152; the remaining Java classes are immutable DTO, enum, protocol transport, or host-port boundaries only.'
                }
            }
            if ($Package -eq 'org.sectorbourse.contracts.journal') {
                $journalHostBoundary = @(
                    'CompanyNewsArchiveEntryV1',
                    'CompanyNewsArchiveProtocolV1',
                    'CompanyNewsArchiveSnapshotV1',
                    'CompanyNewsArchiveTransportV1'
                )
                if ($journalHostBoundary -contains $ClassName) {
                    return New-Decision 'host-required' 'WP1/WP3' 'Company news archive entry validation, stable entryId, sorting, deduplication, company filtering, pagination clamping, and canonical stateHash live in Rust ABI122/153; the remaining Java classes are immutable DTOs, generated mappings, or protocol transport only.'
                }
            }
            return New-Decision 'migrate-rust' 'WP1/WP3' 'Handwritten contract contains validation, canonical hashing, state semantics, or protocol fields that move to Rust and generated IDL types.'
        }
        if ($Package -match '^org\.sectorbourse\.uireadmodel(\.|$)') {
            if ($ClassName -eq 'PriceDirectionColorConvention') {
                return New-Decision 'ui-host-required' 'WP6' 'Pure UI price-direction color convention; palette selection does not compute prices, returns, risk, sorting, or business hashes.'
            }
            if ($ClassName -eq 'CompanyCatalogMigrationUiPort') {
                return New-Decision 'ui-host-required' 'WP6/ABI155' 'Narrow UI catalog-migration port only; catalog identity, lifecycle, state transitions, and hashes are owned by Rust ABI155.'
            }
            return New-Decision 'migrate-rust' 'WP1/WP6' 'Read-model projection, chart indicator, formatting, ranking, risk, return, or company calculation must be produced by Rust committed view models.'
        }
        if ($Package -match '^org\.sectorbourse\.ui\.port(\.|$)') {
            return New-Decision 'delete-legacy' 'WP6' 'Java read-port contract is replaced when UI consumes generated committed view models directly.'
        }
        if ($Package -match '^org\.sectorbourse\.ui\.model(\.|$)') {
            return New-Decision 'generated-dto-required' 'WP3/WP6' 'Handwritten Java display DTO must become generated immutable view-model data or disappear when the Rust projection is consumed directly.'
        }
        if ($Package -match '^org\.sectorbourse\.ui\.localization(\.|$)') {
            return New-Decision 'ui-host-required' 'WP6' 'Localization resource loading and resolved display text may remain Java because they bind language resources to rendering without computing business results.'
        }
        if ($Package -match '^org\.sectorbourse\.ui\.nativeui(\.|$)') {
            return New-Decision 'ui-host-required' 'WP6' 'Starsector native UI presentation boundary may remain Java only when it reads no domain state, persistence internals, or legacy dialog state.'
        }
        if ($Package -eq 'org.sectorbourse.ui') {
            $abi135Protocol = @(
                'PriceChartAxisModelV1',
                'PriceChartAxisScaleV1',
                'PriceChartCalculationNativeAdapterV1',
                'PriceChartCalculationTransportV1',
                'PriceChartMovingAverageV1',
                'PriceChartTechnicalIndicatorsV1'
            )
            if ($abi135Protocol -contains $ClassName) {
                return New-Decision 'host-required' 'WP1/WP6' 'Strict ABI135 request serialization, native call binding, response parsing, and immutable DTO reconstruction only; all chart formulas live in Rust.'
            }
            $abi136Protocol = @(
                'PriceChartEventMarkerProjectionV1',
                'PriceChartOverlayProjectionV1',
                'PriceChartPriceViewportV1',
                'PriceChartProjectedSeriesV1',
                'PriceChartProjectionNativeAdapterV1',
                'PriceChartProjectionStrictJsonParserV1',
                'PriceChartProjectionTransportV1',
                'PriceChartRenderSeriesV1',
                'PriceChartViewportPresetV1',
                'PriceChartViewportV1'
            )
            if ($abi136Protocol -contains $ClassName) {
                return New-Decision 'host-required' 'WP1/WP6' 'Strict ABI136 request serialization, native call binding, response parsing, and immutable DTO reconstruction only; all chart projection and series formulas live in Rust.'
            }
            $uiPresentationState = @(
                'MarketPerformancePeriodV1',
                'PriceChartIndicatorV1',
                'PriceChartPeriodV1',
                'RuntimeSnapshotDisplayPolicyV1'
            )
            if ($uiPresentationState -contains $ClassName) {
                return New-Decision 'ui-host-required' 'WP6' 'Pure UI control enum, localized label/cycle order, or transient stale-display selection; lookback windows and market calculations come from Rust.'
            }
            return New-Decision 'ui-host-required' 'WP6' 'Pure UI layout, palette, geometry, transient navigation/input state, command descriptor, or resource key may remain Java only when it does not compute business results.'
        }
        if ($Package -eq 'org.sectorbourse.config' -or $Package -eq 'org.sectorbourse.adapters' -or $Package -eq 'org.sectorbourse.adapters.starsector.save') {
            return New-Decision 'delete-legacy' 'WP1/WP2' 'Legacy package marker or save adapter placeholder is removed when the owning package migrates.'
        }
        if ($Package -eq 'org.sectorbourse') {
            return New-Decision 'delete-legacy' 'WP1' 'Root package marker is not runtime business code and is removed with its migrated package layout.'
        }
    }

    if ($isAdapter) {
        if ($Package -match '^org\.sectorbourse\.adapters\.starsector\.ui\.framework(\.|$)') {
            return New-Decision 'ui-host-required' 'WP6' 'Retained UI widget, layout, paint, clipping, focus, or hit-dispatch framework may remain Java only as pure host UI infrastructure.'
        }
        if ($Package -match '^org\.sectorbourse\.adapters\.starsector\.ui\.render(\.|$)') {
            return New-Decision 'ui-host-required' 'WP6' 'OpenGL and bitmap-font rendering adapter is host-forced Java and must remain a thin renderer.'
        }
        if ($Package -match '^org\.sectorbourse\.adapters\.starsector\.persistence(\.|$)') {
            if ($ClassName -eq 'StarsectorFreshSessionBootstrap') {
                return New-Decision 'host-required' 'WP1' 'Campaign-owner one-shot host observation plus strict ABI126/138 bootstrap request encoding and DTO mapping only; classification, company-day initialization, eligibility, fallback, ordering, and hashes live in Rust.'
            }
            if ($ClassName -eq 'StarsectorSingleKeySnapshotStoreV1') {
                return New-Decision 'host-required' 'WP1/WP2' 'Starsector persistent-data map binding and owner-thread single-key read/write are host-forced; the adapter must stay opaque and parse no snapshot state.'
            }
            return New-Decision 'delete-legacy' 'WP2' 'Starsector PersistentData StateStore, bootstrap, or diagnostics path is replaced by one opaque Rust snapshot key.'
        }
        if ($Package -eq 'org.sectorbourse.adapters.starsector.settings') {
            if ($ClassName -eq 'LunaSettingsChoiceLabelsV1') {
                return New-Decision 'host-required' 'WP1' 'LunaLib radio controls persist display labels rather than stable ids; this host adapter maps translated labels back to existing configuration ids without computing policy or business results.'
            }
            $hostSettings = @(
                'LunaSettingsBridge',
                'LunaSettingsForeignEntryGuardV1',
                'LunaSettingsRegistrar',
                'StarsectorPlayerSettingsPolicyProjectionV1',
                'StarsectorCampaignStartConfigurationProjectionV1',
                'CompanyCatalogSettings',
                'CompanyDisplayNameSettings',
                'StockOnlyProductScopeV1',
                'package-info'
            )
            if ($hostSettings -contains $ClassName) {
                return New-Decision 'host-required' 'WP1' 'LunaLib settings bridge, foreign-entry guard, registrar, or strict ABI projection are host adaptation and must remain free of policy validation.'
            }
            return New-Decision 'migrate-rust' 'WP1' 'Configuration parsing, display-name policy, company policy, or stock-only scope decision moves to Rust runtime-policy/campaign-start validation.'
        }
        if ($Package -eq 'org.sectorbourse.adapters.starsector') {
            if ($ClassName -eq 'SectorBourseModPlugin' -or $ClassName -eq 'StarsectorCampaignSessionV1' -or $ClassName -eq 'StarsectorBootstrapRetryScript' -or $ClassName -eq 'StarsectorCampaignTime' -or $ClassName -eq 'package-info') {
                return New-Decision 'host-required' 'WP1/WP5' 'Campaign lifecycle, transient per-Sector session ownership, bootstrap scheduling, or host clock access is a thin Starsector boundary object.'
            }
            $hostPlayerSettings = @(
                'StarsectorCampaignStartSettings',
                'StarsectorMarketRuntimeSettings',
                'StarsectorCompanySettings',
                'StarsectorOrderSettings',
                'StarsectorProductIndexSettings',
                'StarsectorTerminalTradingSettings'
            )
            if ($hostPlayerSettings -contains $ClassName) {
                return New-Decision 'host-required' 'WP1' 'Merged-settings extraction, ABI129 transport, and strict DTO mapping are host adaptation; defaults, bounds, and canonical policies are computed in Rust.'
            }
            return New-Decision 'migrate-rust' 'WP1' 'Campaign-start, market, company, order, product-index, or terminal settings parse and validate domain policy and must move to Rust.'
        }
        if ($Package -eq 'org.sectorbourse.adapters.starsector.ability') {
            return New-Decision 'host-required' 'WP1/WP6' 'Starsector ability registration and dialog launch are host-forced lifecycle/UI entry points.'
        }
        if ($Package -eq 'org.sectorbourse.adapters.starsector.market') {
            if ($ClassName -eq 'StarsectorMonthlyDividendIncomeListenerV1') {
                return New-Decision 'host-required' 'WP4' 'Campaign economy callback reads the committed Rust snapshot, requests the authoritative dividend-domain decision, and performs only the one host MonthlyReport write.'
            }
            return New-Decision 'host-required' 'WP1/CLK-01' 'Starsector clock hook, catch-up script, or day-open wrapper observes host campaign time and must stay thin.'
        }
        if ($Package -eq 'org.sectorbourse.adapters.starsector.nativebridge') {
            $typedProtocolHostBridge = @(
                'CompanyLifecycleWireCodecV1',
                'LiveRuntimeDomainCorporateV1',
                'LiveRuntimeDomainMarketV1',
                'LiveRuntimeDomainOrdersV1',
                'LiveRuntimeDomainReadV1',
                'LiveRuntimeDomainRiskV1',
                'LiveRuntimeDomainTypedMappingV1',
                'LiveProtocolFrameTransportV1',
                'LiveRuntimeDomainAdapterV1',
                'LiveRuntimeTypedCallV1',
                'LiveRuntimeTypedClientV1',
                'LiveRuntimeTypedInvocationV1',
                'LiveRuntimeTypedOperationV1',
                'StarsectorCompanyLifecycleAuthorityV1'
            )
            if ($typedProtocolHostBridge -contains $ClassName) {
                return New-Decision 'host-required' 'WP1/WP3' 'Owner-thread typed FlatBuffers transport, handle lifecycle, and generated DTO mapping only; framing, dispatch, business rules, and error semantics remain authoritative in Rust.'
            }
            $runtimeHostBridge = @(
                'LiveRuntimeClientException',
                'LiveRuntimeErrorContractV1',
                'RustAuthoritativeCashSessionV1',
                'RustCashTradingReadPortV1',
                'RustTradingAuthorityV1',
                'RustTradingRuntimeSessionV1'
            )
            if ($runtimeHostBridge -contains $ClassName) {
                return New-Decision 'host-required' 'WP1' 'Owner-thread live handle bridge, fail-closed error mapping, read port, or immutable DTO boundary only; day-end plans, fund/commodity rules, and state transitions live in Rust.'
            }
            $operationContextHostBridge = @(
                'LiveOperationProtocolV1',
                'LiveOperationTransportV1',
                'LiveRuntimeOperationContextV1'
            )
            if ($operationContextHostBridge -contains $ClassName) {
                return New-Decision 'host-required' 'WP1/WP5' 'Owner-thread request-context wrapping, native transport correlation, and deterministic protocol identity values only; request validation, state transitions, and error semantics remain authoritative in Rust.'
            }
            if ($ClassName -eq 'RustHostRuntimePersistenceV1') {
                return New-Decision 'host-required' 'WP1/WP2' 'Owner-thread lifecycle wrapper over ABI114/120/121 and the opaque Starsector single-key store; it parses no snapshot state and owns no second runtime.'
            }
            if ($ClassName -eq 'StarsectorCommodityContractSettings') {
                return New-Decision 'host-required' 'WP1' 'Merged-settings extraction, ABI129 transport, and strict DTO mapping are host adaptation; commodity contract defaults, bounds, and policy JSON are computed in Rust.'
            }
            $hostBridge = @(
                'SectorBourseNativeBridge',
                'SectorBourseNativeRuntimeLoaderV1',
                'StarsectorCommodityQuoteObservationAdapterV1',
                'StarsectorCompanyProductIndexAdapterV1',
                'StarsectorProductCatalogObservationAdapterV1',
                'package-info'
            )
            if ($hostBridge -contains $ClassName) {
                return New-Decision 'host-required' 'WP1/WP3' 'JNI declaration, native-library loading, or direct Starsector API observation is host-forced and must remain a thin adapter.'
            }
            return New-Decision 'delete-legacy' 'WP1/WP3' 'Handwritten JSON protocol, read schema, transport client, Java authority wrapper, or projected bridge is deleted when generated binary protocol and Rust authority take over.'
        }
        if ($Package -eq 'org.sectorbourse.adapters.starsector.observation') {
            $hostObservation = @(
                'StarsectorCampaignEventJournalV1',
                'StarsectorMarketConditionObserver',
                'StarsectorPublicMarketSignalObserver',
                'StarsectorIndustryDisruptionEvidenceRegistryV1'
            )
            if ($hostObservation -contains $ClassName) {
                return New-Decision 'host-required' 'WP1' 'Campaign/Economy/Market API observation or Rust-backed event journal adapter only; pressure interpretation, signal formulas, lifecycle decisions, and durable state remain in Rust.'
            }
            $abi138Protocol = @(
                'GameObservationSourceProjectionV1',
                'StarsectorCompanyDayObservationProjectionV1',
                'StarsectorCompanyLifecycleObserver',
                'StarsectorEconomyClassifierAdapter'
            )
            if ($abi138Protocol -contains $ClassName) {
                return New-Decision 'host-required' 'WP1' 'Campaign-thread capture plus strict ABI138 raw-observation and classified-batch request serialization, native binding, response validation and DTO mapping only; financial fallback, allocation, classification, company-day initialization, projection, coverage sets, shutdown gating and canonical hashes live in Rust.'
            }
            $abi102Protocol = @('StarsectorEconomyCompanyProjectionAdapterV1')
            if ($abi102Protocol -contains $ClassName) {
                return New-Decision 'host-required' 'WP1' 'Strict ABI102 request serialization, native binding, response validation and DTO reconstruction only; policy canonicalization, projection grouping, catalog selection, instrument links and hashes live in Rust.'
            }
            if ($ClassName -eq 'StarsectorPublicMarketSignalAdapter') {
                return New-Decision 'host-required' 'WP1' 'Captures managed and persisted public event facts, isolates persisted-journal read failure, serializes ABI131/ABI139 requests, and strictly maps Rust signal batches; source merge, override, ordering, selection, hashes, and formulas live in Rust.'
            }
            $hostObservationContainers = @(
                'GameCommodityObservation',
                'GameEconomySnapshot',
                'GameIndustryObservation',
                'GameMarketConditionObservation',
                'GameMarketObservation',
                'GamePriceUpdateObservation',
                'GamePublicEventObservation',
                'GameRuntimeIdentity',
                'ObservationFixedPointV1',
                'StarsectorIndustryDisruptionEvidenceV1'
            )
            if ($hostObservationContainers -contains $ClassName) {
                return New-Decision 'host-required' 'WP1' 'Starsector host observation capture container or encoding helper only; canonical source hashes, event identity, aggregation, classification, and business rules live in Rust.'
            }
            return New-Decision 'host-required' 'WP1' 'Campaign/Economy/Market/Industry API observation or event listener is host-forced Java; signal, valuation, and aggregation logic must stay out of it.'
        }
        if ($Package -eq 'org.sectorbourse.adapters.starsector.wallet') {
            if (@('StarsectorWalletCreditLimitSettings', 'StarsectorWalletCreditLimitPolicyProjectionV1') -contains $ClassName) {
                return New-Decision 'host-required' 'WP1/WP4' 'Merged-settings extraction, ABI127/128 transport, and strict DTO mapping are thin host adaptation; defaults, limits, and balance admission are computed in Rust.'
            }
            return New-Decision 'host-required' 'WP4' 'Starsector wallet API call is a host-only side-effect wrapper and must carry no second ledger or saga state.'
        }
        if ($Package -eq 'org.sectorbourse.adapters.starsector.trading') {
            if (@('CashOrderTicketFactoryV1', 'OrderTicketQuantityProjectionV1', 'package-info') -contains $ClassName) {
                return New-Decision 'host-required' 'WP1' 'ABI134/143 request serialization, native bridge call, strict response parsing, and immutable DTO reconstruction are thin host adaptation; ticket mappings, quantity rules, reservation math, validation, stop rounding, and error semantics are computed in Rust.'
            }
            return New-Decision 'migrate-rust' 'WP1' 'Order-ticket business rules, validation, pricing, or command construction belong in Rust.'
        }
        if ($Package -eq 'org.sectorbourse.adapters.starsector.telemetry') {
            if (@('MarketDatasetRecorderV1', 'StarsectorSaveMarketDatasetDirectoryV1') -contains $ClassName) {
                return New-Decision 'host-required' 'WP1/DATA-01' 'Java only resolves the current save-scoped dataset root and persisted telemetry scope, gates on recording mode and session identity, and forwards committed handle facts to ABI158; dataset serialization, hashing, idempotency, manifest and file writes are owned by Rust.'
            }
            return New-Decision 'migrate-rust' 'WP1/DATA-01' 'Dataset recording, labeling, hashing, and export preparation are computation and data transformation that belong in Rust or an offline Rust tool.'
        }
        if ($Package -eq 'org.sectorbourse.adapters.starsector.diagnostics') {
            return New-Decision 'host-required' 'WP1/WP6' 'Host performance sampling and bounded diagnostic logging may remain Java only as observation/output plumbing.'
        }
        if ($Package -match '^org\.sectorbourse\.adapters\.starsector\.ui(\.|$)') {
            $outOfScope = @(
                'FundCommandResultUiV1', 'FundUiProvider', 'IndexLevelUiProvider',
                'StarsectorFundCommandAdapter', 'StarsectorFundUiProvider', 'StarsectorIndexLevelUiProvider'
            )
            if ($outOfScope -contains $ClassName) {
                return New-Decision 'delete-legacy' 'WP1' 'Fund and index UI/command paths are outside stock-only 1.0 and are removed rather than carried into the Rust UI contract.'
            }
            $hostUi = @(
                'ModalInputCaptureV1',
                'PlayerNumericInputDialog',
                'RetainedOverlayHostPlugin',
                'StarsectorTerminalTestTools',
                'StarsectorUiClipboardV1',
                'StarsectorUiInputDispatchV1',
                'StarsectorUiInputMapperV1',
                'StarsectorVisualDialogTransparencyV1',
                'TerminalLocalization',
                'TerminalTestToolHost',
                'TerminalUiRuntimeLog',
                'TextInputFieldPluginV1',
                'TradingCommandProvider',
                'TradingSessionProvider',
                'TradingTerminalSessionInputV1',
                'TradingTerminalSessionStateV1',
                'TradingTerminalLauncher',
                'TradingTerminalWorkstationInputV1',
                'TradingTerminalWorkstationLayoutV1',
                'TradingTerminalWorkstationPaintV1',
                'TradingTerminalWorkstationStateV1',
                'TradingWorkstationDataChainHealthV1',
                'UiPositionHitRouterV1',
                'package-info'
            )
            if ($hostUi -contains $ClassName) {
                return New-Decision 'ui-host-required' 'WP6' 'Starsector UI launch, input, clipboard, focus, hit dispatch, localization lookup, or host runtime logging is UI-host infrastructure.'
            }
            if ($ClassName -eq 'RustClosingPriceHistoryPort') {
                return New-Decision 'delete-legacy' 'WP6' 'Java provider/port interface is replaced by generated committed view-model transport.'
            }
            $uiDiagnosticExport = @(
                'TerminalAcceptanceReportV1',
                'TerminalUiDiagnosticBundle'
            )
            if ($uiDiagnosticExport -contains $ClassName) {
                return New-Decision 'host-required' 'WP1/WP6' 'Host-only diagnostic and acceptance file export; report normalization, aggregation, deduplication state, and failure codes are owned by Rust or the campaign diagnostics object.'
            }
            if ($ClassName -eq 'StarsectorCreditAmountDisplaySettings') {
                return New-Decision 'host-required' 'WP1/WP6' 'Reads merged host settings and delegates display policy resolution to Rust ABI84; normal defaults, bounds, aliases, and sanitized warnings remain authoritative there, with only a read-only compiled fallback on unavailable input.'
            }
            if ($ClassName -in @(
                    'ParticipantAttributionPanelV1',
                    'TradingTerminalDialogPlugin',
                    'TradingTerminalSessionController',
                    'TradingTerminalSessionPresenterV1',
                    'TradingTerminalWorkstationPresenterV1'
                )) {
                return New-Decision 'ui-host-required' 'WP1/WP6' 'Thin UI composition, retained view assembly, protocol calls, caches, and localized display formatting only; all trading, risk, dividend, ranking, aggregation, and projection rules live in Rust.'
            }
            if ($ClassName -eq 'RiskEventTimelineViewV1') {
                return New-Decision 'host-required' 'WP1/WP6' 'Immutable read-only DTO container populated from Rust ABI77; no local sorting, severity mapping, windowing, or business calculation.'
            }
            if ($ClassName -eq 'StarsectorCreditAmountFormatterPortV1') {
                return New-Decision 'host-required' 'WP1/WP6' 'Strict Rust protocol request serialization, native call binding, response validation, and adapter-local memoization of immutable Rust-produced display or identity strings; no local formula, ranking, hash, persistence, or business capacity policy.'
            }
            $thinRustUiProjection = @(
                'CompanyConditionNewsRowsV1',
                'StarsectorCashSellableQuantityProjectionV1',
                'StarsectorCompanyNewsProjectionV1',
                'StarsectorHoldingPriceDisplayProjectionV1',
                'StarsectorParticipantAttributionProjectionV1',
                'StarsectorParticipantDerivedTickProjectionV1',
                'StarsectorPlayerNumericInputV1',
                'StarsectorPriceChartTradeSummaryProjectionV1',
                'StarsectorRiskEventTimelineProjectionV1',
                'StarsectorStockRiskLiquidationPriceProjectionV1',
                'StarsectorTerminalAcceptanceReportProjectionV1',
                'StarsectorTerminalDisplaySettingsResolverV1'
            )
            if ($thinRustUiProjection -contains $ClassName) {
                return New-Decision 'host-required' 'WP1/WP6' 'Strict Rust ABI request serialization, native call binding, response field validation, and immutable DTO reconstruction only; all pricing, return, risk, dividend, attribution, ranking, formatting, and option-timeline rules live in Rust.'
            }
            $uiPresentationAdapters = @(
                'CompanyNewsFeedV1',
                'PlayerFacingCopyV1',
                'StarsectorMarketReturnPresentationProjectionV1'
            )
            if ($uiPresentationAdapters -contains $ClassName) {
                return New-Decision 'ui-host-required' 'WP6' 'Presentation-only Rust projection facade: local work is limited to viewport paging or enum-to-localized display copy with no business calculation or authority state.'
            }
            return New-Decision 'migrate-rust' 'WP1/WP6' 'UI provider, presenter, projection, formatting copy, diagnostic bundle, or giant terminal controller contains business/view computation that moves to Rust modules or generated view models.'
        }
        if ($Package -eq 'org.sectorbourse.adapters.starsector') {
            return New-Decision 'host-required' 'WP1' 'Adapter package marker or root host entry is retained only while it contains no business state.'
        }
    }

    return New-Decision 'UNCLASSIFIED' 'UNASSIGNED' 'requires explicit Java boundary review'
}

$productionRoots = @(
    (Join-Path $repoRoot 'src\main\java'),
    (Join-Path $repoRoot 'src\starsectorAdapter\java')
)

$files = New-Object System.Collections.Generic.List[object]
foreach ($root in $productionRoots) {
    if (-not (Test-Path -LiteralPath $root)) {
        continue
    }
    foreach ($file in Get-ChildItem -LiteralPath $root -Recurse -File -Filter '*.java') {
        $relative = Get-NormalizedRelativePath -Root $repoRoot -Path $file.FullName
        $package = Get-PackageDeclaration -Path $file.FullName
        $className = $file.BaseName
        $decision = Get-JavaBoundaryDecision -RelativePath $relative -Package $package -ClassName $className
        $lineCount = [System.IO.File]::ReadAllLines($file.FullName).Length
        $files.Add([ordered]@{
            path = $relative
            package = $package
            className = $className
            lineCount = $lineCount
            category = $decision.category
            owner = $decision.owner
            reason = $decision.reason
        })
    }
}

$orderedFiles = @($files | Sort-Object { $_.path })
$unclassified = @($orderedFiles | Where-Object { $_.category -eq 'UNCLASSIFIED' })

$categoryCounts = [ordered]@{}
foreach ($group in ($orderedFiles | Group-Object { $_.category } | Sort-Object Name)) {
    $categoryCounts[$group.Name] = $group.Count
}
$ownerCounts = [ordered]@{}
foreach ($group in ($orderedFiles | Group-Object { $_.owner } | Sort-Object Name)) {
    $ownerCounts[$group.Name] = $group.Count
}

$packages = New-Object System.Collections.Generic.List[object]
foreach ($group in ($orderedFiles | Group-Object { $_.package } | Sort-Object Name)) {
    $packageCategoryCounts = [ordered]@{}
    foreach ($categoryGroup in ($group.Group | Group-Object { $_.category } | Sort-Object Name)) {
        $packageCategoryCounts[$categoryGroup.Name] = $categoryGroup.Count
    }
    $owners = @($group.Group | ForEach-Object { $_.owner } | Sort-Object -Unique)
    $packages.Add([ordered]@{
        package = $group.Name
        files = $group.Count
        categories = $packageCategoryCounts
        owners = $owners
    })
}

$inventory = [ordered]@{}
$inventory['schemaVersion'] = 1
$inventory['scope'] = 'WP1-production-java-host-rust-boundary-inventory'
$inventory['generatedBy'] = 'tools/audit-java-boundary-inventory.ps1'
$inventory['roots'] = @(
    'src/main/java',
    'src/starsectorAdapter/java'
)
$inventory['categoryLegend'] = [ordered]@{
    'host-required' = 'Starsector/JVM/JNI/LunaLib host boundary; thin and business-free only.'
    'ui-host-required' = 'Java UI layout, painting, clipping, focus, hit dispatch, transient UI state, or resource lookup; no business computation.'
    'generated-dto-required' = 'Handwritten boundary/display DTO that must be generated from IDL or eliminated.'
    'migrate-rust' = 'Business, domain, projection, formatting, protocol, configuration, or data-transformation logic that must move to Rust.'
    'delete-legacy' = 'Obsolete authority, compatibility, persistence, protocol, port, or out-of-scope path to delete in the listed WP.'
}
$totalLines = 0
foreach ($record in $orderedFiles) {
    $totalLines += [int]$record.lineCount
}
$inventory['summary'] = [ordered]@{
    productionFiles = $orderedFiles.Count
    packageCount = $packages.Count
    unclassifiedFiles = $unclassified.Count
    totalLines = $totalLines
    categories = $categoryCounts
    owners = $ownerCounts
}
$inventory['packages'] = $packages.ToArray()
$inventory['files'] = $orderedFiles

$json = (($inventory | ConvertTo-Json -Depth 10) -replace "`r`n", "`n") + "`n"
if ($unclassified.Count -gt 0 -and -not $AllowUnclassified) {
    $details = ($unclassified | ForEach-Object { "$($_.path) [$($_.package)::$($_.className)]" }) -join "`n"
    throw "Java boundary inventory has $($unclassified.Count) unclassified production files.`n$details"
}

$currentLegacyDebt = @(Get-LegacyDebtPaths -Records @($orderedFiles))
if (Test-Path -LiteralPath $OutputPath -PathType Leaf) {
    $existingInventory = [System.IO.File]::ReadAllText(
        $OutputPath,
        [System.Text.Encoding]::UTF8
    ) | ConvertFrom-Json
    $existingLegacyDebt = @(Get-LegacyDebtPaths -Records @($existingInventory.files))
    $addedLegacyDebt = @(
        $currentLegacyDebt | Where-Object { $_ -notin $existingLegacyDebt }
    )
    if ($addedLegacyDebt.Count -gt 0) {
        # 仅允许已登记的物理拆分：分类与 owner 必须保持不变，且总行数不得高于拆分前原文件。
        $eligibleSplits = New-Object System.Collections.Generic.List[object]
        foreach ($candidatePath in $addedLegacyDebt) {
            if (-not $approvedLegacyDebtSplits.ContainsKey($candidatePath)) {
                continue
            }
            $contract = $approvedLegacyDebtSplits[$candidatePath]
            $currentTarget = @($orderedFiles | Where-Object { $_.path -eq $candidatePath })
            $currentSource = @($orderedFiles | Where-Object { $_.path -eq $contract.source })
            $previousSource = @($existingInventory.files | Where-Object { $_.path -eq $contract.source })
            if ($currentTarget.Count -ne 1 -or $currentSource.Count -ne 1 -or $previousSource.Count -ne 1) {
                continue
            }
            if (
                $currentTarget[0].category -ne $contract.category -or
                $currentSource[0].category -ne $contract.category -or
                $currentTarget[0].owner -ne $contract.owner -or
                $currentSource[0].owner -ne $contract.owner -or
                $previousSource[0].category -notin $legacyDebtCategories -or
                $previousSource[0].owner -ne $contract.owner
            ) {
                continue
            }
            if ([int]$currentSource[0].lineCount -ge [int]$previousSource[0].lineCount) {
                continue
            }
            $eligibleSplits.Add(
                [pscustomobject]@{
                    path = $candidatePath
                    source = $contract.source
                    maxScaffoldingLines = [int]$contract.maxScaffoldingLines
                    targetLines = [int]$currentTarget[0].lineCount
                    sourceLines = [int]$currentSource[0].lineCount
                    previousSourceLines = [int]$previousSource[0].lineCount
                }
            )
        }
        $approvedAddedLegacyDebt = New-Object System.Collections.Generic.List[string]
        foreach ($group in ($eligibleSplits | Group-Object source)) {
            $previousSourceLines = [int]$group.Group[0].previousSourceLines
            $combinedLines = [int]$group.Group[0].sourceLines
            foreach ($split in $group.Group) {
                $combinedLines += [int]$split.targetLines
            }
            $maxScaffoldingLines = [int]$group.Group[0].maxScaffoldingLines
            if ($combinedLines -le $previousSourceLines + $maxScaffoldingLines) {
                foreach ($split in $group.Group) {
                    $approvedAddedLegacyDebt.Add([string]$split.path)
                }
            }
        }
        $unapprovedLegacyDebt = @(
            $addedLegacyDebt | Where-Object { $_ -notin $approvedAddedLegacyDebt }
        )
        if ($unapprovedLegacyDebt.Count -gt 0) {
            $preview = ($unapprovedLegacyDebt | Select-Object -First 20) -join "`n"
            $suffix = if ($unapprovedLegacyDebt.Count -gt 20) {
                "`n... and $($unapprovedLegacyDebt.Count - 20) more"
            } else {
                ''
            }
            throw (
                "Java legacy debt cannot increase: $($unapprovedLegacyDebt.Count) unapproved new production file(s).`n" +
                "$preview$suffix`n" +
                'Put new behavior in Rust, or remove the Java path before updating the inventory.'
            )
        }
    }
}

if ($VerifyOnly) {
    if (-not (Test-Path -LiteralPath $OutputPath -PathType Leaf)) {
        $privateDocsMarkers = @(
            'design\README.md',
            'verification\current-handoff.md',
            'reference\github-reference-matrix.md'
        )
        $presentPrivateDocs = @(
            $privateDocsMarkers |
                Where-Object { Test-Path -LiteralPath (Join-Path $repoRoot "docs\$($_)") -PathType Leaf }
        )
        $isPublicDocsSnapshot =
            $presentPrivateDocs.Count -eq 0 -and
            (Test-Path -LiteralPath (Join-Path $repoRoot 'docs\README.md') -PathType Leaf) -and
            (Test-Path -LiteralPath (Join-Path $repoRoot 'docs\modding\README.md') -PathType Leaf)
        if (-not $outputPathExplicit -and $isPublicDocsSnapshot) {
            Write-Output (
                "JAVA_BOUNDARY_VERIFY=PASS mode=public files={0} packages={1} unclassified={2} legacyDebt={3} inventory=external" -f
                $orderedFiles.Count, $packages.Count, $unclassified.Count, $currentLegacyDebt.Count
            )
            exit 0
        }
        throw "Committed Java boundary inventory is missing: $OutputPath"
    }
    $existing = ([System.IO.File]::ReadAllText($OutputPath, [System.Text.Encoding]::UTF8) -replace "`r`n", "`n")
    if ($existing -ne $json) {
        throw 'Committed Java boundary inventory is stale. Re-run tools/audit-java-boundary-inventory.ps1.'
    }
    Write-Output (
        "JAVA_BOUNDARY_VERIFY=PASS files={0} packages={1} unclassified={2} legacyDebt={3}" -f
        $orderedFiles.Count, $packages.Count, $unclassified.Count, $currentLegacyDebt.Count
    )
    exit 0
}

$parent = Split-Path -Parent $OutputPath
if (-not (Test-Path -LiteralPath $parent)) {
    New-Item -ItemType Directory -Path $parent -Force | Out-Null
}
[System.IO.File]::WriteAllText($OutputPath, $json, [System.Text.UTF8Encoding]::new($false))
Write-Output (
    "JAVA_BOUNDARY_WRITE=PASS files={0} packages={1} unclassified={2} legacyDebt={3} output={4}" -f
    $orderedFiles.Count, $packages.Count, $unclassified.Count, $currentLegacyDebt.Count, $OutputPath
)
