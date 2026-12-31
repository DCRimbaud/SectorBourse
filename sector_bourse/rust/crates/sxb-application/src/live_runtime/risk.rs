//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/live_runtime/risk.rs
//! Crate：sxb-application
//!
//! 职责：
//!   保证金容量、借券、强平、熔断与风险确认。
//!
//! 边界与不变量：
//!   仅通过 LiveCashStockRuntimeV1 的单一事务 facade 调用；方法在同一候选状态上校验并提交，
//!   失败不得留下半状态，公开类型与序列化格式由父模块统一维护。
//!
//! 最近修改：2026-12-24
//! SXB-RUST-FILE-HEADER:END

use super::*;

impl LiveCashStockRuntimeV1 {
    /// 在第一个新市场动作中把旧默认借券池费率迁移到当前默认，不触碰既有合同冻结费率。
    ///
    /// 恢复阶段保留旧池原值以维持旧快照哈希；只有随后产生新的已提交状态时才更新池费率。
    pub(super) fn normalize_legacy_borrow_pool_rates(&mut self) -> Result<(), LiveRuntimeError> {
        let policy = StockBorrowPoolPolicyV1::current_default().map_err(|error| {
            child(
                LiveRuntimeErrorCode::InvalidConfig,
                format!("stock borrow policy is invalid: {error}"),
            )
        })?;
        let legacy_default = RateBps::from_minor_units(500_000)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error.to_string()))?;
        if policy.daily_fee_rate() == legacy_default {
            return Ok(());
        }
        for pool in self.stock_borrow_pools.values_mut() {
            if pool.daily_fee_rate() == legacy_default {
                *pool = pool
                    .clone()
                    .with_daily_fee_rate(policy.daily_fee_rate())
                    .map_err(|error| {
                        child(
                            LiveRuntimeErrorCode::InvalidConfig,
                            format!("legacy stock borrow pool fee migration failed: {error}"),
                        )
                    })?;
            }
        }
        Ok(())
    }
    /// 结算一个账户的影子保证金容量预占；失败不修改 registry。
    pub fn settle_margin_capacity(
        &mut self,
        account_id: &str,
        command: &SettleCommandV1,
    ) -> Result<MarginCapacitySettleResultV1, LiveRuntimeError> {
        self.require_account(account_id)?;
        let mut candidate = self.margin_capacity.clone();
        let result = candidate.settle(account_id, command).map_err(|error| {
            failure(
                LiveRuntimeErrorCode::InvalidCommand,
                format!("margin capacity settlement failed: {error}"),
            )
        })?;
        self.margin_capacity = candidate;
        Ok(result)
    }
    /// 在当前 tick 召回一个账户的借券合同，冻结强制买券截止 tick。
    pub fn recall_borrow(
        &mut self,
        account_id: &str,
        borrow_id: &str,
        recall_tick: i64,
        buy_in_window_ticks: i64,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<StockBorrowRecallResultV1, LiveRuntimeError> {
        let mut candidate = self.clone();
        let result = candidate.recall_borrow_inner(
            account_id,
            borrow_id,
            recall_tick,
            buy_in_window_ticks,
            market,
        )?;
        candidate.validate_state_with_market(market)?;
        *self = candidate;
        Ok(result)
    }
    pub(super) fn recall_borrow_inner(
        &mut self,
        account_id: &str,
        borrow_id: &str,
        recall_tick: i64,
        buy_in_window_ticks: i64,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<StockBorrowRecallResultV1, LiveRuntimeError> {
        self.require_account(account_id)?;
        let current_tick = i64::try_from(market.ledger_tick())
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        if recall_tick != current_tick {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "recall tick must equal the current runtime tick",
            ));
        }
        let pool_id = self
            .stock_borrow_pools
            .values()
            .find(|pool| {
                pool.contracts().any(|contract| {
                    contract.borrow_id() == borrow_id && contract.account_id() == account_id
                })
            })
            .map(|pool| pool.pool_id().to_owned())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "borrow contract is not owned by the requested account",
                )
            })?;
        self.stock_borrow_pools
            .get_mut(&pool_id)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "borrow pool disappeared",
                )
            })?
            .recall_borrow(borrow_id, recall_tick, buy_in_window_ticks)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))
    }
    /// 在宽限期结束后用当前卖价强制买入回补整个剩余空头批次。
    pub fn execute_buy_in(
        &mut self,
        account_id: &str,
        borrow_id: &str,
        evidence_hash: String,
        execution_tick: u64,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<String, LiveRuntimeError> {
        self.require_account(account_id)?;
        if execution_tick != market.ledger_tick() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "buy-in tick must equal the current runtime tick",
            ));
        }
        let transaction_id = stable_id(
            "buy-in-transaction",
            &[borrow_id, &execution_tick.to_string()],
        );
        if self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, &transaction_id)
            .is_some()
        {
            self.validate_state_with_market(market)?;
            return Ok(transaction_id);
        }
        let mut candidate = self.clone();
        let instrument_id = candidate.borrow_instrument_id(account_id, borrow_id)?;
        candidate.cancel_close_short_orders_for_instrument(
            account_id,
            &instrument_id,
            "buy-in-priority",
            market,
        )?;
        candidate.require_buy_in_inner(
            account_id,
            borrow_id,
            evidence_hash,
            execution_tick,
            market,
        )?;
        let transaction_id =
            candidate.execute_buy_in_fill_inner(account_id, borrow_id, execution_tick, market)?;
        candidate.validate_state_with_market(market)?;
        *self = candidate;
        Ok(transaction_id)
    }
    pub(super) fn require_buy_in_inner(
        &mut self,
        account_id: &str,
        borrow_id: &str,
        evidence_hash: String,
        execution_tick: u64,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        self.require_account(account_id)?;
        if execution_tick != market.ledger_tick() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "buy-in tick must equal the current runtime tick",
            ));
        }
        let pool_id = self
            .stock_borrow_pools
            .values()
            .find(|pool| {
                pool.contracts().any(|contract| {
                    contract.borrow_id() == borrow_id && contract.account_id() == account_id
                })
            })
            .map(|pool| pool.pool_id().to_owned())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "buy-in borrow contract disappeared",
                )
            })?;
        let tick = i64::try_from(execution_tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        self.stock_borrow_pools
            .get_mut(&pool_id)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "buy-in borrow pool disappeared",
                )
            })?
            .require_buy_in(borrow_id, evidence_hash, tick)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))
    }
    pub(super) fn execute_buy_in_fill_inner(
        &mut self,
        account_id: &str,
        borrow_id: &str,
        execution_tick: u64,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<String, LiveRuntimeError> {
        if execution_tick != market.ledger_tick() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "buy-in fill tick must equal the current runtime tick",
            ));
        }
        let transaction_id = stable_id(
            "buy-in-transaction",
            &[borrow_id, &execution_tick.to_string()],
        );
        if self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, &transaction_id)
            .is_some()
        {
            return Ok(transaction_id);
        }
        let tick = i64::try_from(execution_tick)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        let pool_id = self
            .stock_borrow_pools
            .values()
            .find(|pool| {
                pool.contracts().any(|contract| {
                    contract.borrow_id() == borrow_id && contract.account_id() == account_id
                })
            })
            .map(|pool| pool.pool_id().to_owned())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "buy-in borrow contract disappeared",
                )
            })?;
        let lot = self
            .short_position_books
            .get(account_id)
            .and_then(|book| {
                book.lots()
                    .values()
                    .find(|lot| lot.borrow_id() == borrow_id)
            })
            .cloned()
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InsufficientPosition,
                    "buy-in has no matching short lot",
                )
            })?;
        let quote = market
            .quote(lot.instrument_id())
            .ok_or_else(|| failure(LiveRuntimeErrorCode::UnknownInstrument, lot.instrument_id()))?;
        let fill_price = quote.ask();
        let quantity = lot.quantity();
        let notional = checked_notional(fill_price, quantity)?;
        let fee = self
            .reservation_policy
            .fee_for(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let fill_id = stable_id("buy-in-fill", &[borrow_id, &execution_tick.to_string()]);
        let idempotency_key = stable_token(
            "live-buy-in-transaction",
            &[account_id, borrow_id, &execution_tick.to_string()],
        );
        let plan = ShortCoverFillPlanV1::create(
            ShortCoverFillInputV1::new(
                transaction_id.clone(),
                idempotency_key,
                fill_id,
                execution_tick,
                quantity,
                fill_price,
                fee,
                self.cash_balance(account_id)?,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?
            .with_loan_financing(self.certified_loan_capacity(account_id, market)?)
            .with_debt_financing(Money::from_minor_units(i64::MAX)),
            &lot,
        )
        .map_err(short_trade_failure)?;
        let mut short_book = self
            .short_position_books
            .get(account_id)
            .cloned()
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "buy-in short position book disappeared",
                )
            })?;
        short_book
            .apply_cover(plan.clone())
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        self.stock_borrow_pools
            .get_mut(&pool_id)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "buy-in borrow pool disappeared after recall",
                )
            })?
            .close_borrowed(
                borrow_id.to_owned(),
                stable_id("buy-in-close", &[borrow_id, &execution_tick.to_string()]),
                quantity,
                tick,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        self.accounts
            .commit_ledger_transaction(plan.transaction().clone())
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        self.short_position_books
            .insert(account_id.to_owned(), short_book);
        Ok(transaction_id)
    }
    /// 按当前交易日和干净标记价为借券合同计提一天费用。
    ///
    /// 费用先形成 `BORROW_FEE_EXPENSE` 与 `BORROW_FEE_PAYABLE`，不从现金或受限空头担保直接扣款。
    pub fn accrue_borrow_fee(
        &mut self,
        account_id: &str,
        borrow_id: &str,
        game_day: u64,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<StockBorrowAccrualResultV1, LiveRuntimeError> {
        let mut candidate = self.clone();
        let result = candidate.accrue_borrow_fee_inner(account_id, borrow_id, game_day, market)?;
        candidate.validate_state_with_market(market)?;
        *self = candidate;
        Ok(result)
    }
    pub(super) fn accrue_borrow_fee_inner(
        &mut self,
        account_id: &str,
        borrow_id: &str,
        game_day: u64,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<StockBorrowAccrualResultV1, LiveRuntimeError> {
        self.require_account(account_id)?;
        if game_day != market.day_id() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "borrow fee day must equal the current runtime day",
            ));
        }
        let pool_id = self
            .stock_borrow_pools
            .values()
            .find(|pool| {
                pool.contracts().any(|contract| {
                    contract.borrow_id() == borrow_id && contract.account_id() == account_id
                })
            })
            .map(|pool| pool.pool_id().to_owned())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "borrow fee contract is not owned by the requested account",
                )
            })?;
        let risk_mark = self
            .stock_borrow_pools
            .get(&pool_id)
            .and_then(|pool| {
                pool.contracts()
                    .find(|contract| contract.borrow_id() == borrow_id)
            })
            .map(|contract| contract.instrument_id().to_owned())
            .and_then(|instrument_id| market.quote(&instrument_id))
            .map(LiquiditySnapshot::clean_mark)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "borrow fee risk mark is unavailable",
                )
            })?;
        let result = self
            .stock_borrow_pools
            .get_mut(&pool_id)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "borrow fee pool disappeared",
                )
            })?
            .accrue_borrow_fee(borrow_id, game_day, risk_mark)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let fee = result.accrual().fee();
        if fee.minor_units() > 0 {
            let transaction_id = stable_id(
                "borrow-fee",
                &[account_id, borrow_id, &game_day.to_string()],
            );
            if result.status() == StockBorrowAccrualStatusV1::Applied {
                let transaction = Self::build_borrow_fee_transaction(
                    account_id,
                    borrow_id,
                    game_day,
                    market.ledger_tick(),
                    fee,
                )?;
                self.accounts
                    .commit_ledger_transaction(transaction)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
            } else {
                let existing = self
                    .accounts
                    .ledger()
                    .find_committed_transaction(account_id, &transaction_id)
                    .cloned()
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "replayed borrow fee is missing its ledger transaction",
                        )
                    })?;
                let expected = Self::build_borrow_fee_transaction(
                    account_id,
                    borrow_id,
                    game_day,
                    existing.tick(),
                    fee,
                )?;
                if existing != expected {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "replayed borrow fee ledger transaction differs",
                    ));
                }
            }
        }
        Ok(result)
    }
    pub(super) fn build_borrow_fee_transaction(
        account_id: &str,
        borrow_id: &str,
        game_day: u64,
        tick: u64,
        fee: Money,
    ) -> Result<LedgerTransaction, LiveRuntimeError> {
        let day = game_day.to_string();
        LedgerTransaction::new(
            stable_id("borrow-fee", &[account_id, borrow_id, &day]),
            account_id.to_owned(),
            stable_token("live-borrow-fee", &[account_id, borrow_id, &day]),
            tick,
            LedgerTransactionKind::BorrowFeeAccrual,
            LedgerStatus::Committed,
            Some(stable_id(
                "borrow-fee-event",
                &[account_id, borrow_id, &day],
            )),
            Some(format!("sector_bourse.borrow-fee/{borrow_id}/{game_day}")),
            None,
            None,
            vec![
                LedgerPosting::debit_posting(AccountCode::BorrowFeeExpense, fee)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                LedgerPosting::credit_posting(AccountCode::BorrowFeePayable, fee)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            ],
        )
        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))
    }
    pub(super) fn settle_borrow_fee_payable(
        &mut self,
        account_id: &str,
        game_day: u64,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let transaction_id = stable_id(
            "borrow-fee-settlement",
            &[account_id, &game_day.to_string()],
        );
        if self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, &transaction_id)
            .is_some()
        {
            return Ok(());
        }
        let projection = self.accounts.ledger().account_projection(account_id);
        let balance = projection.balance_of(AccountCode::BorrowFeePayable);
        let payable = balance
            .credit()
            .checked_sub(balance.debit())
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        if payable.minor_units() <= 0 {
            return Ok(());
        }
        let split = self.certified_obligation_payment_split(account_id, payable, market)?;
        let cash_paid = split.cash_paid;
        let loan_drawn = split.loan_drawn;
        let debt_rolled = split.debt_rolled;
        let mut postings = Vec::with_capacity(4);
        postings.push(
            LedgerPosting::debit_posting(AccountCode::BorrowFeePayable, payable)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
        );
        if cash_paid.minor_units() > 0 {
            postings.push(
                LedgerPosting::credit_posting(AccountCode::CashFree, cash_paid)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
        }
        if loan_drawn.minor_units() > 0 {
            postings.push(
                LedgerPosting::credit_posting(AccountCode::MarginLoan, loan_drawn)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
        }
        if debt_rolled.minor_units() > 0 {
            postings.push(
                LedgerPosting::credit_posting(AccountCode::Debt, debt_rolled)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
        }
        let day = game_day.to_string();
        let transaction = LedgerTransaction::new(
            transaction_id,
            account_id.to_owned(),
            stable_token("live-borrow-fee-settlement", &[account_id, &day]),
            market.ledger_tick(),
            LedgerTransactionKind::ObligationPayment,
            LedgerStatus::Committed,
            Some(stable_id(
                "borrow-fee-settlement-event",
                &[account_id, &day],
            )),
            Some(format!(
                "sector_bourse.borrow-fee-settlement/{account_id}/{game_day}"
            )),
            None,
            None,
            postings,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        self.accounts
            .commit_ledger_transaction(transaction)
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        Ok(())
    }
    pub(super) fn settle_borrow_day_end(
        &mut self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let game_day = market.day_id();
        let tick = i64::try_from(market.ledger_tick())
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        let fee_targets = self
            .stock_borrow_pools
            .values()
            .flat_map(StockBorrowPoolV1::contracts)
            .filter(|contract| contract.status() != StockBorrowContractStatusV1::Closed)
            .map(|contract| {
                (
                    contract.account_id().to_owned(),
                    contract.borrow_id().to_owned(),
                    contract.last_accrual_day(),
                )
            })
            .collect::<Vec<_>>();
        for (account_id, borrow_id, last_accrual_day) in fee_targets {
            if last_accrual_day != Some(game_day) {
                self.accrue_borrow_fee_inner(&account_id, &borrow_id, game_day, market)?;
            }
        }
        for account_id in self.account_ids.iter().cloned().collect::<Vec<_>>() {
            self.settle_borrow_fee_payable(&account_id, game_day, market)?;
            self.accrue_and_settle_financing_fee(&account_id, game_day, market)?;
        }

        // 日终先统一处理达到最早召回 tick 的活动合同；召回不立即成交，而是按两日宽限期
        // 写入 buy-in deadline，到期后再进入下方强制买回队列。
        let recall_targets = self
            .stock_borrow_pools
            .values()
            .flat_map(StockBorrowPoolV1::contracts)
            .filter(|contract| {
                contract.status() == StockBorrowContractStatusV1::Active
                    && contract.opened_tick() < tick
                    && contract.recall_eligible_tick() <= tick
            })
            .map(|contract| {
                (
                    contract.account_id().to_owned(),
                    contract.borrow_id().to_owned(),
                )
            })
            .collect::<Vec<_>>();
        let buy_in_window_ticks = i64::from(market.ticks_per_day())
            .checked_mul(2)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "buy-in window overflow"))?;
        for (account_id, borrow_id) in recall_targets {
            self.recall_borrow_inner(&account_id, &borrow_id, tick, buy_in_window_ticks, market)?;
        }

        let due_targets = self
            .stock_borrow_pools
            .values()
            .flat_map(StockBorrowPoolV1::contracts)
            .filter_map(|contract| {
                let deadline = contract.buy_in_deadline_tick()?;
                if deadline > tick {
                    return None;
                }
                let evidence = automatic_buy_in_evidence(contract.borrow_id(), deadline);
                let automatic = contract.status() == StockBorrowContractStatusV1::Recalled
                    || (contract.status() == StockBorrowContractStatusV1::BuyInRequired
                        && contract.buy_in_evidence_hash() == Some(evidence.as_str()));
                automatic.then(|| {
                    (
                        contract.account_id().to_owned(),
                        contract.borrow_id().to_owned(),
                        contract.instrument_id().to_owned(),
                        evidence,
                    )
                })
            })
            .collect::<Vec<_>>();
        for (account_id, borrow_id, instrument_id, evidence) in due_targets {
            // 强制买回会改变借券与空头 lot 基础；先撤销同标的全部活动回补单，防止客户回补
            // 继续按旧 FIFO lot 成交，再执行受证据约束的 BUY_IN。
            self.cancel_close_short_orders_for_instrument(
                &account_id,
                &instrument_id,
                "buy-in-priority",
                market,
            )?;
            self.require_buy_in_inner(
                &account_id,
                &borrow_id,
                evidence,
                market.ledger_tick(),
                market,
            )?;
            match self.execute_buy_in_fill_inner(
                &account_id,
                &borrow_id,
                market.ledger_tick(),
                market,
            ) {
                Ok(_) => {}
                Err(error) if error.code() == LiveRuntimeErrorCode::InsufficientCash => {
                    // 进入 BUY_IN_REQUIRED 后保留强制回补义务，避免现金不足冻结整个市场时钟。
                }
                Err(error) => return Err(error),
            }
        }
        for account_id in self.account_ids.iter().cloned().collect::<Vec<_>>() {
            self.accrue_debt_interest(&account_id, game_day, market)?;
            self.settle_interest_payable(&account_id, game_day, market)?;
        }
        Ok(())
    }
    pub(super) fn cancel_close_short_orders_for_instrument(
        &mut self,
        account_id: &str,
        instrument_id: &str,
        reason: &str,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        // CloseShort 订单当前只绑定账户和标的，成交器按 FIFO 选择空头批次。
        // 强制买券会改变 lot/borrow 基础，因此同一标的上的活动回补单必须先全部撤销。
        let active = self
            .accounts
            .orders()
            .snapshot()
            .orders()
            .iter()
            .filter(|order| {
                order.account_id() == account_id
                    && order.instrument_id() == instrument_id
                    && order.side() == OrderSide::Buy
                    && !order.status().is_terminal()
                    && self
                        .reservation_for_order(order)
                        .is_some_and(|reservation| {
                            reservation.kind() == ReservationKind::CloseShort
                        })
            })
            .map(|order| {
                (
                    order.order_id().to_owned(),
                    order.version(),
                    order.created_moment(),
                )
            })
            .collect::<Vec<_>>();
        for (order_id, version, created_moment) in active {
            let command = OrderCancelCommandV1::new(
                account_id.to_owned(),
                order_id.clone(),
                version,
                OrderStatus::Cancelled,
                OrderReasonCode::InstrumentSuspended,
                market.ledger_tick(),
                self.generation_id,
                stable_id(
                    reason,
                    &[
                        account_id,
                        instrument_id,
                        &order_id,
                        &created_moment.to_string(),
                    ],
                ),
                0,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            self.cancel(&command, market)?;
        }
        Ok(())
    }
    pub(super) fn borrow_instrument_id(
        &self,
        account_id: &str,
        borrow_id: &str,
    ) -> Result<String, LiveRuntimeError> {
        self.stock_borrow_pools
            .values()
            .flat_map(StockBorrowPoolV1::contracts)
            .find(|contract| {
                contract.account_id() == account_id && contract.borrow_id() == borrow_id
            })
            .map(|contract| contract.instrument_id().to_owned())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "borrow contract is not owned by the requested account",
                )
            })
    }
    pub(super) fn observe_risk_confirmations(
        &mut self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let tick = i64::try_from(market.execution_tick()?)
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        let policy_id = StockRiskPolicyV1::current_retail_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?
            .policy_id()
            .to_owned();
        for account_id in self.account_ids.iter().cloned().collect::<Vec<_>>() {
            let risk = self.stock_risk_result(&account_id, market)?;
            let StockRiskResultV1::Available(snapshot) = risk else {
                continue;
            };
            let risk_price_valid = self.risk_price_valid_for_account(&account_id, market)?;
            let snapshot_hash = self.risk_evidence_hash(&account_id, &snapshot, market)?;
            let evidence = LiquidationRiskEvidenceV1::new(tick, self.generation_id, snapshot_hash)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let input = LiquidationConfirmationInputV1::new(
                account_id.clone(),
                policy_id.clone(),
                snapshot.status(),
                evidence,
                risk_price_valid,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let mut state = self
                .risk_confirmation_states
                .get(&account_id)
                .cloned()
                .unwrap_or(
                    LiquidationConfirmationStateV1::new(
                        account_id.clone(),
                        policy_id.clone(),
                        LiquidationConfirmationPolicyV1::current_default(),
                    )
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?,
                );
            let result = state
                .observe(&input)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            if matches!(
                result.status(),
                LiquidationConfirmationStatusV1::NotBreached
                    | LiquidationConfirmationStatusV1::ResetByRecovery
            ) {
                self.risk_confirmation_states.remove(&account_id);
            } else {
                self.risk_confirmation_states.insert(account_id, state);
            }
        }
        Ok(())
    }
    pub(super) fn risk_price_valid_for_account(
        &self,
        account_id: &str,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<bool, LiveRuntimeError> {
        let tick = i64::try_from(market.ledger_tick())
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        let mut instruments = self
            .accounts
            .positions()
            .lots(account_id)
            .iter()
            .map(|lot| lot.instrument_id().to_owned())
            .collect::<Vec<_>>();
        if let Some(book) = self.short_position_books.get(account_id) {
            instruments.extend(
                book.lots()
                    .values()
                    .map(|lot| lot.instrument_id().to_owned()),
            );
        }
        instruments.sort_unstable();
        instruments.dedup();
        for instrument_id in &instruments {
            let state = self
                .circuit_breaker_states
                .get(instrument_id)
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!("circuit breaker state for {instrument_id} is missing"),
                    )
                })?;
            if state.last_tick() != Some(tick)
                || state.paused_until_tick().is_some_and(|until| tick < until)
            {
                return Ok(false);
            }
        }
        Ok(true)
    }
    pub(super) fn liquidation_risk_evidence(
        &self,
        account_id: &str,
        snapshot: &sxb_risk::StockRiskSnapshotV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<LiquidationRiskEvidenceV1, LiveRuntimeError> {
        // 风险快照的 as_of_tick、持仓标记年龄和估值都按外部 ledger tick 计量；强平计划的
        // 证据与预算必须沿用同一时间域。execution_tick 只用于确认状态机的子步 cadence 和
        // 证据哈希去重，不能让同一份风险快照携带两个不同的估值时刻。
        let tick = snapshot.as_of_tick();
        LiquidationRiskEvidenceV1::new(
            tick,
            self.generation_id,
            self.risk_evidence_hash(account_id, snapshot, market)?,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))
    }
    pub(super) fn liquidation_order_for_plan(
        &self,
        plan: &LiquidationPlanV1,
    ) -> Result<Option<OrderV2>, LiveRuntimeError> {
        let Some(batch) = plan.pending_batch() else {
            return Ok(None);
        };
        let expected_key = liquidation_order_key(plan.plan_id(), batch.batch_sequence());
        let mut found = None;
        for submission in self.accounts.orders().snapshot().submissions() {
            if submission.account_id() != plan.account_id()
                || submission.command().idempotency_key() != expected_key
            {
                continue;
            }
            if found.is_some() {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "liquidation plan has duplicate order submissions",
                ));
            }
            found = Some(
                self.accounts
                    .orders()
                    .order(plan.account_id(), submission.order_id())
                    .cloned()
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "liquidation plan submission is missing its order",
                        )
                    })?,
            );
        }
        Ok(found)
    }
    pub(super) fn close_liquidation_plan_pending(
        plan: &mut LiquidationPlanV1,
        reason: LiquidationRemainderCloseReasonV1,
    ) -> Result<bool, LiveRuntimeError> {
        let Some(batch) = plan.pending_batch() else {
            return Ok(false);
        };
        let sequence = batch.batch_sequence();
        plan.close_pending_remainder(
            sequence,
            stable_id(
                "liquidation-close",
                &[
                    plan.plan_id(),
                    &sequence.to_string(),
                    reason.persisted_name(),
                ],
            ),
            reason,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
        Ok(true)
    }
    pub(super) fn record_liquidation_plan_fills(
        &mut self,
        _market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        for account_id in self.account_ids.iter().cloned().collect::<Vec<_>>() {
            let Some(mut plan) = self.liquidation_plans.remove(&account_id) else {
                continue;
            };
            if plan.pending_batch().is_none() {
                self.liquidation_plans.insert(account_id, plan);
                continue;
            }
            let Some(order) = self.liquidation_order_for_plan(&plan)? else {
                // 批次可能已经冻结但订单提交尚未完成；保留它并用同一计划/序号重试，
                // 不能在这里创建第二笔订单。
                self.liquidation_plans.insert(account_id, plan);
                continue;
            };
            let mut batch_sequence = plan
                .pending_batch()
                .map(|batch| batch.batch_sequence())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "liquidation pending batch disappeared during fill reconciliation",
                    )
                })?;
            for fill in self.accounts.orders().snapshot().fills() {
                if fill.command().order_id() != order.order_id() {
                    continue;
                }
                let fill_id = fill.command().fill_id();
                if plan.has_applied_fill(fill_id) {
                    continue;
                }
                let current_sequence = plan
                    .pending_batch()
                    .map(|batch| batch.batch_sequence())
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "liquidation fill arrived after its batch was consumed",
                        )
                    })?;
                if current_sequence != batch_sequence {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "liquidation fill targets a different pending batch",
                    ));
                }
                plan.record_fill(
                    batch_sequence,
                    fill_id.to_owned(),
                    fill.command().proposal().executable_quantity(),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
                batch_sequence = current_sequence;
            }
            if plan.pending_batch().is_some() && order.status().is_terminal() {
                let reason = match order.status() {
                    OrderStatus::Completed => {
                        // 目标减仓量可能小于计划批次上限；订单按目标量全部成交后，
                        // 剩余批次必须显式关闭，否则下一次准备会误判为仍在执行。
                        LiquidationRemainderCloseReasonV1::TargetReached
                    }
                    OrderStatus::Cancelled | OrderStatus::PartiallyFilledCancelled => {
                        LiquidationRemainderCloseReasonV1::LiquidityStall
                    }
                    OrderStatus::Expired => LiquidationRemainderCloseReasonV1::Expired,
                    OrderStatus::Rejected => LiquidationRemainderCloseReasonV1::RiskGate,
                    _ => {
                        return Err(failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "liquidation order terminal state is unsupported",
                        ));
                    }
                };
                Self::close_liquidation_plan_pending(&mut plan, reason)?;
            }
            self.liquidation_plans.insert(account_id, plan);
        }
        Ok(())
    }
    pub(super) fn submit_confirmed_liquidation_batches(
        &mut self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<Vec<String>, LiveRuntimeError> {
        let mut order_ids = Vec::new();
        for account_id in self.account_ids.iter().cloned().collect::<Vec<_>>() {
            let Some(confirmation) = self.risk_confirmation_states.get(&account_id).cloned() else {
                self.cancel_active_liquidation_orders(&account_id, market)?;
                continue;
            };
            if !confirmation.is_confirmed() {
                self.cancel_active_liquidation_orders(&account_id, market)?;
                continue;
            }
            let confirmed_tick = confirmation.confirmed_tick().ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "confirmed liquidation state has no confirmed tick",
                )
            })?;
            if !self.risk_price_valid_for_account(&account_id, market)? {
                self.cancel_active_liquidation_orders(&account_id, market)?;
                continue;
            }
            let risk = self.stock_risk_result(&account_id, market)?;
            let StockRiskResultV1::Available(snapshot) = risk else {
                self.cancel_active_liquidation_orders(&account_id, market)?;
                continue;
            };
            if !snapshot.requires_liquidation() || snapshot.positions().is_empty() {
                self.cancel_active_liquidation_orders(&account_id, market)?;
                continue;
            }
            self.cancel_open_risk_orders_for_account(&account_id, market)?;

            let existing_plan = match self.liquidation_plans.get(&account_id).cloned() {
                Some(plan) if plan.status().is_active() => Some(plan),
                // Completed 计划只在风险已不再触发强平时形成；恢复阶段确认状态机已复位，
                // 后续再次确认代表新一轮违约。不能让执行子步 tick 与计划的外部估值 tick
                // 直接比较，否则时间域混用会错误复用或误拒新一轮强平计划。
                Some(plan) if plan.status() == sxb_risk::LiquidationPlanStatusV1::Completed => None,
                Some(_) => continue,
                None => None,
            };
            if let Some(plan) = existing_plan.as_ref() {
                if plan.pending_batch().is_some()
                    && self
                        .liquidation_order_for_plan(plan)?
                        .is_some_and(|order| !order.status().is_terminal())
                {
                    continue;
                }
            }

            let elapsed =
                market
                    .execution_tick()?
                    .checked_sub(u64::try_from(confirmed_tick).map_err(|_| {
                        failure(
                            LiveRuntimeErrorCode::SnapshotMismatch,
                            "confirmed liquidation tick is negative",
                        )
                    })?);
            if existing_plan
                .as_ref()
                .is_none_or(|plan| plan.pending_batch().is_none())
                && elapsed.is_none_or(|value| value.checked_rem(2) != Some(0))
            {
                continue;
            }
            let (order_id, updated_plan) = self.submit_liquidation_batch(
                &account_id,
                confirmed_tick,
                &snapshot,
                existing_plan,
                market,
            )?;
            if let Some(plan) = updated_plan {
                self.liquidation_plans.insert(account_id, plan);
            }
            if let Some(order_id) = order_id {
                order_ids.push(order_id);
            }
        }
        order_ids.sort();
        Ok(order_ids)
    }
    pub(super) fn reconcile_liquidation_lifecycle(
        &mut self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        for account_id in self.account_ids.iter().cloned().collect::<Vec<_>>() {
            let risk = self.stock_risk_result(&account_id, market)?;
            if matches!(
                &risk,
                StockRiskResultV1::Available(snapshot) if !snapshot.can_open_risk()
            ) {
                self.cancel_open_risk_orders_for_account(&account_id, market)?;
            }
            let risk_snapshot = match &risk {
                StockRiskResultV1::Available(snapshot) => Some(snapshot),
                StockRiskResultV1::Unavailable(_) => None,
            };
            let confirmed = self
                .risk_confirmation_states
                .get(&account_id)
                .is_some_and(LiquidationConfirmationStateV1::is_confirmed);
            let risk_price_valid = self.risk_price_valid_for_account(&account_id, market)?;
            let requires_liquidation =
                risk_snapshot.is_some_and(|snapshot| snapshot.requires_liquidation());
            let stop_plan = !confirmed || !risk_price_valid || !requires_liquidation;

            let Some(mut plan) = self.liquidation_plans.remove(&account_id) else {
                // 没有持久计划时，任何活动强平订单都是孤儿订单，不能继续执行。
                self.cancel_active_liquidation_orders(&account_id, market)?;
                continue;
            };

            let had_pending = plan.pending_batch().is_some();
            if stop_plan || plan.pending_batch().is_none() {
                self.cancel_active_liquidation_orders(&account_id, market)?;
            }
            if stop_plan && had_pending {
                Self::close_liquidation_plan_pending(
                    &mut plan,
                    LiquidationRemainderCloseReasonV1::RiskGate,
                )?;
            }
            if stop_plan && plan.status().is_active() {
                if let (Some(snapshot), true) = (risk_snapshot, risk_price_valid) {
                    let evidence = self.liquidation_risk_evidence(&account_id, snapshot, market)?;
                    plan.complete_if_target_reached(snapshot, &evidence)
                        .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
                }
            } else {
                self.cancel_open_risk_orders_for_account(&account_id, market)?;
            }
            self.liquidation_plans.insert(account_id, plan);
        }
        Ok(())
    }
    pub(super) fn is_liquidation_order(&self, order: &OrderV2) -> bool {
        self.accounts
            .orders()
            .snapshot()
            .submissions()
            .iter()
            .any(|submission| {
                submission.order_id() == order.order_id()
                    && submission
                        .command()
                        .idempotency_key()
                        .starts_with("liquidation-order-")
            })
    }
    pub(super) fn cancel_active_liquidation_orders(
        &mut self,
        account_id: &str,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let active = self
            .accounts
            .orders()
            .snapshot()
            .submissions()
            .iter()
            .filter(|submission| {
                submission.account_id() == account_id
                    && submission
                        .command()
                        .idempotency_key()
                        .starts_with("liquidation-order-")
            })
            .filter_map(|submission| {
                self.accounts
                    .orders()
                    .order(account_id, submission.order_id())
                    .filter(|order| !order.status().is_terminal())
                    .map(|order| {
                        (
                            order.order_id().to_owned(),
                            order.version(),
                            order.created_moment(),
                        )
                    })
            })
            .collect::<Vec<_>>();
        for (order_id, version, created_moment) in active {
            let command = OrderCancelCommandV1::new(
                account_id.to_owned(),
                order_id.clone(),
                version,
                OrderStatus::Cancelled,
                OrderReasonCode::InstrumentSuspended,
                market.ledger_tick(),
                self.generation_id,
                stable_id(
                    "liquidation-cancel",
                    &[account_id, &order_id, &created_moment.to_string()],
                ),
                0,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            self.cancel(&command, market)?;
        }
        Ok(())
    }
    pub(super) fn cancel_open_risk_orders_for_account(
        &mut self,
        account_id: &str,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let active = self
            .accounts
            .orders()
            .snapshot()
            .orders()
            .iter()
            .filter(|order| {
                order.account_id() == account_id
                    && !order.status().is_terminal()
                    && self
                        .reservation_for_order(order)
                        .is_some_and(|reservation| {
                            matches!(
                                reservation.kind(),
                                ReservationKind::OpenCashBuy
                                    | ReservationKind::OpenMarginLong
                                    | ReservationKind::OpenShort
                            )
                        })
            })
            .map(|order| {
                (
                    order.order_id().to_owned(),
                    order.version(),
                    order.created_moment(),
                )
            })
            .collect::<Vec<_>>();
        for (order_id, version, created_moment) in active {
            let command = OrderCancelCommandV1::new(
                account_id.to_owned(),
                order_id.clone(),
                version,
                OrderStatus::Cancelled,
                OrderReasonCode::InstrumentSuspended,
                market.ledger_tick(),
                self.generation_id,
                stable_id(
                    "liquidation-cancel-open-risk",
                    &[account_id, &order_id, &created_moment.to_string()],
                ),
                0,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            self.cancel(&command, market)?;
        }
        Ok(())
    }
    pub(super) fn liquidation_budget_snapshot(
        &self,
        snapshot: &sxb_risk::StockRiskSnapshotV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<LiquidationBudgetSnapshotV1, LiveRuntimeError> {
        // 预算快照必须与风险快照携带同一估值 tick，否则 LiquidationPlan 的同源校验会拒绝。
        let tick = snapshot.as_of_tick();
        let mut budgets = Vec::with_capacity(snapshot.positions().len());
        let mut budget_tokens = Vec::with_capacity(snapshot.positions().len());
        for position in snapshot.positions() {
            let quote = market.quote(position.instrument_id()).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::UnknownInstrument,
                    position.instrument_id(),
                )
            })?;
            let tick_consumed = market.tick_consumed(position.instrument_id())?;
            let day_consumed = market.day_consumed(position.instrument_id())?;
            let remaining_tick = quantity_remaining(
                quote.tick_budget().units(),
                tick_consumed,
                "liquidation tick budget",
            )?;
            let remaining_day = quantity_remaining(
                quote.daily_player_budget().units(),
                day_consumed,
                "liquidation day budget",
            )?;
            budgets.push((
                position.instrument_id().to_owned(),
                LiquidationInstrumentBudgetV1::new(
                    quote.lot_size_units(),
                    Quantity::from_units(remaining_tick)
                        .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
                    Quantity::from_units(remaining_day)
                        .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
            ));
            budget_tokens.push(format!(
                "{}:{}:{}:{}:{}",
                position.instrument_id(),
                quote.snapshot_hash(),
                quote.lot_size_units().units(),
                remaining_tick,
                remaining_day
            ));
        }
        let budget_refs = budget_tokens.iter().map(String::as_str).collect::<Vec<_>>();
        let budget_hash = stable_token("liquidation-budget", &budget_refs);
        LiquidationBudgetSnapshotV1::new(tick, budget_hash, budgets)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))
    }
    pub(super) fn create_liquidation_plan(
        &self,
        account_id: &str,
        confirmed_tick: i64,
        snapshot: &sxb_risk::StockRiskSnapshotV1,
        evidence: &LiquidationRiskEvidenceV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<Option<LiquidationPlanV1>, LiveRuntimeError> {
        let position_version = self.accounts.positions().committed_version(account_id);
        let position_hash = self
            .accounts
            .positions()
            .committed_payload_hash(account_id)
            .map_err(|error| child(LiveRuntimeErrorCode::PositionRejected, error))?;
        let mut largest_position_units = 0_i64;
        let mut maximum_lot_size = 1_i64;
        for position in snapshot.positions() {
            let signed_units = i64::try_from(position.signed_units().unsigned_abs())
                .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "position quantity"))?;
            largest_position_units = largest_position_units.max(signed_units);
            maximum_lot_size = maximum_lot_size.max(
                market
                    .quote(position.instrument_id())
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::UnknownInstrument,
                            position.instrument_id(),
                        )
                    })?
                    .lot_size_units()
                    .units(),
            );
        }
        let quarter_position = largest_position_units
            .checked_div(4)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "liquidation batch cap"))?;
        let maximum_batch_units = quarter_position.max(maximum_lot_size).max(1);
        let mut candidates = Vec::with_capacity(snapshot.positions().len());
        for position in snapshot.positions() {
            if position.initial_margin().minor_units() <= 0 {
                return Ok(None);
            }
            let quote = market.quote(position.instrument_id()).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::UnknownInstrument,
                    position.instrument_id(),
                )
            })?;
            let gap_raw = if position.is_long() {
                quote.clean_mark().raw().checked_sub(quote.bid().raw())
            } else {
                quote.ask().raw().checked_sub(quote.clean_mark().raw())
            }
            .filter(|value| *value >= 0)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "liquidation quote is inverted",
                )
            })?;
            let absolute_units = i64::try_from(position.signed_units().unsigned_abs())
                .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "position quantity"))?;
            let exit_cost = checked_multiply(gap_raw, absolute_units)
                .map(Money::from_minor_units)
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
            let evidence_hash = stable_token(
                "liquidation-position-evidence",
                &[
                    account_id,
                    position.instrument_id(),
                    &position.signed_units().to_string(),
                    &position_version.to_string(),
                    &position_hash,
                ],
            );
            let metrics = LiquidationRiskMetricsV1::new(
                Money::zero(),
                Money::zero(),
                exit_cost,
                Money::zero(),
                Money::zero(),
                Money::zero(),
                Money::zero(),
                RateBps::default(),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
            let recalled_buy_in = !position.is_long()
                && self.short_borrow_requires_buy_in(account_id, position.instrument_id());
            candidates.push(
                LiquidationCandidateV1::new(
                    position.instrument_id().to_owned(),
                    stable_id(
                        "liquidation-position",
                        &[account_id, position.instrument_id()],
                    ),
                    position.signed_units(),
                    position.initial_margin(),
                    position.maintenance_margin(),
                    metrics,
                    recalled_buy_in,
                    evidence_hash,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?,
            );
        }
        let execution_tick = market.execution_tick()?.to_string();
        let plan_id = stable_id(
            "liquidation-plan",
            &[
                account_id,
                &confirmed_tick.to_string(),
                &execution_tick,
                evidence.snapshot_hash(),
            ],
        );
        let maximum_batch_quantity = Quantity::from_units(maximum_batch_units)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        let policy = LiquidationPlanPolicyV1::new(maximum_batch_quantity, 2)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        let mut plan = LiquidationPlanV1::new(
            plan_id,
            account_id.to_owned(),
            LiquidationPlanCauseV1::MarginCall,
            snapshot,
            evidence.clone(),
            candidates,
            policy,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        plan.approve()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        Ok(Some(plan))
    }
    pub(super) fn submit_liquidation_batch(
        &mut self,
        account_id: &str,
        confirmed_tick: i64,
        snapshot: &sxb_risk::StockRiskSnapshotV1,
        existing_plan: Option<LiquidationPlanV1>,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(Option<String>, Option<LiquidationPlanV1>), LiveRuntimeError> {
        let valuation_tick = snapshot.as_of_tick();
        let evidence = self.liquidation_risk_evidence(account_id, snapshot, market)?;
        let budget = self.liquidation_budget_snapshot(snapshot, market)?;
        let mut plan = match existing_plan {
            Some(plan) => {
                if plan.account_id() != account_id {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "liquidation plan account differs from submission account",
                    ));
                }
                plan
            }
            None => {
                let Some(plan) = self.create_liquidation_plan(
                    account_id,
                    confirmed_tick,
                    snapshot,
                    &evidence,
                    market,
                )?
                else {
                    return Ok((None, None));
                };
                plan
            }
        };

        if let Some(order) = self.liquidation_order_for_plan(&plan)? {
            if !order.status().is_terminal() {
                return Ok((None, Some(plan)));
            }
            // 已终结订单应由成交/取消对账先行消费；若仍留在待执行批次中，
            // 本轮不创建第二笔订单，下一轮由对账路径明确关闭。
            return Ok((None, Some(plan)));
        }

        let batch = match plan
            .prepare_batch(snapshot, &budget, &evidence)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?
        {
            LiquidationBatchDecisionV1::Execute(batch) => *batch,
            LiquidationBatchDecisionV1::TargetReached
            | LiquidationBatchDecisionV1::Completed
            | LiquidationBatchDecisionV1::LiquidityStall(_) => return Ok((None, Some(plan))),
        };
        if batch.tick() != valuation_tick {
            let sequence = batch.batch_sequence();
            plan.discard_pending_batch(sequence)
                .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
            return Ok((None, Some(plan)));
        }
        let maximum_units = if batch.side() == sxb_risk::LiquidationSideV1::BuyToCover {
            let single_lot_units =
                self.maximum_single_short_lot_units(account_id, batch.instrument_id());
            if single_lot_units <= 0 {
                return Err(failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "short liquidation plan has no coverable lot",
                ));
            }
            batch.quantity().units().min(single_lot_units)
        } else {
            batch.quantity().units()
        };
        let target_units = liquidation_target_units(
            snapshot,
            batch.instrument_id(),
            maximum_units,
            batch.lot_size().units(),
        )?;
        if target_units <= 0 {
            let sequence = batch.batch_sequence();
            plan.discard_pending_batch(sequence)
                .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
            return Ok((None, Some(plan)));
        }
        let target_quantity = Quantity::from_units(target_units)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        let side = match batch.side() {
            sxb_risk::LiquidationSideV1::SellLong => OrderSide::Sell,
            sxb_risk::LiquidationSideV1::BuyToCover => OrderSide::Buy,
        };
        let command = OrderSubmissionCommandV1::new(
            account_id.to_owned(),
            batch.instrument_id().to_owned(),
            OrderType::Market,
            side,
            target_quantity,
            None,
            None,
            None,
            TimeInForce::Gtc,
            self.generation_id,
            liquidation_order_key(plan.plan_id(), batch.batch_sequence()),
            market.ledger_tick(),
            0,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let result = match batch.side() {
            sxb_risk::LiquidationSideV1::SellLong => self.submit(&command, market)?,
            sxb_risk::LiquidationSideV1::BuyToCover => self.submit_close_short(&command, market)?,
        };
        match result.status() {
            OrderCommandStatus::Accepted | OrderCommandStatus::Replayed => {
                let order_id = result
                    .order()
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "accepted liquidation order is missing its owner record",
                        )
                    })?
                    .order_id()
                    .to_owned();
                let order = self
                    .accounts
                    .orders()
                    .order(account_id, &order_id)
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "accepted liquidation order is missing after publication",
                        )
                    })?;
                let reservation = self.reservation_for_order(order).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "accepted liquidation order is missing its reservation",
                    )
                })?;
                if order.status().is_terminal() || reservation.state() != ReservationState::Held {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        format!(
                            "accepted liquidation order has status {:?} and reservation state {:?}",
                            order.status(),
                            reservation.state()
                        ),
                    ));
                }
                Ok((Some(order_id), Some(plan)))
            }
            OrderCommandStatus::Rejected => {
                let sequence = batch.batch_sequence();
                plan.discard_pending_batch(sequence)
                    .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
                Ok((None, Some(plan)))
            }
            _ => Err(failure(
                LiveRuntimeErrorCode::OrderRejected,
                "liquidation submission returned an unsupported command status",
            )),
        }
    }
    pub(super) fn short_borrow_requires_buy_in(
        &self,
        account_id: &str,
        instrument_id: &str,
    ) -> bool {
        self.stock_borrow_pools
            .values()
            .filter(|pool| pool.instrument_id() == instrument_id)
            .flat_map(StockBorrowPoolV1::contracts)
            .any(|contract| {
                contract.account_id() == account_id
                    && contract.remaining_quantity().units() > 0
                    && matches!(
                        contract.status(),
                        StockBorrowContractStatusV1::Recalled
                            | StockBorrowContractStatusV1::BuyInRequired
                    )
            })
    }
    pub(super) fn maximum_single_short_lot_units(
        &self,
        account_id: &str,
        instrument_id: &str,
    ) -> i64 {
        self.short_position_books
            .get(account_id)
            .into_iter()
            .flat_map(|book| book.lots().values())
            .filter(|lot| lot.instrument_id() == instrument_id)
            .map(|lot| lot.quantity().units())
            .max()
            .unwrap_or(0)
    }
    pub(super) fn risk_evidence_hash(
        &self,
        account_id: &str,
        snapshot: &sxb_risk::StockRiskSnapshotV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<String, LiveRuntimeError> {
        let execution_tick = market.execution_tick()?.to_string();
        let mut quote_evidence = String::new();
        for (instrument_id, state) in market.clock().lanes().markets() {
            let quote = state.snapshot();
            quote_evidence.push_str(instrument_id);
            quote_evidence.push('=');
            quote_evidence.push_str(quote.snapshot_hash());
            quote_evidence.push(';');
        }
        Ok(stable_token(
            "risk-evidence",
            &[
                account_id,
                snapshot.status().as_str(),
                &self.generation_id.to_string(),
                &market.day_id().to_string(),
                &execution_tick,
                &self
                    .accounts
                    .ledger()
                    .current_version(account_id)
                    .value()
                    .to_string(),
                &self.ledger_partition_hash(account_id)?,
                &self
                    .accounts
                    .positions()
                    .committed_version(account_id)
                    .to_string(),
                &self
                    .accounts
                    .positions()
                    .committed_payload_hash(account_id)
                    .map_err(|error| child(LiveRuntimeErrorCode::PositionRejected, error))?,
                &quote_evidence,
            ],
        ))
    }
    pub(super) fn margin_long_initial_margin(
        &self,
        notional: Money,
        leverage: MarginLeverageV1,
    ) -> Result<Money, LiveRuntimeError> {
        let units = mul_div_ceiling(
            notional.minor_units(),
            leverage.initial_margin_ppm(),
            RATE_PPM_UNIT_DENOMINATOR,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        Ok(Money::from_minor_units(units))
    }
    /// 返回成交时同时满足现金手续费预算与可选保证金容量预算的最大数量。
    ///
    /// <p>开仓订单提交时按当时报价冻结预占，但挂单可能跨 tick 成交；价格上涨后实际手续费或
    /// 实际初始保证金可能超过原预占。这里用与提交时相同的逐项向上取整公式做二分上界，调用方
    /// 据此缩减切片或在最小一手都放不下时撤单，绝不能把超额消费写进不可变的保证金预占条目。
    pub(super) fn open_risk_affordable_units(
        &self,
        maximum: i64,
        price: Price,
        fee_budget: Money,
        margin_budget: Option<Money>,
        leverage: MarginLeverageV1,
        policy: &OrderReservationPolicyV1,
    ) -> Result<i64, LiveRuntimeError> {
        max_units_where(maximum, |units| {
            let quantity = Quantity::from_units(units)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let notional = checked_notional(price, quantity)?;
            let fee = policy
                .fee_for(notional)
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            if fee > fee_budget {
                return Ok(false);
            }
            if let Some(margin_budget) = margin_budget {
                let required_margin = self.margin_long_initial_margin(notional, leverage)?;
                if required_margin > margin_budget {
                    return Ok(false);
                }
            }
            Ok(true)
        })
    }
    pub(super) fn maximum_margin_long_buy_quantity(
        &self,
        quote: &LiquiditySnapshot,
        reference_price: Price,
        leverage: MarginLeverageV1,
        available_margin: Money,
        cash_free: Money,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<Quantity, LiveRuntimeError> {
        let available_margin = Money::from_minor_units(available_margin.minor_units().max(0));
        let reserve_price =
            buffered_buy_price(reference_price, self.reservation_policy.price_buffer_bps())?;
        let mut low = 0_i64;
        let mut high = MAX_QUANTITY_UNITS;
        while low < high {
            let span = high
                .checked_sub(low)
                .and_then(|value| value.checked_add(1))
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "margin max-buy search span overflow",
                    )
                })?;
            let middle = low
                .checked_add(span.checked_div(2).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "margin max-buy search midpoint overflow",
                    )
                })?)
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "margin max-buy search midpoint overflow",
                    )
                })?;
            let quantity = Quantity::from_units(middle)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let trial = (|| -> Result<bool, LiveRuntimeError> {
                let principal = checked_notional(reserve_price, quantity)?;
                let fee = self
                    .reservation_policy
                    .fee_for(principal)
                    .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
                let impact = buy_impact_buffer(
                    reserve_price,
                    quantity,
                    market.project_execution_impact(
                        quote.instrument_id(),
                        OrderSide::Buy,
                        quantity,
                    )?,
                )?;
                let initial =
                    self.margin_long_initial_margin(money_add(principal, impact)?, leverage)?;
                let cash_required = money_add(fee, impact)?;
                let combined_required = money_add(initial, cash_required)?;
                Ok(combined_required <= available_margin && cash_required <= cash_free)
            })();
            match trial {
                Ok(true) => low = middle,
                Ok(false) => {
                    high = middle.checked_sub(1).ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "margin max-buy search lower bound overflow",
                        )
                    })?;
                }
                Err(error)
                    if matches!(
                        error.code(),
                        LiveRuntimeErrorCode::Overflow
                            | LiveRuntimeErrorCode::OrderRejected
                            | LiveRuntimeErrorCode::InvalidMarketState
                    ) =>
                {
                    // 试探数量过大导致的名义金额/费用/冲击溢出只说明该试探点不可买，
                    // 不能中断整次二分搜索并让界面误判为“无法计算保证金”。
                    high = middle.checked_sub(1).ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "margin max-buy search lower bound overflow",
                        )
                    })?;
                }
                Err(error) => return Err(error),
            }
        }
        Quantity::from_units(low)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))
    }
    pub(super) fn estimated_margin_long_liquidation_price(
        &self,
        entry_price: Price,
        leverage: MarginLeverageV1,
    ) -> Result<Option<Price>, LiveRuntimeError> {
        let initial_ppm = leverage.initial_margin_ppm();
        let liquidation_ppm = leverage.liquidation_margin_ppm();
        if initial_ppm >= RATE_PPM_UNIT_DENOMINATOR || liquidation_ppm >= RATE_PPM_UNIT_DENOMINATOR
        {
            return Ok(None);
        }
        let borrowed_ppm = RATE_PPM_UNIT_DENOMINATOR
            .checked_sub(initial_ppm)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidConfig,
                    "initial margin exceeds the unit denominator",
                )
            })?;
        let remaining_equity_ppm = RATE_PPM_UNIT_DENOMINATOR
            .checked_sub(liquidation_ppm)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidConfig,
                    "liquidation margin exceeds the unit denominator",
                )
            })?;
        let raw = mul_div_ceiling(entry_price.raw(), borrowed_ppm, remaining_equity_ppm)
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        if raw <= 0 {
            return Ok(None);
        }
        Price::from_raw(raw)
            .map(Some)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))
    }
    pub(super) fn margin_long_repayment_for_allocations(
        &self,
        account_id: &str,
        instrument_id: &str,
        allocations: &[LotAllocationV1],
    ) -> Result<Money, LiveRuntimeError> {
        let lots = self
            .accounts
            .positions()
            .lots(account_id)
            .iter()
            .filter(|lot| lot.instrument_id() == instrument_id)
            .map(|lot| (lot.lot_id(), lot))
            .collect::<BTreeMap<_, _>>();
        let mut repayment = Money::zero();
        for allocation in allocations {
            let lot = lots.get(allocation.lot_id.as_str()).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "sell allocation references a missing lot",
                )
            })?;
            let Some(fill) = self.accounts.orders().fill_by_id(lot.source_fill_id()) else {
                continue;
            };
            let order = self
                .accounts
                .orders()
                .order(account_id, fill.command().order_id())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "margin-financed lot references a missing order",
                    )
                })?;
            let reservation = self.reservation_for_order(order).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "margin-financed lot references a missing reservation",
                )
            })?;
            if reservation.kind() != ReservationKind::OpenMarginLong {
                continue;
            }
            let amount = checked_multiply(lot.cost_per_unit().minor_units(), allocation.taken)
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
            repayment = repayment
                .checked_add(Money::from_minor_units(amount))
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        }
        let projection = self.accounts.ledger().account_projection(account_id);
        let loan_balance = projection.balance_of(AccountCode::MarginLoan);
        let outstanding = loan_balance
            .credit()
            .checked_sub(loan_balance.debit())
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        if repayment > outstanding {
            return Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "margin-financed lot repayment exceeds the account loan",
            ));
        }
        Ok(repayment)
    }
    /// 返回持久化终止回执数量。
    #[must_use]
    pub fn termination_receipt_count(&self) -> usize {
        self.termination_receipts.len()
    }
    pub(super) fn current_circuit_breaker_access(
        &self,
        instrument_id: &str,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<CircuitBreakerAccessV1, LiveRuntimeError> {
        let state = self
            .circuit_breaker_states
            .get(instrument_id)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    format!("circuit breaker state for {instrument_id} is missing"),
                )
            })?;
        circuit_breaker_access(state, market.ledger_tick(), market.day_id())
    }
    pub(crate) fn circuit_breaker_evidence_hash(
        &self,
        instrument_id: &str,
        state: &CircuitBreakerStateV1,
    ) -> Result<String, LiveRuntimeError> {
        let encoded = encode_circuit_breaker_state(state)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
        Ok(stable_token(
            "circuit-breaker-evidence",
            &[instrument_id, &encoded],
        ))
    }
    /// 返回当前可用现金用于一个账户。
    pub fn cash_balance(&self, account_id: &str) -> Result<Money, LiveRuntimeError> {
        self.require_account(account_id)?;
        self.accounts
            .ledger()
            .account_projection(account_id)
            .balance_of(AccountCode::CashFree)
            .net_debit()
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))
    }
    /// 判断指定账户是否已提交某笔账本交易。
    pub fn has_committed_transaction(
        &self,
        account_id: &str,
        transaction_id: &str,
    ) -> Result<bool, LiveRuntimeError> {
        self.require_account(account_id)?;
        Ok(self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, transaction_id)
            .is_some())
    }
    /// 返回一个账户当前可用且扣除订单预占后的现金。
    pub fn cash_free_and_reserved(
        &self,
        account_id: &str,
    ) -> Result<(Money, Money), LiveRuntimeError> {
        self.require_account(account_id)?;
        let projection = self.accounts.ledger().account_projection(account_id);
        let free = projection
            .balance_of(AccountCode::CashFree)
            .net_debit()
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        let reserved = projection
            .balance_of(AccountCode::CashReservedOrder)
            .net_debit()
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        Ok((free, reserved))
    }
    /// 按稳定账本顺序返回五个已提交现金分桶。
    ///
    /// 顺序为 FREE、RESERVED_ORDER、RESTRICTED_SHORT、SETTLEMENT_HOLDBACK、PAYABLE_RESERVE。
    pub fn cash_buckets(&self, account_id: &str) -> Result<[Money; 5], LiveRuntimeError> {
        self.require_account(account_id)?;
        let projection = self.accounts.ledger().account_projection(account_id);
        let buckets = [
            AccountCode::CashFree,
            AccountCode::CashReservedOrder,
            AccountCode::CashRestrictedShort,
            AccountCode::CashSettlementHoldback,
            AccountCode::CashPayableReserve,
        ];
        let mut result = [Money::zero(); 5];
        for (index, account_code) in buckets.into_iter().enumerate() {
            let value = projection
                .balance_of(account_code)
                .net_debit()
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
            result[index] = value;
        }
        Ok(result)
    }
    /// 预览商品 LONG 开仓；不修改 book、账本或策略。
    pub fn preview_commodity_open(
        &self,
        account_id: &str,
        commodity: &CommodityKeyV1,
        side: CommodityPositionSideV1,
        quantity: Quantity,
        evidence: CommodityMarketEvidenceV1<'_>,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<CommodityTradePreviewV1, LiveRuntimeError> {
        self.require_account(account_id)?;
        require_commodity_long(side)?;
        let resolved = self.resolve_commodity_open(commodity, quantity, evidence, market)?;
        let command = self.commodity_open_command(
            self.unique_commodity_preview_request_id(account_id, CommodityCashflowKindV1::Open),
            account_id,
            &resolved,
            evidence,
            market,
        )?;
        let mut book = self.commodity_contract_book.clone();
        let outcome = book
            .open(&command, &resolved.contract_policy, &resolved.margin_policy)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        self.commodity_trade_preview(account_id, outcome.intent(), &resolved.contract)
    }
}

