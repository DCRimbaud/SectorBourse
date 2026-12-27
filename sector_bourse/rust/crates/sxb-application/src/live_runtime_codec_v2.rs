//! 执行运行时快照的严格规范编解码；市场事实不属于该快照。

use crate::live_runtime::{
    LiveCashStockRuntimeV1, LiveCashStockSnapshotV1, LiveRuntimeError, LiveRuntimeErrorCode,
    SNAPSHOT_SCHEMA_VERSION,
};
use crate::live_termination::{
    LiveTerminationSettlementCommandV1, LiveTerminationSettlementRecordV1,
};
use serde::{Deserialize, Serialize};
use serde_json::value::RawValue;
use std::collections::{BTreeMap, BTreeSet};
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind, CanonicalWriter,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};
use sxb_ledger::{
    decode_snapshot, decode_snapshot_binary, decode_transaction_binary, encode_snapshot,
    encode_snapshot_binary, encode_transaction_binary,
};
use sxb_orders::{
    decode_order_snapshot, decode_order_snapshot_binary, encode_order_snapshot,
    encode_order_snapshot_binary, OrderReservationPolicyV1,
};
use sxb_positions::{
    decode_position_snapshot, decode_position_snapshot_binary, encode_position_snapshot,
    encode_position_snapshot_binary,
};
use sxb_products::{
    decode_commodity_contract_book, decode_commodity_contract_book_binary,
    encode_commodity_contract_book, encode_commodity_contract_book_binary,
    CommodityContractBookSnapshotV1, CommodityContractBookV1, CommodityContractPolicyV1,
    CommodityMarginPolicyV1,
};
use sxb_risk::{
    decode_circuit_breaker_state, decode_circuit_breaker_state_binary,
    decode_liquidation_confirmation_state, decode_liquidation_confirmation_state_binary,
    decode_liquidation_plan_snapshot, decode_liquidation_plan_snapshot_binary,
    decode_margin_capacity_snapshot, decode_margin_capacity_snapshot_binary,
    encode_circuit_breaker_state, encode_circuit_breaker_state_binary,
    encode_liquidation_confirmation_state, encode_liquidation_confirmation_state_binary,
    encode_liquidation_plan_snapshot, encode_liquidation_plan_snapshot_binary,
    encode_margin_capacity_snapshot, encode_margin_capacity_snapshot_binary, CircuitBreakerStateV1,
    LiquidationConfirmationStateV1, LiquidationPlanSnapshotV1, LiquidationPlanV1,
    MarginCapacityBookV1, StockBorrowPoolSnapshotV1, StockBorrowPoolV1, StockRiskPolicyV1,
};
use sxb_settlement::TerminationSettlementCommandV1;
use sxb_short::{
    decode_short_position_book_snapshot, decode_short_position_book_snapshot_binary,
    encode_short_position_book_snapshot, encode_short_position_book_snapshot_binary,
    ShortPositionBookV1,
};
use sxb_types::{GenerationId, Money, Price, Quantity, RateBps, RatePpm};

const CANONICAL_ENCODING_VERSION: u32 = 1;
const MAX_CANONICAL_BYTES: usize = 96 * 1024 * 1024;
const HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_EXECUTION_SNAPSHOT_V2";
const COMMODITY_POLICY_HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_COMMODITY_CONTRACT_POLICY_V1";

fn codec_failure(message: impl Into<String>) -> LiveRuntimeError {
    LiveRuntimeError::new(LiveRuntimeErrorCode::InvalidCanonicalJson, message)
}

fn canonical_failure(error: sxb_canonical::CanonicalError) -> LiveRuntimeError {
    codec_failure(error.to_string())
}

fn signed_u64(writer: &mut CanonicalWriter, tag: &str, value: u64) -> Result<(), LiveRuntimeError> {
    let value =
        i64::try_from(value).map_err(|_| codec_failure(format!("{tag} exceeds signed long")))?;
    writer.signed_long(tag, value).map_err(canonical_failure)
}

fn signed_count(
    writer: &mut CanonicalWriter,
    tag: &str,
    value: usize,
) -> Result<(), LiveRuntimeError> {
    signed_u64(
        writer,
        tag,
        u64::try_from(value).map_err(|_| codec_failure("count overflow"))?,
    )
}

