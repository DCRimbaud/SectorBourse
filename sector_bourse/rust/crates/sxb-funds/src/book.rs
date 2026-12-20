//! 基金定义注册、官方 NAV、申赎窗口、额度队列、终止和事件链状态机。
//!
//! 每个公开写操作先在候选副本上完成全部校验，再一次性替换当前状态；失败不会留下部分
//! 额度、订单状态、NAV 或事件记录。订单确认只固化外部发布的 NAV，结算只产生账本意图，
//! 账本交易身份必须由外部在真实提交后回报。
//!
//! 最近修改：2026-12-20

use std::collections::{BTreeMap, BTreeSet};

use serde::{Deserialize, Serialize};
use sxb_math::mul_div_floor;
use sxb_types::{Money, Price, Quantity};

use crate::model::{
    arithmetic, canonical_writer, hash_long, hash_optional_long, hash_optional_text, hash_text,
    hash_unsigned, hash_unsigned_u64, require_hash, require_identifier, require_non_negative_tick,
    FundDefinitionV1, FundNavSourceV1, FundRuntimeStateV1, FundTerminationRecordV1,
    FundTerminationStatusV1, OfficialNavSnapshotV1, FUND_SCHEMA_VERSION, ZERO_HASH,
};
use crate::order::{
    FundDailyQuotaUsageV1, FundOrderRequestV1, FundOrderSideV1, FundOrderStatusV1, FundOrderV1,
    FundSettlementIntentV1,
};
use crate::{FundError, FundErrorCodeV1};

const MAX_FUNDS: usize = 2;
const MAX_NAV_SNAPSHOTS_PER_FUND: usize = 8_192;
const MAX_ORDERS: usize = 100_000;
const MAX_RECORDS: usize = 250_000;
const STATE_JSON_MAX_BYTES: usize = 32 * 1024 * 1024;

type FundBookParts<'a> = (
    &'a BTreeMap<String, FundDefinitionV1>,
    &'a BTreeMap<String, BTreeMap<i64, OfficialNavSnapshotV1>>,
    &'a BTreeMap<String, FundOrderV1>,
    &'a BTreeMap<String, BTreeMap<u64, FundDailyQuotaUsageV1>>,
    &'a BTreeMap<String, FundRuntimeStateV1>,
    &'a BTreeMap<String, FundTerminationRecordV1>,
    &'a [FundRecordV1],
);

/// 领域写操作是否首次应用或幂等重放。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum FundMutationOutcomeV1 {
    /// 首次应用并追加事件。
    Applied,
    /// 相同业务身份和载荷已存在，未追加事件。
    Replayed,
}

/// 基金注册、NAV 发布或生命周期的结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum FundMutationV1<T> {
    /// 首次应用。
    Applied(T),
    /// 幂等重放，返回当前值。
    Replayed(T),
}

impl<T> FundMutationV1<T> {
    /// 返回结果载荷。
    #[must_use]
    pub fn value(&self) -> &T {
        match self {
            Self::Applied(value) | Self::Replayed(value) => value,
        }
    }

    /// 返回操作结果类别。
    #[must_use]
    pub const fn outcome(&self) -> FundMutationOutcomeV1 {
        match self {
            Self::Applied(_) => FundMutationOutcomeV1::Applied,
            Self::Replayed(_) => FundMutationOutcomeV1::Replayed,
        }
    }

    /// 消费结果并返回值。
    #[must_use]
    pub fn into_value(self) -> T {
        match self {
            Self::Applied(value) | Self::Replayed(value) => value,
        }
    }
}

/// 新订单提交结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FundOrderMutationV1 {
    order: FundOrderV1,
    outcome: FundMutationOutcomeV1,
}

impl FundOrderMutationV1 {
    /// 返回订单当前状态。
    #[must_use]
    pub const fn order(&self) -> &FundOrderV1 {
        &self.order
    }

    /// 返回操作结果类别。
    #[must_use]
    pub const fn outcome(&self) -> FundMutationOutcomeV1 {
        self.outcome
    }

    /// 消费结果并返回订单。
    #[must_use]
    pub fn into_order(self) -> FundOrderV1 {
        self.order
    }
}

/// 一个窗口确认批量结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FundWindowConfirmationV1 {
    nav_snapshot_id: String,
    confirmed_order_ids: Vec<String>,
    carried_order_ids: Vec<String>,
    rejected_order_ids: Vec<String>,
}

impl FundWindowConfirmationV1 {
    /// 返回使用的官方 NAV 快照身份。
    #[must_use]
    pub fn nav_snapshot_id(&self) -> &str {
        &self.nav_snapshot_id
    }

    /// 返回首次确认的订单身份。
    #[must_use]
    pub fn confirmed_order_ids(&self) -> &[String] {
        &self.confirmed_order_ids
    }

    /// 返回因额度不足继续排队的订单身份。
    #[must_use]
    pub fn carried_order_ids(&self) -> &[String] {
        &self.carried_order_ids
    }

    /// 返回确认时因经济结果无效被拒绝的订单身份。
    #[must_use]
    pub fn rejected_order_ids(&self) -> &[String] {
        &self.rejected_order_ids
    }
}

/// 结算意图准备结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FundSettlementPreparationV1 {
    intent: FundSettlementIntentV1,
    outcome: FundMutationOutcomeV1,
}

impl FundSettlementPreparationV1 {
    /// 返回账本结算意图。
    #[must_use]
    pub const fn intent(&self) -> &FundSettlementIntentV1 {
        &self.intent
    }

    /// 返回操作结果类别。
    #[must_use]
    pub const fn outcome(&self) -> FundMutationOutcomeV1 {
        self.outcome
    }

    /// 返回意图身份。
    #[must_use]
    pub fn intent_id(&self) -> &str {
        self.intent.intent_id()
    }
}

/// 生命周期状态变更结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FundRuntimeMutationV1 {
    runtime: FundRuntimeStateV1,
    outcome: FundMutationOutcomeV1,
}

impl FundRuntimeMutationV1 {
    /// 返回生命周期状态。
    #[must_use]
    pub const fn runtime(&self) -> &FundRuntimeStateV1 {
        &self.runtime
    }

    /// 返回操作结果类别。
    #[must_use]
    pub const fn outcome(&self) -> FundMutationOutcomeV1 {
        self.outcome
    }
}

/// 终止完成结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FundTerminationMutationV1 {
    record: FundTerminationRecordV1,
    outcome: FundMutationOutcomeV1,
}

impl FundTerminationMutationV1 {
    /// 返回不可变终止记录。
    #[must_use]
    pub const fn record(&self) -> &FundTerminationRecordV1 {
        &self.record
    }

    /// 返回操作结果类别。
    #[must_use]
    pub const fn outcome(&self) -> FundMutationOutcomeV1 {
        self.outcome
    }
}

/// 基金领域事件载荷。
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(
    tag = "kind",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase"
)]
pub enum FundRecordPayloadV1 {
    /// 基金定义首次注册。
    FundRegistered {
        /// 定义规范哈希。
        definition_hash: String,
    },
    /// 官方 NAV 首次发布。
    NavPublished {
        /// NAV 快照身份。
        snapshot_id: String,
        /// NAV 快照规范哈希。
        snapshot_hash: String,
    },
    /// 基金订单首次提交。
    OrderSubmitted {
        /// 客户端幂等请求身份。
        client_request_id: String,
        /// 提交金额。
        requested_amount_minor_units: Option<i64>,
        /// 提交份额。
        requested_units: Option<i64>,
    },
    /// 排队订单在后续窗口获得额度。
    OrderAcceptedFromQueue {
        /// 接受的 NAV 截止 tick。
        nav_cutoff_tick: i64,
    },
    /// 额度仍不足，订单转到下一窗口。
    OrderCarried {
        /// 原 NAV 截止 tick。
        previous_cutoff_tick: i64,
        /// 新 NAV 截止 tick。
        next_cutoff_tick: i64,
    },
    /// 截止后仍缺少官方 NAV，订单进入等待。
    OrderNavPending {
        /// 等待 NAV 的截止 tick。
        nav_cutoff_tick: i64,
    },
    /// 订单按固定 NAV 确认。
    OrderConfirmed {
        /// 官方 NAV 快照身份。
        nav_snapshot_id: String,
        /// 官方 NAV 原始值。
        confirmed_nav_raw: i64,
        /// 确认份额。
        confirmed_units: i64,
        /// 毛现金流。
        gross_cashflow_minor_units: i64,
        /// 费用。
        fee_minor_units: i64,
        /// 净现金流。
        net_cashflow_minor_units: i64,
    },
    /// 订单因确认后无法形成有效经济结果而拒绝。
    OrderRejected {
        /// 稳定原因。
        reason_code: String,
    },
    /// 已生成账本结算意图。
    OrderSettlementPrepared {
        /// 结算意图规范哈希。
        intent_hash: String,
    },
    /// 外部账本提交已回报。
    OrderSettled {
        /// 外部账本交易身份。
        ledger_transaction_id: String,
    },
    /// 订单在确认前取消。
    OrderCancelled {
        /// 稳定原因。
        reason_code: String,
    },
    /// 基金开始终止。
    TerminationStarted {
        /// 终止业务身份。
        termination_id: String,
    },
    /// 基金终止完成并记录最终认证 NAV。
    TerminationCompleted {
        /// 终止业务身份。
        termination_id: String,
        /// 最终 NAV 快照身份。
        final_nav_snapshot_id: String,
        /// 不可变终止记录哈希。
        termination_record_hash: String,
    },
}

