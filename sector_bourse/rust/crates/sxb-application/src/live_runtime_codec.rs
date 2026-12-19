//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/live_runtime_codec.rs
//! Crate：sxb-application
//!
//! 职责：
//!   为完整 live 现金股票运行时提供严格规范 JSON 编解码、初始化输入解析和领域分离状态哈希。
//!
//! 边界与不变量：
//!   只处理内存 JSON；解码通过各 owner codec 重建值并再次验证完整跨 owner 闭包。
//!
//! 已知风险：
//!   报价仍由外部提供，codec 不实现价格演进，也不承担宿主写入线程栅栏。v2 保存 ABI7 默认
//!   回执，v3 才允许显式审计身份，v4 保存保证金容量，v5 再保存股票借券池，v6 保存
//!   账户空头批次账本，v7 保存强平确认状态，v8 保存熔断状态和历史样本，v9 增加强平计划严格
//!   快照，v10 增加商品合约策略、保证金策略和商品 book。v10 根哈希同时闭合账本与商品 book，
//!   商品现金交易后的开平仓、保证金结算和到期记录无需额外 schema；空默认商品 owner 继续使用
//!   旧版本，旧版本必须继续可读。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END
use crate::live_runtime::{
    LiveAccountBootstrapV1, LiveCashStockConfigV1, LiveCashStockRuntimeV1, LiveCashStockSnapshotV1,
    LiveRuntimeError, LiveRuntimeErrorCode, LiveTickReceiptV1, SNAPSHOT_SCHEMA_VERSION,
};
use crate::live_termination::{
    LiveTerminationSettlementCommandV1, LiveTerminationSettlementRecordV1, MAX_TERMINATION_RECEIPTS,
};
use crate::official_close::OfficialCloseHistoryV1;
use serde::{Deserialize, Serialize};
use serde_json::value::RawValue;
use std::collections::{BTreeMap, BTreeSet};
use sxb_canonical::CanonicalWriter;
use sxb_ledger::{decode_snapshot, encode_snapshot};
use sxb_market::LiquiditySnapshot;
use sxb_orders::{
    decode_order_snapshot, encode_order_snapshot, OrderReservationPolicyV1, PositionLotV1,
};
use sxb_positions::{decode_position_snapshot, encode_position_snapshot};
use sxb_products::{
    decode_commodity_contract_book, encode_commodity_contract_book,
    CommodityContractBookSnapshotV1, CommodityContractBookV1, CommodityContractPolicyV1,
    CommodityMarginPolicyV1,
};
use sxb_risk::{
    decode_circuit_breaker_state, decode_liquidation_confirmation_state,
    decode_liquidation_plan_snapshot, decode_margin_capacity_snapshot,
    encode_circuit_breaker_state, encode_liquidation_confirmation_state,
    encode_liquidation_plan_snapshot, encode_margin_capacity_snapshot, LiquidationPlanSnapshotV1,
    MarginCapacityBookV1, StockBorrowPoolSnapshotV1, StockRiskPolicyV1,
};
use sxb_settlement::TerminationSettlementCommandV1;
use sxb_short::{decode_short_position_book_snapshot, encode_short_position_book_snapshot};
use sxb_types::{GenerationId, Money, Price, Quantity, RateBps, RatePpm};

const CANONICAL_ENCODING_VERSION_V1: u32 = 1;
const CANONICAL_ENCODING_VERSION_V2: u32 = 2;
const CANONICAL_ENCODING_VERSION_V3: u32 = 3;
const CANONICAL_ENCODING_VERSION_V4: u32 = 4;
const CANONICAL_ENCODING_VERSION_V5: u32 = 5;
const CANONICAL_ENCODING_VERSION_V6: u32 = 6;
const CANONICAL_ENCODING_VERSION_V7: u32 = 7;
const CANONICAL_ENCODING_VERSION_V8: u32 = 8;
const CANONICAL_ENCODING_VERSION_V9: u32 = 9;
const CANONICAL_ENCODING_VERSION_V10: u32 = 10;
const CANONICAL_ENCODING_VERSION_V11: u32 = 11;
const MAX_CANONICAL_BYTES: usize = 96 * 1024 * 1024;
const HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_CASH_STOCK_SNAPSHOT_V1";
const COMMODITY_CONTRACT_POLICY_HASH_DOMAIN: &str =
    "SECTOR_BOURSE_LIVE_COMMODITY_CONTRACT_POLICY_V1";

/// 把一个完整 live 运行时快照编码为精确规范 JSON。
pub fn encode_live_cash_stock_snapshot(
    snapshot: &LiveCashStockSnapshotV1,
) -> Result<String, LiveRuntimeError> {
    let root = snapshot_dto(snapshot)?;
    let encoded = serde_json::to_string(&root)
        .map_err(|error| codec_failure(format!("live snapshot JSON encoding failed: {error}")))?;
    if encoded.len() > MAX_CANONICAL_BYTES {
        return Err(codec_failure(
            "live snapshot exceeds the 96 MiB canonical limit",
        ));
    }
    Ok(encoded)
}

