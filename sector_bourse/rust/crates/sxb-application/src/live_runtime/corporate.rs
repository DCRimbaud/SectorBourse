//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/live_runtime/corporate.rs
//! Crate：sxb-application
//!
//! 职责：
//!   分红、基金结算与公司终止公司行动。
//!
//! 边界与不变量：
//!   仅通过 LiveCashStockRuntimeV1 的单一事务 facade 调用；方法在同一候选状态上校验并提交，
//!   失败不得留下半状态，公开类型与序列化格式由父模块统一维护。
//!
//! 最近修改：2026-12-24
//! SXB-RUST-FILE-HEADER:END

use super::*;

impl LiveCashStockRuntimeV1 {
    /// 原子提交基金结算账本交易并回报基金订单已结算。
    ///
    /// 账本和基金 owner 先分别在候选上完成校验；只有账本交易、份额/现金分录和
    /// `MARK_SETTLED` 全部成功后才同时发布两个候选。任一侧失败时两个 owner 都保持调用前状态，
    /// 不允许出现“现金和份额已记、订单仍待结算”的半提交。
    pub fn settle_fund_order(
        &mut self,
        funds: &mut FundRuntimeOwnerV1,
        intent: &FundSettlementIntentV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<CommitResult, LiveRuntimeError> {
        self.require_account(intent.account_id())?;
        let plan = fund_settlement_transaction(intent)
            .map_err(|error| failure(LiveRuntimeErrorCode::LedgerRejected, error.to_string()))?;
        let mut runtime_candidate = self.clone();
        let mut fund_candidate = funds.clone();
        let ledger_result = runtime_candidate.commit_fund_settlement_plan(&plan, market)?;
        let ledger_transaction_id = plan.transaction().transaction_id().to_owned();
        fund_candidate
            .acknowledge_settlement(intent.order_id(), ledger_transaction_id)
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    format!("fund order settlement acknowledgement failed: {error}"),
                )
            })?;
        runtime_candidate.validate_state_with_market(market)?;
        *self = runtime_candidate;
        *funds = fund_candidate;
        Ok(ledger_result)
    }
    /// 原子结算一条当前分红支付批次项。
    ///
    /// 先克隆 runtime 和分红 owner，账本交易只在 runtime 候选上提交；随后使用实际账本
    /// transaction id 在分红候选上记录完整支付回执。任何一步失败都不发布任一候选。
    pub fn settle_dividend_payment(
        &mut self,
        dividends: &mut DividendRuntimeOwnerV1,
        item: &DividendPaymentItemV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<CommitResult, LiveRuntimeError> {
        self.require_account(item.account_id())?;
        if dividends
            .service_day()
            .is_none_or(|service_day| service_day < market.day_id())
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "dividend runtime service day must not trail the live runtime day",
            ));
        }
        let claim = dividends.registry().claim(item.claim_id()).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "dividend payment item references an unknown claim",
            )
        })?;
        let action = dividends
            .registry()
            .action(item.action_id())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidConfig,
                    "dividend payment item references an unknown action",
                )
            })?;
        if claim.action_id() != item.action_id()
            || claim.account_id() != item.account_id()
            || claim.instrument_id() != item.instrument_id()
            || claim.direction() != item.direction()
            || claim.amount() != item.claim_amount()
            || action.instrument_id() != item.instrument_id()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "dividend payment item does not close with the dividend owner",
            ));
        }
        let current_batch = dividends
            .prepare_payment_batch(item.action_id())
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::InvalidConfig,
                    format!("dividend payment batch is not available: {error}"),
                )
            })?;
        let is_current_item = current_batch.items().iter().any(|current| current == item);
        let available_cash = self.cash_balance(item.account_id())?;
        let tick = market.ledger_tick();
        let plan = dividend_payment_item_transaction(item, available_cash, tick)
            .map_err(|error| failure(LiveRuntimeErrorCode::LedgerRejected, error.to_string()))?;
        let transaction_id = plan.transaction().transaction_id().to_owned();
        let observed_day = dividends.service_day().ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "dividend runtime service day is required",
            )
        })?;

        if !is_current_item {
            if let Some(receipt) = dividends.payment_receipt(item.claim_id()) {
                if receipt.status() == DividendPaymentStatusV1::Paid
                    && receipt.previous_cumulative_paid_amount() == item.cumulative_paid_amount()
                    && receipt.payment_amount() == item.remaining_amount()
                    && self
                        .accounts
                        .ledger()
                        .find_committed_transaction(item.account_id(), &transaction_id)
                        .is_some()
                {
                    return Ok(CommitResult::Replayed);
                }
            }
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "dividend payment item is not in the current payable batch",
            ));
        }

        let mut runtime_candidate = self.clone();
        let mut dividend_candidate = dividends.clone();
        let ledger_result =
            runtime_candidate.commit_dividend_transaction(plan.transaction().clone(), market)?;
        let cumulative_paid = item
            .cumulative_paid_amount()
            .checked_add(item.remaining_amount())
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        dividend_candidate
            .record_payment_result(
                item.claim_id(),
                Some(transaction_id),
                DividendPaymentStatusV1::Paid,
                cumulative_paid,
                observed_day,
            )
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    format!("dividend payment acknowledgement failed: {error}"),
                )
            })?;
        runtime_candidate.validate_state_with_market(market)?;
        *self = runtime_candidate;
        *dividends = dividend_candidate;
        Ok(ledger_result)
    }
    /// 原子应用终止工作流已经验证过的账本交易与目标持仓结果。
    ///
    /// 账本与持仓先在独立候选上闭合，任何失败都不修改当前运行时。
    pub fn apply_termination_settlement_host_effects(
        &mut self,
        account_id: &str,
        instrument_id: &str,
        ledger_transaction: &LedgerTransaction,
        next_position_account: &TerminationPositionAccountV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        self.require_account(account_id)?;
        if market.quote(instrument_id).is_none() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "termination instrument is absent from committed market quotes",
            ));
        }
        if self
            .accounts
            .orders()
            .has_active_order(account_id, instrument_id)
        {
            return Err(failure(
                LiveRuntimeErrorCode::OrderRejected,
                "termination host effects require no active order for the instrument",
            ));
        }
        if ledger_transaction.account_id() != account_id
            || ledger_transaction.kind() != LedgerTransactionKind::TerminationSettlement
            || ledger_transaction.status() != LedgerStatus::Committed
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "termination ledger transaction does not match the committed account or kind",
            ));
        }
        if ledger_transaction.tick() != market.ledger_tick() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "termination ledger transaction tick differs from the committed market tick",
            ));
        }
        if next_position_account.account_id() != account_id {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "termination position account differs from the committed account",
            ));
        }
        let recomputed_position_hash =
            next_position_account
                .recomputed_payload_hash()
                .map_err(|error| {
                    failure(
                        LiveRuntimeErrorCode::PositionRejected,
                        format!("termination next-position hash failed: {error}"),
                    )
                })?;
        if recomputed_position_hash != next_position_account.payload_hash() {
            return Err(failure(
                LiveRuntimeErrorCode::PositionRejected,
                "termination next-position payload hash does not close",
            ));
        }
        if self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, ledger_transaction.transaction_id())
            .is_some()
            || self
                .accounts
                .ledger()
                .find_committed_transaction_by_idempotency_key(
                    account_id,
                    ledger_transaction.idempotency_key(),
                )
                .is_some()
        {
            return Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "termination ledger identity is already committed without a terminating store entry",
            ));
        }

        let current_position_version = self.accounts.positions().committed_version(account_id);
        let expected_position_version =
            current_position_version.checked_add(1).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "termination position version overflow",
                )
            })?;
        if next_position_account.version() != expected_position_version {
            return Err(failure(
                LiveRuntimeErrorCode::PositionRejected,
                "termination next-position version is not exactly one committed version ahead",
            ));
        }
        let mut converted_lots = Vec::with_capacity(next_position_account.lots().len());
        for lot in next_position_account.lots() {
            converted_lots.push(
                PositionLotV1::new(
                    lot.lot_id().to_owned(),
                    lot.instrument_id().to_owned(),
                    lot.signed_quantity(),
                    lot.opened_tick(),
                    lot.cost_per_unit(),
                    lot.source_fill_id().to_owned(),
                )
                .map_err(|error| {
                    failure(
                        LiveRuntimeErrorCode::PositionRejected,
                        format!("termination next-position lot conversion failed: {error}"),
                    )
                })?,
            );
        }
        let current_lots = self.accounts.positions().lots(account_id);
        let mut current_by_id = BTreeMap::new();
        let mut current_target_units = 0_u64;
        for lot in current_lots {
            current_by_id.insert(lot.lot_id(), lot);
            if lot.instrument_id() == instrument_id {
                current_target_units = current_target_units
                    .checked_add(lot.signed_quantity())
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "termination current position quantity overflow",
                        )
                    })?;
            }
        }
        let mut next_by_id = BTreeMap::new();
        let mut next_target_units = 0_u64;
        for lot in &converted_lots {
            if next_by_id.insert(lot.lot_id(), lot).is_some() {
                return Err(failure(
                    LiveRuntimeErrorCode::PositionRejected,
                    "termination next-position contains a duplicate lot identity",
                ));
            }
            let Some(current) = current_by_id.get(lot.lot_id()) else {
                return Err(failure(
                    LiveRuntimeErrorCode::PositionRejected,
                    "termination next-position introduced an unknown lot",
                ));
            };
            if current.instrument_id() != lot.instrument_id()
                || current.opened_tick() != lot.opened_tick()
                || current.cost_per_unit() != lot.cost_per_unit()
                || current.source_fill_id() != lot.source_fill_id()
                || lot.signed_quantity() > current.signed_quantity()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::PositionRejected,
                    "termination next-position changed immutable lot terms or increased quantity",
                ));
            }
            if lot.instrument_id() != instrument_id
                && lot.signed_quantity() != current.signed_quantity()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::PositionRejected,
                    "termination host effects changed a non-target instrument lot",
                ));
            }
            if lot.instrument_id() == instrument_id {
                next_target_units = next_target_units
                    .checked_add(lot.signed_quantity())
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "termination next position quantity overflow",
                        )
                    })?;
            }
        }
        for lot in current_lots {
            if lot.instrument_id() != instrument_id && !next_by_id.contains_key(lot.lot_id()) {
                return Err(failure(
                    LiveRuntimeErrorCode::PositionRejected,
                    "termination host effects removed a non-target instrument lot",
                ));
            }
        }
        if current_target_units == 0 || next_target_units >= current_target_units {
            return Err(failure(
                LiveRuntimeErrorCode::PositionRejected,
                "termination host effects must reduce a positive target position",
            ));
        }
        let mut position_candidate = self
            .accounts
            .positions()
            .prepare_lots(account_id, next_position_account.version(), converted_lots)
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::PositionRejected,
                    format!("termination position candidate failed: {error}"),
                )
            })?;
        let mut next_positions = self.accounts.positions().clone();
        next_positions
            .publish_prepared(&mut position_candidate)
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::PositionRejected,
                    format!("termination position publication failed: {error}"),
                )
            })?;
        let captured_version = next_positions.committed_version(account_id);
        let captured_hash = next_positions
            .committed_payload_hash(account_id)
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::PositionRejected,
                    format!("termination next-position evidence failed: {error}"),
                )
            })?;
        if captured_version != next_position_account.version()
            || captured_hash != next_position_account.payload_hash()
        {
            return Err(failure(
                LiveRuntimeErrorCode::PositionRejected,
                "termination published position differs from the prepared host effects",
            ));
        }
        let positions_snapshot = next_positions.capture_snapshot().map_err(|error| {
            failure(
                LiveRuntimeErrorCode::PositionRejected,
                format!("termination position snapshot failed: {error}"),
            )
        })?;

        let mut next_ledger = self.accounts.ledger().clone();
        let current_ledger_version = next_ledger.current_version(account_id);
        let request = AtomicTransactionRequest::new(
            ledger_transaction.clone(),
            self.generation_id,
            LedgerPartitionVersion::from_count(current_ledger_version.value()),
        );
        match next_ledger.execute_atomic_batch(&[request], self.generation_id) {
            sxb_ledger::AtomicCommitResult::Committed => {}
            sxb_ledger::AtomicCommitResult::Replayed => {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "termination ledger reported replay while its store entry is still uncommitted",
                ));
            }
            sxb_ledger::AtomicCommitResult::Rejected(error) => {
                return Err(child(LiveRuntimeErrorCode::LedgerRejected, error));
            }
        }
        if next_ledger.find_committed_transaction(account_id, ledger_transaction.transaction_id())
            != Some(ledger_transaction)
        {
            return Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "termination ledger committed without exact readable transaction evidence",
            ));
        }

        let mut candidate = self.clone();
        candidate
            .accounts
            .replace_ledger_and_positions(next_ledger, &positions_snapshot)
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    format!("termination host owner replacement failed: {error}"),
                )
            })?;
        candidate.validate_state_with_market(market)?;
        *self = candidate;
        Ok(())
    }
    /// 执行一次全量 NPC 股票终止结算。
    ///
    /// 账本交易和持仓移除先在隔离候选上完成全部校验，随后一次性替换运行时 owner。
    /// 任一步骤失败时当前运行时保持不变；相同命令和相同经济条款会从账本证据返回稳定重放回执。
    pub fn settle_termination(
        &mut self,
        command: &LiveTerminationSettlementCommandV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<LiveTerminationSettlementReceiptV1, LiveRuntimeError> {
        let loan_capacity =
            self.certified_loan_capacity(command.settlement().account_id(), market)?;
        let execution = execute_termination_cash_settlement_with_loan_capacity(
            command,
            self.generation_id,
            market.day_id(),
            market.ledger_tick(),
            self.accounts.ledger(),
            self.accounts.positions(),
            self.accounts.orders(),
            &self.termination_receipts,
            loan_capacity,
        )?;
        let mut candidate = self.clone();
        candidate
            .accounts
            .replace_ledger_and_positions(execution.ledger().clone(), execution.positions())
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    format!("termination owner replacement failed: {error}"),
                )
            })?;
        candidate.termination_receipts = execution.receipts().clone();
        candidate.validate_state_with_market(market)?;
        let receipt = execution.receipt().clone();
        *self = candidate;
        Ok(receipt)
    }
    /// 按账户和幂等键读取已持久化终止回执。
    ///
    /// 该操作不推进状态或 mutation sequence。缺少回执时返回 `None`；记录属于其他账户时
    /// 返回 generation/identity 错误，不能通过跨账户查询获得终止证据。
    pub fn termination_receipt_by_idempotency_key(
        &self,
        account_id: &str,
        idempotency_key: &str,
    ) -> Result<Option<LiveTerminationSettlementReceiptV1>, LiveRuntimeError> {
        self.require_account(account_id)?;
        let key = require_identifier(idempotency_key.to_owned(), "idempotencyKey", 256)?;
        let Some(record) = self.termination_receipts.by_idempotency_key(&key) else {
            return Ok(None);
        };
        if record.command().settlement().account_id() != account_id {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "termination receipt belongs to another account",
            ));
        }
        Ok(Some(record.read_receipt()))
    }
    /// 按账户和交易 ID 读取已持久化终止回执。
    pub fn termination_receipt_by_transaction_id(
        &self,
        account_id: &str,
        transaction_id: &str,
    ) -> Result<Option<LiveTerminationSettlementReceiptV1>, LiveRuntimeError> {
        self.require_account(account_id)?;
        let transaction_id = require_identifier(transaction_id.to_owned(), "transactionId", 128)?;
        let Some(record) = self.termination_receipts.by_transaction_id(&transaction_id) else {
            return Ok(None);
        };
        if record.command().settlement().account_id() != account_id {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "termination receipt belongs to another account",
            ));
        }
        Ok(Some(record.read_receipt()))
    }
    /// 返回账户账本分区的已提交交易版本。
    pub fn ledger_partition_version(&self, account_id: &str) -> Result<u64, LiveRuntimeError> {
        self.require_account(account_id)?;
        Ok(self.accounts.ledger().current_version(account_id).value())
    }
}