impl FundRecordPayloadV1 {
    /// 返回稳定载荷类型。
    #[must_use]
    pub const fn persisted_kind(&self) -> &'static str {
        match self {
            Self::FundRegistered { .. } => "FUND_REGISTERED",
            Self::NavPublished { .. } => "NAV_PUBLISHED",
            Self::OrderSubmitted { .. } => "ORDER_SUBMITTED",
            Self::OrderAcceptedFromQueue { .. } => "ORDER_ACCEPTED_FROM_QUEUE",
            Self::OrderCarried { .. } => "ORDER_CARRIED",
            Self::OrderNavPending { .. } => "ORDER_NAV_PENDING",
            Self::OrderConfirmed { .. } => "ORDER_CONFIRMED",
            Self::OrderRejected { .. } => "ORDER_REJECTED",
            Self::OrderSettlementPrepared { .. } => "ORDER_SETTLEMENT_PREPARED",
            Self::OrderSettled { .. } => "ORDER_SETTLED",
            Self::OrderCancelled { .. } => "ORDER_CANCELLED",
            Self::TerminationStarted { .. } => "TERMINATION_STARTED",
            Self::TerminationCompleted { .. } => "TERMINATION_COMPLETED",
        }
    }

    fn validate(&self) -> Result<(), FundError> {
        match self {
            Self::FundRegistered { definition_hash } => {
                require_hash(definition_hash.clone(), "record.definitionHash")?;
            }
            Self::NavPublished {
                snapshot_id,
                snapshot_hash,
            } => {
                require_identifier(snapshot_id.clone(), "record.snapshotId", 160)?;
                require_hash(snapshot_hash.clone(), "record.snapshotHash")?;
            }
            Self::OrderSubmitted {
                client_request_id,
                requested_amount_minor_units,
                requested_units,
            } => {
                require_identifier(client_request_id.clone(), "record.clientRequestId", 128)?;
                if requested_amount_minor_units.is_some() == requested_units.is_some()
                    || requested_amount_minor_units.is_some_and(|value| value <= 0)
                    || requested_units.is_some_and(|value| value <= 0)
                {
                    return Err(invalid_record(
                        "submitted request must contain exactly one positive amount or unit quantity",
                    ));
                }
            }
            Self::OrderAcceptedFromQueue { nav_cutoff_tick }
            | Self::OrderNavPending { nav_cutoff_tick } => {
                require_non_negative_tick(*nav_cutoff_tick, "record.navCutoffTick")?;
            }
            Self::OrderCarried {
                previous_cutoff_tick,
                next_cutoff_tick,
            } => {
                require_non_negative_tick(*previous_cutoff_tick, "record.previousCutoffTick")?;
                require_non_negative_tick(*next_cutoff_tick, "record.nextCutoffTick")?;
                if next_cutoff_tick <= previous_cutoff_tick {
                    return Err(invalid_record(
                        "carried order must move strictly forward to a later cutoff",
                    ));
                }
            }
            Self::OrderConfirmed {
                nav_snapshot_id,
                confirmed_nav_raw,
                confirmed_units,
                gross_cashflow_minor_units,
                fee_minor_units,
                net_cashflow_minor_units,
            } => {
                require_identifier(nav_snapshot_id.clone(), "record.navSnapshotId", 160)?;
                Price::from_raw(*confirmed_nav_raw)?;
                Quantity::from_units(*confirmed_units)?;
                if *confirmed_units <= 0
                    || *gross_cashflow_minor_units <= 0
                    || *fee_minor_units < 0
                    || *net_cashflow_minor_units < 0
                {
                    return Err(invalid_record(
                        "confirmed amounts are outside their valid range",
                    ));
                }
            }
            Self::OrderRejected { reason_code } | Self::OrderCancelled { reason_code } => {
                require_identifier(reason_code.clone(), "record.reasonCode", 96)?;
            }
            Self::OrderSettlementPrepared { intent_hash } => {
                require_hash(intent_hash.clone(), "record.intentHash")?;
            }
            Self::OrderSettled {
                ledger_transaction_id,
            } => {
                require_identifier(
                    ledger_transaction_id.clone(),
                    "record.ledgerTransactionId",
                    160,
                )?;
            }
            Self::TerminationStarted { termination_id } => {
                require_identifier(termination_id.clone(), "record.terminationId", 128)?;
            }
            Self::TerminationCompleted {
                termination_id,
                final_nav_snapshot_id,
                termination_record_hash,
            } => {
                require_identifier(termination_id.clone(), "record.terminationId", 128)?;
                require_identifier(
                    final_nav_snapshot_id.clone(),
                    "record.finalNavSnapshotId",
                    160,
                )?;
                require_hash(
                    termination_record_hash.clone(),
                    "record.terminationRecordHash",
                )?;
            }
        }
        Ok(())
    }

    fn compute_hash(&self) -> Result<String, FundError> {
        let mut writer = canonical_writer("SXB_FUND_RECORD_PAYLOAD_V1")?;
        hash_text(&mut writer, "kind", self.persisted_kind())?;
        match self {
            Self::FundRegistered { definition_hash } => {
                hash_text(&mut writer, "definitionHash", definition_hash)?;
            }
            Self::NavPublished {
                snapshot_id,
                snapshot_hash,
            } => {
                hash_text(&mut writer, "snapshotId", snapshot_id)?;
                hash_text(&mut writer, "snapshotHash", snapshot_hash)?;
            }
            Self::OrderSubmitted {
                client_request_id,
                requested_amount_minor_units,
                requested_units,
            } => {
                hash_text(&mut writer, "clientRequestId", client_request_id)?;
                hash_optional_long(
                    &mut writer,
                    "requestedAmountMinorUnits",
                    *requested_amount_minor_units,
                )?;
                hash_optional_long(&mut writer, "requestedUnits", *requested_units)?;
            }
            Self::OrderAcceptedFromQueue { nav_cutoff_tick }
            | Self::OrderNavPending { nav_cutoff_tick } => {
                hash_long(&mut writer, "navCutoffTick", *nav_cutoff_tick)?;
            }
            Self::OrderCarried {
                previous_cutoff_tick,
                next_cutoff_tick,
            } => {
                hash_long(&mut writer, "previousCutoffTick", *previous_cutoff_tick)?;
                hash_long(&mut writer, "nextCutoffTick", *next_cutoff_tick)?;
            }
            Self::OrderConfirmed {
                nav_snapshot_id,
                confirmed_nav_raw,
                confirmed_units,
                gross_cashflow_minor_units,
                fee_minor_units,
                net_cashflow_minor_units,
            } => {
                hash_text(&mut writer, "navSnapshotId", nav_snapshot_id)?;
                hash_long(&mut writer, "confirmedNavRaw", *confirmed_nav_raw)?;
                hash_long(&mut writer, "confirmedUnits", *confirmed_units)?;
                hash_long(
                    &mut writer,
                    "grossCashflowMinorUnits",
                    *gross_cashflow_minor_units,
                )?;
                hash_long(&mut writer, "feeMinorUnits", *fee_minor_units)?;
                hash_long(
                    &mut writer,
                    "netCashflowMinorUnits",
                    *net_cashflow_minor_units,
                )?;
            }
            Self::OrderRejected { reason_code } | Self::OrderCancelled { reason_code } => {
                hash_text(&mut writer, "reasonCode", reason_code)?;
            }
            Self::OrderSettlementPrepared { intent_hash } => {
                hash_text(&mut writer, "intentHash", intent_hash)?;
            }
            Self::OrderSettled {
                ledger_transaction_id,
            } => {
                hash_text(&mut writer, "ledgerTransactionId", ledger_transaction_id)?;
            }
            Self::TerminationStarted { termination_id } => {
                hash_text(&mut writer, "terminationId", termination_id)?;
            }
            Self::TerminationCompleted {
                termination_id,
                final_nav_snapshot_id,
                termination_record_hash,
            } => {
                hash_text(&mut writer, "terminationId", termination_id)?;
                hash_text(&mut writer, "finalNavSnapshotId", final_nav_snapshot_id)?;
                hash_text(
                    &mut writer,
                    "terminationRecordHash",
                    termination_record_hash,
                )?;
            }
        }
        Ok(writer.finish_hex())
    }
}

/// 不可变、只追加基金领域事件。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FundRecordV1 {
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

impl FundRecordV1 {
    /// 返回记录序号。
    #[must_use]
    pub const fn record_sequence(&self) -> u64 {
        self.record_sequence
    }

    /// 返回记录身份。
    #[must_use]
    pub fn record_id(&self) -> &str {
        &self.record_id
    }

    /// 返回基金身份。
    #[must_use]
    pub fn fund_id(&self) -> Option<&str> {
        self.fund_id.as_deref()
    }

    /// 返回订单身份。
    #[must_use]
    pub fn order_id(&self) -> Option<&str> {
        self.order_id.as_deref()
    }

    /// 返回记录 tick。
    #[must_use]
    pub const fn recorded_tick(&self) -> i64 {
        self.recorded_tick
    }

    /// 返回事件载荷。
    #[must_use]
    pub const fn payload(&self) -> &FundRecordPayloadV1 {
        &self.payload
    }

    /// 返回前一条记录哈希。
    #[must_use]
    pub fn previous_record_hash(&self) -> &str {
        &self.previous_record_hash
    }

    /// 返回载荷规范哈希。
    #[must_use]
    pub fn payload_hash(&self) -> &str {
        &self.payload_hash
    }

    /// 返回记录规范哈希。
    #[must_use]
    pub fn record_hash(&self) -> &str {
        &self.record_hash
    }