/// 解码一份精确规范快照，重建全部值并验证完整闭包。
pub fn decode_live_cash_stock_snapshot(
    source: &str,
) -> Result<LiveCashStockSnapshotV1, LiveRuntimeError> {
    if source.len() > MAX_CANONICAL_BYTES {
        return Err(codec_failure(
            "live snapshot exceeds the 96 MiB canonical limit",
        ));
    }
    let root: LiveSnapshotDto = serde_json::from_str(source)
        .map_err(|error| codec_failure(format!("live snapshot JSON decoding failed: {error}")))?;
    if root.schema_version != SNAPSHOT_SCHEMA_VERSION {
        return Err(codec_failure("live snapshot schema_version mismatch"));
    }
    if !matches!(
        root.canonical_encoding_version,
        CANONICAL_ENCODING_VERSION_V1
            | CANONICAL_ENCODING_VERSION_V2
            | CANONICAL_ENCODING_VERSION_V3
            | CANONICAL_ENCODING_VERSION_V4
            | CANONICAL_ENCODING_VERSION_V5
            | CANONICAL_ENCODING_VERSION_V6
            | CANONICAL_ENCODING_VERSION_V7
            | CANONICAL_ENCODING_VERSION_V8
            | CANONICAL_ENCODING_VERSION_V9
            | CANONICAL_ENCODING_VERSION_V10
            | CANONICAL_ENCODING_VERSION_V11
    ) {
        return Err(codec_failure(
            "live snapshot canonical_encoding_version mismatch",
        ));
    }
    if (root.canonical_encoding_version == CANONICAL_ENCODING_VERSION_V1
        && !root.termination_receipts.is_empty())
        || (matches!(
            root.canonical_encoding_version,
            CANONICAL_ENCODING_VERSION_V2 | CANONICAL_ENCODING_VERSION_V3
        ) && root.termination_receipts.is_empty())
    {
        return Err(codec_failure(
            "live snapshot canonical encoding and termination receipts disagree",
        ));
    }
    let generation_id = GenerationId::parse(&root.generation_id).map_err(|error| {
        codec_failure(format!("live snapshot generation_id is invalid: {error}"))
    })?;
    let reservation_policy = policy_from_dto(&root.reservation_policy)?;
    let mut quotes = Vec::with_capacity(root.quotes.len());
    let mut instruments = BTreeSet::new();
    let mut legacy_quote_normalized = false;
    for quote in &root.quotes {
        let mut normalized = quote.clone();
        let normalize_legacy_tick = root.canonical_encoding_version
            <= CANONICAL_ENCODING_VERSION_V10
            && quote.day_id == root.day_id
            && quote.tick >= u64::from(root.ticks_per_day);
        if normalize_legacy_tick {
            if root.ticks_per_day == 0 {
                return Err(codec_failure(
                    "legacy live snapshot has a zero ticksPerDay while normalizing quotes",
                ));
            }
            normalized.tick = normalized
                .tick
                .checked_rem(u64::from(root.ticks_per_day))
                .ok_or_else(|| codec_failure("legacy quote tick normalization failed"))?;
            legacy_quote_normalized = true;
        }
        let quote = quote_from_dto_with_hash(&normalized, !normalize_legacy_tick)?;
        if !instruments.insert(quote.instrument_id().to_owned()) {
            return Err(codec_failure(
                "live snapshot contains a duplicate quote instrument",
            ));
        }
        quotes.push(quote);
    }
    let ledger = decode_snapshot(root.ledger.get())
        .map_err(|error| codec_failure(format!("live snapshot ledger decoding failed: {error}")))?;
    let positions = decode_position_snapshot(root.positions.get()).map_err(|error| {
        codec_failure(format!("live snapshot position decoding failed: {error}"))
    })?;
    let orders = decode_order_snapshot(root.orders.get())
        .map_err(|error| codec_failure(format!("live snapshot order decoding failed: {error}")))?;
    let tick_consumed = consumption_map(&root.tick_consumed, "tick_consumed")?;
    let day_consumed = consumption_map(&root.day_consumed, "day_consumed")?;
    let mut receipts = BTreeMap::new();
    for receipt in &root.tick_receipts {
        let receipt = receipt_from_dto(receipt)?;
        if receipts
            .insert(receipt.request_id().to_owned(), receipt)
            .is_some()
        {
            return Err(codec_failure(
                "live snapshot contains a duplicate tick receipt",
            ));
        }
    }
    if root.termination_receipts.len() > MAX_TERMINATION_RECEIPTS {
        return Err(codec_failure(format!(
            "live snapshot termination receipt count exceeds {MAX_TERMINATION_RECEIPTS}"
        )));
    }
    let termination_receipts = root
        .termination_receipts
        .iter()
        .map(|value| termination_receipt_from_dto(value, root.canonical_encoding_version))
        .collect::<Result<Vec<_>, _>>()?;
    let derives_v3 = termination_receipts
        .iter()
        .any(|value| value.explicit_audit_batch_identity_hash().is_some());
    if (matches!(
        root.canonical_encoding_version,
        CANONICAL_ENCODING_VERSION_V1 | CANONICAL_ENCODING_VERSION_V2
    ) && derives_v3)
        || (root.canonical_encoding_version == CANONICAL_ENCODING_VERSION_V3 && !derives_v3)
    {
        return Err(codec_failure(
            "live snapshot canonical encoding and explicit audit batch identity disagree",
        ));
    }
    let mut margin_snapshots = Vec::with_capacity(root.margin_capacity.len());
    for source in &root.margin_capacity {
        margin_snapshots.push(
            decode_margin_capacity_snapshot(source.get())
                .map_err(|error| {
                    codec_failure(format!("margin capacity decoding failed: {error}"))
                })?
                .snapshot(),
        );
    }
    let margin_policy = StockRiskPolicyV1::current_retail_default()
        .map_err(|error| codec_failure(format!("fixed risk policy is invalid: {error}")))?;
    let margin_capacity =
        MarginCapacityBookV1::from_snapshots(generation_id, margin_policy, margin_snapshots)
            .map_err(|error| codec_failure(format!("margin capacity registry failed: {error}")))?;
    let mut stock_borrow_pools = Vec::with_capacity(root.stock_borrow_pools.len());
    for source in &root.stock_borrow_pools {
        stock_borrow_pools.push(
            StockBorrowPoolSnapshotV1::decode(source.get())
                .map_err(|error| {
                    codec_failure(format!("stock borrow pool decoding failed: {error}"))
                })?
                .pool()
                .clone(),
        );
    }
    let mut short_position_books = Vec::with_capacity(root.short_position_books.len());
    for source in &root.short_position_books {
        short_position_books.push(decode_short_position_book_snapshot(source.get()).map_err(
            |error| codec_failure(format!("short position book decoding failed: {error}")),
        )?);
    }
    let mut risk_confirmation_states = Vec::with_capacity(root.risk_confirmation_states.len());
    for source in &root.risk_confirmation_states {
        risk_confirmation_states.push(
            decode_liquidation_confirmation_state(source.get()).map_err(|error| {
                codec_failure(format!("risk confirmation state decoding failed: {error}"))
            })?,
        );
    }
    let mut circuit_breaker_states = Vec::with_capacity(root.circuit_breaker_states.len());
    for source in &root.circuit_breaker_states {
        circuit_breaker_states.push(decode_circuit_breaker_state(source.get()).map_err(
            |error| codec_failure(format!("circuit breaker state decoding failed: {error}")),
        )?);
    }
    let mut liquidation_plans = Vec::with_capacity(root.liquidation_plans.len());
    for source in &root.liquidation_plans {
        liquidation_plans.push(
            decode_liquidation_plan_snapshot(source.get())
                .map_err(|error| {
                    codec_failure(format!(
                        "liquidation plan snapshot decoding failed: {error}"
                    ))
                })?
                .plan()
                .clone(),
        );
    }
    let (
        commodity_contract_policy,
        commodity_margin_policy,
        commodity_contract_book,
        has_commodity_state,
    ) = commodity_state_from_dto(
        root.canonical_encoding_version,
        root.commodity_contract_policy.as_ref(),
        root.commodity_margin_policy.as_ref(),
        root.commodity_contract_book.as_deref(),
        root.commodity_contract_book_state_hash.as_deref(),
    )?;
    let has_margin_capacity = !margin_capacity.journals().is_empty();
    let has_stock_borrow_pools = !stock_borrow_pools.is_empty();
    let has_short_position_books = !short_position_books.is_empty();
    let has_risk_confirmation_states = !root.risk_confirmation_states.is_empty();
    let has_circuit_breaker_states = !root.circuit_breaker_states.is_empty();
    let has_liquidation_plans = !liquidation_plans.is_empty();
    let version = root.canonical_encoding_version;
    let official_close_history = match (version, root.official_close_history.as_deref()) {
        (CANONICAL_ENCODING_VERSION_V11, Some(value)) => {
            OfficialCloseHistoryV1::decode_canonical(value.get()).map_err(|error| {
                codec_failure(format!("official close history decoding failed: {error}"))
            })?
        }
        (CANONICAL_ENCODING_VERSION_V11, None) => {
            return Err(codec_failure(
                "v11 live snapshot is missing its official close history",
            ));
        }
        (_, Some(_)) => {
            return Err(codec_failure(
                "legacy live snapshot cannot contain official close history",
            ));
        }
        (_, None) => OfficialCloseHistoryV1::empty().map_err(|error| {
            codec_failure(format!("empty official close history failed: {error}"))
        })?,
    };
    if (version == CANONICAL_ENCODING_VERSION_V4 && !has_margin_capacity)
        || (!matches!(
            version,
            CANONICAL_ENCODING_VERSION_V4
                | CANONICAL_ENCODING_VERSION_V5
                | CANONICAL_ENCODING_VERSION_V6
                | CANONICAL_ENCODING_VERSION_V7
                | CANONICAL_ENCODING_VERSION_V8
                | CANONICAL_ENCODING_VERSION_V9
                | CANONICAL_ENCODING_VERSION_V10
                | CANONICAL_ENCODING_VERSION_V11
        ) && has_margin_capacity)
        || (matches!(
            version,
            CANONICAL_ENCODING_VERSION_V5 | CANONICAL_ENCODING_VERSION_V6
        ) && !has_stock_borrow_pools)
        || (!matches!(
            version,
            CANONICAL_ENCODING_VERSION_V5
                | CANONICAL_ENCODING_VERSION_V6
                | CANONICAL_ENCODING_VERSION_V7
                | CANONICAL_ENCODING_VERSION_V8
                | CANONICAL_ENCODING_VERSION_V9
                | CANONICAL_ENCODING_VERSION_V10
                | CANONICAL_ENCODING_VERSION_V11
        ) && has_stock_borrow_pools)
        || (version == CANONICAL_ENCODING_VERSION_V6 && !has_short_position_books)
        || (!matches!(
            version,
            CANONICAL_ENCODING_VERSION_V6
                | CANONICAL_ENCODING_VERSION_V7
                | CANONICAL_ENCODING_VERSION_V8
                | CANONICAL_ENCODING_VERSION_V9
                | CANONICAL_ENCODING_VERSION_V10
                | CANONICAL_ENCODING_VERSION_V11
        ) && has_short_position_books)
        || (version == CANONICAL_ENCODING_VERSION_V7 && !has_risk_confirmation_states)
        || (!matches!(
            version,
            CANONICAL_ENCODING_VERSION_V7
                | CANONICAL_ENCODING_VERSION_V8
                | CANONICAL_ENCODING_VERSION_V9
                | CANONICAL_ENCODING_VERSION_V10
                | CANONICAL_ENCODING_VERSION_V11
        ) && has_risk_confirmation_states)
        || (matches!(
            version,
            CANONICAL_ENCODING_VERSION_V8 | CANONICAL_ENCODING_VERSION_V9
        ) && !has_circuit_breaker_states)
        || (!matches!(
            version,
            CANONICAL_ENCODING_VERSION_V8
                | CANONICAL_ENCODING_VERSION_V9
                | CANONICAL_ENCODING_VERSION_V10
                | CANONICAL_ENCODING_VERSION_V11
        ) && has_circuit_breaker_states)
        || (version == CANONICAL_ENCODING_VERSION_V9 && !has_liquidation_plans)
        || (!matches!(
            version,
            CANONICAL_ENCODING_VERSION_V9
                | CANONICAL_ENCODING_VERSION_V10
                | CANONICAL_ENCODING_VERSION_V11
        ) && has_liquidation_plans)
        || (version == CANONICAL_ENCODING_VERSION_V10 && !has_commodity_state)
        || (!matches!(
            version,
            CANONICAL_ENCODING_VERSION_V10 | CANONICAL_ENCODING_VERSION_V11
        ) && has_commodity_state)
    {
        return Err(codec_failure(
            "live snapshot canonical encoding and optional state domains disagree",
        ));
    }
    let snapshot = LiveCashStockSnapshotV1::new_with_termination_receipts_and_commodity(
        root.schema_version,
        generation_id,
        root.day_id,
        root.tick,
        root.ticks_per_day,
        root.max_active_orders,
        reservation_policy,
        quotes,
        root.account_ids,
        ledger,
        positions,
        orders,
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
        tick_consumed,
        day_consumed,
        receipts.into_values().collect(),
        termination_receipts,
    )?;
    if !legacy_quote_normalized && root.state_hash != snapshot.state_hash() {
        return Err(codec_failure("live snapshot state_hash mismatch"));
    }
    if !legacy_quote_normalized && root.state_hash != compute_state_hash(&snapshot)? {
        return Err(codec_failure("live snapshot state_hash does not re-derive"));
    }
    LiveCashStockRuntimeV1::restore(snapshot.clone()).map_err(|error| {
        codec_failure(format!(
            "live snapshot cross-object closure failed: {error}"
        ))
    })?;
    let reencoded = encode_live_cash_stock_snapshot(&snapshot)?;
    if !legacy_quote_normalized && reencoded != source {
        return Err(codec_failure(format!(
            "live snapshot text is not the exact canonical encoding: {}",
            first_text_difference(source, &reencoded)
        )));
    }
    Ok(snapshot)
}