pub(super) fn quote_side_price(quote: &LiquiditySnapshot, side: OrderSide) -> Price {
    match side {
        OrderSide::Buy => quote.ask(),
        OrderSide::Sell => quote.bid(),
    }
}
pub(super) fn apply_impact_to_price(
    price: Price,
    side: OrderSide,
    impact: RateBps,
) -> Result<Price, LiveRuntimeError> {
    let delta = mul_div_ceiling(
        price.raw(),
        impact.minor_units(),
        RATE_BPS_RATIO_DENOMINATOR,
    )
    .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    let moved = match side {
        OrderSide::Buy => price.raw().checked_add(delta),
        OrderSide::Sell => price.raw().checked_sub(delta),
    }
    .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "impacted price overflow"))?;
    Price::from_raw(moved.max(1))
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))
}
/// 买入预占的冲击缓冲按实际成交价的逐单位向上取整差额乘以数量，避免总本金取整不足。
pub(super) fn buy_impact_buffer(
    base_price: Price,
    quantity: Quantity,
    impact_bps: RateBps,
) -> Result<Money, LiveRuntimeError> {
    if quantity.units() <= 0 || impact_bps.minor_units() <= 0 {
        return Ok(Money::zero());
    }
    let impacted = apply_impact_to_price(base_price, OrderSide::Buy, impact_bps)?;
    let delta_raw = impacted
        .raw()
        .checked_sub(base_price.raw())
        .unwrap_or(0)
        .max(0);
    if delta_raw == 0 {
        return Ok(Money::zero());
    }
    let unit_delta = Price::from_raw(delta_raw)
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error.to_string()))?;
    checked_notional(unit_delta, quantity)
}
pub(super) fn buffered_buy_price(price: Price, buffer: RateBps) -> Result<Price, LiveRuntimeError> {
    if buffer.minor_units() < 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidConfig,
            "price buffer must be non-negative",
        ));
    }
    let multiplier = RATE_BPS_RATIO_DENOMINATOR
        .checked_add(buffer.minor_units())
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "buffered price multiplier overflow",
            )
        })?;
    let raw = mul_div_ceiling(price.raw(), multiplier, RATE_BPS_RATIO_DENOMINATOR)
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    Price::from_raw(raw).map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))
}
pub(super) fn apply_bps_ceiling(
    amount: Money,
    rate: RateBps,
    label: &str,
) -> Result<Money, LiveRuntimeError> {
    if rate.minor_units() < 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidConfig,
            format!("{label} rate must be non-negative"),
        ));
    }
    let raw = mul_div_ceiling(
        amount.minor_units(),
        rate.minor_units(),
        RATE_BPS_RATIO_DENOMINATOR,
    )
    .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    Ok(Money::from_minor_units(raw))
}
pub(super) fn rate_amount_bps(amount: Money, rate_bps: i64) -> Result<Money, LiveRuntimeError> {
    if amount.is_negative() || rate_bps < 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidConfig,
            "borrow rate amount inputs must be non-negative",
        ));
    }
    let raw = mul_div_ceiling(amount.minor_units(), rate_bps, RATE_BPS_RATIO_DENOMINATOR)
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    Ok(Money::from_minor_units(raw))
}
pub(super) fn rate_amount_ppm(amount: Money, rate_ppm: i64) -> Result<Money, LiveRuntimeError> {
    if amount.is_negative() || rate_ppm < 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidConfig,
            "margin rate amount inputs must be non-negative",
        ));
    }
    let raw = mul_div_ceiling(amount.minor_units(), rate_ppm, RATE_PPM_UNIT_DENOMINATOR)
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    Ok(Money::from_minor_units(raw))
}
/// 在单调可成交区间内二分查找满足条件的最大单位数；0 始终作为安全下界。
fn max_units_where(
    maximum: i64,
    mut acceptable: impl FnMut(i64) -> Result<bool, LiveRuntimeError>,
) -> Result<i64, LiveRuntimeError> {
    let mut low = 0_i64;
    let mut high = maximum;
    while low < high {
        let delta = high.checked_sub(low).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "affordability range overflow",
            )
        })?;
        let midpoint = low
            .checked_add(
                delta.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "affordability midpoint overflow",
                    )
                })? / 2,
            )
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "affordability midpoint overflow",
                )
            })?;
        if acceptable(midpoint)? {
            low = midpoint;
        } else {
            high = midpoint.checked_sub(1).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "affordability decrement failed",
                )
            })?;
        }
    }
    Ok(low)
}
/// 返回同时覆盖成交本金与手续费时，给定现金预算最多可买的数量。
pub(super) fn affordable_units(
    maximum: i64,
    price: Price,
    budget: Money,
    policy: &OrderReservationPolicyV1,
) -> Result<i64, LiveRuntimeError> {
    max_units_where(maximum, |units| {
        let quantity = Quantity::from_units(units)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let notional = checked_notional(price, quantity)?;
        let fee = policy
            .fee_for(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        Ok(money_add(notional, fee)? <= budget)
    })
}
/// 返回只从现金账户支付手续费时，给定现金预算最多可成交的数量。
///
/// 保证金多头和空头开仓的本金不占现金，只有手续费受 `CashFree` 约束。
pub(super) fn fee_affordable_units(
    maximum: i64,
    price: Price,
    budget: Money,
    policy: &OrderReservationPolicyV1,
) -> Result<i64, LiveRuntimeError> {
    max_units_where(maximum, |units| {
        let quantity = Quantity::from_units(units)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let notional = checked_notional(price, quantity)?;
        let fee = policy
            .fee_for(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        Ok(fee <= budget)
    })
}

pub(super) fn liquidation_target_units(
    snapshot: &sxb_risk::StockRiskSnapshotV1,
    instrument_id: &str,
    maximum_units: i64,
    lot_size: i64,
) -> Result<i64, LiveRuntimeError> {
    let position = snapshot
        .positions()
        .iter()
        .find(|position| position.instrument_id() == instrument_id)
        .ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "liquidation target instrument is missing",
            )
        })?;
    let equity = snapshot.margin_equity().minor_units();
    let target_rate = snapshot.policy().liquidation_target_margin_rate().ppm();
    if equity <= 0 || target_rate <= 0 {
        let position_units = i64::try_from(position.signed_units().unsigned_abs())
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "position quantity"))?;
        return align_down(maximum_units.min(position_units), lot_size);
    }
    // 目标是权益相对总敞口恢复到强平目标率；初始保证金还需乘策略的初始保证金率，
    // 不能把“权益 / 目标率”直接当作初始保证金，否则会低估应减仓规模。
    let initial_margin_rate = snapshot.policy().initial_margin_rate().ppm();
    let desired_initial_margin = mul_div_ceiling(equity, initial_margin_rate, target_rate)
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    let current_initial_margin = snapshot.initial_margin().minor_units();
    if current_initial_margin <= desired_initial_margin {
        return align_down(maximum_units, lot_size);
    }
    let initial_margin_reduction = current_initial_margin
        .checked_sub(desired_initial_margin)
        .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "liquidation margin gap"))?;
    let buffered_reduction = mul_div_ceiling(initial_margin_reduction, 11_000, 10_000)
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    let position_units = i64::try_from(position.signed_units().unsigned_abs())
        .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "position quantity"))?;
    if position_units <= 0 || position.initial_margin().minor_units() <= 0 {
        return Ok(0);
    }
    let initial_margin_per_unit =
        mul_div_ceiling(position.initial_margin().minor_units(), 1, position_units)
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    let required_units = mul_div_ceiling(buffered_reduction, 1, initial_margin_per_unit)
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
    let bounded = required_units
        .min(maximum_units)
        .min(position_units)
        .max(lot_size);
    align_down(bounded, lot_size)
}
pub(super) fn initial_circuit_breaker_states(
    quotes: &[LiquiditySnapshot],
    tick: u64,
    day_id: u64,
) -> Result<Vec<CircuitBreakerStateV1>, LiveRuntimeError> {
    let policy = CircuitBreakerPolicyV1::current_default()
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
    let tick = i64::try_from(tick)
        .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
    let mut states = Vec::with_capacity(quotes.len());
    for quote in quotes {
        let mut state = CircuitBreakerStateV1::new(quote.instrument_id().to_owned(), policy)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        state
            .observe_market_quote(tick, day_id, quote.clean_mark(), quote.bid(), quote.ask())
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
        states.push(state);
    }
    Ok(states)
}
pub(super) fn restore_circuit_breaker_states(
    quotes: &BTreeMap<String, LiquiditySnapshot>,
    mut states: BTreeMap<String, CircuitBreakerStateV1>,
    tick: u64,
    day_id: u64,
) -> Result<BTreeMap<String, CircuitBreakerStateV1>, LiveRuntimeError> {
    let policy = CircuitBreakerPolicyV1::current_default()
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
    let tick_i64 = i64::try_from(tick)
        .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
    for (instrument_id, quote) in quotes {
        match states.get(instrument_id) {
            Some(state) => {
                if state.policy() != policy
                    || state.last_tick().is_some_and(|value| value > tick_i64)
                    || state.last_day().is_some_and(|value| value > day_id)
                {
                    return Err(failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        format!("circuit breaker state {instrument_id} is outside the runtime"),
                    ));
                }
            }
            None => {
                let mut state = CircuitBreakerStateV1::new(instrument_id.clone(), policy)
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
                state
                    .observe_market_quote(
                        tick_i64,
                        day_id,
                        quote.clean_mark(),
                        quote.bid(),
                        quote.ask(),
                    )
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
                states.insert(instrument_id.clone(), state);
            }
        }
    }
    states.retain(|instrument_id, _| quotes.contains_key(instrument_id));
    Ok(states)
}
pub(super) fn circuit_breaker_access(
    state: &CircuitBreakerStateV1,
    tick: u64,
    day_id: u64,
) -> Result<CircuitBreakerAccessV1, LiveRuntimeError> {
    let tick_i64 = i64::try_from(tick)
        .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
    if state
        .paused_until_tick()
        .is_some_and(|until| tick_i64 < until)
    {
        return Ok(CircuitBreakerAccessV1 {
            allow_market_open: false,
            allow_limit_open: false,
            allow_risk_reduction: true,
        });
    }
    if state.daily_limit_day() == Some(day_id)
        || state
            .cooldown_until_day()
            .is_some_and(|until| day_id < until)
    {
        return Ok(CircuitBreakerAccessV1 {
            allow_market_open: false,
            allow_limit_open: true,
            allow_risk_reduction: true,
        });
    }
    Ok(CircuitBreakerAccessV1 {
        allow_market_open: true,
        allow_limit_open: true,
        allow_risk_reduction: true,
    })
}
pub(super) struct CircuitBreakerAccessV1 {
    pub(super) allow_market_open: bool,
    pub(super) allow_limit_open: bool,
    pub(super) allow_risk_reduction: bool,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn legacy_50bps_borrow_pools_restore_unchanged_and_migrate_on_first_market_tick(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut result = crate::live_market_session_tests::bootstrap(1)?;
        let legacy = RateBps::from_minor_units(500_000)?;
        let mut snapshot = result.runtime.capture_snapshot()?;
        for pool in snapshot.stock_borrow_pools.values_mut() {
            *pool = pool.clone().with_daily_fee_rate(legacy)?;
        }
        snapshot.state_hash = crate::live_runtime_codec::compute_state_hash(&snapshot)?;
        let mut restored = LiveCashStockRuntimeV1::restore(snapshot, result.market_state.view())?;
        assert!(restored
            .stock_borrow_pools
            .values()
            .all(|pool| pool.daily_fee_rate() == legacy));

        restored.execute_market_tick(&mut result.market_state)?;
        let current = StockBorrowPoolPolicyV1::current_default()?.daily_fee_rate();
        assert!(restored
            .stock_borrow_pools
            .values()
            .all(|pool| pool.daily_fee_rate() == current));
        Ok(())
    }