    fn new(
        record_sequence: u64,
        fund_id: Option<String>,
        order_id: Option<String>,
        recorded_tick: i64,
        payload: FundRecordPayloadV1,
        previous_record_hash: String,
    ) -> Result<Self, FundError> {
        if record_sequence == 0 || record_sequence > i64::MAX as u64 {
            return Err(invalid_record(
                "fund record sequence must be positive and fit signed long",
            ));
        }
        require_non_negative_tick(recorded_tick, "record.recordedTick")?;
        let fund_id = fund_id
            .map(|value| require_identifier(value, "record.fundId", 128))
            .transpose()?;
        let order_id = order_id
            .map(|value| require_identifier(value, "record.orderId", 160))
            .transpose()?;
        require_hash(previous_record_hash.clone(), "record.previousRecordHash")?;
        payload.validate()?;
        let payload_hash = payload.compute_hash()?;
        let record_id = derive_record_id(record_sequence, &payload_hash);
        let mut record = Self {
            record_sequence,
            record_id,
            fund_id,
            order_id,
            recorded_tick,
            payload,
            previous_record_hash,
            payload_hash,
            record_hash: String::new(),
        };
        record.record_hash = record.compute_hash()?;
        Ok(record)
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_parts(
        record_sequence: u64,
        record_id: String,
        fund_id: Option<String>,
        order_id: Option<String>,
        recorded_tick: i64,
        payload: FundRecordPayloadV1,
        previous_record_hash: String,
        payload_hash: String,
        record_hash: String,
    ) -> Result<Self, FundError> {
        let value = Self {
            record_sequence,
            record_id: require_identifier(record_id, "record.recordId", 160)?,
            fund_id,
            order_id,
            recorded_tick,
            payload,
            previous_record_hash: require_hash(previous_record_hash, "record.previousRecordHash")?,
            payload_hash: require_hash(payload_hash, "record.payloadHash")?,
            record_hash: require_hash(record_hash, "record.recordHash")?,
        };
        value.validate()?;
        Ok(value)
    }

    fn validate(&self) -> Result<(), FundError> {
        if self.record_sequence == 0
            || self.record_sequence > i64::MAX as u64
            || self.payload.compute_hash()? != self.payload_hash
            || self.record_id != derive_record_id(self.record_sequence, &self.payload_hash)
            || self.compute_hash()? != self.record_hash
        {
            return Err(invalid_record("fund record hash or identity mismatch"));
        }
        require_non_negative_tick(self.recorded_tick, "record.recordedTick")?;
        require_hash(
            self.previous_record_hash.clone(),
            "record.previousRecordHash",
        )?;
        require_hash(self.payload_hash.clone(), "record.payloadHash")?;
        require_hash(self.record_hash.clone(), "record.recordHash")?;
        if let Some(value) = &self.fund_id {
            require_identifier(value.clone(), "record.fundId", 128)?;
        }
        if let Some(value) = &self.order_id {
            require_identifier(value.clone(), "record.orderId", 160)?;
        }
        self.payload.validate()?;
        Ok(())
    }

    fn compute_hash(&self) -> Result<String, FundError> {
        let mut writer = canonical_writer("SXB_FUND_RECORD_V1")?;
        hash_unsigned_u64(&mut writer, "recordSequence", self.record_sequence)?;
        hash_text(&mut writer, "recordId", &self.record_id)?;
        hash_optional_text(&mut writer, "fundId", self.fund_id.as_deref())?;
        hash_optional_text(&mut writer, "orderId", self.order_id.as_deref())?;
        hash_long(&mut writer, "recordedTick", self.recorded_tick)?;
        hash_text(&mut writer, "payloadKind", self.payload.persisted_kind())?;
        hash_text(&mut writer, "payloadHash", &self.payload_hash)?;
        hash_text(
            &mut writer,
            "previousRecordHash",
            &self.previous_record_hash,
        )?;
        Ok(writer.finish_hex())
    }
}

/// 完整基金状态书。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FundBookV1 {
    schema_version: u32,
    definitions: BTreeMap<String, FundDefinitionV1>,
    snapshots: BTreeMap<String, BTreeMap<i64, OfficialNavSnapshotV1>>,
    orders: BTreeMap<String, FundOrderV1>,
    client_requests: BTreeMap<String, String>,
    quota_usage: BTreeMap<String, BTreeMap<u64, FundDailyQuotaUsageV1>>,
    runtime: BTreeMap<String, FundRuntimeStateV1>,
    termination_records: BTreeMap<String, FundTerminationRecordV1>,
    records: Vec<FundRecordV1>,
    next_submission_sequence: u64,
    next_record_sequence: u64,
    state_hash: String,
}

