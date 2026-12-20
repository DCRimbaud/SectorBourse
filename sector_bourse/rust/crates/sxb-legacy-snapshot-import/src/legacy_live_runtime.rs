//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/legacy_live_runtime.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   在隔离的只读导入路径中严格解码旧 HISTORY live_runtime 载荷，并复核旧报价、嵌套域、
//!   终止回执、规范 JSON 与根状态哈希之间的闭合关系。
//!
//! 边界与不变量：
//!   不调用生产 live snapshot 解码器，不恢复写权限，不补默认值；旧市场字段只作为历史证据
//!   保留在本模块内。任何未知字段、非规范编码、重复身份或不可重算哈希都必须失败。
//!
//! 已知风险：
//!   该入口只证明历史载荷内部闭合，不把旧报价重新注入当前生产 live runtime。
//!
//! 最近修改：2026-12-20
//! SXB-RUST-FILE-HEADER:END

use serde::{Deserialize, Serialize};
use serde_json::value::RawValue;
use std::collections::{BTreeMap, BTreeSet};
use sxb_application::{
    AccountsRuntimeV1, LiveTerminationSettlementCommandV1, OfficialCloseHistoryV1,
    MAX_OFFICIAL_CLOSE_TICKS_PER_DAY,
};
use sxb_canonical::CanonicalWriter;
use sxb_ledger::{
    decode_snapshot, decode_transaction_json, encode_transaction_json, AccountCode, LedgerSnapshot,
    LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_market::LiquiditySnapshot;
use sxb_orders::{
    decode_order_snapshot, OrderReservationPolicyV1, OrderStatus, RuntimeCashOrderSnapshotV1,
};
use sxb_positions::{decode_position_snapshot, RuntimePositionSnapshotV1};
use sxb_products::{
    decode_commodity_contract_book, encode_commodity_contract_book,
    CommodityContractBookSnapshotV1, CommodityContractBookV1, CommodityContractPolicyV1,
    CommodityMarginPolicyV1,
};
use sxb_risk::{
    decode_circuit_breaker_state, decode_liquidation_confirmation_state,
    decode_liquidation_plan_snapshot, decode_margin_capacity_snapshot,
    encode_circuit_breaker_state, encode_liquidation_confirmation_state, CircuitBreakerPolicyV1,
    CircuitBreakerStateV1, LiquidationConfirmationStateV1, LiquidationPlanSnapshotV1,
    LiquidationPlanV1, MarginCapacityBookV1, StockBorrowContractStatusV1, StockBorrowPoolPolicyV1,
    StockBorrowPoolSnapshotV1, StockRiskPolicyV1,
};
use sxb_settlement::TerminationSettlementCommandV1;
use sxb_short::{
    decode_short_position_book_snapshot, encode_short_position_book_snapshot, ShortPositionBookV1,
};
use sxb_types::{GenerationId, Money, Price, Quantity, RateBps, RatePpm};

const MAX_CANONICAL_BYTES: usize = 96 * 1024 * 1024;
const LIVE_SNAPSHOT_HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_CASH_STOCK_SNAPSHOT_V1";
const COMMODITY_CONTRACT_POLICY_HASH_DOMAIN: &str =
    "SECTOR_BOURSE_LIVE_COMMODITY_CONTRACT_POLICY_V1";
const TERMINATION_TERMS_HASH_DOMAIN: &str = "LIVE_TERMINATION_CASH_SETTLEMENT_TERMS_V1";
const TERMINATION_RECEIPT_HASH_DOMAIN: &str = "LIVE_TERMINATION_SETTLEMENT_RECEIPT_V1";
const TERMINATION_RECEIPT_EVENT_PREFIX: &str = "term-receipt-";
const WORKFLOW_TERMINATION_BUSINESS_KEY_PREFIX: &str = "sector_bourse.termination-batch/";
const ABI6_LEGACY_TERMINATION_EVENT_PREFIX: &str = "term-event-";
const TERMINATION_CASHFLOW_VERSION: u32 = 1;
const MAX_TERMINATION_RECEIPTS: usize = 4_096;
const MAX_IDENTIFIER_BYTES: usize = 256;
const ACCOUNT_IDENTIFIER_MAX_BYTES: usize = 64;

const LEGACY_MARKET_FIELDS: [&str; 4] = ["day_id", "tick", "ticks_per_day", "quotes"];

pub(crate) struct LegacyLiveRuntimeSummary {
    schema_version: u32,
    generation_id: GenerationId,
    state_hash: String,
    quote_count: usize,
    normalized_encoding_matches: bool,
}

impl LegacyLiveRuntimeSummary {
    pub(crate) const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    pub(crate) const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    pub(crate) fn state_hash(&self) -> &str {
        &self.state_hash
    }

    pub(crate) const fn quote_count(&self) -> usize {
        self.quote_count
    }

    /// 旧报价若经过 tick 归一化或借券费率迁移，原始文本不等同于迁移后的规范编码。
    pub(crate) const fn normalized_encoding_matches(&self) -> bool {
        self.normalized_encoding_matches
    }
}

pub(crate) fn has_legacy_market_fields(source: &str) -> bool {
    crate::json::parse_object(source).is_ok_and(|object| {
        LEGACY_MARKET_FIELDS
            .iter()
            .any(|field| object.contains_key(field))
    })
}

pub(crate) fn decode_legacy_live_cash_stock_snapshot(
    source: &str,
) -> Result<LegacyLiveRuntimeSummary, String> {
    if source.len() > MAX_CANONICAL_BYTES {
        return Err("旧 live snapshot 超过 96 MiB 规范编码预算。".to_owned());
    }
    let root: LegacyLiveSnapshotDto = serde_json::from_str(source)
        .map_err(|error| format!("旧 live snapshot JSON 解码失败：{error}"))?;
    let state = validate_legacy_live_snapshot(&root)?;
    let canonical = serde_json::to_string(&root)
        .map_err(|error| format!("旧 live snapshot 规范编码失败：{error}"))?;
    if canonical != source {
        return Err(format!(
            "旧 live snapshot 不是精确规范 JSON：{}",
            first_text_difference(source, &canonical)
        ));
    }
    let recomputed = compute_legacy_state_hash(&state)?;
    if root.state_hash != recomputed {
        return Err(format!(
            "旧 live snapshot state_hash 不可重算：声明={}，重算={}",
            root.state_hash, recomputed
        ));
    }
    Ok(LegacyLiveRuntimeSummary {
        schema_version: state.schema_version,
        generation_id: state.generation_id,
        state_hash: root.state_hash,
        quote_count: state.quotes.len(),
        normalized_encoding_matches: !state.legacy_quote_normalized && !state.legacy_fee_migrated,
    })
}

pub(crate) fn decode_legacy_live_quotes_array_json(
    source: &str,
) -> Result<Vec<LiquiditySnapshot>, String> {
    if source.len() > MAX_CANONICAL_BYTES {
        return Err("旧 live 报价数组超过 96 MiB 规范编码预算。".to_owned());
    }
    let values: Vec<LegacyLiveQuoteArrayItemDto> = serde_json::from_str(source)
        .map_err(|error| format!("旧 live 报价数组 JSON 解码失败：{error}"))?;
    let canonical = serde_json::to_string(&values)
        .map_err(|error| format!("旧 live 报价数组规范编码失败：{error}"))?;
    if canonical != source {
        return Err(format!(
            "旧 live 报价数组不是精确规范 JSON：{}",
            first_text_difference(source, &canonical)
        ));
    }
    let mut instruments = BTreeSet::new();
    let mut quotes = Vec::with_capacity(values.len());
    for value in values {
        let quote_dto = value.into_legacy_quote_dto();
        let quote = build_quote(&quote_dto, quote_dto.tick)?;
        if quote.snapshot_hash() != quote_dto.snapshot_hash {
            return Err(format!(
                "旧 live 报价 {} 的 snapshot_hash 不可重算。",
                quote_dto.instrument_id
            ));
        }
        if !instruments.insert(quote.instrument_id().to_owned()) {
            return Err(format!(
                "旧 live 报价数组包含重复标的 {}。",
                quote.instrument_id()
            ));
        }
        quotes.push(quote);
    }
    Ok(quotes)
}

fn validate_legacy_live_snapshot(
    root: &LegacyLiveSnapshotDto,
) -> Result<ValidatedLegacyLive, String> {
    if root.schema_version != 1 {
        return Err("旧 live snapshot schema_version 必须为 1。".to_owned());
    }
    if !(1..=11).contains(&root.canonical_encoding_version) {
        return Err(format!(
            "旧 live snapshot canonical_encoding_version {} 不在 1..=11。",
            root.canonical_encoding_version
        ));
    }
    let version = root.canonical_encoding_version;
    if (version == 1 && !root.termination_receipts.is_empty())
        || (matches!(version, 2 | 3) && root.termination_receipts.is_empty())
    {
        return Err("旧 live snapshot 版本与终止回执存在性矛盾。".to_owned());
    }
    if root.ticks_per_day == 0 || root.ticks_per_day as usize > MAX_OFFICIAL_CLOSE_TICKS_PER_DAY {
        return Err("旧 live snapshot ticks_per_day 超出官方收盘契约范围。".to_owned());
    }
    if root.max_active_orders == 0 {
        return Err("旧 live snapshot max_active_orders 必须为正数。".to_owned());
    }
    let generation_id = GenerationId::parse(&root.generation_id)
        .map_err(|error| format!("旧 live snapshot generation_id 无效：{error}"))?;
    let reservation_policy = validate_policy(&root.reservation_policy)?;
    let local_tick = root
        .tick
        .checked_rem(u64::from(root.ticks_per_day))
        .ok_or_else(|| "旧 live snapshot 局部 tick 归一化失败。".to_owned())?;

    let mut account_ids = BTreeSet::new();
    let mut previous_account: Option<&str> = None;
    for account_id in &root.account_ids {
        validate_identifier(account_id, "accountId", ACCOUNT_IDENTIFIER_MAX_BYTES)?;
        if previous_account.is_some_and(|previous| previous >= account_id.as_str()) {
            return Err("旧 live snapshot account_ids 未严格递增。".to_owned());
        }
        previous_account = Some(account_id);
        account_ids.insert(account_id.clone());
    }
    if account_ids.is_empty() {
        return Err("旧 live snapshot 至少需要一个账户。".to_owned());
    }

    if root.quotes.is_empty() {
        return Err("旧 live snapshot 至少需要一个报价。".to_owned());
    }
    let mut quotes = BTreeMap::new();
    let mut legacy_quote_normalized = false;
    let mut previous_instrument: Option<&str> = None;
    for quote in &root.quotes {
        if previous_instrument.is_some_and(|previous| previous >= quote.instrument_id.as_str()) {
            return Err("旧 live snapshot quotes 未按 instrument_id 严格递增。".to_owned());
        }
        previous_instrument = Some(&quote.instrument_id);
        let (snapshot, normalized) = validate_quote(quote, root, local_tick)?;
        legacy_quote_normalized |= normalized;
        if !quotes
            .insert(
                quote.instrument_id.clone(),
                ValidatedQuote {
                    snapshot_hash: quote.snapshot_hash.clone(),
                    tick_budget_units: u64::try_from(snapshot.tick_budget().units())
                        .map_err(|_| "旧 live snapshot tick_budget 为负。".to_owned())?,
                    daily_player_budget_units: u64::try_from(
                        snapshot.daily_player_budget().units(),
                    )
                    .map_err(|_| "旧 live snapshot daily_player_budget 为负。".to_owned())?,
                },
            )
            .is_none()
        {
            return Err(format!("旧 live snapshot 重复报价 {}", quote.instrument_id));
        }
    }
    let ledger = decode_snapshot(root.ledger.get())
        .map_err(|error| format!("旧 live snapshot 账本解码失败：{error}"))?;
    let positions = decode_position_snapshot(root.positions.get())
        .map_err(|error| format!("旧 live snapshot 持仓解码失败：{error}"))?;
    let orders = decode_order_snapshot(root.orders.get())
        .map_err(|error| format!("旧 live snapshot 订单解码失败：{error}"))?;
    AccountsRuntimeV1::restore(&ledger, &positions, &orders)
        .map_err(|error| format!("旧 live snapshot 账户 owner 恢复失败：{error}"))?;
    validate_owner_registry(
        &account_ids,
        &quotes,
        generation_id,
        &ledger,
        &positions,
        &orders,
        root.max_active_orders,
    )?;

    let tick_consumed =
        validate_consumptions(&root.tick_consumed, &quotes, "tick_consumed", |quote| {
            quote.tick_budget_units
        })?;
    let day_consumed =
        validate_consumptions(&root.day_consumed, &quotes, "day_consumed", |quote| {
            quote.daily_player_budget_units
        })?;
    let tick_receipts = validate_tick_receipts(
        &root.tick_receipts,
        root.day_id,
        root.tick,
        root.ticks_per_day,
        &orders,
    )?;

    if root.termination_receipts.len() > MAX_TERMINATION_RECEIPTS {
        return Err(format!(
            "旧 live snapshot 终止回执数超过 {MAX_TERMINATION_RECEIPTS}。"
        ));
    }
    let mut termination_receipts = Vec::with_capacity(root.termination_receipts.len());
    let mut previous_termination_key: Option<&str> = None;
    let mut receipt_idempotency = BTreeSet::new();
    let mut receipt_transactions = BTreeSet::new();
    for receipt in &root.termination_receipts {
        if previous_termination_key
            .is_some_and(|previous| previous >= receipt.idempotency_key.as_str())
        {
            return Err("旧 live snapshot termination_receipts 未按幂等键严格递增。".to_owned());
        }
        previous_termination_key = Some(&receipt.idempotency_key);
        let validated = validate_termination_receipt(
            receipt,
            version,
            generation_id,
            &account_ids,
            &quotes,
            &positions,
            &ledger,
        )?;
        if !receipt_idempotency.insert(validated.idempotency_key.clone()) {
            return Err("旧 live snapshot 终止回执幂等键重复。".to_owned());
        }
        if !receipt_transactions.insert(validated.transaction_id.clone()) {
            return Err("旧 live snapshot 终止回执交易身份重复。".to_owned());
        }
        termination_receipts.push(validated);
    }
    let derived_v3 = termination_receipts
        .iter()
        .any(|receipt| receipt.explicit_audit);
    if (matches!(version, 1 | 2) && derived_v3) || (version == 3 && !derived_v3) {
        return Err("旧 live snapshot 版本与显式审计批身份矛盾。".to_owned());
    }
    validate_termination_ledger_closure(&ledger, &termination_receipts)?;

    let margin_capacity =
        validate_margin_capacity(&root.margin_capacity, generation_id, &account_ids)?;
    let (stock_borrow_pools, legacy_fee_migrated) =
        validate_stock_borrow_pools(&root.stock_borrow_pools, &account_ids, &quotes)?;
    let short_position_books = validate_short_position_books(
        &root.short_position_books,
        &account_ids,
        &stock_borrow_pools,
        &quotes,
    )?;
    let risk_confirmation_states =
        validate_risk_confirmation_states(&root.risk_confirmation_states, &account_ids, root.tick)?;
    let circuit_breaker_states = validate_circuit_breaker_states(
        &root.circuit_breaker_states,
        &quotes,
        root.day_id,
        root.tick,
    )?;
    let liquidation_plans = validate_liquidation_plans(
        &root.liquidation_plans,
        generation_id,
        root.tick,
        &account_ids,
        &quotes,
    )?;
    let (
        commodity_contract_policy,
        commodity_margin_policy,
        commodity_contract_book,
        has_commodity_state,
    ) = validate_commodity_state(root, &account_ids)?;
    let official_close_history = validate_official_close_history(root, local_tick, &quotes)?;

    let has_margin_capacity = !margin_capacity.journals().is_empty();
    let has_stock_borrow_pools = !stock_borrow_pools.is_empty();
    let has_short_position_books = !short_position_books.is_empty();
    let has_risk_confirmation_states = !risk_confirmation_states.is_empty();
    let has_circuit_breaker_states = !circuit_breaker_states.is_empty();
    let has_liquidation_plans = !liquidation_plans.is_empty();
    if (version == 4 && !has_margin_capacity)
        || (!matches!(version, 4..=11) && has_margin_capacity)
        || (matches!(version, 5 | 6) && !has_stock_borrow_pools)
        || (!matches!(version, 5..=11) && has_stock_borrow_pools)
        || (version == 6 && !has_short_position_books)
        || (!matches!(version, 6..=11) && has_short_position_books)
        || (version == 7 && !has_risk_confirmation_states)
        || (!matches!(version, 7..=11) && has_risk_confirmation_states)
        || (matches!(version, 8 | 9) && !has_circuit_breaker_states)
        || (!matches!(version, 8..=11) && has_circuit_breaker_states)
        || (version == 9 && !has_liquidation_plans)
        || (!matches!(version, 9..=11) && has_liquidation_plans)
        || (version == 10 && !has_commodity_state)
        || (!matches!(version, 10 | 11) && has_commodity_state)
    {
        return Err(format!(
            "旧 live snapshot canonical_encoding_version {version} 与实际包含域不一致。"
        ));
    }

    Ok(ValidatedLegacyLive {
        schema_version: root.schema_version,
        canonical_encoding_version: version,
        generation_id,
        day_id: root.day_id,
        tick: root.tick,
        ticks_per_day: root.ticks_per_day,
        max_active_orders: root.max_active_orders,
        reservation_policy,
        quotes,
        account_ids,
        ledger_state_hash: ledger.state_hash().to_owned(),
        positions_state_hash: positions.state_hash().to_owned(),
        orders_state_hash: orders.state_hash().to_owned(),
        tick_consumed,
        day_consumed,
        tick_receipts,
        termination_receipts,
        margin_capacity,
        stock_borrow_pools,
        short_position_books,
        risk_confirmation_states,
        circuit_breaker_states,
        liquidation_plans,
        commodity_contract_policy,
        commodity_margin_policy,
        commodity_contract_book,
        official_close_history,
        legacy_quote_normalized,
        legacy_fee_migrated,
    })
}

fn validate_policy(value: &LegacyPolicyDto) -> Result<OrderReservationPolicyV1, String> {
    let policy = OrderReservationPolicyV1::new(
        value.policy_id.clone(),
        RateBps::from_minor_units(value.price_buffer_bps)
            .map_err(|error| format!("旧预占策略 price_buffer_bps 无效：{error}"))?,
        RateBps::from_minor_units(value.impact_buffer_bps)
            .map_err(|error| format!("旧预占策略 impact_buffer_bps 无效：{error}"))?,
        RateBps::from_minor_units(value.fee_rate_bps)
            .map_err(|error| format!("旧预占策略 fee_rate_bps 无效：{error}"))?,
        Money::from_minor_units(value.minimum_fee),
    )
    .map_err(|error| format!("旧预占策略无效：{error}"))?;
    if policy.policy_hash() != value.policy_hash {
        return Err("旧预占策略哈希不可重算。".to_owned());
    }
    Ok(policy)
}

fn validate_quote(
    value: &LegacyQuoteDto,
    root: &LegacyLiveSnapshotDto,
    local_tick: u64,
) -> Result<(LiquiditySnapshot, bool), String> {
    let raw = build_quote(value, value.tick)?;
    let raw_hash_matches = raw.snapshot_hash() == value.snapshot_hash;
    let legacy_candidate = root.canonical_encoding_version <= 10
        && value.day_id == root.day_id
        && value.tick >= u64::from(root.ticks_per_day);
    let (snapshot, normalized) = if legacy_candidate {
        let normalized_tick = value
            .tick
            .checked_rem(u64::from(root.ticks_per_day))
            .ok_or_else(|| "旧报价 tick 归一化失败。".to_owned())?;
        let normalized_snapshot = build_quote(value, normalized_tick)?;
        if !raw_hash_matches && normalized_snapshot.snapshot_hash() != value.snapshot_hash {
            return Err(format!(
                "旧报价 {} 的 snapshot_hash 与原始或归一化 tick 都不一致。",
                value.instrument_id
            ));
        }
        (normalized_snapshot, true)
    } else {
        if !raw_hash_matches {
            return Err(format!(
                "旧报价 {} 的 snapshot_hash 不可重算。",
                value.instrument_id
            ));
        }
        (raw, false)
    };
    let generation = GenerationId::parse(&root.generation_id)
        .map_err(|error| format!("旧 live snapshot generation_id 无效：{error}"))?;
    let quote_generation = GenerationId::parse(snapshot.generation_id())
        .map_err(|error| format!("旧报价 generation_id 无效：{error}"))?;
    if quote_generation != generation {
        return Err(format!(
            "旧报价 {} 的 generation 与 live snapshot 不一致。",
            value.instrument_id
        ));
    }
    if (snapshot.day_id(), snapshot.tick()) > (root.day_id, local_tick) {
        return Err(format!(
            "旧报价 {} 的日内时钟晚于 live snapshot：报价={}/{}，运行时={}/{}。",
            value.instrument_id,
            snapshot.day_id(),
            snapshot.tick(),
            root.day_id,
            local_tick
        ));
    }
    Ok((snapshot, normalized))
}

fn build_quote(value: &LegacyQuoteDto, tick: u64) -> Result<LiquiditySnapshot, String> {
    LiquiditySnapshot::new(
        value.schema_version,
        value.canonical_encoding_version,
        value.instrument_id.clone(),
        tick,
        value.day_id,
        value.generation_id.clone(),
        Price::from_raw(value.clean_mark)
            .map_err(|error| format!("旧报价 clean_mark 无效：{error}"))?,
        Price::from_raw(value.bid).map_err(|error| format!("旧报价 bid 无效：{error}"))?,
        Price::from_raw(value.ask).map_err(|error| format!("旧报价 ask 无效：{error}"))?,
        RateBps::from_minor_units(value.spread_bps)
            .map_err(|error| format!("旧报价 spread_bps 无效：{error}"))?,
        RateBps::from_minor_units(value.effective_spread_bps)
            .map_err(|error| format!("旧报价 effective_spread_bps 无效：{error}"))?,
        Quantity::from_units(value.lot_size_units)
            .map_err(|error| format!("旧报价 lot_size_units 无效：{error}"))?,
        Quantity::from_units(value.base_volume_at_open)
            .map_err(|error| format!("旧报价 base_volume_at_open 无效：{error}"))?,
        Quantity::from_units(value.tick_budget)
            .map_err(|error| format!("旧报价 tick_budget 无效：{error}"))?,
        Quantity::from_units(value.daily_player_budget)
            .map_err(|error| format!("旧报价 daily_player_budget 无效：{error}"))?,
        Quantity::from_units(value.daily_player_consumed)
            .map_err(|error| format!("旧报价 daily_player_consumed 无效：{error}"))?,
        RateBps::from_minor_units(value.permanent_impact)
            .map_err(|error| format!("旧报价 permanent_impact 无效：{error}"))?,
        RateBps::from_minor_units(value.temporary_impact_cap_bps)
            .map_err(|error| format!("旧报价 temporary_impact_cap_bps 无效：{error}"))?,
        RateBps::from_minor_units(value.permanent_impact_cap_bps)
            .map_err(|error| format!("旧报价 permanent_impact_cap_bps 无效：{error}"))?,
        RateBps::from_minor_units(value.inventory_pressure_bps)
            .map_err(|error| format!("旧报价 inventory_pressure_bps 无效：{error}"))?,
        RateBps::from_minor_units(value.inventory_pressure_cap_bps)
            .map_err(|error| format!("旧报价 inventory_pressure_cap_bps 无效：{error}"))?,
        value.impact_state_version,
        value.impact_state_hash.clone(),
        value.liquidity_policy_version,
        value.liquidity_policy_hash.clone(),
        value.market_base_snapshot_hash.clone(),
        value.participant_open_input_id.clone(),
        value.participant_open_input_hash.clone(),
        value.participant_liquidity_input_id.clone(),
        value.participant_liquidity_input_hash.clone(),
        value.state_version,
    )
    .map_err(|error| format!("旧报价 {} 无效：{error}", value.instrument_id))
}

fn validate_owner_registry(
    account_ids: &BTreeSet<String>,
    quotes: &BTreeMap<String, ValidatedQuote>,
    generation_id: GenerationId,
    ledger: &LedgerSnapshot,
    positions: &RuntimePositionSnapshotV1,
    orders: &RuntimeCashOrderSnapshotV1,
    max_active_orders: u64,
) -> Result<(), String> {
    for account_id in ledger.transactions_by_account().keys() {
        if !account_ids.contains(account_id) {
            return Err(format!("旧账本账户 {account_id} 不在运行时账户表。"));
        }
    }
    for account_id in positions.accounts().keys() {
        if !account_ids.contains(account_id) {
            return Err(format!("旧持仓账户 {account_id} 不在运行时账户表。"));
        }
    }
    let mut active_by_account = BTreeMap::<String, u64>::new();
    for order in orders.orders() {
        if !account_ids.contains(order.account_id()) {
            return Err(format!(
                "旧订单账户 {} 不在运行时账户表。",
                order.account_id()
            ));
        }
        if order.generation_id() != generation_id {
            return Err(format!(
                "旧订单 {} 的 generation 与 live snapshot 不一致。",
                order.order_id()
            ));
        }
        if !quotes.contains_key(order.instrument_id()) {
            return Err(format!(
                "旧订单 {} 引用未知标的 {}。",
                order.order_id(),
                order.instrument_id()
            ));
        }
        if !order.status().is_terminal() {
            let count = active_by_account
                .entry(order.account_id().to_owned())
                .or_insert(0);
            *count = count
                .checked_add(1)
                .ok_or_else(|| "旧订单活动数量溢出。".to_owned())?;
            if *count > max_active_orders {
                return Err("旧订单活动数量超过 max_active_orders。".to_owned());
            }
        }
    }
    Ok(())
}

fn validate_consumptions<F>(
    values: &[LegacyConsumptionDto],
    quotes: &BTreeMap<String, ValidatedQuote>,
    label: &str,
    budget: F,
) -> Result<BTreeMap<String, u64>, String>
where
    F: Fn(&ValidatedQuote) -> u64,
{
    let mut result = BTreeMap::new();
    let mut previous: Option<&str> = None;
    for value in values {
        if previous.is_some_and(|key| key >= value.instrument_id.as_str()) {
            return Err(format!(
                "旧 live snapshot {label} 未按 instrument_id 严格递增。"
            ));
        }
        previous = Some(&value.instrument_id);
        let quote = quotes
            .get(&value.instrument_id)
            .ok_or_else(|| format!("旧 live snapshot {label} 引用未知标的。"))?;
        if value.consumed_units > budget(quote) {
            return Err(format!("旧 live snapshot {label} 消耗超过报价预算。"));
        }
        result.insert(value.instrument_id.clone(), value.consumed_units);
    }
    Ok(result)
}

fn validate_tick_receipts(
    values: &[LegacyReceiptDto],
    day_id: u64,
    tick: u64,
    ticks_per_day: u32,
    orders: &RuntimeCashOrderSnapshotV1,
) -> Result<BTreeMap<String, ValidatedTickReceipt>, String> {
    let mut by_request = BTreeMap::new();
    let mut previous_request: Option<&str> = None;
    for value in values {
        if previous_request.is_some_and(|key| key >= value.request_id.as_str()) {
            return Err("旧 live snapshot tick_receipts 未按 request_id 严格递增。".to_owned());
        }
        previous_request = Some(&value.request_id);
        validate_identifier(&value.request_id, "requestId", MAX_IDENTIFIER_BYTES)?;
        if violates_strict_order(&value.fill_ids) || violates_strict_order(&value.expired_order_ids)
        {
            return Err(format!(
                "旧 tick 回执 {} 的成交或过期身份未严格排序。",
                value.request_id
            ));
        }
        by_request.insert(
            value.request_id.clone(),
            ValidatedTickReceipt {
                request_id: value.request_id.clone(),
                from_day_id: value.from_day_id,
                from_tick: value.from_tick,
                to_day_id: value.to_day_id,
                to_tick: value.to_tick,
                fill_ids: value.fill_ids.clone(),
                expired_order_ids: value.expired_order_ids.clone(),
            },
        );
    }

    let mut chronological = by_request.values().collect::<Vec<_>>();
    chronological.sort_by(|left, right| {
        (left.from_day_id, left.from_tick, left.request_id.as_str()).cmp(&(
            right.from_day_id,
            right.from_tick,
            right.request_id.as_str(),
        ))
    });
    let mut previous_to = None;
    let mut all_fill_ids = BTreeSet::new();
    let mut all_expired_ids = BTreeSet::new();
    for receipt in &chronological {
        let next_tick = receipt
            .from_tick
            .checked_add(1)
            .ok_or_else(|| "旧 tick 回执源 tick 溢出。".to_owned())?;
        let rollover = next_tick
            .checked_rem(u64::from(ticks_per_day))
            .is_some_and(|value| value == 0);
        let expected_day = if rollover {
            receipt
                .from_day_id
                .checked_add(1)
                .ok_or_else(|| "旧 tick 回执源日溢出。".to_owned())?
        } else {
            receipt.from_day_id
        };
        if receipt.to_tick != next_tick
            || receipt.to_day_id != expected_day
            || (receipt.to_day_id, receipt.to_tick) > (day_id, tick)
        {
            return Err(format!(
                "旧 tick 回执 {} 的时间范围不连续。",
                receipt.request_id
            ));
        }
        let from = (receipt.from_day_id, receipt.from_tick);
        if previous_to.is_some_and(|previous| previous != from) {
            return Err("旧 tick 回执存在时间空档或重叠。".to_owned());
        }
        previous_to = Some((receipt.to_day_id, receipt.to_tick));
        for fill_id in &receipt.fill_ids {
            if !all_fill_ids.insert(fill_id.clone()) {
                return Err("旧 tick 回执包含重复成交身份。".to_owned());
            }
        }
        for order_id in &receipt.expired_order_ids {
            if !all_expired_ids.insert(order_id.clone()) {
                return Err("旧 tick 回执包含重复过期订单身份。".to_owned());
            }
        }
    }
    if let Some(last) = previous_to {
        if last != (day_id, tick) {
            return Err("旧 tick 回执链未到达 live snapshot 当前时刻。".to_owned());
        }
    }

    let committed_fill_ids = orders
        .fills()
        .iter()
        .map(|fill| fill.command().fill_id().to_owned())
        .collect::<BTreeSet<_>>();
    if all_fill_ids != committed_fill_ids {
        return Err("旧 tick 回执成交集合与订单快照不一致。".to_owned());
    }
    let fill_expired_ids = orders
        .fills()
        .iter()
        .filter(|fill| fill.command().expire_remainder())
        .map(|fill| fill.command().order_id().to_owned())
        .collect::<BTreeSet<_>>();
    if all_expired_ids
        .intersection(&fill_expired_ids)
        .next()
        .is_some()
    {
        return Err("旧过期订单同时出现在回执与成交余量中。".to_owned());
    }
    let accounted_expired = all_expired_ids
        .union(&fill_expired_ids)
        .cloned()
        .collect::<BTreeSet<_>>();
    let committed_expired = orders
        .orders()
        .iter()
        .filter(|order| order.status() == OrderStatus::Expired)
        .map(|order| order.order_id().to_owned())
        .collect::<BTreeSet<_>>();
    if accounted_expired != committed_expired {
        return Err("旧 tick 回执过期集合与订单快照不一致。".to_owned());
    }
    for receipt in &chronological {
        for order_id in &receipt.expired_order_ids {
            if !orders
                .orders()
                .iter()
                .any(|order| order.order_id() == order_id && order.status() == OrderStatus::Expired)
            {
                return Err(format!("旧 tick 回执引用非过期订单 {order_id}。"));
            }
        }
    }

    Ok(by_request)
}

fn validate_termination_receipt(
    value: &LegacyTerminationReceiptDto,
    version: u32,
    generation_id: GenerationId,
    account_ids: &BTreeSet<String>,
    quotes: &BTreeMap<String, ValidatedQuote>,
    positions: &RuntimePositionSnapshotV1,
    ledger: &LedgerSnapshot,
) -> Result<ValidatedTerminationReceipt, String> {
    let expected_generation_id = GenerationId::parse(&value.expected_generation_id)
        .map_err(|error| format!("旧终止回执 expected_generation_id 无效：{error}"))?;
    if expected_generation_id != generation_id {
        return Err("旧终止回执 expected_generation_id 与 live snapshot 不一致。".to_owned());
    }
    if !account_ids.contains(&value.account_id) {
        return Err("旧终止回执账户不在 live snapshot 账户表。".to_owned());
    }
    if !quotes.contains_key(&value.instrument_id) {
        return Err("旧终止回执标的不是 live snapshot 已提交报价。".to_owned());
    }
    let settlement = TerminationSettlementCommandV1::new(
        value.idempotency_key.clone(),
        value.account_id.clone(),
        value.company_id.clone(),
        value.instrument_id.clone(),
        value.plan_id.clone(),
        value.quote_id.clone(),
        value.quote_hash.clone(),
        value.expected_company_state_hash.clone(),
        value.expected_market_evidence_hash.clone(),
        expected_generation_id,
        value.settlement_game_day,
        value.state_generation,
    )
    .map_err(|error| format!("旧终止回执结算命令无效：{error}"))?;
    let reference_price = Price::from_raw(value.reference_price_raw)
        .map_err(|error| format!("旧终止回执参考价无效：{error}"))?;
    let fee_rate = RatePpm::from_ppm(value.fee_rate_ppm)
        .map_err(|error| format!("旧终止回执费率无效：{error}"))?;
    let fixed_fee = Money::from_minor_units(value.fixed_fee_minor_units);
    let explicit_haircut = RateBps::from_minor_units(value.explicit_haircut_bps)
        .map_err(|error| format!("旧终止回执显式折价无效：{error}"))?;
    let command = match (version, value.audit_batch_identity_hash.as_ref()) {
        (3..=11, Some(audit_hash)) => {
            LiveTerminationSettlementCommandV1::new_with_audit_batch_identity_hash(
                settlement,
                reference_price,
                fee_rate,
                fixed_fee,
                explicit_haircut,
                audit_hash.clone(),
            )
        }
        (1..=11, None) => LiveTerminationSettlementCommandV1::new(
            settlement,
            reference_price,
            fee_rate,
            fixed_fee,
            explicit_haircut,
        ),
        _ => {
            return Err(
                "旧终止回执 audit_batch_identity_hash 与 canonical_encoding_version 不匹配。"
                    .to_owned(),
            );
        }
    }
    .map_err(|error| format!("旧终止回执命令无效：{error}"))?;

    let settled_quantity = Quantity::from_units(value.settled_quantity_units)
        .map_err(|error| format!("旧终止回执结算数量无效：{error}"))?;
    if settled_quantity.units() <= 0 {
        return Err("旧终止回执结算数量必须为正。".to_owned());
    }
    let expected_terms_hash = compute_termination_terms_hash(&command)?;
    if value.terms_hash != expected_terms_hash {
        return Err("旧终止回执 terms_hash 不可重算。".to_owned());
    }
    let audit_identity = command
        .audit_batch_identity_hash()
        .map_err(|error| format!("旧终止回执审计身份无效：{error}"))?;
    let expected_transaction_id = format!("term-tx-{audit_identity}");
    if value.transaction_id != expected_transaction_id {
        return Err("旧终止回执 transaction_id 与审计批身份不一致。".to_owned());
    }
    let transaction = decode_transaction_json(&value.ledger_transaction_json)
        .map_err(|error| format!("旧终止回执账本交易解码失败：{error}"))?;
    let reencoded = encode_transaction_json(&transaction)
        .map_err(|error| format!("旧终止回执账本交易重编码失败：{error}"))?;
    if reencoded != value.ledger_transaction_json {
        return Err("旧终止回执账本交易不是精确规范 JSON。".to_owned());
    }
    let settlement_ref = command.settlement();
    let expected_source_event = format!("{TERMINATION_RECEIPT_EVENT_PREFIX}{audit_identity}");
    let expected_business_key = format!(
        "{WORKFLOW_TERMINATION_BUSINESS_KEY_PREFIX}{audit_identity}/v{TERMINATION_CASHFLOW_VERSION}"
    );
    if transaction.transaction_id() != value.transaction_id
        || transaction.account_id() != settlement_ref.account_id()
        || transaction.idempotency_key() != settlement_ref.idempotency_key()
        || transaction.kind() != LedgerTransactionKind::TerminationSettlement
        || transaction.status() != LedgerStatus::Committed
        || transaction.source_event_id() != Some(expected_source_event.as_str())
        || transaction.source_business_key() != Some(expected_business_key.as_str())
        || transaction.termination_batch_identity_hash() != Some(audit_identity.as_str())
        || transaction.settlement_cashflow_version() != Some(TERMINATION_CASHFLOW_VERSION)
        || transaction.tick() != value.state_generation
    {
        return Err("旧终止回执账本交易身份字段不一致。".to_owned());
    }
    if value.before_position_version == 0
        || value.after_position_version
            != value
                .before_position_version
                .checked_add(1)
                .ok_or_else(|| "旧终止回执持仓版本溢出。".to_owned())?
    {
        return Err("旧终止回执持仓版本范围不是单次提交。".to_owned());
    }
    if !is_lower_hex_64(&value.before_position_hash) || !is_lower_hex_64(&value.after_position_hash)
    {
        return Err("旧终止回执前后持仓哈希不是规范 SHA-256。".to_owned());
    }
    let economics = receipt_economics_from_transaction(&command, &transaction)?;
    if economics.settled_quantity != settled_quantity
        || economics.gross_notional != Money::from_minor_units(value.gross_notional_minor_units)
        || economics.explicit_haircut != Money::from_minor_units(value.explicit_haircut_minor_units)
        || economics.gross_cashflow != Money::from_minor_units(value.gross_cashflow_minor_units)
        || economics.carrying_amount != Money::from_minor_units(value.carrying_amount_minor_units)
        || economics.termination_fee != Money::from_minor_units(value.termination_fee_minor_units)
        || economics.net_cashflow != Money::from_minor_units(value.net_cashflow_minor_units)
        || economics.cash_increase != Money::from_minor_units(value.cash_increase_minor_units)
        || economics.cash_decrease != Money::from_minor_units(value.cash_decrease_minor_units)
        || economics.debt_increase != Money::from_minor_units(value.debt_increase_minor_units)
        || economics.realized_pnl != Money::from_minor_units(value.realized_pnl_minor_units)
    {
        return Err("旧终止回执经济字段与账本交易不一致。".to_owned());
    }
    let committed_position_version = positions
        .accounts()
        .get(&value.account_id)
        .map_or(0, |account| account.version());
    if committed_position_version < value.after_position_version {
        return Err("旧终止回执 after_position_version 晚于持仓快照。".to_owned());
    }
    let ledger_contains = ledger
        .transactions_by_account()
        .get(&value.account_id)
        .is_some_and(|transactions| transactions.iter().any(|entry| entry == &transaction));
    if !ledger_contains {
        return Err("旧终止回执交易不在账本快照中。".to_owned());
    }
    let receipt_hash = compute_termination_receipt_hash(
        &command,
        &value.terms_hash,
        &value.transaction_id,
        &value.ledger_transaction_json,
        &economics,
        value.before_position_version,
        &value.before_position_hash,
        value.after_position_version,
        &value.after_position_hash,
    )?;
    Ok(ValidatedTerminationReceipt {
        idempotency_key: value.idempotency_key.clone(),
        transaction_id: value.transaction_id.clone(),
        receipt_hash,
        explicit_audit: value.audit_batch_identity_hash.is_some(),
        transaction,
    })
}

struct ReceiptEconomics {
    settled_quantity: Quantity,
    gross_notional: Money,
    explicit_haircut: Money,
    gross_cashflow: Money,
    carrying_amount: Money,
    termination_fee: Money,
    net_cashflow: Money,
    cash_increase: Money,
    cash_decrease: Money,
    loan_increase: Money,
    debt_increase: Money,
    realized_pnl: Money,
}

fn receipt_economics_from_transaction(
    command: &LiveTerminationSettlementCommandV1,
    transaction: &LedgerTransaction,
) -> Result<ReceiptEconomics, String> {
    let settlement = command.settlement();
    let mut settled_units = 0_i64;
    let mut carrying = Money::zero();
    let mut fee = Money::zero();
    let mut cash_debit = Money::zero();
    let mut cash_credit = Money::zero();
    let mut loan = Money::zero();
    let mut debt = Money::zero();
    let mut pnl_debit = Money::zero();
    let mut pnl_credit = Money::zero();
    let mut position_postings = 0_u32;
    let mut fee_postings = 0_u32;
    let mut cash_postings = 0_u32;
    let mut loan_postings = 0_u32;
    let mut debt_postings = 0_u32;
    let mut pnl_postings = 0_u32;
    for posting in transaction.postings() {
        match posting.account_code() {
            AccountCode::LongPosition => {
                position_postings = position_postings
                    .checked_add(1)
                    .ok_or_else(|| "旧终止回执持仓分录计数溢出。".to_owned())?;
                if posting.debit_amount().minor_units() != 0
                    || posting.credit_amount().minor_units() <= 0
                    || posting.instrument_id() != Some(settlement.instrument_id())
                {
                    return Err("旧终止回执持仓分录方向、数量或标的无效。".to_owned());
                }
                settled_units = posting
                    .quantity()
                    .ok_or_else(|| "旧终止回执持仓分录缺少数量。".to_owned())?;
                carrying = posting.credit_amount();
            }
            AccountCode::FeeExpense => {
                fee_postings = fee_postings
                    .checked_add(1)
                    .ok_or_else(|| "旧终止回执费用分录计数溢出。".to_owned())?;
                if posting.credit_amount().minor_units() != 0
                    || posting.debit_amount().minor_units() <= 0
                {
                    return Err("旧终止回执费用分录方向无效。".to_owned());
                }
                fee = posting.debit_amount();
            }
            AccountCode::CashFree => {
                cash_postings = cash_postings
                    .checked_add(1)
                    .ok_or_else(|| "旧终止回执现金分录计数溢出。".to_owned())?;
                if posting.debit_amount().minor_units() > 0
                    && posting.credit_amount().minor_units() > 0
                {
                    return Err("旧终止回执现金分录同时借贷。".to_owned());
                }
                cash_debit = posting.debit_amount();
                cash_credit = posting.credit_amount();
            }
            AccountCode::Debt => {
                debt_postings = debt_postings
                    .checked_add(1)
                    .ok_or_else(|| "旧终止回执债务分录计数溢出。".to_owned())?;
                if posting.debit_amount().minor_units() != 0
                    || posting.credit_amount().minor_units() <= 0
                {
                    return Err("旧终止回执债务分录方向无效。".to_owned());
                }
                debt = posting.credit_amount();
            }
            AccountCode::MarginLoan => {
                loan_postings = loan_postings
                    .checked_add(1)
                    .ok_or_else(|| "旧终止回执融资分录计数溢出。".to_owned())?;
                if posting.debit_amount().minor_units() != 0
                    || posting.credit_amount().minor_units() <= 0
                {
                    return Err("旧终止回执融资分录方向无效。".to_owned());
                }
                loan = posting.credit_amount();
            }
            AccountCode::RealizedPnl => {
                pnl_postings = pnl_postings
                    .checked_add(1)
                    .ok_or_else(|| "旧终止回执盈亏分录计数溢出。".to_owned())?;
                pnl_debit = posting.debit_amount();
                pnl_credit = posting.credit_amount();
            }
            _ => return Err("旧终止回执账本交易包含意外账户分录。".to_owned()),
        }
    }
    if position_postings != 1
        || fee_postings > 1
        || cash_postings > 1
        || loan_postings > 1
        || debt_postings > 1
        || pnl_postings > 1
    {
        return Err("旧终止回执账本分录基数无效。".to_owned());
    }
    let settled_quantity = Quantity::from_units(settled_units)
        .map_err(|error| format!("旧终止回执结算数量无效：{error}"))?;
    let gross_cashflow = if cash_debit.minor_units() > 0 {
        cash_debit
            .checked_add(fee)
            .map_err(|error| format!("旧终止回执现金流重算失败：{error}"))?
    } else {
        let obligations = cash_credit
            .checked_add(loan)
            .and_then(|value| value.checked_add(debt))
            .map_err(|error| format!("旧终止回执现金义务重算失败：{error}"))?;
        fee.checked_sub(obligations)
            .map_err(|error| format!("旧终止回执毛现金流重算失败：{error}"))?
    };
    let gross_notional_units = settled_quantity
        .units()
        .checked_mul(command.reference_price().raw())
        .ok_or_else(|| "旧终止回执名义金额溢出。".to_owned())?;
    let gross_notional = Money::from_minor_units(gross_notional_units);
    let explicit_haircut = Money::from_minor_units(
        gross_notional
            .minor_units()
            .checked_sub(gross_cashflow.minor_units())
            .ok_or_else(|| "旧终止回执显式折价下溢。".to_owned())?,
    );
    let realized_pnl = pnl_credit
        .checked_sub(pnl_debit)
        .map_err(|error| format!("旧终止回执盈亏重算失败：{error}"))?;
    let net_cashflow = gross_cashflow
        .checked_sub(fee)
        .map_err(|error| format!("旧终止回执净现金流重算失败：{error}"))?;
    Ok(ReceiptEconomics {
        settled_quantity,
        gross_notional,
        explicit_haircut,
        gross_cashflow,
        carrying_amount: carrying,
        termination_fee: fee,
        net_cashflow,
        cash_increase: cash_debit,
        cash_decrease: cash_credit,
        loan_increase: loan,
        debt_increase: debt,
        realized_pnl,
    })
}

fn compute_termination_terms_hash(
    command: &LiveTerminationSettlementCommandV1,
) -> Result<String, String> {
    let mut values = vec![
        command.settlement().command_hash().to_owned(),
        command.reference_price().raw().to_string(),
        command.fee_rate().ppm().to_string(),
        command.fixed_fee().minor_units().to_string(),
        command.explicit_haircut().minor_units().to_string(),
        TERMINATION_CASHFLOW_VERSION.to_string(),
    ];
    if let Some(audit_hash) = command.explicit_audit_batch_identity_hash() {
        values.push("auditBatchIdentityHash:explicit".to_owned());
        values.push(audit_hash.to_owned());
    }
    canonical_text_hash(TERMINATION_TERMS_HASH_DOMAIN, &values)
}

#[allow(clippy::too_many_arguments)]
fn compute_termination_receipt_hash(
    command: &LiveTerminationSettlementCommandV1,
    terms_hash: &str,
    transaction_id: &str,
    ledger_transaction_json: &str,
    economics: &ReceiptEconomics,
    before_position_version: u64,
    before_position_hash: &str,
    after_position_version: u64,
    after_position_hash: &str,
) -> Result<String, String> {
    let settlement = command.settlement();
    let mut values = vec![
        settlement.command_hash().to_owned(),
        terms_hash.to_owned(),
        transaction_id.to_owned(),
        ledger_transaction_json.to_owned(),
        settlement.account_id().to_owned(),
        settlement.company_id().to_owned(),
        settlement.instrument_id().to_owned(),
        settlement.plan_id().to_owned(),
        settlement.quote_id().to_owned(),
        settlement.quote_hash().to_owned(),
        settlement.expected_company_state_hash().to_owned(),
        settlement.expected_market_evidence_hash().to_owned(),
        settlement.expected_generation_id().to_string(),
        settlement.settlement_game_day().to_string(),
        settlement.state_generation().to_string(),
        economics.settled_quantity.units().to_string(),
        economics.gross_notional.minor_units().to_string(),
        economics.explicit_haircut.minor_units().to_string(),
        economics.gross_cashflow.minor_units().to_string(),
        economics.carrying_amount.minor_units().to_string(),
        economics.termination_fee.minor_units().to_string(),
        economics.net_cashflow.minor_units().to_string(),
        economics.cash_increase.minor_units().to_string(),
        economics.cash_decrease.minor_units().to_string(),
        economics.debt_increase.minor_units().to_string(),
        economics.realized_pnl.minor_units().to_string(),
        before_position_version.to_string(),
        before_position_hash.to_owned(),
        after_position_version.to_string(),
        after_position_hash.to_owned(),
    ];
    if economics.loan_increase.minor_units() > 0 {
        values.push("loanIncrease:present".to_owned());
        values.push(economics.loan_increase.minor_units().to_string());
    }
    if let Some(audit_hash) = command.explicit_audit_batch_identity_hash() {
        values.push("auditBatchIdentityHash:explicit".to_owned());
        values.push(audit_hash.to_owned());
    }
    canonical_text_hash(TERMINATION_RECEIPT_HASH_DOMAIN, &values)
}

fn canonical_text_hash(domain: &str, values: &[String]) -> Result<String, String> {
    let mut writer =
        CanonicalWriter::new(domain).map_err(|error| format!("规范哈希域失败：{error}"))?;
    for value in values {
        writer
            .text(value)
            .map_err(|error| format!("规范哈希输入失败：{error}"))?;
    }
    Ok(writer.finish_hex())
}

fn validate_termination_ledger_closure(
    ledger: &LedgerSnapshot,
    receipts: &[ValidatedTerminationReceipt],
) -> Result<(), String> {
    if !receipts.is_empty() {
        let by_transaction = receipts
            .iter()
            .map(|receipt| (receipt.transaction_id.as_str(), receipt))
            .collect::<BTreeMap<_, _>>();
        for (account_id, transactions) in ledger.transactions_by_account() {
            for transaction in transactions {
                if transaction.kind() != LedgerTransactionKind::TerminationSettlement {
                    continue;
                }
                if is_workflow_termination_transaction(transaction) {
                    return Err("旧终止回执与工作流终止交易不能共存。".to_owned());
                }
                match by_transaction.get(transaction.transaction_id()) {
                    Some(receipt)
                        if receipt.transaction == *transaction
                            && receipt.transaction.account_id() == account_id => {}
                    Some(_) => {
                        return Err("旧终止回执与账本中的同名交易不一致。".to_owned());
                    }
                    None if is_abi6_legacy_termination_transaction(transaction) => {}
                    None => {
                        return Err(format!(
                            "旧账本账户 {account_id} 的终止交易 {} 缺少回执。",
                            transaction.transaction_id()
                        ));
                    }
                }
            }
        }
        return Ok(());
    }
    for (account_id, transactions) in ledger.transactions_by_account() {
        for transaction in transactions {
            if transaction.kind() == LedgerTransactionKind::TerminationSettlement
                && !is_workflow_termination_transaction(transaction)
                && !is_abi6_legacy_termination_transaction(transaction)
            {
                return Err(format!(
                    "旧账本账户 {account_id} 的终止交易 {} 缺少回执。",
                    transaction.transaction_id()
                ));
            }
        }
    }
    Ok(())
}

fn is_workflow_termination_transaction(transaction: &LedgerTransaction) -> bool {
    transaction.kind() == LedgerTransactionKind::TerminationSettlement
        && transaction.status() == LedgerStatus::Committed
        && transaction.idempotency_key() == transaction.transaction_id()
        && transaction
            .source_business_key()
            .and_then(|value| value.strip_prefix(WORKFLOW_TERMINATION_BUSINESS_KEY_PREFIX))
            .is_some_and(|suffix| !suffix.is_empty() && suffix.ends_with("/v1"))
        && transaction
            .termination_batch_identity_hash()
            .is_some_and(is_lower_hex_64)
        && transaction.settlement_cashflow_version() == Some(TERMINATION_CASHFLOW_VERSION)
}

fn is_abi6_legacy_termination_transaction(transaction: &LedgerTransaction) -> bool {
    transaction.kind() == LedgerTransactionKind::TerminationSettlement
        && transaction
            .source_event_id()
            .and_then(|value| value.strip_prefix(ABI6_LEGACY_TERMINATION_EVENT_PREFIX))
            .is_some_and(is_lower_hex_64)
}

fn validate_margin_capacity(
    values: &[Box<RawValue>],
    generation_id: GenerationId,
    account_ids: &BTreeSet<String>,
) -> Result<MarginCapacityBookV1, String> {
    let mut snapshots = Vec::with_capacity(values.len());
    let mut previous_account: Option<String> = None;
    for value in values {
        let decoded = decode_margin_capacity_snapshot(value.get())
            .map_err(|error| format!("旧保证金容量快照解码失败：{error}"))?;
        let snapshot = decoded.snapshot().clone();
        if previous_account
            .as_deref()
            .is_some_and(|previous| previous >= snapshot.account_id())
        {
            return Err("旧 margin_capacity 未按 account_id 严格递增。".to_owned());
        }
        previous_account = Some(snapshot.account_id().to_owned());
        if !account_ids.contains(snapshot.account_id()) {
            return Err("旧保证金容量账户不在 live snapshot 账户表。".to_owned());
        }
        snapshots.push(snapshot);
    }
    let policy = StockRiskPolicyV1::current_retail_default()
        .map_err(|error| format!("保证金风险策略无效：{error}"))?;
    let book = MarginCapacityBookV1::from_snapshots(generation_id, policy, snapshots)
        .map_err(|error| format!("旧保证金容量 owner 恢复失败：{error}"))?;
    if book.generation_id() != generation_id {
        return Err("旧保证金容量 generation 与 live snapshot 不一致。".to_owned());
    }
    Ok(book)
}

fn validate_stock_borrow_pools(
    values: &[Box<RawValue>],
    account_ids: &BTreeSet<String>,
    quotes: &BTreeMap<String, ValidatedQuote>,
) -> Result<(BTreeMap<String, StockBorrowPoolSnapshotV1>, bool), String> {
    let policy = StockBorrowPoolPolicyV1::current_default()
        .map_err(|error| format!("借券池策略无效：{error}"))?;
    let legacy_wrong_default =
        RateBps::from_minor_units(50).map_err(|error| format!("旧借券费率哨兵无效：{error}"))?;
    let mut pools = BTreeMap::new();
    let mut instruments = BTreeSet::new();
    let mut previous_pool_id: Option<String> = None;
    let mut legacy_fee_migrated = false;
    for value in values {
        let snapshot = StockBorrowPoolSnapshotV1::decode(value.get())
            .map_err(|error| format!("旧借券池快照解码失败：{error}"))?;
        if snapshot.canonical_json() != value.get() {
            return Err("旧借券池快照不是精确规范 JSON。".to_owned());
        }
        let pool = snapshot.pool();
        if previous_pool_id
            .as_deref()
            .is_some_and(|previous| previous >= pool.pool_id())
        {
            return Err("旧 stock_borrow_pools 未按 pool_id 严格递增。".to_owned());
        }
        previous_pool_id = Some(pool.pool_id().to_owned());
        if !instruments.insert(pool.instrument_id().to_owned())
            || !quotes.contains_key(pool.instrument_id())
        {
            return Err("旧借券池标的重复或不在 live snapshot 报价中。".to_owned());
        }
        if pool.daily_fee_rate() == legacy_wrong_default
            && legacy_wrong_default != policy.daily_fee_rate()
        {
            legacy_fee_migrated = true;
        } else if pool.daily_fee_rate() != policy.daily_fee_rate() {
            return Err("旧借券池日费率与历史策略不一致。".to_owned());
        }
        for contract in pool.contracts() {
            if contract.lender_pool_id() != pool.pool_id()
                || contract.instrument_id() != pool.instrument_id()
                || !account_ids.contains(contract.account_id())
            {
                return Err("旧借券合同不在所属借券池或账户表内。".to_owned());
            }
        }
        if pools.insert(pool.pool_id().to_owned(), snapshot).is_some() {
            return Err("旧借券池身份重复。".to_owned());
        }
    }
    Ok((pools, legacy_fee_migrated))
}

fn validate_short_position_books(
    values: &[Box<RawValue>],
    account_ids: &BTreeSet<String>,
    stock_borrow_pools: &BTreeMap<String, StockBorrowPoolSnapshotV1>,
    quotes: &BTreeMap<String, ValidatedQuote>,
) -> Result<BTreeMap<String, ShortPositionBookV1>, String> {
    let mut books = BTreeMap::new();
    let mut previous_account: Option<String> = None;
    let mut global_lot_ids = BTreeSet::new();
    for value in values {
        let book = decode_short_position_book_snapshot(value.get())
            .map_err(|error| format!("旧空头持仓簿解码失败：{error}"))?;
        if previous_account
            .as_deref()
            .is_some_and(|previous| previous >= book.account_id())
        {
            return Err("旧 short_position_books 未按 account_id 严格递增。".to_owned());
        }
        previous_account = Some(book.account_id().to_owned());
        if !account_ids.contains(book.account_id()) {
            return Err("旧空头持仓簿账户不在 live snapshot 账户表。".to_owned());
        }
        let encoded = encode_short_position_book_snapshot(&book)
            .map_err(|error| format!("旧空头持仓簿重编码失败：{error}"))?;
        if encoded != value.get() {
            return Err("旧空头持仓簿不是精确规范 JSON。".to_owned());
        }
        for lot in book.lots().values() {
            if !global_lot_ids.insert(lot.lot_id().to_owned())
                || lot.account_id() != book.account_id()
                || !quotes.contains_key(lot.instrument_id())
            {
                return Err(format!(
                    "旧空头批次 {} 不属于其账户或已提交报价。",
                    lot.lot_id()
                ));
            }
            let contract = stock_borrow_pools
                .values()
                .flat_map(|snapshot| snapshot.pool().contracts())
                .find(|contract| contract.borrow_id() == lot.borrow_id());
            if !contract.is_some_and(|contract| {
                contract.account_id() == book.account_id()
                    && contract.instrument_id() == lot.instrument_id()
                    && matches!(
                        contract.status(),
                        StockBorrowContractStatusV1::Active
                            | StockBorrowContractStatusV1::Recalled
                            | StockBorrowContractStatusV1::BuyInRequired
                    )
                    && contract.remaining_quantity() == lot.quantity()
            }) {
                return Err(format!(
                    "旧空头批次 {} 未闭合到活动借券合同。",
                    lot.lot_id()
                ));
            }
        }
        if books.insert(book.account_id().to_owned(), book).is_some() {
            return Err("旧空头持仓簿账户重复。".to_owned());
        }
    }
    Ok(books)
}

fn validate_risk_confirmation_states(
    values: &[Box<RawValue>],
    account_ids: &BTreeSet<String>,
    tick: u64,
) -> Result<BTreeMap<String, LiquidationConfirmationStateV1>, String> {
    let risk_policy = StockRiskPolicyV1::current_retail_default()
        .map_err(|error| format!("风险确认策略无效：{error}"))?;
    let mut states = BTreeMap::new();
    let mut previous_account: Option<String> = None;
    for value in values {
        let state = decode_liquidation_confirmation_state(value.get())
            .map_err(|error| format!("旧强平确认状态解码失败：{error}"))?;
        if previous_account
            .as_deref()
            .is_some_and(|previous| previous >= state.account_id())
        {
            return Err("旧 risk_confirmation_states 未按 account_id 严格递增。".to_owned());
        }
        previous_account = Some(state.account_id().to_owned());
        if !account_ids.contains(state.account_id())
            || state.risk_policy_id() != risk_policy.policy_id()
            || state.last_evidence().is_some_and(|evidence| {
                evidence.as_of_tick() < 0
                    || u64::try_from(evidence.as_of_tick()).unwrap_or(u64::MAX) > tick
            })
        {
            return Err("旧强平确认状态不在账户表或使用错误风险策略。".to_owned());
        }
        let encoded = encode_liquidation_confirmation_state(&state)
            .map_err(|error| format!("旧强平确认状态重编码失败：{error}"))?;
        if encoded != value.get() {
            return Err("旧强平确认状态不是精确规范 JSON。".to_owned());
        }
        if states
            .insert(state.account_id().to_owned(), state)
            .is_some()
        {
            return Err("旧强平确认状态账户重复。".to_owned());
        }
    }
    Ok(states)
}

fn validate_circuit_breaker_states(
    values: &[Box<RawValue>],
    quotes: &BTreeMap<String, ValidatedQuote>,
    day_id: u64,
    tick: u64,
) -> Result<BTreeMap<String, CircuitBreakerStateV1>, String> {
    let policy = CircuitBreakerPolicyV1::current_default()
        .map_err(|error| format!("旧熔断策略无效：{error}"))?;
    let current_tick = i64::try_from(tick)
        .map_err(|_| "旧 live snapshot tick 超过有符号 64 位整数范围。".to_owned())?;
    let mut states = BTreeMap::new();
    let mut previous_instrument: Option<String> = None;
    for value in values {
        let state = decode_circuit_breaker_state(value.get())
            .map_err(|error| format!("旧熔断状态解码失败：{error}"))?;
        if previous_instrument
            .as_deref()
            .is_some_and(|previous| previous >= state.instrument_id())
        {
            return Err("旧 circuit_breaker_states 未按 instrument_id 严格递增。".to_owned());
        }
        previous_instrument = Some(state.instrument_id().to_owned());
        if !quotes.contains_key(state.instrument_id())
            || state.policy() != policy
            || state.last_tick().is_some_and(|value| value > current_tick)
            || state.last_day().is_some_and(|value| value > day_id)
        {
            return Err("旧熔断状态超出 live snapshot 报价、策略或时钟范围。".to_owned());
        }
        let encoded = encode_circuit_breaker_state(&state)
            .map_err(|error| format!("旧熔断状态重编码失败：{error}"))?;
        if encoded != value.get() {
            return Err("旧熔断状态不是精确规范 JSON。".to_owned());
        }
        if states
            .insert(state.instrument_id().to_owned(), state)
            .is_some()
        {
            return Err("旧熔断状态标的重复。".to_owned());
        }
    }
    if !states.is_empty()
        && (states.len() != quotes.len()
            || !quotes
                .keys()
                .all(|instrument_id| states.contains_key(instrument_id)))
    {
        return Err("旧熔断状态未完整覆盖 live snapshot 报价集合。".to_owned());
    }
    Ok(states)
}

fn validate_liquidation_plans(
    values: &[Box<RawValue>],
    generation_id: GenerationId,
    tick: u64,
    account_ids: &BTreeSet<String>,
    quotes: &BTreeMap<String, ValidatedQuote>,
) -> Result<BTreeMap<String, LiquidationPlanV1>, String> {
    let risk_policy = StockRiskPolicyV1::current_retail_default()
        .map_err(|error| format!("强平计划风险策略无效：{error}"))?;
    let current_tick = i64::try_from(tick)
        .map_err(|_| "旧 live snapshot tick 超过有符号 64 位整数范围。".to_owned())?;
    let mut plans = BTreeMap::new();
    let mut previous_account: Option<String> = None;
    for value in values {
        let snapshot = decode_liquidation_plan_snapshot(value.get())
            .map_err(|error| format!("旧强平计划解码失败：{error}"))?;
        let plan = snapshot.plan().clone();
        if previous_account
            .as_deref()
            .is_some_and(|previous| previous >= plan.account_id())
        {
            return Err("旧 liquidation_plans 未按 account_id 严格递增。".to_owned());
        }
        previous_account = Some(plan.account_id().to_owned());
        let validated = LiquidationPlanSnapshotV1::new(plan.clone())
            .map_err(|error| format!("旧强平计划快照无效：{error}"))?;
        if validated.canonical_json() != value.get()
            || validated.state_hash() != snapshot.state_hash()
        {
            return Err("旧强平计划快照不是精确规范 JSON。".to_owned());
        }
        if !account_ids.contains(plan.account_id())
            || plan.risk_policy_id() != risk_policy.policy_id()
            || plan.last_risk_evidence().state_generation() != generation_id
            || plan.last_risk_evidence().as_of_tick() > current_tick
        {
            return Err("旧强平计划超出账户、风险策略、代或时钟范围。".to_owned());
        }
        if let Some(batch) = plan.pending_batch() {
            if !quotes.contains_key(batch.instrument_id()) {
                return Err("旧强平计划待执行批次引用未知标的。".to_owned());
            }
        }
        if plans.insert(plan.account_id().to_owned(), plan).is_some() {
            return Err("旧强平计划账户重复。".to_owned());
        }
    }
    Ok(plans)
}

fn validate_commodity_state(
    root: &LegacyLiveSnapshotDto,
    account_ids: &BTreeSet<String>,
) -> Result<
    (
        CommodityContractPolicyV1,
        CommodityMarginPolicyV1,
        CommodityContractBookV1,
        bool,
    ),
    String,
> {
    let version = root.canonical_encoding_version;
    let contract_policy = root.commodity_contract_policy.as_ref();
    let margin_policy = root.commodity_margin_policy.as_ref();
    let book = root.commodity_contract_book.as_deref();
    let book_hash = root.commodity_contract_book_state_hash.as_deref();
    if !matches!(version, 10 | 11) {
        if contract_policy.is_some()
            || margin_policy.is_some()
            || book.is_some()
            || book_hash.is_some()
        {
            return Err("旧版本 live snapshot 不得包含商品状态字段。".to_owned());
        }
        return Ok((
            CommodityContractPolicyV1::current_default()
                .map_err(|error| format!("默认商品合约策略无效：{error}"))?,
            CommodityMarginPolicyV1::current_default()
                .map_err(|error| format!("默认商品保证金策略无效：{error}"))?,
            CommodityContractBookV1::empty()
                .map_err(|error| format!("空商品合约簿无效：{error}"))?,
            false,
        ));
    }
    if version == 11
        && contract_policy.is_none()
        && margin_policy.is_none()
        && book.is_none()
        && book_hash.is_none()
    {
        return Ok((
            CommodityContractPolicyV1::current_default()
                .map_err(|error| format!("默认商品合约策略无效：{error}"))?,
            CommodityMarginPolicyV1::current_default()
                .map_err(|error| format!("默认商品保证金策略无效：{error}"))?,
            CommodityContractBookV1::empty()
                .map_err(|error| format!("空商品合约簿无效：{error}"))?,
            false,
        ));
    }
    let contract_policy =
        contract_policy.ok_or_else(|| "旧 v10/v11 live snapshot 缺少商品合约策略。".to_owned())?;
    let margin_policy =
        margin_policy.ok_or_else(|| "旧 v10/v11 live snapshot 缺少商品保证金策略。".to_owned())?;
    let raw_book = book.ok_or_else(|| "旧 v10/v11 live snapshot 缺少商品合约簿。".to_owned())?;
    let book_hash =
        book_hash.ok_or_else(|| "旧 v10/v11 live snapshot 缺少商品合约簿哈希。".to_owned())?;
    let contract_policy = validate_commodity_contract_policy(contract_policy)?;
    let margin_policy = validate_commodity_margin_policy(margin_policy)?;
    let book = decode_commodity_contract_book(raw_book.get())
        .map_err(|error| format!("旧商品合约簿解码失败：{error}"))?
        .into_book();
    if book.state_hash() != book_hash {
        return Err("旧商品合约簿 state_hash 不可重算。".to_owned());
    }
    let encoded =
        encode_commodity_contract_book(&CommodityContractBookSnapshotV1::new(book.clone()))
            .map_err(|error| format!("旧商品合约簿重编码失败：{error}"))?;
    if encoded != raw_book.get() {
        return Err("旧商品合约簿不是精确规范 JSON。".to_owned());
    }
    if contract_policy.margin_policy_id() != margin_policy.policy_id() {
        return Err("旧商品合约策略与保证金策略身份不一致。".to_owned());
    }
    if book.current_game_day() > root.day_id {
        return Err("旧商品合约簿游戏日晚于 live snapshot。".to_owned());
    }
    for position in book.positions().values() {
        if !account_ids.contains(position.account_id())
            || position.margin_policy_id() != margin_policy.policy_id()
            || position.margin_policy_hash() != margin_policy.policy_hash()
            || position.contract().margin_policy_id() != margin_policy.policy_id()
        {
            return Err("旧商品持仓超出账户表或保证金策略。".to_owned());
        }
    }
    for intent in book.intents().values() {
        if !account_ids.contains(intent.account_id())
            || intent.margin_policy_id() != margin_policy.policy_id()
            || intent.margin_policy_hash() != margin_policy.policy_hash()
        {
            return Err("旧商品现金流意图超出账户表或保证金策略。".to_owned());
        }
    }
    for expiry in book.expiries().values() {
        if !account_ids.contains(expiry.account_id()) {
            return Err("旧商品到期记录超出账户表。".to_owned());
        }
    }
    Ok((contract_policy, margin_policy, book, true))
}

fn validate_commodity_contract_policy(
    value: &LegacyCommodityContractPolicyDto,
) -> Result<CommodityContractPolicyV1, String> {
    let policy = CommodityContractPolicyV1::new(
        value.policy_id.clone(),
        value.cycle_game_days,
        value.settlement_window_game_days,
        Quantity::from_units(value.multiplier_units)
            .map_err(|error| format!("旧商品合约乘数无效：{error}"))?,
        value.margin_policy_id.clone(),
    )
    .map_err(|error| format!("旧商品合约策略无效：{error}"))?;
    let hash = commodity_contract_policy_hash(&policy)?;
    if hash != value.policy_hash {
        return Err("旧商品合约策略哈希不可重算。".to_owned());
    }
    Ok(policy)
}

fn validate_commodity_margin_policy(
    value: &LegacyCommodityMarginPolicyDto,
) -> Result<CommodityMarginPolicyV1, String> {
    let policy = CommodityMarginPolicyV1::new(
        value.policy_id.clone(),
        RatePpm::from_ppm(value.initial_margin_ppm)
            .map_err(|error| format!("旧商品初始保证金无效：{error}"))?,
        RatePpm::from_ppm(value.maintenance_margin_ppm)
            .map_err(|error| format!("旧商品维持保证金无效：{error}"))?,
    )
    .map_err(|error| format!("旧商品保证金策略无效：{error}"))?;
    if policy.policy_hash() != value.policy_hash {
        return Err("旧商品保证金策略哈希不可重算。".to_owned());
    }
    Ok(policy)
}

fn validate_official_close_history(
    root: &LegacyLiveSnapshotDto,
    local_tick: u64,
    quotes: &BTreeMap<String, ValidatedQuote>,
) -> Result<OfficialCloseHistoryV1, String> {
    let history = match (
        root.canonical_encoding_version,
        root.official_close_history.as_deref(),
    ) {
        (11, Some(value)) => OfficialCloseHistoryV1::decode_canonical(value.get())
            .map_err(|error| format!("旧官方收盘历史解码失败：{error}"))?,
        (11, None) => {
            return Err("旧 v11 live snapshot 缺少官方收盘历史。".to_owned());
        }
        (_, Some(_)) => {
            return Err("旧 v1-v10 live snapshot 不得包含官方收盘历史。".to_owned());
        }
        (_, None) => OfficialCloseHistoryV1::empty()
            .map_err(|error| format!("空官方收盘历史无效：{error}"))?,
    };
    history
        .validate()
        .map_err(|error| format!("旧官方收盘历史无效：{error}"))?;
    history
        .validate_against_runtime(root.day_id, local_tick, root.ticks_per_day)
        .map_err(|error| format!("旧官方收盘历史晚于运行时：{error}"))?;
    if !history
        .instrument_ids()
        .iter()
        .all(|instrument_id| quotes.contains_key(instrument_id))
    {
        return Err("旧官方收盘历史引用未知标的。".to_owned());
    }
    if root.canonical_encoding_version == 11 {
        let raw = root
            .official_close_history
            .as_deref()
            .ok_or_else(|| "旧 v11 live snapshot 缺少官方收盘历史。".to_owned())?;
        let encoded = history
            .encode_canonical()
            .map_err(|error| format!("旧官方收盘历史重编码失败：{error}"))?;
        if encoded != raw.get() {
            return Err("旧官方收盘历史不是精确规范 JSON。".to_owned());
        }
    }
    Ok(history)
}

fn compute_legacy_state_hash(state: &ValidatedLegacyLive) -> Result<String, String> {
    let policy = &state.reservation_policy;
    let mut writer = CanonicalWriter::new(LIVE_SNAPSHOT_HASH_DOMAIN)
        .map_err(|error| format!("旧 live 状态哈希域无效：{error}"))?;
    writer
        .unsigned_int("schemaVersion", state.schema_version)
        .map_err(canonical_hash_error)?;
    writer
        .unsigned_int("canonicalEncodingVersion", state.canonical_encoding_version)
        .map_err(canonical_hash_error)?;
    writer
        .text("generationId")
        .and_then(|()| writer.text(&state.generation_id.to_string()))
        .map_err(canonical_hash_error)?;
    signed_u64(&mut writer, "dayId", state.day_id)?;
    signed_u64(&mut writer, "tick", state.tick)?;
    writer
        .unsigned_int("ticksPerDay", state.ticks_per_day)
        .map_err(canonical_hash_error)?;
    signed_u64(&mut writer, "maxActiveOrders", state.max_active_orders)?;
    writer
        .text("reservationPolicyId")
        .and_then(|()| writer.text(policy.policy_id()))
        .map_err(canonical_hash_error)?;
    writer
        .signed_long("priceBufferBps", policy.price_buffer_bps().minor_units())
        .map_err(canonical_hash_error)?;
    writer
        .signed_long("impactBufferBps", policy.impact_buffer_bps().minor_units())
        .map_err(canonical_hash_error)?;
    writer
        .signed_long("feeRateBps", policy.fee_rate_bps().minor_units())
        .map_err(canonical_hash_error)?;
    writer
        .signed_long("minimumFee", policy.minimum_fee().minor_units())
        .map_err(canonical_hash_error)?;
    writer
        .hash_reference("reservationPolicyHash", policy.policy_hash())
        .map_err(canonical_hash_error)?;
    signed_count(&mut writer, "quoteCount", state.quotes.len())?;
    for (instrument_id, quote) in &state.quotes {
        writer
            .text(instrument_id)
            .and_then(|()| writer.hash_reference("quoteSnapshotHash", &quote.snapshot_hash))
            .map_err(canonical_hash_error)?;
    }
    signed_count(&mut writer, "accountCount", state.account_ids.len())?;
    for account_id in &state.account_ids {
        writer.text(account_id).map_err(canonical_hash_error)?;
    }
    writer
        .hash_reference("ledgerStateHash", &state.ledger_state_hash)
        .map_err(canonical_hash_error)?;
    writer
        .hash_reference("positionStateHash", &state.positions_state_hash)
        .map_err(canonical_hash_error)?;
    writer
        .hash_reference("orderStateHash", &state.orders_state_hash)
        .map_err(canonical_hash_error)?;
    signed_count(&mut writer, "tickConsumedCount", state.tick_consumed.len())?;
    for (instrument_id, consumed) in &state.tick_consumed {
        writer.text(instrument_id).map_err(canonical_hash_error)?;
        signed_u64(&mut writer, "consumedUnits", *consumed)?;
    }
    signed_count(&mut writer, "dayConsumedCount", state.day_consumed.len())?;
    for (instrument_id, consumed) in &state.day_consumed {
        writer.text(instrument_id).map_err(canonical_hash_error)?;
        signed_u64(&mut writer, "consumedUnits", *consumed)?;
    }
    signed_count(&mut writer, "tickReceiptCount", state.tick_receipts.len())?;
    for receipt in state.tick_receipts.values() {
        writer
            .text(&receipt.request_id)
            .map_err(canonical_hash_error)?;
        signed_u64(&mut writer, "fromDayId", receipt.from_day_id)?;
        signed_u64(&mut writer, "fromTick", receipt.from_tick)?;
        signed_u64(&mut writer, "toDayId", receipt.to_day_id)?;
        signed_u64(&mut writer, "toTick", receipt.to_tick)?;
        let fill_ids = receipt
            .fill_ids
            .iter()
            .map(String::as_str)
            .collect::<Vec<_>>();
        writer
            .text_list("fillIds", &fill_ids)
            .map_err(canonical_hash_error)?;
        let expired = receipt
            .expired_order_ids
            .iter()
            .map(String::as_str)
            .collect::<Vec<_>>();
        writer
            .text_list("expiredOrderIds", &expired)
            .map_err(canonical_hash_error)?;
    }
    if !state.margin_capacity.journals().is_empty() {
        writer
            .text("marginPolicyId")
            .and_then(|()| writer.text(state.margin_capacity.policy().policy_id()))
            .map_err(canonical_hash_error)?;
        writer
            .hash_reference(
                "marginPolicyHash",
                state.margin_capacity.policy().policy_hash(),
            )
            .map_err(canonical_hash_error)?;
        signed_count(
            &mut writer,
            "marginAccountCount",
            state.margin_capacity.journals().len(),
        )?;
        for (account_id, journal) in state.margin_capacity.journals() {
            writer.text(account_id).map_err(canonical_hash_error)?;
            writer
                .hash_reference("marginAccountStateHash", journal.state_hash())
                .map_err(canonical_hash_error)?;
        }
    }
    if !state.stock_borrow_pools.is_empty() {
        signed_count(
            &mut writer,
            "stockBorrowPoolCount",
            state.stock_borrow_pools.len(),
        )?;
        for (pool_id, snapshot) in &state.stock_borrow_pools {
            writer.text(pool_id).map_err(canonical_hash_error)?;
            writer
                .hash_reference("stockBorrowPoolStateHash", snapshot.state_hash())
                .map_err(canonical_hash_error)?;
        }
    }
    if !state.short_position_books.is_empty() {
        signed_count(
            &mut writer,
            "shortPositionBookCount",
            state.short_position_books.len(),
        )?;
        for (account_id, book) in &state.short_position_books {
            writer.text(account_id).map_err(canonical_hash_error)?;
            let encoded = encode_short_position_book_snapshot(book)
                .map_err(|error| format!("旧空头持仓簿重编码失败：{error}"))?;
            writer.text(&encoded).map_err(canonical_hash_error)?;
        }
    }
    if !state.risk_confirmation_states.is_empty() {
        signed_count(
            &mut writer,
            "riskConfirmationStateCount",
            state.risk_confirmation_states.len(),
        )?;
        for (account_id, confirmation) in &state.risk_confirmation_states {
            writer.text(account_id).map_err(canonical_hash_error)?;
            let encoded = encode_liquidation_confirmation_state(confirmation)
                .map_err(|error| format!("旧强平确认状态重编码失败：{error}"))?;
            writer.text(&encoded).map_err(canonical_hash_error)?;
        }
    }
    if !state.circuit_breaker_states.is_empty() {
        signed_count(
            &mut writer,
            "circuitBreakerStateCount",
            state.circuit_breaker_states.len(),
        )?;
        for (instrument_id, breaker) in &state.circuit_breaker_states {
            writer.text(instrument_id).map_err(canonical_hash_error)?;
            let encoded = encode_circuit_breaker_state(breaker)
                .map_err(|error| format!("旧熔断状态重编码失败：{error}"))?;
            writer.text(&encoded).map_err(canonical_hash_error)?;
        }
    }
    if !state.liquidation_plans.is_empty() {
        signed_count(
            &mut writer,
            "liquidationPlanCount",
            state.liquidation_plans.len(),
        )?;
        for (account_id, plan) in &state.liquidation_plans {
            writer.text(account_id).map_err(canonical_hash_error)?;
            let snapshot = LiquidationPlanSnapshotV1::new(plan.clone())
                .map_err(|error| format!("旧强平计划快照重算失败：{error}"))?;
            writer
                .hash_reference("liquidationPlanStateHash", snapshot.state_hash())
                .map_err(canonical_hash_error)?;
        }
    }
    if !state.termination_receipts.is_empty() {
        signed_count(
            &mut writer,
            "terminationReceiptCount",
            state.termination_receipts.len(),
        )?;
        for receipt in &state.termination_receipts {
            writer
                .text(&receipt.idempotency_key)
                .map_err(canonical_hash_error)?;
            writer
                .hash_reference("terminationReceiptHash", &receipt.receipt_hash)
                .map_err(canonical_hash_error)?;
        }
    }
    if matches!(state.canonical_encoding_version, 10 | 11) {
        let contract = &state.commodity_contract_policy;
        let margin = &state.commodity_margin_policy;
        writer
            .text("commodityContractPolicyId")
            .and_then(|()| writer.text(contract.policy_id()))
            .map_err(canonical_hash_error)?;
        signed_u64(
            &mut writer,
            "commodityContractCycleGameDays",
            contract.cycle_game_days(),
        )?;
        signed_u64(
            &mut writer,
            "commodityContractSettlementWindowGameDays",
            contract.settlement_window_game_days(),
        )?;
        writer
            .signed_long(
                "commodityContractMultiplierUnits",
                contract.multiplier_units().units(),
            )
            .map_err(canonical_hash_error)?;
        writer
            .text("commodityContractMarginPolicyId")
            .and_then(|()| writer.text(contract.margin_policy_id()))
            .map_err(canonical_hash_error)?;
        let contract_hash = commodity_contract_policy_hash(contract)?;
        writer
            .hash_reference("commodityContractPolicyHash", &contract_hash)
            .map_err(canonical_hash_error)?;
        writer
            .text("commodityMarginPolicyId")
            .and_then(|()| writer.text(margin.policy_id()))
            .map_err(canonical_hash_error)?;
        writer
            .signed_long(
                "commodityInitialMarginPpm",
                margin.initial_margin_ppm().ppm(),
            )
            .map_err(canonical_hash_error)?;
        writer
            .signed_long(
                "commodityMaintenanceMarginPpm",
                margin.maintenance_margin_ppm().ppm(),
            )
            .map_err(canonical_hash_error)?;
        writer
            .hash_reference("commodityMarginPolicyHash", margin.policy_hash())
            .map_err(canonical_hash_error)?;
        writer
            .hash_reference(
                "commodityContractBookStateHash",
                state.commodity_contract_book.state_hash(),
            )
            .map_err(canonical_hash_error)?;
    }
    if state.canonical_encoding_version == 11 {
        writer
            .hash_reference(
                "officialCloseHistoryStateHash",
                state.official_close_history.state_hash(),
            )
            .map_err(canonical_hash_error)?;
    }
    Ok(writer.finish_hex())
}

fn commodity_contract_policy_hash(policy: &CommodityContractPolicyV1) -> Result<String, String> {
    let mut writer = CanonicalWriter::new(COMMODITY_CONTRACT_POLICY_HASH_DOMAIN)
        .map_err(|error| format!("商品合约策略哈希域无效：{error}"))?;
    writer
        .text("policyId")
        .and_then(|()| writer.text(policy.policy_id()))
        .map_err(canonical_hash_error)?;
    signed_u64(&mut writer, "cycleGameDays", policy.cycle_game_days())?;
    signed_u64(
        &mut writer,
        "settlementWindowGameDays",
        policy.settlement_window_game_days(),
    )?;
    writer
        .signed_long("multiplierUnits", policy.multiplier_units().units())
        .map_err(canonical_hash_error)?;
    writer
        .text("marginPolicyId")
        .and_then(|()| writer.text(policy.margin_policy_id()))
        .map_err(canonical_hash_error)?;
    Ok(writer.finish_hex())
}

fn signed_count(writer: &mut CanonicalWriter, tag: &str, value: usize) -> Result<(), String> {
    let value = i64::try_from(value)
        .map_err(|_| format!("旧 live 状态哈希字段 {tag} 超过 signed-long。"))?;
    writer.signed_long(tag, value).map_err(canonical_hash_error)
}

fn signed_u64(writer: &mut CanonicalWriter, tag: &str, value: u64) -> Result<(), String> {
    let value = i64::try_from(value)
        .map_err(|_| format!("旧 live 状态哈希字段 {tag} 超过 signed-long。"))?;
    writer.signed_long(tag, value).map_err(canonical_hash_error)
}

fn canonical_hash_error(error: sxb_canonical::CanonicalError) -> String {
    format!("旧 live 状态哈希输入无效：{error}")
}

fn validate_identifier(value: &str, label: &str, maximum: usize) -> Result<(), String> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(format!(
            "旧 live snapshot {label} 必须为不超过 {maximum} 字节的可见 ASCII 标识符。"
        ));
    }
    Ok(())
}

