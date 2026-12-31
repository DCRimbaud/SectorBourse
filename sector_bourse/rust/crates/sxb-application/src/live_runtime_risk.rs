//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/live_runtime_risk.rs
//! Crate：sxb-application
//!
//! 职责：
//!   从 live runtime 已提交的账本、持仓、报价、订单融资来源和保证金容量 registry 派生股票风险
//!   输入与结果，供 READ_RISK 和保证金预占共同使用。
//!
//! 边界与不变量：
//!   风险输入只能读取 runtime 自身状态；账户、generation、quote 日/tick、持仓数量、现金科目和
//!   reservedMarginCapacity 必须来自同一已校验运行时。读取不得修改任何 owner。
//!
//! 已知风险：
//!   旧档持仓继续使用固定零售策略；新现金批次使用全额保证金，新保证金批次使用逐单杠杆派生
//!   的初始/维持/预警/强平阈值。融资借款日单利由日终账本按实际借款本金计收，未付部分保留为
//!   应付且不滚入本金；强平后无持仓的残余融资借款先由自由现金偿还，剩余缺口转入无担保欠款，
//!   欠款期间禁止新交易，钱包存款与自动月报净股息会自动冲抵。强平执行由 live runtime 消费
//!   同一风险快照；价格标记仍必须由外部已提交 quote 提供。
//!
//! 最近修改：2026-12-11
//! SXB-RUST-FILE-HEADER:END

use std::collections::BTreeMap;

use sxb_ledger::{AccountCode, AccountProjection};
use sxb_orders::ReservationKind;
use sxb_risk::{
    StockRiskCalculator, StockRiskError, StockRiskErrorCode, StockRiskInputV1, StockRiskMarkV1,
    StockRiskPolicyV1, StockRiskPositionMarginAmountsV1, StockRiskPositionV1,
    StockRiskReasonCodeV1, StockRiskResultV1,
};
use sxb_types::{MarginLeverageV1, Money, RATE_PPM_MIN, RATE_PPM_UNIT_DENOMINATOR};

use super::live_runtime::{LiveCashStockRuntimeV1, LiveRuntimeError, LiveRuntimeErrorCode};
use crate::LiveMarketViewV1;

impl LiveCashStockRuntimeV1 {
    /// 从当前 runtime 的已提交状态评估一个账户的股票风险。
    ///
    /// 该方法只读；账户不存在或内部账本/持仓证据无法形成合法风险输入时返回稳定错误。mark 缺失、
    /// 过期、未来或 generation 不一致时返回 `StockRiskResultV1::Unavailable`，不会伪造空快照。
    pub fn stock_risk_result(
        &self,
        account_id: &str,
        market: LiveMarketViewV1<'_>,
    ) -> Result<StockRiskResultV1, LiveRuntimeError> {
        if !self.account_ids().contains(account_id) {
            return Err(runtime_failure(
                LiveRuntimeErrorCode::InvalidCommand,
                format!("risk account {account_id} is not registered"),
            ));
        }
        let policy = StockRiskPolicyV1::current_retail_default().map_err(risk_input_failure)?;
        if let Some(reason) = mark_calendar_reason(self, account_id, market) {
            return Ok(StockRiskResultV1::Unavailable(reason));
        }
        let input = derive_risk_input(self, account_id, policy, market)?;
        Ok(StockRiskCalculator.evaluate(&input))
    }