impl FundBookV1 {
    /// 创建一个空基金书。
    pub fn empty() -> Result<Self, FundError> {
        let mut value = Self {
            schema_version: FUND_SCHEMA_VERSION,
            definitions: BTreeMap::new(),
            snapshots: BTreeMap::new(),
            orders: BTreeMap::new(),
            client_requests: BTreeMap::new(),
            quota_usage: BTreeMap::new(),
            runtime: BTreeMap::new(),
            termination_records: BTreeMap::new(),
            records: Vec::new(),
            next_submission_sequence: 1,
            next_record_sequence: 1,
            state_hash: String::new(),
        };
        value.state_hash = value.compute_state_hash()?;
        Ok(value)
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回不可变定义。
    #[must_use]
    pub fn definition(&self, fund_id: &str) -> Option<&FundDefinitionV1> {
        self.definitions.get(fund_id)
    }

    /// 返回全部定义。
    #[must_use]
    pub const fn definitions(&self) -> &BTreeMap<String, FundDefinitionV1> {
        &self.definitions
    }

    /// 返回基金官方 NAV 历史。
    #[must_use]
    pub fn nav_snapshots(&self, fund_id: &str) -> Option<&BTreeMap<i64, OfficialNavSnapshotV1>> {
        self.snapshots.get(fund_id)
    }

    /// 返回指定截止 tick 的官方 NAV。
    #[must_use]
    pub fn nav_snapshot(&self, fund_id: &str, cutoff_tick: i64) -> Option<&OfficialNavSnapshotV1> {
        self.snapshots
            .get(fund_id)
            .and_then(|history| history.get(&cutoff_tick))
    }

    /// 返回订单。
    #[must_use]
    pub fn order(&self, order_id: &str) -> Option<&FundOrderV1> {
        self.orders.get(order_id)
    }

    /// 返回全部订单。
    #[must_use]
    pub const fn orders(&self) -> &BTreeMap<String, FundOrderV1> {
        &self.orders
    }

    /// 返回基金日额度占用。
    #[must_use]
    pub fn quota_usage(&self, fund_id: &str, game_day: u64) -> Option<&FundDailyQuotaUsageV1> {
        self.quota_usage
            .get(fund_id)
            .and_then(|history| history.get(&game_day))
    }

    /// 返回基金生命周期状态。
    #[must_use]
    pub fn runtime(&self, fund_id: &str) -> Option<&FundRuntimeStateV1> {
        self.runtime.get(fund_id)
    }

    /// 返回不可变终止记录。
    #[must_use]
    pub fn termination_record(&self, termination_id: &str) -> Option<&FundTerminationRecordV1> {
        self.termination_records.get(termination_id)
    }

    /// 返回全部终止记录。
    #[must_use]
    pub const fn termination_records(&self) -> &BTreeMap<String, FundTerminationRecordV1> {
        &self.termination_records
    }

    /// 返回只追加事件记录。
    #[must_use]
    pub fn records(&self) -> &[FundRecordV1] {
        &self.records
    }

    /// 返回下一订单提交顺序。
    #[must_use]
    pub const fn next_submission_sequence(&self) -> u64 {
        self.next_submission_sequence
    }

    /// 返回下一事件记录顺序。
    #[must_use]
    pub const fn next_record_sequence(&self) -> u64 {
        self.next_record_sequence
    }

    /// 返回状态规范哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 注册基金。
    ///
    /// 同类基金只允许一个产品实例；相同定义重复注册幂等，冲突定义拒绝。
    pub fn register_fund(
        &mut self,
        definition: FundDefinitionV1,
    ) -> Result<FundMutationV1<FundDefinitionV1>, FundError> {
        if let Some(existing) = self.definitions.get(definition.fund_id()) {
            if existing == &definition {
                return Ok(FundMutationV1::Replayed(existing.clone()));
            }
            return Err(conflict("fundId", "fund identity has different payload"));
        }
        if self.definitions.len() >= MAX_FUNDS
            || self.definitions.values().any(|existing| {
                existing.fund_kind() == definition.fund_kind()
                    && existing.fund_id() != definition.fund_id()
            })
        {
            return Err(FundError::new(
                FundErrorCodeV1::Conflict,
                "fundKind",
                "Stage 5 permits only one product instance for each supported fund kind",
            ));
        }
        let mut candidate = self.clone();
        let fund_id = definition.fund_id().to_owned();
        let definition_hash = definition.definition_hash().to_owned();
        candidate
            .definitions
            .insert(fund_id.clone(), definition.clone());
        candidate.snapshots.insert(fund_id.clone(), BTreeMap::new());
        candidate
            .quota_usage
            .insert(fund_id.clone(), BTreeMap::new());
        candidate
            .runtime
            .insert(fund_id.clone(), FundRuntimeStateV1::active()?);
        candidate.append_record(
            Some(fund_id),
            None,
            0,
            FundRecordPayloadV1::FundRegistered { definition_hash },
        )?;
        *self = finalize(candidate)?;
        Ok(FundMutationV1::Applied(definition))
    }

    /// 发布外部认证官方 NAV。
    pub fn publish_nav(
        &mut self,
        fund_id: &str,
        cutoff_tick: i64,
        published_tick: i64,
        nav: Price,
        source: FundNavSourceV1,
        source_version: String,
    ) -> Result<FundMutationV1<OfficialNavSnapshotV1>, FundError> {
        let definition = self
            .definitions
            .get(fund_id)
            .ok_or_else(|| not_found("fundId", "fund is not registered"))?
            .clone();
        let runtime = self
            .runtime
            .get(fund_id)
            .ok_or_else(|| not_found("fundRuntime", "fund runtime is missing"))?;
        validate_source_for_runtime(runtime, &source)?;
        let snapshot = OfficialNavSnapshotV1::new(
            &definition,
            cutoff_tick,
            published_tick,
            nav,
            source,
            source_version,
        )?;
        if let Some(existing) = self
            .snapshots
            .get(fund_id)
            .and_then(|history| history.get(&cutoff_tick))
        {
            if existing == &snapshot {
                return Ok(FundMutationV1::Replayed(existing.clone()));
            }
            return Err(conflict(
                "navCutoffTick",
                "the same fund and cutoff already contain a different official NAV",
            ));
        }
        if self
            .snapshots
            .get(fund_id)
            .is_some_and(|history| history.len() >= MAX_NAV_SNAPSHOTS_PER_FUND)
        {
            return Err(limit_error(
                "official NAV history exceeded its configured bound",
            ));
        }
        let mut candidate = self.clone();
        let history = candidate
            .snapshots
            .get_mut(fund_id)
            .ok_or_else(|| not_found("fundSnapshots", "fund NAV history is missing"))?;
        history.insert(cutoff_tick, snapshot.clone());
        candidate.append_record(
            Some(fund_id.to_owned()),
            None,
            published_tick,
            FundRecordPayloadV1::NavPublished {
                snapshot_id: snapshot.snapshot_id().to_owned(),
                snapshot_hash: snapshot.snapshot_hash().to_owned(),
            },
        )?;
        *self = finalize(candidate)?;
        Ok(FundMutationV1::Applied(snapshot))
    }

    /// 提交独立基金订单。
    #[allow(clippy::too_many_arguments)]
    pub fn submit_order(
        &mut self,
        account_id: String,
        fund_id: &str,
        client_request_id: String,
        request: FundOrderRequestV1,
        submitted_tick: i64,
    ) -> Result<FundOrderMutationV1, FundError> {
        request.validate()?;
        require_non_negative_tick(submitted_tick, "submittedTick")?;
        let client_request_id = require_identifier(client_request_id, "clientRequestId", 128)?;
        if let Some(existing_id) = self.client_requests.get(&client_request_id) {
            let existing = self
                .orders
                .get(existing_id)
                .ok_or_else(|| not_found("orderId", "client request index is dangling"))?;
            if existing.matches_request(&account_id, fund_id, request) {
                return Ok(FundOrderMutationV1 {
                    order: existing.clone(),
                    outcome: FundMutationOutcomeV1::Replayed,
                });
            }
            return Err(conflict(
                "clientRequestId",
                "client request identity has a different payload",
            ));
        }
        let definition = self
            .definitions
            .get(fund_id)
            .ok_or_else(|| not_found("fundId", "fund is not registered"))?;
        let runtime = self
            .runtime
            .get(fund_id)
            .ok_or_else(|| not_found("fundRuntime", "fund runtime is missing"))?;
        if runtime.status() != FundTerminationStatusV1::Active {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundRuntime.status",
                "fund is not accepting new subscriptions or redemptions",
            ));
        }
        let schedule = definition
            .calendar_policy()
            .window_for_submission(submitted_tick)?;
        let order_id = derive_order_id(&account_id, fund_id, &client_request_id)?;
        if self.orders.contains_key(&order_id) || self.orders.len() >= MAX_ORDERS {
            return Err(conflict(
                "orderId",
                "derived order identity already exists or order capacity is exhausted",
            ));
        }
        if self.next_submission_sequence == 0 || self.next_submission_sequence > i64::MAX as u64 {
            return Err(limit_error(
                "submission sequence exhausted its signed range",
            ));
        }
        let mut candidate = self.clone();
        let usage = quota_usage_mut(&mut candidate, fund_id, schedule.quota_day())?;
        let accepted = quota_has_capacity(definition, usage, request)?;
        if accepted {
            reserve_quota(definition, usage, request)?;
        }
        let queue_position = if accepted {
            None
        } else {
            Some(next_queue_position(&candidate, fund_id, request.side())?)
        };
        let order = FundOrderV1::new(
            order_id.clone(),
            client_request_id.clone(),
            account_id,
            fund_id.to_owned(),
            request,
            submitted_tick,
            candidate.next_submission_sequence,
            schedule,
            accepted,
            queue_position,
        )?;
        candidate.next_submission_sequence = candidate
            .next_submission_sequence
            .checked_add(1)
            .ok_or_else(|| arithmetic("nextSubmissionSequence"))?;
        candidate
            .client_requests
            .insert(client_request_id.clone(), order_id.clone());
        candidate.orders.insert(order_id.clone(), order.clone());
        candidate.append_record(
            Some(fund_id.to_owned()),
            Some(order_id),
            submitted_tick,
            FundRecordPayloadV1::OrderSubmitted {
                client_request_id,
                requested_amount_minor_units: order.requested_amount().map(Money::minor_units),
                requested_units: order.requested_units().map(Quantity::units),
            },
        )?;
        *self = finalize(candidate)?;
        Ok(FundOrderMutationV1 {
            order,
            outcome: FundMutationOutcomeV1::Applied,
        })
    }

    /// 在 NAV 缺失时把到期未确认订单登记为等待状态。
    pub fn mark_window_nav_pending(
        &mut self,
        fund_id: &str,
        cutoff_tick: i64,
        current_tick: i64,
    ) -> Result<FundMutationOutcomeV1, FundError> {
        let definition = self
            .definitions
            .get(fund_id)
            .ok_or_else(|| not_found("fundId", "fund is not registered"))?;
        let schedule = definition
            .calendar_policy()
            .schedule_for_cutoff(cutoff_tick)?;
        if current_tick < schedule.confirmation_tick() {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidTime,
                "currentTick",
                "confirmation delay has not elapsed",
            ));
        }
        if self.nav_snapshot(fund_id, cutoff_tick).is_some() {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "navSnapshot",
                "official NAV already exists for this cutoff",
            ));
        }
        let order_ids = self
            .orders
            .values()
            .filter(|order| {
                order.fund_id() == fund_id
                    && order.nav_cutoff_tick() == cutoff_tick
                    && order.status() == FundOrderStatusV1::WindowAccepted
            })
            .map(|order| order.order_id().to_owned())
            .collect::<Vec<_>>();
        if order_ids.is_empty() {
            return Ok(FundMutationOutcomeV1::Replayed);
        }
        let mut candidate = self.clone();
        for order_id in &order_ids {
            let order = candidate
                .orders
                .get_mut(order_id)
                .ok_or_else(|| not_found("orderId", "order disappeared during NAV pending"))?;
            order.set_nav_pending();
            candidate.append_record(
                Some(fund_id.to_owned()),
                Some(order_id.clone()),
                current_tick,
                FundRecordPayloadV1::OrderNavPending {
                    nav_cutoff_tick: cutoff_tick,
                },
            )?;
        }
        *self = finalize(candidate)?;
        Ok(FundMutationOutcomeV1::Applied)
    }

    /// 使用截止 tick 对应的官方 NAV 确认窗口，并处理同窗口排队订单。
    pub fn confirm_window(
        &mut self,
        fund_id: &str,
        cutoff_tick: i64,
        processing_tick: i64,
    ) -> Result<FundWindowConfirmationV1, FundError> {
        let definition = self
            .definitions
            .get(fund_id)
            .ok_or_else(|| not_found("fundId", "fund is not registered"))?
            .clone();
        let schedule = definition
            .calendar_policy()
            .schedule_for_cutoff(cutoff_tick)?;
        if processing_tick < schedule.confirmation_tick() {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidTime,
                "processingTick",
                "confirmation delay has not elapsed",
            ));
        }
        let snapshot = self
            .nav_snapshot(fund_id, cutoff_tick)
            .ok_or_else(|| {
                FundError::new(
                    FundErrorCodeV1::NotFound,
                    "navSnapshot",
                    "official NAV is missing for the requested cutoff",
                )
            })?
            .clone();
        if snapshot.published_tick() > processing_tick {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidTime,
                "publishedTick",
                "official NAV was not yet published at the confirmation processing tick",
            ));
        }
        let mut candidate = self.clone();
        let mut confirmed = Vec::new();
        let mut carried = Vec::new();
        let mut rejected = Vec::new();
        let mut queue_allocated = Vec::new();

        let queued_ids = ordered_order_ids(&candidate, fund_id, cutoff_tick, |status| {
            status == FundOrderStatusV1::Queued
        });
        for order_id in queued_ids {
            let order_snapshot = candidate
                .orders
                .get(&order_id)
                .ok_or_else(|| not_found("orderId", "queued order is missing"))?
                .clone();
            let usage = quota_usage_mut(&mut candidate, fund_id, order_snapshot.quota_day())?;
            let can_reserve = try_reserve_queued(&definition, usage, &order_snapshot)?;
            if can_reserve {
                let order = candidate
                    .orders
                    .get_mut(&order_id)
                    .ok_or_else(|| not_found("orderId", "queued order is missing"))?;
                order.accept_from_queue();
                queue_allocated.push(order_id.clone());
                candidate.append_record(
                    Some(fund_id.to_owned()),
                    Some(order_id),
                    processing_tick,
                    FundRecordPayloadV1::OrderAcceptedFromQueue {
                        nav_cutoff_tick: cutoff_tick,
                    },
                )?;
            } else {
                let next_schedule = definition
                    .calendar_policy()
                    .next_window_after(cutoff_tick)?;
                let order = candidate
                    .orders
                    .get_mut(&order_id)
                    .ok_or_else(|| not_found("orderId", "queued order is missing"))?;
                order.carry_to(next_schedule, 1);
                carried.push(order_id.clone());
                candidate.append_record(
                    Some(fund_id.to_owned()),
                    Some(order_id),
                    processing_tick,
                    FundRecordPayloadV1::OrderCarried {
                        previous_cutoff_tick: cutoff_tick,
                        next_cutoff_tick: next_schedule.cutoff_tick(),
                    },
                )?;
            }
        }

        let accepted_ids = ordered_order_ids(&candidate, fund_id, cutoff_tick, |status| {
            matches!(
                status,
                FundOrderStatusV1::WindowAccepted | FundOrderStatusV1::NavPending
            )
        });
        for order_id in accepted_ids {
            let quote = {
                let order = candidate
                    .orders
                    .get(&order_id)
                    .ok_or_else(|| not_found("orderId", "accepted order is missing"))?;
                quotation(&definition, order, &snapshot)
            };
            match quote {
                Ok(quote) => {
                    let order = candidate
                        .orders
                        .get_mut(&order_id)
                        .ok_or_else(|| not_found("orderId", "accepted order is missing"))?;
                    order.confirm(
                        snapshot.snapshot_id().to_owned(),
                        snapshot.nav(),
                        processing_tick,
                        quote.confirmed_units,
                        quote.gross_cashflow,
                        quote.net_cashflow,
                        quote.subscription_fee,
                        quote.redemption_fee,
                    );
                    confirmed.push(order_id.clone());
                    candidate.append_record(
                        Some(fund_id.to_owned()),
                        Some(order_id),
                        processing_tick,
                        FundRecordPayloadV1::OrderConfirmed {
                            nav_snapshot_id: snapshot.snapshot_id().to_owned(),
                            confirmed_nav_raw: snapshot.nav().raw(),
                            confirmed_units: quote.confirmed_units,
                            gross_cashflow_minor_units: quote.gross_cashflow.minor_units(),
                            fee_minor_units: quote.fee().minor_units(),
                            net_cashflow_minor_units: quote.net_cashflow.minor_units(),
                        },
                    )?;
                }
                Err(error) if error.code() == FundErrorCodeV1::OrderTooSmall => {
                    let order = candidate
                        .orders
                        .get(&order_id)
                        .ok_or_else(|| not_found("orderId", "accepted order is missing"))?
                        .clone();
                    release_quota(&definition, &mut candidate, &order)?;
                    let order = candidate
                        .orders
                        .get_mut(&order_id)
                        .ok_or_else(|| not_found("orderId", "accepted order is missing"))?;
                    order.reject("ORDER_TOO_SMALL".to_owned());
                    rejected.push(order_id.clone());
                    candidate.append_record(
                        Some(fund_id.to_owned()),
                        Some(order_id),
                        processing_tick,
                        FundRecordPayloadV1::OrderRejected {
                            reason_code: "ORDER_TOO_SMALL".to_owned(),
                        },
                    )?;
                }
                Err(error) => return Err(error),
            }
        }
        renumber_queues(&mut candidate, fund_id)?;
        *self = finalize(candidate)?;
        Ok(FundWindowConfirmationV1 {
            nav_snapshot_id: snapshot.snapshot_id().to_owned(),
            confirmed_order_ids: confirmed,
            carried_order_ids: carried,
            rejected_order_ids: rejected,
        })
    }

    /// 为到期确认订单生成外部账本结算意图。
    pub fn prepare_settlement(
        &mut self,
        order_id: &str,
        current_tick: i64,
    ) -> Result<FundSettlementPreparationV1, FundError> {
        require_non_negative_tick(current_tick, "currentTick")?;
        let order = self
            .order(order_id)
            .ok_or_else(|| not_found("orderId", "fund order does not exist"))?;
        if matches!(
            order.status(),
            FundOrderStatusV1::SettlementPending | FundOrderStatusV1::Settled
        ) {
            return Ok(FundSettlementPreparationV1 {
                intent: intent_from_order(order)?,
                outcome: FundMutationOutcomeV1::Replayed,
            });
        }
        if order.status() != FundOrderStatusV1::Confirmed {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundOrder.status",
                "only a confirmed fund order can prepare settlement",
            ));
        }
        if current_tick < order.settlement_tick() {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidTime,
                "currentTick",
                "fund settlement delay has not elapsed",
            ));
        }
        let mut candidate = self.clone();
        let fund_id = order.fund_id().to_owned();
        let mutated = candidate
            .orders
            .get_mut(order_id)
            .ok_or_else(|| not_found("orderId", "fund order does not exist"))?;
        mutated.prepare_settlement(current_tick);
        let intent = intent_from_order(mutated)?;
        candidate.append_record(
            Some(fund_id),
            Some(order_id.to_owned()),
            current_tick,
            FundRecordPayloadV1::OrderSettlementPrepared {
                intent_hash: intent.intent_hash().to_owned(),
            },
        )?;
        *self = finalize(candidate)?;
        Ok(FundSettlementPreparationV1 {
            intent,
            outcome: FundMutationOutcomeV1::Applied,
        })
    }

    /// 外部账本成功提交后，回报交易身份并完成基金订单。
    pub fn mark_order_settled(
        &mut self,
        order_id: &str,
        ledger_transaction_id: String,
        settled_tick: i64,
    ) -> Result<FundOrderMutationV1, FundError> {
        require_non_negative_tick(settled_tick, "settledTick")?;
        let ledger_transaction_id =
            require_identifier(ledger_transaction_id, "ledgerTransactionId", 160)?;
        let order = self
            .order(order_id)
            .ok_or_else(|| not_found("orderId", "fund order does not exist"))?;
        if order.status() == FundOrderStatusV1::Settled {
            if order.ledger_transaction_id() == Some(ledger_transaction_id.as_str()) {
                return Ok(FundOrderMutationV1 {
                    order: order.clone(),
                    outcome: FundMutationOutcomeV1::Replayed,
                });
            }
            return Err(conflict(
                "ledgerTransactionId",
                "settled order already references a different ledger transaction",
            ));
        }
        if order.status() != FundOrderStatusV1::SettlementPending {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundOrder.status",
                "external ledger acknowledgement requires a prepared settlement intent",
            ));
        }
        if settled_tick < order.settlement_tick() {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidTime,
                "settledTick",
                "settlement delay has not elapsed",
            ));
        }
        let mut candidate = self.clone();
        let fund_id = order.fund_id().to_owned();
        let order = candidate
            .orders
            .get_mut(order_id)
            .ok_or_else(|| not_found("orderId", "fund order does not exist"))?;
        order.mark_settled(ledger_transaction_id.clone(), settled_tick);
        let result = order.clone();
        candidate.append_record(
            Some(fund_id),
            Some(order_id.to_owned()),
            settled_tick,
            FundRecordPayloadV1::OrderSettled {
                ledger_transaction_id,
            },
        )?;
        *self = finalize(candidate)?;
        Ok(FundOrderMutationV1 {
            order: result,
            outcome: FundMutationOutcomeV1::Applied,
        })
    }

    /// 取消确认前订单并释放其已占日额度。
    pub fn cancel_order(
        &mut self,
        order_id: &str,
        reason_code: String,
        current_tick: i64,
    ) -> Result<FundOrderMutationV1, FundError> {
        require_non_negative_tick(current_tick, "currentTick")?;
        let reason_code = require_identifier(reason_code, "reasonCode", 96)?;
        let order = self
            .order(order_id)
            .ok_or_else(|| not_found("orderId", "fund order does not exist"))?;
        if order.status() == FundOrderStatusV1::Cancelled {
            if order.reason_code() == Some(reason_code.as_str()) {
                return Ok(FundOrderMutationV1 {
                    order: order.clone(),
                    outcome: FundMutationOutcomeV1::Replayed,
                });
            }
            return Err(conflict(
                "reasonCode",
                "cancelled order already has a different reason",
            ));
        }
        if !matches!(
            order.status(),
            FundOrderStatusV1::WindowAccepted
                | FundOrderStatusV1::NavPending
                | FundOrderStatusV1::Queued
        ) {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundOrder.status",
                "fund order can only be cancelled before NAV confirmation",
            ));
        }
        let fund_id = order.fund_id().to_owned();
        let definition = self
            .definitions
            .get(&fund_id)
            .ok_or_else(|| not_found("fundId", "fund definition is missing"))?
            .clone();
        let mut candidate = self.clone();
        release_quota(&definition, &mut candidate, order)?;
        let order = candidate
            .orders
            .get_mut(order_id)
            .ok_or_else(|| not_found("orderId", "fund order does not exist"))?;
        order.cancel(reason_code.clone());
        let result = order.clone();
        candidate.append_record(
            Some(fund_id.clone()),
            Some(order_id.to_owned()),
            current_tick,
            FundRecordPayloadV1::OrderCancelled { reason_code },
        )?;
        renumber_queues(&mut candidate, &fund_id)?;
        *self = finalize(candidate)?;
        Ok(FundOrderMutationV1 {
            order: result,
            outcome: FundMutationOutcomeV1::Applied,
        })
    }

    /// 开始基金终止；新申赎停止，尚未获得额度的申购队列取消。
    pub fn begin_termination(
        &mut self,
        fund_id: &str,
        termination_id: String,
        current_tick: i64,
    ) -> Result<FundRuntimeMutationV1, FundError> {
        require_non_negative_tick(current_tick, "currentTick")?;
        let termination_id = require_identifier(termination_id, "terminationId", 128)?;
        let runtime = self
            .runtime
            .get(fund_id)
            .ok_or_else(|| not_found("fundRuntime", "fund runtime is missing"))?;
        if runtime.status() == FundTerminationStatusV1::TerminationPending
            && runtime.termination_id() == Some(termination_id.as_str())
        {
            return Ok(FundRuntimeMutationV1 {
                runtime: runtime.clone(),
                outcome: FundMutationOutcomeV1::Replayed,
            });
        }
        if runtime.status() != FundTerminationStatusV1::Active {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundRuntime.status",
                "fund termination can only start from the active lifecycle",
            ));
        }
        let mut candidate = self.clone();
        let queued_subscriptions = candidate
            .orders
            .values()
            .filter(|order| {
                order.fund_id() == fund_id
                    && order.side() == FundOrderSideV1::Subscribe
                    && order.status() == FundOrderStatusV1::Queued
            })
            .map(|order| order.order_id().to_owned())
            .collect::<Vec<_>>();
        for order_id in &queued_subscriptions {
            let order = candidate
                .orders
                .get_mut(order_id)
                .ok_or_else(|| not_found("orderId", "queued subscription disappeared"))?;
            order.cancel("FUND_TERMINATION".to_owned());
            candidate.append_record(
                Some(fund_id.to_owned()),
                Some(order_id.clone()),
                current_tick,
                FundRecordPayloadV1::OrderCancelled {
                    reason_code: "FUND_TERMINATION".to_owned(),
                },
            )?;
        }
        let runtime = candidate
            .runtime
            .get_mut(fund_id)
            .ok_or_else(|| not_found("fundRuntime", "fund runtime is missing"))?;
        runtime.status = FundTerminationStatusV1::TerminationPending;
        runtime.termination_id = Some(termination_id.clone());
        runtime.termination_started_tick = Some(current_tick);
        renumber_queues(&mut candidate, fund_id)?;
        candidate.append_record(
            Some(fund_id.to_owned()),
            None,
            current_tick,
            FundRecordPayloadV1::TerminationStarted {
                termination_id: termination_id.clone(),
            },
        )?;
        *self = finalize(candidate)?;
        let runtime = self.runtime.get(fund_id).ok_or_else(|| {
            not_found("fundRuntime", "fund runtime disappeared after termination")
        })?;
        Ok(FundRuntimeMutationV1 {
            runtime: runtime.clone(),
            outcome: FundMutationOutcomeV1::Applied,
        })
    }

    /// 在最后一批订单确认和结算完成后记录终止认证 NAV。
    pub fn complete_termination(
        &mut self,
        fund_id: &str,
        termination_id: &str,
        final_nav_snapshot_id: &str,
        completed_tick: i64,
    ) -> Result<FundTerminationMutationV1, FundError> {
        require_non_negative_tick(completed_tick, "completedTick")?;
        if let Some(existing) = self.termination_records.get(termination_id) {
            if existing.fund_id() == fund_id
                && existing.final_nav_snapshot_id() == final_nav_snapshot_id
            {
                return Ok(FundTerminationMutationV1 {
                    record: existing.clone(),
                    outcome: FundMutationOutcomeV1::Replayed,
                });
            }
            return Err(conflict(
                "terminationId",
                "termination identity already has a different immutable record",
            ));
        }
        let runtime = self
            .runtime
            .get(fund_id)
            .ok_or_else(|| not_found("fundRuntime", "fund runtime is missing"))?;
        if runtime.status() != FundTerminationStatusV1::TerminationPending
            || runtime.termination_id() != Some(termination_id)
        {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundRuntime",
                "termination completion requires the matching pending termination",
            ));
        }
        if self
            .orders
            .values()
            .any(|order| order.fund_id() == fund_id && order.status().is_in_flight())
        {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundOrder",
                "fund still has accepted, queued, confirmed or unsettled orders",
            ));
        }
        let snapshot = self
            .snapshots
            .get(fund_id)
            .and_then(|history| {
                history
                    .values()
                    .find(|snapshot| snapshot.snapshot_id() == final_nav_snapshot_id)
            })
            .ok_or_else(|| not_found("finalNavSnapshotId", "final NAV snapshot is missing"))?;
        if snapshot.termination_id() != Some(termination_id) {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidNav,
                "finalNavSnapshotId",
                "final NAV snapshot is not a matching termination median",
            ));
        }
        if snapshot.published_tick() > completed_tick {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidTime,
                "completedTick",
                "termination completion precedes publication of the final NAV",
            ));
        }
        let started_tick = runtime.termination_started_tick().ok_or_else(|| {
            FundError::new(
                FundErrorCodeV1::InvalidState,
                "terminationStartedTick",
                "pending termination is missing its start tick",
            )
        })?;
        let record = FundTerminationRecordV1::new(
            fund_id.to_owned(),
            termination_id.to_owned(),
            started_tick,
            completed_tick,
            snapshot.snapshot_id().to_owned(),
            snapshot.game_day(),
            snapshot.nav(),
            snapshot.source_version().to_owned(),
        )?;
        let mut candidate = self.clone();
        let runtime = candidate
            .runtime
            .get_mut(fund_id)
            .ok_or_else(|| not_found("fundRuntime", "fund runtime is missing"))?;
        runtime.status = FundTerminationStatusV1::Terminated;
        runtime.termination_completed_tick = Some(completed_tick);
        runtime.final_nav_snapshot_id = Some(snapshot.snapshot_id().to_owned());
        runtime.final_nav = Some(snapshot.nav());
        candidate
            .termination_records
            .insert(termination_id.to_owned(), record.clone());
        candidate.append_record(
            Some(fund_id.to_owned()),
            None,
            completed_tick,
            FundRecordPayloadV1::TerminationCompleted {
                termination_id: termination_id.to_owned(),
                final_nav_snapshot_id: snapshot.snapshot_id().to_owned(),
                termination_record_hash: record.record_hash().to_owned(),
            },
        )?;
        *self = finalize(candidate)?;
        Ok(FundTerminationMutationV1 {
            record,
            outcome: FundMutationOutcomeV1::Applied,
        })
    }

    pub(crate) fn validate(&self) -> Result<(), FundError> {
        self.validate_core()?;
        if self.compute_state_hash()? != self.state_hash {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundBook.stateHash",
                "fund book state hash mismatch",
            ));
        }
        Ok(())
    }

    pub(crate) fn state_json_max_bytes() -> usize {
        STATE_JSON_MAX_BYTES
    }

    pub(crate) fn internal_parts(&self) -> FundBookParts<'_> {
        (
            &self.definitions,
            &self.snapshots,
            &self.orders,
            &self.quota_usage,
            &self.runtime,
            &self.termination_records,
            &self.records,
        )
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_validated_parts(
        schema_version: u32,
        definitions: BTreeMap<String, FundDefinitionV1>,
        snapshots: BTreeMap<String, BTreeMap<i64, OfficialNavSnapshotV1>>,
        orders: BTreeMap<String, FundOrderV1>,
        quota_usage: BTreeMap<String, BTreeMap<u64, FundDailyQuotaUsageV1>>,
        runtime: BTreeMap<String, FundRuntimeStateV1>,
        termination_records: BTreeMap<String, FundTerminationRecordV1>,
        records: Vec<FundRecordV1>,
        next_submission_sequence: u64,
        next_record_sequence: u64,
        state_hash: String,
    ) -> Result<Self, FundError> {
        let client_requests = build_client_index(&orders)?;
        let value = Self {
            schema_version,
            definitions,
            snapshots,
            orders,
            client_requests,
            quota_usage,
            runtime,
            termination_records,
            records,
            next_submission_sequence,
            next_record_sequence,
            state_hash,
        };
        value.validate()?;
        Ok(value)
    }

    fn append_record(
        &mut self,
        fund_id: Option<String>,
        order_id: Option<String>,
        recorded_tick: i64,
        payload: FundRecordPayloadV1,
    ) -> Result<(), FundError> {
        if self.records.len() >= MAX_RECORDS {
            return Err(limit_error("fund event record capacity is exhausted"));
        }
        let previous = self
            .records
            .last()
            .map_or_else(|| ZERO_HASH.to_owned(), |record| record.record_hash.clone());
        let record = FundRecordV1::new(
            self.next_record_sequence,
            fund_id,
            order_id,
            recorded_tick,
            payload,
            previous,
        )?;
        self.next_record_sequence = self
            .next_record_sequence
            .checked_add(1)
            .ok_or_else(|| arithmetic("nextRecordSequence"))?;
        self.records.push(record);
        Ok(())
    }

    fn validate_core(&self) -> Result<(), FundError> {
        if self.schema_version != FUND_SCHEMA_VERSION
            || self.definitions.len() > MAX_FUNDS
            || self.orders.len() > MAX_ORDERS
            || self.records.len() > MAX_RECORDS
            || self.next_submission_sequence == 0
            || self.next_record_sequence == 0
        {
            return Err(invalid_state(
                "fund book schema, size or sequence cursor is invalid",
            ));
        }
        let mut kinds = BTreeSet::new();
        for (fund_id, definition) in &self.definitions {
            if fund_id != definition.fund_id()
                || definition.schema_version() != FUND_SCHEMA_VERSION
                || definition.recompute_hash()? != definition.definition_hash()
                || !kinds.insert(definition.fund_kind())
                || !self.runtime.contains_key(fund_id)
                || !self.snapshots.contains_key(fund_id)
                || !self.quota_usage.contains_key(fund_id)
            {
                return Err(invalid_state(
                    "fund definition identity, hash or owned state is inconsistent",
                ));
            }
        }
        for (fund_id, runtime) in &self.runtime {
            if !self.definitions.contains_key(fund_id) {
                return Err(invalid_state("fund runtime references an unknown fund"));
            }
            runtime.validate()?;
            if runtime.runtime_hash() != runtime.recompute_hash()? {
                return Err(invalid_state("fund runtime hash mismatch"));
            }
            if runtime.status() == FundTerminationStatusV1::Terminated
                && self
                    .orders
                    .values()
                    .any(|order| order.fund_id() == fund_id && order.status().is_in_flight())
            {
                return Err(invalid_state(
                    "terminated fund still contains an in-flight order",
                ));
            }
        }
        for (fund_id, history) in &self.snapshots {
            if !self.definitions.contains_key(fund_id) || history.len() > MAX_NAV_SNAPSHOTS_PER_FUND
            {
                return Err(invalid_state(
                    "fund NAV history ownership or size is invalid",
                ));
            }
            let runtime = self
                .runtime
                .get(fund_id)
                .ok_or_else(|| invalid_state("fund NAV history has no runtime"))?;
            let definition = self
                .definitions
                .get(fund_id)
                .ok_or_else(|| invalid_state("fund NAV history has no definition"))?;
            for (cutoff, snapshot) in history {
                if *cutoff != snapshot.nav_cutoff_tick()
                    || snapshot.fund_id() != fund_id
                    || snapshot.snapshot_hash() != snapshot.recompute_hash()?
                    || !snapshot.source().matches_definition(definition)
                    || definition
                        .calendar_policy()
                        .game_day(snapshot.nav_cutoff_tick())?
                        != snapshot.game_day()
                {
                    return Err(invalid_state("official NAV identity or hash mismatch"));
                }
                validate_persisted_source(runtime, snapshot.source())?;
            }
        }
        let mut submission_sequences = BTreeSet::new();
        for (order_id, order) in &self.orders {
            if order_id != order.order_id()
                || !self.definitions.contains_key(order.fund_id())
                || !submission_sequences.insert(order.submission_sequence())
            {
                return Err(invalid_state(
                    "fund order identity, owner or submission sequence is invalid",
                ));
            }
            order.validate()?;
            // 订单身份、窗口日程与日额度由创建路径冻结，恢复时必须与定义和当前状态闭合。
            if order_id
                != &derive_order_id(
                    order.account_id(),
                    order.fund_id(),
                    order.client_request_id(),
                )?
            {
                return Err(FundError::new(
                    FundErrorCodeV1::InvalidState,
                    "fundOrder.orderId",
                    "fund order identity does not match its account, fund and client request",
                ));
            }
            let definition = self
                .definitions
                .get(order.fund_id())
                .ok_or_else(|| invalid_state("fund order references an unknown fund"))?;
            let schedule = definition
                .calendar_policy()
                .schedule_for_cutoff(order.nav_cutoff_tick())?;
            if order.confirmation_tick() != schedule.confirmation_tick()
                || order.settlement_tick() != schedule.settlement_tick()
                || order.quota_day() != schedule.quota_day()
            {
                return Err(FundError::new(
                    FundErrorCodeV1::InvalidState,
                    "fundOrder.schedule",
                    "fund order timing does not match its fund calendar policy",
                ));
            }
        }
        if build_client_index(&self.orders)? != self.client_requests {
            return Err(invalid_state(
                "client request index does not match fund orders",
            ));
        }
        // 日额度只由仍保留 accepted 字段的订单占用，取消或拒绝后逐日汇总必须归零。
        let mut expected_quota_usage = BTreeMap::new();
        for order in self.orders.values() {
            let amount = order.accepted_amount().map_or(0, Money::minor_units);
            let units = order.accepted_units().map_or(0, Quantity::units);
            if amount == 0 && units == 0 {
                continue;
            }
            let entry = expected_quota_usage
                .entry((order.fund_id().to_owned(), order.quota_day()))
                .or_insert((0_i64, 0_i64));
            entry.0 = entry
                .0
                .checked_add(amount)
                .ok_or_else(|| arithmetic("fundQuotaUsage.usedSubscriptionAmount"))?;
            entry.1 = entry
                .1
                .checked_add(units)
                .ok_or_else(|| arithmetic("fundQuotaUsage.usedRedemptionUnits"))?;
        }
        for (fund_id, history) in &self.quota_usage {
            let definition = self
                .definitions
                .get(fund_id)
                .ok_or_else(|| invalid_state("quota history references an unknown fund"))?;
            for (day, usage) in history {
                if *day != usage.quota_day() {
                    return Err(invalid_state("quota day key does not match its value"));
                }
                usage.validate()?;
                if usage.used_subscription_amount()
                    > definition.quota_policy().daily_subscription_amount()
                    || usage.used_redemption_units()
                        > definition.quota_policy().daily_redemption_units()
                {
                    return Err(invalid_state(
                        "quota usage exceeds the configured daily limit",
                    ));
                }
                let expected = expected_quota_usage
                    .get(&(fund_id.clone(), *day))
                    .copied()
                    .unwrap_or((0, 0));
                if usage.used_subscription_amount().minor_units() != expected.0
                    || usage.used_redemption_units() != expected.1
                {
                    return Err(FundError::new(
                        FundErrorCodeV1::InvalidState,
                        "fundQuotaUsage",
                        "quota usage does not close with accepted fund orders",
                    ));
                }
            }
        }
        for (fund_id, day) in expected_quota_usage.keys() {
            if self
                .quota_usage
                .get(fund_id)
                .and_then(|history| history.get(day))
                .is_none()
            {
                return Err(FundError::new(
                    FundErrorCodeV1::InvalidState,
                    "fundQuotaUsage",
                    "accepted fund order has no matching quota usage record",
                ));
            }
        }
        for (termination_id, record) in &self.termination_records {
            let runtime = self
                .runtime
                .get(record.fund_id())
                .ok_or_else(|| invalid_state("termination record references an unknown fund"))?;
            record.validate()?;
            // 终止记录必须与 runtime 及历史中的最终 NAV 快照三方一致，不能只校验各自哈希。
            let snapshot = self
                .snapshots
                .get(record.fund_id())
                .and_then(|history| {
                    history
                        .values()
                        .find(|value| value.snapshot_id() == record.final_nav_snapshot_id())
                })
                .ok_or_else(|| invalid_state("termination record final NAV snapshot is missing"))?;
            if termination_id != record.termination_id()
                || runtime.status() != FundTerminationStatusV1::Terminated
                || runtime.termination_id() != Some(termination_id)
                || runtime.termination_started_tick() != Some(record.started_tick())
                || runtime.termination_completed_tick() != Some(record.completed_tick())
                || runtime.final_nav_snapshot_id() != Some(record.final_nav_snapshot_id())
                || runtime.final_nav() != Some(record.final_nav())
                || snapshot.nav() != record.final_nav()
                || snapshot.game_day() != record.certified_game_day()
                || snapshot.source_version() != record.source_version()
                || snapshot.published_tick() > record.completed_tick()
            {
                return Err(FundError::new(
                    FundErrorCodeV1::InvalidState,
                    "terminationRecord",
                    "termination record does not close with fund runtime and final NAV snapshot",
                ));
            }
        }
        let mut previous = ZERO_HASH.to_owned();
        for (index, record) in self.records.iter().enumerate() {
            let expected_sequence = u64::try_from(index)
                .ok()
                .and_then(|value| value.checked_add(1))
                .ok_or_else(|| arithmetic("recordSequence"))?;
            if record.record_sequence() != expected_sequence
                || record.previous_record_hash() != previous
            {
                return Err(invalid_state("fund event sequence or hash chain is broken"));
            }
            record.validate()?;
            if let Some(fund_id) = record.fund_id() {
                if !self.definitions.contains_key(fund_id) {
                    return Err(invalid_state("fund event references an unknown fund"));
                }
            }
            if let Some(order_id) = record.order_id() {
                if !self.orders.contains_key(order_id) {
                    return Err(invalid_state("fund event references an unknown order"));
                }
            }
            previous = record.record_hash().to_owned();
        }
        let expected_next_record = u64::try_from(self.records.len())
            .ok()
            .and_then(|value| value.checked_add(1))
            .ok_or_else(|| arithmetic("nextRecordSequence"))?;
        if self.next_record_sequence != expected_next_record {
            return Err(invalid_state(
                "next record sequence does not match record count",
            ));
        }
        let max_submission = submission_sequences
            .iter()
            .next_back()
            .copied()
            .unwrap_or(0);
        if self.next_submission_sequence <= max_submission {
            return Err(invalid_state(
                "next submission sequence is not beyond all stored orders",
            ));
        }
        Ok(())
    }

    fn compute_state_hash(&self) -> Result<String, FundError> {
        let mut writer = canonical_writer("SXB_FUND_BOOK_V1")?;
        hash_unsigned(&mut writer, "schemaVersion", self.schema_version)?;
        hash_unsigned_u64(
            &mut writer,
            "nextSubmissionSequence",
            self.next_submission_sequence,
        )?;
        hash_unsigned_u64(&mut writer, "nextRecordSequence", self.next_record_sequence)?;
        hash_unsigned_u64(
            &mut writer,
            "recordCount",
            u64::try_from(self.records.len()).map_err(|_| arithmetic("fundBook.recordCount"))?,
        )?;
        hash_text(
            &mut writer,
            "lastRecordHash",
            self.records
                .last()
                .map_or(ZERO_HASH, FundRecordV1::record_hash),
        )?;
        for (fund_id, definition) in &self.definitions {
            hash_text(&mut writer, "definitionFundId", fund_id)?;
            hash_text(&mut writer, "definitionHash", definition.definition_hash())?;
        }
        for (fund_id, history) in &self.snapshots {
            for (cutoff, snapshot) in history {
                hash_text(&mut writer, "snapshotFundId", fund_id)?;
                hash_long(&mut writer, "snapshotCutoffTick", *cutoff)?;
                hash_text(&mut writer, "snapshotHash", snapshot.snapshot_hash())?;
            }
        }
        for (order_id, order) in &self.orders {
            hash_text(&mut writer, "orderId", order_id)?;
            hash_text(&mut writer, "orderHash", order.order_hash())?;
        }
        for (fund_id, history) in &self.quota_usage {
            for (day, usage) in history {
                hash_text(&mut writer, "quotaFundId", fund_id)?;
                hash_unsigned_u64(&mut writer, "quotaDay", *day)?;
                hash_text(&mut writer, "quotaHash", usage.usage_hash())?;
            }
        }
        for (fund_id, runtime) in &self.runtime {
            hash_text(&mut writer, "runtimeFundId", fund_id)?;
            hash_text(&mut writer, "runtimeHash", runtime.runtime_hash())?;
        }
        for (termination_id, record) in &self.termination_records {
            hash_text(&mut writer, "terminationId", termination_id)?;
            hash_text(&mut writer, "terminationRecordHash", record.record_hash())?;
        }
        Ok(writer.finish_hex())
    }

    fn refresh_dynamic_hashes(&mut self) -> Result<(), FundError> {
        for order in self.orders.values_mut() {
            order.refresh_hash()?;
        }
        for history in self.quota_usage.values_mut() {
            for usage in history.values_mut() {
                usage.refresh_hash()?;
            }
        }
        for runtime in self.runtime.values_mut() {
            runtime.refresh_hash()?;
        }
        Ok(())
    }
}

