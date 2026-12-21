# 职责：在隔离临时副本中执行 WP7 有限的结构感知变异，证明基线测试通过、变异被同一
# 定向测试杀死，并在清理前验证源文件已逐字节恢复。
#
# 边界与不变量：变异目录只包含下列显式锚点，不扫描仓库、不改写主工作树、不触发全 workspace
# 或 Gradle。每个测试固定单线程、使用 --locked，并只运行一个必要包内的一个精确测试。
#
# 失败与清理语义：基线、编译、超时或清理失败一律返回非零；若测试没有明确输出
# `test result: FAILED.`，变异视为未被行为测试杀死。临时目录只在绝对路径验证其位于系统临时
# 目录下且名称前缀匹配后删除；删除失败时保留目录并报告路径供排查。

[CmdletBinding()]
param(
    [string] $CargoTargetDir = '',
    [ValidateRange(30, 600)]
    [int] $TestTimeoutSeconds = 120,
    [switch] $KeepTemporaryCopy
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Assert-PathInsideDirectory {
    param(
        [Parameter(Mandatory = $true)]
        [string] $CandidatePath,

        [Parameter(Mandatory = $true)]
        [string] $DirectoryPath
    )

    $directory = [IO.Path]::GetFullPath($DirectoryPath).TrimEnd(
        [IO.Path]::DirectorySeparatorChar,
        [IO.Path]::AltDirectorySeparatorChar
    )
    $candidate = [IO.Path]::GetFullPath($CandidatePath)
    $prefix = $directory + [IO.Path]::DirectorySeparatorChar
    if (-not $candidate.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase)) {
        throw "拒绝访问隔离目录之外的路径：$candidate"
    }
    return $candidate
}

function Assert-IsolatedRunRoot {
    param(
        [Parameter(Mandatory = $true)]
        [string] $RunRoot,

        [Parameter(Mandatory = $true)]
        [string] $TempBase
    )

    $verified = Assert-PathInsideDirectory -CandidatePath $RunRoot -DirectoryPath $TempBase
    $leaf = [IO.Path]::GetFileName($verified)
    if (-not $leaf.StartsWith('sxb-wp7-mutation-gate-', [StringComparison]::Ordinal)) {
        throw "拒绝删除不符合隔离命名的临时目录：$verified"
    }
    if (Test-Path -LiteralPath $verified) {
        $item = Get-Item -LiteralPath $verified
        if (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) {
            throw "拒绝删除重解析点临时目录：$verified"
        }
    }
    return $verified
}

function Remove-IsolatedRunRoot {
    param(
        [Parameter(Mandatory = $true)]
        [string] $RunRoot,

        [Parameter(Mandatory = $true)]
        [string] $TempBase
    )

    $verified = Assert-IsolatedRunRoot -RunRoot $RunRoot -TempBase $TempBase
    if (Test-Path -LiteralPath $verified) {
        [IO.Directory]::Delete($verified, $true)
    }
    if (Test-Path -LiteralPath $verified) {
        throw "临时目录清理后仍然存在：$verified"
    }
}