fn violates_strict_order(values: &[String]) -> bool {
    values.windows(2).any(|pair| pair[0] >= pair[1])
}

fn is_lower_hex_64(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn first_text_difference(left: &str, right: &str) -> String {
    let left_bytes = left.as_bytes();
    let right_bytes = right.as_bytes();
    let limit = left_bytes.len().min(right_bytes.len());
    let mut offset = 0usize;
    while offset < limit && left_bytes[offset] == right_bytes[offset] {
        offset = offset.saturating_add(1);
    }
    let start = offset.saturating_sub(40);
    let left_end = offset.saturating_add(80).min(left_bytes.len());
    let right_end = offset.saturating_add(80).min(right_bytes.len());
    format!(
        "offset {offset}; source={}; canonical={}",
        String::from_utf8_lossy(&left_bytes[start..left_end]),
        String::from_utf8_lossy(&right_bytes[start..right_end])
    )
}

struct ValidatedLegacyLive {
    schema_version: u32,
    canonical_encoding_version: u32,
    generation_id: GenerationId,
    day_id: u64,
    tick: u64,
    ticks_per_day: u32,
    max_active_orders: u64,
    reservation_policy: OrderReservationPolicyV1,
    quotes: BTreeMap<String, ValidatedQuote>,
    account_ids: BTreeSet<String>,
    ledger_state_hash: String,
    positions_state_hash: String,
    orders_state_hash: String,
    tick_consumed: BTreeMap<String, u64>,
    day_consumed: BTreeMap<String, u64>,
    tick_receipts: BTreeMap<String, ValidatedTickReceipt>,
    termination_receipts: Vec<ValidatedTerminationReceipt>,
    margin_capacity: MarginCapacityBookV1,
    stock_borrow_pools: BTreeMap<String, StockBorrowPoolSnapshotV1>,
    short_position_books: BTreeMap<String, ShortPositionBookV1>,
    risk_confirmation_states: BTreeMap<String, LiquidationConfirmationStateV1>,
    circuit_breaker_states: BTreeMap<String, CircuitBreakerStateV1>,
    liquidation_plans: BTreeMap<String, LiquidationPlanV1>,
    commodity_contract_policy: CommodityContractPolicyV1,
    commodity_margin_policy: CommodityMarginPolicyV1,
    commodity_contract_book: CommodityContractBookV1,
    official_close_history: OfficialCloseHistoryV1,
    legacy_quote_normalized: bool,
    legacy_fee_migrated: bool,
}

struct ValidatedQuote {
    snapshot_hash: String,
    tick_budget_units: u64,
    daily_player_budget_units: u64,
}

struct ValidatedTickReceipt {
    request_id: String,
    from_day_id: u64,
    from_tick: u64,
    to_day_id: u64,
    to_tick: u64,
    fill_ids: Vec<String>,
    expired_order_ids: Vec<String>,
}

struct ValidatedTerminationReceipt {
    idempotency_key: String,
    transaction_id: String,
    receipt_hash: String,
    explicit_audit: bool,
    transaction: LedgerTransaction,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct LegacyLiveSnapshotDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    generation_id: String,
    day_id: u64,
    tick: u64,
    ticks_per_day: u32,
    max_active_orders: u64,
    reservation_policy: LegacyPolicyDto,
    quotes: Vec<LegacyQuoteDto>,
    account_ids: Vec<String>,
    ledger: Box<RawValue>,
    positions: Box<RawValue>,
    orders: Box<RawValue>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    margin_capacity: Vec<Box<RawValue>>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    stock_borrow_pools: Vec<Box<RawValue>>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    short_position_books: Vec<Box<RawValue>>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    risk_confirmation_states: Vec<Box<RawValue>>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    circuit_breaker_states: Vec<Box<RawValue>>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    liquidation_plans: Vec<Box<RawValue>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    commodity_contract_policy: Option<LegacyCommodityContractPolicyDto>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    commodity_margin_policy: Option<LegacyCommodityMarginPolicyDto>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    commodity_contract_book: Option<Box<RawValue>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    commodity_contract_book_state_hash: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    official_close_history: Option<Box<RawValue>>,
    tick_consumed: Vec<LegacyConsumptionDto>,
    day_consumed: Vec<LegacyConsumptionDto>,
    tick_receipts: Vec<LegacyReceiptDto>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    termination_receipts: Vec<LegacyTerminationReceiptDto>,
    state_hash: String,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct LegacyCommodityContractPolicyDto {
    policy_id: String,
    cycle_game_days: u64,
    settlement_window_game_days: u64,
    multiplier_units: i64,
    margin_policy_id: String,
    policy_hash: String,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct LegacyCommodityMarginPolicyDto {
    policy_id: String,
    initial_margin_ppm: i64,
    maintenance_margin_ppm: i64,
    policy_hash: String,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct LegacyPolicyDto {
    policy_id: String,
    price_buffer_bps: i64,
    impact_buffer_bps: i64,
    fee_rate_bps: i64,
    minimum_fee: i64,
    policy_hash: String,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct LegacyQuoteDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    tick: u64,
    day_id: u64,
    generation_id: String,
    clean_mark: i64,
    bid: i64,
    ask: i64,
    spread_bps: i64,
    effective_spread_bps: i64,
    lot_size_units: i64,
    base_volume_at_open: i64,
    tick_budget: i64,
    daily_player_budget: i64,
    daily_player_consumed: i64,
    permanent_impact: i64,
    temporary_impact_cap_bps: i64,
    permanent_impact_cap_bps: i64,
    inventory_pressure_bps: i64,
    inventory_pressure_cap_bps: i64,
    impact_state_version: u64,
    impact_state_hash: String,
    liquidity_policy_version: u64,
    liquidity_policy_hash: String,
    market_base_snapshot_hash: String,
    participant_open_input_id: String,
    participant_open_input_hash: String,
    participant_liquidity_input_id: String,
    participant_liquidity_input_hash: String,
    state_version: u64,
    snapshot_hash: String,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LegacyLiveQuoteArrayItemDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    tick: u64,
    day_id: u64,
    generation_id: String,
    clean_mark: i64,
    bid: i64,
    ask: i64,
    spread_bps: i64,
    effective_spread_bps: i64,
    lot_size_units: i64,
    base_volume_at_open: i64,
    tick_budget: i64,
    daily_player_budget: i64,
    daily_player_consumed: i64,
    permanent_impact: i64,
    temporary_impact_cap_bps: i64,
    permanent_impact_cap_bps: i64,
    inventory_pressure_bps: i64,
    inventory_pressure_cap_bps: i64,
    impact_state_version: u64,
    impact_state_hash: String,
    liquidity_policy_version: u64,
    liquidity_policy_hash: String,
    market_base_snapshot_hash: String,
    participant_open_input_id: String,
    participant_open_input_hash: String,
    participant_liquidity_input_id: String,
    participant_liquidity_input_hash: String,
    state_version: u64,
    snapshot_hash: String,
}

impl LegacyLiveQuoteArrayItemDto {
    fn into_legacy_quote_dto(self) -> LegacyQuoteDto {
        LegacyQuoteDto {
            schema_version: self.schema_version,
            canonical_encoding_version: self.canonical_encoding_version,
            instrument_id: self.instrument_id,
            tick: self.tick,
            day_id: self.day_id,
            generation_id: self.generation_id,
            clean_mark: self.clean_mark,
            bid: self.bid,
            ask: self.ask,
            spread_bps: self.spread_bps,
            effective_spread_bps: self.effective_spread_bps,
            lot_size_units: self.lot_size_units,
            base_volume_at_open: self.base_volume_at_open,
            tick_budget: self.tick_budget,
            daily_player_budget: self.daily_player_budget,
            daily_player_consumed: self.daily_player_consumed,
            permanent_impact: self.permanent_impact,
            temporary_impact_cap_bps: self.temporary_impact_cap_bps,
            permanent_impact_cap_bps: self.permanent_impact_cap_bps,
            inventory_pressure_bps: self.inventory_pressure_bps,
            inventory_pressure_cap_bps: self.inventory_pressure_cap_bps,
            impact_state_version: self.impact_state_version,
            impact_state_hash: self.impact_state_hash,
            liquidity_policy_version: self.liquidity_policy_version,
            liquidity_policy_hash: self.liquidity_policy_hash,
            market_base_snapshot_hash: self.market_base_snapshot_hash,
            participant_open_input_id: self.participant_open_input_id,
            participant_open_input_hash: self.participant_open_input_hash,
            participant_liquidity_input_id: self.participant_liquidity_input_id,
            participant_liquidity_input_hash: self.participant_liquidity_input_hash,
            state_version: self.state_version,
            snapshot_hash: self.snapshot_hash,
        }
    }
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct LegacyConsumptionDto {
    instrument_id: String,
    consumed_units: u64,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct LegacyReceiptDto {
    request_id: String,
    from_day_id: u64,
    from_tick: u64,
    to_day_id: u64,
    to_tick: u64,
    fill_ids: Vec<String>,
    expired_order_ids: Vec<String>,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct LegacyTerminationReceiptDto {
    idempotency_key: String,
    account_id: String,
    company_id: String,
    instrument_id: String,
    plan_id: String,
    quote_id: String,
    quote_hash: String,
    expected_company_state_hash: String,
    expected_market_evidence_hash: String,
    expected_generation_id: String,
    settlement_game_day: u64,
    state_generation: u64,
    reference_price_raw: i64,
    fee_rate_ppm: i64,
    fixed_fee_minor_units: i64,
    explicit_haircut_bps: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    audit_batch_identity_hash: Option<String>,
    terms_hash: String,
    transaction_id: String,
    ledger_transaction_json: String,
    settled_quantity_units: i64,
    gross_notional_minor_units: i64,
    explicit_haircut_minor_units: i64,
    gross_cashflow_minor_units: i64,
    carrying_amount_minor_units: i64,
    termination_fee_minor_units: i64,
    net_cashflow_minor_units: i64,
    cash_increase_minor_units: i64,
    cash_decrease_minor_units: i64,
    debt_increase_minor_units: i64,
    realized_pnl_minor_units: i64,
    before_position_version: u64,
    before_position_hash: String,
    after_position_version: u64,
    after_position_hash: String,
}

#[cfg(test)]
mod tests {
    use super::*;
    use sxb_ledger::{encode_snapshot, InMemoryStagedLedger, LedgerPosting};
    use sxb_products::{encode_commodity_contract_book, CommodityContractBookSnapshotV1};
    use sxb_risk::{
        encode_liquidation_plan_snapshot, encode_margin_capacity_snapshot, LiquidationCandidateV1,
        LiquidationConfirmationPolicyV1, LiquidationPlanCauseV1, LiquidationPlanPolicyV1,
        LiquidationPlanV1, LiquidationRiskEvidenceV1, LiquidationRiskMetricsV1,
        MarginCapacityJournalV1, StockRiskCalculator, StockRiskInputV1, StockRiskMarkV1,
        StockRiskPositionV1, StockRiskResultV1,
    };

    type TestResult = Result<(), Box<dyn std::error::Error>>;

    const BASE_LIVE_SNAPSHOT: &str =
        include_str!("../../../fixtures/live-runtime/live-cash-stock-snapshot-v1.json");

    #[test]
    fn decodes_all_legacy_canonical_encoding_versions() -> TestResult {
        for version in 1..=11 {
            let mut dto = base_snapshot()?;
            let borrow_pools = dto.stock_borrow_pools.clone();
            let circuit_breakers = dto.circuit_breaker_states.clone();
            clear_optional_domains(&mut dto);
            dto.canonical_encoding_version = version;
            normalize_quotes(&mut dto)?;
            if version >= 5 {
                dto.stock_borrow_pools = borrow_pools.clone();
            }
            if version >= 8 {
                dto.circuit_breaker_states = circuit_breakers.clone();
            }
            match version {
                2 => add_termination_receipt(&mut dto, false)?,
                3 => add_termination_receipt(&mut dto, true)?,
                4 => add_margin_capacity(&mut dto)?,
                6 => add_short_position_book(&mut dto)?,
                7 => {
                    add_short_position_book(&mut dto)?;
                    add_risk_confirmation_state(&mut dto)?;
                }
                9 => add_liquidation_plan(&mut dto)?,
                10 => add_commodity_state(&mut dto)?,
                11 => add_official_close_history(&mut dto)?,
                _ => {}
            }
            let sealed = seal(&mut dto)?;
            let summary = decode_legacy_live_cash_stock_snapshot(&sealed)
                .map_err(|error| format!("version {version} failed: {error}"))?;
            assert_eq!(summary.schema_version(), 1);
            assert_eq!(summary.quote_count(), 2);
            assert_eq!(summary.generation_id().to_string(), "0000000001");
            assert!(summary.normalized_encoding_matches(), "version {version}");
        }
        Ok(())
    }

    #[test]
    fn rejects_version_domain_mismatches() -> TestResult {
        let mut missing_commodity = base_snapshot()?;
        clear_optional_domains(&mut missing_commodity);
        normalize_quotes(&mut missing_commodity)?;
        missing_commodity.canonical_encoding_version = 10;
        let missing_commodity_state = validate_legacy_live_snapshot(&missing_commodity)
            .err()
            .ok_or("v10 without commodity state must fail")?;
        assert!(missing_commodity_state.contains("商品"));

        let mut missing_official = base_snapshot()?;
        clear_optional_domains(&mut missing_official);
        normalize_quotes(&mut missing_official)?;
        missing_official.canonical_encoding_version = 11;
        let error = validate_legacy_live_snapshot(&missing_official)
            .err()
            .ok_or("v11 without official close history must fail")?;
        assert!(error.contains("官方收盘历史"));

        let mut invalid_version = base_snapshot()?;
        normalize_quotes(&mut invalid_version)?;
        invalid_version.canonical_encoding_version = 12;
        let error = validate_legacy_live_snapshot(&invalid_version)
            .err()
            .ok_or("version 12 must be rejected")?;
        assert!(error.contains("1..=11"));
        Ok(())
    }

    fn base_snapshot() -> Result<LegacyLiveSnapshotDto, Box<dyn std::error::Error>> {
        Ok(serde_json::from_str(BASE_LIVE_SNAPSHOT.trim())?)
    }

    fn clear_optional_domains(dto: &mut LegacyLiveSnapshotDto) {
        dto.margin_capacity.clear();
        dto.stock_borrow_pools.clear();
        dto.short_position_books.clear();
        dto.risk_confirmation_states.clear();
        dto.circuit_breaker_states.clear();
        dto.liquidation_plans.clear();
        dto.commodity_contract_policy = None;
        dto.commodity_margin_policy = None;
        dto.commodity_contract_book = None;
        dto.commodity_contract_book_state_hash = None;
        dto.official_close_history = None;
        dto.termination_receipts.clear();
        dto.state_hash.clear();
    }

    fn normalize_quotes(dto: &mut LegacyLiveSnapshotDto) -> TestResult {
        for quote in &mut dto.quotes {
            let normalized = build_quote(quote, 0)?;
            quote.tick = 0;
            quote.snapshot_hash = normalized.snapshot_hash().to_owned();
        }
        Ok(())
    }

    fn seal(dto: &mut LegacyLiveSnapshotDto) -> Result<String, Box<dyn std::error::Error>> {
        let state = validate_legacy_live_snapshot(dto)?;
        dto.state_hash = compute_legacy_state_hash(&state)?;
        Ok(serde_json::to_string(dto)?)
    }

    fn add_margin_capacity(dto: &mut LegacyLiveSnapshotDto) -> TestResult {
        let generation = GenerationId::parse(&dto.generation_id)?;
        let policy = StockRiskPolicyV1::current_retail_default()?;
        let journal =
            MarginCapacityJournalV1::new_for_policy("acct-alpha".to_owned(), generation, &policy)?;
        let raw = encode_margin_capacity_snapshot(&journal.snapshot())?;
        dto.margin_capacity.push(RawValue::from_string(raw)?);
        Ok(())
    }

    fn add_short_position_book(dto: &mut LegacyLiveSnapshotDto) -> TestResult {
        let book = ShortPositionBookV1::new("acct-alpha".to_owned())?;
        let raw = encode_short_position_book_snapshot(&book)?;
        dto.short_position_books.push(RawValue::from_string(raw)?);
        Ok(())
    }

    fn add_risk_confirmation_state(dto: &mut LegacyLiveSnapshotDto) -> TestResult {
        let policy = StockRiskPolicyV1::current_retail_default()?;
        let state = LiquidationConfirmationStateV1::new(
            "acct-alpha".to_owned(),
            policy.policy_id().to_owned(),
            LiquidationConfirmationPolicyV1::current_default(),
        )?;
        let raw = encode_liquidation_confirmation_state(&state)?;
        dto.risk_confirmation_states
            .push(RawValue::from_string(raw)?);
        Ok(())
    }

    fn add_commodity_state(dto: &mut LegacyLiveSnapshotDto) -> TestResult {
        let contract = CommodityContractPolicyV1::current_default()?;
        let margin = CommodityMarginPolicyV1::current_default()?;
        let book = CommodityContractBookV1::empty()?;
        let encoded_book =
            encode_commodity_contract_book(&CommodityContractBookSnapshotV1::new(book.clone()))?;
        dto.commodity_contract_policy = Some(LegacyCommodityContractPolicyDto {
            policy_id: contract.policy_id().to_owned(),
            cycle_game_days: contract.cycle_game_days(),
            settlement_window_game_days: contract.settlement_window_game_days(),
            multiplier_units: contract.multiplier_units().units(),
            margin_policy_id: contract.margin_policy_id().to_owned(),
            policy_hash: commodity_contract_policy_hash(&contract)?,
        });
        dto.commodity_margin_policy = Some(LegacyCommodityMarginPolicyDto {
            policy_id: margin.policy_id().to_owned(),
            initial_margin_ppm: margin.initial_margin_ppm().ppm(),
            maintenance_margin_ppm: margin.maintenance_margin_ppm().ppm(),
            policy_hash: margin.policy_hash().to_owned(),
        });
        dto.commodity_contract_book = Some(RawValue::from_string(encoded_book)?);
        dto.commodity_contract_book_state_hash = Some(book.state_hash().to_owned());
        Ok(())
    }

    fn add_official_close_history(dto: &mut LegacyLiveSnapshotDto) -> TestResult {
        let raw = OfficialCloseHistoryV1::empty()?.encode_canonical()?;
        dto.official_close_history = Some(RawValue::from_string(raw)?);
        Ok(())
    }

    fn add_liquidation_plan(dto: &mut LegacyLiveSnapshotDto) -> TestResult {
        let generation = GenerationId::parse(&dto.generation_id)?;
        let policy = StockRiskPolicyV1::current_retail_default()?;
        let mark = StockRiskMarkV1::available(Price::from_raw(100_000)?, 3, "a".repeat(64))?;
        let position = StockRiskPositionV1::new("equity:aaa".to_owned(), 2, mark)?;
        let input = StockRiskInputV1::new(
            "acct-alpha".to_owned(),
            policy,
            3,
            Money::from_minor_units(1_000_000),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            vec![position],
        )?;
        let risk = match StockRiskCalculator.evaluate(&input) {
            StockRiskResultV1::Available(snapshot) => *snapshot,
            StockRiskResultV1::Unavailable(reason) => {
                return Err(format!("risk fixture unavailable: {}", reason.as_str()).into());
            }
        };
        let metrics = LiquidationRiskMetricsV1::new(
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            RateBps::from_minor_units(0)?,
        )?;
        let candidate = LiquidationCandidateV1::new(
            "equity:aaa".to_owned(),
            "lot-v9".to_owned(),
            2,
            risk.initial_margin(),
            risk.maintenance_margin(),
            metrics,
            false,
            "b".repeat(64),
        )?;
        let evidence = LiquidationRiskEvidenceV1::new(3, generation, "c".repeat(64))?;
        let policy = LiquidationPlanPolicyV1::new(Quantity::from_units(10)?, 2)?;
        let plan = LiquidationPlanV1::new(
            "plan-v9".to_owned(),
            "acct-alpha".to_owned(),
            LiquidationPlanCauseV1::UserFullLiquidation,
            &risk,
            evidence,
            vec![candidate],
            policy,
        )?;
        let raw = encode_liquidation_plan_snapshot(&plan)?;
        dto.liquidation_plans.push(RawValue::from_string(raw)?);
        Ok(())
    }

    fn add_termination_receipt(dto: &mut LegacyLiveSnapshotDto, audited: bool) -> TestResult {
        let generation = GenerationId::parse(&dto.generation_id)?;
        let settlement = TerminationSettlementCommandV1::new(
            "term-idem-fixture".to_owned(),
            "acct-alpha".to_owned(),
            "company-fixture".to_owned(),
            "equity:aaa".to_owned(),
            "plan-fixture".to_owned(),
            "quote-fixture".to_owned(),
            "a".repeat(64),
            "b".repeat(64),
            "c".repeat(64),
            generation,
            2,
            3,
        )?;
        let reference_price = Price::from_raw(100_000)?;
        let fee_rate = RatePpm::from_ppm(0)?;
        let fixed_fee = Money::zero();
        let haircut = RateBps::from_minor_units(0)?;
        let command = if audited {
            LiveTerminationSettlementCommandV1::new_with_audit_batch_identity_hash(
                settlement,
                reference_price,
                fee_rate,
                fixed_fee,
                haircut,
                "d".repeat(64),
            )?
        } else {
            LiveTerminationSettlementCommandV1::new(
                settlement,
                reference_price,
                fee_rate,
                fixed_fee,
                haircut,
            )?
        };
        let terms_hash = compute_termination_terms_hash(&command)?;
        let audit_identity = command.audit_batch_identity_hash()?;
        let transaction_id = format!("term-tx-{audit_identity}");
        let postings = vec![
            LedgerPosting::new(
                AccountCode::CashFree,
                Money::from_minor_units(200_000),
                Money::zero(),
                None,
                None,
                Some(audit_identity.clone()),
                Some(TERMINATION_CASHFLOW_VERSION),
                None,
            )?,
            LedgerPosting::new(
                AccountCode::LongPosition,
                Money::zero(),
                Money::from_minor_units(180_000),
                Some("equity:aaa".to_owned()),
                Some(2),
                Some(audit_identity.clone()),
                Some(TERMINATION_CASHFLOW_VERSION),
                Some("termination-long".to_owned()),
            )?,
            LedgerPosting::new(
                AccountCode::RealizedPnl,
                Money::zero(),
                Money::from_minor_units(20_000),
                None,
                None,
                Some(audit_identity.clone()),
                Some(TERMINATION_CASHFLOW_VERSION),
                None,
            )?,
        ];
        let transaction = LedgerTransaction::new(
            transaction_id.clone(),
            "acct-alpha".to_owned(),
            "term-idem-fixture".to_owned(),
            3,
            LedgerTransactionKind::TerminationSettlement,
            LedgerStatus::Committed,
            Some(format!("{TERMINATION_RECEIPT_EVENT_PREFIX}{audit_identity}")),
            Some(format!(
                "{WORKFLOW_TERMINATION_BUSINESS_KEY_PREFIX}{audit_identity}/v{TERMINATION_CASHFLOW_VERSION}"
            )),
            Some(audit_identity),
            Some(TERMINATION_CASHFLOW_VERSION),
            postings,
        )?;
        let ledger = decode_snapshot(dto.ledger.get())?;
        let mut staged = InMemoryStagedLedger::restore_snapshot(&ledger)?;
        staged.commit_direct(transaction.clone())?;
        let next_ledger = staged.capture_snapshot()?;
        dto.ledger = RawValue::from_string(encode_snapshot(&next_ledger)?)?;
        dto.termination_receipts.push(LegacyTerminationReceiptDto {
            idempotency_key: "term-idem-fixture".to_owned(),
            account_id: "acct-alpha".to_owned(),
            company_id: "company-fixture".to_owned(),
            instrument_id: "equity:aaa".to_owned(),
            plan_id: "plan-fixture".to_owned(),
            quote_id: "quote-fixture".to_owned(),
            quote_hash: "a".repeat(64),
            expected_company_state_hash: "b".repeat(64),
            expected_market_evidence_hash: "c".repeat(64),
            expected_generation_id: dto.generation_id.clone(),
            settlement_game_day: 2,
            state_generation: 3,
            reference_price_raw: 100_000,
            fee_rate_ppm: 0,
            fixed_fee_minor_units: 0,
            explicit_haircut_bps: 0,
            audit_batch_identity_hash: audited.then(|| "d".repeat(64)),
            terms_hash,
            transaction_id,
            ledger_transaction_json: encode_transaction_json(&transaction)?,
            settled_quantity_units: 2,
            gross_notional_minor_units: 200_000,
            explicit_haircut_minor_units: 0,
            gross_cashflow_minor_units: 200_000,
            carrying_amount_minor_units: 180_000,
            termination_fee_minor_units: 0,
            net_cashflow_minor_units: 200_000,
            cash_increase_minor_units: 200_000,
            cash_decrease_minor_units: 0,
            debt_increase_minor_units: 0,
            realized_pnl_minor_units: 20_000,
            before_position_version: 2,
            before_position_hash: "e".repeat(64),
            after_position_version: 3,
            after_position_hash: "f".repeat(64),
        });
        Ok(())
    }
}