    /// 计算账户按成本口径计量的权益，供只读风险和离线不变量审计使用。
    ///
    /// <p>该值减去借款、欠款、应付与空头负债后包含持仓成本，不包含未实现浮盈；
    /// 新开仓可用保证金据此阻止浮盈在未平仓前循环放大购买力，而强平仍使用市值权益。
    pub fn stock_risk_cost_basis_equity(
        &self,
        account_id: &str,
    ) -> Result<Money, LiveRuntimeError> {
        if !self.account_ids().contains(account_id) {
            return Err(runtime_failure(
                LiveRuntimeErrorCode::InvalidCommand,
                format!("risk account {account_id} is not registered"),
            ));
        }
        let projection = self.ledger().account_projection(account_id);
        let cash_free = cash_balance(&projection, AccountCode::CashFree)?;
        let cash_reserved_order = cash_balance(&projection, AccountCode::CashReservedOrder)?;
        let cash_restricted_short = cash_balance(&projection, AccountCode::CashRestrictedShort)?;
        let cash_settlement_holdback =
            cash_balance(&projection, AccountCode::CashSettlementHoldback)?;
        let cash_payable_reserve = cash_balance(&projection, AccountCode::CashPayableReserve)?;
        let loan = liability_balance(&projection, AccountCode::MarginLoan)?;
        let debt = liability_balance(&projection, AccountCode::Debt)?;
        let payable = payable_balance(&projection)?;
        let long_carrying = cash_balance(&projection, AccountCode::LongPosition)?;
        let short_liability = liability_balance(&projection, AccountCode::ShortPosition)?;
        let cash_total = add_money(
            add_money(
                add_money(
                    add_money(cash_free, cash_reserved_order)?,
                    cash_restricted_short,
                )?,
                cash_settlement_holdback,
            )?,
            cash_payable_reserve,
        )?;
        add_money(cash_total, long_carrying)?
            .checked_sub(short_liability)
            .map_err(|_| {
                runtime_failure(LiveRuntimeErrorCode::Overflow, "short liability overflow")
            })?
            .checked_sub(loan)
            .map_err(|_| runtime_failure(LiveRuntimeErrorCode::Overflow, "loan equity overflow"))?
            .checked_sub(debt)
            .map_err(|_| runtime_failure(LiveRuntimeErrorCode::Overflow, "debt equity overflow"))?
            .checked_sub(payable)
            .map_err(|_| runtime_failure(LiveRuntimeErrorCode::Overflow, "payable equity overflow"))
    }
}

fn derive_risk_input(
    runtime: &LiveCashStockRuntimeV1,
    account_id: &str,
    policy: StockRiskPolicyV1,
    market: LiveMarketViewV1<'_>,
) -> Result<StockRiskInputV1, LiveRuntimeError> {
    let projection = runtime.ledger().account_projection(account_id);
    let cash_free = cash_balance(&projection, AccountCode::CashFree)?;
    let cash_reserved_order = cash_balance(&projection, AccountCode::CashReservedOrder)?;
    let cash_restricted_short = cash_balance(&projection, AccountCode::CashRestrictedShort)?;
    let cash_settlement_holdback = cash_balance(&projection, AccountCode::CashSettlementHoldback)?;
    let cash_payable_reserve = cash_balance(&projection, AccountCode::CashPayableReserve)?;
    let loan = liability_balance(&projection, AccountCode::MarginLoan)?;
    let debt = liability_balance(&projection, AccountCode::Debt)?;
    let payable = payable_balance(&projection)?;
    let long_carrying = cash_balance(&projection, AccountCode::LongPosition)?;
    let short_liability = liability_balance(&projection, AccountCode::ShortPosition)?;
    let cash_total = add_money(
        add_money(
            add_money(
                add_money(cash_free, cash_reserved_order)?,
                cash_restricted_short,
            )?,
            cash_settlement_holdback,
        )?,
        cash_payable_reserve,
    )?;
    // 新开仓购买力采用成本口径权益：持仓浮盈不能在未平仓前继续生成额度，
    // 浮亏仍通过市值权益自然削减额度；强平和健康度仍使用上面的市值口径。
    let cost_basis_equity = add_money(cash_total, long_carrying)?
        .checked_sub(short_liability)
        .map_err(|_| runtime_failure(LiveRuntimeErrorCode::Overflow, "short liability overflow"))?
        .checked_sub(loan)
        .map_err(|_| runtime_failure(LiveRuntimeErrorCode::Overflow, "loan equity overflow"))?
        .checked_sub(debt)
        .map_err(|_| runtime_failure(LiveRuntimeErrorCode::Overflow, "debt equity overflow"))?
        .checked_sub(payable)
        .map_err(|_| runtime_failure(LiveRuntimeErrorCode::Overflow, "payable equity overflow"))?;
    let reserved_margin_capacity = runtime.margin_capacity().total_held(account_id);
    let positions = risk_positions(runtime, account_id, market)?;
    let as_of_tick = i64::try_from(market.ledger_tick()).map_err(|_| {
        runtime_failure(
            LiveRuntimeErrorCode::Overflow,
            "runtime tick exceeds Java long",
        )
    })?;
    StockRiskInputV1::new(
        account_id.to_owned(),
        policy,
        as_of_tick,
        cash_free,
        cash_reserved_order,
        cash_restricted_short,
        cash_settlement_holdback,
        cash_payable_reserve,
        loan,
        debt,
        payable,
        reserved_margin_capacity,
        positions,
    )
    .map(|input| input.with_cost_basis_equity(cost_basis_equity))
    .map_err(risk_input_failure)
}