fn finalize(mut candidate: FundBookV1) -> Result<FundBookV1, FundError> {
    candidate.refresh_dynamic_hashes()?;
    candidate.state_hash = candidate.compute_state_hash()?;
    candidate.validate()?;
    Ok(candidate)
}

fn quota_usage_mut<'a>(
    book: &'a mut FundBookV1,
    fund_id: &str,
    game_day: u64,
) -> Result<&'a mut FundDailyQuotaUsageV1, FundError> {
    let history = book
        .quota_usage
        .get_mut(fund_id)
        .ok_or_else(|| not_found("fundQuotaHistory", "fund quota history is missing"))?;
    if let std::collections::btree_map::Entry::Vacant(entry) = history.entry(game_day) {
        entry.insert(FundDailyQuotaUsageV1::empty(game_day)?);
    }
    history
        .get_mut(&game_day)
        .ok_or_else(|| not_found("fundQuotaUsage", "fund quota usage is missing"))
}

fn quota_has_capacity(
    definition: &FundDefinitionV1,
    usage: &FundDailyQuotaUsageV1,
    request: FundOrderRequestV1,
) -> Result<bool, FundError> {
    match request {
        FundOrderRequestV1::Subscribe { amount } => {
            let available = definition
                .quota_policy()
                .daily_subscription_amount()
                .minor_units()
                .checked_sub(usage.used_subscription_amount().minor_units())
                .ok_or_else(|| arithmetic("quota.subscriptionAvailable"))?;
            Ok(amount.minor_units() <= available)
        }
        FundOrderRequestV1::Redeem { units } => {
            let available = definition
                .quota_policy()
                .daily_redemption_units()
                .checked_sub(usage.used_redemption_units())
                .ok_or_else(|| arithmetic("quota.redemptionAvailable"))?;
            Ok(units.units() <= available)
        }
    }
}