fn raw_value(value: String) -> Result<Box<RawValue>, LiveRuntimeError> {
    RawValue::from_string(value).map_err(|error| codec_failure(error.to_string()))
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct SnapshotDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    generation_id: String,
    max_active_orders: u64,
    reservation_policy: PolicyDto,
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
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    termination_receipts: Vec<TerminationReceiptDto>,
    state_hash: String,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct PolicyDto {
    policy_id: String,
    price_buffer_bps: i64,
    impact_buffer_bps: i64,
    fee_rate_bps: i64,
    minimum_fee_minor_units: i64,
    policy_hash: String,
}

impl From<&OrderReservationPolicyV1> for PolicyDto {
    fn from(value: &OrderReservationPolicyV1) -> Self {
        Self {
            policy_id: value.policy_id().to_owned(),
            price_buffer_bps: value.price_buffer_bps().minor_units(),
            impact_buffer_bps: value.impact_buffer_bps().minor_units(),
            fee_rate_bps: value.fee_rate_bps().minor_units(),
            minimum_fee_minor_units: value.minimum_fee().minor_units(),
            policy_hash: value.policy_hash().to_owned(),
        }
    }
}

fn policy_from_dto(value: &PolicyDto) -> Result<OrderReservationPolicyV1, LiveRuntimeError> {
    let policy = OrderReservationPolicyV1::new(
        value.policy_id.clone(),
        RateBps::from_minor_units(value.price_buffer_bps)
            .map_err(|e| codec_failure(e.to_string()))?,
        RateBps::from_minor_units(value.impact_buffer_bps)
            .map_err(|e| codec_failure(e.to_string()))?,
        RateBps::from_minor_units(value.fee_rate_bps).map_err(|e| codec_failure(e.to_string()))?,
        Money::from_minor_units(value.minimum_fee_minor_units),
    )
    .map_err(|e| codec_failure(e.to_string()))?;
    if policy.policy_hash() != value.policy_hash {
        return Err(codec_failure("reservation policy hash mismatch"));
    }
    Ok(policy)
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

impl From<&CommodityContractPolicyV1> for CommodityContractPolicyDto {
    fn from(value: &CommodityContractPolicyV1) -> Self {
        Self {
            policy_id: value.policy_id().to_owned(),
            cycle_game_days: value.cycle_game_days(),
            settlement_window_game_days: value.settlement_window_game_days(),
            multiplier_units: value.multiplier_units().units(),
            margin_policy_id: value.margin_policy_id().to_owned(),
            policy_hash: commodity_contract_policy_hash(value),
        }
    }
}

impl CommodityContractPolicyDto {
    fn into_domain(self) -> Result<CommodityContractPolicyV1, LiveRuntimeError> {
        let policy = CommodityContractPolicyV1::new(
            self.policy_id,
            self.cycle_game_days,
            self.settlement_window_game_days,
            Quantity::from_units(self.multiplier_units)
                .map_err(|e| codec_failure(e.to_string()))?,
            self.margin_policy_id,
        )
        .map_err(|e| codec_failure(e.to_string()))?;
        if commodity_contract_policy_hash(&policy) != self.policy_hash {
            return Err(codec_failure("commodity contract policy hash mismatch"));
        }
        Ok(policy)
    }
}

fn commodity_contract_policy_hash(policy: &CommodityContractPolicyV1) -> String {
    let Ok(mut writer) = CanonicalWriter::new(COMMODITY_POLICY_HASH_DOMAIN) else {
        return String::new();
    };
    if writer.text("policyId").is_err() || writer.text(policy.policy_id()).is_err() {
        return String::new();
    }
    for (tag, value) in [
        ("cycleGameDays", policy.cycle_game_days()),
        (
            "settlementWindowGameDays",
            policy.settlement_window_game_days(),
        ),
    ] {
        let Ok(value) = i64::try_from(value) else {
            return String::new();
        };
        if writer.signed_long(tag, value).is_err() {
            return String::new();
        }
    }
    if writer
        .signed_long("multiplierUnits", policy.multiplier_units().units())
        .is_err()
        || writer.text("marginPolicyId").is_err()
        || writer.text(policy.margin_policy_id()).is_err()
    {
        return String::new();
    }
    writer.finish_hex()
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct CommodityMarginPolicyDto {
    policy_id: String,
    initial_margin_ppm: i64,
    maintenance_margin_ppm: i64,
    policy_hash: String,
}

impl From<&CommodityMarginPolicyV1> for CommodityMarginPolicyDto {
    fn from(value: &CommodityMarginPolicyV1) -> Self {
        Self {
            policy_id: value.policy_id().to_owned(),
            initial_margin_ppm: value.initial_margin_ppm().ppm(),
            maintenance_margin_ppm: value.maintenance_margin_ppm().ppm(),
            policy_hash: value.policy_hash().to_owned(),
        }
    }
}

impl CommodityMarginPolicyDto {
    fn into_domain(self) -> Result<CommodityMarginPolicyV1, LiveRuntimeError> {
        let policy = CommodityMarginPolicyV1::new(
            self.policy_id,
            RatePpm::from_ppm(self.initial_margin_ppm).map_err(|e| codec_failure(e.to_string()))?,
            RatePpm::from_ppm(self.maintenance_margin_ppm)
                .map_err(|e| codec_failure(e.to_string()))?,
        )
        .map_err(|e| codec_failure(e.to_string()))?;
        if policy.policy_hash() != self.policy_hash {
            return Err(codec_failure("commodity margin policy hash mismatch"));
        }
        Ok(policy)
    }
}

#[derive(Clone, Deserialize, Serialize)]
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

impl TryFrom<&LiveTerminationSettlementRecordV1> for TerminationReceiptDto {
    type Error = LiveRuntimeError;

    fn try_from(value: &LiveTerminationSettlementRecordV1) -> Result<Self, Self::Error> {
        let settlement = value.command().settlement();
        Ok(Self {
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
            ledger_transaction_json: sxb_ledger::encode_transaction_json(
                value.ledger_transaction(),
            )
            .map_err(|error| codec_failure(error.to_string()))?,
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
        })
    }
}

fn termination_receipt_from_dto(
    value: TerminationReceiptDto,
) -> Result<LiveTerminationSettlementRecordV1, LiveRuntimeError> {
    let generation = GenerationId::parse(&value.expected_generation_id)
        .map_err(|e| codec_failure(e.to_string()))?;
    let settlement = TerminationSettlementCommandV1::new(
        value.idempotency_key,
        value.account_id,
        value.company_id,
        value.instrument_id,
        value.plan_id,
        value.quote_id,
        value.quote_hash,
        value.expected_company_state_hash,
        value.expected_market_evidence_hash,
        generation,
        value.settlement_game_day,
        value.state_generation,
    )
    .map_err(|e| codec_failure(e.to_string()))?;
    let reference_price =
        Price::from_raw(value.reference_price_raw).map_err(|e| codec_failure(e.to_string()))?;
    let fee_rate =
        RatePpm::from_ppm(value.fee_rate_ppm).map_err(|e| codec_failure(e.to_string()))?;
    let explicit_haircut = RateBps::from_minor_units(value.explicit_haircut_bps)
        .map_err(|e| codec_failure(e.to_string()))?;
    let command = match value.audit_batch_identity_hash {
        Some(hash) => LiveTerminationSettlementCommandV1::new_with_audit_batch_identity_hash(
            settlement,
            reference_price,
            fee_rate,
            Money::from_minor_units(value.fixed_fee_minor_units),
            explicit_haircut,
            hash,
        ),
        None => LiveTerminationSettlementCommandV1::new(
            settlement,
            reference_price,
            fee_rate,
            Money::from_minor_units(value.fixed_fee_minor_units),
            explicit_haircut,
        ),
    }
    .map_err(|e| codec_failure(e.to_string()))?;
    let transaction = sxb_ledger::decode_transaction_json(&value.ledger_transaction_json)
        .map_err(|error| codec_failure(error.to_string()))?;
    LiveTerminationSettlementRecordV1::new(
        command,
        value.terms_hash,
        value.transaction_id,
        transaction,
        Quantity::from_units(value.settled_quantity_units)
            .map_err(|e| codec_failure(e.to_string()))?,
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
        value.before_position_hash,
        value.after_position_version,
        value.after_position_hash,
    )
    .map_err(|e| codec_failure(e.to_string()))
}

pub(crate) struct RuntimeStateHashParts<'a> {
    pub(crate) generation_id: GenerationId,
    pub(crate) max_active_orders: u64,
    pub(crate) reservation_policy: &'a OrderReservationPolicyV1,
    pub(crate) account_ids: &'a BTreeSet<String>,
    pub(crate) ledger_state_hash: &'a str,
    pub(crate) position_state_hash: &'a str,
    pub(crate) order_state_hash: &'a str,
    pub(crate) margin_capacity: &'a MarginCapacityBookV1,
    pub(crate) stock_borrow_pools: &'a BTreeMap<String, StockBorrowPoolV1>,
    pub(crate) short_position_books: &'a BTreeMap<String, ShortPositionBookV1>,
    pub(crate) risk_confirmation_states: &'a BTreeMap<String, LiquidationConfirmationStateV1>,
    pub(crate) circuit_breaker_states: &'a BTreeMap<String, CircuitBreakerStateV1>,
    pub(crate) liquidation_plans: &'a BTreeMap<String, LiquidationPlanV1>,
    pub(crate) commodity_contract_policy: &'a CommodityContractPolicyV1,
    pub(crate) commodity_margin_policy: &'a CommodityMarginPolicyV1,
    pub(crate) commodity_contract_book: &'a CommodityContractBookV1,
    pub(crate) termination_receipt_count: usize,
}

pub(crate) fn compute_state_hash(
    snapshot: &LiveCashStockSnapshotV1,
) -> Result<String, LiveRuntimeError> {
    let parts = RuntimeStateHashParts {
        generation_id: snapshot.generation_id(),
        max_active_orders: snapshot.max_active_orders(),
        reservation_policy: snapshot.reservation_policy(),
        account_ids: snapshot.account_ids(),
        ledger_state_hash: snapshot.ledger().state_hash(),
        position_state_hash: snapshot.positions().state_hash(),
        order_state_hash: snapshot.orders().state_hash(),
        margin_capacity: snapshot.margin_capacity(),
        stock_borrow_pools: snapshot.stock_borrow_pools(),
        short_position_books: snapshot.short_position_books(),
        risk_confirmation_states: snapshot.risk_confirmation_states(),
        circuit_breaker_states: snapshot.circuit_breaker_states(),
        liquidation_plans: snapshot.liquidation_plans(),
        commodity_contract_policy: snapshot.commodity_contract_policy(),
        commodity_margin_policy: snapshot.commodity_margin_policy(),
        commodity_contract_book: snapshot.commodity_contract_book(),
        termination_receipt_count: snapshot.termination_receipt_count(),
    };
    compute_state_hash_parts(parts, snapshot.termination_receipts().iter())
}

pub(crate) fn compute_state_hash_parts<'a, I>(
    parts: RuntimeStateHashParts<'a>,
    termination_receipts: I,
) -> Result<String, LiveRuntimeError>
where
    I: IntoIterator<Item = &'a LiveTerminationSettlementRecordV1>,
{
    let policy = parts.reservation_policy;
    let mut writer = CanonicalWriter::new(HASH_DOMAIN).map_err(canonical_failure)?;
    writer
        .unsigned_int("version", 2)
        .map_err(canonical_failure)?;
    writer
        .text("generationId")
        .and_then(|()| writer.text(&parts.generation_id.to_string()))
        .map_err(canonical_failure)?;
    signed_u64(&mut writer, "maxActiveOrders", parts.max_active_orders)?;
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
    signed_count(&mut writer, "accountCount", parts.account_ids.len())?;
    for account_id in parts.account_ids {
        writer.text(account_id).map_err(canonical_failure)?;
    }
    writer
        .hash_reference("ledgerStateHash", parts.ledger_state_hash)
        .map_err(canonical_failure)?;
    writer
        .hash_reference("positionStateHash", parts.position_state_hash)
        .map_err(canonical_failure)?;
    writer
        .hash_reference("orderStateHash", parts.order_state_hash)
        .map_err(canonical_failure)?;
    if !parts.margin_capacity.journals().is_empty() {
        signed_count(
            &mut writer,
            "marginAccountCount",
            parts.margin_capacity.journals().len(),
        )?;
        for (account_id, journal) in parts.margin_capacity.journals() {
            writer.text(account_id).map_err(canonical_failure)?;
            writer
                .hash_reference("marginAccountStateHash", journal.state_hash())
                .map_err(canonical_failure)?;
        }
    }
    if !parts.stock_borrow_pools.is_empty() {
        signed_count(
            &mut writer,
            "stockBorrowPoolCount",
            parts.stock_borrow_pools.len(),
        )?;
        for (pool_id, pool) in parts.stock_borrow_pools {
            writer.text(pool_id).map_err(canonical_failure)?;
            writer
                .hash_reference(
                    "stockBorrowPoolStateHash",
                    &pool
                        .snapshot_state_hash()
                        .map_err(|e| codec_failure(e.to_string()))?,
                )
                .map_err(canonical_failure)?;
        }
    }
    if !parts.short_position_books.is_empty() {
        signed_count(
            &mut writer,
            "shortPositionBookCount",
            parts.short_position_books.len(),
        )?;
        for (account_id, book) in parts.short_position_books {
            writer.text(account_id).map_err(canonical_failure)?;
            writer
                .text(
                    &encode_short_position_book_snapshot(book)
                        .map_err(|e| codec_failure(e.to_string()))?,
                )
                .map_err(canonical_failure)?;
        }
    }
    if !parts.risk_confirmation_states.is_empty() {
        signed_count(
            &mut writer,
            "riskStateCount",
            parts.risk_confirmation_states.len(),
        )?;
        for (account_id, state) in parts.risk_confirmation_states {
            writer.text(account_id).map_err(canonical_failure)?;
            writer
                .text(
                    &encode_liquidation_confirmation_state(state)
                        .map_err(|e| codec_failure(e.to_string()))?,
                )
                .map_err(canonical_failure)?;
        }
    }
    if !parts.circuit_breaker_states.is_empty() {
        signed_count(
            &mut writer,
            "breakerStateCount",
            parts.circuit_breaker_states.len(),
        )?;
        for (instrument_id, state) in parts.circuit_breaker_states {
            writer.text(instrument_id).map_err(canonical_failure)?;
            writer
                .text(
                    &encode_circuit_breaker_state(state)
                        .map_err(|e| codec_failure(e.to_string()))?,
                )
                .map_err(canonical_failure)?;
        }
    }
    if !parts.liquidation_plans.is_empty() {
        signed_count(
            &mut writer,
            "liquidationPlanCount",
            parts.liquidation_plans.len(),
        )?;
        for (account_id, plan) in parts.liquidation_plans {
            writer.text(account_id).map_err(canonical_failure)?;
            let encoded = LiquidationPlanSnapshotV1::new(plan.clone())
                .map_err(|e| codec_failure(e.to_string()))?;
            writer
                .hash_reference("liquidationPlanStateHash", encoded.state_hash())
                .map_err(canonical_failure)?;
        }
    }
    if !parts.commodity_contract_book.positions().is_empty()
        || !parts.commodity_contract_book.intents().is_empty()
        || !parts.commodity_contract_book.receipts().is_empty()
        || !parts.commodity_contract_book.marks().is_empty()
        || !parts.commodity_contract_book.expiries().is_empty()
    {
        writer
            .hash_reference(
                "commodityContractPolicyHash",
                &commodity_contract_policy_hash(parts.commodity_contract_policy),
            )
            .map_err(canonical_failure)?;
        writer
            .hash_reference(
                "commodityMarginPolicyHash",
                parts.commodity_margin_policy.policy_hash(),
            )
            .map_err(canonical_failure)?;
        writer
            .hash_reference(
                "commodityContractBookHash",
                parts.commodity_contract_book.state_hash(),
            )
            .map_err(canonical_failure)?;
    }
    if parts.termination_receipt_count > 0 {
        signed_count(
            &mut writer,
            "terminationReceiptCount",
            parts.termination_receipt_count,
        )?;
        for receipt in termination_receipts {
            writer
                .text(receipt.command().settlement().idempotency_key())
                .map_err(canonical_failure)?;
            writer
                .hash_reference(
                    "terminationReceiptHash",
                    &receipt
                        .receipt_hash()
                        .map_err(|e| codec_failure(e.to_string()))?,
                )
                .map_err(canonical_failure)?;
        }
    }
    Ok(writer.finish_hex())
}

fn snapshot_dto(snapshot: &LiveCashStockSnapshotV1) -> Result<SnapshotDto, LiveRuntimeError> {
    let has_commodity_payload = !snapshot.commodity_contract_book().positions().is_empty()
        || !snapshot.commodity_contract_book().intents().is_empty()
        || !snapshot.commodity_contract_book().receipts().is_empty()
        || !snapshot.commodity_contract_book().marks().is_empty()
        || !snapshot.commodity_contract_book().expiries().is_empty()
        || snapshot.commodity_contract_policy()
            != &CommodityContractPolicyV1::current_default()
                .map_err(|e| codec_failure(e.to_string()))?
        || snapshot.commodity_margin_policy()
            != &CommodityMarginPolicyV1::current_default()
                .map_err(|e| codec_failure(e.to_string()))?;
    Ok(SnapshotDto {
        schema_version: snapshot.schema_version(),
        canonical_encoding_version: CANONICAL_ENCODING_VERSION,
        generation_id: snapshot.generation_id().to_string(),
        max_active_orders: snapshot.max_active_orders(),
        reservation_policy: snapshot.reservation_policy().into(),
        account_ids: snapshot.account_ids().iter().cloned().collect(),
        ledger: raw_value(
            encode_snapshot(snapshot.ledger()).map_err(|e| codec_failure(e.to_string()))?,
        )?,
        positions: raw_value(
            encode_position_snapshot(snapshot.positions())
                .map_err(|e| codec_failure(e.to_string()))?,
        )?,
        orders: raw_value(
            encode_order_snapshot(snapshot.orders()).map_err(|e| codec_failure(e.to_string()))?,
        )?,
        margin_capacity: snapshot
            .margin_capacity()
            .journals()
            .values()
            .map(|journal| {
                raw_value(
                    encode_margin_capacity_snapshot(&journal.snapshot())
                        .map_err(|e| codec_failure(e.to_string()))?,
                )
            })
            .collect::<Result<Vec<_>, _>>()?,
        stock_borrow_pools: snapshot
            .stock_borrow_pools()
            .values()
            .map(|pool| {
                raw_value(
                    StockBorrowPoolSnapshotV1::new(pool.clone())
                        .map_err(|e| codec_failure(e.to_string()))?
                        .canonical_json()
                        .to_owned(),
                )
            })
            .collect::<Result<Vec<_>, _>>()?,
        short_position_books: snapshot
            .short_position_books()
            .values()
            .map(|book| {
                raw_value(
                    encode_short_position_book_snapshot(book)
                        .map_err(|e| codec_failure(e.to_string()))?,
                )
            })
            .collect::<Result<Vec<_>, _>>()?,
        risk_confirmation_states: snapshot
            .risk_confirmation_states()
            .values()
            .map(|state| {
                raw_value(
                    encode_liquidation_confirmation_state(state)
                        .map_err(|e| codec_failure(e.to_string()))?,
                )
            })
            .collect::<Result<Vec<_>, _>>()?,
        circuit_breaker_states: snapshot
            .circuit_breaker_states()
            .values()
            .map(|state| {
                raw_value(
                    encode_circuit_breaker_state(state)
                        .map_err(|e| codec_failure(e.to_string()))?,
                )
            })
            .collect::<Result<Vec<_>, _>>()?,
        liquidation_plans: snapshot
            .liquidation_plans()
            .values()
            .map(|plan| {
                raw_value(
                    encode_liquidation_plan_snapshot(plan)
                        .map_err(|e| codec_failure(e.to_string()))?,
                )
            })
            .collect::<Result<Vec<_>, _>>()?,
        commodity_contract_policy: has_commodity_payload
            .then(|| snapshot.commodity_contract_policy().into()),
        commodity_margin_policy: has_commodity_payload
            .then(|| snapshot.commodity_margin_policy().into()),
        commodity_contract_book: has_commodity_payload
            .then(|| {
                raw_value(
                    encode_commodity_contract_book(&CommodityContractBookSnapshotV1::new(
                        snapshot.commodity_contract_book().clone(),
                    ))
                    .map_err(|e| codec_failure(e.to_string()))?,
                )
            })
            .transpose()?,
        commodity_contract_book_state_hash: has_commodity_payload
            .then(|| snapshot.commodity_contract_book().state_hash().to_owned()),
        termination_receipts: snapshot
            .termination_receipts()
            .iter()
            .map(TryInto::try_into)
            .collect::<Result<Vec<_>, _>>()?,
        state_hash: snapshot.state_hash().to_owned(),
    })
}

/// 将执行运行时快照编码为精确规范 JSON。
pub fn encode_live_cash_stock_snapshot(
    snapshot: &LiveCashStockSnapshotV1,
) -> Result<String, LiveRuntimeError> {
    let encoded = serde_json::to_string(&snapshot_dto(snapshot)?)
        .map_err(|e| codec_failure(e.to_string()))?;
    if encoded.len() > MAX_CANONICAL_BYTES {
        return Err(codec_failure("live snapshot exceeds canonical limit"));
    }
    Ok(encoded)
}

/// 解码并校验执行运行时快照。
pub fn decode_live_cash_stock_snapshot(
    source: &str,
) -> Result<LiveCashStockSnapshotV1, LiveRuntimeError> {
    if source.len() > MAX_CANONICAL_BYTES {
        return Err(codec_failure("live snapshot exceeds canonical limit"));
    }
    let root: SnapshotDto =
        serde_json::from_str(source).map_err(|e| codec_failure(e.to_string()))?;
    if root.schema_version != SNAPSHOT_SCHEMA_VERSION
        || root.canonical_encoding_version != CANONICAL_ENCODING_VERSION
    {
        return Err(codec_failure(
            "execution snapshot version mismatch; migration is required",
        ));
    }
    let generation_id =
        GenerationId::parse(&root.generation_id).map_err(|e| codec_failure(e.to_string()))?;
    let reservation_policy = policy_from_dto(&root.reservation_policy)?;
    let ledger = decode_snapshot(root.ledger.get()).map_err(|e| codec_failure(e.to_string()))?;
    let positions =
        decode_position_snapshot(root.positions.get()).map_err(|e| codec_failure(e.to_string()))?;
    let orders =
        decode_order_snapshot(root.orders.get()).map_err(|e| codec_failure(e.to_string()))?;
    let termination_receipts = root
        .termination_receipts
        .into_iter()
        .map(termination_receipt_from_dto)
        .collect::<Result<Vec<_>, _>>()?;
    let mut margin_capacity = Vec::with_capacity(root.margin_capacity.len());
    for item in &root.margin_capacity {
        margin_capacity.push(
            decode_margin_capacity_snapshot(item.get())
                .map_err(|e| codec_failure(e.to_string()))?
                .snapshot(),
        );
    }
    let margin_policy =
        StockRiskPolicyV1::current_retail_default().map_err(|e| codec_failure(e.to_string()))?;
    let margin_capacity =
        MarginCapacityBookV1::from_snapshots(generation_id, margin_policy, margin_capacity)
            .map_err(|e| codec_failure(e.to_string()))?;
    let stock_borrow_pools = root
        .stock_borrow_pools
        .iter()
        .map(|item| {
            StockBorrowPoolSnapshotV1::decode(item.get())
                .map(|value| value.pool().clone())
                .map_err(|e| codec_failure(e.to_string()))
        })
        .collect::<Result<Vec<_>, _>>()?;
    let short_position_books = root
        .short_position_books
        .iter()
        .map(|item| {
            decode_short_position_book_snapshot(item.get())
                .map_err(|e| codec_failure(e.to_string()))
        })
        .collect::<Result<Vec<_>, _>>()?;
    let risk_confirmation_states = root
        .risk_confirmation_states
        .iter()
        .map(|item| {
            decode_liquidation_confirmation_state(item.get())
                .map_err(|e| codec_failure(e.to_string()))
        })
        .collect::<Result<Vec<_>, _>>()?;
    let circuit_breaker_states = root
        .circuit_breaker_states
        .iter()
        .map(|item| {
            decode_circuit_breaker_state(item.get()).map_err(|e| codec_failure(e.to_string()))
        })
        .collect::<Result<Vec<_>, _>>()?;
    let liquidation_plans = root
        .liquidation_plans
        .iter()
        .map(|item| {
            decode_liquidation_plan_snapshot(item.get())
                .map(|value| value.plan().clone())
                .map_err(|e| codec_failure(e.to_string()))
        })
        .collect::<Result<Vec<_>, _>>()?;
    let (commodity_contract_policy, commodity_margin_policy, commodity_contract_book) = match (
        root.commodity_contract_policy,
        root.commodity_margin_policy,
        root.commodity_contract_book,
        root.commodity_contract_book_state_hash,
    ) {
        (None, None, None, None) => (
            CommodityContractPolicyV1::current_default()
                .map_err(|e| codec_failure(e.to_string()))?,
            CommodityMarginPolicyV1::current_default().map_err(|e| codec_failure(e.to_string()))?,
            CommodityContractBookV1::empty().map_err(|e| codec_failure(e.to_string()))?,
        ),
        (Some(contract), Some(margin), Some(book), Some(hash)) => {
            let contract = contract.into_domain()?;
            let margin = margin.into_domain()?;
            let book = decode_commodity_contract_book(book.get())
                .map_err(|e| codec_failure(e.to_string()))?
                .into_book();
            if book.state_hash() != hash {
                return Err(codec_failure("commodity book hash mismatch"));
            }
            (contract, margin, book)
        }
        _ => {
            return Err(codec_failure(
                "commodity state fields must be complete or absent",
            ))
        }
    };
    let snapshot = LiveCashStockSnapshotV1::new_with_termination_receipts_and_commodity(
        root.schema_version,
        generation_id,
        0,
        0,
        1,
        root.max_active_orders,
        reservation_policy,
        Vec::new(),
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
        crate::OfficialCloseHistoryV1::empty().map_err(|e| codec_failure(e.to_string()))?,
        Default::default(),
        Default::default(),
        Vec::new(),
        termination_receipts,
    )?;
    if snapshot.state_hash() != root.state_hash
        || snapshot.state_hash() != compute_state_hash(&snapshot)?
    {
        return Err(codec_failure("execution snapshot state hash mismatch"));
    }
    if encode_live_cash_stock_snapshot(&snapshot)? != source {
        return Err(codec_failure("execution snapshot JSON is not canonical"));
    }
    Ok(snapshot)
}

/// 拒绝旧市场初始化载荷并返回稳定迁移提示。
pub fn decode_live_cash_stock_initialize_json(
    _source: &str,
) -> Result<LiveCashStockRuntimeV1, LiveRuntimeError> {
    Err(LiveRuntimeError::new(
        LiveRuntimeErrorCode::InvalidCanonicalJson,
        "legacy initialization is unavailable; use host runtime bootstrap",
    ))
}

/// 拒绝已删除的完整报价写入命令。
pub fn decode_live_quotes_array_json(
    _source: &str,
) -> Result<Vec<sxb_market::LiquiditySnapshot>, LiveRuntimeError> {
    Err(codec_failure("quote mutation operation has been removed"))
}

/// 拒绝已删除的宿主报价写入命令。
pub fn decode_live_external_quotes_array_json(
    _source: &str,
    _day_consumed: &std::collections::BTreeMap<String, u64>,
) -> Result<Vec<sxb_market::LiquiditySnapshot>, LiveRuntimeError> {
    Err(codec_failure(
        "external quote mutation operation has been removed",
    ))
}

const LIVE_RUNTIME_BINARY_CODEC_VERSION: u32 = 2;

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct LiveRuntimeBinarySnapshotDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    generation_id: String,
    max_active_orders: u64,
    reservation_policy: PolicyDto,
    account_ids: Vec<String>,
    ledger_snapshot: Vec<u8>,
    positions_snapshot: Vec<u8>,
    orders_snapshot: Vec<u8>,
    margin_capacity_snapshots: Vec<Vec<u8>>,
    stock_borrow_pool_snapshots: Vec<Vec<u8>>,
    short_position_book_snapshots: Vec<Vec<u8>>,
    risk_confirmation_snapshots: Vec<Vec<u8>>,
    circuit_breaker_snapshots: Vec<Vec<u8>>,
    liquidation_plan_snapshots: Vec<Vec<u8>>,
    commodity_contract_policy: Option<CommodityContractPolicyDto>,
    commodity_margin_policy: Option<CommodityMarginPolicyDto>,
    commodity_contract_book_snapshot: Option<Vec<u8>>,
    commodity_contract_book_state_hash: Option<String>,
    termination_receipts: Vec<TerminationReceiptBinaryDto>,
    state_hash: String,
}

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct TerminationReceiptBinaryDto {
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
    audit_batch_identity_hash: Option<String>,
    terms_hash: String,
    transaction_id: String,
    ledger_transaction_binary: Vec<u8>,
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

impl TryFrom<&LiveTerminationSettlementRecordV1> for TerminationReceiptBinaryDto {
    type Error = LiveRuntimeError;

    fn try_from(value: &LiveTerminationSettlementRecordV1) -> Result<Self, Self::Error> {
        let settlement = value.command().settlement();
        Ok(Self {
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
            ledger_transaction_binary: encode_transaction_binary(value.ledger_transaction())
                .map_err(|error| codec_failure(error.to_string()))?,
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
        })
    }
}

impl TerminationReceiptBinaryDto {
    fn into_domain(self) -> Result<LiveTerminationSettlementRecordV1, LiveRuntimeError> {
        let generation = GenerationId::parse(&self.expected_generation_id)
            .map_err(|error| codec_failure(error.to_string()))?;
        let settlement = TerminationSettlementCommandV1::new(
            self.idempotency_key,
            self.account_id,
            self.company_id,
            self.instrument_id,
            self.plan_id,
            self.quote_id,
            self.quote_hash,
            self.expected_company_state_hash,
            self.expected_market_evidence_hash,
            generation,
            self.settlement_game_day,
            self.state_generation,
        )
        .map_err(|error| codec_failure(error.to_string()))?;
        let reference_price = Price::from_raw(self.reference_price_raw)
            .map_err(|error| codec_failure(error.to_string()))?;
        let fee_rate = RatePpm::from_ppm(self.fee_rate_ppm)
            .map_err(|error| codec_failure(error.to_string()))?;
        let explicit_haircut = RateBps::from_minor_units(self.explicit_haircut_bps)
            .map_err(|error| codec_failure(error.to_string()))?;
        let command = match self.audit_batch_identity_hash {
            Some(hash) => LiveTerminationSettlementCommandV1::new_with_audit_batch_identity_hash(
                settlement,
                reference_price,
                fee_rate,
                Money::from_minor_units(self.fixed_fee_minor_units),
                explicit_haircut,
                hash,
            ),
            None => LiveTerminationSettlementCommandV1::new(
                settlement,
                reference_price,
                fee_rate,
                Money::from_minor_units(self.fixed_fee_minor_units),
                explicit_haircut,
            ),
        }
        .map_err(|error| codec_failure(error.to_string()))?;
        let transaction = decode_transaction_binary(&self.ledger_transaction_binary)
            .map_err(|error| codec_failure(error.to_string()))?;
        LiveTerminationSettlementRecordV1::new(
            command,
            self.terms_hash,
            self.transaction_id,
            transaction,
            Quantity::from_units(self.settled_quantity_units)
                .map_err(|error| codec_failure(error.to_string()))?,
            Money::from_minor_units(self.gross_notional_minor_units),
            Money::from_minor_units(self.explicit_haircut_minor_units),
            Money::from_minor_units(self.gross_cashflow_minor_units),
            Money::from_minor_units(self.carrying_amount_minor_units),
            Money::from_minor_units(self.termination_fee_minor_units),
            Money::from_minor_units(self.net_cashflow_minor_units),
            Money::from_minor_units(self.cash_increase_minor_units),
            Money::from_minor_units(self.cash_decrease_minor_units),
            Money::from_minor_units(self.debt_increase_minor_units),
            Money::from_minor_units(self.realized_pnl_minor_units),
            self.before_position_version,
            self.before_position_hash,
            self.after_position_version,
            self.after_position_hash,
        )
        .map_err(|error| codec_failure(error.to_string()))
    }
}

/// 将执行运行时快照编码为带版本与摘要的强类型二进制载荷。
pub fn encode_live_cash_stock_snapshot_binary(
    snapshot: &LiveCashStockSnapshotV1,
) -> Result<Vec<u8>, LiveRuntimeError> {
    let default_contract = CommodityContractPolicyV1::current_default()
        .map_err(|error| codec_failure(error.to_string()))?;
    let default_margin = CommodityMarginPolicyV1::current_default()
        .map_err(|error| codec_failure(error.to_string()))?;
    let has_commodity_payload = !snapshot.commodity_contract_book().positions().is_empty()
        || !snapshot.commodity_contract_book().intents().is_empty()
        || !snapshot.commodity_contract_book().receipts().is_empty()
        || !snapshot.commodity_contract_book().marks().is_empty()
        || !snapshot.commodity_contract_book().expiries().is_empty()
        || snapshot.commodity_contract_policy() != &default_contract
        || snapshot.commodity_margin_policy() != &default_margin;
    let mut margin_capacity_snapshots =
        Vec::with_capacity(snapshot.margin_capacity().journals().len());
    for journal in snapshot.margin_capacity().journals().values() {
        margin_capacity_snapshots.push(
            encode_margin_capacity_snapshot_binary(&journal.snapshot())
                .map_err(|error| codec_failure(error.to_string()))?,
        );
    }
    let mut stock_borrow_pool_snapshots = Vec::with_capacity(snapshot.stock_borrow_pools().len());
    for pool in snapshot.stock_borrow_pools().values() {
        stock_borrow_pool_snapshots.push(
            StockBorrowPoolSnapshotV1::new(pool.clone())
                .map_err(|error| codec_failure(error.to_string()))?
                .encode_binary()
                .map_err(|error| codec_failure(error.to_string()))?,
        );
    }
    let mut short_position_book_snapshots =
        Vec::with_capacity(snapshot.short_position_books().len());
    for book in snapshot.short_position_books().values() {
        short_position_book_snapshots.push(
            encode_short_position_book_snapshot_binary(book)
                .map_err(|error| codec_failure(error.to_string()))?,
        );
    }
    let mut risk_confirmation_snapshots =
        Vec::with_capacity(snapshot.risk_confirmation_states().len());
    for state in snapshot.risk_confirmation_states().values() {
        risk_confirmation_snapshots.push(
            encode_liquidation_confirmation_state_binary(state)
                .map_err(|error| codec_failure(error.to_string()))?,
        );
    }
    let mut circuit_breaker_snapshots = Vec::with_capacity(snapshot.circuit_breaker_states().len());
    for state in snapshot.circuit_breaker_states().values() {
        circuit_breaker_snapshots.push(
            encode_circuit_breaker_state_binary(state)
                .map_err(|error| codec_failure(error.to_string()))?,
        );
    }
    let mut liquidation_plan_snapshots = Vec::with_capacity(snapshot.liquidation_plans().len());
    for plan in snapshot.liquidation_plans().values() {
        let plan_snapshot = LiquidationPlanSnapshotV1::new(plan.clone())
            .map_err(|error| codec_failure(error.to_string()))?;
        liquidation_plan_snapshots.push(
            encode_liquidation_plan_snapshot_binary(&plan_snapshot)
                .map_err(|error| codec_failure(error.to_string()))?,
        );
    }
    let termination_receipts = snapshot
        .termination_receipts()
        .iter()
        .map(TerminationReceiptBinaryDto::try_from)
        .collect::<Result<Vec<_>, _>>()?;
    let document = LiveRuntimeBinarySnapshotDto {
        schema_version: snapshot.schema_version(),
        canonical_encoding_version: LIVE_RUNTIME_BINARY_CODEC_VERSION,
        generation_id: snapshot.generation_id().to_string(),
        max_active_orders: snapshot.max_active_orders(),
        reservation_policy: snapshot.reservation_policy().into(),
        account_ids: snapshot.account_ids().iter().cloned().collect(),
        ledger_snapshot: encode_snapshot_binary(snapshot.ledger())
            .map_err(|error| codec_failure(error.to_string()))?,
        positions_snapshot: encode_position_snapshot_binary(snapshot.positions())
            .map_err(|error| codec_failure(error.to_string()))?,
        orders_snapshot: encode_order_snapshot_binary(snapshot.orders())
            .map_err(|error| codec_failure(error.to_string()))?,
        margin_capacity_snapshots,
        stock_borrow_pool_snapshots,
        short_position_book_snapshots,
        risk_confirmation_snapshots,
        circuit_breaker_snapshots,
        liquidation_plan_snapshots,
        commodity_contract_policy: has_commodity_payload
            .then(|| snapshot.commodity_contract_policy().into()),
        commodity_margin_policy: has_commodity_payload
            .then(|| snapshot.commodity_margin_policy().into()),
        commodity_contract_book_snapshot: has_commodity_payload
            .then(|| {
                encode_commodity_contract_book_binary(&CommodityContractBookSnapshotV1::new(
                    snapshot.commodity_contract_book().clone(),
                ))
                .map_err(|error| codec_failure(error.to_string()))
            })
            .transpose()?,
        commodity_contract_book_state_hash: has_commodity_payload
            .then(|| snapshot.commodity_contract_book().state_hash().to_owned()),
        termination_receipts,
        state_hash: snapshot.state_hash().to_owned(),
    };
    encode_binary_snapshot(
        BinarySnapshotKind::LiveRuntime,
        &document,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|error| codec_failure(error.to_string()))
}

/// 解码强类型二进制执行运行时快照并复核全部领域哈希与所有者闭包。
pub fn decode_live_cash_stock_snapshot_binary(
    source: &[u8],
) -> Result<LiveCashStockSnapshotV1, LiveRuntimeError> {
    let root: LiveRuntimeBinarySnapshotDto = decode_binary_snapshot(
        BinarySnapshotKind::LiveRuntime,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|error| codec_failure(error.to_string()))?;
    if root.schema_version != SNAPSHOT_SCHEMA_VERSION
        || root.canonical_encoding_version != LIVE_RUNTIME_BINARY_CODEC_VERSION
    {
        return Err(codec_failure(
            "execution binary snapshot version mismatch; migration is required",
        ));
    }
    let generation_id = GenerationId::parse(&root.generation_id)
        .map_err(|error| codec_failure(error.to_string()))?;
    let reservation_policy = policy_from_dto(&root.reservation_policy)?;
    let ledger = decode_snapshot_binary(&root.ledger_snapshot)
        .map_err(|error| codec_failure(error.to_string()))?;
    let positions = decode_position_snapshot_binary(&root.positions_snapshot)
        .map_err(|error| codec_failure(error.to_string()))?;
    let orders = decode_order_snapshot_binary(&root.orders_snapshot)
        .map_err(|error| codec_failure(error.to_string()))?;
    let mut margin_capacity = Vec::with_capacity(root.margin_capacity_snapshots.len());
    for item in &root.margin_capacity_snapshots {
        margin_capacity.push(
            decode_margin_capacity_snapshot_binary(item)
                .map_err(|error| codec_failure(error.to_string()))?
                .snapshot(),
        );
    }
    let margin_policy = StockRiskPolicyV1::current_retail_default()
        .map_err(|error| codec_failure(error.to_string()))?;
    let margin_capacity =
        MarginCapacityBookV1::from_snapshots(generation_id, margin_policy, margin_capacity)
            .map_err(|error| codec_failure(error.to_string()))?;
    let stock_borrow_pools = root
        .stock_borrow_pool_snapshots
        .iter()
        .map(|item| {
            StockBorrowPoolSnapshotV1::decode_binary(item)
                .map(|value| value.pool().clone())
                .map_err(|error| codec_failure(error.to_string()))
        })
        .collect::<Result<Vec<_>, _>>()?;
    let short_position_books = root
        .short_position_book_snapshots
        .iter()
        .map(|item| {
            decode_short_position_book_snapshot_binary(item)
                .map_err(|error| codec_failure(error.to_string()))
        })
        .collect::<Result<Vec<_>, _>>()?;
    let risk_confirmation_states = root
        .risk_confirmation_snapshots
        .iter()
        .map(|item| {
            decode_liquidation_confirmation_state_binary(item)
                .map_err(|error| codec_failure(error.to_string()))
        })
        .collect::<Result<Vec<_>, _>>()?;
    let circuit_breaker_states = root
        .circuit_breaker_snapshots
        .iter()
        .map(|item| {
            decode_circuit_breaker_state_binary(item)
                .map_err(|error| codec_failure(error.to_string()))
        })
        .collect::<Result<Vec<_>, _>>()?;
    let liquidation_plans = root
        .liquidation_plan_snapshots
        .iter()
        .map(|item| {
            decode_liquidation_plan_snapshot_binary(item)
                .map(|value| value.plan().clone())
                .map_err(|error| codec_failure(error.to_string()))
        })
        .collect::<Result<Vec<_>, _>>()?;
    let (commodity_contract_policy, commodity_margin_policy, commodity_contract_book) = match (
        root.commodity_contract_policy,
        root.commodity_margin_policy,
        root.commodity_contract_book_snapshot,
        root.commodity_contract_book_state_hash,
    ) {
        (None, None, None, None) => (
            CommodityContractPolicyV1::current_default()
                .map_err(|error| codec_failure(error.to_string()))?,
            CommodityMarginPolicyV1::current_default()
                .map_err(|error| codec_failure(error.to_string()))?,
            CommodityContractBookV1::empty().map_err(|error| codec_failure(error.to_string()))?,
        ),
        (Some(contract), Some(margin), Some(book), Some(hash)) => {
            let contract = contract.into_domain()?;
            let margin = margin.into_domain()?;
            let book = decode_commodity_contract_book_binary(&book)
                .map_err(|error| codec_failure(error.to_string()))?
                .into_book();
            if book.state_hash() != hash {
                return Err(codec_failure("commodity book hash mismatch"));
            }
            (contract, margin, book)
        }
        _ => {
            return Err(codec_failure(
                "commodity state fields must be complete or absent",
            ))
        }
    };
    let termination_receipts = root
        .termination_receipts
        .into_iter()
        .map(TerminationReceiptBinaryDto::into_domain)
        .collect::<Result<Vec<_>, _>>()?;
    let snapshot = LiveCashStockSnapshotV1::new_with_termination_receipts_and_commodity(
        root.schema_version,
        generation_id,
        0,
        0,
        1,
        root.max_active_orders,
        reservation_policy,
        Vec::new(),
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
        crate::OfficialCloseHistoryV1::empty().map_err(|error| codec_failure(error.to_string()))?,
        Default::default(),
        Default::default(),
        Vec::new(),
        termination_receipts,
    )?;
    if snapshot.state_hash() != root.state_hash
        || snapshot.state_hash() != compute_state_hash(&snapshot)?
    {
        return Err(codec_failure(
            "execution binary snapshot state hash mismatch",
        ));
    }
    if encode_live_cash_stock_snapshot_binary(&snapshot)? != source {
        return Err(codec_failure("execution binary snapshot is not canonical"));
    }
    Ok(snapshot)
}