function Get-FileSha256 {
    param(
        [Parameter(Mandatory = $true)]
        [string] $Path
    )

    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Get-OccurrenceCount {
    param(
        [Parameter(Mandatory = $true)]
        [AllowEmptyString()]
        [string] $Text,

        [Parameter(Mandatory = $true)]
        [string] $Needle
    )

    if ($Needle.Length -eq 0) {
        throw '变异锚点不能为空。'
    }
    $count = 0
    $offset = 0
    while ($offset -lt $Text.Length) {
        $index = $Text.IndexOf($Needle, $offset, [StringComparison]::Ordinal)
        if ($index -lt 0) {
            break
        }
        $count += 1
        $offset = $index + $Needle.Length
    }
    return $count
}

function Convert-ToLf {
    param(
        [Parameter(Mandatory = $true)]
        [AllowEmptyString()]
        [string] $Text
    )

    return $Text.Replace("`r`n", "`n").Replace("`r", "`n")
}

function Get-TestResultLine {
    param(
        [Parameter(Mandatory = $true)]
        [AllowEmptyString()]
        [string] $Output
    )

    $lines = @(
        $Output -split "`r?`n" |
            Where-Object { $_ -match '^test result:' } |
            Select-Object -Last 1
    )
    if ($lines.Count -eq 0) {
        return ''
    }
    return $lines[-1]
}

function Test-NamedTestOutcome {
    param(
        [Parameter(Mandatory = $true)]
        [string] $Output,

        [Parameter(Mandatory = $true)]
        [string] $TestName,

        [Parameter(Mandatory = $true)]
        [ValidateSet('ok', 'FAILED')]
        [string] $Outcome
    )

    $escaped = [Regex]::Escape($TestName)
    return $Output -match ("(?m)^test {0} \.\.\. {1}\r?$" -f $escaped, [Regex]::Escape($Outcome))
}

function Stop-ProcessTree {
    param(
        [Parameter(Mandatory = $true)]
        [Diagnostics.Process] $Process
    )

    if ($Process.HasExited) {
        return
    }
    try {
        $killTree = $Process.GetType().GetMethod(
            'Kill',
            [type[]] @([bool])
        )
        if ($null -ne $killTree) {
            [void] $killTree.Invoke($Process, @($true))
        } else {
            $Process.Kill()
        }
    } catch {
        try {
            $Process.Kill()
        } catch {
            # 超时结果本身保持失败，后续 WaitForExit 负责确认进程状态。
        }
    }
    [void] $Process.WaitForExit(5000)
}

function Invoke-TargetedCargoTest {
    param(
        [Parameter(Mandatory = $true)]
        [string] $RustRoot,

        [Parameter(Mandatory = $true)]
        [string] $CargoTarget,

        [Parameter(Mandatory = $true)]
        [pscustomobject] $Mutation,

        [Parameter(Mandatory = $true)]
        [int] $TimeoutSeconds
    )

    $targetArgs = if ($Mutation.TestKind -eq 'lib') {
        '--lib'
    } else {
        "--test $($Mutation.TestTarget)"
    }
    $arguments = "test --locked --color never -p $($Mutation.Package) $targetArgs $($Mutation.TestFilter) -- --exact --test-threads=1"

    $startInfo = New-Object Diagnostics.ProcessStartInfo
    $startInfo.FileName = 'cargo'
    $startInfo.Arguments = $arguments
    $startInfo.WorkingDirectory = $RustRoot
    $startInfo.UseShellExecute = $false
    $startInfo.RedirectStandardOutput = $true
    $startInfo.RedirectStandardError = $true
    $startInfo.CreateNoWindow = $true
    $startInfo.StandardOutputEncoding = [Text.Encoding]::UTF8
    $startInfo.StandardErrorEncoding = [Text.Encoding]::UTF8
    $startInfo.EnvironmentVariables['CARGO_TARGET_DIR'] = $CargoTarget
    $startInfo.EnvironmentVariables['CARGO_TERM_COLOR'] = 'never'
    # 隔离副本与主工作树共享目标目录时必须禁用增量缓存，防止同包源码路径切换后复用错误对象。
    $startInfo.EnvironmentVariables['CARGO_INCREMENTAL'] = '0'

    $process = New-Object Diagnostics.Process
    $process.StartInfo = $startInfo
    $started = [DateTime]::UtcNow
    if (-not $process.Start()) {
        throw "无法启动 cargo：$arguments"
    }
    $stdoutTask = $process.StandardOutput.ReadToEndAsync()
    $stderrTask = $process.StandardError.ReadToEndAsync()
    $exited = $process.WaitForExit($TimeoutSeconds * 1000)
    if (-not $exited) {
        Stop-ProcessTree -Process $process
    }
    $stdout = $stdoutTask.GetAwaiter().GetResult()
    $stderr = $stderrTask.GetAwaiter().GetResult()
    $duration = [DateTime]::UtcNow - $started
    if (-not $exited) {
        return [pscustomobject] @{
            ExitCode = $null
            TimedOut = $true
            DurationSeconds = [Math]::Round($duration.TotalSeconds, 2)
            StdOut = $stdout
            StdErr = $stderr
        }
    }
    return [pscustomobject] @{
        ExitCode = $process.ExitCode
        TimedOut = $false
        DurationSeconds = [Math]::Round($duration.TotalSeconds, 2)
        StdOut = $stdout
        StdErr = $stderr
    }
}

function Write-CommandFailure {
    param(
        [Parameter(Mandatory = $true)]
        [pscustomobject] $Result
    )

    if ($Result.TimedOut) {
        Write-Output '  cargo 定向测试超时。'
    }
    if ($Result.StdOut.Length -gt 0) {
        Write-Output $Result.StdOut.TrimEnd()
    }
    if ($Result.StdErr.Length -gt 0) {
        Write-Output $Result.StdErr.TrimEnd()
    }
}

function Get-MutationCatalog {
    return @(
        [pscustomobject] @{
            Id = 'orders-fill-idempotent-replay'
            Checkpoint = '重复成交幂等重放'
            Invariant = '同一账户同一成交事务幂等键只能应用一次；重复提交必须返回 Replayed 且不改变订单。'
            Source = 'crates/sxb-orders/src/store.rs'
            Package = 'sxb-orders'
            TestKind = 'integration'
            TestTarget = 'shared_fixture'
            TestFilter = 'real_fill_snapshot_is_reproduced_from_active_base_and_replays'
            Replacement = ''
            Search = (@(
                '        if let Some(existing) ='
                '            self.fill(command.account_id(), command.transaction_idempotency_key())'
                '        {'
                '            if existing.command() != command {'
                '                return Ok(OrderResultV1::rejected('
                '                    OrderReasonCode::IdempotencyConflict,'
                '                ));'
                '            }'
                '            let Some(order) = self.order(command.account_id(), command.order_id()) else {'
                '                return Ok(OrderResultV1::rejected(OrderReasonCode::OrderNotFound));'
                '            };'
                '            return OrderResultV1::new('
                '                OrderCommandStatus::Replayed,'
                '                Some(order.clone()),'
                '                None,'
                '                None,'
                '            );'
                '        }'
            ) -join "`n")
        }
        [pscustomobject] @{
            Id = 'orders-event-reservation-balance'
            Checkpoint = '订单事件预占差额平衡'
            Invariant = '订单事件链的预占差额累计必须与当前未终态预占或终态归零精确一致。'
            Source = 'crates/sxb-orders/src/store.rs'
            Package = 'sxb-orders'
            TestKind = 'integration'
            TestTarget = 'order_codec_corruption_properties'
            TestFilter = 'restore_rejects_amount_quantity_leverage_and_cost_inconsistency'
            Replacement = '    let _ = (delta, expected_delta);'
            Search = (@(
                '    if delta != expected_delta {'
                '        return Err(invalid("order event reservation delta does not balance"));'
                '    }'
            ) -join "`n")
        }
        [pscustomobject] @{
            Id = 'ledger-snapshot-duplicate-idempotency'
            Checkpoint = '账本快照重复幂等键闭合'
            Invariant = '完整账本快照中的每个 idempotency key 必须全局唯一，恢复不得静默覆盖。'
            Source = 'crates/sxb-ledger/src/book.rs'
            Package = 'sxb-ledger'
            TestKind = 'integration'
            TestTarget = 'codec_corruption_properties'
            TestFilter = 'state_closure_regressions_reject_self_consistent_but_unrestorable_snapshots'
            Replacement = ''
            Search = (@(
                '                if restored'
                '                    .by_idempotency_key'
                '                    .contains_key(transaction.idempotency_key())'
                '                {'
                '                    return Err(LedgerError::new('
                '                        LedgerErrorCode::IdempotencyKeyConflict,'
                '                        Some("ledger snapshot contains a duplicate idempotency key".to_owned()),'
                '                    ));'
                '                }'
            ) -join "`n")
        }
        [pscustomobject] @{
            Id = 'ledger-unbalanced-transaction'
            Checkpoint = '账本借贷平衡'
            Invariant = '每笔账本交易的借方合计必须严格等于贷方合计，否则拒绝进入快照或独立 codec。'
            Source = 'crates/sxb-ledger/src/model.rs'
            Package = 'sxb-ledger'
            TestKind = 'integration'
            TestTarget = 'codec_corruption_properties'
            TestFilter = 'semantic_reference_amount_quantity_hash_and_fence_corruption_fail_closed'
            Replacement = '    let _ = (debit, credit);'
            Search = (@(
                '    if debit != credit {'
                '        return Err(LedgerError::new('
                '            LedgerErrorCode::UnbalancedTransaction,'
                '            Some("debit and credit totals differ".to_owned()),'
                '        ));'
                '    }'
            ) -join "`n")
        }
        [pscustomobject] @{
            Id = 'snapshot-manifest-readback-fence'
            Checkpoint = '快照 manifest 回读提交栅栏'
            Invariant = 'manifest 写入后只有稳定回读与新字节精确一致才算提交；任意其他值必须回滚或恢复锁。'
            Source = 'crates/sxb-snapshot-vnext/src/repository.rs'
            Package = 'sxb-snapshot-vnext'
            TestKind = 'integration'
            TestTarget = 'snapshot_contract'
            TestFilter = 'manifest_readback_fault_rolls_back_to_old_snapshot'
            Replacement = '        Ok(Some(_)) => return Ok(()),'
            Search = '        Ok(Some(observed)) if observed.as_slice() == new_bytes => return Ok(()),'
        }
        [pscustomobject] @{
            Id = 'wallet-host-effect-single-dispatch'
            Checkpoint = '钱包宿主动作单次请求'
            Invariant = '同一冻结候选的宿主动作只能从 PENDING 发出一次；已进入 REQUESTED 后重复调用必须拒绝且不得生成第二个 dispatch。'
            Source = 'crates/sxb-application/src/wallet_effect_spine.rs'
            Package = 'sxb-application'
            TestKind = 'integration'
            TestTarget = 'wallet_effect_spine'
            TestFilter = 'wallet_effect_spine_host_and_compensation_dispatch_are_single_use'
            Replacement = '            WalletEffectStateV1::Requested => Ok(self.effect.dispatch()),'
            Search = (@(
                '            WalletEffectStateV1::Requested => Err(WalletEffectErrorV1::new('
                '                WalletEffectErrorCodeV1::HostEffectAlreadyRequested,'
                '                "host effect has already been requested for this attempt",'
                '            )),'
            ) -join "`n")
        }
        [pscustomobject] @{
            Id = 'wallet-compensation-single-dispatch'
            Checkpoint = '钱包显式补偿单次请求'
            Invariant = '同一 attempt 只能显式请求一次补偿；已请求后再次调用必须返回 CompensationAlreadyRequested，不得生成第二个补偿动作。'
            Source = 'crates/sxb-application/src/wallet_effect_spine.rs'
            Package = 'sxb-application'
            TestKind = 'integration'
            TestTarget = 'wallet_effect_spine'
            TestFilter = 'wallet_effect_spine_host_and_compensation_dispatch_are_single_use'
            Replacement = (@(
                '        match self.state {'
                '            WalletEffectStateV1::Confirmed'
                '            | WalletEffectStateV1::RecoveryRequired'
                '            | WalletEffectStateV1::CompensationRequested => {'
            ) -join "`n")
            Search = (@(
                '        if self.compensation_requested {'
                '            return Err(WalletEffectErrorV1::new('
                '                WalletEffectErrorCodeV1::CompensationAlreadyRequested,'
                '                "compensation has already been requested for this attempt",'
                '            ));'
                '        }'
                '        match self.state {'
                '            WalletEffectStateV1::Confirmed | WalletEffectStateV1::RecoveryRequired => {'
            ) -join "`n")
        }
        [pscustomobject] @{
            Id = 'wallet-unrequested-compensation-recovery-lock'
            Checkpoint = '矛盾补偿回调恢复锁'
            Invariant = '恢复锁收到 Compensated 回调前必须先显式请求补偿；未请求时只能拒绝并保留候选，不得伪造终态。'
            Source = 'crates/sxb-application/src/wallet_effect_spine.rs'
            Package = 'sxb-application'
            TestKind = 'integration'
            TestTarget = 'wallet_effect_spine'
            TestFilter = 'wallet_effect_spine_unrequested_compensated_callback_requires_explicit_compensation'
            Replacement = '            let _ = self.compensation_requested;'
            Search = (@(
                '            if !self.compensation_requested {'
                '                return Err(WalletEffectErrorV1::new('
                '                    WalletEffectErrorCodeV1::ContradictoryCallback,'
                '                    "compensated callback requires an explicit compensation request",'
                '                ));'
                '            }'
            ) -join "`n")
        }
        [pscustomobject] @{
            Id = 'monthly-dividend-direction-amount-total-closure'
            Checkpoint = '月度股息候选方向金额总计闭合'
            Invariant = '冻结候选逐行方向与金额必须与投影行一致，且收入、应付和净额总计必须与逐行累计严格闭合。'
            Source = 'crates/sxb-application/src/monthly_dividend_wallet_candidates.rs'
            Package = 'sxb-application'
            TestKind = 'integration'
            TestTarget = 'monthly_dividend_wallet_candidates'
            TestFilter = 'monthly_dividend_fixed_seed_batches_close_direction_amount_and_totals'
            Replacement = '    let _ = (total_income, total_upkeep, net);'
            Search = (@(
                '    if projection.total_income_minor_units != total_income.minor_units()'
                '        || projection.total_upkeep_minor_units != total_upkeep.minor_units()'
                '        || projection.net_minor_units != net.minor_units()'
                '    {'
                '        return Err(MonthlyDividendWalletCandidateErrorV1::InconsistentTotals);'
                '    }'
            ) -join "`n")
        }
        [pscustomobject] @{
            Id = 'monthly-dividend-identity-domain'
            Checkpoint = '月度股息候选账户周期标的身份域'
            Invariant = '月报分红候选稳定身份必须同时绑定账户、月度周期与标的；任一坐标变化都不得复用同一 businessKey 或幂等 token。'
            Source = 'crates/sxb-application/src/wallet_effect_spine.rs'
            Package = 'sxb-application'
            TestKind = 'integration'
            TestTarget = 'wallet_effect_candidates'
            TestFilter = 'monthly_report_candidate_identity_binds_account_period_and_instrument'
            Replacement = '                &[account_id.clone(), period_key, { let _ = instrument_id; account_id.clone() }],'
            Search = '                &[account_id.clone(), period_key, instrument_id],'
        }
        [pscustomobject] @{
            Id = 'market-fill-tick-cursor-monotonic'
            Checkpoint = '高密度成交 tick 游标单调推进'
            Invariant = '同一 tick 的多笔成交必须把 lane 的 tickCursor 推进到已消费 tick 之后；否则高密度成交会破坏流动性日状态闭包。'
            Source = 'crates/sxb-market/src/market_lane_state.rs'
            Package = 'sxb-sim'
            TestKind = 'integration'
            TestTarget = 'domain_long_run_oracle'
            TestFilter = 'fixed_seed_event_flood_keeps_dense_lifecycle_and_bounded_state_closed'
            Replacement = (@(
                '    let next_cursor = before_day.tick_cursor().min('
                '        before_budget_tick'
                '            .checked_add(1)'
                '            .ok_or_else(|| overflow("fill tick cursor"))?,'
                '    );'
            ) -join "`n")
            Search = (@(
                '    let next_cursor = before_day.tick_cursor().max('
                '        before_budget_tick'
                '            .checked_add(1)'
                '            .ok_or_else(|| overflow("fill tick cursor"))?,'
                '    );'
            ) -join "`n")
        }
        [pscustomobject] @{
            Id = 'company-lifecycle-blockers-persisted-order'
            Checkpoint = '公司生命周期 blocker 持久化名稳定排序'
            Invariant = '公司生命周期状态的 blockers 必须按 persisted_name 稳定排序，确保规范编码、状态哈希和快照恢复顺序唯一。'
            Source = 'crates/sxb-corporate/src/lib.rs'
            Package = 'sxb-corporate'
            TestKind = 'lib'
            TestTarget = 'lib'
            TestFilter = 'tests::lifecycle_blockers_sort_by_persisted_name'
            Replacement = '        blockers.sort_by(|left, right| right.persisted_name().cmp(left.persisted_name()));'
            Search = '        blockers.sort_by(|left, right| left.persisted_name().cmp(right.persisted_name()));'
        }
    )
}

$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$sourceRustRoot = Join-Path $repoRoot 'sector_bourse\rust'
if (-not (Test-Path -LiteralPath (Join-Path $sourceRustRoot 'Cargo.toml') -PathType Leaf)) {
    throw "缺少 Rust workspace：$sourceRustRoot"
}
if (-not (Test-Path -LiteralPath (Join-Path $sourceRustRoot 'Cargo.lock') -PathType Leaf)) {
    throw "缺少锁定依赖清单：$sourceRustRoot"
}

$tempBase = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())
$runRootCandidate = Join-Path $tempBase ("sxb-wp7-mutation-gate-" + [Guid]::NewGuid().ToString('N'))
$runRoot = Assert-IsolatedRunRoot -RunRoot $runRootCandidate -TempBase $tempBase
$tempRustRoot = Join-Path $runRoot 'repo\sector_bourse\rust'
$catalog = @(Get-MutationCatalog)

