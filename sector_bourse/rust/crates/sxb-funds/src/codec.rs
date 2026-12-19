//! 基金状态书的严格规范化 JSON 编解码。
//!
//! 文档只包含基金领域自己的定义、官方 NAV、订单、额度、生命周期、终止记录和只追加事件，
//! 不包含账本、游戏、UI、文件路径或 JNI 字段。解码先重建每个受检值，再验证所有哈希、
//! 交叉引用和不可变记录链，最后要求重新编码与输入逐字节相同。
//!
//! 最近修改：2026-12-08 23:55:00 +08:00

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};
use sxb_types::{Money, Price};

use crate::book::{FundBookV1, FundRecordPayloadV1, FundRecordV1};
use crate::model::{
    FundCalendarPolicyV1, FundDefinitionV1, FundFeePolicyV1, FundKindV1, FundNavSourceV1,
    FundQuotaPolicyV1, FundRuntimeStateV1, FundTerminationRecordV1, FundTerminationStatusV1,
    FundUnderlyingV1, OfficialNavSnapshotV1, FUND_SCHEMA_VERSION,
};
use crate::order::{FundDailyQuotaUsageV1, FundOrderSideV1, FundOrderStatusV1, FundOrderV1};
use crate::{FundError, FundErrorCodeV1};

/// 将基金状态书编码为严格规范化 JSON。
pub fn encode_fund_book(book: &FundBookV1) -> Result<String, FundError> {
    book.validate()?;
    let (definitions, snapshots, orders, quota_usage, runtime, termination_records, records) =
        book.internal_parts();
    let document = FundBookDocument {
        schema_version: book.schema_version(),
        definitions: definitions.values().collect(),
        snapshots: snapshots
            .values()
            .flat_map(|history| history.values())
            .collect(),
        orders: orders.values().collect(),
        quota_usage: quota_usage
            .iter()
            .flat_map(|(fund_id, history)| {
                history.values().map(move |usage| QuotaUsageDocument {
                    fund_id,
                    quota_day: usage.quota_day(),
                    used_subscription_amount: usage.used_subscription_amount().minor_units(),
                    used_redemption_units: usage.used_redemption_units(),
                    usage_hash: usage.usage_hash(),
                })
            })
            .collect(),
        runtime: runtime
            .iter()
            .map(|(fund_id, runtime)| RuntimeDocument {
                fund_id,
                status: runtime.status(),
                termination_id: runtime.termination_id(),
                termination_started_tick: runtime.termination_started_tick(),
                termination_completed_tick: runtime.termination_completed_tick(),
                final_nav_snapshot_id: runtime.final_nav_snapshot_id(),
                final_nav: runtime.final_nav().map(Price::raw),
                runtime_hash: runtime.runtime_hash(),
            })
            .collect(),
        termination_records: termination_records.values().collect(),
        records,
        next_submission_sequence: book.next_submission_sequence(),
        next_record_sequence: book.next_record_sequence(),
        state_hash: book.state_hash(),
    };
    serde_json::to_string(&document).map_err(|failure| {
        FundError::new(
            FundErrorCodeV1::CanonicalEncoding,
            "fundBook",
            format!("fund book encoding failed: {failure}"),
        )
    })
}

