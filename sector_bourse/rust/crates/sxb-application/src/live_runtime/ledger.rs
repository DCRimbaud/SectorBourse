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
        let interest_payable = liability_balance(&projection, AccountCode::InterestPayable)?;
        let financing_fee_payable =
            liability_balance(&projection, AccountCode::FinancingFeePayable)?;
        let borrow_fee_payable = liability_balance(&projection, AccountCode::BorrowFeePayable)?;
        let dividend_payable = liability_balance(&projection, AccountCode::DividendPayable)?;
        Ok(
            crate::wallet_short_transaction::WalletShortTransactionLedgerViewV1::new(
                cash_free,
                debt,
                margin_loan,
            ),
        )
        .map(|view| {
            view.with_payables(
                interest_payable,
                financing_fee_payable,
                borrow_fee_payable,
                dividend_payable,
            )
        })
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
        if !valid_wallet_short_transaction_sequence(&kinds) {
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
    pub(super) fn margin_loan_balance(&self, account_id: &str) -> Result<Money, LiveRuntimeError> {
        let balance = self
            .accounts
            .ledger()
            .account_projection(account_id)
            .balance_of(AccountCode::MarginLoan);
        balance
            .credit()
            .checked_sub(balance.debit())
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))
    }
    /// 判断账户是否仍有未清偿欠款或费用应付；欠款期间禁止新开风险，但允许撤单、减仓/平仓、还款和系统强平。
    pub fn has_outstanding_debt(&self, account_id: &str) -> Result<bool, LiveRuntimeError> {
        self.require_account(account_id)?;
        let projection = self.accounts.ledger().account_projection(account_id);
        for account_code in [
            AccountCode::Debt,
            AccountCode::InterestPayable,
            AccountCode::FinancingFeePayable,
            AccountCode::BorrowFeePayable,
            AccountCode::DividendPayable,
        ] {
            let balance = projection.balance_of(account_code);
            if balance.credit() > balance.debit() {
                return Ok(true);
            }
        }
        Ok(!self.account_has_open_positions(account_id)
            && self.margin_loan_balance(account_id)?.minor_units() > 0)
    }
    pub(super) fn account_has_open_positions(&self, account_id: &str) -> bool {
        !self.accounts.positions().lots(account_id).is_empty()
            || self
                .short_position_books
                .get(account_id)
                .is_some_and(|book| !book.lots().is_empty())
    }

    /// 把一笔卖出或回补产生的净现金优先用于偿还欠款与应付。
    ///
    /// 这是成交结算后的同一候选账户内辅助清偿：先全额清偿 `DEBT`，再按
    /// 利息、融资费、借券费、股息的顺序支付应付。可用金额只来自本笔成交增加的
    /// `CashFree`，不会扫走成交前已有现金；两笔辅助交易使用 `fillId` 派生稳定身份，
    /// 调用方失败时丢弃整个账户候选，因而不会留下半清偿状态。
    pub(super) fn settle_trade_proceeds_against_outstanding_debt(
        accounts: &mut AccountsRuntimeV1,
        account_id: &str,
        generated_cash: Money,
        fill_id: &str,
        tick: u64,
    ) -> Result<Money, LiveRuntimeError> {
        if generated_cash.minor_units() <= 0 {
            return Ok(Money::zero());
        }
        let projection = accounts.ledger().account_projection(account_id);
        let mut remaining = generated_cash;

        let debt_outstanding = liability_balance(&projection, AccountCode::Debt)?;
        let debt_paid =
            Money::from_minor_units(remaining.minor_units().min(debt_outstanding.minor_units()));
        remaining = remaining
            .checked_sub(debt_paid)
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;

        let mut obligation_postings = Vec::new();
        let mut obligation_total = Money::zero();
        for account_code in [
            AccountCode::InterestPayable,
            AccountCode::FinancingFeePayable,
            AccountCode::BorrowFeePayable,
            AccountCode::DividendPayable,
        ] {
            if remaining.minor_units() <= 0 {
                break;
            }
            let outstanding = liability_balance(&projection, account_code)?;
            let paid =
                Money::from_minor_units(remaining.minor_units().min(outstanding.minor_units()));
            if paid.minor_units() <= 0 {
                continue;
            }
            obligation_postings.push(
                LedgerPosting::debit_posting(account_code, paid)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
            remaining = remaining
                .checked_sub(paid)
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
            obligation_total = obligation_total
                .checked_add(paid)
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        }

        let debt_transaction_id =
            stable_id("trade-proceeds-debt-repayment", &[account_id, fill_id]);
        let obligation_transaction_id =
            stable_id("trade-proceeds-obligation-payment", &[account_id, fill_id]);
        if (debt_paid.minor_units() > 0
            && accounts
                .ledger()
                .find_committed_transaction(account_id, &debt_transaction_id)
                .is_some())
            || (obligation_total.minor_units() > 0
                && accounts
                    .ledger()
                    .find_committed_transaction(account_id, &obligation_transaction_id)
                    .is_some())
        {
            return Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "trade proceeds liability offset already exists before replay",
            ));
        }

        if debt_paid.minor_units() > 0 {
            let transaction = LedgerTransaction::new(
                debt_transaction_id,
                account_id.to_owned(),
                stable_token("trade-proceeds-debt-repayment", &[account_id, fill_id]),
                tick,
                LedgerTransactionKind::DebtRepayment,
                LedgerStatus::Committed,
                Some(stable_id(
                    "trade-proceeds-debt-repayment-event",
                    &[account_id, fill_id],
                )),
                Some(format!(
                    "sector_bourse.trade-proceeds-debt-repayment/{account_id}/{fill_id}"
                )),
                None,
                None,
                vec![
                    LedgerPosting::debit_posting(AccountCode::Debt, debt_paid)
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                    LedgerPosting::credit_posting(AccountCode::CashFree, debt_paid)
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                ],
            )
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
            accounts
                .commit_ledger_transaction(transaction)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        }

        if obligation_total.minor_units() > 0 {
            obligation_postings.push(
                LedgerPosting::credit_posting(AccountCode::CashFree, obligation_total)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
            let transaction = LedgerTransaction::new(
                obligation_transaction_id,
                account_id.to_owned(),
                stable_token("trade-proceeds-obligation-payment", &[account_id, fill_id]),
                tick,
                LedgerTransactionKind::ObligationPayment,
                LedgerStatus::Committed,
                Some(stable_id(
                    "trade-proceeds-obligation-payment-event",
                    &[account_id, fill_id],
                )),
                Some(format!(
                    "sector_bourse.trade-proceeds-obligation-payment/{account_id}/{fill_id}"
                )),
                None,
                None,
                obligation_postings,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
            accounts
                .commit_ledger_transaction(transaction)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        }

        debt_paid
            .checked_add(obligation_total)
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))
    }

    pub(super) fn accounts_cash_balance(
        accounts: &AccountsRuntimeV1,
        account_id: &str,
    ) -> Result<Money, LiveRuntimeError> {
        accounts
            .ledger()
            .account_projection(account_id)
            .balance_of(AccountCode::CashFree)
            .net_debit()
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))
    }

    /// 强平或主动卖光全部持仓后，先拿自由现金冲融资借款，再把剩余缺口转成无担保欠款。
    ///
    /// 只改变负债归属并使用当前账本版本生成稳定交易身份；任一账户失败不发布该账户候选，
    /// 不会写入负现金或负负债。
    pub(super) fn settle_insolvent_margin_loans(
        &mut self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        for account_id in self.account_ids.iter().cloned().collect::<Vec<_>>() {
            self.settle_insolvent_margin_loan(&account_id, market)?;
        }
        Ok(())
    }
    pub(super) fn settle_insolvent_margin_loan(
        &mut self,
        account_id: &str,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<bool, LiveRuntimeError> {
        self.require_account(account_id)?;
        if self.account_has_open_positions(account_id) {
            return Ok(false);
        }
        let outstanding = self.margin_loan_balance(account_id)?;
        if outstanding.minor_units() <= 0 {
            return Ok(false);
        }
        let cash_applied = Money::from_minor_units(
            self.cash_balance(account_id)?
                .minor_units()
                .min(outstanding.minor_units()),
        );
        let debt_created = outstanding
            .checked_sub(cash_applied)
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        let ledger_version = self
            .accounts
            .ledger()
            .current_version(account_id)
            .value()
            .to_string();
        let transaction_id =
            stable_id("margin-deficiency-writeoff", &[account_id, &ledger_version]);
        if self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, &transaction_id)
            .is_some()
        {
            return Ok(true);
        }
        let mut postings = Vec::with_capacity(3);
        postings.push(
            LedgerPosting::debit_posting(AccountCode::MarginLoan, outstanding)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
        );
        if cash_applied.minor_units() > 0 {
            postings.push(
                LedgerPosting::credit_posting(AccountCode::CashFree, cash_applied)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
        }
        if debt_created.minor_units() > 0 {
            postings.push(
                LedgerPosting::credit_posting(AccountCode::Debt, debt_created)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
        }
        let transaction = LedgerTransaction::new(
            transaction_id,
            account_id.to_owned(),
            stable_token(
                "live-margin-deficiency-writeoff",
                &[account_id, &ledger_version],
            ),
            market.ledger_tick(),
            LedgerTransactionKind::Liquidation,
            LedgerStatus::Committed,
            Some(stable_id(
                "margin-deficiency-writeoff-event",
                &[account_id, &ledger_version],
            )),
            Some(format!(
                "sector_bourse.margin-deficiency-writeoff/{account_id}/{ledger_version}"
            )),
            None,
            None,
            postings,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        let mut candidate = self.clone();
        candidate
            .accounts
            .commit_ledger_transaction(transaction)
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        candidate.validate_state_with_market(market)?;
        *self = candidate;
        Ok(true)
    }
    /// 将月报正净股息优先冲抵欠款和应付，返回实际冲抵金额。
    ///
    /// 这一路径只用于原版 `MonthlyReport` 自动分红域；交易以 `(账户, 周期)` 幂等，
    /// 未付清的部分保持原科目，不产生负现金，也不把股息误记成可再次提取的现金。
    pub fn apply_monthly_dividend_to_outstanding_debt(
        &mut self,
        account_id: &str,
        period: u64,
        available: Money,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<Money, LiveRuntimeError> {
        self.require_account(account_id)?;
        if available.minor_units() <= 0 {
            return self.monthly_dividend_debt_offset(account_id, period);
        }
        let period_text = period.to_string();
        let transaction_id = stable_id("monthly-dividend-debt-offset", &[account_id, &period_text]);
        if let Some(existing) = self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, &transaction_id)
            .cloned()
        {
            return Self::validate_monthly_dividend_offset_transaction(
                &existing,
                account_id,
                &period_text,
            );
        }
        let projection = self.accounts.ledger().account_projection(account_id);
        let mut remaining = available;
        let mut offset = Money::zero();
        let mut postings = Vec::new();
        for account_code in [
            AccountCode::Debt,
            AccountCode::InterestPayable,
            AccountCode::FinancingFeePayable,
            AccountCode::BorrowFeePayable,
            AccountCode::DividendPayable,
        ] {
            if remaining.minor_units() <= 0 {
                break;
            }
            let outstanding = liability_balance(&projection, account_code)?;
            if outstanding.minor_units() <= 0 {
                continue;
            }
            let paid =
                Money::from_minor_units(remaining.minor_units().min(outstanding.minor_units()));
            postings.push(
                LedgerPosting::debit_posting(account_code, paid)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
            remaining = remaining
                .checked_sub(paid)
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
            offset = offset
                .checked_add(paid)
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        }
        if offset.minor_units() <= 0 {
            return Ok(Money::zero());
        }
        postings.push(
            LedgerPosting::credit_posting(AccountCode::DividendIncome, offset)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
        );
        let transaction = LedgerTransaction::new(
            transaction_id,
            account_id.to_owned(),
            stable_token(
                "live-monthly-dividend-debt-offset",
                &[account_id, &period_text],
            ),
            market.ledger_tick(),
            LedgerTransactionKind::DividendPayment,
            LedgerStatus::Committed,
            Some(stable_id(
                "monthly-dividend-debt-offset-event",
                &[account_id, &period_text],
            )),
            Some(format!(
                "sector_bourse.monthly-dividend-debt-offset/{account_id}/{period_text}"
            )),
            None,
            None,
            postings,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        let mut candidate = self.clone();
        let result = candidate.commit_dividend_transaction(transaction, market)?;
        if result != CommitResult::Committed {
            return Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "monthly dividend debt offset did not commit cleanly",
            ));
        }
        *self = candidate;
        Ok(offset)
    }
    /// 返回指定账户和月报周期已经用于冲抵欠款的股息金额；无记录时返回零。
    pub fn monthly_dividend_debt_offset(
        &self,
        account_id: &str,
        period: u64,
    ) -> Result<Money, LiveRuntimeError> {
        self.require_account(account_id)?;
        let period_text = period.to_string();
        let transaction_id = stable_id("monthly-dividend-debt-offset", &[account_id, &period_text]);
        let Some(existing) = self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, &transaction_id)
        else {
            return Ok(Money::zero());
        };
        Self::validate_monthly_dividend_offset_transaction(existing, account_id, &period_text)
    }
    fn validate_monthly_dividend_offset_transaction(
        transaction: &LedgerTransaction,
        account_id: &str,
        period_text: &str,
    ) -> Result<Money, LiveRuntimeError> {
        if transaction.kind() != LedgerTransactionKind::DividendPayment
            || transaction.idempotency_key()
                != stable_token(
                    "live-monthly-dividend-debt-offset",
                    &[account_id, period_text],
                )
            || transaction.source_business_key()
                != Some(
                    format!(
                        "sector_bourse.monthly-dividend-debt-offset/{account_id}/{period_text}"
                    )
                    .as_str(),
                )
        {
            return Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "monthly dividend debt offset transaction differs from its stable identity",
            ));
        }
        let mut debits = Money::zero();
        let mut credits = Money::zero();
        for posting in transaction.postings() {
            let code = posting.account_code();
            match code {
                AccountCode::Debt
                | AccountCode::InterestPayable
                | AccountCode::FinancingFeePayable
                | AccountCode::BorrowFeePayable
                | AccountCode::DividendPayable => {
                    if posting.credit_amount().minor_units() != 0 {
                        return Err(failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "monthly dividend debt offset has an invalid liability credit",
                        ));
                    }
                    debits = debits
                        .checked_add(posting.debit_amount())
                        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                }
                AccountCode::DividendIncome => {
                    if posting.debit_amount().minor_units() != 0 {
                        return Err(failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "monthly dividend debt offset has an invalid income debit",
                        ));
                    }
                    credits = credits
                        .checked_add(posting.credit_amount())
                        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                }
                _ => {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "monthly dividend debt offset contains an unsupported account",
                    ));
                }
            }
        }
        if debits != credits || debits.minor_units() <= 0 {
            return Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "monthly dividend debt offset does not balance",
            ));
        }
        Ok(debits)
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
        let daily_rate = RateBps::from_bps(DEBT_DAILY_INTEREST_BPS)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error.to_string()))?;
        let interest_minor = mul_div_ceiling(
            principal.minor_units(),
            daily_rate.minor_units(),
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
    /// 日终按融资借款本金计提单利，并优先用可用现金支付；未付部分保留在应付科目，不滚入本金。
    pub(super) fn accrue_and_settle_financing_fee(
        &mut self,
        account_id: &str,
        game_day: u64,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let transaction_id = stable_id("financing-fee", &[account_id, &game_day.to_string()]);
        if self
            .accounts
            .ledger()
            .find_committed_transaction(account_id, &transaction_id)
            .is_some()
        {
            return Ok(());
        }
        let projection = self.accounts.ledger().account_projection(account_id);
        let payable_balance = projection.balance_of(AccountCode::FinancingFeePayable);
        let existing_payable = payable_balance
            .credit()
            .checked_sub(payable_balance.debit())
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        let principal = self.margin_loan_balance(account_id)?;
        let daily_rate = RateBps::from_bps(MARGIN_FINANCING_DAILY_INTEREST_BPS)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error.to_string()))?;
        let fee_minor = mul_div_ceiling(
            principal.minor_units(),
            daily_rate.minor_units(),
            RATE_BPS_RATIO_DENOMINATOR,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        let fee = Money::from_minor_units(fee_minor);
        let total_payable = existing_payable
            .checked_add(fee)
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        if total_payable.minor_units() <= 0 {
            return Ok(());
        }
        let cash_paid = Money::from_minor_units(
            self.cash_balance(account_id)?
                .minor_units()
                .min(total_payable.minor_units()),
        );
        let mut postings = Vec::with_capacity(3);
        if fee.minor_units() > 0 {
            postings.push(
                LedgerPosting::debit_posting(AccountCode::FinancingFeeExpense, fee)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
        }
        match fee_minor.cmp(&cash_paid.minor_units()) {
            std::cmp::Ordering::Greater => postings.push(
                LedgerPosting::credit_posting(
                    AccountCode::FinancingFeePayable,
                    fee.checked_sub(cash_paid)
                        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            ),
            std::cmp::Ordering::Less => postings.push(
                LedgerPosting::debit_posting(
                    AccountCode::FinancingFeePayable,
                    cash_paid
                        .checked_sub(fee)
                        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            ),
            std::cmp::Ordering::Equal => {}
        }
        if cash_paid.minor_units() > 0 {
            postings.push(
                LedgerPosting::credit_posting(AccountCode::CashFree, cash_paid)
                    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
        }
        let day = game_day.to_string();
        let transaction = LedgerTransaction::new(
            transaction_id,
            account_id.to_owned(),
            stable_token("live-financing-fee", &[account_id, &day]),
            market.ledger_tick(),
            LedgerTransactionKind::FinancingFeeAccrual,
            LedgerStatus::Committed,
            Some(stable_id("financing-fee-event", &[account_id, &day])),
            Some(format!(
                "sector_bourse.financing-fee/{account_id}/{game_day}"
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
        let cash_paid = Money::from_minor_units(
            self.cash_balance(account_id)?
                .minor_units()
                .min(payable.minor_units()),
        );
        if cash_paid.minor_units() <= 0 {
            return Ok(());
        }
        let postings = vec![
            LedgerPosting::debit_posting(AccountCode::InterestPayable, cash_paid)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            LedgerPosting::credit_posting(AccountCode::CashFree, cash_paid)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
        ];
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
    if transaction.kind() == LedgerTransactionKind::ObligationPayment {
        let mut debits = Money::zero();
        let mut credits = Money::zero();
        for posting in transaction.postings() {
            let code = posting.account_code();
            match code {
                AccountCode::InterestPayable
                | AccountCode::FinancingFeePayable
                | AccountCode::BorrowFeePayable
                | AccountCode::DividendPayable => {
                    if posting.debit_amount().minor_units() <= 0
                        || posting.credit_amount().minor_units() != 0
                    {
                        return Err(failure(
                            LiveRuntimeErrorCode::LedgerRejected,
                            "wallet obligation payment contains an invalid debit posting",
                        ));
                    }
                    debits = debits
                        .checked_add(posting.debit_amount())
                        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                }
                AccountCode::CashFree => {
                    if posting.credit_amount().minor_units() <= 0
                        || posting.debit_amount().minor_units() != 0
                    {
                        return Err(failure(
                            LiveRuntimeErrorCode::LedgerRejected,
                            "wallet obligation payment contains an invalid cash credit",
                        ));
                    }
                    credits = credits
                        .checked_add(posting.credit_amount())
                        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                }
                _ => {
                    return Err(failure(
                        LiveRuntimeErrorCode::LedgerRejected,
                        "wallet obligation payment contains an unsupported account",
                    ));
                }
            }
        }
        if debits != credits || debits.minor_units() <= 0 {
            return Err(failure(
                LiveRuntimeErrorCode::LedgerRejected,
                "wallet obligation payment postings do not balance",
            ));
        }
        return Ok(());
    }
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

fn valid_wallet_short_transaction_sequence(kinds: &[LedgerTransactionKind]) -> bool {
    match kinds {
        [LedgerTransactionKind::Withdrawal] => true,
        [LedgerTransactionKind::Deposit, rest @ ..] => {
            let mut stage = 0_u8;
            for kind in rest {
                let rank = match kind {
                    LedgerTransactionKind::DebtRepayment => 1,
                    LedgerTransactionKind::ObligationPayment => 2,
                    LedgerTransactionKind::LoanRepayment => 3,
                    _ => return false,
                };
                if rank <= stage {
                    return false;
                }
                stage = rank;
            }
            true
        }
        _ => false,
    }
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

#[cfg(test)]
mod financing_fee_tests {
    use super::*;
    use sxb_orders::{OrderFillPolicy, OrderSide, OrderType, TimeInForce};

    fn open_margin_long(
        runtime: &mut LiveCashStockRuntimeV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), Box<dyn std::error::Error>> {
        let command = OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
            "acct-alpha".to_owned(),
            "equity:aaa".to_owned(),
            OrderType::Market,
            OrderSide::Buy,
            Quantity::from_units(100)?,
            None,
            None,
            None,
            TimeInForce::Gtc,
            runtime.generation_id(),
            "financing-fee-open".to_owned(),
            market.ledger_tick(),
            0,
            None,
            MarginLeverageV1::defaults(),
            OrderFillPolicy::RemainingActive,
        )?;
        assert_eq!(
            runtime.submit_margin_long(&command, market)?.status(),
            OrderCommandStatus::Accepted
        );
        Ok(())
    }

    #[test]
    fn financing_fee_is_simple_interest_on_margin_loan_and_never_capitalizes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut result = crate::live_market_session_tests::bootstrap(1)?;
        open_margin_long(&mut result.runtime, result.market_state.view())?;
        result
            .runtime
            .execute_market_tick(&mut result.market_state)?;
        let loan = result.runtime.margin_loan_balance("acct-alpha")?;
        assert!(loan.minor_units() > 0);
        let daily_rate = RateBps::from_bps(MARGIN_FINANCING_DAILY_INTEREST_BPS)?;
        let expected_daily_fee = mul_div_ceiling(
            loan.minor_units(),
            daily_rate.minor_units(),
            RATE_BPS_RATIO_DENOMINATOR,
        )?;
        assert!(expected_daily_fee > 0);

        let cash_before = result.runtime.cash_balance("acct-alpha")?;
        result.runtime.execute_day_end(result.market_state.view())?;
        assert_eq!(
            result.runtime.cash_balance("acct-alpha")?.minor_units(),
            cash_before.minor_units() - expected_daily_fee
        );
        let projection = result.runtime.ledger().account_projection("acct-alpha");
        assert_eq!(
            projection
                .balance_of(AccountCode::FinancingFeeExpense)
                .debit()
                .minor_units(),
            expected_daily_fee
        );
        assert_eq!(
            projection
                .balance_of(AccountCode::FinancingFeePayable)
                .credit()
                .minor_units(),
            0
        );

        let cash = result.runtime.cash_balance("acct-alpha")?;
        let withdrawal = LedgerTransaction::new(
            "financing-fee-drain".to_owned(),
            "acct-alpha".to_owned(),
            "financing-fee-drain-key".to_owned(),
            result.market_state.ledger_tick(),
            LedgerTransactionKind::Withdrawal,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            vec![
                LedgerPosting::debit_posting(AccountCode::ExternalFleet, cash)?,
                LedgerPosting::credit_posting(AccountCode::CashFree, cash)?,
            ],
        )?;
        result
            .runtime
            .commit_ledger_transaction(withdrawal, result.market_state.view())?;
        result.runtime.accrue_and_settle_financing_fee(
            "acct-alpha",
            2,
            result.market_state.view(),
        )?;
        result.runtime.accrue_and_settle_financing_fee(
            "acct-alpha",
            3,
            result.market_state.view(),
        )?;
        let projection = result.runtime.ledger().account_projection("acct-alpha");
        let payable = projection
            .balance_of(AccountCode::FinancingFeePayable)
            .credit()
            .minor_units();
        assert_eq!(payable, expected_daily_fee * 2);
        assert_eq!(
            projection
                .balance_of(AccountCode::Debt)
                .credit()
                .minor_units(),
            0
        );
        assert_eq!(
            result
                .runtime
                .margin_loan_balance("acct-alpha")?
                .minor_units(),
            loan.minor_units()
        );
        Ok(())
    }

    #[test]
    fn unpaid_debt_interest_stays_payable_and_never_compounds(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut result = crate::live_market_session_tests::bootstrap(1)?;
        let starting_cash = result.runtime.cash_balance("acct-alpha")?;
        let withdrawal = LedgerTransaction::new(
            "debt-test-drain".to_owned(),
            "acct-alpha".to_owned(),
            "debt-test-drain-key".to_owned(),
            result.market_state.ledger_tick(),
            LedgerTransactionKind::Withdrawal,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            vec![
                LedgerPosting::debit_posting(AccountCode::ExternalFleet, starting_cash)?,
                LedgerPosting::credit_posting(AccountCode::CashFree, starting_cash)?,
            ],
        )?;
        result
            .runtime
            .commit_ledger_transaction(withdrawal, result.market_state.view())?;
        let principal = Money::from_minor_units(10_000_000);
        let borrowing = LedgerTransaction::new(
            "debt-test-seed".to_owned(),
            "acct-alpha".to_owned(),
            "debt-test-seed-key".to_owned(),
            result.market_state.ledger_tick(),
            LedgerTransactionKind::TradeSettlement,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            vec![
                LedgerPosting::debit_posting(AccountCode::ExternalFleet, principal)?,
                LedgerPosting::credit_posting(AccountCode::Debt, principal)?,
            ],
        )?;
        result
            .runtime
            .accounts
            .commit_ledger_transaction(borrowing)?;
        assert!(result.runtime.has_outstanding_debt("acct-alpha")?);
        let daily_rate = RateBps::from_bps(DEBT_DAILY_INTEREST_BPS)?;
        let expected_daily_interest = mul_div_ceiling(
            principal.minor_units(),
            daily_rate.minor_units(),
            RATE_BPS_RATIO_DENOMINATOR,
        )?;
        result
            .runtime
            .accrue_debt_interest("acct-alpha", 1, result.market_state.view())?;
        result
            .runtime
            .settle_interest_payable("acct-alpha", 1, result.market_state.view())?;
        result
            .runtime
            .accrue_debt_interest("acct-alpha", 2, result.market_state.view())?;
        result
            .runtime
            .settle_interest_payable("acct-alpha", 2, result.market_state.view())?;
        assert_eq!(
            result.runtime.debt_balance("acct-alpha")?.minor_units(),
            principal.minor_units()
        );
        let projection = result.runtime.ledger().account_projection("acct-alpha");
        assert_eq!(
            projection
                .balance_of(AccountCode::InterestPayable)
                .credit()
                .minor_units(),
            expected_daily_interest * 2
        );
        Ok(())
    }

    fn seed_credit_accounts(
        runtime: &mut LiveCashStockRuntimeV1,
        tick: u64,
        postings: Vec<LedgerPosting>,
        suffix: &str,
    ) -> Result<(), Box<dyn std::error::Error>> {
        let transaction = LedgerTransaction::new(
            format!("seed-credit-{suffix}"),
            "acct-alpha".to_owned(),
            format!("seed-credit-key-{suffix}"),
            tick,
            LedgerTransactionKind::TradeSettlement,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            postings,
        )?;
        runtime.accounts.commit_ledger_transaction(transaction)?;
        Ok(())
    }

    #[test]
    fn insolvent_margin_loan_uses_cash_then_converts_remainder_to_debt(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut result = crate::live_market_session_tests::bootstrap_with_cash(1, 30_000_000)?;
        let tick = result.market_state.ledger_tick();
        seed_credit_accounts(
            &mut result.runtime,
            tick,
            vec![
                LedgerPosting::debit_posting(
                    AccountCode::ExternalFleet,
                    Money::from_minor_units(50_000_000),
                )?,
                LedgerPosting::credit_posting(
                    AccountCode::MarginLoan,
                    Money::from_minor_units(50_000_000),
                )?,
            ],
            "margin-loan",
        )?;
        assert_eq!(
            result.runtime.cash_balance("acct-alpha")?.minor_units(),
            30_000_000
        );
        assert_eq!(
            result
                .runtime
                .margin_loan_balance("acct-alpha")?
                .minor_units(),
            50_000_000
        );

        result.runtime.execute_day_end(result.market_state.view())?;
        assert_eq!(result.runtime.cash_balance("acct-alpha")?.minor_units(), 0);
        assert_eq!(
            result
                .runtime
                .margin_loan_balance("acct-alpha")?
                .minor_units(),
            0
        );
        assert_eq!(
            result.runtime.debt_balance("acct-alpha")?.minor_units(),
            20_005_000
        );
        assert!(result.runtime.has_outstanding_debt("acct-alpha")?);
        assert_eq!(
            result
                .runtime
                .recent_ledger_transactions("acct-alpha", 16)?
                .into_iter()
                .filter(|transaction| transaction.kind() == LedgerTransactionKind::Liquidation)
                .count(),
            1
        );
        Ok(())
    }

    #[test]
    fn monthly_dividend_offset_pays_debt_and_payables_once_per_period(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut result = crate::live_market_session_tests::bootstrap_with_cash(1, 1_000_000)?;
        let tick = result.market_state.ledger_tick();
        seed_credit_accounts(
            &mut result.runtime,
            tick,
            vec![
                LedgerPosting::debit_posting(
                    AccountCode::ExternalFleet,
                    Money::from_minor_units(45_000_000),
                )?,
                LedgerPosting::credit_posting(
                    AccountCode::Debt,
                    Money::from_minor_units(30_000_000),
                )?,
                LedgerPosting::credit_posting(
                    AccountCode::InterestPayable,
                    Money::from_minor_units(10_000_000),
                )?,
                LedgerPosting::credit_posting(
                    AccountCode::FinancingFeePayable,
                    Money::from_minor_units(5_000_000),
                )?,
            ],
            "dividend-obligations",
        )?;

        let first = result.runtime.apply_monthly_dividend_to_outstanding_debt(
            "acct-alpha",
            7,
            Money::from_minor_units(40_000_000),
            result.market_state.view(),
        )?;
        assert_eq!(first.minor_units(), 40_000_000);
        let projection = result.runtime.ledger().account_projection("acct-alpha");
        let debt_balance = projection.balance_of(AccountCode::Debt);
        assert_eq!(
            debt_balance.credit().checked_sub(debt_balance.debit())?,
            Money::zero()
        );
        let interest_balance = projection.balance_of(AccountCode::InterestPayable);
        assert_eq!(
            interest_balance
                .credit()
                .checked_sub(interest_balance.debit())?,
            Money::zero()
        );
        let financing_balance = projection.balance_of(AccountCode::FinancingFeePayable);
        assert_eq!(
            financing_balance
                .credit()
                .checked_sub(financing_balance.debit())?
                .minor_units(),
            5_000_000
        );

        let replay = result.runtime.apply_monthly_dividend_to_outstanding_debt(
            "acct-alpha",
            7,
            Money::from_minor_units(40_000_000),
            result.market_state.view(),
        )?;
        assert_eq!(replay, first);
        assert_eq!(
            result
                .runtime
                .monthly_dividend_debt_offset("acct-alpha", 7)?
                .minor_units(),
            40_000_000
        );
        assert!(result.runtime.has_outstanding_debt("acct-alpha")?);

        let cleared = result.runtime.apply_monthly_dividend_to_outstanding_debt(
            "acct-alpha",
            8,
            Money::from_minor_units(5_000_000),
            result.market_state.view(),
        )?;
        assert_eq!(cleared.minor_units(), 5_000_000);
        assert!(!result.runtime.has_outstanding_debt("acct-alpha")?);
        Ok(())
    }

    fn market_order(
        runtime: &LiveCashStockRuntimeV1,
        tick: u64,
        side: OrderSide,
        quantity: i64,
        key: &str,
    ) -> Result<OrderSubmissionCommandV1, Box<dyn std::error::Error>> {
        Ok(OrderSubmissionCommandV1::new(
            "acct-alpha".to_owned(),
            "equity:aaa".to_owned(),
            OrderType::Market,
            side,
            Quantity::from_units(quantity)?,
            None,
            None,
            None,
            TimeInForce::Gtc,
            runtime.generation_id(),
            key.to_owned(),
            tick,
            0,
        )?)
    }

    fn positive_cash_delta(transaction: &LedgerTransaction) -> Result<Money, LiveRuntimeError> {
        let mut debit = Money::zero();
        let mut credit = Money::zero();
        for posting in transaction.postings() {
            if posting.account_code() == AccountCode::CashFree {
                debit = debit
                    .checked_add(posting.debit_amount())
                    .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                credit = credit
                    .checked_add(posting.credit_amount())
                    .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
            }
        }
        debit
            .checked_sub(credit)
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))
    }

    #[test]
    fn cash_sell_proceeds_auto_repay_debt_and_payables_in_priority(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut result = crate::live_market_session_tests::bootstrap_with_cash(2, 8_000_000)?;
        let buy = market_order(
            &result.runtime,
            result.market_state.ledger_tick(),
            OrderSide::Buy,
            10,
            "sell-offset-buy",
        )?;
        assert_eq!(
            result
                .runtime
                .submit(&buy, result.market_state.view())?
                .status(),
            OrderCommandStatus::Accepted
        );
        result
            .runtime
            .execute_market_tick(&mut result.market_state)?;
        assert!(!result
            .runtime
            .accounts
            .positions()
            .lots("acct-alpha")
            .is_empty());

        seed_credit_accounts(
            &mut result.runtime,
            result.market_state.ledger_tick(),
            vec![
                LedgerPosting::debit_posting(
                    AccountCode::ExternalFleet,
                    Money::from_minor_units(1_150_000),
                )?,
                LedgerPosting::credit_posting(AccountCode::Debt, Money::from_minor_units(400_000))?,
                LedgerPosting::credit_posting(
                    AccountCode::InterestPayable,
                    Money::from_minor_units(300_000),
                )?,
                LedgerPosting::credit_posting(
                    AccountCode::FinancingFeePayable,
                    Money::from_minor_units(200_000),
                )?,
                LedgerPosting::credit_posting(
                    AccountCode::BorrowFeePayable,
                    Money::from_minor_units(150_000),
                )?,
                LedgerPosting::credit_posting(
                    AccountCode::DividendPayable,
                    Money::from_minor_units(100_000),
                )?,
            ],
            "sell-proceeds-priority",
        )?;
        assert!(result.runtime.has_outstanding_debt("acct-alpha")?);
        let cash_before = result.runtime.cash_balance("acct-alpha")?;

        let sell = market_order(
            &result.runtime,
            result.market_state.ledger_tick(),
            OrderSide::Sell,
            10,
            "sell-offset-sell",
        )?;
        assert_eq!(
            result
                .runtime
                .submit(&sell, result.market_state.view())?
                .status(),
            OrderCommandStatus::Accepted
        );
        result
            .runtime
            .execute_market_tick(&mut result.market_state)?;
        assert!(result
            .runtime
            .accounts
            .positions()
            .lots("acct-alpha")
            .is_empty());

        let proceeds = result
            .runtime
            .recent_ledger_transactions("acct-alpha", 64)?
            .into_iter()
            .filter(|transaction| {
                transaction.kind() == LedgerTransactionKind::TradeSettlement
                    && transaction
                        .source_business_key()
                        .is_some_and(|key| key.starts_with("sector_bourse.fill/"))
            })
            .find_map(|transaction| {
                positive_cash_delta(transaction)
                    .ok()
                    .filter(|value| value.minor_units() > 0)
            })
            .ok_or("sell fill transaction did not credit cash")?;
        let mut remaining = proceeds.minor_units();
        let debt_paid = remaining.min(400_000);
        remaining -= debt_paid;
        let interest_paid = remaining.min(300_000);
        remaining -= interest_paid;
        let financing_paid = remaining.min(200_000);
        remaining -= financing_paid;
        let borrow_paid = remaining.min(150_000);

        let projection = result.runtime.ledger().account_projection("acct-alpha");
        let outstanding = |account_code: AccountCode| -> Result<i64, LiveRuntimeError> {
            let balance = projection.balance_of(account_code);
            Ok(balance
                .credit()
                .checked_sub(balance.debit())
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?
                .minor_units())
        };
        assert_eq!(outstanding(AccountCode::Debt)?, 400_000 - debt_paid);
        assert_eq!(
            outstanding(AccountCode::InterestPayable)?,
            300_000 - interest_paid
        );
        assert_eq!(
            outstanding(AccountCode::FinancingFeePayable)?,
            200_000 - financing_paid
        );
        assert_eq!(
            outstanding(AccountCode::BorrowFeePayable)?,
            150_000 - borrow_paid
        );
        assert_eq!(outstanding(AccountCode::DividendPayable)?, 100_000);
        assert_eq!(result.runtime.cash_balance("acct-alpha")?, cash_before);
        assert!(result.runtime.has_outstanding_debt("acct-alpha")?);

        let recent = result
            .runtime
            .recent_ledger_transactions("acct-alpha", 64)?;
        assert_eq!(
            recent
                .iter()
                .filter(|transaction| {
                    transaction.kind() == LedgerTransactionKind::DebtRepayment
                        && transaction
                            .source_business_key()
                            .is_some_and(|key| key.starts_with("sector_bourse.trade-proceeds-"))
                })
                .count(),
            1
        );
        assert_eq!(
            recent
                .iter()
                .filter(|transaction| {
                    transaction.kind() == LedgerTransactionKind::ObligationPayment
                        && transaction
                            .source_business_key()
                            .is_some_and(|key| key.starts_with("sector_bourse.trade-proceeds-"))
                })
                .count(),
            1
        );

        let restored = LiveCashStockRuntimeV1::restore(
            result.runtime.capture_snapshot()?,
            result.market_state.view(),
        )?;
        let restored_projection = restored.ledger().account_projection("acct-alpha");
        assert_eq!(
            restored_projection.balance_of(AccountCode::Debt).credit(),
            projection.balance_of(AccountCode::Debt).credit()
        );
        assert_eq!(
            restored.cash_balance("acct-alpha")?,
            result.runtime.cash_balance("acct-alpha")?
        );
        Ok(())
    }

    #[test]
    fn short_cover_released_cash_auto_repays_debt_and_payables(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut result = crate::live_market_session_tests::bootstrap_with_cash(2, 20_000_000)?;
        let open = market_order(
            &result.runtime,
            result.market_state.ledger_tick(),
            OrderSide::Sell,
            10,
            "cover-offset-open",
        )?;
        assert_eq!(
            result
                .runtime
                .submit_open_short(&open, result.market_state.view())?
                .status(),
            OrderCommandStatus::Accepted
        );
        result
            .runtime
            .execute_market_tick(&mut result.market_state)?;
        assert!(!result
            .runtime
            .short_position_books()
            .get("acct-alpha")
            .ok_or("short position book is missing")?
            .lots()
            .is_empty());

        seed_credit_accounts(
            &mut result.runtime,
            result.market_state.ledger_tick(),
            vec![
                LedgerPosting::debit_posting(
                    AccountCode::ExternalFleet,
                    Money::from_minor_units(15_000),
                )?,
                LedgerPosting::credit_posting(AccountCode::Debt, Money::from_minor_units(10_000))?,
                LedgerPosting::credit_posting(
                    AccountCode::InterestPayable,
                    Money::from_minor_units(5_000),
                )?,
            ],
            "cover-proceeds-priority",
        )?;
        assert!(result.runtime.has_outstanding_debt("acct-alpha")?);

        let cover = market_order(
            &result.runtime,
            result.market_state.ledger_tick(),
            OrderSide::Buy,
            10,
            "cover-offset-cover",
        )?;
        assert_eq!(
            result
                .runtime
                .submit_close_short(&cover, result.market_state.view())?
                .status(),
            OrderCommandStatus::Accepted
        );
        result
            .runtime
            .execute_market_tick(&mut result.market_state)?;
        assert!(result
            .runtime
            .short_position_books()
            .get("acct-alpha")
            .is_none_or(|book| book.lots().is_empty()));
        assert!(!result.runtime.has_outstanding_debt("acct-alpha")?);
        let projection = result.runtime.ledger().account_projection("acct-alpha");
        assert_eq!(
            projection.balance_of(AccountCode::Debt).credit(),
            projection.balance_of(AccountCode::Debt).debit()
        );
        assert_eq!(
            projection.balance_of(AccountCode::InterestPayable).credit(),
            projection.balance_of(AccountCode::InterestPayable).debit()
        );
        Ok(())
    }

    #[test]
    fn short_open_preview_reports_account_indebted_without_mutation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut result = crate::live_market_session_tests::bootstrap_with_cash(2, 5_000_000)?;
        seed_credit_accounts(
            &mut result.runtime,
            result.market_state.ledger_tick(),
            vec![
                LedgerPosting::debit_posting(
                    AccountCode::ExternalFleet,
                    Money::from_minor_units(25_000),
                )?,
                LedgerPosting::credit_posting(AccountCode::Debt, Money::from_minor_units(25_000))?,
            ],
            "short-preview-indebted",
        )?;
        let before = result.runtime.capture_snapshot()?;
        let preview = result.runtime.preview_open_short(
            &market_order(
                &result.runtime,
                result.market_state.ledger_tick(),
                OrderSide::Sell,
                10,
                "short-preview-indebted",
            )?,
            result.market_state.view(),
        )?;
        assert!(!preview.can_open());
        assert_eq!(preview.reason_code(), Some("ACCOUNT_INDEBTED"));
        assert_eq!(result.runtime.capture_snapshot()?, before);
        Ok(())
    }
}