/// 解码严格 live runtime 初始化配置，并初始化权威运行时。
pub fn decode_live_cash_stock_initialize_json(
    source: &str,
) -> Result<LiveCashStockRuntimeV1, LiveRuntimeError> {
    if source.len() > MAX_CANONICAL_BYTES {
        return Err(codec_failure(
            "live initialization config exceeds the 96 MiB limit",
        ));
    }
    let root: InitializeDto = serde_json::from_str(source).map_err(|error| {
        codec_failure(format!(
            "live initialization config JSON decoding failed: {error}"
        ))
    })?;
    let generation_id = GenerationId::parse(&root.generation).map_err(|error| {
        codec_failure(format!(
            "live initialization generation is invalid: {error}"
        ))
    })?;
    let reservation_policy = policy_from_dto(&root.reservation_policy.into_snapshot_dto())?;
    let quotes = root
        .quotes
        .into_iter()
        .map(|quote| quote_from_dto(&quote.into_snapshot_dto()))
        .collect::<Result<Vec<_>, _>>()?;
    let accounts = root
        .accounts
        .into_iter()
        .map(account_from_dto)
        .collect::<Result<Vec<_>, _>>()?;
    let config = LiveCashStockConfigV1::new(
        generation_id,
        root.day_id,
        root.tick,
        root.ticks_per_day,
        root.max_active_orders,
        reservation_policy,
        quotes,
        accounts,
    )?;
    let runtime = LiveCashStockRuntimeV1::initialize(config)?;
    let _ = runtime.encode_canonical_snapshot()?;
    Ok(runtime)
}

/// 解码 live runtime `set_quotes` 命令使用的严格报价数组。
pub fn decode_live_quotes_array_json(
    source: &str,
) -> Result<Vec<LiquiditySnapshot>, LiveRuntimeError> {
    if source.len() > MAX_CANONICAL_BYTES {
        return Err(codec_failure("live quote command exceeds the 96 MiB limit"));
    }
    let quotes: Vec<ConfigQuoteDto> = serde_json::from_str(source).map_err(|error| {
        codec_failure(format!("live quote command JSON decoding failed: {error}"))
    })?;
    let mut instruments = BTreeSet::new();
    quotes
        .into_iter()
        .map(|quote| {
            let snapshot = quote_from_dto(&quote.into_snapshot_dto())?;
            if !instruments.insert(snapshot.instrument_id().to_owned()) {
                return Err(codec_failure(
                    "live quote command contains a duplicate instrument",
                ));
            }
            Ok(snapshot)
        })
        .collect()
}

/// 解码宿主市场投影提交的外部报价，并由 Rust 绑定权威日消耗后重建规范快照。
pub fn decode_live_external_quotes_array_json(
    source: &str,
    day_consumed: &BTreeMap<String, u64>,
) -> Result<Vec<LiquiditySnapshot>, LiveRuntimeError> {
    if source.len() > MAX_CANONICAL_BYTES {
        return Err(codec_failure(
            "external live quote command exceeds the 96 MiB limit",
        ));
    }
    let quotes: Vec<ExternalQuoteDto> = serde_json::from_str(source).map_err(|error| {
        codec_failure(format!(
            "external live quote command JSON decoding failed: {error}"
        ))
    })?;
    let mut instruments = BTreeSet::new();
    quotes
        .into_iter()
        .map(|quote| {
            let instrument_id = quote.instrument_id.clone();
            let consumed = day_consumed.get(&instrument_id).copied().unwrap_or(0);
            let snapshot = quote_from_dto_with_hash(&quote.into_snapshot_dto(consumed)?, false)?;
            if !instruments.insert(snapshot.instrument_id().to_owned()) {
                return Err(codec_failure(
                    "external live quote command contains a duplicate instrument",
                ));
            }
            Ok(snapshot)
        })
        .collect()
}

