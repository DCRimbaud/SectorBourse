[CmdletBinding()]
param(
    [string]$OutputPath = '',
    [string]$InventoryPath = '',
    [string]$Wp0Path = '',
    [switch]$VerifyOnly
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent $PSScriptRoot
$outputPathExplicit = -not [string]::IsNullOrWhiteSpace($OutputPath)
if ([string]::IsNullOrWhiteSpace($OutputPath)) {
    $OutputPath = Join-Path $repoRoot 'docs\verification\host-adapter-evidence.json'
}

$inventoryPath = $InventoryPath
if ([string]::IsNullOrWhiteSpace($inventoryPath)) {
    $inventoryPath = Join-Path $repoRoot 'docs\verification\java-boundary-inventory.json'
}
$wp0Path = $Wp0Path
if ([string]::IsNullOrWhiteSpace($wp0Path)) {
    $wp0Path = Join-Path $repoRoot 'docs\verification\wp0-baseline.json'
}
$publicDocsSnapshot =
    -not (Test-Path -LiteralPath (Join-Path $repoRoot 'docs\design\README.md') -PathType Leaf) -and
    -not (Test-Path -LiteralPath (Join-Path $repoRoot 'docs\verification\current-handoff.md') -PathType Leaf) -and
    -not (Test-Path -LiteralPath (Join-Path $repoRoot 'docs\reference\github-reference-matrix.md') -PathType Leaf) -and
    (Test-Path -LiteralPath (Join-Path $repoRoot 'docs\README.md') -PathType Leaf) -and
    (Test-Path -LiteralPath (Join-Path $repoRoot 'docs\modding\README.md') -PathType Leaf)
# 公开文档快照可以只保留由源码推导的 boundary inventory，而省略含本机游戏绝对路径的 WP0 基线。
# 缺少 WP0 基线时仍应明确报告 host evidence 为 external，而不是把缺失的本机证据伪装成通过。
if (
    $VerifyOnly -and
    -not $outputPathExplicit -and
    -not (Test-Path -LiteralPath $wp0Path -PathType Leaf) -and
    $publicDocsSnapshot
) {
    Write-Output 'HOST_ADAPTER_EVIDENCE_VERIFY=PASS mode=public evidence=external'
    exit 0
}

$inventory = Get-Content -LiteralPath $inventoryPath -Raw | ConvertFrom-Json
$wp0 = Get-Content -LiteralPath $wp0Path -Raw | ConvertFrom-Json

$versionJsonPath = Join-Path $wp0.sourceGame.root 'starsector-core\localization_version.json'
if (-not (Test-Path -LiteralPath $versionJsonPath -PathType Leaf)) {
    throw "Current game version metadata is missing: $versionJsonPath"
}
$reportedGameVersion = (Get-Content -LiteralPath $versionJsonPath -Raw -Encoding UTF8 | ConvertFrom-Json).game_version
if ($reportedGameVersion -ne $wp0.sourceGame.reportedGameVersion) {
    throw "Current game version '$reportedGameVersion' disagrees with WP0 baseline '$($wp0.sourceGame.reportedGameVersion)'."
}
foreach ($jar in $wp0.jars) {
    if (-not (Test-Path -LiteralPath $jar.path -PathType Leaf)) {
        throw "Baseline host JAR is missing: $($jar.path)"
    }
    $actualJarHash = (Get-FileHash -LiteralPath $jar.path -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actualJarHash -ne $jar.sha256.ToLowerInvariant()) {
        throw "Host JAR hash changed since WP0 baseline: $($jar.id) at $($jar.path)"
    }
}

$profiles = [ordered]@{
    'ui-entry' = [ordered]@{
        threadModel = 'Campaign/UI owner thread only; one activation opens the terminal without background work.'
        lifecycle = 'Registered by SectorBourseModPlugin, transient per activation, and immediately closed; it retains no runtime resource.'
        failureSemantics = 'Unavailable economic or campaign UI disables or hides the action; missing session or launch failure is surfaced without Java trading-state writes.'
    }
    'performance-telemetry' = [ordered]@{
        threadModel = 'Campaign main thread; sampling stays in memory and explicit report writes occur only on close or acceptance.'
        lifecycle = 'Campaign-scoped diagnostic collector owned by the active session with no business state or persistence authority.'
        failureSemantics = 'Common-file write failure never blocks terminal close; absent samples are reported as unavailable rather than zero-filled.'
    }
    'market-dataset-recorder' = [ordered]@{
        threadModel = 'Campaign owner thread; the developer-mode post-advance hook synchronously forwards the committed handle fence to ABI158.'
        lifecycle = 'Stateless thin host adapter that resolves the common path and current session identity per call; dataset serialization, manifest, idempotency and file writes are owned by Rust.'
        failureSemantics = 'Normal mode, a closed session or a late authority skips without filesystem access; path, transport or Rust failures report controlled diagnostics and never block market advance.'
    }
    'diagnostic-log' = [ordered]@{
        threadModel = 'Caller thread serializes dedupe state; logging never launches background work.'
        lifecycle = 'Campaign-scoped diagnostic switches, bounded 256-entry dedupe set and session-owned Rust incident handle; host logger calls pass through a stateless failure boundary; no business or save authority.'
        failureSemantics = 'Configuration, formatting, optional logging or incident file failures are skipped, compressed or returned as empty without blocking the game or changing financial state; isolated host logger failures increment only the current campaign counter.'
    }
    'host-log-boundary' = [ordered]@{
        threadModel = 'Campaign owner thread forwards already formatted diagnostic text and an optional failure synchronously to the caller-supplied host logger.'
        lifecycle = 'Stateless boundary with no logger, session, or business field; failure counts are written only into the campaign diagnostics instance passed by the caller.'
        failureSemantics = 'Host logger runtime, linkage, assertion, or stack-overflow failures are isolated and counted; fatal virtual-machine failures and ThreadDeath still propagate, and logging never changes financial state.'
    }
    'rust-projection-adapter' = [ordered]@{
        threadModel = 'Campaign owner thread; deterministic request/response and production public-signal adapters spawn no workers.'
        lifecycle = 'Stateless or process-scoped adapter with no independent business state; Rust owns event merge, override, ordering, hashes, and signal formulas.'
        failureSemantics = 'Unavailable persisted public events may skip only that source while managed/economy facts continue with explicit degraded status; malformed protocol, invalid result, or Rust rejection fails closed without a Java formula fallback.'
    }
    'economy-observation-assembly' = [ordered]@{
        threadModel = 'Campaign owner thread; synchronous host capture and stateless ABI138 request/response with no workers.'
        lifecycle = 'Call-scoped protocol adapter with no independent business state; Rust owns income/upkeep selection, allocation, commodity projection, classification, coverage, company-day initialization, shutdown evidence gating, and canonical hashes.'
        failureSemantics = 'Unknown, duplicate, missing, or malformed fields and Rust or domain rejection fail closed without a Java fallback formula or partial response.'
    }
    'industry-evidence-source-registry' = [ordered]@{
        threadModel = 'Campaign owner thread registers and resolves read-only disruption evidence providers synchronously; CopyOnWriteArrayList publishes registration changes without workers.'
        lifecycle = 'Process-scoped registrations live only for each idempotent close handle and retain no game objects, business evidence, ledger, or persistence state.'
        failureSemantics = 'Duplicate or invalid source ids reject at registration; provider null or exception becomes an UNAVAILABLE raw candidate, while Rust ABI138 rejects malformed or duplicate sources and owns conflict merge and fail-closed output.'
    }
    'bootstrap-request-encoding' = [ordered]@{
        threadModel = 'Campaign owner thread; one synchronous fresh-session observation and ABI126/138 bootstrap request encoding with no workers.'
        lifecycle = 'Static per-campaign helper that reads only live host objects for the call, returns the request plan and host day-open source, and retains no native handle or second business state.'
        failureSemantics = 'Missing wallet game day, incomplete company-day initialization, malformed native payload, or Rust rejection fails closed; Rust owns classification, initialization, eligibility, fallback, ordering, and hashes.'
    }
    'market-clock-script' = [ordered]@{
        threadModel = 'Campaign main thread EveryFrameScript; each frame performs a bounded clock read and catch-up.'
        lifecycle = 'Registered for the active campaign, reads only a bound live runtime, and never writes to a closed or unbound runtime.'
        failureSemantics = 'Callback failures stop the current frame and log once; the script never falls back to an older tick.'
    }
    'market-day-open-source' = [ordered]@{
        threadModel = 'Campaign main thread; one-shot read of live economy observations into an immutable next-day market package.'
        lifecycle = 'Per-open-call builder; it neither retains game objects nor mutates runtime or economy state.'
        failureSemantics = 'Missing or duplicate quotes fail closed; the result must cover every requested lane with one generation.'
    }
    'native-jni-bridge' = [ordered]@{
        threadModel = 'Live handle operations are restricted to their owner thread; JNI values cross only as bounded transport or value JSON.'
        lifecycle = 'Rust DLL binding is process-scoped; Java never retains raw native pointers and live handles are explicitly closed.'
        failureSemantics = 'Load, symbol, ABI, fence, or native failures return explicit failures; only controlled scratch-buffer growth may retry once.'
    }
    'native-runtime-loader' = [ordered]@{
        threadModel = 'Application load/main thread resolves and probes the packaged Rust DLL.'
        lifecycle = 'Process-scoped loader with no business state; it searches only the current Mod packaged Windows x64 artifact.'
        failureSemantics = 'Path, platform, or ABI mismatch returns explicit unavailable and never loads an arbitrary fallback candidate.'
    }
    'runtime-persistence' = [ordered]@{
        threadModel = 'The constructor captures the current campaign main thread; fresh bootstrap, restore, export, and save reject calls from any other thread.'
        lifecycle = 'Binds the exact Starsector single-key store for one campaign and creates no second runtime: ABI114 creates a new handle, ABI121 atomically restores the single sector_bourse.save value, and ABI120 exports before writing only that key.'
        failureSemantics = 'Missing store, rejected load, malformed or mismatched export metadata, native failure, or storage rejection returns an explicit failure and never publishes a half-restored handle or overwrites the prior snapshot.'
    }
    'single-key-snapshot-store' = [ordered]@{
        threadModel = 'The constructor captures the campaign main thread and the exact persistent-data Map reference; load and save fail closed on another thread or when SectorAPI no longer returns that same Map identity.'
        lifecycle = 'Campaign-scoped physical adapter for only the sector_bourse.save key; replacing the sector persistent-data Map requires a new store instance.'
        failureSemantics = 'Map access exceptions, non-String stored values, null text, or changed map identity return stable diagnostics without parsing, repairing, rolling back, or writing any secondary key.'
    }
    'economy-scan-adapter' = [ordered]@{
        threadModel = 'Campaign main thread; read-only public EconomyAPI scan with no worker thread.'
        lifecycle = 'Ephemeral scanner that converts live observations to immutable request values and retains no MarketAPI references.'
        failureSemantics = 'Any unverifiable catalog, market, clock, price, or identity input rejects the whole batch; empty or partial data never masquerades as complete.'
    }
    'rust-port-delegation' = [ordered]@{
        threadModel = 'Campaign owner thread; delegates synchronized request/response work to an injected Rust port or value call.'
        lifecycle = 'Stateless or composition-scoped adapter; it owns no definition, handle, or business state beyond the injected port.'
        failureSemantics = 'Unbound port, empty reference, bridge failure, or protocol error fails closed without committing partial definitions.'
    }
    'campaign-event-journal' = [ordered]@{
        threadModel = 'Campaign main thread callback only.'
        lifecycle = 'Transient campaign journal listener; read/load rebinds it through the owning registration path.'
        failureSemantics = 'Unbound journal, null objects, or a single unreadable callback field drops that callback without blocking the game thread.'
    }
    'rust-campaign-event-journal' = [ordered]@{
        threadModel = 'Campaign owner thread only; every record or window read resolves the active Rust authority synchronously.'
        lifecycle = 'Campaign-scoped thin port with only a closed flag; all durable facts, deduplication, windows, and hashes live in Rust, and close blocks late callbacks.'
        failureSemantics = 'Closed, unbound, mismatched-day, or mismatched-source-hash calls fail closed or return no events without writing local business state.'
    }
    'campaign-listener-lifecycle' = [ordered]@{
        threadModel = 'Campaign main thread registry operations only.'
        lifecycle = 'Ensures one class-identified listener and rebinds the transient journal after load or F8 reload; no game object references are retained.'
        failureSemantics = 'Registry read/add/remove failure propagates to the adapter, which logs a short diagnostic and continues without a listener.'
    }
    'commodity-observation' = [ordered]@{
        threadModel = 'Campaign main thread when reading the public market/commodity objects.'
        lifecycle = 'Converts one live observation into an immutable DTO and retains no game objects; output may be read cross-thread.'
        failureSemantics = 'An unreadable primary commodity field is skipped by the caller; an isolated cross-market price failure remains an explicit empty OptionalLong.'
    }
    'economy-observer' = [ordered]@{
        threadModel = 'Campaign main thread reads markets, industries, commodities, factions, and source mods.'
        lifecycle = 'Produces one immutable economy snapshot without retaining game references or mutating the economy.'
        failureSemantics = 'Unavailable or invalid observations are surfaced to the caller; the adapter never fabricates missing values or mutates economy state.'
    }
    'market-condition-observer' = [ordered]@{
        threadModel = 'Campaign main thread reads public market-condition getters and returns immutable observations.'
        lifecycle = 'Ephemeral pass-through projection with no retained game objects or persistence state.'
        failureSemantics = 'An unreadable condition is skipped and does not fabricate missing fields or block the remaining market snapshot.'
    }
    'campaign-event-observer' = [ordered]@{
        threadModel = 'Campaign main thread reads ongoing public campaign events and their structured getters.'
        lifecycle = 'Ephemeral observation scan that copies raw fields into immutable values; it retains no plugin references or signal state.'
        failureSemantics = 'Unavailable event manager or an unreadable event yields the remaining observations without inventing event facts.'
    }
    'host-observation-container' = [ordered]@{
        threadModel = 'Campaign main thread capture or caller-thread read-only value normalization; no background work.'
        lifecycle = 'Immutable host observation container or capture helper retaining no game API objects, handles, or persistence state.'
        failureSemantics = 'Missing or invalid captured fields fail closed or remain explicit OptionalLong empty; canonical hashes, classification, aggregation, and trading rules are owned by Rust.'
    }
    'runtime-host-boundary' = [ordered]@{
        threadModel = 'Campaign owner thread for live handle calls; immutable DTO containers may be read cross-thread.'
        lifecycle = 'Owner-thread handle adapter, error contract, read port, or immutable session DTO boundary; closes with the campaign session and retains no second authority.'
        failureSemantics = 'Missing handle, closed state, malformed wire, or native error fails closed; all fund, commodity, market, order, and ledger rules are owned by Rust.'
    }
    'disruption-evidence-interface' = [ordered]@{
        threadModel = 'Invoked synchronously by the campaign-main-thread observation path.'
        lifecycle = 'Stateless extension contract supplied by a host adapter; implementations may not mutate industries, markets, or saves.'
        failureSemantics = 'Fields that cannot be proven return OptionalLong.empty(); implementations never substitute zero or infer values from display text.'
    }
    'wallet-observation' = [ordered]@{
        threadModel = 'Campaign main thread read-only public-getter observation.'
        lifecycle = 'Transient wallet/clock observation converted to fixed-point evidence; no setter, account synchronization, or retained game state.'
        failureSemantics = 'Non-integral credits, overflow, unreadable clock, or unreadable wallet produce explicit unavailable or invalid status.'
    }
    'stable-identity-encoding' = [ordered]@{
        threadModel = 'Caller thread; pure static identity encoding without game-object access or background work.'
        lifecycle = 'Stateless conversion with no retained objects or persistence.'
        failureSemantics = 'Blank input or an invalid bound returns null; an unavailable SHA-256 provider throws an unrecoverable runtime error.'
    }
    'plugin-owner' = [ordered]@{
        threadModel = 'Starsector campaign lifecycle thread; game API, market, save callbacks, and static bridge access remain synchronized at explicit boundaries.'
        lifecycle = 'Composition root for campaign registration, persistence facade, runtime, save bridge, terminal ability, clock, and listener lifecycle.'
        failureSemantics = 'A rejected command retains authority; transport, protocol, recovery, or publication uncertainty is surfaced and locks unsafe trading rather than pretending saved.'
    }
    'campaign-session-owner' = [ordered]@{
        threadModel = 'Starsector campaign lifecycle thread; one session object per SectorAPI is looked up through its transient ListenerManager.'
        lifecycle = 'Created on load, new campaign, or F8 reload; replacement closes the previous authority, wallet bindings, journal, diagnostics, and observation state before installing a non-serialized session.'
        failureSemantics = 'Install failure closes the partial session; closed sessions are never returned by lookup; missing or rejected bindings fail closed without retaining cross-campaign state.'
    }
    'settings-overlay' = [ordered]@{
        threadModel = 'Campaign/caller thread merges optional external settings into the shared JSON configuration read path under the current session cache lock.'
        lifecycle = 'Produces a session-owned read snapshot over the JSON base, released on session replacement, F8 reload, or close; calls without an active session stay uncached and never write save schema, ledger, or runtime state.'
        failureSemantics = 'Missing API, class-load failure, missing field, or type mismatch keeps the original JSON value and does not block game startup.'
    }
    'foreign-entry-guard' = [ordered]@{
        threadModel = 'Game/LunaLib startup path on the loading thread performs one guarded settings sweep.'
        lifecycle = 'One-shot in-memory cleanup of foreign entries incorrectly attached to sector_bourse; it edits no other mod files.'
        failureSemantics = 'Unavailable loader, linkage failure, or cleanup exception logs a warning and skips; the mod JSON fallback remains independent.'
    }
    'settings-registrar' = [ordered]@{
        threadModel = 'Application load main thread synchronously registers or idempotently refreshes the player settings surface.'
        lifecycle = 'LunaLib owns per-(modId, fieldId) entries; this adapter retains no process registration flag, and model, save schema, ledger, and runtime state are deliberately excluded.'
        failureSemantics = 'Missing or incompatible LunaLib and registration failure log only; the JSON fallback configuration continues to work.'
    }
    'wallet-host' = [ordered]@{
        threadModel = 'Bound campaign main thread for synchronized observe and exact-movement calls.'
        lifecycle = 'Campaign-scoped host wallet adapter with an in-memory action-id guard; saga persistence and accounting remain outside this host wrapper.'
        failureSemantics = 'Thread/account/quantum/limit/action conflict or post-write mismatch fails closed and never retries an unknown wallet mutation.'
    }
    'wallet-recovery-contract' = [ordered]@{
        threadModel = 'Campaign owner thread constructs immutable recovery/result DTOs; WalletHostPortV1 is invoked synchronously by the Rust-governed wallet flow.'
        lifecycle = 'Pure immutable DTO, enum, and host-port interface; retains no journal, intent store, retry loop, or wallet authority state.'
        failureSemantics = 'Unknown or conflicting host results map to explicit fail-closed outcomes; Rust owns admission, commit, recovery, and amount decisions.'
    }
    'pure-contract-enum' = [ordered]@{
        threadModel = 'Caller thread reads immutable enum constants only; no game-object access or background work.'
        lifecycle = 'Stateless constant table mirrored for Java host/UI typing and string-name mapping; retains no authority, state, or cache.'
        failureSemantics = 'Unknown persisted names remain rejected by the caller or mapped to explicit unknown values; transitions, hashes, validation, and numeric rules live in Rust.'
    }
    'bootstrap-retry-script' = [ordered]@{
        threadModel = 'Campaign main thread EveryFrameScript using monotonic real time for finite retry pacing.'
        lifecycle = 'Transient script ends on first success, exception, or 120 attempts; it does not enter a save or retain game objects.'
        failureSemantics = 'Failure logs one diagnostic and ends retries without directly modifying wallet, ledger, orders, or runtime.'
    }
    'campaign-time-mapping' = [ordered]@{
        threadModel = 'Caller thread; static mapping of campaign calendar fields without retaining or mutating game objects.'
        lifecycle = 'Stateless adapter using fixed 360-day game calendar math and no persisted clock state.'
        failureSemantics = 'Negative timestamps and null clocks map to day or tick zero; invalid tick ranges or checked arithmetic overflow throw explicitly.'
    }
    'memoized-rust-projection-adapter' = [ordered]@{
        threadModel = 'Campaign owner thread; strict Rust transport calls are synchronous and adapter-local memoization uses immutable protocol outputs only.'
        lifecycle = 'Instance-scoped memoization of display strings or derived identity lookups; it holds no business authority and never persists across sessions.'
        failureSemantics = 'Malformed protocol, failed native call, or rejected input fails closed and never substitutes a Java formula or legacy fallback.'
    }
    'ui-rust-session-adapter' = [ordered]@{
        threadModel = 'Campaign owner thread; each UI read resolves the active Rust trading session and delegates synchronously.'
        lifecycle = 'Transient per-dialog adapter with no retained runtime, account, or market objects; payment commands carry only a claim id.'
        failureSemantics = 'Missing or mismatched session, native rejection, or malformed response returns empty or an explicit rejected result without mutating local financial state.'
    }
    'display-settings-loader' = [ordered]@{
        threadModel = 'Caller thread reads the merged host settings source once per load and invokes stateless ABI84.'
        lifecycle = 'Read-only settings facade with no write-back, save state, or cross-campaign business state.'
        failureSemantics = 'Host read or native resolution failure falls back to compiled read-only UI defaults; Rust warnings are logged and valid settings are returned without Java policy recomputation.'
    }
    'ui-diagnostic-export' = [ordered]@{
        threadModel = 'Campaign owner thread; report assembly and optional common-file writes execute synchronously.'
        lifecycle = 'Transient export object or static helper; campaign diagnostics owns issue deduplication and closed-session rejection.'
        failureSemantics = 'File or native projection failure returns unavailable/false or empty path and never changes market, ledger, order, or save authority.'
    }
    'monthly-report-listener' = [ordered]@{
        threadModel = 'Campaign main thread EconomyTickListener callback; reads the bound committed snapshot and invokes the owner-thread Rust session.'
        lifecycle = 'Listener instance is campaign-scoped and stateless except for public tick-index learning and throttled real-time failure logging.'
        failureSemantics = 'Missing runtime, closed session, Rust rejection, domain conflict, or projection failure skips the host MonthlyReport write and never posts to the ledger.'
    }
    'operation-context-transport' = [ordered]@{
        threadModel = 'Live client owner thread; request context, explicit retry scope, and transport dispatch state are ThreadLocal or scoped to one client call.'
        lifecycle = 'Each live client owns one transient coordinator; the current operation context is replaced at the next owner-thread call and no business, ledger, or persistence state is retained.'
        failureSemantics = 'Malformed, missing, or mismatched response context fails closed; retries preserve operationId and increment attempt identity; Java stores no financial authority or fallback result.'
    }
    'diagnostic-incident-session' = [ordered]@{
        threadModel = 'Campaign owner thread; strict diagnostic ABI requests execute synchronously over DirectByteBuffer.'
        lifecycle = 'One session handle per Campaign; close is idempotent and permanently rejects late callbacks. No business, market, order, ledger or persistence authority is retained.'
        failureSemantics = 'Malformed response, transport failure, closed handle or disk error returns empty/false with a stable diagnostic code and never changes financial state or revives a replacement session.'
    }
    'host-path-resolver' = [ordered]@{
        threadModel = 'Caller thread reads the launch-time saves system property without spawning work.'
        lifecycle = 'No cache or mutable field; missing or invalid path fails closed as unavailable instead of guessing a directory.'
        failureSemantics = 'Absent launch property or invalid path disables incident output without blocking gameplay or substituting the process working directory.'
    }
    'rust-incident-host-adapter' = [ordered]@{
        threadModel = 'Campaign owner thread; manual export and UI failure capture execute synchronously through the session diagnostics owner.'
        lifecycle = 'No static session state or file writer; closed sessions reject late capture and manual export returns false.'
        failureSemantics = 'Disk, transport or closed-session failure returns false and never changes terminal, order, ledger, market or save state.'
    }
    'typed-protocol-wire-codec' = [ordered]@{
        threadModel = 'Caller thread; all frame buffers and fragment assemblies are call-local with no shared mutable state.'
        lifecycle = 'Stateless codec over generated FlatBuffers types; it owns no handle, session, or business state.'
        failureSemantics = 'Magic, ABI, schema, length, union, fragment metadata, digest, or UTF-8 mismatch rejects immediately without interpreting domain fields or falling back to JSON.'
    }
    'typed-protocol-frame-transport' = [ordered]@{
        threadModel = 'Owner thread of the active live handle; synchronous JNI frame exchange only.'
        lifecycle = 'Process-scoped handshake latch plus message-id counter; it retains no game objects, authority, ledger, or persistence state.'
        failureSemantics = 'Handshake mismatch, frame error, undrained response, or JNI state failure throws and never retries writes or falls back to the removed handwritten transport.'
    }
    'typed-live-client' = [ordered]@{
        threadModel = 'Each client is bound to its creating owner thread; explicit retry context is ThreadLocal and call-scoped.'
        lifecycle = 'One transient client per live handle with an idempotent close; closing rejects later calls and no financial or persistence authority is retained.'
        failureSemantics = 'JNI, handshake, error-contract, handle-binding, context, or status mismatch fails closed; retries preserve operationId and increment attempt identity.'
    }
    'typed-live-call-port' = [ordered]@{
        threadModel = 'Caller thread; the functional port performs one synchronous typed call.'
        lifecycle = 'Stateless function boundary exposing only generated request objects and validated response envelopes.'
        failureSemantics = 'Transport, context, or response validation failures propagate unchanged; the port never exposes JSON keys or a second transport fallback.'
    }
    'typed-live-invocation' = [ordered]@{
        threadModel = 'Caller thread; stateless typed invocations execute synchronously through the production frame transport.'
        lifecycle = 'Static facade with no retained handle; handle-scoped variants delegate to the owner-thread typed client.'
        failureSemantics = 'Handshake, transport, context, error-contract, or response validation failures throw stable exceptions without JSON fallback.'
    }
    'typed-live-operation-guard' = [ordered]@{
        threadModel = 'Caller thread; pure status inspection over an already validated response envelope.'
        lifecycle = 'Stateless guard with no retained response, handle, or business state.'
        failureSemantics = 'INVALID_INPUT maps to IllegalArgumentException with the Rust diagnostic code; every unexpected status fails closed.'
    }
    'typed-live-domain-adapter' = [ordered]@{
        threadModel = 'Campaign owner thread; generated typed requests and results are mapped synchronously through the owner-thread typed client.'
        lifecycle = 'One adapter per live handle with an idempotent close; all durable state and business rules remain in Rust, and the class is a B09 structural split target.'
        failureSemantics = 'Missing or mismatched handle, generation fence, thread, closed state, malformed typed value, or domain mapping error fails closed without publishing a partial response or computing a Java fallback.'
    }
    'economy-typed-wire-mapping' = [ordered]@{
        threadModel = 'Campaign owner thread; synchronous field-by-field mapping between host observation DTOs and generated typed DTOs.'
        lifecycle = 'Stateless mapper with no retained game objects, caches, hashes, or persistence state.'
        failureSemantics = 'Missing generated wire value, unknown enum, malformed shape, or Rust-returned hash mismatch fails closed without interpreting string-key trees or recomputing business formulas.'
    }
    'rust-contract-boundary' = [ordered]@{
        threadModel = 'Campaign owner thread or caller thread; synchronous ABI154-156 typed projection or pure value mapping with no background work.'
        lifecycle = 'Immutable DTO, pure enum, narrow host port, or generated-type protocol mapper; it retains no independent business authority, cache, handle, or persistence state.'
        failureSemantics = 'Unbound transport, malformed wire value, invalid range, or Rust rejection fails closed; Java maps generated fields and diagnostics without fallback formulas.'
    }
}

$profileByClass = @{
    'TradingTerminalAbility' = 'ui-entry'
    'TradingRuntimeSessionV1' = 'runtime-host-boundary'
    'LiveRuntimeClientException' = 'runtime-host-boundary'
    'LiveRuntimeErrorContractV1' = 'runtime-host-boundary'
    'RustAuthoritativeCashSessionV1' = 'runtime-host-boundary'
    'RustCashTradingReadPortV1' = 'runtime-host-boundary'
    'RustTradingAuthorityV1' = 'runtime-host-boundary'
    'RustTradingRuntimeSessionV1' = 'runtime-host-boundary'
    'RuntimePerformanceTelemetryV1' = 'performance-telemetry'
    'MarketDatasetRecorderV1' = 'market-dataset-recorder'
    'SectorBourseDiagnosticLog' = 'diagnostic-log'
    'StarsectorHostLogBoundaryV1' = 'host-log-boundary'
    'StarsectorCampaignDiagnosticsV1' = 'campaign-session-owner'
    'StarsectorCommonDiagnosticsDirectoryV1' = 'host-path-resolver'
    'StarsectorSaveMarketDatasetDirectoryV1' = 'host-path-resolver'
    'StarsectorDiagnosticIncidentSessionV1' = 'diagnostic-incident-session'
    'StarsectorIndustryDisruptionValuationPortV1' = 'rust-projection-adapter'
    'StarsectorEconomyCompanyProjectionAdapterV1' = 'rust-projection-adapter'
    'StarsectorMarketClockScript' = 'market-clock-script'
    'StarsectorMarketDayOpenSource' = 'market-day-open-source'
    'StarsectorMarketLiquidityBootstrapProjectionV1' = 'rust-projection-adapter'
    'StarsectorMonthlyDividendIncomeListenerV1' = 'monthly-report-listener'
    'StarsectorNpcEquityBootstrapClientV1' = 'rust-projection-adapter'
    'StarsectorPlayerMarketImpactProjectionV1' = 'rust-projection-adapter'
    'StarsectorPublicMarketSignalInterpreterPortV1' = 'rust-projection-adapter'
    'StarsectorPublicMarketSignalAdapter' = 'rust-projection-adapter'
    'StarsectorCampaignEventJournalV1' = 'rust-campaign-event-journal'
    'GamePublicEventObservation' = 'host-observation-container'
    'StarsectorMarketConditionObserver' = 'market-condition-observer'
    'StarsectorPublicMarketSignalObserver' = 'campaign-event-observer'
    'CashOrderTicketFactoryV1' = 'rust-projection-adapter'
    'OrderTicketQuantityProjectionV1' = 'rust-projection-adapter'
    'PriceChartAxisModelV1' = 'rust-projection-adapter'
    'PriceChartAxisScaleV1' = 'rust-projection-adapter'
    'PriceChartCalculationNativeAdapterV1' = 'rust-projection-adapter'
    'PriceChartCalculationTransportV1' = 'rust-port-delegation'
    'PriceChartEventMarkerProjectionV1' = 'rust-projection-adapter'
    'PriceChartMovingAverageV1' = 'rust-projection-adapter'
    'PriceChartOverlayProjectionV1' = 'rust-projection-adapter'
    'PriceChartPriceViewportV1' = 'rust-projection-adapter'
    'PriceChartProjectedSeriesV1' = 'rust-projection-adapter'
    'PriceChartProjectionNativeAdapterV1' = 'rust-projection-adapter'
    'PriceChartProjectionTransportV1' = 'rust-port-delegation'
    'PriceChartRenderSeriesV1' = 'rust-projection-adapter'
    'PriceChartTechnicalIndicatorsV1' = 'rust-projection-adapter'
    'PriceChartViewportPresetV1' = 'rust-projection-adapter'
    'PriceChartViewportV1' = 'rust-projection-adapter'
    'ParticipantMarketContextTypedMappingV1' = 'rust-projection-adapter'
    'ParticipantMarketBootstrapProtocolV1' = 'rust-projection-adapter'
    'ParticipantMarketBootstrapServiceV1' = 'rust-projection-adapter'
    'ParticipantMarketBootstrapTransportV1' = 'rust-port-delegation'
    'StarsectorPlayerSettingsPolicyProjectionV1' = 'rust-projection-adapter'
    'StarsectorCampaignStartConfigurationProjectionV1' = 'rust-projection-adapter'
    'StarsectorCampaignStartSettings' = 'rust-projection-adapter'
    'StarsectorWalletCreditLimitPolicyProjectionV1' = 'rust-projection-adapter'
    'StarsectorWalletCreditLimitSettings' = 'rust-projection-adapter'
    'CompanyNewsArchiveEntryV1' = 'host-observation-container'
    'CompanyNewsArchiveProtocolV1' = 'rust-port-delegation'
    'CompanyNewsArchiveSnapshotV1' = 'host-observation-container'
    'CompanyNewsArchiveTransportV1' = 'rust-port-delegation'
    'GameWalletObservation' = 'wallet-observation'
    'WalletCreditLimitPolicyV1' = 'rust-projection-adapter'
    'WalletFloatConversion' = 'wallet-observation'
    'WalletFloatConverter' = 'wallet-observation'
    'WalletObservationProtocolV1' = 'rust-port-delegation'
    'WalletObservationTransportV1' = 'rust-port-delegation'
    'WalletRecoverySnapshotV1' = 'wallet-recovery-contract'
    'WalletRecoveryStatusV1' = 'wallet-recovery-contract'
    'WalletSagaOutcome' = 'wallet-recovery-contract'
    'SectorBourseNativeBridge' = 'native-jni-bridge'
    'SectorBourseNativeRuntimeLoaderV1' = 'native-runtime-loader'
    'LiveRuntimeOperationContextV1' = 'operation-context-transport'
    'ProtocolWireFrameCodecV1' = 'typed-protocol-wire-codec'
    'LiveProtocolFrameTransportV1' = 'typed-protocol-frame-transport'
    'LiveRuntimeTypedCallV1' = 'typed-live-call-port'
    'LiveRuntimeTypedClientV1' = 'typed-live-client'
    'LiveRuntimeTypedInvocationV1' = 'typed-live-invocation'
    'LiveRuntimeTypedOperationV1' = 'typed-live-operation-guard'
    'LiveRuntimeDomainAdapterV1' = 'typed-live-domain-adapter'
    'LiveRuntimeDomainCorporateV1' = 'typed-live-domain-adapter'
    'LiveRuntimeDomainMarketV1' = 'typed-live-domain-adapter'
    'LiveRuntimeDomainOrdersV1' = 'typed-live-domain-adapter'
    'LiveRuntimeDomainReadV1' = 'typed-live-domain-adapter'
    'LiveRuntimeDomainRiskV1' = 'typed-live-domain-adapter'
    'LiveRuntimeDomainTypedMappingV1' = 'typed-live-domain-adapter'
    'StarsectorCompanyLifecycleAuthorityV1' = 'typed-live-domain-adapter'
    'CompanyLifecycleWireCodecV1' = 'rust-projection-adapter'
    'StarsectorEconomyTypedWireV1' = 'economy-typed-wire-mapping'
    'RustHostRuntimePersistenceV1' = 'runtime-persistence'
    'StarsectorSingleKeySnapshotStoreV1' = 'single-key-snapshot-store'
    'StarsectorCommodityQuoteObservationAdapterV1' = 'economy-scan-adapter'
    'StarsectorCompanyProductIndexAdapterV1' = 'rust-port-delegation'
    'StarsectorProductCatalogObservationAdapterV1' = 'economy-scan-adapter'
    'StarsectorCampaignEventJournalListenerV1' = 'campaign-event-journal'
    'StarsectorCampaignEventListenerLifecycleV1' = 'campaign-listener-lifecycle'
    'StarsectorCommodityObservationAdapterV1' = 'commodity-observation'
    'StarsectorCompanyDayObservationProjectionV1' = 'economy-observation-assembly'
    'StarsectorCompanyLifecycleObserver' = 'economy-observation-assembly'
    'StarsectorEconomyClassifierAdapter' = 'economy-observation-assembly'
    'GameObservationSourceProjectionV1' = 'economy-observation-assembly'
    'StarsectorIndustryDisruptionEvidenceRegistryV1' = 'industry-evidence-source-registry'
    'StarsectorFreshSessionBootstrap' = 'bootstrap-request-encoding'
    'StarsectorEconomyObserver' = 'economy-observer'
    'GameCommodityObservation' = 'host-observation-container'
    'GameEconomySnapshot' = 'host-observation-container'
    'GameIndustryObservation' = 'host-observation-container'
    'GameMarketConditionObservation' = 'host-observation-container'
    'GameMarketObservation' = 'host-observation-container'
    'GamePriceUpdateObservation' = 'host-observation-container'
    'GameRuntimeIdentity' = 'host-observation-container'
    'ObservationFixedPointV1' = 'host-observation-container'
    'StarsectorIndustryDisruptionEvidenceV1' = 'host-observation-container'
    'StarsectorIndustryDisruptionEvidenceProviderV1' = 'disruption-evidence-interface'
    'StarsectorPlayerWalletObserver' = 'wallet-observation'
    'StarsectorStableIdentityV1' = 'stable-identity-encoding'
    'SectorBourseModPlugin' = 'plugin-owner'
    'StarsectorCampaignSessionV1' = 'campaign-session-owner'
    'LunaSettingsBridge' = 'settings-overlay'
    'LunaSettingsForeignEntryGuardV1' = 'foreign-entry-guard'
    'LunaSettingsRegistrar' = 'settings-registrar'
    'StarsectorBootstrapRetryScript' = 'bootstrap-retry-script'
    'StarsectorCampaignTime' = 'campaign-time-mapping'
    'StarsectorCompanySettings' = 'rust-projection-adapter'
    'StarsectorMarketRuntimeSettings' = 'rust-projection-adapter'
    'StarsectorOrderSettings' = 'rust-projection-adapter'
    'StarsectorProductIndexSettings' = 'rust-projection-adapter'
    'StarsectorTerminalTradingSettings' = 'rust-projection-adapter'
    'StarsectorCommodityContractSettings' = 'rust-projection-adapter'
    'CompanyCatalogSettings' = 'rust-projection-adapter'
    'CompanyDisplayNameSettings' = 'rust-projection-adapter'
    'StockOnlyProductScopeV1' = 'rust-projection-adapter'
    'StarsectorWalletPort' = 'wallet-host'
    'CompanyConditionNewsRowsV1' = 'rust-projection-adapter'
    'StarsectorCashSellableQuantityProjectionV1' = 'rust-projection-adapter'
    'StarsectorCompanyNewsProjectionV1' = 'rust-projection-adapter'
    'StarsectorCreditAmountDisplaySettings' = 'display-settings-loader'
    'StarsectorCreditAmountFormatterPortV1' = 'memoized-rust-projection-adapter'
    'StarsectorHoldingPriceDisplayProjectionV1' = 'rust-projection-adapter'
    'StarsectorParticipantAttributionProjectionV1' = 'rust-projection-adapter'
    'StarsectorParticipantDerivedTickProjectionV1' = 'rust-projection-adapter'
    'StarsectorPlayerNumericInputV1' = 'rust-projection-adapter'
    'StarsectorPriceChartTradeSummaryProjectionV1' = 'rust-projection-adapter'
    'RiskEventTimelineViewV1' = 'rust-projection-adapter'
    'StarsectorRiskEventTimelineProjectionV1' = 'rust-projection-adapter'
    'StarsectorStockRiskLiquidationPriceProjectionV1' = 'rust-projection-adapter'
    'StarsectorTerminalAcceptanceReportProjectionV1' = 'rust-projection-adapter'
    'StarsectorTerminalDisplaySettingsResolverV1' = 'rust-projection-adapter'
    'TerminalAcceptanceReportV1' = 'ui-diagnostic-export'
    'TerminalUiDiagnosticBundle' = 'rust-incident-host-adapter'
}

$rustContractBoundaryListPath = Join-Path $repoRoot 'tools\java-rust-contract-boundaries.txt'
if (-not (Test-Path -LiteralPath $rustContractBoundaryListPath -PathType Leaf)) {
    throw "Rust contract boundary allowlist is missing: $rustContractBoundaryListPath"
}
$rustContractBoundaries = @(
    Get-Content -LiteralPath $rustContractBoundaryListPath |
        ForEach-Object { $_.Trim() } |
        Where-Object { -not [string]::IsNullOrWhiteSpace($_) -and -not $_.StartsWith('#') }
)
foreach ($qualifiedBoundary in $rustContractBoundaries) {
    $simpleName = ($qualifiedBoundary -split '\.')[-1]
    $profileByClass[$simpleName] = 'rust-contract-boundary'
}

$pureContractEnumListPath = Join-Path $repoRoot 'tools\java-pure-contract-enums.txt'
if (-not (Test-Path -LiteralPath $pureContractEnumListPath -PathType Leaf)) {
    throw "Pure contract enum allowlist is missing: $pureContractEnumListPath"
}
$pureContractEnums = @(
    Get-Content -LiteralPath $pureContractEnumListPath |
        ForEach-Object { $_.Trim() } |
        Where-Object { -not [string]::IsNullOrWhiteSpace($_) -and -not $_.StartsWith('#') }
)
foreach ($qualifiedEnum in $pureContractEnums) {
    $simpleName = ($qualifiedEnum -split '\.')[-1]
    $profileByClass[$simpleName] = 'pure-contract-enum'
}

function Get-ExternalApiKind {
    param([Parameter(Mandatory = $true)][string]$Reference)

    if ($Reference -match '^(?:com/fs/|lunalib/|org/lwjgl/|org/apache/log4j/|com/sun/jna/)') {
        return 'host'
    }
    if ($Reference -match '^org/sectorbourse/') {
        return 'internal'
    }
    return 'jdk'
}

$classPathParts = @(
    (Join-Path $repoRoot 'build\classes\java\starsectorAdapter'),
    (Join-Path $repoRoot 'build\classes\java\lunaApiStub'),
    (Join-Path $repoRoot 'build\classes\java\uiFramework'),
    (Join-Path $repoRoot 'build\classes\java\main')
)
foreach ($jar in $wp0.jars) {
    $classPathParts += $jar.path
}
$classPath = $classPathParts -join ';'

$testRoots = @(
    (Join-Path $repoRoot 'src\test\java'),
    (Join-Path $repoRoot 'src\saveProbeTest\java')
)
$testSources = @()
foreach ($root in $testRoots) {
    if (Test-Path -LiteralPath $root) {
        foreach ($file in Get-ChildItem -LiteralPath $root -Recurse -Filter '*.java') {
            $testSources += [pscustomobject]@{
                Path = ([System.IO.Path]::GetRelativePath($repoRoot, $file.FullName) -replace '\\', '/')
                Text = Get-Content -LiteralPath $file.FullName -Raw
            }
        }
    }
}

$hostEntries = @(
    $inventory.files |
        Where-Object {
            $_.category -eq 'host-required' -and
            $_.className -ne 'package-info'
        } |
        Sort-Object package, className
)
if ($hostEntries.Count -eq 0) {
    throw 'No host-required Java adapters were found.'
}
if ($profileByClass.Count -ne $hostEntries.Count) {
    throw "Host-adapter profile count is $($profileByClass.Count), expected $($hostEntries.Count)."
}

$adapters = New-Object System.Collections.Generic.List[object]
$totalCompiledClasses = 0
foreach ($entry in $hostEntries) {
    if (-not $profileByClass.ContainsKey($entry.className)) {
        throw "Missing host-adapter semantics profile for $($entry.className)."
    }
    $className = "$($entry.package).$($entry.className)"
    $relativeClass = $entry.path `
        -replace '^src/starsectorAdapter/java/', '' `
        -replace '^src/main/java/', '' `
        -replace '\.java$', '.class'
    $compiledCandidates = @(
        (Join-Path $repoRoot "build\classes\java\starsectorAdapter\$relativeClass"),
        (Join-Path $repoRoot "build\classes\java\main\$relativeClass")
    )
    $compiledPath = $compiledCandidates | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
    if ($null -eq $compiledPath) {
        throw "Compiled host adapter class is missing: $className. Run compileStarsectorAdapterJava first."
    }

    $compiledDirectory = Split-Path -Parent $compiledPath
    $simpleClassFile = "$($entry.className).class"
    $nestedPrefix = "$($entry.className)`$"
    $compiledClasses = @(
        Get-ChildItem -LiteralPath $compiledDirectory -File -Filter '*.class' |
            Where-Object {
                $_.Name -eq $simpleClassFile -or $_.Name.StartsWith($nestedPrefix)
            } |
            Sort-Object Name
    )
    if ($compiledClasses.Count -eq 0) {
        throw "No compiled classes were found for host adapter $className."
    }
    $totalCompiledClasses += $compiledClasses.Count
    $binaryNames = @($compiledClasses | ForEach-Object { "$($entry.package).$($_.BaseName)" })
    $javapLines = @(& javap -p -c -s -constants -classpath $classPath @binaryNames 2>&1)
    if ($LASTEXITCODE -ne 0) {
        throw "javap failed for $className`: $($javapLines -join [Environment]::NewLine)"
    }

    $methodRefs = New-Object System.Collections.Generic.HashSet[string]
    $fieldRefs = New-Object System.Collections.Generic.HashSet[string]
    foreach ($line in $javapLines) {
        if ($line -match '//\s+(?:Interface)?Method\s+(.+?)\s*$') {
            [void]$methodRefs.Add($Matches[1])
        } elseif ($line -match '//\s+Field\s+(.+?)\s*$') {
            [void]$fieldRefs.Add($Matches[1])
        }
    }

    $hostMethodRefs = @(
        $methodRefs |
            Where-Object { (Get-ExternalApiKind $_) -eq 'host' } |
            Sort-Object
    )
    $hostFieldRefs = @(
        $fieldRefs |
            Where-Object { (Get-ExternalApiKind $_) -eq 'host' } |
            Sort-Object
    )
    $internalMethodRefs = @(
        $methodRefs |
            Where-Object { (Get-ExternalApiKind $_) -eq 'internal' } |
            Sort-Object
    )
    $internalFieldRefs = @(
        $fieldRefs |
            Where-Object { (Get-ExternalApiKind $_) -eq 'internal' } |
            Sort-Object
    )

    $probes = @(
        $testSources |
            Where-Object { $_.Text.Contains($entry.className) } |
            ForEach-Object { $_.Path } |
            Sort-Object -Unique
    )
    $centralProbe = 'src/saveProbeTest/java/org/sectorbourse/adapters/starsector/HostAdapterOfflineEvidenceTest.java'
    if ($probes -notcontains $centralProbe) {
        $probes += $centralProbe
    }
    $profileName = $profileByClass[$entry.className]
    $profile = $profiles[$profileName]
    if ($null -eq $profile) {
        throw "Host-adapter profile is missing: $profileName."
    }
    $sourcePath = Join-Path $repoRoot ($entry.path -replace '/', '\')
    $compiledClassEvidence = @(
        $compiledClasses |
            ForEach-Object {
                [ordered]@{
                    binaryName = "$($entry.package).$($_.BaseName)"
                    sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
                }
            }
    )
    $adapters.Add([ordered]@{
        className = $className
        sourcePath = $entry.path
        sourceSha256 = (Get-FileHash -LiteralPath $sourcePath -Algorithm SHA256).Hash.ToLowerInvariant()
        owner = $entry.owner
        semanticsProfile = $profileName
        compiledClasses = $compiledClassEvidence
        hostApiMethodRefs = $hostMethodRefs
        hostApiFieldRefs = $hostFieldRefs
        internalMethodRefs = $internalMethodRefs
        internalFieldRefs = $internalFieldRefs
        offlineProbes = @($probes | Sort-Object -Unique)
    })
}

$jarEvidence = @(
    $wp0.jars | ForEach-Object {
        [ordered]@{
            id = $_.id
            path = $_.path
            sha256 = $_.sha256.ToLowerInvariant()
        }
    }
)
$document = [ordered]@{
    schemaVersion = 2
    scope = 'WP1-retained-host-adapter-evidence'
    generatedBy = 'tools/audit-host-adapter-evidence.ps1'
    gameVersion = $wp0.sourceGame.reportedGameVersion
    sourceBaseline = 'docs/verification/wp0-baseline.json'
    jarEvidence = $jarEvidence
    semanticsProfiles = $profiles
    adapters = $adapters.ToArray()
}
$json = (($document | ConvertTo-Json -Depth 12) -replace "`r`n", "`n") + "`n"

if ($VerifyOnly) {
    if (-not (Test-Path -LiteralPath $OutputPath)) {
        throw "Host adapter evidence is missing: $OutputPath"
    }
    $existing = (
        [System.IO.File]::ReadAllText($OutputPath, [System.Text.Encoding]::UTF8) -replace
        "`r`n",
        "`n"
    )
    if ($existing -ne $json) {
        throw 'Committed host adapter evidence is stale. Re-run tools/audit-host-adapter-evidence.ps1.'
    }
    Write-Output (
        "HOST_ADAPTER_EVIDENCE_VERIFY=PASS adapters={0} compiled_classes={1} profiles={2}" -f
        $adapters.Count,
        $totalCompiledClasses,
        $profiles.Count
    )
} else {
    [System.IO.File]::WriteAllText($OutputPath, $json, [System.Text.UTF8Encoding]::new($false))
    Write-Output (
        "HOST_ADAPTER_EVIDENCE_WRITE=PASS adapters={0} compiled_classes={1} profiles={2} output={3}" -f
        $adapters.Count,
        $totalCompiledClasses,
        $profiles.Count,
        $OutputPath
    )
}
