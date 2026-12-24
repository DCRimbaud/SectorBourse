//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/live_runtime/market.rs
//! Crate：sxb-application
//!
//! 职责：
//!   商品目录、报价、商品合约开平仓与到期结算。
//!
//! 边界与不变量：
//!   仅通过 LiveCashStockRuntimeV1 的单一事务 facade 调用；方法在同一候选状态上校验并提交，
//!   失败不得留下半状态，公开类型与序列化格式由父模块统一维护。
//!
//! 最近修改：2026-12-24
//! SXB-RUST-FILE-HEADER:END

use super::*;

impl LiveCashStockRuntimeV1 {
    /// 以完整候选事务执行商品 LONG 开仓。
    ///
    /// 合约由已提交产品目录和运行时冻结策略派生，调用方不能自行提交价格、乘数或合约。
    /// book 和账本必须同时成功，否则原运行时保持不变。
    #[allow(clippy::too_many_arguments)]
    pub fn open_commodity_contract(
        &mut self,
        client_request_id: &str,
        account_id: &str,
        commodity: &CommodityKeyV1,
        side: CommodityPositionSideV1,
        quantity: Quantity,
        evidence: CommodityMarketEvidenceV1<'_>,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<CommodityTradeOutcomeV1, LiveRuntimeError> {
        let (candidate, outcome) = self.prepare_commodity_open_candidate(
            client_request_id,
            account_id,
            commodity,
            side,
            quantity,
            evidence,
            market,
        )?;
        self.publish_commodity_candidate(candidate, market)?;
        Ok(outcome)
    }
    /// 预览商品 LONG FIFO 平仓；不修改任何 owner。
    pub fn preview_commodity_close(
        &self,
        account_id: &str,
        contract: &CommodityContractV1,
        side: CommodityPositionSideV1,
        quantity: Quantity,
        evidence: CommodityMarketEvidenceV1<'_>,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<CommodityTradePreviewV1, LiveRuntimeError> {
        self.require_account(account_id)?;
        require_commodity_long(side)?;
        let command = self.commodity_close_command(
            self.unique_commodity_preview_request_id(account_id, CommodityCashflowKindV1::Close),
            account_id,
            contract,
            side,
            quantity,
            evidence,
            market,
        )?;
        let mut book = self.commodity_contract_book.clone();
        let outcome = book
            .close(&command)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        self.commodity_trade_preview(account_id, outcome.intent(), contract)
    }
    /// 以完整候选事务执行商品 LONG FIFO 平仓。
    #[allow(clippy::too_many_arguments)]
    pub fn close_commodity_contract(
        &mut self,
        client_request_id: &str,
        account_id: &str,
        contract: &CommodityContractV1,
        side: CommodityPositionSideV1,
        quantity: Quantity,
        evidence: CommodityMarketEvidenceV1<'_>,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<CommodityTradeOutcomeV1, LiveRuntimeError> {
        let (candidate, outcome) = self.prepare_commodity_close_candidate(
            client_request_id,
            account_id,
            contract,
            side,
            quantity,
            evidence,
            market,
        )?;
        self.publish_commodity_candidate(candidate, market)?;
        Ok(outcome)
    }
    /// 应用调用方认证的商品日终 mark；只更新商品风险标记，不产生账本交易。
    pub fn mark_commodity_contract(
        &mut self,
        contract: &CommodityContractV1,
        mark: CommoditySettlementMarkV1,
        evidence: CommodityMarketEvidenceV1<'_>,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<CommodityMarkOutcomeV1, LiveRuntimeError> {
        let (candidate, outcome) =
            self.prepare_commodity_mark_candidate(contract, mark, evidence, market)?;
        self.publish_commodity_candidate(candidate, market)?;
        Ok(outcome)
    }
    /// 对一个冻结合约的全部账户执行一次性认证最终价现金结算。
    ///
    /// 每个账户先由商品 book 生成完整 intent，再映射为平衡账本交易。任一账户或任一笔
    /// 账本失败都不会发布任何账户的 book 或现金变化；不会自动移仓。
    pub fn expire_commodity_contract(
        &mut self,
        client_request_id: &str,
        contract: &CommodityContractV1,
        final_mark: &CommoditySettlementMarkV1,
        evidence: CommodityMarketEvidenceV1<'_>,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<LiveCommodityExpiryOutcomeV1, LiveRuntimeError> {
        let (candidate, outcome) = self.prepare_commodity_expiry_candidate(
            client_request_id,
            contract,
            final_mark,
            evidence,
            market,
        )?;
        self.publish_commodity_candidate(candidate, market)?;
        Ok(outcome)
    }
    /// 提交一笔外部钱包充提产生的账本交易。
    ///
    /// <p>交易必须已经是 COMMITTED，账户必须存在且 tick 不得倒退。方法在私有候选上完成
    /// 全部账本校验和状态哈希验证后才发布，因此拒绝或溢出不会留下半状态。</p>
    pub fn commit_ledger_transaction(
        &mut self,
        transaction: LedgerTransaction,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<CommitResult, LiveRuntimeError> {
        self.commit_ledger_transaction_for_kinds(
            transaction,
            &[
                LedgerTransactionKind::Deposit,
                LedgerTransactionKind::Withdrawal,
            ],
            "external cash command accepts DEPOSIT or WITHDRAWAL only",
            market,
        )
    }
    #[allow(clippy::too_many_arguments)]
    pub(super) fn prepare_commodity_close_candidate(
        &self,
        client_request_id: &str,
        account_id: &str,
        contract: &CommodityContractV1,
        side: CommodityPositionSideV1,
        quantity: Quantity,
        evidence: CommodityMarketEvidenceV1<'_>,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(Self, CommodityTradeOutcomeV1), LiveRuntimeError> {
        self.require_account(account_id)?;
        require_commodity_long(side)?;
        let client_request_id =
            require_identifier(client_request_id.to_owned(), "clientRequestId", 128)?;
        let command = self.commodity_close_command(
            client_request_id,
            account_id,
            contract,
            side,
            quantity,
            evidence,
            market,
        )?;
        let mut candidate = self.clone();
        let outcome = candidate
            .commodity_contract_book
            .close(&command)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        candidate.commit_commodity_intent(outcome.intent(), outcome.status())?;
        Ok((candidate, outcome))
    }
    pub(super) fn prepare_commodity_mark_candidate(
        &self,
        contract: &CommodityContractV1,
        mark: CommoditySettlementMarkV1,
        evidence: CommodityMarketEvidenceV1<'_>,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(Self, CommodityMarkOutcomeV1), LiveRuntimeError> {
        self.validate_commodity_market_evidence(evidence)?;
        if mark.contract() != contract {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity mark contract differs from the requested contract",
            ));
        }
        if mark.game_day() != market.day_id()
            || mark.certified_at_tick() > market.local_tick()
            || mark.valid_until_tick() < market.local_tick()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity mark is not valid for the current live day and tick",
            ));
        }
        let quote =
            self.commodity_quote_from_evidence(contract.commodity(), evidence, false, market)?;
        if quote.game_day() != mark.game_day()
            || quote.tick() != mark.certified_at_tick()
            || quote.source_hash() != mark.source_hash()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity mark source does not match the committed quote evidence",
            ));
        }
        let command =
            CommodityMarkToMarketCommandV1::new(market.day_id(), market.local_tick(), mark)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let mut candidate = self.clone();
        let outcome = candidate
            .commodity_contract_book
            .mark_to_market(&command)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        Ok((candidate, outcome))
    }
    pub(super) fn prepare_commodity_expiry_candidate(
        &self,
        client_request_id: &str,
        contract: &CommodityContractV1,
        final_mark: &CommoditySettlementMarkV1,
        evidence: CommodityMarketEvidenceV1<'_>,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(Self, LiveCommodityExpiryOutcomeV1), LiveRuntimeError> {
        let client_request_id =
            require_identifier(client_request_id.to_owned(), "clientRequestId", 128)?;
        if market.day_id() < contract.expiry_game_day() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "commodity contract has not reached its expiry day",
            ));
        }
        let mut candidate = self.clone();
        let mut accounts = candidate
            .commodity_contract_book
            .positions()
            .values()
            .filter(|position| position.contract() == contract)
            .map(|position| position.account_id().to_owned())
            .collect::<BTreeSet<_>>();
        let mut existing = candidate
            .commodity_contract_book
            .expiries()
            .values()
            .filter(|settlement| settlement.contract() == contract)
            .cloned()
            .collect::<Vec<_>>();
        existing.sort_by(|left, right| left.account_id().cmp(right.account_id()));
        if accounts.is_empty() {
            if existing.is_empty() {
                return Err(failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "commodity expiry has no remaining position",
                ));
            }
            for settlement in &existing {
                let request_id = stable_id(
                    "commodity-expire",
                    &[
                        &client_request_id,
                        settlement.account_id(),
                        contract.contract_instrument_id(),
                    ],
                );
                let command = CommodityExpireToCashCommandV1::new(
                    request_id,
                    settlement.account_id().to_owned(),
                    contract.clone(),
                    settlement.game_day(),
                    final_mark.certified_at_tick(),
                    final_mark.clone(),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
                let replay = candidate
                    .commodity_contract_book
                    .expire_to_cash(&command)
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
                if replay.status() != CommodityMutationStatusV1::Replayed {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "commodity expiry replay did not match its existing settlement",
                    ));
                }
                for intent in settlement.intents() {
                    self.validate_existing_commodity_intent_ledger(intent)?;
                }
            }
            return Ok((
                candidate,
                LiveCommodityExpiryOutcomeV1 {
                    status: CommodityMutationStatusV1::Replayed,
                    settlements: existing,
                },
            ));
        }
        if !existing.is_empty() {
            return Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "commodity expiry has both settled records and remaining positions",
            ));
        }

        self.validate_commodity_market_evidence(evidence)?;
        if final_mark.contract() != contract
            || final_mark.game_day() != contract.expiry_game_day()
            || final_mark.certified_at_tick() > market.local_tick()
            || final_mark.valid_until_tick() < market.local_tick()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity final mark is not the certified expiry mark",
            ));
        }
        let quote =
            self.commodity_quote_from_evidence(contract.commodity(), evidence, false, market)?;
        if quote.game_day() != final_mark.game_day()
            || quote.tick() != final_mark.certified_at_tick()
            || quote.source_hash() != final_mark.source_hash()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity final mark source does not match the committed quote evidence",
            ));
        }

        let mut settlements = Vec::with_capacity(accounts.len());
        for account_id in std::mem::take(&mut accounts) {
            let request_id = stable_id(
                "commodity-expire",
                &[
                    &client_request_id,
                    &account_id,
                    contract.contract_instrument_id(),
                ],
            );
            let command = CommodityExpireToCashCommandV1::new(
                request_id,
                account_id,
                contract.clone(),
                market.day_id(),
                final_mark.certified_at_tick(),
                final_mark.clone(),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let outcome = candidate
                .commodity_contract_book
                .expire_to_cash(&command)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            if outcome.status() != CommodityMutationStatusV1::Applied {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "commodity expiry unexpectedly replayed before owner publication",
                ));
            }
            settlements.push(outcome.settlement().clone());
        }
        for settlement in &settlements {
            for intent in settlement.intents() {
                candidate.commit_commodity_intent(intent, CommodityMutationStatusV1::Applied)?;
            }
        }
        Ok((
            candidate,
            LiveCommodityExpiryOutcomeV1 {
                status: CommodityMutationStatusV1::Applied,
                settlements,
            },
        ))
    }
    pub(super) fn resolve_commodity_open(
        &self,
        commodity: &CommodityKeyV1,
        quantity: Quantity,
        evidence: CommodityMarketEvidenceV1<'_>,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<ResolvedCommodityOpenV1, LiveRuntimeError> {
        if quantity.units() <= 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "commodity quantity must be positive",
            ));
        }
        self.validate_commodity_market_evidence(evidence)?;
        let record = evidence
            .catalog
            .catalog()
            .registry()
            .record(commodity)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::UnknownInstrument,
                    commodity.canonical_key(),
                )
            })?;
        if record.state() != CommodityListingStateV1::Listed {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                format!("commodity {} is not listed", commodity.canonical_key()),
            ));
        }
        let (contract_policy, margin_policy) = self.commodity_open_policies()?;
        let contract = contract_policy
            .current_contract(commodity, market.day_id())
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        if !contract.allows_new_position(market.day_id()) {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "commodity current contract no longer allows new positions",
            ));
        }
        let quote = self.commodity_quote_from_evidence(commodity, evidence, true, market)?;
        let price = quote.ask().ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity quote has no executable ask",
            )
        })?;
        if price.raw() <= 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity ask must be positive",
            ));
        }
        let notional = commodity_notional(price, quantity, contract.multiplier_units())
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
        let fee = self
            .reservation_policy
            .fee_for(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        let margin = margin_policy
            .initial_margin(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        if margin.minor_units() != notional.minor_units() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "commodity opening margin must equal the full notional",
            ));
        }
        Ok(ResolvedCommodityOpenV1 {
            contract_policy,
            margin_policy,
            contract,
            quantity,
            price,
            fee,
        })
    }
    #[allow(clippy::too_many_arguments)]
    pub(super) fn commodity_close_command(
        &self,
        client_request_id: String,
        account_id: &str,
        contract: &CommodityContractV1,
        side: CommodityPositionSideV1,
        quantity: Quantity,
        evidence: CommodityMarketEvidenceV1<'_>,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<CommodityCloseCommandV1, LiveRuntimeError> {
        if quantity.units() <= 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "commodity close quantity must be positive",
            ));
        }
        let quote =
            self.commodity_quote_from_evidence(contract.commodity(), evidence, true, market)?;
        let price = quote.bid().ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity quote has no executable bid",
            )
        })?;
        if price.raw() <= 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity bid must be positive",
            ));
        }
        let notional = commodity_notional(price, quantity, contract.multiplier_units())
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
        let fee = self
            .reservation_policy
            .fee_for(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        CommodityCloseCommandV1::new(
            client_request_id,
            account_id.to_owned(),
            contract.clone(),
            side,
            quantity,
            price,
            market.day_id(),
            fee,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))
    }
    pub(super) fn commodity_open_command(
        &self,
        client_request_id: String,
        account_id: &str,
        resolved: &ResolvedCommodityOpenV1,
        evidence: CommodityMarketEvidenceV1<'_>,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<CommodityOpenCommandV1, LiveRuntimeError> {
        let margin_reservation_id = stable_id(
            "commodity-margin",
            &[
                account_id,
                &client_request_id,
                evidence.expected_catalog_state_hash,
                evidence.expected_quote_state_hash,
            ],
        );
        CommodityOpenCommandV1::new(
            client_request_id,
            account_id.to_owned(),
            resolved.contract.clone(),
            CommodityPositionSideV1::Long,
            resolved.quantity,
            resolved.price,
            market.day_id(),
            resolved.fee,
            margin_reservation_id,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))
    }
    pub(super) fn commodity_open_policies(
        &self,
    ) -> Result<(CommodityContractPolicyV1, CommodityMarginPolicyV1), LiveRuntimeError> {
        let default_contract = CommodityContractPolicyV1::current_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        let default_margin = CommodityMarginPolicyV1::current_default()
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
        if self.commodity_contract_book_is_pristine()
            && self.commodity_contract_policy == default_contract
            && self.commodity_margin_policy == default_margin
        {
            let margin_policy = CommodityMarginPolicyV1::new(
                COMMODITY_FULL_CASH_MARGIN_POLICY_ID.to_owned(),
                RatePpm::from_ppm(RATE_PPM_UNIT_DENOMINATOR).map_err(|error| {
                    child(LiveRuntimeErrorCode::InvalidConfig, error.to_string())
                })?,
                RatePpm::from_ppm(RATE_PPM_UNIT_DENOMINATOR).map_err(|error| {
                    child(LiveRuntimeErrorCode::InvalidConfig, error.to_string())
                })?,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
            let contract_policy = CommodityContractPolicyV1::new(
                COMMODITY_FULL_CASH_CONTRACT_POLICY_ID.to_owned(),
                default_contract.cycle_game_days(),
                default_contract.settlement_window_game_days(),
                default_contract.multiplier_units(),
                margin_policy.policy_id().to_owned(),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
            return Ok((contract_policy, margin_policy));
        }
        if self.commodity_margin_policy.initial_margin_ppm().ppm() != RATE_PPM_UNIT_DENOMINATOR
            || self.commodity_contract_policy.margin_policy_id()
                != self.commodity_margin_policy.policy_id()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "commodity opening requires a frozen 100% cash margin policy",
            ));
        }
        Ok((
            self.commodity_contract_policy.clone(),
            self.commodity_margin_policy.clone(),
        ))
    }
    pub(super) fn commodity_contract_book_is_pristine(&self) -> bool {
        let book = &self.commodity_contract_book;
        book.positions().is_empty()
            && book.intents().is_empty()
            && book.receipts().is_empty()
            && book.marks().is_empty()
            && book.expiries().is_empty()
            && book.next_open_sequence() == 1
            && book.current_game_day() == 0
    }
    pub(super) fn unique_commodity_preview_request_id(
        &self,
        account_id: &str,
        kind: CommodityCashflowKindV1,
    ) -> String {
        let receipts = self.commodity_contract_book.receipts();
        for sequence in 0..=receipts.len() {
            let candidate = format!("commodity-preview-{sequence}");
            if !receipts.values().any(|receipt| {
                receipt.account_id() == account_id
                    && receipt.kind() == kind
                    && receipt.client_request_id() == candidate
            }) {
                return candidate;
            }
        }
        format!("commodity-preview-{}", receipts.len().saturating_add(1))
    }
    pub(super) fn commodity_trade_preview(
        &self,
        account_id: &str,
        intent: &CommodityCashflowIntentV1,
        contract: &CommodityContractV1,
    ) -> Result<CommodityTradePreviewV1, LiveRuntimeError> {
        let notional = commodity_notional(
            intent.price(),
            intent.quantity(),
            contract.multiplier_units(),
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
        let net_free_cash_change = intent
            .cash_delta()
            .checked_sub(intent.margin_delta())
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
        let required_cash = if net_free_cash_change.is_negative() {
            Money::from_minor_units(
                net_free_cash_change
                    .minor_units()
                    .checked_neg()
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "commodity preview cash requirement overflow",
                        )
                    })?,
            )
        } else {
            Money::zero()
        };
        Ok(CommodityTradePreviewV1 {
            kind: intent.kind(),
            account_id: account_id.to_owned(),
            contract: contract.clone(),
            side: intent.side(),
            quantity: intent.quantity(),
            price: intent.price(),
            notional,
            fee: intent.fee(),
            margin_delta: intent.margin_delta(),
            realized_pnl: intent.realized_pnl(),
            cash_delta: intent.cash_delta(),
            available_cash: self.cash_balance(account_id)?,
            required_cash,
        })
    }
    pub(super) fn validate_commodity_market_evidence(
        &self,
        evidence: CommodityMarketEvidenceV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        if evidence.catalog.state_hash() != evidence.expected_catalog_state_hash {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity product catalog state hash does not match the committed evidence",
            ));
        }
        if evidence.quotes.registry().state_hash() != evidence.expected_quote_state_hash {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity quote state hash does not match the committed evidence",
            ));
        }
        Ok(())
    }
    pub(super) fn commodity_quote_from_evidence(
        &self,
        commodity: &CommodityKeyV1,
        evidence: CommodityMarketEvidenceV1<'_>,
        require_current: bool,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<CommodityQuoteV1, LiveRuntimeError> {
        self.validate_commodity_market_evidence(evidence)?;
        let quote = evidence
            .quotes
            .registry()
            .quote(commodity)
            .cloned()
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::UnknownInstrument,
                    commodity.canonical_key(),
                )
            })?;
        if require_current
            && (quote.game_day() != market.day_id() || quote.tick() != market.local_tick())
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidMarketState,
                "commodity quote day or tick does not match the live runtime",
            ));
        }
        Ok(quote)
    }
    pub(super) fn commit_commodity_intent(
        &mut self,
        intent: &CommodityCashflowIntentV1,
        book_status: CommodityMutationStatusV1,
    ) -> Result<CommitResult, LiveRuntimeError> {
        let plan = commodity_cashflow_transaction(intent)
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?;
        let ledger_result = self
            .accounts
            .commit_ledger_transaction(plan.transaction().clone())
            .map_err(|error| {
                let code = if error.code() == LedgerErrorCode::NegativeCashSubaccount {
                    LiveRuntimeErrorCode::InsufficientCash
                } else {
                    LiveRuntimeErrorCode::LedgerRejected
                };
                child(code, error)
            })?;
        match (book_status, ledger_result) {
            (CommodityMutationStatusV1::Applied, CommitResult::Committed)
            | (CommodityMutationStatusV1::Replayed, CommitResult::Replayed) => Ok(ledger_result),
            _ => Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "commodity book and ledger replay status disagree",
            )),
        }
    }
    pub(super) fn validate_existing_commodity_intent_ledger(
        &self,
        intent: &CommodityCashflowIntentV1,
    ) -> Result<(), LiveRuntimeError> {
        let plan = commodity_cashflow_transaction(intent)
            .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
        let existing = self
            .accounts
            .ledger()
            .find_committed_transaction(intent.account_id(), plan.transaction().transaction_id())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "existing commodity expiry intent has no committed ledger transaction",
                )
            })?;
        if existing != plan.transaction() {
            return Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "existing commodity expiry ledger transaction differs from its intent",
            ));
        }
        Ok(())
    }
    pub(super) fn publish_commodity_candidate(
        &mut self,
        candidate: Self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        candidate.validate_state_with_market(market)?;
        *self = candidate;
        Ok(())
    }
}