pub(crate) fn compute_state_hash(
    snapshot: &LiveCashStockSnapshotV1,
) -> Result<String, LiveRuntimeError> {
    let policy = snapshot.reservation_policy();
    let canonical_encoding_version = canonical_encoding_version(snapshot);
    let mut writer = CanonicalWriter::new(HASH_DOMAIN)
        .map_err(|error| codec_failure(format!("state hash domain failed: {error}")))?;
    writer
        .unsigned_int("schemaVersion", snapshot.schema_version())
        .map_err(canonical_failure)?;
    writer
        .unsigned_int("canonicalEncodingVersion", canonical_encoding_version)
        .map_err(canonical_failure)?;
    writer
        .text("generationId")
        .and_then(|()| writer.text(&snapshot.generation_id().to_string()))
        .map_err(canonical_failure)?;
    signed_u64(&mut writer, "dayId", snapshot.day_id())?;
    signed_u64(&mut writer, "tick", snapshot.tick())?;
    writer
        .unsigned_int("ticksPerDay", snapshot.ticks_per_day())
        .map_err(canonical_failure)?;
    signed_u64(&mut writer, "maxActiveOrders", snapshot.max_active_orders())?;
    writer
        .text("reservationPolicyId")
        .and_then(|()| writer.text(policy.policy_id()))
        .map_err(canonical_failure)?;
    writer
        .signed_long("priceBufferBps", policy.price_buffer_bps().minor_units())
        .map_err(canonical_failure)?;
    writer
        .signed_long("impactBufferBps", policy.impact_buffer_bps().minor_units())
        .map_err(canonical_failure)?;
    writer
        .signed_long("feeRateBps", policy.fee_rate_bps().minor_units())
        .map_err(canonical_failure)?;
    writer
        .signed_long("minimumFee", policy.minimum_fee().minor_units())
        .map_err(canonical_failure)?;
    writer
        .hash_reference("reservationPolicyHash", policy.policy_hash())
        .map_err(canonical_failure)?;
    signed_count(&mut writer, "quoteCount", snapshot.quotes().len())?;
    for (instrument_id, quote) in snapshot.quotes() {
        writer
            .text(instrument_id)
            .and_then(|()| writer.hash_reference("quoteSnapshotHash", quote.snapshot_hash()))
            .map_err(canonical_failure)?;
    }
    signed_count(&mut writer, "accountCount", snapshot.account_ids().len())?;
    for account_id in snapshot.account_ids() {
        writer.text(account_id).map_err(canonical_failure)?;
    }
    writer
        .hash_reference("ledgerStateHash", snapshot.ledger().state_hash())
        .map_err(canonical_failure)?;
    writer
        .hash_reference("positionStateHash", snapshot.positions().state_hash())
        .map_err(canonical_failure)?;
    writer
        .hash_reference("orderStateHash", snapshot.orders().state_hash())
        .map_err(canonical_failure)?;
    signed_count(
        &mut writer,
        "tickConsumedCount",
        snapshot.tick_consumed().len(),
    )?;
    for (instrument_id, consumed) in snapshot.tick_consumed() {
        writer.text(instrument_id).map_err(canonical_failure)?;
        signed_u64(&mut writer, "consumedUnits", *consumed)?;
    }
    signed_count(
        &mut writer,
        "dayConsumedCount",
        snapshot.day_consumed().len(),
    )?;
    for (instrument_id, consumed) in snapshot.day_consumed() {
        writer.text(instrument_id).map_err(canonical_failure)?;
        signed_u64(&mut writer, "consumedUnits", *consumed)?;
    }
    signed_count(
        &mut writer,
        "tickReceiptCount",
        snapshot.tick_receipts().len(),
    )?;
    for receipt in snapshot.tick_receipts().values() {
        writer
            .text(receipt.request_id())
            .map_err(canonical_failure)?;
        signed_u64(&mut writer, "fromDayId", receipt.from_day_id())?;
        signed_u64(&mut writer, "fromTick", receipt.from_tick())?;
        signed_u64(&mut writer, "toDayId", receipt.to_day_id())?;
        signed_u64(&mut writer, "toTick", receipt.to_tick())?;
        let fill_ids = receipt
            .fill_ids()
            .iter()
            .map(String::as_str)
            .collect::<Vec<_>>();
        writer
            .text_list("fillIds", &fill_ids)
            .map_err(canonical_failure)?;
        let expired = receipt
            .expired_order_ids()
            .iter()
            .map(String::as_str)
            .collect::<Vec<_>>();
        writer
            .text_list("expiredOrderIds", &expired)
            .map_err(canonical_failure)?;
    }
    if !snapshot.margin_capacity().journals().is_empty() {
        writer
            .text("marginPolicyId")
            .and_then(|()| writer.text(snapshot.margin_capacity().policy().policy_id()))
            .map_err(canonical_failure)?;
        writer
            .hash_reference(
                "marginPolicyHash",
                snapshot.margin_capacity().policy().policy_hash(),
            )
            .map_err(canonical_failure)?;
        signed_count(
            &mut writer,
            "marginAccountCount",
            snapshot.margin_capacity().journals().len(),
        )?;
        for (account_id, journal) in snapshot.margin_capacity().journals() {
            writer.text(account_id).map_err(canonical_failure)?;
            writer
                .hash_reference("marginAccountStateHash", journal.state_hash())
                .map_err(canonical_failure)?;
        }
    }
    if !snapshot.stock_borrow_pools().is_empty() {
        signed_count(
            &mut writer,
            "stockBorrowPoolCount",
            snapshot.stock_borrow_pools().len(),
        )?;
        for (pool_id, pool) in snapshot.stock_borrow_pools() {
            writer.text(pool_id).map_err(canonical_failure)?;
            writer
                .hash_reference(
                    "stockBorrowPoolStateHash",
                    StockBorrowPoolSnapshotV1::new(pool.clone())
                        .map_err(|error| {
                            codec_failure(format!(
                                "stock borrow pool canonical encoding failed: {error}"
                            ))
                        })?
                        .state_hash(),
                )
                .map_err(canonical_failure)?;
        }
    }
    if !snapshot.short_position_books().is_empty() {
        signed_count(
            &mut writer,
            "shortPositionBookCount",
            snapshot.short_position_books().len(),
        )?;
        for (account_id, book) in snapshot.short_position_books() {
            writer.text(account_id).map_err(canonical_failure)?;
            let encoded = encode_short_position_book_snapshot(book).map_err(|error| {
                codec_failure(format!("short position book encoding failed: {error}"))
            })?;
            writer.text(&encoded).map_err(canonical_failure)?;
        }
    }
    if !snapshot.risk_confirmation_states().is_empty() {
        signed_count(
            &mut writer,
            "riskConfirmationStateCount",
            snapshot.risk_confirmation_states().len(),
        )?;
        for (account_id, state) in snapshot.risk_confirmation_states() {
            writer.text(account_id).map_err(canonical_failure)?;
            writer
                .text(
                    &encode_liquidation_confirmation_state(state).map_err(|error| {
                        codec_failure(format!("risk confirmation state encoding failed: {error}"))
                    })?,
                )
                .map_err(canonical_failure)?;
        }
    }
    if !snapshot.circuit_breaker_states().is_empty() {
        signed_count(
            &mut writer,
            "circuitBreakerStateCount",
            snapshot.circuit_breaker_states().len(),
        )?;
        for (instrument_id, state) in snapshot.circuit_breaker_states() {
            writer.text(instrument_id).map_err(canonical_failure)?;
            writer
                .text(&encode_circuit_breaker_state(state).map_err(|error| {
                    codec_failure(format!("circuit breaker state encoding failed: {error}"))
                })?)
                .map_err(canonical_failure)?;
        }
    }
    if !snapshot.liquidation_plans().is_empty() {
        signed_count(
            &mut writer,
            "liquidationPlanCount",
            snapshot.liquidation_plans().len(),
        )?;
        for (account_id, plan) in snapshot.liquidation_plans() {
            writer.text(account_id).map_err(canonical_failure)?;
            writer
                .hash_reference(
                    "liquidationPlanStateHash",
                    LiquidationPlanSnapshotV1::new(plan.clone())
                        .map_err(|error| {
                            codec_failure(format!(
                                "liquidation plan canonical encoding failed: {error}"
                            ))
                        })?
                        .state_hash(),
                )
                .map_err(canonical_failure)?;
        }
    }
    if !snapshot.termination_receipts().is_empty() {
        signed_count(
            &mut writer,
            "terminationReceiptCount",
            snapshot.termination_receipts().len(),
        )?;
        for receipt in snapshot.termination_receipts() {
            writer
                .text(receipt.command().settlement().idempotency_key())
                .map_err(canonical_failure)?;
            writer
                .hash_reference("terminationReceiptHash", &receipt.receipt_hash()?)
                .map_err(canonical_failure)?;
        }
    }
    if matches!(
        canonical_encoding_version,
        CANONICAL_ENCODING_VERSION_V10 | CANONICAL_ENCODING_VERSION_V11
    ) {
        let contract_policy = snapshot.commodity_contract_policy();
        let margin_policy = snapshot.commodity_margin_policy();
        writer
            .text("commodityContractPolicyId")
            .and_then(|()| writer.text(contract_policy.policy_id()))
            .map_err(canonical_failure)?;
        signed_u64(
            &mut writer,
            "commodityContractCycleGameDays",
            contract_policy.cycle_game_days(),
        )?;
        signed_u64(
            &mut writer,
            "commodityContractSettlementWindowGameDays",
            contract_policy.settlement_window_game_days(),
        )?;
        writer
            .signed_long(
                "commodityContractMultiplierUnits",
                contract_policy.multiplier_units().units(),
            )
            .map_err(canonical_failure)?;
        writer
            .text("commodityContractMarginPolicyId")
            .and_then(|()| writer.text(contract_policy.margin_policy_id()))
            .map_err(canonical_failure)?;
        writer
            .hash_reference(
                "commodityContractPolicyHash",
                &commodity_contract_policy_hash(contract_policy)?,
            )
            .map_err(canonical_failure)?;
        writer
            .text("commodityMarginPolicyId")
            .and_then(|()| writer.text(margin_policy.policy_id()))
            .map_err(canonical_failure)?;
        writer
            .signed_long(
                "commodityInitialMarginPpm",
                margin_policy.initial_margin_ppm().ppm(),
            )
            .map_err(canonical_failure)?;
        writer
            .signed_long(
                "commodityMaintenanceMarginPpm",
                margin_policy.maintenance_margin_ppm().ppm(),
            )
            .map_err(canonical_failure)?;
        writer
            .hash_reference("commodityMarginPolicyHash", margin_policy.policy_hash())
            .map_err(canonical_failure)?;
        writer
            .hash_reference(
                "commodityContractBookStateHash",
                snapshot.commodity_contract_book().state_hash(),
            )
            .map_err(canonical_failure)?;
    }
    if canonical_encoding_version == CANONICAL_ENCODING_VERSION_V11 {
        writer
            .hash_reference(
                "officialCloseHistoryStateHash",
                snapshot.official_close_history().state_hash(),
            )
            .map_err(canonical_failure)?;
    }
    Ok(writer.finish_hex())
}