/// 从严格规范化 JSON 恢复基金状态书。
pub fn decode_fund_book(source: &str) -> Result<FundBookV1, FundError> {
    if source.is_empty() || source.len() > FundBookV1::state_json_max_bytes() {
        return Err(non_canonical(
            "fund book JSON is empty or exceeds the configured bound",
        ));
    }
    let document: FundBookDecodeDto = serde_json::from_str(source)
        .map_err(|failure| non_canonical(format!("fund book JSON decoding failed: {failure}")))?;
    if document.schema_version != FUND_SCHEMA_VERSION {
        return Err(non_canonical("unsupported fund book schema"));
    }
    let definitions = decode_definitions(document.definitions)?;
    let snapshots = decode_snapshots(document.snapshots, &definitions)?;
    let orders = decode_orders(document.orders)?;
    let quota_usage = decode_quota_usage(document.quota_usage, &definitions)?;
    let runtime = decode_runtime(document.runtime)?;
    let termination_records = decode_termination_records(document.termination_records)?;
    let records = decode_records(document.records)?;
    let book = FundBookV1::from_validated_parts(
        document.schema_version,
        definitions,
        snapshots,
        orders,
        quota_usage,
        runtime,
        termination_records,
        records,
        document.next_submission_sequence,
        document.next_record_sequence,
        document.state_hash,
    )?;
    if encode_fund_book(&book)? != source {
        return Err(non_canonical(
            "fund book JSON is not in the canonical byte form",
        ));
    }
    Ok(book)
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct FundBookDocument<'a> {
    schema_version: u32,
    definitions: Vec<&'a FundDefinitionV1>,
    snapshots: Vec<&'a OfficialNavSnapshotV1>,
    orders: Vec<&'a FundOrderV1>,
    quota_usage: Vec<QuotaUsageDocument<'a>>,
    runtime: Vec<RuntimeDocument<'a>>,
    termination_records: Vec<&'a FundTerminationRecordV1>,
    records: &'a [FundRecordV1],
    next_submission_sequence: u64,
    next_record_sequence: u64,
    state_hash: &'a str,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct QuotaUsageDocument<'a> {
    fund_id: &'a str,
    quota_day: u64,
    used_subscription_amount: i64,
    used_redemption_units: i64,
    usage_hash: &'a str,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct RuntimeDocument<'a> {
    fund_id: &'a str,
    status: FundTerminationStatusV1,
    termination_id: Option<&'a str>,
    termination_started_tick: Option<i64>,
    termination_completed_tick: Option<i64>,
    final_nav_snapshot_id: Option<&'a str>,
    final_nav: Option<i64>,
    runtime_hash: &'a str,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FundBookDecodeDto {
    schema_version: u32,
    definitions: Vec<DefinitionDecodeDto>,
    snapshots: Vec<NavSnapshotDecodeDto>,
    orders: Vec<FundOrderDecodeDto>,
    quota_usage: Vec<QuotaUsageDecodeDto>,
    runtime: Vec<RuntimeDecodeDto>,
    termination_records: Vec<TerminationRecordDecodeDto>,
    records: Vec<FundRecordDecodeDto>,
    next_submission_sequence: u64,
    next_record_sequence: u64,
    state_hash: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DefinitionDecodeDto {
    schema_version: u32,
    fund_id: String,
    fund_kind: FundKindV1,
    underlying: FundUnderlyingV1,
    display_name_key: String,
    base_currency: String,
    nav_policy_id: String,
    subscription_policy_id: String,
    redemption_policy_id: String,
    termination_policy_id: String,
    fee_policy: FeePolicyDecodeDto,
    calendar_policy: CalendarPolicyDecodeDto,
    quota_policy: QuotaPolicyDecodeDto,
    definition_hash: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FeePolicyDecodeDto {
    management_fee_ppm_per_day: i64,
    subscription_fee_ppm: i64,
    redemption_fee_ppm: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CalendarPolicyDecodeDto {
    ticks_per_day: i64,
    window_interval_ticks: i64,
    submission_cutoff_offset_ticks: i64,
    confirmation_delay_ticks: i64,
    settlement_delay_ticks: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct QuotaPolicyDecodeDto {
    daily_subscription_amount: i64,
    daily_redemption_units: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct NavSnapshotDecodeDto {
    snapshot_id: String,
    fund_id: String,
    nav_cutoff_tick: i64,
    game_day: u64,
    published_tick: i64,
    nav: i64,
    source: FundNavSourceV1,
    source_version: String,
    snapshot_hash: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FundOrderDecodeDto {
    schema_version: u32,
    order_id: String,
    client_request_id: String,
    account_id: String,
    fund_id: String,
    side: FundOrderSideV1,
    requested_amount: Option<i64>,
    requested_units: Option<i64>,
    accepted_amount: Option<i64>,
    accepted_units: Option<i64>,
    queued_amount: Option<i64>,
    queued_units: Option<i64>,
    submitted_tick: i64,
    submission_sequence: u64,
    nav_cutoff_tick: i64,
    confirmation_tick: i64,
    settlement_tick: i64,
    quota_day: u64,
    confirmed_nav: Option<i64>,
    nav_snapshot_id: Option<String>,
    confirmation_processed_tick: Option<i64>,
    confirmed_units: Option<i64>,
    gross_cashflow: Option<i64>,
    net_cashflow: Option<i64>,
    subscription_fee: Option<i64>,
    redemption_fee: Option<i64>,
    queue_position: Option<u32>,
    settlement_prepared_tick: Option<i64>,
    settled_tick: Option<i64>,
    ledger_transaction_id: Option<String>,
    reason_code: Option<String>,
    status: FundOrderStatusV1,
    order_hash: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct QuotaUsageDecodeDto {
    fund_id: String,
    quota_day: u64,
    used_subscription_amount: i64,
    used_redemption_units: i64,
    usage_hash: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RuntimeDecodeDto {
    fund_id: String,
    status: FundTerminationStatusV1,
    termination_id: Option<String>,
    termination_started_tick: Option<i64>,
    termination_completed_tick: Option<i64>,
    final_nav_snapshot_id: Option<String>,
    final_nav: Option<i64>,
    runtime_hash: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct TerminationRecordDecodeDto {
    record_id: String,
    fund_id: String,
    termination_id: String,
    started_tick: i64,
    completed_tick: i64,
    final_nav_snapshot_id: String,
    certified_game_day: u64,
    final_nav: i64,
    source_version: String,
    record_hash: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FundRecordDecodeDto {
    record_sequence: u64,
    record_id: String,
    fund_id: Option<String>,
    order_id: Option<String>,
    recorded_tick: i64,
    payload: FundRecordPayloadV1,
    previous_record_hash: String,
    payload_hash: String,
    record_hash: String,
}

fn decode_definitions(
    values: Vec<DefinitionDecodeDto>,
) -> Result<BTreeMap<String, FundDefinitionV1>, FundError> {
    let mut definitions = BTreeMap::new();
    for value in values {
        let fee_policy = FundFeePolicyV1::new(
            value.fee_policy.management_fee_ppm_per_day,
            value.fee_policy.subscription_fee_ppm,
            value.fee_policy.redemption_fee_ppm,
        )?;
        let calendar_policy = FundCalendarPolicyV1::new(
            value.calendar_policy.ticks_per_day,
            value.calendar_policy.window_interval_ticks,
            value.calendar_policy.submission_cutoff_offset_ticks,
            value.calendar_policy.confirmation_delay_ticks,
            value.calendar_policy.settlement_delay_ticks,
        )?;
        let quota_policy = FundQuotaPolicyV1::new(
            Money::from_minor_units(value.quota_policy.daily_subscription_amount),
            value.quota_policy.daily_redemption_units,
        )?;
        let definition = FundDefinitionV1::new(
            value.fund_id.clone(),
            value.fund_kind,
            value.underlying,
            value.display_name_key,
            value.base_currency,
            value.nav_policy_id,
            value.subscription_policy_id,
            value.redemption_policy_id,
            value.termination_policy_id,
            fee_policy,
            calendar_policy,
            quota_policy,
        )?;
        if definition.schema_version() != value.schema_version
            || definition.definition_hash() != value.definition_hash
            || definitions
                .insert(definition.fund_id().to_owned(), definition.clone())
                .is_some()
        {
            return Err(non_canonical(format!(
                "fund definition schema, identity or hash is inconsistent: decoded {} expected {}",
                definition.definition_hash(),
                value.definition_hash
            )));
        }
    }
    Ok(definitions)
}

fn decode_snapshots(
    values: Vec<NavSnapshotDecodeDto>,
    definitions: &BTreeMap<String, FundDefinitionV1>,
) -> Result<BTreeMap<String, BTreeMap<i64, OfficialNavSnapshotV1>>, FundError> {
    let mut snapshots = definitions
        .keys()
        .map(|fund_id| (fund_id.clone(), BTreeMap::new()))
        .collect::<BTreeMap<_, _>>();
    for value in values {
        if !definitions.contains_key(&value.fund_id) {
            return Err(non_canonical("NAV snapshot references an unknown fund"));
        }
        let snapshot = OfficialNavSnapshotV1::from_parts(
            value.snapshot_id,
            value.fund_id.clone(),
            value.nav_cutoff_tick,
            value.game_day,
            value.published_tick,
            Price::from_raw(value.nav).map_err(FundError::from)?,
            value.source,
            value.source_version,
            value.snapshot_hash,
        )?;
        let history = snapshots
            .get_mut(&value.fund_id)
            .ok_or_else(|| non_canonical("NAV history disappeared during decoding"))?;
        if history.insert(value.nav_cutoff_tick, snapshot).is_some() {
            return Err(non_canonical("duplicate fund NAV cutoff"));
        }
    }
    Ok(snapshots)
}

fn decode_orders(
    values: Vec<FundOrderDecodeDto>,
) -> Result<BTreeMap<String, FundOrderV1>, FundError> {
    let mut orders = BTreeMap::new();
    for value in values {
        let order = FundOrderV1::from_parts(
            value.schema_version,
            value.order_id.clone(),
            value.client_request_id,
            value.account_id,
            value.fund_id,
            value.side,
            value.requested_amount,
            value.requested_units,
            value.accepted_amount,
            value.accepted_units,
            value.queued_amount,
            value.queued_units,
            value.submitted_tick,
            value.submission_sequence,
            value.nav_cutoff_tick,
            value.confirmation_tick,
            value.settlement_tick,
            value.quota_day,
            value.confirmed_nav,
            value.nav_snapshot_id,
            value.confirmation_processed_tick,
            value.confirmed_units,
            value.gross_cashflow,
            value.net_cashflow,
            value.subscription_fee,
            value.redemption_fee,
            value.queue_position,
            value.settlement_prepared_tick,
            value.settled_tick,
            value.ledger_transaction_id,
            value.reason_code,
            value.status,
            value.order_hash,
        )?;
        if orders.insert(value.order_id, order).is_some() {
            return Err(non_canonical("duplicate fund order identity"));
        }
    }
    Ok(orders)
}

fn decode_quota_usage(
    values: Vec<QuotaUsageDecodeDto>,
    definitions: &BTreeMap<String, FundDefinitionV1>,
) -> Result<BTreeMap<String, BTreeMap<u64, FundDailyQuotaUsageV1>>, FundError> {
    let mut grouped: BTreeMap<String, BTreeMap<u64, FundDailyQuotaUsageV1>> = definitions
        .keys()
        .map(|fund_id| (fund_id.clone(), BTreeMap::new()))
        .collect();
    for value in values {
        let usage = FundDailyQuotaUsageV1::from_parts(
            value.quota_day,
            value.used_subscription_amount,
            value.used_redemption_units,
            value.usage_hash,
        )?;
        let history = grouped.entry(value.fund_id).or_default();
        if history.insert(value.quota_day, usage).is_some() {
            return Err(non_canonical("duplicate fund quota usage day"));
        }
    }
    Ok(grouped)
}

fn decode_runtime(
    values: Vec<RuntimeDecodeDto>,
) -> Result<BTreeMap<String, FundRuntimeStateV1>, FundError> {
    let mut grouped = BTreeMap::new();
    for value in values {
        let runtime = FundRuntimeStateV1::from_parts(
            value.status,
            value.termination_id,
            value.termination_started_tick,
            value.termination_completed_tick,
            value.final_nav_snapshot_id,
            value.final_nav,
            value.runtime_hash,
        )?;
        if grouped.insert(value.fund_id, runtime).is_some() {
            return Err(non_canonical("duplicate fund runtime"));
        }
    }
    Ok(grouped)
}

fn decode_termination_records(
    values: Vec<TerminationRecordDecodeDto>,
) -> Result<BTreeMap<String, FundTerminationRecordV1>, FundError> {
    let mut records = BTreeMap::new();
    for value in values {
        let record = FundTerminationRecordV1::from_parts(
            value.record_id,
            value.fund_id,
            value.termination_id.clone(),
            value.started_tick,
            value.completed_tick,
            value.final_nav_snapshot_id,
            value.certified_game_day,
            Price::from_raw(value.final_nav).map_err(FundError::from)?,
            value.source_version,
            value.record_hash,
        )?;
        if records.insert(value.termination_id, record).is_some() {
            return Err(non_canonical("duplicate fund termination record"));
        }
    }
    Ok(records)
}

fn decode_records(values: Vec<FundRecordDecodeDto>) -> Result<Vec<FundRecordV1>, FundError> {
    values
        .into_iter()
        .map(|value| {
            FundRecordV1::from_parts(
                value.record_sequence,
                value.record_id,
                value.fund_id,
                value.order_id,
                value.recorded_tick,
                value.payload,
                value.previous_record_hash,
                value.payload_hash,
                value.record_hash,
            )
        })
        .collect()
}

fn non_canonical(diagnostic: impl Into<String>) -> FundError {
    FundError::new(
        FundErrorCodeV1::NonCanonicalJson,
        "fundBookJson",
        diagnostic,
    )
}
