//! 基金状态书的严格规范化 JSON 编解码。
//!
//! 文档只包含基金领域自己的定义、官方 NAV、订单、额度、生命周期、终止记录和只追加事件，
//! 不包含账本、游戏、UI、文件路径或 JNI 字段。解码先重建每个受检值，再验证所有哈希、
//! 交叉引用和不可变记录链，最后要求重新编码与输入逐字节相同。
//!
//! 最近修改：2026-12-08 23:55:00 +08:00

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};
use sxb_canonical::{decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind};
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
    let book = decode_fund_book_document(document)?;
    if encode_fund_book(&book)? != source {
        return Err(non_canonical(
            "fund book JSON is not in the canonical byte form",
        ));
    }
    Ok(book)
}

/// 把基金状态书编码为版本化二进制快照。
pub fn encode_fund_book_binary(book: &FundBookV1) -> Result<Vec<u8>, FundError> {
    book.validate()?;
    let (definitions, snapshots, orders, quota_usage, runtime, termination_records, records) =
        book.internal_parts();
    let document = FundBookBinaryDto::from(FundBookDecodeDto {
        schema_version: book.schema_version(),
        definitions: definitions.values().map(definition_to_decode_dto).collect(),
        snapshots: snapshots
            .values()
            .flat_map(|history| history.values())
            .map(snapshot_to_decode_dto)
            .collect(),
        orders: orders.values().map(order_to_decode_dto).collect(),
        quota_usage: quota_usage
            .iter()
            .flat_map(|(fund_id, history)| {
                history.values().map(move |usage| QuotaUsageDecodeDto {
                    fund_id: fund_id.clone(),
                    quota_day: usage.quota_day(),
                    used_subscription_amount: usage.used_subscription_amount().minor_units(),
                    used_redemption_units: usage.used_redemption_units(),
                    usage_hash: usage.usage_hash().to_owned(),
                })
            })
            .collect(),
        runtime: runtime
            .iter()
            .map(|(fund_id, runtime)| RuntimeDecodeDto {
                fund_id: fund_id.clone(),
                status: runtime.status(),
                termination_id: runtime.termination_id().map(str::to_owned),
                termination_started_tick: runtime.termination_started_tick(),
                termination_completed_tick: runtime.termination_completed_tick(),
                final_nav_snapshot_id: runtime.final_nav_snapshot_id().map(str::to_owned),
                final_nav: runtime.final_nav().map(Price::raw),
                runtime_hash: runtime.runtime_hash().to_owned(),
            })
            .collect(),
        termination_records: termination_records
            .values()
            .map(termination_record_to_decode_dto)
            .collect(),
        records: records.iter().map(fund_record_to_decode_dto).collect(),
        next_submission_sequence: book.next_submission_sequence(),
        next_record_sequence: book.next_record_sequence(),
        state_hash: book.state_hash().to_owned(),
    });
    encode_binary_snapshot(
        BinarySnapshotKind::FundBook,
        &document,
        FundBookV1::state_json_max_bytes(),
    )
    .map_err(|failure| {
        FundError::new(
            FundErrorCodeV1::CanonicalEncoding,
            "fundBook",
            format!("fund book binary encoding failed: {failure}"),
        )
    })
}

/// 严格解码版本化二进制基金状态书并复核全部身份、引用链与状态哈希。
pub fn decode_fund_book_binary(source: &[u8]) -> Result<FundBookV1, FundError> {
    let document: FundBookBinaryDto = decode_binary_snapshot(
        BinarySnapshotKind::FundBook,
        source,
        FundBookV1::state_json_max_bytes(),
    )
    .map_err(|failure| {
        FundError::new(
            FundErrorCodeV1::InvalidState,
            "fundBook",
            format!("fund book binary decoding failed: {failure}"),
        )
    })?;
    decode_fund_book_document(document.into_decode_dto())
}