fn snapshot_dto(snapshot: &LiveCashStockSnapshotV1) -> Result<LiveSnapshotDto, LiveRuntimeError> {
    let canonical_encoding_version = canonical_encoding_version(snapshot);
    let (
        commodity_contract_policy,
        commodity_margin_policy,
        commodity_contract_book,
        commodity_contract_book_state_hash,
    ) = if canonical_encoding_version == CANONICAL_ENCODING_VERSION_V10
        || (canonical_encoding_version == CANONICAL_ENCODING_VERSION_V11
            && has_commodity_payload(snapshot))
    {
        let contract_policy =
            CommodityContractPolicyDto::from(snapshot.commodity_contract_policy())?;
        let margin_policy = CommodityMarginPolicyDto::from(snapshot.commodity_margin_policy());
        let book = encode_commodity_contract_book(&CommodityContractBookSnapshotV1::new(
            snapshot.commodity_contract_book().clone(),
        ))
        .map_err(|error| {
            codec_failure(format!("commodity contract book encoding failed: {error}"))
        })?;
        (
            Some(contract_policy),
            Some(margin_policy),
            Some(raw_value(book)?),
            Some(snapshot.commodity_contract_book().state_hash().to_owned()),
        )
    } else {
        (None, None, None, None)
    };
    Ok(LiveSnapshotDto {
        schema_version: snapshot.schema_version(),
        canonical_encoding_version,
        generation_id: snapshot.generation_id().to_string(),
        day_id: snapshot.day_id(),
        tick: snapshot.tick(),
        ticks_per_day: snapshot.ticks_per_day(),
        max_active_orders: snapshot.max_active_orders(),
        reservation_policy: PolicyDto::from(snapshot.reservation_policy()),
        quotes: snapshot.quotes().values().map(QuoteDto::from).collect(),
        account_ids: snapshot.account_ids().iter().cloned().collect(),
        ledger: raw_value(encode_snapshot(snapshot.ledger()).map_err(|error| {
            codec_failure(format!("ledger canonical encoding failed: {error}"))
        })?)?,
        positions: raw_value(
            encode_position_snapshot(snapshot.positions()).map_err(|error| {
                codec_failure(format!("position canonical encoding failed: {error}"))
            })?,
        )?,
        orders: raw_value(encode_order_snapshot(snapshot.orders()).map_err(|error| {
            codec_failure(format!("order canonical encoding failed: {error}"))
        })?)?,
        margin_capacity: snapshot
            .margin_capacity()
            .journals()
            .values()
            .map(|journal| {
                raw_value(
                    encode_margin_capacity_snapshot(&journal.snapshot()).map_err(|error| {
                        codec_failure(format!(
                            "margin capacity canonical encoding failed: {error}"
                        ))
                    })?,
                )
            })
            .collect::<Result<Vec<_>, _>>()?,
        stock_borrow_pools: snapshot
            .stock_borrow_pools()
            .values()
            .map(|pool| {
                raw_value(
                    StockBorrowPoolSnapshotV1::new(pool.clone())
                        .map_err(|error| {
                            codec_failure(format!(
                                "stock borrow pool canonical encoding failed: {error}"
                            ))
                        })?
                        .canonical_json()
                        .to_owned(),
                )
            })
            .collect::<Result<Vec<_>, _>>()?,
        short_position_books: snapshot
            .short_position_books()
            .values()
            .map(|book| {
                raw_value(encode_short_position_book_snapshot(book).map_err(|error| {
                    codec_failure(format!("short position book encoding failed: {error}"))
                })?)
            })
            .collect::<Result<Vec<_>, _>>()?,
        risk_confirmation_states: snapshot
            .risk_confirmation_states()
            .values()
            .map(|state| {
                raw_value(
                    encode_liquidation_confirmation_state(state).map_err(|error| {
                        codec_failure(format!("risk confirmation state encoding failed: {error}"))
                    })?,
                )
            })
            .collect::<Result<Vec<_>, _>>()?,
        circuit_breaker_states: snapshot
            .circuit_breaker_states()
            .values()
            .map(|state| {
                raw_value(encode_circuit_breaker_state(state).map_err(|error| {
                    codec_failure(format!("circuit breaker state encoding failed: {error}"))
                })?)
            })
            .collect::<Result<Vec<_>, _>>()?,
        liquidation_plans: snapshot
            .liquidation_plans()
            .values()
            .map(|plan| {
                raw_value(encode_liquidation_plan_snapshot(plan).map_err(|error| {
                    codec_failure(format!(
                        "liquidation plan canonical encoding failed: {error}"
                    ))
                })?)
            })
            .collect::<Result<Vec<_>, _>>()?,
        commodity_contract_policy,
        commodity_margin_policy,
        commodity_contract_book,
        commodity_contract_book_state_hash,
        official_close_history: if canonical_encoding_version == CANONICAL_ENCODING_VERSION_V11 {
            Some(raw_value(
                snapshot
                    .official_close_history()
                    .encode_canonical()
                    .map_err(|error| {
                        codec_failure(format!(
                            "official close history canonical encoding failed: {error}"
                        ))
                    })?,
            )?)
        } else {
            None
        },
        tick_consumed: consumption_dtos(snapshot.tick_consumed()),
        day_consumed: consumption_dtos(snapshot.day_consumed()),
        tick_receipts: snapshot
            .tick_receipts()
            .values()
            .map(ReceiptDto::from)
            .collect(),
        termination_receipts: snapshot
            .termination_receipts()
            .iter()
            .map(TerminationReceiptDto::from)
            .collect(),
        state_hash: snapshot.state_hash().to_owned(),
    })
}

fn canonical_encoding_version(snapshot: &LiveCashStockSnapshotV1) -> u32 {
    if !snapshot.official_close_history().is_empty() {
        CANONICAL_ENCODING_VERSION_V11
    } else if has_commodity_payload(snapshot) {
        CANONICAL_ENCODING_VERSION_V10
    } else if !snapshot.liquidation_plans().is_empty() {
        CANONICAL_ENCODING_VERSION_V9
    } else if !snapshot.circuit_breaker_states().is_empty() {
        CANONICAL_ENCODING_VERSION_V8
    } else if !snapshot.risk_confirmation_states().is_empty() {
        CANONICAL_ENCODING_VERSION_V7
    } else if !snapshot.short_position_books().is_empty() {
        CANONICAL_ENCODING_VERSION_V6
    } else if !snapshot.stock_borrow_pools().is_empty() {
        CANONICAL_ENCODING_VERSION_V5
    } else if !snapshot.margin_capacity().journals().is_empty() {
        CANONICAL_ENCODING_VERSION_V4
    } else if snapshot.termination_receipts().is_empty() {
        CANONICAL_ENCODING_VERSION_V1
    } else if snapshot
        .termination_receipts()
        .iter()
        .any(|value| value.explicit_audit_batch_identity_hash().is_some())
    {
        CANONICAL_ENCODING_VERSION_V3
    } else {
        CANONICAL_ENCODING_VERSION_V2
    }
}

fn has_commodity_payload(snapshot: &LiveCashStockSnapshotV1) -> bool {
    let book = snapshot.commodity_contract_book();
    let contract_policy_is_default = CommodityContractPolicyV1::current_default()
        .is_ok_and(|policy| snapshot.commodity_contract_policy() == &policy);
    let margin_policy_is_default = CommodityMarginPolicyV1::current_default()
        .is_ok_and(|policy| snapshot.commodity_margin_policy() == &policy);
    !book.positions().is_empty()
        || !book.intents().is_empty()
        || !book.receipts().is_empty()
        || !book.marks().is_empty()
        || !book.expiries().is_empty()
        || book.next_open_sequence() != 1
        || book.current_game_day() != 0
        || !contract_policy_is_default
        || !margin_policy_is_default
}

fn policy_from_dto(value: &PolicyDto) -> Result<OrderReservationPolicyV1, LiveRuntimeError> {
    let policy = OrderReservationPolicyV1::new(
        value.policy_id.clone(),
        RateBps::from_minor_units(value.price_buffer_bps)
            .map_err(|error| codec_failure(format!("price buffer is invalid: {error}")))?,
        RateBps::from_minor_units(value.impact_buffer_bps)
            .map_err(|error| codec_failure(format!("impact buffer is invalid: {error}")))?,
        RateBps::from_minor_units(value.fee_rate_bps)
            .map_err(|error| codec_failure(format!("fee rate is invalid: {error}")))?,
        Money::from_minor_units(value.minimum_fee),
    )
    .map_err(|error| codec_failure(format!("reservation policy is invalid: {error}")))?;
    if policy.policy_hash() != value.policy_hash {
        return Err(codec_failure("reservation policy hash does not re-derive"));
    }
    Ok(policy)
}

fn quote_from_dto(value: &QuoteDto) -> Result<LiquiditySnapshot, LiveRuntimeError> {
    quote_from_dto_with_hash(value, true)
}