fn reserve_quota(
    definition: &FundDefinitionV1,
    usage: &mut FundDailyQuotaUsageV1,
    request: FundOrderRequestV1,
) -> Result<(), FundError> {
    if !quota_has_capacity(definition, usage, request)? {
        return Err(FundError::new(
            FundErrorCodeV1::InvalidState,
            "fundQuota",
            "requested amount exceeds remaining daily quota",
        ));
    }
    match request {
        FundOrderRequestV1::Subscribe { amount } => {
            usage.used_subscription_amount = usage
                .used_subscription_amount
                .checked_add(amount.minor_units())
                .ok_or_else(|| arithmetic("quota.usedSubscriptionAmount"))?;
        }
        FundOrderRequestV1::Redeem { units } => {
            usage.used_redemption_units = usage
                .used_redemption_units
                .checked_add(units.units())
                .ok_or_else(|| arithmetic("quota.usedRedemptionUnits"))?;
        }
    }
    Ok(())
}

fn try_reserve_queued(
    definition: &FundDefinitionV1,
    usage: &mut FundDailyQuotaUsageV1,
    order: &FundOrderV1,
) -> Result<bool, FundError> {
    let request = match order.side() {
        FundOrderSideV1::Subscribe => FundOrderRequestV1::Subscribe {
            amount: order
                .queued_amount()
                .ok_or_else(|| invalid_state("queued subscription amount is missing"))?,
        },
        FundOrderSideV1::Redeem => FundOrderRequestV1::Redeem {
            units: order
                .queued_units()
                .ok_or_else(|| invalid_state("queued redemption units are missing"))?,
        },
    };
    if quota_has_capacity(definition, usage, request)? {
        reserve_quota(definition, usage, request)?;
        Ok(true)
    } else {
        Ok(false)
    }
}