fn cash_balance(
    projection: &AccountProjection,
    account_code: AccountCode,
) -> Result<Money, LiveRuntimeError> {
    projection
        .balance_of(account_code)
        .net_debit()
        .map_err(|error| runtime_failure(LiveRuntimeErrorCode::LedgerRejected, error.to_string()))
}

fn liability_balance(
    projection: &AccountProjection,
    account_code: AccountCode,
) -> Result<Money, LiveRuntimeError> {
    let balance = projection.balance_of(account_code);
    balance
        .credit()
        .checked_sub(balance.debit())
        .map_err(|error| runtime_failure(LiveRuntimeErrorCode::Overflow, error.to_string()))
}

fn payable_balance(projection: &AccountProjection) -> Result<Money, LiveRuntimeError> {
    let mut total = Money::zero();
    for account_code in [
        AccountCode::DividendPayable,
        AccountCode::AuditPayable,
        AccountCode::ForcedRefundPayable,
        AccountCode::ExternalLossPayable,
        AccountCode::InterestPayable,
        AccountCode::BorrowFeePayable,
        AccountCode::FinancingFeePayable,
        AccountCode::SettlementPayable,
        AccountCode::FeePayable,
        AccountCode::FundRedemptionPayable,
    ] {
        total = total
            .checked_add(liability_balance(projection, account_code)?)
            .map_err(|error| runtime_failure(LiveRuntimeErrorCode::Overflow, error.to_string()))?;
    }
    Ok(total)
}