fn quote_from_dto_with_hash(
    value: &QuoteDto,
    verify_snapshot_hash: bool,
) -> Result<LiquiditySnapshot, LiveRuntimeError> {
    let quote = LiquiditySnapshot::new(
        value.schema_version,
        value.canonical_encoding_version,
        value.instrument_id.clone(),
        value.tick,
        value.day_id,
        value.generation_id.clone(),
        Price::from_raw(value.clean_mark)
            .map_err(|error| codec_failure(format!("clean mark is invalid: {error}")))?,
        Price::from_raw(value.bid)
            .map_err(|error| codec_failure(format!("bid is invalid: {error}")))?,
        Price::from_raw(value.ask)
            .map_err(|error| codec_failure(format!("ask is invalid: {error}")))?,
        RateBps::from_minor_units(value.spread_bps)
            .map_err(|error| codec_failure(format!("spread is invalid: {error}")))?,
        RateBps::from_minor_units(value.effective_spread_bps)
            .map_err(|error| codec_failure(format!("effective spread is invalid: {error}")))?,
        Quantity::from_units(value.lot_size_units)
            .map_err(|error| codec_failure(format!("lot size is invalid: {error}")))?,
        Quantity::from_units(value.base_volume_at_open)
            .map_err(|error| codec_failure(format!("base volume is invalid: {error}")))?,
        Quantity::from_units(value.tick_budget)
            .map_err(|error| codec_failure(format!("tick budget is invalid: {error}")))?,
        Quantity::from_units(value.daily_player_budget)
            .map_err(|error| codec_failure(format!("daily budget is invalid: {error}")))?,
        Quantity::from_units(value.daily_player_consumed)
            .map_err(|error| codec_failure(format!("daily consumption is invalid: {error}")))?,
        RateBps::from_minor_units(value.permanent_impact)
            .map_err(|error| codec_failure(format!("permanent impact is invalid: {error}")))?,
        RateBps::from_minor_units(value.temporary_impact_cap_bps)
            .map_err(|error| codec_failure(format!("temporary impact cap is invalid: {error}")))?,
        RateBps::from_minor_units(value.permanent_impact_cap_bps)
            .map_err(|error| codec_failure(format!("permanent impact cap is invalid: {error}")))?,
        RateBps::from_minor_units(value.inventory_pressure_bps)
            .map_err(|error| codec_failure(format!("inventory pressure is invalid: {error}")))?,
        RateBps::from_minor_units(value.inventory_pressure_cap_bps).map_err(|error| {
            codec_failure(format!("inventory pressure cap is invalid: {error}"))
        })?,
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
    .map_err(|error| codec_failure(format!("liquidity snapshot is invalid: {error}")))?;
    if verify_snapshot_hash && quote.snapshot_hash() != value.snapshot_hash {
        return Err(codec_failure("liquidity snapshot hash does not re-derive"));
    }
    Ok(quote)
}

fn receipt_from_dto(value: &ReceiptDto) -> Result<LiveTickReceiptV1, LiveRuntimeError> {
    LiveTickReceiptV1::new(
        value.request_id.clone(),
        value.from_day_id,
        value.from_tick,
        value.to_day_id,
        value.to_tick,
        value.fill_ids.clone(),
        value.expired_order_ids.clone(),
    )
}

fn termination_receipt_from_dto(
    value: &TerminationReceiptDto,
    canonical_encoding_version: u32,
) -> Result<LiveTerminationSettlementRecordV1, LiveRuntimeError> {
    let generation = GenerationId::parse(&value.expected_generation_id).map_err(|error| {
        codec_failure(format!(
            "termination receipt generation is invalid: {error}"
        ))
    })?;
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
        generation,
        value.settlement_game_day,
        value.state_generation,
    )
    .map_err(|error| {
        codec_failure(format!(
            "termination receipt settlement command is invalid: {error}"
        ))
    })?;
    let reference_price = Price::from_raw(value.reference_price_raw).map_err(|error| {
        codec_failure(format!(
            "termination receipt reference price is invalid: {error}"
        ))
    })?;
    let fee_rate = RatePpm::from_ppm(value.fee_rate_ppm).map_err(|error| {
        codec_failure(format!("termination receipt fee rate is invalid: {error}"))
    })?;
    let fixed_fee = Money::from_minor_units(value.fixed_fee_minor_units);
    let explicit_haircut =
        RateBps::from_minor_units(value.explicit_haircut_bps).map_err(|error| {
            codec_failure(format!("termination receipt haircut is invalid: {error}"))
        })?;
    let command = match (
        canonical_encoding_version,
        value.audit_batch_identity_hash.as_ref(),
    ) {
        (
            CANONICAL_ENCODING_VERSION_V3
            | CANONICAL_ENCODING_VERSION_V4
            | CANONICAL_ENCODING_VERSION_V5
            | CANONICAL_ENCODING_VERSION_V6
            | CANONICAL_ENCODING_VERSION_V7
            | CANONICAL_ENCODING_VERSION_V8
            | CANONICAL_ENCODING_VERSION_V9
            | CANONICAL_ENCODING_VERSION_V10
            | CANONICAL_ENCODING_VERSION_V11,
            Some(audit_batch_identity_hash),
        ) => LiveTerminationSettlementCommandV1::new_with_audit_batch_identity_hash(
            settlement,
            reference_price,
            fee_rate,
            fixed_fee,
            explicit_haircut,
            audit_batch_identity_hash.clone(),
        ),
        (
            CANONICAL_ENCODING_VERSION_V1
            | CANONICAL_ENCODING_VERSION_V2
            | CANONICAL_ENCODING_VERSION_V3
            | CANONICAL_ENCODING_VERSION_V4
            | CANONICAL_ENCODING_VERSION_V5
            | CANONICAL_ENCODING_VERSION_V6
            | CANONICAL_ENCODING_VERSION_V7
            | CANONICAL_ENCODING_VERSION_V8
            | CANONICAL_ENCODING_VERSION_V9
            | CANONICAL_ENCODING_VERSION_V10
            | CANONICAL_ENCODING_VERSION_V11,
            None,
        ) => LiveTerminationSettlementCommandV1::new(
            settlement,
            reference_price,
            fee_rate,
            fixed_fee,
            explicit_haircut,
        ),
        _ => {
            return Err(codec_failure(
                "termination receipt audit batch identity field does not match encoding version",
            ));
        }
    }
    .map_err(|error| {
        codec_failure(format!(
            "termination receipt economic command is invalid: {error}"
        ))
    })?;
    LiveTerminationSettlementRecordV1::new(
        command,
        value.terms_hash.clone(),
        value.transaction_id.clone(),
        value.ledger_transaction_json.clone(),
        Quantity::from_units(value.settled_quantity_units).map_err(|error| {
            codec_failure(format!("termination receipt quantity is invalid: {error}"))
        })?,
        Money::from_minor_units(value.gross_notional_minor_units),
        Money::from_minor_units(value.explicit_haircut_minor_units),
        Money::from_minor_units(value.gross_cashflow_minor_units),
        Money::from_minor_units(value.carrying_amount_minor_units),
        Money::from_minor_units(value.termination_fee_minor_units),
        Money::from_minor_units(value.net_cashflow_minor_units),
        Money::from_minor_units(value.cash_increase_minor_units),
        Money::from_minor_units(value.cash_decrease_minor_units),
        Money::from_minor_units(value.debt_increase_minor_units),
        Money::from_minor_units(value.realized_pnl_minor_units),
        value.before_position_version,
        value.before_position_hash.clone(),
        value.after_position_version,
        value.after_position_hash.clone(),
    )
    .map_err(|error| codec_failure(format!("termination receipt evidence is invalid: {error}")))
}

fn account_from_dto(value: ConfigAccountDto) -> Result<LiveAccountBootstrapV1, LiveRuntimeError> {
    let positions = value
        .positions
        .into_iter()
        .map(|position| {
            PositionLotV1::new(
                position.lot_id,
                position.instrument_id,
                position.signed_quantity_units,
                position.opened_tick,
                Money::from_minor_units(position.cost_per_unit_minor_units),
                position.source_fill_id,
            )
            .map_err(|error| codec_failure(format!("initialization position is invalid: {error}")))
        })
        .collect::<Result<Vec<_>, _>>()?;
    LiveAccountBootstrapV1::new(
        value.account_id,
        Money::from_minor_units(value.cash_minor_units),
        positions,
    )
}

fn consumption_map(
    values: &[ConsumptionDto],
    label: &str,
) -> Result<BTreeMap<String, u64>, LiveRuntimeError> {
    let mut result = BTreeMap::new();
    for value in values {
        if result
            .insert(value.instrument_id.clone(), value.consumed_units)
            .is_some()
        {
            return Err(codec_failure(format!(
                "{label} contains a duplicate instrument"
            )));
        }
    }
    Ok(result)
}

fn consumption_dtos(values: &BTreeMap<String, u64>) -> Vec<ConsumptionDto> {
    values
        .iter()
        .map(|(instrument_id, consumed_units)| ConsumptionDto {
            instrument_id: instrument_id.clone(),
            consumed_units: *consumed_units,
        })
        .collect()
}

fn raw_value(value: String) -> Result<Box<RawValue>, LiveRuntimeError> {
    RawValue::from_string(value)
        .map_err(|error| codec_failure(format!("nested canonical JSON failed: {error}")))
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
    let left_end = (offset.saturating_add(80)).min(left_bytes.len());
    let right_end = (offset.saturating_add(80)).min(right_bytes.len());
    format!(
        "offset {offset}; source={}; rebuilt={}",
        String::from_utf8_lossy(&left_bytes[start..left_end]),
        String::from_utf8_lossy(&right_bytes[start..right_end])
    )
}

