//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/live_runtime/ledger.rs
//! Crate：sxb-application
//!
//! 职责：
//!   账本提交、债务、钱包短事务与账本查询。
//!
//! 边界与不变量：
//!   仅通过 LiveCashStockRuntimeV1 的单一事务 facade 调用；方法在同一候选状态上校验并提交，
//!   失败不得留下半状态，公开类型与序列化格式由父模块统一维护。
//!
//! 最近修改：2026-12-24
//! SXB-RUST-FILE-HEADER:END

use super::*;

impl LiveCashStockRuntimeV1 {
    /// 提交一笔由 NPC 分红 claim 计划生成的账本交易。
    ///
    /// 只接受 `DividendAccrual` 或 `DividendPayment`；交易仍然通过候选账本、状态闭包和
    /// 原子发布路径提交，不能让分红层直接修改现金、应收或债务科目。
    pub fn commit_dividend_transaction(
        &mut self,
        transaction: LedgerTransaction,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<CommitResult, LiveRuntimeError> {
        self.commit_ledger_transaction_for_kinds(
            transaction,
            &[
                LedgerTransactionKind::DividendAccrual,
                LedgerTransactionKind::DividendPayment,
            ],
            "dividend command accepts DIVIDEND_ACCRUAL or DIVIDEND_PAYMENT only",
            market,
        )
    }
    pub(super) fn commit_fund_settlement_plan(
        &mut self,
        plan: &FundSettlementLedgerPlanV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<CommitResult, LiveRuntimeError> {
        self.commit_ledger_transaction_for_kinds(
            plan.transaction().clone(),
            &[LedgerTransactionKind::TradeSettlement],
            "fund settlement command accepts TRADE_SETTLEMENT only",
            market,
        )
    }
    pub(super) fn commit_ledger_transaction_for_kinds(
        &mut self,
        transaction: LedgerTransaction,
        allowed_kinds: &[LedgerTransactionKind],
        rejection: &'static str,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<CommitResult, LiveRuntimeError> {
        self.require_account(transaction.account_id())?;
        if transaction.status() != LedgerStatus::Committed {
            return Err(failure(
                LiveRuntimeErrorCode::LedgerRejected,
                "ledger transaction must be COMMITTED",
            ));
        }
        if !allowed_kinds.contains(&transaction.kind()) {
            return Err(failure(LiveRuntimeErrorCode::LedgerRejected, rejection));
        }
        let mut candidate = self.clone();
        let result = candidate
            .accounts
            .commit_ledger_transaction(transaction)
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        if result == CommitResult::Committed {
            candidate.validate_state_with_market(market)?;
            *self = candidate;
        }
        Ok(result)
    }
    #[allow(clippy::too_many_arguments)]
    pub(super) fn prepare_commodity_open_candidate(
        &self,
        client_request_id: &str,
        account_id: &str,
        commodity: &CommodityKeyV1,
        side: CommodityPositionSideV1,
        quantity: Quantity,
        evidence: CommodityMarketEvidenceV1<'_>,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(Self, CommodityTradeOutcomeV1), LiveRuntimeError> {
        self.require_account(account_id)?;
        require_commodity_long(side)?;
        let client_request_id =
            require_identifier(client_request_id.to_owned(), "clientRequestId", 128)?;
        let resolved = self.resolve_commodity_open(commodity, quantity, evidence, market)?;
        let command = self.commodity_open_command(
            client_request_id,
            account_id,
            &resolved,
            evidence,
            market,
        )?;
        let mut candidate = self.clone();
        candidate.commodity_contract_policy = resolved.contract_policy.clone();
        candidate.commodity_margin_policy = resolved.margin_policy.clone();
        let outcome = candidate
            .commodity_contract_book
            .open(&command, &resolved.contract_policy, &resolved.margin_policy)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        candidate.commit_commodity_intent(outcome.intent(), outcome.status())?;
        Ok((candidate, outcome))
    }
    /// 使用自由现金偿还无担保债务。
    ///
    /// 交易只减少 `DEBT` 与 `CASH_FREE`，不会自动修改借款或借券合同。
    pub fn repay_debt(
        &mut self,
        account_id: &str,
        amount: Money,
        idempotency_key: &str,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<DebtRepaymentResultV1, LiveRuntimeError> {
        self.require_account(account_id)?;
        if amount.minor_units() <= 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "debt repayment amount must be positive",
            ));
        }
        let transaction_id = stable_id("debt-repayment", &[account_id, idempotency_key]);
        if let Some(existing) = self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, &transaction_id)
            .cloned()
        {
            let expected = Self::build_debt_repayment_transaction(
                account_id,
                amount,
                idempotency_key,
                existing.tick(),
            )?;
            if existing != expected {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "debt repayment replay differs",
                ));
            }
            self.validate_state_with_market(market)?;
            return Ok(DebtRepaymentResultV1 {
                status: DebtRepaymentStatusV1::Replayed,
                transaction_id,
                amount,
                outstanding_debt: self.debt_balance(account_id)?,
                cash_free: self.cash_balance(account_id)?,
            });
        }
        let outstanding = self.debt_balance(account_id)?;
        if amount > outstanding {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "debt repayment exceeds outstanding debt",
            ));
        }
        if amount > self.cash_balance(account_id)? {
            return Err(failure(
                LiveRuntimeErrorCode::InsufficientCash,
                "debt repayment exceeds free cash",
            ));
        }
        let mut candidate = self.clone();
        let transaction = Self::build_debt_repayment_transaction(
            account_id,
            amount,
            idempotency_key,
            market.ledger_tick(),
        )?;
        candidate
            .accounts
            .commit_ledger_transaction(transaction)
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        candidate.validate_state_with_market(market)?;
        *self = candidate;
        Ok(DebtRepaymentResultV1 {
            status: DebtRepaymentStatusV1::Applied,
            transaction_id,
            amount,
            outstanding_debt: self.debt_balance(account_id)?,
            cash_free: self.cash_balance(account_id)?,
        })
    }
    /// 读取钱包短事务规划所需的已提交现金与负债余额。
    ///
    /// 所有值来自同一已提交 runtime 的账户投影；任何负现金、负负债或溢出都显式失败。
    pub(crate) fn wallet_short_transaction_ledger_view(
        &self,
        account_id: &str,
    ) -> Result<crate::wallet_short_transaction::WalletShortTransactionLedgerViewV1, LiveRuntimeError>
    {
        self.require_account(account_id)?;
        let projection = self.accounts.ledger().account_projection(account_id);
        let cash_free = projection
            .balance_of(AccountCode::CashFree)
            .net_debit()
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        let debt = liability_balance(&projection, AccountCode::Debt)?;
        let margin_loan = liability_balance(&projection, AccountCode::MarginLoan)?;
        Ok(
            crate::wallet_short_transaction::WalletShortTransactionLedgerViewV1::new(
                cash_free,
                debt,
                margin_loan,
            ),
        )
    }
    /// 返回账户级已提交账本交易副本，供钱包短事务去重与恢复判定使用。
    pub(crate) fn wallet_short_transaction_committed_transaction(
        &self,
        account_id: &str,
        transaction_id: &str,
    ) -> Result<Option<LedgerTransaction>, LiveRuntimeError> {
        self.require_account(account_id)?;
        Ok(self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, transaction_id)
            .cloned())
    }
    /// 在私有候选上原子提交一笔钱包短事务产生的全部账本分录。
    ///
    /// 只接受来自钱包候选的固定交易序列：单笔 DEPOSIT/WITHDRAWAL，或以 DEPOSIT 开头并可选
    /// 跟随 DEBT_REPAYMENT、LOAN_REPAYMENT 的还款组合。全部账户、tick、方向和分录形状先校验，
    /// 再逐笔写入候选；任一失败都不发布候选。若全部精确重放则返回 `Replayed`，部分存在则
    /// fail closed 为 `RecoveryRequired`。
    pub fn commit_wallet_short_transactions(
        &mut self,
        transactions: &[LedgerTransaction],
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<CommitResult, LiveRuntimeError> {
        let first = transactions.first().ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "wallet short transaction requires at least one ledger transaction",
            )
        })?;
        let account_id = first.account_id().to_owned();
        let tick = first.tick();
        self.require_account(&account_id)?;
        let kinds = transactions
            .iter()
            .map(|value| value.kind())
            .collect::<Vec<_>>();
        let valid_sequence = matches!(
            kinds.as_slice(),
            [LedgerTransactionKind::Deposit]
                | [LedgerTransactionKind::Withdrawal]
                | [
                    LedgerTransactionKind::Deposit,
                    LedgerTransactionKind::DebtRepayment
                ]
                | [
                    LedgerTransactionKind::Deposit,
                    LedgerTransactionKind::LoanRepayment
                ]
                | [
                    LedgerTransactionKind::Deposit,
                    LedgerTransactionKind::DebtRepayment,
                    LedgerTransactionKind::LoanRepayment
                ]
        );
        if !valid_sequence {
            return Err(failure(
                LiveRuntimeErrorCode::LedgerRejected,
                "wallet short transaction ledger kind sequence is invalid",
            ));
        }
        for transaction in transactions {
            if transaction.account_id() != account_id
                || transaction.tick() != tick
                || transaction.status() != LedgerStatus::Committed
            {
                return Err(failure(
                    LiveRuntimeErrorCode::LedgerRejected,
                    "wallet short transaction ledger transactions do not share one account, tick and status",
                ));
            }
            validate_wallet_short_transaction_shape(transaction)?;
        }

        let mut existing = 0_usize;
        for transaction in transactions {
            if let Some(committed) = self
                .accounts
                .ledger()
                .find_committed_transaction(&account_id, transaction.transaction_id())
            {
                if committed != transaction {
                    return Err(failure(
                        LiveRuntimeErrorCode::IdempotencyConflict,
                        "wallet short transaction id already has a different committed payload",
                    ));
                }
                existing = existing.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "wallet short transaction existing-count overflow",
                    )
                })?;
            }
        }
        if existing == transactions.len() {
            self.validate_state_with_market(market)?;
            return Ok(CommitResult::Replayed);
        }
        if existing != 0 {
            return Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "wallet short transaction is only partially present in the committed ledger",
            ));
        }

        let mut candidate = self.clone();
        for transaction in transactions {
            let result = candidate
                .accounts
                .commit_ledger_transaction(transaction.clone())
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
            if result != CommitResult::Committed {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "wallet short transaction candidate did not commit cleanly",
                ));
            }
        }
        candidate.validate_state_with_market(market)?;
        *self = candidate;
        Ok(CommitResult::Committed)
    }
    pub(super) fn debt_balance(&self, account_id: &str) -> Result<Money, LiveRuntimeError> {
        let balance = self
            .accounts
            .ledger()
            .account_projection(account_id)
            .balance_of(AccountCode::Debt);
        balance
            .credit()
            .checked_sub(balance.debit())
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))
    }
    pub(super) fn build_debt_repayment_transaction(
        account_id: &str,
        amount: Money,
        idempotency_key: &str,
        tick: u64,
    ) -> Result<LedgerTransaction, LiveRuntimeError> {
        LedgerTransaction::new(
            stable_id("debt-repayment", &[account_id, idempotency_key]),
            account_id.to_owned(),
            stable_token("live-debt-repayment", &[account_id, idempotency_key]),
            tick,
            LedgerTransactionKind::DebtRepayment,
            LedgerStatus::Committed,
            Some(stable_id(
                "debt-repayment-event",
                &[account_id, idempotency_key],
            )),
            Some(format!(
                "sector_bourse.debt-repayment/{account_id}/{idempotency_key}"
            )),
            None,
            None,
            vec![
                LedgerPosting::debit_posting(AccountCode::Debt, amount)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                LedgerPosting::credit_posting(AccountCode::CashFree, amount)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            ],
        )
        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))
    }
    pub(super) fn accrue_debt_interest(
        &mut self,
        account_id: &str,
        game_day: u64,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let transaction_id = stable_id("debt-interest", &[account_id, &game_day.to_string()]);
        if self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, &transaction_id)
            .is_some()
        {
            return Ok(());
        }
        let principal = self.debt_balance(account_id)?;
        let interest_minor = mul_div_ceiling(
            principal.minor_units(),
            DEBT_DAILY_INTEREST_BPS,
            RATE_BPS_RATIO_DENOMINATOR,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        if interest_minor <= 0 {
            return Ok(());
        }
        let interest = Money::from_minor_units(interest_minor);
        let day = game_day.to_string();
        let transaction = LedgerTransaction::new(
            transaction_id,
            account_id.to_owned(),
            stable_token("live-debt-interest", &[account_id, &day]),
            market.ledger_tick(),
            LedgerTransactionKind::InterestAccrual,
            LedgerStatus::Committed,
            Some(stable_id("debt-interest-event", &[account_id, &day])),
            Some(format!(
                "sector_bourse.debt-interest/{account_id}/{game_day}"
            )),
            None,
            None,
            vec![
                LedgerPosting::debit_posting(AccountCode::InterestExpense, interest)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                LedgerPosting::credit_posting(AccountCode::InterestPayable, interest)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            ],
        )
        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        self.accounts
            .commit_ledger_transaction(transaction)
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        Ok(())
    }
    pub(super) fn settle_interest_payable(
        &mut self,
        account_id: &str,
        game_day: u64,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let transaction_id = stable_id("interest-settlement", &[account_id, &game_day.to_string()]);
        if self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, &transaction_id)
            .is_some()
        {
            return Ok(());
        }
        let projection = self.accounts.ledger().account_projection(account_id);
        let balance = projection.balance_of(AccountCode::InterestPayable);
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
            LedgerPosting::debit_posting(AccountCode::InterestPayable, payable)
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
            stable_token("live-interest-settlement", &[account_id, &day]),
            market.ledger_tick(),
            LedgerTransactionKind::ObligationPayment,
            LedgerStatus::Committed,
            Some(stable_id("interest-settlement-event", &[account_id, &day])),
            Some(format!(
                "sector_bourse.interest-settlement/{account_id}/{game_day}"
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
    pub(super) fn certified_obligation_payment_split(
        &self,
        account_id: &str,
        payable: Money,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<ObligationPaymentSplitV1, LiveRuntimeError> {
        if payable.is_negative() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "obligation payment amount must be non-negative",
            ));
        }
        let cash_free = self.cash_balance(account_id)?;
        let cash_paid = Money::from_minor_units(cash_free.minor_units().min(payable.minor_units()));
        let shortfall = payable
            .checked_sub(cash_paid)
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        if shortfall.minor_units() == 0 {
            return Ok(ObligationPaymentSplitV1 {
                cash_paid,
                loan_drawn: Money::zero(),
                debt_rolled: Money::zero(),
            });
        }
        let certified_capacity = self.certified_loan_capacity(account_id, market)?;
        let loan_drawn = Money::from_minor_units(
            shortfall
                .minor_units()
                .min(certified_capacity.minor_units()),
        );
        let debt_rolled = shortfall
            .checked_sub(loan_drawn)
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        Ok(ObligationPaymentSplitV1 {
            cash_paid,
            loan_drawn,
            debt_rolled,
        })
    }
    /// 读取当前账户风险快照中的认证融资容量；不可用风险证据不能凭空产生借款。
    pub(super) fn certified_loan_capacity(
        &self,
        account_id: &str,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<Money, LiveRuntimeError> {
        Ok(match self.stock_risk_result(account_id, market)? {
            StockRiskResultV1::Available(snapshot) => {
                Money::from_minor_units(snapshot.available_margin().minor_units().max(0))
            }
            StockRiskResultV1::Unavailable(_) => Money::zero(),
        })
    }
    /// 判断账本交易是否具有终止工作流生成的精确结构。
    #[must_use]
    pub fn is_workflow_termination_ledger_transaction(transaction: &LedgerTransaction) -> bool {
        is_workflow_termination_transaction(transaction)
    }
    /// 返回账户最近的已提交账本交易，按规范时间从新到旧排列。
    ///
    /// 查询直接读取账户有序索引，不捕获完整账本快照；limit 由 ABI 层固定为有界值。
    pub fn recent_ledger_transactions(
        &self,
        account_id: &str,
        limit: usize,
    ) -> Result<Vec<&LedgerTransaction>, LiveRuntimeError> {
        self.require_account(account_id)?;
        Ok(self
            .accounts
            .ledger()
            .recent_committed_transactions(account_id, limit))
    }
    /// 返回账户账本分区的规范小写 SHA-256。
    pub fn ledger_partition_hash(&self, account_id: &str) -> Result<String, LiveRuntimeError> {
        self.require_account(account_id)?;
        Ok(self.accounts.ledger().ledger_hash(account_id))
    }
    /// 从已提交账本分录返回账户已实现 PnL。
    pub fn realized_pnl(&self, account_id: &str) -> Result<Money, LiveRuntimeError> {
        self.require_account(account_id)?;
        let snapshot = self
            .accounts
            .ledger()
            .capture_snapshot()
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        let mut total = Money::zero();
        if let Some(transactions) = snapshot.transactions_by_account().get(account_id) {
            for transaction in transactions {
                for posting in transaction.postings() {
                    if posting.account_code() == AccountCode::RealizedPnl {
                        let delta = posting
                            .credit_amount()
                            .checked_sub(posting.debit_amount())
                            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                        total = total
                            .checked_add(delta)
                            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                    }
                }
            }
        }
        Ok(total)
    }
    /// 返回一个账户在指定标的上的已提交多头单位。
    pub fn position_quantity(
        &self,
        account_id: &str,
        instrument_id: &str,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<u64, LiveRuntimeError> {
        self.require_account(account_id)?;
        if market.quote(instrument_id).is_none() {
            return Err(failure(
                LiveRuntimeErrorCode::UnknownInstrument,
                instrument_id,
            ));
        }
        total_position_units(self.accounts.positions().lots(account_id), instrument_id)
    }
    /// 预览 MARKET 或 LIMIT 买卖订单，不修改运行状态。
    pub fn preview(
        &self,
        command: &OrderSubmissionCommandV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<LiveOrderPreviewV1, LiveRuntimeError> {
        Ok(self
            .plan_submission(command, true, ReservationIntentV1::Cash, true, market)?
            .preview)
    }
}

pub(super) fn align_down(quantity: i64, lot_size: i64) -> Result<i64, LiveRuntimeError> {
    if quantity <= 0 || lot_size <= 0 {
        return Ok(0);
    }
    let remainder = quantity.checked_rem(lot_size).ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            "lot alignment remainder overflow",
        )
    })?;
    quantity.checked_sub(remainder).ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            "lot alignment subtraction overflow",
        )
    })
}
pub(super) fn checked_notional(
    price: Price,
    quantity: Quantity,
) -> Result<Money, LiveRuntimeError> {
    checked_multiply(price.raw(), quantity.units())
        .map(Money::from_minor_units)
        .map_err(|error| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                format!("notional multiplication failed: {error}"),
            )
        })
}
pub(super) fn checked_money_product(
    value: Money,
    quantity: i64,
) -> Result<Money, LiveRuntimeError> {
    if value.minor_units() < 0 || quantity < 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidConfig,
            "carrying amount and quantity must be non-negative",
        ));
    }
    checked_multiply(value.minor_units(), quantity)
        .map(Money::from_minor_units)
        .map_err(|error| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                format!("money multiplication failed: {error}"),
            )
        })
}
pub(super) fn money_add(left: Money, right: Money) -> Result<Money, LiveRuntimeError> {
    left.checked_add(right).map_err(|error| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            format!("money addition failed: {error}"),
        )
    })
}
pub(super) fn liability_balance(
    projection: &sxb_ledger::AccountProjection,
    account_code: AccountCode,
) -> Result<Money, LiveRuntimeError> {
    let balance = projection.balance_of(account_code);
    balance
        .credit()
        .checked_sub(balance.debit())
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))
}
pub(super) fn validate_wallet_short_transaction_shape(
    transaction: &LedgerTransaction,
) -> Result<(), LiveRuntimeError> {
    let (expected_debit, expected_credit) = match transaction.kind() {
        LedgerTransactionKind::Deposit => (AccountCode::CashFree, AccountCode::ExternalFleet),
        LedgerTransactionKind::Withdrawal => (AccountCode::ExternalFleet, AccountCode::CashFree),
        LedgerTransactionKind::DebtRepayment => (AccountCode::Debt, AccountCode::CashFree),
        LedgerTransactionKind::LoanRepayment => (AccountCode::MarginLoan, AccountCode::CashFree),
        _ => {
            return Err(failure(
                LiveRuntimeErrorCode::LedgerRejected,
                "wallet short transaction kind is not supported",
            ));
        }
    };
    if transaction.postings().len() != 2 {
        return Err(failure(
            LiveRuntimeErrorCode::LedgerRejected,
            "wallet short transaction must contain exactly two postings",
        ));
    }
    let mut debit = None;
    let mut credit = None;
    for posting in transaction.postings() {
        if posting.debit_amount().minor_units() > 0
            && debit
                .replace((posting.account_code(), posting.debit_amount()))
                .is_some()
        {
            return Err(failure(
                LiveRuntimeErrorCode::LedgerRejected,
                "wallet short transaction contains multiple debit postings",
            ));
        }
        if posting.credit_amount().minor_units() > 0
            && credit
                .replace((posting.account_code(), posting.credit_amount()))
                .is_some()
        {
            return Err(failure(
                LiveRuntimeErrorCode::LedgerRejected,
                "wallet short transaction contains multiple credit postings",
            ));
        }
    }
    let (debit_account, debit_amount) = debit.ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::LedgerRejected,
            "wallet short transaction is missing its debit posting",
        )
    })?;
    let (credit_account, credit_amount) = credit.ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::LedgerRejected,
            "wallet short transaction is missing its credit posting",
        )
    })?;
    if debit_account != expected_debit
        || credit_account != expected_credit
        || debit_amount != credit_amount
        || debit_amount.minor_units() <= 0
    {
        return Err(failure(
            LiveRuntimeErrorCode::LedgerRejected,
            "wallet short transaction postings do not close with its kind",
        ));
    }
    Ok(())
}
pub(super) fn total_position_units(
    lots: &[PositionLotV1],
    instrument_id: &str,
) -> Result<u64, LiveRuntimeError> {
    lots.iter()
        .filter(|lot| lot.instrument_id() == instrument_id)
        .try_fold(0_u64, |total, lot| {
            total.checked_add(lot.signed_quantity()).ok_or_else(|| {
                failure(LiveRuntimeErrorCode::Overflow, "position quantity overflow")
            })
        })
}
pub(super) fn quantity_remaining(
    budget: i64,
    consumed: u64,
    label: &str,
) -> Result<i64, LiveRuntimeError> {
    let budget = u64::try_from(budget).map_err(|_| {
        failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            format!("{label} is negative"),
        )
    })?;
    let remaining = budget.checked_sub(consumed).ok_or_else(|| {
        failure(
            LiveRuntimeErrorCode::InvalidMarketState,
            format!("{label} consumption exceeds its budget"),
        )
    })?;
    i64::try_from(remaining).map_err(|_| {
        failure(
            LiveRuntimeErrorCode::Overflow,
            format!("{label} exceeds i64"),
        )
    })
}