fn release_quota(
    definition: &FundDefinitionV1,
    book: &mut FundBookV1,
    order: &FundOrderV1,
) -> Result<(), FundError> {
    let usage = quota_usage_mut(book, order.fund_id(), order.quota_day())?;
    match order.side() {
        FundOrderSideV1::Subscribe => {
            if let Some(amount) = order.accepted_amount() {
                usage.used_subscription_amount = usage
                    .used_subscription_amount
                    .checked_sub(amount.minor_units())
                    .ok_or_else(|| arithmetic("quota.releaseSubscription"))?;
            }
        }
        FundOrderSideV1::Redeem => {
            if let Some(units) = order.accepted_units() {
                usage.used_redemption_units = usage
                    .used_redemption_units
                    .checked_sub(units.units())
                    .ok_or_else(|| arithmetic("quota.releaseRedemption"))?;
            }
        }
    }
    if usage.used_subscription_amount() > definition.quota_policy().daily_subscription_amount()
        || usage.used_redemption_units() > definition.quota_policy().daily_redemption_units()
        || usage.used_subscription_amount < 0
        || usage.used_redemption_units < 0
    {
        return Err(invalid_state(
            "quota release produced an invalid usage value",
        ));
    }
    Ok(())
}

fn next_queue_position(
    book: &FundBookV1,
    fund_id: &str,
    side: FundOrderSideV1,
) -> Result<u32, FundError> {
    let queued = book
        .orders
        .values()
        .filter(|order| {
            order.fund_id() == fund_id
                && order.side() == side
                && order.status() == FundOrderStatusV1::Queued
        })
        .count();
    u32::try_from(queued)
        .ok()
        .and_then(|value| value.checked_add(1))
        .ok_or_else(|| limit_error("fund queue position exceeds unsigned 32-bit range"))
}