fn signed_count(
    writer: &mut CanonicalWriter,
    tag: &str,
    value: usize,
) -> Result<(), LiveRuntimeError> {
    let value = i64::try_from(value)
        .map_err(|_| codec_failure(format!("{tag} exceeds signed-long range")))?;
    writer.signed_long(tag, value).map_err(canonical_failure)
}

fn signed_u64(writer: &mut CanonicalWriter, tag: &str, value: u64) -> Result<(), LiveRuntimeError> {
    let value = i64::try_from(value)
        .map_err(|_| codec_failure(format!("{tag} exceeds signed-long range")))?;
    writer.signed_long(tag, value).map_err(canonical_failure)
}

fn commodity_contract_policy_hash(
    policy: &CommodityContractPolicyV1,
) -> Result<String, LiveRuntimeError> {
    let mut writer =
        CanonicalWriter::new(COMMODITY_CONTRACT_POLICY_HASH_DOMAIN).map_err(canonical_failure)?;
    writer
        .text("policyId")
        .and_then(|()| writer.text(policy.policy_id()))
        .map_err(canonical_failure)?;
    signed_u64(&mut writer, "cycleGameDays", policy.cycle_game_days())?;
    signed_u64(
        &mut writer,
        "settlementWindowGameDays",
        policy.settlement_window_game_days(),
    )?;
    writer
        .signed_long("multiplierUnits", policy.multiplier_units().units())
        .map_err(canonical_failure)?;
    writer
        .text("marginPolicyId")
        .and_then(|()| writer.text(policy.margin_policy_id()))
        .map_err(canonical_failure)?;
    Ok(writer.finish_hex())
}

fn canonical_failure(error: sxb_canonical::CanonicalError) -> LiveRuntimeError {
    codec_failure(format!("live snapshot canonical hash failed: {error}"))
}