$requestedTarget = if ($CargoTargetDir.Length -gt 0) {
    $CargoTargetDir
} elseif ($env:CARGO_TARGET_DIR) {
    $env:CARGO_TARGET_DIR
} else {
    ''
}
if ($requestedTarget.Length -eq 0) {
    $cargoTarget = Join-Path $runRoot 'cargo-target'
} else {
    if (-not [IO.Path]::IsPathRooted($requestedTarget)) {
        $requestedTarget = Join-Path $repoRoot $requestedTarget
    }
    $cargoTarget = [IO.Path]::GetFullPath($requestedTarget)
}

$initialMainHashes = @{}
foreach ($relativeSource in @($catalog.Source | Sort-Object -Unique)) {
    $mainFile = Assert-PathInsideDirectory `
        -CandidatePath (Join-Path $sourceRustRoot $relativeSource) `
        -DirectoryPath $sourceRustRoot
    if (-not (Test-Path -LiteralPath $mainFile -PathType Leaf)) {
        throw "缺少变异目标源文件：$mainFile"
    }
    $initialMainHashes[$relativeSource] = Get-FileSha256 -Path $mainFile
}

$results = New-Object 'System.Collections.Generic.List[object]'
$gateFailure = $null
$cleanupFailure = $null

try {
    [void] (New-Item -ItemType Directory -Path $runRoot)
    $copyParent = Split-Path -Parent $tempRustRoot
    [void] (New-Item -ItemType Directory -Path $copyParent -Force)
    Copy-Item -LiteralPath $sourceRustRoot -Destination $tempRustRoot -Recurse

    Write-Output "[隔离副本] $tempRustRoot"
    Write-Output "[Cargo 目标目录] $cargoTarget"
    Write-Output "[变异数量] $($catalog.Count)（有限显式目录）"

    foreach ($mutation in $catalog) {
        $tempFile = Assert-PathInsideDirectory `
            -CandidatePath (Join-Path $tempRustRoot $mutation.Source) `
            -DirectoryPath $tempRustRoot
        if ((Get-FileSha256 -Path $tempFile) -ne $initialMainHashes[$mutation.Source]) {
            throw "隔离副本源文件与主工作树不一致：$($mutation.Source)"
        }

        $baseline = Invoke-TargetedCargoTest `
            -RustRoot $tempRustRoot `
            -CargoTarget $cargoTarget `
            -Mutation $mutation `
            -TimeoutSeconds $TestTimeoutSeconds
        $baselineResultLine = Get-TestResultLine -Output $baseline.StdOut
        $baselinePassed =
            (-not $baseline.TimedOut) -and
            ($baseline.ExitCode -eq 0) -and
            (Test-NamedTestOutcome -Output $baseline.StdOut -TestName $mutation.TestFilter -Outcome 'ok') -and
            ($baseline.StdOut -match '(?m)^test result: ok\. 1 passed; 0 failed;')
        if (-not $baselinePassed) {
            Write-Output "[基线失败] $($mutation.Id)"
            Write-CommandFailure -Result $baseline
            throw "变异 $($mutation.Id) 的基线测试未通过。"
        }
        Write-Output "[基线通过] $($mutation.Id) | $baselineResultLine | $($baseline.DurationSeconds)s"
    }

    foreach ($mutation in $catalog) {
        $tempFile = Assert-PathInsideDirectory `
            -CandidatePath (Join-Path $tempRustRoot $mutation.Source) `
            -DirectoryPath $tempRustRoot
        $originalBytes = [IO.File]::ReadAllBytes($tempFile)
        $originalHash = Get-FileSha256 -Path $tempFile
        if ($originalHash -ne $initialMainHashes[$mutation.Source]) {
            throw "变异前源文件不是干净版本：$($mutation.Source)"
        }

        $search = Convert-ToLf -Text $mutation.Search
        $replacement = Convert-ToLf -Text $mutation.Replacement
        $mutationApplied = $false
        $observed = $null
        $mutationFailure = $null
        $restoreOk = $false

        try {
            $originalText = [Text.Encoding]::UTF8.GetString($originalBytes)
            $originalUsesCrlf = $originalText.Contains("`r`n")
            $normalizedText = Convert-ToLf -Text $originalText
            $occurrences = Get-OccurrenceCount -Text $normalizedText -Needle $search
            if ($occurrences -ne 1) {
                throw "变异锚点必须唯一命中，实际 $occurrences 次：$($mutation.Id)"
            }
            $mutatedText = $normalizedText.Replace($search, $replacement)
            if ($originalUsesCrlf) {
                $mutatedText = $mutatedText.Replace("`n", "`r`n")
            }
            $utf8NoBom = New-Object Text.UTF8Encoding($false)
            [IO.File]::WriteAllText($tempFile, $mutatedText, $utf8NoBom)
            if ((Get-FileSha256 -Path $tempFile) -eq $originalHash) {
                throw "变异没有改变源文件：$($mutation.Id)"
            }
            $mutationApplied = $true

            $observed = Invoke-TargetedCargoTest `
                -RustRoot $tempRustRoot `
                -CargoTarget $cargoTarget `
                -Mutation $mutation `
                -TimeoutSeconds $TestTimeoutSeconds
        } catch {
            $mutationFailure = $_
        } finally {
            [IO.File]::WriteAllBytes($tempFile, $originalBytes)
            $restoredHash = Get-FileSha256 -Path $tempFile
            $mainFile = Assert-PathInsideDirectory `
                -CandidatePath (Join-Path $sourceRustRoot $mutation.Source) `
                -DirectoryPath $sourceRustRoot
            $mainHash = Get-FileSha256 -Path $mainFile
            $restoreOk =
                ($restoredHash -eq $originalHash) -and
                ($mainHash -eq $initialMainHashes[$mutation.Source])
        }

        if ($null -ne $mutationFailure) {
            throw $mutationFailure
        }
        if (-not $restoreOk) {
            throw "变异后源文件恢复或主工作树不变性校验失败：$($mutation.Id)"
        }

        $restoredBaseline = Invoke-TargetedCargoTest `
            -RustRoot $tempRustRoot `
            -CargoTarget $cargoTarget `
            -Mutation $mutation `
            -TimeoutSeconds $TestTimeoutSeconds
        $restoredResultLine = Get-TestResultLine -Output $restoredBaseline.StdOut
        $restoredPassed =
            (-not $restoredBaseline.TimedOut) -and
            ($restoredBaseline.ExitCode -eq 0) -and
            (Test-NamedTestOutcome -Output $restoredBaseline.StdOut -TestName $mutation.TestFilter -Outcome 'ok') -and
            ($restoredBaseline.StdOut -match '(?m)^test result: ok\. 1 passed; 0 failed;')
        if (-not $restoredPassed) {
            Write-Output "[恢复后复验失败] $($mutation.Id)"
            Write-CommandFailure -Result $restoredBaseline
            throw "变异 $($mutation.Id) 的源文件恢复后基线测试未通过。"
        }

        $observedResultLine = Get-TestResultLine -Output $observed.StdOut
        $namedFailure =
            Test-NamedTestOutcome `
                -Output $observed.StdOut `
                -TestName $mutation.TestFilter `
                -Outcome 'FAILED'
        $testResultFailed = $observed.StdOut -match '(?m)^test result: FAILED\.'
        $killed =
            (-not $observed.TimedOut) -and
            ($observed.ExitCode -ne 0) -and
            $namedFailure -and
            $testResultFailed

        if (-not $killed) {
            Write-Output "[变异未杀死] $($mutation.Id) | $($mutation.Checkpoint)"
            if ($observed.ExitCode -eq 0) {
                Write-Output '  定向测试仍然通过，变异等价或断言缺失。'
            } elseif (-not $testResultFailed) {
                Write-Output '  定向测试未运行到测试结果，视为编译失败或无效变异。'
            }
            Write-CommandFailure -Result $observed
        } else {
            Write-Output "[变异杀死] $($mutation.Id) | $($mutation.Checkpoint) | $observedResultLine | $($observed.DurationSeconds)s"
        }
        Write-Output "[恢复干净] $($mutation.Id) | source_sha256=$($originalHash.Substring(0, 12)) | restored_test=PASS | main_unchanged=PASS | $restoredResultLine"

        $results.Add([pscustomobject] @{
            Id = $mutation.Id
            Checkpoint = $mutation.Checkpoint
            Invariant = $mutation.Invariant
            Test = "$($mutation.Package)/$($mutation.TestTarget)::$($mutation.TestFilter)"
            Baseline = 'PASS'
            MutatedTest = if ($killed) { 'FAIL' } elseif ($observed.ExitCode -eq 0) { 'SURVIVED' } else { 'INVALID' }
            Restore = 'PASS_CLEAN'
            Passed = $killed
        })
    }

    foreach ($relativeSource in $initialMainHashes.Keys) {
        $mainFile = Assert-PathInsideDirectory `
            -CandidatePath (Join-Path $sourceRustRoot $relativeSource) `
            -DirectoryPath $sourceRustRoot
        if ((Get-FileSha256 -Path $mainFile) -ne $initialMainHashes[$relativeSource]) {
            throw "主工作树源文件被意外修改：$relativeSource"
        }
    }
} catch {
    $gateFailure = $_
} finally {
    if ($KeepTemporaryCopy) {
        Write-Output "[保留临时副本] $runRoot"
    } else {
        try {
            Remove-IsolatedRunRoot -RunRoot $runRoot -TempBase $tempBase
            Write-Output "[临时目录清理] PASS | $runRoot"
        } catch {
            $cleanupFailure = $_
            Write-Output "[临时目录清理] FAIL | 已保留 $runRoot | $($_.Exception.Message)"
        }
    }
}

if ($null -ne $gateFailure) {
    throw $gateFailure
}
if ($null -ne $cleanupFailure) {
    throw $cleanupFailure
}

$failedResults = @($results | Where-Object { -not $_.Passed })
if ($results.Count -ne $catalog.Count -or $failedResults.Count -ne 0) {
    throw "WP7 变异门禁失败：要求 $($catalog.Count) 个变异全部被定向测试杀死，实际通过 $($results.Count - $failedResults.Count) 个。"
}

Write-Output "[汇总] $($results.Count)/$($catalog.Count) 个变异均为 基线 PASS -> 变异后 FAIL -> 恢复后 PASS -> CLEAN。"