fn renumber_queues(book: &mut FundBookV1, fund_id: &str) -> Result<(), FundError> {
    for side in [FundOrderSideV1::Subscribe, FundOrderSideV1::Redeem] {
        let mut queued = book
            .orders
            .values()
            .filter(|order| {
                order.fund_id() == fund_id
                    && order.side() == side
                    && order.status() == FundOrderStatusV1::Queued
            })
            .map(|order| (order.submission_sequence(), order.order_id().to_owned()))
            .collect::<Vec<_>>();
        queued.sort_by_key(|(sequence, _)| *sequence);
        for (index, (_, order_id)) in queued.into_iter().enumerate() {
            let position = u32::try_from(index)
                .ok()
                .and_then(|value| value.checked_add(1))
                .ok_or_else(|| limit_error("fund queue position exceeds unsigned 32-bit range"))?;
            book.orders
                .get_mut(&order_id)
                .ok_or_else(|| not_found("orderId", "queued order disappeared"))?
                .set_queue_position(position);
        }
    }
    Ok(())
}

fn ordered_order_ids<F>(
    book: &FundBookV1,
    fund_id: &str,
    cutoff_tick: i64,
    predicate: F,
) -> Vec<String>
where
    F: Fn(FundOrderStatusV1) -> bool,
{
    let mut values = book
        .orders
        .values()
        .filter(|order| {
            order.fund_id() == fund_id
                && order.nav_cutoff_tick() == cutoff_tick
                && predicate(order.status())
        })
        .map(|order| (order.submission_sequence(), order.order_id().to_owned()))
        .collect::<Vec<_>>();
    values.sort_by_key(|(sequence, _)| *sequence);
    values.into_iter().map(|(_, order_id)| order_id).collect()
}

struct ConfirmedQuote {
    confirmed_units: i64,
    gross_cashflow: Money,
    net_cashflow: Money,
    subscription_fee: Option<Money>,
    redemption_fee: Option<Money>,
}

impl ConfirmedQuote {
    fn fee(&self) -> Money {
        self.subscription_fee
            .or(self.redemption_fee)
            .unwrap_or_else(Money::zero)
    }
}

fn quotation(
    definition: &FundDefinitionV1,
    order: &FundOrderV1,
    snapshot: &OfficialNavSnapshotV1,
) -> Result<ConfirmedQuote, FundError> {
    match order.side() {
        FundOrderSideV1::Subscribe => {
            let gross = order
                .accepted_amount()
                .ok_or_else(|| invalid_state("accepted subscription amount is missing"))?;
            let fee = definition.fee_policy().subscription_fee(gross)?;
            let net = gross.checked_sub(fee)?;
            let units = mul_div_floor(net.minor_units(), 1, snapshot.nav().raw())
                .map_err(FundError::from)?;
            if units <= 0 {
                return Err(FundError::new(
                    FundErrorCodeV1::OrderTooSmall,
                    "fundOrder.confirmedUnits",
                    "subscription cannot form at least one fund unit after fees",
                ));
            }
            Quantity::from_units(units)?;
            Ok(ConfirmedQuote {
                confirmed_units: units,
                gross_cashflow: gross,
                net_cashflow: net,
                subscription_fee: Some(fee),
                redemption_fee: None,
            })
        }
        FundOrderSideV1::Redeem => {
            let units = order
                .accepted_units()
                .ok_or_else(|| invalid_state("accepted redemption units are missing"))?;
            let gross =
                mul_div_floor(units.units(), snapshot.nav().raw(), 1).map_err(FundError::from)?;
            if gross <= 0 {
                return Err(FundError::new(
                    FundErrorCodeV1::OrderTooSmall,
                    "fundOrder.grossCashflow",
                    "redemption cannot form a positive cash amount",
                ));
            }
            let gross = Money::from_minor_units(gross);
            let fee = definition.fee_policy().redemption_fee(gross)?;
            let net = gross.checked_sub(fee)?;
            if net.minor_units() < 0 {
                return Err(invalid_state("redemption fee exceeds gross cashflow"));
            }
            Ok(ConfirmedQuote {
                confirmed_units: units.units(),
                gross_cashflow: gross,
                net_cashflow: net,
                subscription_fee: None,
                redemption_fee: Some(fee),
            })
        }
    }
}

fn intent_from_order(order: &FundOrderV1) -> Result<FundSettlementIntentV1, FundError> {
    let confirmed_units = order
        .confirmed_units()
        .ok_or_else(|| invalid_state("confirmed fund units are missing"))?
        .units();
    let nav_snapshot_id = order
        .nav_snapshot_id()
        .ok_or_else(|| invalid_state("confirmed NAV snapshot identity is missing"))?
        .to_owned();
    let confirmed_nav = order
        .confirmed_nav()
        .ok_or_else(|| invalid_state("confirmed NAV is missing"))?;
    let gross = order
        .gross_cashflow()
        .ok_or_else(|| invalid_state("confirmed gross cashflow is missing"))?;
    let net = order
        .net_cashflow()
        .ok_or_else(|| invalid_state("confirmed net cashflow is missing"))?;
    let fee = match order.side() {
        FundOrderSideV1::Subscribe => order
            .subscription_fee()
            .ok_or_else(|| invalid_state("subscription fee is missing"))?,
        FundOrderSideV1::Redeem => order
            .redemption_fee()
            .ok_or_else(|| invalid_state("redemption fee is missing"))?,
    };
    let intent = FundSettlementIntentV1::from_order(
        order,
        confirmed_units,
        nav_snapshot_id,
        confirmed_nav,
        gross,
        fee,
        net,
    )?;
    intent.validate()?;
    Ok(intent)
}

fn validate_source_for_runtime(
    runtime: &FundRuntimeStateV1,
    source: &FundNavSourceV1,
) -> Result<(), FundError> {
    match (runtime.status(), source) {
        (FundTerminationStatusV1::Active, FundNavSourceV1::TerminationMedian { .. }) => {
            Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "navSource",
                "termination median NAV requires an active termination process",
            ))
        }
        (
            FundTerminationStatusV1::TerminationPending,
            FundNavSourceV1::TerminationMedian { termination_id, .. },
        ) if runtime.termination_id() != Some(termination_id.as_str()) => Err(FundError::new(
            FundErrorCodeV1::Conflict,
            "navSource.terminationId",
            "termination median NAV references a different termination identity",
        )),
        (FundTerminationStatusV1::Terminated, _) => Err(invalid_state(
            "a terminated fund cannot receive a new official NAV",
        )),
        _ => Ok(()),
    }
}

fn validate_persisted_source(
    runtime: &FundRuntimeStateV1,
    source: &FundNavSourceV1,
) -> Result<(), FundError> {
    if let FundNavSourceV1::TerminationMedian { termination_id, .. } = source {
        if runtime.termination_id() != Some(termination_id.as_str()) {
            return Err(invalid_state(
                "termination median NAV does not belong to the fund termination",
            ));
        }
    }
    Ok(())
}

fn build_client_index(
    orders: &BTreeMap<String, FundOrderV1>,
) -> Result<BTreeMap<String, String>, FundError> {
    let mut index = BTreeMap::new();
    for order in orders.values() {
        if index
            .insert(
                order.client_request_id().to_owned(),
                order.order_id().to_owned(),
            )
            .is_some()
        {
            return Err(invalid_state("duplicate client request identity"));
        }
    }
    Ok(index)
}

fn derive_order_id(
    account_id: &str,
    fund_id: &str,
    client_request_id: &str,
) -> Result<String, FundError> {
    let mut writer = canonical_writer("SXB_FUND_ORDER_IDENTITY_V1")?;
    hash_text(&mut writer, "accountId", account_id)?;
    hash_text(&mut writer, "fundId", fund_id)?;
    hash_text(&mut writer, "clientRequestId", client_request_id)?;
    Ok(format!("fund-order-{}", &writer.finish_hex()[..32]))
}

fn derive_record_id(record_sequence: u64, payload_hash: &str) -> String {
    format!(
        "fund-event-{record_sequence}-{}",
        &payload_hash[..16.min(payload_hash.len())]
    )
}

fn conflict(field: &'static str, diagnostic: &'static str) -> FundError {
    FundError::new(FundErrorCodeV1::Conflict, field, diagnostic)
}

fn not_found(field: &'static str, diagnostic: &'static str) -> FundError {
    FundError::new(FundErrorCodeV1::NotFound, field, diagnostic)
}

fn invalid_state(diagnostic: &'static str) -> FundError {
    FundError::new(FundErrorCodeV1::InvalidState, "fundBook", diagnostic)
}

fn invalid_record(diagnostic: &'static str) -> FundError {
    FundError::new(FundErrorCodeV1::InvalidState, "fundRecord", diagnostic)
}

fn limit_error(diagnostic: &'static str) -> FundError {
    FundError::new(FundErrorCodeV1::LimitExceeded, "fundBook", diagnostic)
}