fn codec_failure(message: impl Into<String>) -> LiveRuntimeError {
    LiveRuntimeError::new(LiveRuntimeErrorCode::InvalidCanonicalJson, message)
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct LiveSnapshotDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    generation_id: String,
    day_id: u64,
    tick: u64,
    ticks_per_day: u32,
    max_active_orders: u64,
    reservation_policy: PolicyDto,
    quotes: Vec<QuoteDto>,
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
    commodity_contract_policy: Option<CommodityContractPolicyDto>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    commodity_margin_policy: Option<CommodityMarginPolicyDto>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    commodity_contract_book: Option<Box<RawValue>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    commodity_contract_book_state_hash: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    official_close_history: Option<Box<RawValue>>,
    tick_consumed: Vec<ConsumptionDto>,
    day_consumed: Vec<ConsumptionDto>,
    tick_receipts: Vec<ReceiptDto>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    termination_receipts: Vec<TerminationReceiptDto>,
    state_hash: String,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CommodityContractPolicyDto {
    policy_id: String,
    cycle_game_days: u64,
    settlement_window_game_days: u64,
    multiplier_units: i64,
    margin_policy_id: String,
    policy_hash: String,
}

impl CommodityContractPolicyDto {
    fn from(policy: &CommodityContractPolicyV1) -> Result<Self, LiveRuntimeError> {
        Ok(Self {
            policy_id: policy.policy_id().to_owned(),
            cycle_game_days: policy.cycle_game_days(),
            settlement_window_game_days: policy.settlement_window_game_days(),
            multiplier_units: policy.multiplier_units().units(),
            margin_policy_id: policy.margin_policy_id().to_owned(),
            policy_hash: commodity_contract_policy_hash(policy)?,
        })
    }

    fn into_domain(self) -> Result<CommodityContractPolicyV1, LiveRuntimeError> {
        let policy = CommodityContractPolicyV1::new(
            self.policy_id,
            self.cycle_game_days,
            self.settlement_window_game_days,
            Quantity::from_units(self.multiplier_units).map_err(|error| {
                codec_failure(format!("commodity multiplier is invalid: {error}"))
            })?,
            self.margin_policy_id,
        )
        .map_err(|error| codec_failure(format!("commodity contract policy is invalid: {error}")))?;
        if commodity_contract_policy_hash(&policy)? != self.policy_hash {
            return Err(codec_failure(
                "commodity contract policy hash does not re-derive",
            ));
        }
        Ok(policy)
    }
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CommodityMarginPolicyDto {
    policy_id: String,
    initial_margin_ppm: i64,
    maintenance_margin_ppm: i64,
    policy_hash: String,
}

impl CommodityMarginPolicyDto {
    fn from(policy: &CommodityMarginPolicyV1) -> Self {
        Self {
            policy_id: policy.policy_id().to_owned(),
            initial_margin_ppm: policy.initial_margin_ppm().ppm(),
            maintenance_margin_ppm: policy.maintenance_margin_ppm().ppm(),
            policy_hash: policy.policy_hash().to_owned(),
        }
    }

    fn into_domain(self) -> Result<CommodityMarginPolicyV1, LiveRuntimeError> {
        let policy = CommodityMarginPolicyV1::new(
            self.policy_id,
            RatePpm::from_ppm(self.initial_margin_ppm).map_err(|error| {
                codec_failure(format!("initial margin ppm is invalid: {error}"))
            })?,
            RatePpm::from_ppm(self.maintenance_margin_ppm).map_err(|error| {
                codec_failure(format!("maintenance margin ppm is invalid: {error}"))
            })?,
        )
        .map_err(|error| codec_failure(format!("commodity margin policy is invalid: {error}")))?;
        if policy.policy_hash() != self.policy_hash {
            return Err(codec_failure(
                "commodity margin policy hash does not re-derive",
            ));
        }
        Ok(policy)
    }
}

fn commodity_state_from_dto(
    version: u32,
    contract_policy: Option<&CommodityContractPolicyDto>,
    margin_policy: Option<&CommodityMarginPolicyDto>,
    book: Option<&RawValue>,
    book_state_hash: Option<&str>,
) -> Result<
    (
        CommodityContractPolicyV1,
        CommodityMarginPolicyV1,
        CommodityContractBookV1,
        bool,
    ),
    LiveRuntimeError,
> {
    if !matches!(
        version,
        CANONICAL_ENCODING_VERSION_V10 | CANONICAL_ENCODING_VERSION_V11
    ) {
        if contract_policy.is_some()
            || margin_policy.is_some()
            || book.is_some()
            || book_state_hash.is_some()
        {
            return Err(codec_failure(
                "legacy live snapshot cannot contain commodity state fields",
            ));
        }
        return Ok((
            CommodityContractPolicyV1::current_default().map_err(|error| {
                codec_failure(format!(
                    "default commodity contract policy is invalid: {error}"
                ))
            })?,
            CommodityMarginPolicyV1::current_default().map_err(|error| {
                codec_failure(format!(
                    "default commodity margin policy is invalid: {error}"
                ))
            })?,
            CommodityContractBookV1::empty().map_err(|error| {
                codec_failure(format!(
                    "default commodity contract book is invalid: {error}"
                ))
            })?,
            false,
        ));
    }
    if version == CANONICAL_ENCODING_VERSION_V11
        && contract_policy.is_none()
        && margin_policy.is_none()
        && book.is_none()
        && book_state_hash.is_none()
    {
        return Ok((
            CommodityContractPolicyV1::current_default().map_err(|error| {
                codec_failure(format!(
                    "default commodity contract policy is invalid: {error}"
                ))
            })?,
            CommodityMarginPolicyV1::current_default().map_err(|error| {
                codec_failure(format!(
                    "default commodity margin policy is invalid: {error}"
                ))
            })?,
            CommodityContractBookV1::empty().map_err(|error| {
                codec_failure(format!(
                    "default commodity contract book is invalid: {error}"
                ))
            })?,
            false,
        ));
    }
    let contract_policy = contract_policy
        .cloned()
        .ok_or_else(|| codec_failure("v10 live snapshot is missing its commodity contract policy"))?
        .into_domain()?;
    let margin_policy = margin_policy
        .cloned()
        .ok_or_else(|| codec_failure("v10 live snapshot is missing its commodity margin policy"))?
        .into_domain()?;
    let book = book
        .ok_or_else(|| codec_failure("v10 live snapshot is missing its commodity contract book"))?;
    let book_state_hash = book_state_hash
        .ok_or_else(|| codec_failure("v10 live snapshot is missing its commodity book hash"))?;
    let book = decode_commodity_contract_book(book.get())
        .map_err(|error| {
            codec_failure(format!("commodity contract book decoding failed: {error}"))
        })?
        .into_book();
    if book.state_hash() != book_state_hash {
        return Err(codec_failure(
            "commodity contract book state hash does not re-derive",
        ));
    }
    Ok((contract_policy, margin_policy, book, true))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct InitializeDto {
    generation: String,
    day_id: u64,
    tick: u64,
    ticks_per_day: u32,
    max_active_orders: u64,
    reservation_policy: ConfigPolicyDto,
    quotes: Vec<ConfigQuoteDto>,
    accounts: Vec<ConfigAccountDto>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ConfigPolicyDto {
    policy_id: String,
    price_buffer_bps: i64,
    impact_buffer_bps: i64,
    fee_rate_bps: i64,
    minimum_fee_minor_units: i64,
    policy_hash: String,
}

impl ConfigPolicyDto {
    fn into_snapshot_dto(self) -> PolicyDto {
        PolicyDto {
            policy_id: self.policy_id,
            price_buffer_bps: self.price_buffer_bps,
            impact_buffer_bps: self.impact_buffer_bps,
            fee_rate_bps: self.fee_rate_bps,
            minimum_fee: self.minimum_fee_minor_units,
            policy_hash: self.policy_hash,
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ConfigAccountDto {
    account_id: String,
    cash_minor_units: i64,
    positions: Vec<ConfigPositionDto>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ConfigPositionDto {
    lot_id: String,
    instrument_id: String,
    signed_quantity_units: u64,
    opened_tick: u64,
    cost_per_unit_minor_units: i64,
    source_fill_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ConfigQuoteDto {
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

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ExternalQuoteDto {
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
}

impl ExternalQuoteDto {
    fn into_snapshot_dto(self, daily_player_consumed: u64) -> Result<QuoteDto, LiveRuntimeError> {
        let daily_player_consumed = i64::try_from(daily_player_consumed)
            .map_err(|_| codec_failure("external quote daily consumption exceeds Java long"))?;
        Ok(QuoteDto {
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
            daily_player_consumed,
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
            snapshot_hash: String::new(),
        })
    }
}

impl ConfigQuoteDto {
    fn into_snapshot_dto(self) -> QuoteDto {
        QuoteDto {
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

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct PolicyDto {
    policy_id: String,
    price_buffer_bps: i64,
    impact_buffer_bps: i64,
    fee_rate_bps: i64,
    minimum_fee: i64,
    policy_hash: String,
}

impl From<&OrderReservationPolicyV1> for PolicyDto {
    fn from(value: &OrderReservationPolicyV1) -> Self {
        Self {
            policy_id: value.policy_id().to_owned(),
            price_buffer_bps: value.price_buffer_bps().minor_units(),
            impact_buffer_bps: value.impact_buffer_bps().minor_units(),
            fee_rate_bps: value.fee_rate_bps().minor_units(),
            minimum_fee: value.minimum_fee().minor_units(),
            policy_hash: value.policy_hash().to_owned(),
        }
    }
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct QuoteDto {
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

impl From<&LiquiditySnapshot> for QuoteDto {
    fn from(value: &LiquiditySnapshot) -> Self {
        Self {
            schema_version: value.schema_version(),
            canonical_encoding_version: value.canonical_encoding_version(),
            instrument_id: value.instrument_id().to_owned(),
            tick: value.tick(),
            day_id: value.day_id(),
            generation_id: value.generation_id().to_owned(),
            clean_mark: value.clean_mark().raw(),
            bid: value.bid().raw(),
            ask: value.ask().raw(),
            spread_bps: value.spread_bps().minor_units(),
            effective_spread_bps: value.effective_spread_bps().minor_units(),
            lot_size_units: value.lot_size_units().units(),
            base_volume_at_open: value.base_volume_at_open().units(),
            tick_budget: value.tick_budget().units(),
            daily_player_budget: value.daily_player_budget().units(),
            daily_player_consumed: value.daily_player_consumed().units(),
            permanent_impact: value.permanent_impact().minor_units(),
            temporary_impact_cap_bps: value.temporary_impact_cap_bps().minor_units(),
            permanent_impact_cap_bps: value.permanent_impact_cap_bps().minor_units(),
            inventory_pressure_bps: value.inventory_pressure_bps().minor_units(),
            inventory_pressure_cap_bps: value.inventory_pressure_cap_bps().minor_units(),
            impact_state_version: value.impact_state_version(),
            impact_state_hash: value.impact_state_hash().to_owned(),
            liquidity_policy_version: value.liquidity_policy_version(),
            liquidity_policy_hash: value.liquidity_policy_hash().to_owned(),
            market_base_snapshot_hash: value.market_base_snapshot_hash().to_owned(),
            participant_open_input_id: value.participant_open_input_id().to_owned(),
            participant_open_input_hash: value.participant_open_input_hash().to_owned(),
            participant_liquidity_input_id: value.participant_liquidity_input_id().to_owned(),
            participant_liquidity_input_hash: value.participant_liquidity_input_hash().to_owned(),
            state_version: value.state_version(),
            snapshot_hash: value.snapshot_hash().to_owned(),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct ConsumptionDto {
    instrument_id: String,
    consumed_units: u64,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct ReceiptDto {
    request_id: String,
    from_day_id: u64,
    from_tick: u64,
    to_day_id: u64,
    to_tick: u64,
    fill_ids: Vec<String>,
    expired_order_ids: Vec<String>,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct TerminationReceiptDto {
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

impl From<&LiveTerminationSettlementRecordV1> for TerminationReceiptDto {
    fn from(value: &LiveTerminationSettlementRecordV1) -> Self {
        let settlement = value.command().settlement();
        Self {
            idempotency_key: settlement.idempotency_key().to_owned(),
            account_id: settlement.account_id().to_owned(),
            company_id: settlement.company_id().to_owned(),
            instrument_id: settlement.instrument_id().to_owned(),
            plan_id: settlement.plan_id().to_owned(),
            quote_id: settlement.quote_id().to_owned(),
            quote_hash: settlement.quote_hash().to_owned(),
            expected_company_state_hash: settlement.expected_company_state_hash().to_owned(),
            expected_market_evidence_hash: settlement.expected_market_evidence_hash().to_owned(),
            expected_generation_id: settlement.expected_generation_id().to_string(),
            settlement_game_day: settlement.settlement_game_day(),
            state_generation: settlement.state_generation(),
            reference_price_raw: value.command().reference_price().raw(),
            fee_rate_ppm: value.command().fee_rate().ppm(),
            fixed_fee_minor_units: value.command().fixed_fee().minor_units(),
            explicit_haircut_bps: value.command().explicit_haircut().minor_units(),
            audit_batch_identity_hash: value
                .explicit_audit_batch_identity_hash()
                .map(str::to_owned),
            terms_hash: value.terms_hash().to_owned(),
            transaction_id: value.transaction_id().to_owned(),
            ledger_transaction_json: value.ledger_transaction_json().to_owned(),
            settled_quantity_units: value.settled_quantity().units(),
            gross_notional_minor_units: value.gross_notional().minor_units(),
            explicit_haircut_minor_units: value.explicit_haircut().minor_units(),
            gross_cashflow_minor_units: value.gross_cashflow().minor_units(),
            carrying_amount_minor_units: value.carrying_amount().minor_units(),
            termination_fee_minor_units: value.termination_fee().minor_units(),
            net_cashflow_minor_units: value.net_cashflow().minor_units(),
            cash_increase_minor_units: value.cash_increase().minor_units(),
            cash_decrease_minor_units: value.cash_decrease().minor_units(),
            debt_increase_minor_units: value.debt_increase().minor_units(),
            realized_pnl_minor_units: value.realized_pnl().minor_units(),
            before_position_version: value.before_position_version(),
            before_position_hash: value.before_position_hash().to_owned(),
            after_position_version: value.after_position_version(),
            after_position_hash: value.after_position_hash().to_owned(),
        }
    }
}

impl From<&LiveTickReceiptV1> for ReceiptDto {
    fn from(value: &LiveTickReceiptV1) -> Self {
        Self {
            request_id: value.request_id().to_owned(),
            from_day_id: value.from_day_id(),
            from_tick: value.from_tick(),
            to_day_id: value.to_day_id(),
            to_tick: value.to_tick(),
            fill_ids: value.fill_ids().to_vec(),
            expired_order_ids: value.expired_order_ids().to_vec(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn legacy_snapshot_versions_restore_default_empty_commodity_owner(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let default_contract_policy = CommodityContractPolicyV1::current_default()?;
        let default_margin_policy = CommodityMarginPolicyV1::current_default()?;
        let empty_book = CommodityContractBookV1::empty()?;

        for version in CANONICAL_ENCODING_VERSION_V1..=CANONICAL_ENCODING_VERSION_V9 {
            let (contract_policy, margin_policy, book, has_commodity_state) =
                commodity_state_from_dto(version, None, None, None, None)?;
            assert!(!has_commodity_state);
            assert_eq!(contract_policy, default_contract_policy);
            assert_eq!(margin_policy, default_margin_policy);
            assert_eq!(book, empty_book);
        }
        Ok(())
    }
}