    #[test]
    fn unrealized_gain_does_not_inflate_runtime_margin_or_max_buy(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let result = crate::live_market_session_tests::bootstrap(1)?;
        let account_id = "acct-margin-gain";
        let instrument_id = "equity:aaa";
        let generation = GenerationId::parse("0000000001")?;
        let market = result.market_state;
        let policy = OrderReservationPolicyV1::new(
            "margin-gain-preview".to_owned(),
            RateBps::default(),
            RateBps::default(),
            RateBps::default(),
            Money::zero(),
        )?;
        let lot = PositionLotV1::new(
            "margin-gain-lot".to_owned(),
            instrument_id.to_owned(),
            500,
            0,
            Money::from_whole_credits(8)?,
            "margin-gain-fill".to_owned(),
        )?;
        let account = crate::LiveAccountBootstrapV1::new(
            account_id.to_owned(),
            Money::from_whole_credits(3_500)?,
            vec![lot],
        )?;
        let config = crate::LiveCashStockConfigV1::new(generation, 16, policy, vec![account])?;
        let mut runtime = LiveCashStockRuntimeV1::initialize(config, market.view())?;
        let loan = Money::from_whole_credits(5_025)?;
        let borrowing = LedgerTransaction::new(
            "margin-gain-loan".to_owned(),
            account_id.to_owned(),
            "margin-gain-loan-key".to_owned(),
            market.ledger_tick(),
            LedgerTransactionKind::TradeSettlement,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            vec![
                LedgerPosting::debit_posting(AccountCode::ExternalFleet, loan)?,
                LedgerPosting::credit_posting(AccountCode::MarginLoan, loan)?,
            ],
        )?;
        runtime.accounts.commit_ledger_transaction(borrowing)?;
        runtime.validate_state_with_market(market.view())?;

        let StockRiskResultV1::Available(risk) =
            runtime.stock_risk_result(account_id, market.view())?
        else {
            return Err("margin gain risk snapshot is unavailable".into());
        };
        assert_eq!(risk.margin_equity(), Money::from_whole_credits(3_425)?);
        assert_eq!(risk.initial_margin(), Money::from_whole_credits(2_475)?);
        assert_eq!(
            risk.available_margin(),
            Money::zero(),
            "unrealized gain must not increase new-position margin"
        );

        let probe = OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
            account_id.to_owned(),
            instrument_id.to_owned(),
            OrderType::Market,
            OrderSide::Buy,
            Quantity::from_units(1)?,
            None,
            None,
            None,
            TimeInForce::Gtc,
            generation,
            "margin-gain-probe".to_owned(),
            market.ledger_tick(),
            0,
            None,
            MarginLeverageV1::from_half_units(10)?,
            OrderFillPolicy::RemainingActive,
        )?;
        let quote = market
            .view()
            .quote(instrument_id)
            .ok_or("margin gain quote is missing")?;
        let max_buy_units = runtime
            .maximum_margin_long_buy_quantity(
                quote,
                quote.ask(),
                MarginLeverageV1::from_half_units(10)?,
                risk.available_margin(),
                runtime.cash_balance(account_id)?,
                market.view(),
            )?
            .units();
        assert_eq!(
            max_buy_units, 0,
            "max-buy calculation must return zero when only unrealized gain exists"
        );
        assert_eq!(
            runtime
                .preview_margin_long(&probe, market.view())
                .map(|_| ())
                .map_err(|error| error.code()),
            Err(LiveRuntimeErrorCode::InsufficientMargin),
            "an actual new order must still be rejected when available margin is zero"
        );
        Ok(())
    }
}
