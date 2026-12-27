//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/live_runtime/recovery.rs
//! Crate：sxb-application
//!
//! 职责：
//!   初始化、快照恢复与全量闭包校验。
//!
//! 边界与不变量：
//!   仅通过 LiveCashStockRuntimeV1 的单一事务 facade 调用；方法在同一候选状态上校验并提交，
//!   失败不得留下半状态，公开类型与序列化格式由父模块统一维护。
//!
//! 最近修改：2026-12-24
//! SXB-RUST-FILE-HEADER:END

use super::*;

impl LiveCashStockRuntimeV1 {
    /// 在提交候选前复核运行时与当前市场之间的全部闭包不变量。
    pub fn validate_against_market(
        &self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        self.validate_state_with_market(market)
    }

    pub(crate) fn validate_state_with_market(
        &self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        self.validate_quote_state(true, market)?;
        self.validate_owner_state(market)?;
        self.validate_margin_capacity()?;
        self.validate_stock_borrow_pools(market)?;
        self.validate_short_position_books(market)?;
        self.validate_risk_confirmation_states(market)?;
        self.validate_circuit_breaker_states(market)?;
        self.validate_liquidation_plans(market)?;
        self.validate_commodity_contract_state(market)?;
        self.validate_termination_receipts(market)
    }
    pub(super) fn validate_circuit_breaker_states(
        &self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let policy = CircuitBreakerPolicyV1::current_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        let tick = i64::try_from(market.ledger_tick())
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        if self.circuit_breaker_states.len() != market.clock().lanes().markets().len() {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "circuit breaker state set does not match quotes",
            ));
        }
        for (instrument_id, state) in &self.circuit_breaker_states {
            if market.quote(instrument_id).is_none()
                || state.instrument_id() != instrument_id
                || state.policy() != policy
                || state.last_tick().is_some_and(|value| value > tick)
                || state
                    .last_day()
                    .is_some_and(|value| value > market.day_id())
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("circuit breaker state {instrument_id} is outside the runtime"),
                ));
            }
            encode_circuit_breaker_state(state)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
        }
        Ok(())
    }
    pub(super) fn validate_liquidation_plans(
        &self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let expected_policy_id = StockRiskPolicyV1::current_retail_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?
            .policy_id()
            .to_owned();
        let current_tick = i64::try_from(market.execution_tick()?)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        for (account_id, plan) in &self.liquidation_plans {
            LiquidationPlanSnapshotV1::new(plan.clone()).map_err(|error| {
                child(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("liquidation plan {account_id} is invalid: {error}"),
                )
            })?;
            if account_id != plan.account_id()
                || !self.account_ids.contains(account_id)
                || plan.risk_policy_id() != expected_policy_id
                || plan.last_risk_evidence().state_generation() != self.generation_id
                || plan.last_risk_evidence().as_of_tick() > current_tick
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("liquidation plan {account_id} is outside the runtime"),
                ));
            }
            if let Some(batch) = plan.pending_batch() {
                if market.quote(batch.instrument_id()).is_none() {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!(
                            "liquidation plan {account_id} references unknown instrument {}",
                            batch.instrument_id()
                        ),
                    ));
                }
            }
        }
        Ok(())
    }
    pub(super) fn validate_commodity_contract_state(
        &self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let decoded = validate_commodity_contract_owner(
            &self.account_ids,
            market.day_id(),
            &self.commodity_contract_policy,
            &self.commodity_margin_policy,
            &self.commodity_contract_book,
        )?;
        if decoded != self.commodity_contract_book {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "commodity contract book is not canonical",
            ));
        }
        Ok(())
    }
    pub(super) fn validate_margin_capacity(&self) -> Result<(), LiveRuntimeError> {
        if self.margin_capacity.generation_id() != self.generation_id {
            return Err(failure(
                LiveRuntimeErrorCode::GenerationMismatch,
                "margin-capacity registry generation differs from the runtime",
            ));
        }
        let expected_policy = StockRiskPolicyV1::current_retail_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        if self.margin_capacity.policy() != &expected_policy {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "margin-capacity registry uses another risk policy",
            ));
        }
        for account_id in self.margin_capacity.journals().keys() {
            if !self.account_ids.contains(account_id) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("margin-capacity account {account_id} is outside the runtime registry"),
                ));
            }
        }
        Ok(())
    }
    pub(super) fn validate_stock_borrow_pools(
        &self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let policy = StockBorrowPoolPolicyV1::current_default().map_err(|error| {
            child(
                LiveRuntimeErrorCode::InvalidConfig,
                format!("stock borrow policy is invalid: {error}"),
            )
        })?;
        let legacy_default_rate = RateBps::from_minor_units(500_000)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error.to_string()))?;
        let mut instruments = BTreeSet::new();
        for (pool_id, pool) in &self.stock_borrow_pools {
            if pool_id != pool.pool_id()
                || !instruments.insert(pool.instrument_id().to_owned())
                || !is_equity_instrument(pool.instrument_id())
                || market.quote(pool.instrument_id()).is_none()
                || (pool.daily_fee_rate() != policy.daily_fee_rate()
                    && pool.daily_fee_rate() != legacy_default_rate)
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("stock borrow pool {pool_id} is outside the runtime"),
                ));
            }
            for contract in pool.contracts() {
                if contract.lender_pool_id() != pool.pool_id()
                    || contract.instrument_id() != pool.instrument_id()
                    || !self.account_ids.contains(contract.account_id())
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!(
                            "stock borrow contract {} is outside pool {pool_id}",
                            contract.borrow_id()
                        ),
                    ));
                }
            }
        }
        Ok(())
    }
    pub(super) fn validate_borrow_fee_closure(
        &self,
        ledger: &LedgerSnapshot,
    ) -> Result<(), LiveRuntimeError> {
        let mut expected = BTreeMap::<String, Money>::new();
        for contract in self
            .stock_borrow_pools
            .values()
            .flat_map(StockBorrowPoolV1::contracts)
        {
            let current = expected
                .get(contract.account_id())
                .copied()
                .unwrap_or_else(Money::zero);
            expected.insert(
                contract.account_id().to_owned(),
                current
                    .checked_add(contract.total_accrued_fee())
                    .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?,
            );
        }

        let mut expense = BTreeMap::<String, Money>::new();
        let mut payable = BTreeMap::<String, Money>::new();
        for (account_id, transactions) in ledger.transactions_by_account() {
            if !self.account_ids.contains(account_id) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "borrow-fee ledger account is outside the runtime registry",
                ));
            }
            for transaction in transactions
                .iter()
                .filter(|transaction| transaction.kind() == LedgerTransactionKind::BorrowFeeAccrual)
            {
                let mut transaction_expense = Money::zero();
                let mut transaction_payable = Money::zero();
                for posting in transaction.postings() {
                    if posting.account_code() == AccountCode::BorrowFeeExpense {
                        transaction_expense = transaction_expense
                            .checked_add(posting.debit_amount())
                            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                    }
                    if posting.account_code() == AccountCode::BorrowFeePayable {
                        transaction_payable = transaction_payable
                            .checked_add(posting.credit_amount())
                            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                    }
                }
                if transaction_expense != transaction_payable {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "borrow-fee transaction does not close expense and payable",
                    ));
                }
                let current_expense = expense.get(account_id).copied().unwrap_or_else(Money::zero);
                expense.insert(
                    account_id.clone(),
                    current_expense
                        .checked_add(transaction_expense)
                        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?,
                );
                let current_payable = payable.get(account_id).copied().unwrap_or_else(Money::zero);
                payable.insert(
                    account_id.clone(),
                    current_payable
                        .checked_add(transaction_payable)
                        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?,
                );
            }
        }

        for account_id in &self.account_ids {
            let expected = expected
                .get(account_id)
                .copied()
                .unwrap_or_else(Money::zero);
            let expense = expense.get(account_id).copied().unwrap_or_else(Money::zero);
            let payable = payable.get(account_id).copied().unwrap_or_else(Money::zero);
            if expense != expected || payable != expected {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("borrow-fee ledger closure differs for account {account_id}"),
                ));
            }
        }
        Ok(())
    }
    pub(super) fn validate_short_position_books(
        &self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let mut global_lot_ids = BTreeSet::new();
        for (account_id, book) in &self.short_position_books {
            if book.account_id() != account_id || !self.account_ids.contains(account_id) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("short position book {account_id} is outside the runtime registry"),
                ));
            }
            encode_short_position_book_snapshot(book).map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("short position book {account_id} is not closed: {error}"),
                )
            })?;
            for lot in book.lots().values() {
                if !global_lot_ids.insert(lot.lot_id().to_owned())
                    || lot.account_id() != account_id
                    || market.quote(lot.instrument_id()).is_none()
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!(
                            "short lot {} is outside its account or market",
                            lot.lot_id()
                        ),
                    ));
                }
                let contract = self
                    .stock_borrow_pools
                    .values()
                    .flat_map(StockBorrowPoolV1::contracts)
                    .find(|contract| contract.borrow_id() == lot.borrow_id());
                if !contract.is_some_and(|contract| {
                    contract.account_id() == account_id
                        && contract.instrument_id() == lot.instrument_id()
                        && matches!(
                            contract.status(),
                            StockBorrowContractStatusV1::Active
                                | StockBorrowContractStatusV1::Recalled
                                | StockBorrowContractStatusV1::BuyInRequired
                        )
                        && contract.remaining_quantity() == lot.quantity()
                }) {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!(
                            "short lot {} does not close over its active borrow contract",
                            lot.lot_id()
                        ),
                    ));
                }
            }
        }
        Ok(())
    }
    pub(super) fn validate_risk_confirmation_states(
        &self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let policy = StockRiskPolicyV1::current_retail_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        let policy_id = policy.policy_id();
        let current_tick = market.execution_tick()?;
        for (account_id, state) in &self.risk_confirmation_states {
            if !self.account_ids.contains(account_id)
                || state.account_id() != account_id
                || state.risk_policy_id() != policy_id
                || state.last_evidence().is_some_and(|evidence| {
                    evidence.as_of_tick() < 0
                        || u64::try_from(evidence.as_of_tick()).unwrap_or(u64::MAX) > current_tick
                })
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("risk confirmation state {account_id} is outside the runtime"),
                ));
            }
        }
        Ok(())
    }
    pub(super) fn validate_quote_state(
        &self,
        recompute_hashes: bool,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        for (instrument_id, lane) in market.clock().lanes().markets() {
            let quote = lane.snapshot();
            if quote.instrument_id() != instrument_id
                || quote.generation_id() != self.generation_id.to_string()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "market lane key or generation differs from the runtime",
                ));
            }
            if recompute_hashes
                && quote
                    .recompute_hash()
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?
                    != quote.snapshot_hash()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "quote hash does not re-derive",
                ));
            }
        }
        Ok(())
    }
    pub(super) fn validate_owner_state(
        &self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let ledger_snapshot = self
            .accounts
            .ledger()
            .capture_snapshot()
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        let position_snapshot = self
            .accounts
            .positions()
            .capture_snapshot()
            .map_err(|error| child(LiveRuntimeErrorCode::PositionRejected, error))?;
        self.validate_owner_accounts(&ledger_snapshot, &position_snapshot, market)?;
        self.validate_order_closure()?;
        self.validate_cash_reservation_closure()?;
        self.validate_position_reservation_closure()?;
        self.validate_short_reservation_closure()?;
        self.validate_borrow_fee_closure(&ledger_snapshot)?;
        self.validate_position_ledger_closure(&ledger_snapshot, &position_snapshot)?;
        self.validate_termination_ledger_closure(&ledger_snapshot)?;
        Ok(())
    }
    pub(super) fn validate_termination_ledger_closure(
        &self,
        ledger_snapshot: &LedgerSnapshot,
    ) -> Result<(), LiveRuntimeError> {
        if self.termination_receipts.records().next().is_some() {
            for transactions in ledger_snapshot.transactions_by_account().values() {
                if transactions.iter().any(is_workflow_termination_transaction) {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "legacy termination receipts and workflow termination transactions cannot coexist",
                    ));
                }
            }
            return self
                .termination_receipts
                .validate_against_ledger(self.accounts.ledger())
                .map_err(|error| {
                    failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!("termination receipt closure failed: {error}"),
                    )
                });
        }
        for (account_id, transactions) in ledger_snapshot.transactions_by_account() {
            for transaction in transactions.iter().filter(|transaction| {
                transaction.kind() == LedgerTransactionKind::TerminationSettlement
            }) {
                if is_workflow_termination_transaction(transaction)
                    || is_abi6_legacy_termination_transaction(transaction)
                {
                    continue;
                }
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!(
                        "termination transaction {} in account {account_id} has no receipt",
                        transaction.transaction_id()
                    ),
                ));
            }
        }
        Ok(())
    }
    pub(super) fn validate_termination_receipts(
        &self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        for record in self.termination_receipts.records() {
            let settlement = record.command().settlement();
            if settlement.expected_generation_id() != self.generation_id
                || !self.account_ids.contains(settlement.account_id())
                || market.quote(settlement.instrument_id()).is_none()
                || self
                    .accounts
                    .positions()
                    .committed_version(settlement.account_id())
                    < record.after_position_version()
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "termination receipt is outside the runtime registry or position history",
                ));
            }
        }
        Ok(())
    }
    #[cfg(any())]
    pub(super) fn validate_latest_tick_receipt(
        &self,
        receipt: &LiveTickReceiptV1,
    ) -> Result<(), LiveRuntimeError> {
        if (receipt.to_day_id, receipt.to_tick) != (self.day_id, self.tick) {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "latest tick receipt does not reach the runtime tick",
            ));
        }
        if receipt.fill_ids.windows(2).any(|pair| pair[0] >= pair[1])
            || receipt
                .expired_order_ids
                .windows(2)
                .any(|pair| pair[0] >= pair[1])
        {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "latest tick receipt evidence is not strictly ordered",
            ));
        }
        for fill_id in &receipt.fill_ids {
            let fill = self.accounts.orders().fill_by_id(fill_id).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("tick receipt fill {fill_id} is not committed"),
                )
            })?;
            let tick_command = fill.tick_command().ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("tick receipt fill {fill_id} is missing its tick command"),
                )
            })?;
            if tick_command.day_id() != receipt.from_day_id
                || tick_command.tick() != receipt.from_tick
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("tick receipt fill {fill_id} belongs to another tick"),
                ));
            }
        }
        let order_snapshot = self.accounts.orders().snapshot();
        for order_id in &receipt.expired_order_ids {
            let mut matching = order_snapshot
                .orders()
                .iter()
                .filter(|order| order.order_id() == order_id);
            let order = matching.next().ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("tick receipt expired order {order_id} is missing"),
                )
            })?;
            if matching.next().is_some() || order.status() != OrderStatus::Expired {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("tick receipt expired order {order_id} is not uniquely expired"),
                ));
            }
            let event = self
                .accounts
                .orders()
                .events(order.account_id(), order.order_id())
                .last()
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!("tick receipt expired order {order_id} has no event"),
                    )
                })?;
            // 跨日 GTD 到期在新区日的第一个 tick 执行；普通 DAY 到期仍绑定本次推进的源 tick，
            // 因此回执校验必须同时接受这两个合法事件 tick。
            if event.to_status() != OrderStatus::Expired
                || (event.tick() != receipt.from_tick && event.tick() != receipt.to_tick)
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("tick receipt expired order {order_id} belongs to another tick"),
                ));
            }
        }
        Ok(())
    }
    #[cfg(any())]
    pub(super) fn validate_tick_receipts(&self) -> Result<(), LiveRuntimeError> {
        let mut receipts = self.tick_receipts.values().collect::<Vec<_>>();
        receipts.sort_by_key(|receipt| {
            (
                receipt.from_day_id,
                receipt.from_tick,
                receipt.request_id.as_str(),
            )
        });
        let mut previous_to = None;
        let mut fill_ids = BTreeSet::<&str>::new();
        let mut expired_order_ids = BTreeSet::<&str>::new();
        for receipt in &receipts {
            let next_tick = receipt.from_tick.checked_add(1).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "tick receipt source tick overflow",
                )
            })?;
            let rollover = next_tick
                .checked_rem(u64::from(self.ticks_per_day))
                .is_some_and(|value| value == 0);
            let expected_day = if rollover {
                receipt.from_day_id.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "tick receipt source day overflow",
                    )
                })?
            } else {
                receipt.from_day_id
            };
            if receipt.to_tick != next_tick
                || receipt.to_day_id != expected_day
                || (receipt.to_day_id, receipt.to_tick) > (self.day_id, self.tick)
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "tick receipt time range is not contiguous",
                ));
            }
            let from = (receipt.from_day_id, receipt.from_tick);
            if previous_to.is_some_and(|previous| previous != from) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "tick receipts contain a gap or overlap",
                ));
            }
            previous_to = Some((receipt.to_day_id, receipt.to_tick));
            if receipt.fill_ids.windows(2).any(|pair| pair[0] >= pair[1])
                || receipt
                    .expired_order_ids
                    .windows(2)
                    .any(|pair| pair[0] >= pair[1])
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "tick receipt evidence is not strictly ordered",
                ));
            }
            for fill_id in &receipt.fill_ids {
                if !fill_ids.insert(fill_id.as_str()) {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "tick receipts contain a duplicate fill identity",
                    ));
                }
            }
            for order_id in &receipt.expired_order_ids {
                if !expired_order_ids.insert(order_id.as_str()) {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "tick receipts contain a duplicate expired order identity",
                    ));
                }
            }
        }
        if let Some(last) = previous_to {
            if last != (self.day_id, self.tick) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "latest tick receipt does not reach the runtime tick",
                ));
            }
        }
        let order_snapshot = self.accounts.orders().snapshot();
        let committed_fill_ids = order_snapshot
            .fills()
            .iter()
            .map(|fill| fill.command().fill_id())
            .collect::<BTreeSet<_>>();
        if fill_ids != committed_fill_ids {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "tick receipt fill identities differ from committed fills",
            ));
        }
        let fill_expired_order_ids = order_snapshot
            .fills()
            .iter()
            .filter(|fill| fill.command().expire_remainder())
            .map(|fill| fill.command().order_id())
            .collect::<BTreeSet<_>>();
        if expired_order_ids
            .intersection(&fill_expired_order_ids)
            .next()
            .is_some()
        {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "expired order evidence appears in both receipt and fill remainder",
            ));
        }
        let accounted_expired_order_ids = expired_order_ids
            .iter()
            .copied()
            .chain(fill_expired_order_ids.iter().copied())
            .collect::<BTreeSet<_>>();
        let committed_expired_order_ids = order_snapshot
            .orders()
            .iter()
            .filter(|order| order.status() == OrderStatus::Expired)
            .map(|order| order.order_id())
            .collect::<BTreeSet<_>>();
        if accounted_expired_order_ids != committed_expired_order_ids {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "tick receipt expired identities differ from committed expirations",
            ));
        }
        for receipt in receipts {
            for order_id in &receipt.expired_order_ids {
                if !order_snapshot.orders().iter().any(|order| {
                    order.order_id() == order_id && order.status() == OrderStatus::Expired
                }) {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "tick receipt references a non-expired order",
                    ));
                }
            }
        }
        Ok(())
    }
    pub(super) fn validate_owner_accounts(
        &self,
        ledger: &LedgerSnapshot,
        positions: &RuntimePositionSnapshotV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        for account_id in ledger.transactions_by_account().keys() {
            if !self.account_ids.contains(account_id) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("ledger account {account_id} is outside the runtime registry"),
                ));
            }
        }
        for account_id in positions.accounts().keys() {
            if !self.account_ids.contains(account_id) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!("position account {account_id} is outside the runtime registry"),
                ));
            }
        }
        for order in self.accounts.orders().snapshot().orders() {
            if !self.account_ids.contains(order.account_id()) {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "order account is outside the runtime registry",
                ));
            }
            if order.generation_id() != self.generation_id {
                return Err(failure(
                    LiveRuntimeErrorCode::GenerationMismatch,
                    "order generation differs from the runtime",
                ));
            }
            if market.quote(order.instrument_id()).is_none() {
                return Err(failure(
                    LiveRuntimeErrorCode::UnknownInstrument,
                    order.instrument_id(),
                ));
            }
        }
        Ok(())
    }
    pub(super) fn validate_order_closure(&self) -> Result<(), LiveRuntimeError> {
        let mut active = BTreeMap::<String, u64>::new();
        for order in self.accounts.orders().snapshot().orders() {
            let reservation = order.reservation_id().map(|reservation_id| {
                self.accounts
                    .orders()
                    .reservation(reservation_id)
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::SnapshotMismatch,
                            "order reservation reference is missing",
                        )
                    })
            });
            let reservation = match reservation {
                Some(reservation) => Some(reservation?),
                None => None,
            };
            if !order.status().is_terminal() {
                let count = active.entry(order.account_id().to_owned()).or_insert(0);
                *count = count.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "active order count overflow",
                    )
                })?;
            }
            if let Some(reservation) = reservation {
                if reservation.account_id() != order.account_id()
                    || reservation.order_id() != order.order_id()
                    || reservation.instrument_id() != order.instrument_id()
                    || reservation.generation_id() != self.generation_id
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "order and reservation identity disagree",
                    ));
                }
                let expected_state = match order.status() {
                    OrderStatus::Completed => ReservationState::Consumed,
                    OrderStatus::Cancelled
                    | OrderStatus::PartiallyFilledCancelled
                    | OrderStatus::Expired => ReservationState::Released,
                    OrderStatus::PendingTrigger
                    | OrderStatus::Active
                    | OrderStatus::PartiallyFilled
                    | OrderStatus::PendingProtection
                    | OrderStatus::Suspended => ReservationState::Held,
                    OrderStatus::Rejected => {
                        return Err(failure(
                            LiveRuntimeErrorCode::SnapshotMismatch,
                            "rejected order must not retain a reservation",
                        ));
                    }
                };
                if reservation.state() != expected_state {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "order status and reservation state disagree",
                    ));
                }
            } else if !order.status().is_terminal() || order.status() == OrderStatus::Completed {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "nonterminal or completed order is missing its reservation",
                ));
            }
        }
        if active.values().any(|count| *count > self.max_active_orders) {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "active order count exceeds the configured limit",
            ));
        }
        Ok(())
    }
    pub(super) fn validate_cash_reservation_closure(&self) -> Result<(), LiveRuntimeError> {
        let mut expected = BTreeMap::<String, Money>::new();
        for reservation in self.accounts.orders().snapshot().reservations() {
            if reservation.state() != ReservationState::Held {
                continue;
            }
            let reservation_already_released = self
                .accounts
                .orders()
                .order(reservation.account_id(), reservation.order_id())
                .is_some_and(|order| {
                    fill_policy_uses_shared_remainder_reservation(order.fill_policy())
                })
                && self
                    .accounts
                    .orders()
                    .snapshot()
                    .fills()
                    .iter()
                    .any(|fill| fill.command().order_id() == reservation.order_id());
            if reservation_already_released {
                continue;
            }
            let total = reservation
                .total_cash_reservation()
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            if total.minor_units() <= 0 {
                continue;
            }
            let current = expected
                .get(reservation.account_id())
                .copied()
                .unwrap_or_else(Money::zero);
            expected.insert(
                reservation.account_id().to_owned(),
                money_add(current, total)?,
            );
        }
        for position in self.commodity_contract_book.positions().values() {
            let current = expected
                .get(position.account_id())
                .copied()
                .unwrap_or_else(Money::zero);
            expected.insert(
                position.account_id().to_owned(),
                money_add(current, position.initial_margin())?,
            );
        }
        for account_id in &self.account_ids {
            let ledger = self
                .accounts
                .ledger()
                .account_projection(account_id)
                .balance_of(AccountCode::CashReservedOrder)
                .net_debit()
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
            let expected = expected
                .get(account_id)
                .copied()
                .unwrap_or_else(Money::zero);
            if ledger != expected {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!(
                        "reserved cash ledger/order closure differs for {account_id}: ledger={} expected={}",
                        ledger.minor_units(),
                        expected.minor_units()
                    ),
                ));
            }
        }
        Ok(())
    }
    pub(super) fn validate_position_reservation_closure(&self) -> Result<(), LiveRuntimeError> {
        for order in self.accounts.orders().snapshot().orders() {
            if order.status().is_terminal() || order.side() != OrderSide::Sell {
                continue;
            }
            let reserved = self
                .reservation_for_order(order)
                .filter(|reservation| {
                    reservation.state() == ReservationState::Held
                        && reservation.kind() == ReservationKind::CloseLong
                })
                .map_or(0, |reservation| {
                    let quantity =
                        if fill_policy_uses_shared_remainder_reservation(order.fill_policy()) {
                            order.remaining_quantity().units()
                        } else {
                            reservation.reserved_quantity().units()
                        };
                    u64::try_from(quantity).unwrap_or(0)
                });
            if reserved == 0 {
                continue;
            }
            let available = self.available_position(
                order.account_id(),
                order.instrument_id(),
                Some(order.order_id()),
            )?;
            let available = u64::try_from(available).map_err(|_| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "available sell quantity is negative",
                )
            })?;
            if reserved > available {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "held sell reservation exceeds long-position quantity",
                ));
            }
        }
        Ok(())
    }
    pub(super) fn validate_short_reservation_closure(&self) -> Result<(), LiveRuntimeError> {
        let mut held_short = BTreeMap::new();
        for reservation in self.accounts.orders().snapshot().reservations() {
            if reservation.kind() == ReservationKind::OpenShort
                && reservation.state() == ReservationState::Held
            {
                held_short.insert(reservation.reservation_id(), reservation);
            }
        }
        for reservation in held_short.values() {
            let order = self
                .accounts
                .orders()
                .order(reservation.account_id(), reservation.order_id())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "held short reservation is missing its order",
                    )
                })?;
            let pool = self
                .stock_borrow_pools
                .values()
                .find(|pool| pool.instrument_id() == reservation.instrument_id())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "held short reservation is missing its borrow pool",
                    )
                })?;
            if pool.active_reservation_quantity(reservation.reservation_id())
                != Some(order.remaining_quantity())
            {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "held short reservation differs from order remainder or borrow pool quantity",
                ));
            }
            let original_margin = reservation.margin_capacity_amount().minor_units();
            let requested = order.requested_quantity().units();
            let remaining = order.remaining_quantity().units();
            let expected_held = if matches!(
                order.fill_policy(),
                OrderFillPolicy::RemainingActive | OrderFillPolicy::Day
            ) {
                Money::from_minor_units(
                    sxb_math::mul_div_ceiling(original_margin, remaining, requested)
                        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?,
                )
            } else {
                Money::from_minor_units(original_margin)
            };
            let expected_released = reservation
                .margin_capacity_amount()
                .checked_sub(expected_held)
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
            let margin_ok = self
                .margin_capacity
                .journal(reservation.account_id())
                .and_then(|journal| journal.entry(reservation.reservation_id()))
                .is_some_and(|entry| {
                    entry.is_held()
                        && entry.amount() == reservation.margin_capacity_amount()
                        && entry.released_amount() == expected_released
                        && entry.order_id() == reservation.order_id()
                });
            if !margin_ok {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "held short reservation is missing its margin capacity",
                ));
            }
        }
        for pool in self.stock_borrow_pools.values() {
            for request_id in pool.active_reservation_ids() {
                if !held_short
                    .get(request_id.as_str())
                    .is_some_and(|reservation| reservation.instrument_id() == pool.instrument_id())
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "borrow pool reservation is missing its held short order",
                    ));
                }
            }
        }
        for reservation in self.accounts.orders().snapshot().reservations() {
            if reservation.kind() != ReservationKind::CloseShort
                || reservation.state() != ReservationState::Held
            {
                continue;
            }
            let order = self
                .accounts
                .orders()
                .order(reservation.account_id(), reservation.order_id())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "held short-cover reservation is missing its order",
                    )
                })?;
            if order.status().is_terminal() {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "terminal order retains a held short-cover reservation",
                ));
            }
            let available = self.available_short_quantity(
                reservation.account_id(),
                reservation.instrument_id(),
                Some(reservation.order_id()),
                order.fill_policy() != OrderFillPolicy::RemainingActive,
            )?;
            if available < order.remaining_quantity().units() {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    format!(
                        "held short-cover reservation {} exceeds available short quantity {}",
                        order.remaining_quantity().units(),
                        available
                    ),
                ));
            }
        }
        Ok(())
    }
    pub(super) fn validate_position_ledger_closure(
        &self,
        ledger: &LedgerSnapshot,
        positions: &RuntimePositionSnapshotV1,
    ) -> Result<(), LiveRuntimeError> {
        let mut ledger_carrying = BTreeMap::<(String, String), Money>::new();
        let mut ledger_quantity = BTreeMap::<(String, String), i64>::new();
        for (account_id, transactions) in ledger.transactions_by_account() {
            for transaction in transactions {
                for posting in transaction.postings() {
                    if posting.account_code() != AccountCode::LongPosition {
                        continue;
                    }
                    let instrument_id = posting.instrument_id().ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::SnapshotMismatch,
                            "long-position posting is missing its instrument",
                        )
                    })?;
                    let quantity = posting.quantity().ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::SnapshotMismatch,
                            "long-position posting is missing its quantity",
                        )
                    })?;
                    let net = posting
                        .debit_amount()
                        .checked_sub(posting.credit_amount())
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
                    let key = (account_id.clone(), instrument_id.to_owned());
                    let current = ledger_carrying
                        .get(&key)
                        .copied()
                        .unwrap_or_else(Money::zero);
                    ledger_carrying.insert(key.clone(), money_add(current, net)?);
                    let signed_quantity = if posting.debit_amount().minor_units() > 0 {
                        quantity
                    } else {
                        quantity.checked_neg().ok_or_else(|| {
                            failure(
                                LiveRuntimeErrorCode::Overflow,
                                "long-position posting quantity overflow",
                            )
                        })?
                    };
                    let current_quantity = ledger_quantity.get(&key).copied().unwrap_or(0_i64);
                    ledger_quantity.insert(
                        key,
                        current_quantity
                            .checked_add(signed_quantity)
                            .ok_or_else(|| {
                                failure(
                                    LiveRuntimeErrorCode::Overflow,
                                    "long-position posting quantity aggregation overflow",
                                )
                            })?,
                    );
                }
            }
        }
        let mut expected_carrying = BTreeMap::<(String, String), Money>::new();
        let mut expected_quantity = BTreeMap::<(String, String), i64>::new();
        for account in positions.accounts().values() {
            for lot in account.lots() {
                let key = (
                    account.account_id().to_owned(),
                    lot.instrument_id().to_owned(),
                );
                let quantity = i64::try_from(lot.signed_quantity()).map_err(|_| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "position lot quantity exceeds i64",
                    )
                })?;
                let cost = checked_money_product(lot.cost_per_unit(), quantity)?;
                let current_carrying = expected_carrying
                    .get(&key)
                    .copied()
                    .unwrap_or_else(Money::zero);
                expected_carrying.insert(key.clone(), money_add(current_carrying, cost)?);
                let current_quantity = expected_quantity.get(&key).copied().unwrap_or(0_i64);
                expected_quantity.insert(
                    key,
                    current_quantity.checked_add(quantity).ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "position quantity aggregation overflow",
                        )
                    })?,
                );
            }
        }
        ledger_carrying.retain(|_, value| value.minor_units() != 0);
        expected_carrying.retain(|_, value| value.minor_units() != 0);
        ledger_quantity.retain(|_, value| *value != 0);
        expected_quantity.retain(|_, value| *value != 0);
        if ledger_carrying != expected_carrying {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "per-instrument long-position ledger carrying amount is not closed",
            ));
        }
        if ledger_quantity != expected_quantity {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "per-instrument long-position ledger quantity is not closed",
            ));
        }
        Ok(())
    }
    pub(super) fn reservation_for_order(&self, order: &OrderV2) -> Option<ReservationV1> {
        order
            .reservation_id()
            .and_then(|reservation_id| self.accounts.orders().reservation(reservation_id))
            .cloned()
    }
    pub(super) fn available_position(
        &self,
        account_id: &str,
        instrument_id: &str,
        excluded_order_id: Option<&str>,
    ) -> Result<i64, LiveRuntimeError> {
        let total =
            total_position_units(self.accounts.positions().lots(account_id), instrument_id)?;
        let total = i64::try_from(total).map_err(|_| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "position quantity exceeds i64",
            )
        })?;
        let mut reserved = 0_i64;
        for order in self.accounts.orders().snapshot().orders() {
            if order.status().is_terminal()
                || order.side() != OrderSide::Sell
                || order.account_id() != account_id
                || order.instrument_id() != instrument_id
                || excluded_order_id == Some(order.order_id())
            {
                continue;
            }
            let Some(reservation) = self.reservation_for_order(order) else {
                continue;
            };
            if reservation.state() != ReservationState::Held {
                continue;
            }
            if reservation.kind() != ReservationKind::CloseLong {
                continue;
            }
            reserved = reserved
                .checked_add(reservation.reserved_quantity().units())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "reserved position quantity overflow",
                    )
                })?;
        }
        total.checked_sub(reserved).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "reserved sell quantity exceeds total position",
            )
        })
    }
    pub(super) fn available_short_quantity(
        &self,
        account_id: &str,
        instrument_id: &str,
        excluded_order_id: Option<&str>,
        limit_to_single_lot: bool,
    ) -> Result<i64, LiveRuntimeError> {
        let total = self
            .short_position_books
            .get(account_id)
            .map_or(0_i64, |book| {
                book.lots()
                    .values()
                    .filter(|lot| lot.instrument_id() == instrument_id)
                    .try_fold(0_i64, |sum, lot| sum.checked_add(lot.quantity().units()))
                    .unwrap_or(i64::MAX)
            });
        if total == i64::MAX {
            return Err(failure(
                LiveRuntimeErrorCode::Overflow,
                "short quantity exceeds i64",
            ));
        }
        let max_single_lot = self
            .short_position_books
            .get(account_id)
            .and_then(|book| {
                book.lots()
                    .values()
                    .filter(|lot| lot.instrument_id() == instrument_id)
                    .map(|lot| lot.quantity().units())
                    .max()
            })
            .unwrap_or(0);
        let mut reserved = 0_i64;
        for order in self.accounts.orders().snapshot().orders() {
            if order.status().is_terminal()
                || order.side() != OrderSide::Buy
                || order.account_id() != account_id
                || order.instrument_id() != instrument_id
                || excluded_order_id == Some(order.order_id())
            {
                continue;
            }
            let Some(reservation) = self.reservation_for_order(order) else {
                continue;
            };
            if reservation.kind() != ReservationKind::CloseShort
                || reservation.state() != ReservationState::Held
            {
                continue;
            }
            reserved = reserved
                .checked_add(order.remaining_quantity().units())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "reserved short quantity overflow",
                    )
                })?;
        }
        let unreserved = total.checked_sub(reserved).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "reserved cover quantity exceeds short position",
            )
        })?;
        Ok(if limit_to_single_lot {
            unreserved.min(max_single_lot)
        } else {
            unreserved
        })
    }
    pub(super) fn require_account(&self, account_id: &str) -> Result<(), LiveRuntimeError> {
        if self.account_ids.contains(account_id) {
            Ok(())
        } else {
            Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                format!("unknown account {account_id}"),
            ))
        }
    }
}