fn decode_fund_book_document(document: FundBookDecodeDto) -> Result<FundBookV1, FundError> {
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
    FundBookV1::from_validated_parts(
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
    )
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

#[derive(Deserialize, Serialize)]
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

#[derive(Deserialize, Serialize)]
struct FundBookBinaryDto {
    schema_version: u32,
    definitions: Vec<DefinitionDecodeDto>,
    snapshots: Vec<NavSnapshotBinaryDto>,
    orders: Vec<FundOrderDecodeDto>,
    quota_usage: Vec<QuotaUsageDecodeDto>,
    runtime: Vec<RuntimeDecodeDto>,
    termination_records: Vec<TerminationRecordDecodeDto>,
    records: Vec<FundRecordBinaryDto>,
    next_submission_sequence: u64,
    next_record_sequence: u64,
    state_hash: String,
}

impl From<FundBookDecodeDto> for FundBookBinaryDto {
    fn from(value: FundBookDecodeDto) -> Self {
        Self {
            schema_version: value.schema_version,
            definitions: value.definitions,
            snapshots: value.snapshots.into_iter().map(Into::into).collect(),
            orders: value.orders,
            quota_usage: value.quota_usage,
            runtime: value.runtime,
            termination_records: value.termination_records,
            records: value.records.into_iter().map(Into::into).collect(),
            next_submission_sequence: value.next_submission_sequence,
            next_record_sequence: value.next_record_sequence,
            state_hash: value.state_hash,
        }
    }
}

impl FundBookBinaryDto {
    fn into_decode_dto(self) -> FundBookDecodeDto {
        FundBookDecodeDto {
            schema_version: self.schema_version,
            definitions: self.definitions,
            snapshots: self.snapshots.into_iter().map(Into::into).collect(),
            orders: self.orders,
            quota_usage: self.quota_usage,
            runtime: self.runtime,
            termination_records: self.termination_records,
            records: self.records.into_iter().map(Into::into).collect(),
            next_submission_sequence: self.next_submission_sequence,
            next_record_sequence: self.next_record_sequence,
            state_hash: self.state_hash,
        }
    }
}

#[derive(Deserialize, Serialize)]
struct NavSnapshotBinaryDto {
    snapshot_id: String,
    fund_id: String,
    nav_cutoff_tick: i64,
    game_day: u64,
    published_tick: i64,
    nav: i64,
    source: FundNavSourceBinaryDto,
    source_version: String,
    snapshot_hash: String,
}

impl From<NavSnapshotDecodeDto> for NavSnapshotBinaryDto {
    fn from(value: NavSnapshotDecodeDto) -> Self {
        Self {
            snapshot_id: value.snapshot_id,
            fund_id: value.fund_id,
            nav_cutoff_tick: value.nav_cutoff_tick,
            game_day: value.game_day,
            published_tick: value.published_tick,
            nav: value.nav,
            source: value.source.into(),
            source_version: value.source_version,
            snapshot_hash: value.snapshot_hash,
        }
    }
}

impl From<NavSnapshotBinaryDto> for NavSnapshotDecodeDto {
    fn from(value: NavSnapshotBinaryDto) -> Self {
        Self {
            snapshot_id: value.snapshot_id,
            fund_id: value.fund_id,
            nav_cutoff_tick: value.nav_cutoff_tick,
            game_day: value.game_day,
            published_tick: value.published_tick,
            nav: value.nav,
            source: value.source.into(),
            source_version: value.source_version,
            snapshot_hash: value.snapshot_hash,
        }
    }
}

#[derive(Deserialize, Serialize)]
struct FundRecordBinaryDto {
    record_sequence: u64,
    record_id: String,
    fund_id: Option<String>,
    order_id: Option<String>,
    recorded_tick: i64,
    payload: FundRecordPayloadBinaryDto,
    previous_record_hash: String,
    payload_hash: String,
    record_hash: String,
}

impl From<FundRecordDecodeDto> for FundRecordBinaryDto {
    fn from(value: FundRecordDecodeDto) -> Self {
        Self {
            record_sequence: value.record_sequence,
            record_id: value.record_id,
            fund_id: value.fund_id,
            order_id: value.order_id,
            recorded_tick: value.recorded_tick,
            payload: value.payload.into(),
            previous_record_hash: value.previous_record_hash,
            payload_hash: value.payload_hash,
            record_hash: value.record_hash,
        }
    }
}

impl From<FundRecordBinaryDto> for FundRecordDecodeDto {
    fn from(value: FundRecordBinaryDto) -> Self {
        Self {
            record_sequence: value.record_sequence,
            record_id: value.record_id,
            fund_id: value.fund_id,
            order_id: value.order_id,
            recorded_tick: value.recorded_tick,
            payload: value.payload.into(),
            previous_record_hash: value.previous_record_hash,
            payload_hash: value.payload_hash,
            record_hash: value.record_hash,
        }
    }
}

#[derive(Deserialize, Serialize)]
enum FundNavSourceBinaryDto {
    CompositeIndexClose {
        index_id: String,
        certified_snapshot_id: String,
    },
    MoneyMarketValuation {
        policy_id: String,
        valuation_id: String,
    },
    TerminationMedian {
        termination_id: String,
        record_series_id: String,
        record_version: u32,
    },
}

impl From<FundNavSourceV1> for FundNavSourceBinaryDto {
    fn from(value: FundNavSourceV1) -> Self {
        match value {
            FundNavSourceV1::CompositeIndexClose {
                index_id,
                certified_snapshot_id,
            } => Self::CompositeIndexClose {
                index_id,
                certified_snapshot_id,
            },
            FundNavSourceV1::MoneyMarketValuation {
                policy_id,
                valuation_id,
            } => Self::MoneyMarketValuation {
                policy_id,
                valuation_id,
            },
            FundNavSourceV1::TerminationMedian {
                termination_id,
                record_series_id,
                record_version,
            } => Self::TerminationMedian {
                termination_id,
                record_series_id,
                record_version,
            },
        }
    }
}

impl From<FundNavSourceBinaryDto> for FundNavSourceV1 {
    fn from(value: FundNavSourceBinaryDto) -> Self {
        match value {
            FundNavSourceBinaryDto::CompositeIndexClose {
                index_id,
                certified_snapshot_id,
            } => Self::CompositeIndexClose {
                index_id,
                certified_snapshot_id,
            },
            FundNavSourceBinaryDto::MoneyMarketValuation {
                policy_id,
                valuation_id,
            } => Self::MoneyMarketValuation {
                policy_id,
                valuation_id,
            },
            FundNavSourceBinaryDto::TerminationMedian {
                termination_id,
                record_series_id,
                record_version,
            } => Self::TerminationMedian {
                termination_id,
                record_series_id,
                record_version,
            },
        }
    }
}

#[derive(Deserialize, Serialize)]
enum FundRecordPayloadBinaryDto {
    FundRegistered {
        definition_hash: String,
    },
    NavPublished {
        snapshot_id: String,
        snapshot_hash: String,
    },
    OrderSubmitted {
        client_request_id: String,
        requested_amount_minor_units: Option<i64>,
        requested_units: Option<i64>,
    },
    OrderAcceptedFromQueue {
        nav_cutoff_tick: i64,
    },
    OrderCarried {
        previous_cutoff_tick: i64,
        next_cutoff_tick: i64,
    },
    OrderNavPending {
        nav_cutoff_tick: i64,
    },
    OrderConfirmed {
        nav_snapshot_id: String,
        confirmed_nav_raw: i64,
        confirmed_units: i64,
        gross_cashflow_minor_units: i64,
        fee_minor_units: i64,
        net_cashflow_minor_units: i64,
    },
    OrderRejected {
        reason_code: String,
    },
    OrderSettlementPrepared {
        intent_hash: String,
    },
    OrderSettled {
        ledger_transaction_id: String,
    },
    OrderCancelled {
        reason_code: String,
    },
    TerminationStarted {
        termination_id: String,
    },
    TerminationCompleted {
        termination_id: String,
        final_nav_snapshot_id: String,
        termination_record_hash: String,
    },
}

impl From<FundRecordPayloadV1> for FundRecordPayloadBinaryDto {
    fn from(value: FundRecordPayloadV1) -> Self {
        match value {
            FundRecordPayloadV1::FundRegistered { definition_hash } => {
                Self::FundRegistered { definition_hash }
            }
            FundRecordPayloadV1::NavPublished {
                snapshot_id,
                snapshot_hash,
            } => Self::NavPublished {
                snapshot_id,
                snapshot_hash,
            },
            FundRecordPayloadV1::OrderSubmitted {
                client_request_id,
                requested_amount_minor_units,
                requested_units,
            } => Self::OrderSubmitted {
                client_request_id,
                requested_amount_minor_units,
                requested_units,
            },
            FundRecordPayloadV1::OrderAcceptedFromQueue { nav_cutoff_tick } => {
                Self::OrderAcceptedFromQueue { nav_cutoff_tick }
            }
            FundRecordPayloadV1::OrderCarried {
                previous_cutoff_tick,
                next_cutoff_tick,
            } => Self::OrderCarried {
                previous_cutoff_tick,
                next_cutoff_tick,
            },
            FundRecordPayloadV1::OrderNavPending { nav_cutoff_tick } => {
                Self::OrderNavPending { nav_cutoff_tick }
            }
            FundRecordPayloadV1::OrderConfirmed {
                nav_snapshot_id,
                confirmed_nav_raw,
                confirmed_units,
                gross_cashflow_minor_units,
                fee_minor_units,
                net_cashflow_minor_units,
            } => Self::OrderConfirmed {
                nav_snapshot_id,
                confirmed_nav_raw,
                confirmed_units,
                gross_cashflow_minor_units,
                fee_minor_units,
                net_cashflow_minor_units,
            },
            FundRecordPayloadV1::OrderRejected { reason_code } => {
                Self::OrderRejected { reason_code }
            }
            FundRecordPayloadV1::OrderSettlementPrepared { intent_hash } => {
                Self::OrderSettlementPrepared { intent_hash }
            }
            FundRecordPayloadV1::OrderSettled {
                ledger_transaction_id,
            } => Self::OrderSettled {
                ledger_transaction_id,
            },
            FundRecordPayloadV1::OrderCancelled { reason_code } => {
                Self::OrderCancelled { reason_code }
            }
            FundRecordPayloadV1::TerminationStarted { termination_id } => {
                Self::TerminationStarted { termination_id }
            }
            FundRecordPayloadV1::TerminationCompleted {
                termination_id,
                final_nav_snapshot_id,
                termination_record_hash,
            } => Self::TerminationCompleted {
                termination_id,
                final_nav_snapshot_id,
                termination_record_hash,
            },
        }
    }
}

impl From<FundRecordPayloadBinaryDto> for FundRecordPayloadV1 {
    fn from(value: FundRecordPayloadBinaryDto) -> Self {
        match value {
            FundRecordPayloadBinaryDto::FundRegistered { definition_hash } => {
                Self::FundRegistered { definition_hash }
            }
            FundRecordPayloadBinaryDto::NavPublished {
                snapshot_id,
                snapshot_hash,
            } => Self::NavPublished {
                snapshot_id,
                snapshot_hash,
            },
            FundRecordPayloadBinaryDto::OrderSubmitted {
                client_request_id,
                requested_amount_minor_units,
                requested_units,
            } => Self::OrderSubmitted {
                client_request_id,
                requested_amount_minor_units,
                requested_units,
            },
            FundRecordPayloadBinaryDto::OrderAcceptedFromQueue { nav_cutoff_tick } => {
                Self::OrderAcceptedFromQueue { nav_cutoff_tick }
            }
            FundRecordPayloadBinaryDto::OrderCarried {
                previous_cutoff_tick,
                next_cutoff_tick,
            } => Self::OrderCarried {
                previous_cutoff_tick,
                next_cutoff_tick,
            },
            FundRecordPayloadBinaryDto::OrderNavPending { nav_cutoff_tick } => {
                Self::OrderNavPending { nav_cutoff_tick }
            }
            FundRecordPayloadBinaryDto::OrderConfirmed {
                nav_snapshot_id,
                confirmed_nav_raw,
                confirmed_units,
                gross_cashflow_minor_units,
                fee_minor_units,
                net_cashflow_minor_units,
            } => Self::OrderConfirmed {
                nav_snapshot_id,
                confirmed_nav_raw,
                confirmed_units,
                gross_cashflow_minor_units,
                fee_minor_units,
                net_cashflow_minor_units,
            },
            FundRecordPayloadBinaryDto::OrderRejected { reason_code } => {
                Self::OrderRejected { reason_code }
            }
            FundRecordPayloadBinaryDto::OrderSettlementPrepared { intent_hash } => {
                Self::OrderSettlementPrepared { intent_hash }
            }
            FundRecordPayloadBinaryDto::OrderSettled {
                ledger_transaction_id,
            } => Self::OrderSettled {
                ledger_transaction_id,
            },
            FundRecordPayloadBinaryDto::OrderCancelled { reason_code } => {
                Self::OrderCancelled { reason_code }
            }
            FundRecordPayloadBinaryDto::TerminationStarted { termination_id } => {
                Self::TerminationStarted { termination_id }
            }
            FundRecordPayloadBinaryDto::TerminationCompleted {
                termination_id,
                final_nav_snapshot_id,
                termination_record_hash,
            } => Self::TerminationCompleted {
                termination_id,
                final_nav_snapshot_id,
                termination_record_hash,
            },
        }
    }
}

#[derive(Deserialize, Serialize)]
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

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FeePolicyDecodeDto {
    management_fee_ppm_per_day: i64,
    subscription_fee_ppm: i64,
    redemption_fee_ppm: i64,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CalendarPolicyDecodeDto {
    ticks_per_day: i64,
    window_interval_ticks: i64,
    submission_cutoff_offset_ticks: i64,
    confirmation_delay_ticks: i64,
    settlement_delay_ticks: i64,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct QuotaPolicyDecodeDto {
    daily_subscription_amount: i64,
    daily_redemption_units: i64,
}

#[derive(Deserialize, Serialize)]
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

#[derive(Deserialize, Serialize)]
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

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct QuotaUsageDecodeDto {
    fund_id: String,
    quota_day: u64,
    used_subscription_amount: i64,
    used_redemption_units: i64,
    usage_hash: String,
}

#[derive(Deserialize, Serialize)]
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

#[derive(Deserialize, Serialize)]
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

#[derive(Deserialize, Serialize)]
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

fn definition_to_decode_dto(value: &FundDefinitionV1) -> DefinitionDecodeDto {
    let fee = value.fee_policy();
    let calendar = value.calendar_policy();
    let quota = value.quota_policy();
    DefinitionDecodeDto {
        schema_version: FUND_SCHEMA_VERSION,
        fund_id: value.fund_id().to_owned(),
        fund_kind: value.fund_kind(),
        underlying: value.underlying().clone(),
        display_name_key: value.display_name_key().to_owned(),
        base_currency: value.base_currency().to_owned(),
        nav_policy_id: value.nav_policy_id().to_owned(),
        subscription_policy_id: value.subscription_policy_id().to_owned(),
        redemption_policy_id: value.redemption_policy_id().to_owned(),
        termination_policy_id: value.termination_policy_id().to_owned(),
        fee_policy: FeePolicyDecodeDto {
            management_fee_ppm_per_day: fee.management_fee_ppm_per_day(),
            subscription_fee_ppm: fee.subscription_fee_ppm(),
            redemption_fee_ppm: fee.redemption_fee_ppm(),
        },
        calendar_policy: CalendarPolicyDecodeDto {
            ticks_per_day: calendar.ticks_per_day(),
            window_interval_ticks: calendar.window_interval_ticks(),
            submission_cutoff_offset_ticks: calendar.submission_cutoff_offset_ticks(),
            confirmation_delay_ticks: calendar.confirmation_delay_ticks(),
            settlement_delay_ticks: calendar.settlement_delay_ticks(),
        },
        quota_policy: QuotaPolicyDecodeDto {
            daily_subscription_amount: quota.daily_subscription_amount().minor_units(),
            daily_redemption_units: quota.daily_redemption_units(),
        },
        definition_hash: value.definition_hash().to_owned(),
    }
}

fn snapshot_to_decode_dto(value: &OfficialNavSnapshotV1) -> NavSnapshotDecodeDto {
    NavSnapshotDecodeDto {
        snapshot_id: value.snapshot_id().to_owned(),
        fund_id: value.fund_id().to_owned(),
        nav_cutoff_tick: value.nav_cutoff_tick(),
        game_day: value.game_day(),
        published_tick: value.published_tick(),
        nav: value.nav().raw(),
        source: value.source().clone(),
        source_version: value.source_version().to_owned(),
        snapshot_hash: value.snapshot_hash().to_owned(),
    }
}

fn order_to_decode_dto(value: &FundOrderV1) -> FundOrderDecodeDto {
    FundOrderDecodeDto {
        schema_version: FUND_SCHEMA_VERSION,
        order_id: value.order_id().to_owned(),
        client_request_id: value.client_request_id().to_owned(),
        account_id: value.account_id().to_owned(),
        fund_id: value.fund_id().to_owned(),
        side: value.side(),
        requested_amount: value.requested_amount().map(Money::minor_units),
        requested_units: value.requested_units().map(|units| units.units()),
        accepted_amount: value.accepted_amount().map(Money::minor_units),
        accepted_units: value.accepted_units().map(|units| units.units()),
        queued_amount: value.queued_amount().map(Money::minor_units),
        queued_units: value.queued_units().map(|units| units.units()),
        submitted_tick: value.submitted_tick(),
        submission_sequence: value.submission_sequence(),
        nav_cutoff_tick: value.nav_cutoff_tick(),
        confirmation_tick: value.confirmation_tick(),
        settlement_tick: value.settlement_tick(),
        quota_day: value.quota_day(),
        confirmed_nav: value.confirmed_nav().map(Price::raw),
        nav_snapshot_id: value.nav_snapshot_id().map(str::to_owned),
        confirmation_processed_tick: value.confirmation_processed_tick(),
        confirmed_units: value.confirmed_units().map(|units| units.units()),
        gross_cashflow: value.gross_cashflow().map(Money::minor_units),
        net_cashflow: value.net_cashflow().map(Money::minor_units),
        subscription_fee: value.subscription_fee().map(Money::minor_units),
        redemption_fee: value.redemption_fee().map(Money::minor_units),
        queue_position: value.queue_position(),
        settlement_prepared_tick: value.settlement_prepared_tick(),
        settled_tick: value.settled_tick(),
        ledger_transaction_id: value.ledger_transaction_id().map(str::to_owned),
        reason_code: value.reason_code().map(str::to_owned),
        status: value.status(),
        order_hash: value.order_hash().to_owned(),
    }
}

fn termination_record_to_decode_dto(value: &FundTerminationRecordV1) -> TerminationRecordDecodeDto {
    TerminationRecordDecodeDto {
        record_id: value.record_id().to_owned(),
        fund_id: value.fund_id().to_owned(),
        termination_id: value.termination_id().to_owned(),
        started_tick: value.started_tick(),
        completed_tick: value.completed_tick(),
        final_nav_snapshot_id: value.final_nav_snapshot_id().to_owned(),
        certified_game_day: value.certified_game_day(),
        final_nav: value.final_nav().raw(),
        source_version: value.source_version().to_owned(),
        record_hash: value.record_hash().to_owned(),
    }
}

fn fund_record_to_decode_dto(value: &FundRecordV1) -> FundRecordDecodeDto {
    FundRecordDecodeDto {
        record_sequence: value.record_sequence(),
        record_id: value.record_id().to_owned(),
        fund_id: value.fund_id().map(str::to_owned),
        order_id: value.order_id().map(str::to_owned),
        recorded_tick: value.recorded_tick(),
        payload: value.payload().clone(),
        previous_record_hash: value.previous_record_hash().to_owned(),
        payload_hash: value.payload_hash().to_owned(),
        record_hash: value.record_hash().to_owned(),
    }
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