fn risk_positions(
    runtime: &LiveCashStockRuntimeV1,
    account_id: &str,
    market: LiveMarketViewV1<'_>,
) -> Result<Vec<StockRiskPositionV1>, LiveRuntimeError> {
    let mut signed_by_instrument = BTreeMap::<String, i64>::new();
    let mut long_financing = BTreeMap::<String, Vec<LongLotFinancingV1>>::new();
    let mut short_units_by_instrument = BTreeMap::<String, i64>::new();
    for lot in runtime.positions().lots(account_id) {
        let signed_units = i64::try_from(lot.signed_quantity()).map_err(|_| {
            runtime_failure(
                LiveRuntimeErrorCode::Overflow,
                "position quantity exceeds Java long",
            )
        })?;
        add_signed_units(&mut signed_by_instrument, lot.instrument_id(), signed_units)?;
        long_financing
            .entry(lot.instrument_id().to_owned())
            .or_default()
            .push(LongLotFinancingV1 {
                units: signed_units,
                financing: long_lot_financing(runtime, account_id, lot.source_fill_id())?,
            });
    }
    if let Some(book) = runtime.short_position_books().get(account_id) {
        for lot in book.lots().values() {
            let units = lot.quantity().units();
            let signed_units = units.checked_neg().ok_or_else(|| {
                runtime_failure(
                    LiveRuntimeErrorCode::Overflow,
                    "short quantity negation overflow",
                )
            })?;
            add_signed_units(&mut signed_by_instrument, lot.instrument_id(), signed_units)?;
            let current = short_units_by_instrument
                .entry(lot.instrument_id().to_owned())
                .or_insert(0);
            *current = current.checked_add(units).ok_or_else(|| {
                runtime_failure(LiveRuntimeErrorCode::Overflow, "short quantity overflow")
            })?;
        }
    }
    signed_by_instrument.retain(|_, units| *units != 0);
    let explicit_margin_amounts = long_financing
        .values()
        .flatten()
        .any(|lot| lot.financing != LongFinancingV1::Legacy);
    let generation_id = runtime.generation_id().to_string();
    let policy = StockRiskPolicyV1::current_retail_default().map_err(risk_input_failure)?;
    let mut positions = Vec::with_capacity(signed_by_instrument.len());
    for (instrument_id, signed_units) in signed_by_instrument {
        let mark = match market.quote(&instrument_id) {
            None => StockRiskMarkV1::missing(),
            Some(quote) => {
                let quote_tick = i64::try_from(market.ledger_tick()).map_err(|_| {
                    runtime_failure(
                        LiveRuntimeErrorCode::Overflow,
                        "runtime tick exceeds Java long",
                    )
                })?;
                let state = runtime.circuit_breaker_states().get(&instrument_id);
                if state.is_none()
                    || quote.generation_id() != generation_id
                    || quote.day_id() != market.day_id()
                    || quote.tick() != market.local_tick()
                {
                    StockRiskMarkV1::inconsistent()
                } else if state
                    .as_ref()
                    .and_then(|value| value.paused_until_tick())
                    .is_some_and(|until| quote_tick < until)
                {
                    let state = state.as_ref().ok_or_else(|| {
                        runtime_failure(
                            LiveRuntimeErrorCode::SnapshotMismatch,
                            "circuit breaker state is missing",
                        )
                    })?;
                    let price = if signed_units > 0 {
                        state.last_accepted_bid()
                    } else {
                        state.last_accepted_ask()
                    }
                    .ok_or_else(|| {
                        runtime_failure(
                            LiveRuntimeErrorCode::SnapshotMismatch,
                            "paused circuit breaker has no side-specific accepted quote",
                        )
                    })?;
                    let tick = state.last_accepted_tick().ok_or_else(|| {
                        runtime_failure(
                            LiveRuntimeErrorCode::SnapshotMismatch,
                            "paused circuit breaker has no accepted risk tick",
                        )
                    })?;
                    let evidence = runtime.circuit_breaker_evidence_hash(&instrument_id, state)?;
                    StockRiskMarkV1::available(price, tick, evidence).map_err(risk_input_failure)?
                } else {
                    let price = if signed_units > 0 {
                        quote.bid()
                    } else {
                        quote.ask()
                    };
                    StockRiskMarkV1::available(price, quote_tick, quote.snapshot_hash().to_owned())
                        .map_err(risk_input_failure)?
                }
            }
        };
        if explicit_margin_amounts {
            let price = mark.risk_exit_price().ok_or_else(|| {
                runtime_failure(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "explicit margin position requires an available mark",
                )
            })?;
            let mut amounts = MarginAmountAccumulatorV1::default();
            if let Some(lots) = long_financing.get(&instrument_id) {
                for lot in lots {
                    let notional = checked_units_notional(price, lot.units)?;
                    add_financing_margin(&mut amounts, notional, lot.financing, &policy)?;
                }
            }
            if let Some(units) = short_units_by_instrument.get(&instrument_id) {
                let notional = checked_units_notional(price, *units)?;
                add_policy_margin(&mut amounts, notional, &policy)?;
            }
            positions.push(
                StockRiskPositionV1::new_with_margin_amounts(
                    instrument_id,
                    signed_units,
                    mark,
                    amounts.finish()?,
                )
                .map_err(risk_input_failure)?,
            );
        } else {
            positions.push(
                StockRiskPositionV1::new(instrument_id, signed_units, mark)
                    .map_err(risk_input_failure)?,
            );
        }
    }
    Ok(positions)
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum LongFinancingV1 {
    Cash,
    Margin(MarginLeverageV1),
    Legacy,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct LongLotFinancingV1 {
    units: i64,
    financing: LongFinancingV1,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
struct MarginAmountAccumulatorV1 {
    initial: Money,
    maintenance: Money,
    warning: Money,
    liquidation: Money,
}

impl MarginAmountAccumulatorV1 {
    fn finish(self) -> Result<StockRiskPositionMarginAmountsV1, LiveRuntimeError> {
        StockRiskPositionMarginAmountsV1::new(
            self.initial,
            self.maintenance,
            self.warning,
            self.liquidation,
        )
        .map_err(risk_input_failure)
    }
}

fn long_lot_financing(
    runtime: &LiveCashStockRuntimeV1,
    account_id: &str,
    source_fill_id: &str,
) -> Result<LongFinancingV1, LiveRuntimeError> {
    let Some(fill) = runtime.orders().fill_by_id(source_fill_id) else {
        return Ok(LongFinancingV1::Legacy);
    };
    let Some(order) = runtime
        .orders()
        .order(account_id, fill.command().order_id())
    else {
        return Ok(LongFinancingV1::Legacy);
    };
    let Some(reservation_id) = order.reservation_id() else {
        return Ok(LongFinancingV1::Legacy);
    };
    let Some(reservation) = runtime.orders().reservation(reservation_id) else {
        return Ok(LongFinancingV1::Legacy);
    };
    Ok(match reservation.kind() {
        ReservationKind::OpenCashBuy => LongFinancingV1::Cash,
        ReservationKind::OpenMarginLong if !reservation.uses_legacy_default_leverage() => {
            LongFinancingV1::Margin(reservation.margin_leverage())
        }
        ReservationKind::OpenMarginLong | ReservationKind::OpenShort => LongFinancingV1::Legacy,
        ReservationKind::CloseLong | ReservationKind::CloseShort => LongFinancingV1::Legacy,
    })
}

fn checked_units_notional(price: sxb_types::Price, units: i64) -> Result<Money, LiveRuntimeError> {
    let amount = price
        .raw()
        .checked_mul(units)
        .ok_or_else(|| runtime_failure(LiveRuntimeErrorCode::Overflow, "risk notional overflow"))?;
    Ok(Money::from_minor_units(amount))
}

fn add_financing_margin(
    amounts: &mut MarginAmountAccumulatorV1,
    notional: Money,
    financing: LongFinancingV1,
    policy: &StockRiskPolicyV1,
) -> Result<(), LiveRuntimeError> {
    match financing {
        LongFinancingV1::Cash => {
            amounts.initial = add_money(amounts.initial, notional)?;
        }
        LongFinancingV1::Margin(leverage) => {
            amounts.initial = add_money(
                amounts.initial,
                apply_margin_ppm(notional, leverage.initial_margin_ppm())?,
            )?;
            amounts.maintenance = add_money(
                amounts.maintenance,
                apply_margin_ppm(notional, leverage.maintenance_margin_ppm())?,
            )?;
            amounts.warning = add_money(
                amounts.warning,
                apply_margin_ppm(notional, leverage.warning_margin_ppm())?,
            )?;
            amounts.liquidation = add_money(
                amounts.liquidation,
                apply_margin_ppm(notional, leverage.liquidation_margin_ppm())?,
            )?;
        }
        LongFinancingV1::Legacy => add_policy_margin(amounts, notional, policy)?,
    }
    Ok(())
}

fn add_policy_margin(
    amounts: &mut MarginAmountAccumulatorV1,
    notional: Money,
    policy: &StockRiskPolicyV1,
) -> Result<(), LiveRuntimeError> {
    amounts.initial = add_money(
        amounts.initial,
        apply_margin_ppm(notional, policy.initial_margin_rate().ppm())?,
    )?;
    amounts.maintenance = add_money(
        amounts.maintenance,
        apply_margin_ppm(notional, policy.maintenance_margin_rate().ppm())?,
    )?;
    amounts.warning = add_money(
        amounts.warning,
        apply_margin_ppm(notional, policy.warning_margin_rate().ppm())?,
    )?;
    amounts.liquidation = add_money(
        amounts.liquidation,
        apply_margin_ppm(notional, policy.liquidation_margin_rate().ppm())?,
    )?;
    Ok(())
}

fn apply_margin_ppm(notional: Money, ppm: i64) -> Result<Money, LiveRuntimeError> {
    if !(RATE_PPM_MIN..=sxb_types::RATE_PPM_MAX).contains(&ppm) {
        return Err(runtime_failure(
            LiveRuntimeErrorCode::InvalidConfig,
            "margin rate ppm is outside the supported range",
        ));
    }
    let amount = sxb_math::mul_div_ceiling(notional.minor_units(), ppm, RATE_PPM_UNIT_DENOMINATOR)
        .map_err(|_| runtime_failure(LiveRuntimeErrorCode::Overflow, "margin amount overflow"))?;
    Ok(Money::from_minor_units(amount))
}

fn add_money(left: Money, right: Money) -> Result<Money, LiveRuntimeError> {
    left.checked_add(right)
        .map_err(|_| runtime_failure(LiveRuntimeErrorCode::Overflow, "margin amount overflow"))
}

fn add_signed_units(
    signed_by_instrument: &mut BTreeMap<String, i64>,
    instrument_id: &str,
    signed_units: i64,
) -> Result<(), LiveRuntimeError> {
    let current = signed_by_instrument
        .entry(instrument_id.to_owned())
        .or_insert(0);
    *current = current.checked_add(signed_units).ok_or_else(|| {
        runtime_failure(LiveRuntimeErrorCode::Overflow, "position quantity overflow")
    })?;
    Ok(())
}

fn mark_calendar_reason(
    runtime: &LiveCashStockRuntimeV1,
    account_id: &str,
    market: LiveMarketViewV1<'_>,
) -> Option<StockRiskReasonCodeV1> {
    let generation_id = runtime.generation_id().to_string();
    let mut instruments = runtime
        .positions()
        .lots(account_id)
        .iter()
        .map(|lot| lot.instrument_id().to_owned())
        .collect::<Vec<_>>();
    if let Some(book) = runtime.short_position_books().get(account_id) {
        instruments.extend(
            book.lots()
                .values()
                .map(|lot| lot.instrument_id().to_owned()),
        );
    }
    instruments.sort_unstable();
    instruments.dedup();
    for instrument_id in &instruments {
        let Some(quote) = market.quote(instrument_id) else {
            continue;
        };
        let Some(state) = runtime.circuit_breaker_states().get(instrument_id) else {
            return Some(StockRiskReasonCodeV1::InconsistentMark);
        };
        if quote.generation_id() != generation_id {
            return Some(StockRiskReasonCodeV1::InconsistentMark);
        }
        if quote.day_id() < market.day_id() {
            return Some(StockRiskReasonCodeV1::StaleMark);
        }
        if quote.day_id() > market.day_id() || quote.tick() > market.local_tick() {
            return Some(StockRiskReasonCodeV1::InconsistentMark);
        }
        if state.last_tick() != Some(i64::try_from(market.ledger_tick()).ok()?) {
            return Some(StockRiskReasonCodeV1::InconsistentMark);
        }
    }
    None
}

fn risk_input_failure(error: StockRiskError) -> LiveRuntimeError {
    let code = match error.code() {
        StockRiskErrorCode::Overflow => LiveRuntimeErrorCode::Overflow,
        StockRiskErrorCode::InvalidMark => LiveRuntimeErrorCode::InvalidMarketState,
        StockRiskErrorCode::InvalidIdentifier
        | StockRiskErrorCode::InvalidPolicy
        | StockRiskErrorCode::InvalidAmount
        | StockRiskErrorCode::InvalidTick
        | StockRiskErrorCode::DuplicateInstrument
        | StockRiskErrorCode::ContractMismatch => LiveRuntimeErrorCode::SnapshotMismatch,
    };
    runtime_failure(code, error.to_string())
}

fn runtime_failure(code: LiveRuntimeErrorCode, diagnostic: impl Into<String>) -> LiveRuntimeError {
    LiveRuntimeError::new(code, diagnostic)
}
