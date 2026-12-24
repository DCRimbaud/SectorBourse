//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-corporate/src/dividend_runtime_codec.rs
//! Crate：sxb-corporate
//!
//! 职责：
//!   严格编解码 NPC 分红 runtime 快照，重建公告、claim、服务日、冻结输入回执、支付回执和入账域 claim。
//!
//! 边界与不变量：
//!   DTO 不绕过 action/claim 构造器；解码要求版本、哈希、claim 所属 action、
//!   receipt 与 registry 闭合；规范的 v1 快照只读迁移并派生显式域 claim；未知字段、重复身份和
//!   非规范字节全部拒绝。
//!
//! 已知风险：
//!   当前快照保存完整 registry 和最新支付回执，不保存完整外部账本历史；外层必须负责
//!   ledger journal、事务提交和物理保存顺序。
//!
//! 最近修改：2026-12-22
//! SXB-RUST-HEADER:END

use std::collections::{BTreeMap, BTreeSet};

use serde::{Deserialize, Serialize};
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};

use crate::dividend::{
    DividendActionStatusV1, DividendActionV1, DividendClaimV1, DividendEntitlementDirectionV1,
    DividendRegistryV1,
};
use crate::dividend_runtime::{
    map_dividend_error, DividendIncomeDomainClaimV1, DividendIncomeDomainKindV1,
    DividendPaymentReceiptV1, DividendPaymentStatusV1, DividendRecordInputReceiptV1,
    DividendRuntimeError, DividendRuntimeErrorCodeV1, DividendRuntimeOwnerV1,
    DIVIDEND_RUNTIME_SCHEMA_VERSION, LEGACY_DIVIDEND_RUNTIME_SCHEMA_VERSION,
};

/// 编码分红运行时快照。
pub fn encode_dividend_runtime_snapshot(
    owner: &DividendRuntimeOwnerV1,
) -> Result<String, DividendRuntimeError> {
    owner.validate()?;
    let document = dividend_runtime_document(owner);
    serde_json::to_string(&document).map_err(|failure| {
        DividendRuntimeError::new(
            DividendRuntimeErrorCodeV1::CanonicalEncoding,
            "dividendRuntimeSnapshot",
            format!("dividend runtime encoding failed: {failure}"),
        )
    })
}

/// 把分红运行时编码为版本化二进制快照。
pub fn encode_dividend_runtime_snapshot_binary(
    owner: &DividendRuntimeOwnerV1,
) -> Result<Vec<u8>, DividendRuntimeError> {
    owner.validate()?;
    let document = dividend_runtime_document(owner);
    encode_binary_snapshot(
        BinarySnapshotKind::DividendRuntime,
        &document,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        DividendRuntimeError::new(
            DividendRuntimeErrorCodeV1::CanonicalEncoding,
            "dividendRuntimeSnapshot",
            format!("dividend runtime binary encoding failed: {failure}"),
        )
    })
}

fn dividend_runtime_document(owner: &DividendRuntimeOwnerV1) -> DividendRuntimeDocument<'_> {
    DividendRuntimeDocument {
        schema_version: owner.schema_version(),
        runtime_id: owner.runtime_id(),
        service_day: owner.service_day(),
        last_record_day: owner.last_record_day(),
        last_payment_day: owner.last_payment_day(),
        actions: owner
            .registry()
            .actions()
            .values()
            .map(ActionDocument::from)
            .collect(),
        claims: owner
            .registry()
            .claims()
            .values()
            .map(ClaimDocument::from)
            .collect(),
        record_receipts: owner
            .record_receipts_for_encoding()
            .values()
            .map(RecordReceiptDocument::from)
            .collect(),
        payment_receipts: owner
            .payment_receipts()
            .values()
            .map(PaymentReceiptDocument::from)
            .collect(),
        domain_claims: Some(
            owner
                .domain_claims_for_encoding()
                .values()
                .map(DomainClaimDocument::from)
                .collect(),
        ),
        state_hash: owner.state_hash(),
    }
}

/// 解码分红 runtime 快照。
pub fn decode_dividend_runtime_snapshot(
    source: &str,
) -> Result<DividendRuntimeOwnerV1, DividendRuntimeError> {
    if source.is_empty() {
        return Err(non_canonical("dividend runtime snapshot is empty"));
    }
    let document: DividendRuntimeDecodeDto = serde_json::from_str(source).map_err(|failure| {
        non_canonical(format!("dividend runtime JSON decoding failed: {failure}"))
    })?;
    let is_legacy = validate_dividend_runtime_header(&document)?;
    if is_legacy {
        let canonical_legacy = serde_json::to_string(&document).map_err(|failure| {
            non_canonical(format!(
                "legacy dividend runtime snapshot serialization failed: {failure}"
            ))
        })?;
        if canonical_legacy != source {
            return Err(non_canonical(
                "legacy dividend runtime snapshot is not in canonical byte form",
            ));
        }
    }
    let owner = rebuild_dividend_runtime_document(document, is_legacy)?;
    if !is_legacy && encode_dividend_runtime_snapshot(&owner)? != source {
        return Err(non_canonical(
            "dividend runtime snapshot is not in canonical byte form",
        ));
    }
    Ok(owner)
}

/// 严格解码版本化二进制分红运行时快照。
pub fn decode_dividend_runtime_snapshot_binary(
    source: &[u8],
) -> Result<DividendRuntimeOwnerV1, DividendRuntimeError> {
    let document: DividendRuntimeDecodeDto = decode_binary_snapshot(
        BinarySnapshotKind::DividendRuntime,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|failure| {
        DividendRuntimeError::new(
            DividendRuntimeErrorCodeV1::CorruptedSnapshot,
            "dividendRuntimeSnapshot",
            format!("dividend runtime binary decoding failed: {failure}"),
        )
    })?;
    let is_legacy = validate_dividend_runtime_header(&document)?;
    rebuild_dividend_runtime_document(document, is_legacy)
}

fn validate_dividend_runtime_header(
    document: &DividendRuntimeDecodeDto,
) -> Result<bool, DividendRuntimeError> {
    let is_legacy = document.schema_version == LEGACY_DIVIDEND_RUNTIME_SCHEMA_VERSION;
    if document.schema_version != DIVIDEND_RUNTIME_SCHEMA_VERSION && !is_legacy {
        return Err(DividendRuntimeError::new(
            DividendRuntimeErrorCodeV1::UnsupportedVersion,
            "dividendRuntimeSnapshot.schemaVersion",
            "dividend runtime snapshot schema is not supported",
        ));
    }
    if is_legacy && document.domain_claims.is_some() {
        return Err(non_canonical(
            "legacy dividend runtime snapshot cannot contain domainClaims",
        ));
    }
    if !is_legacy && document.domain_claims.is_none() {
        return Err(non_canonical(
            "current dividend runtime snapshot requires domainClaims",
        ));
    }
    Ok(is_legacy)
}

fn rebuild_dividend_runtime_document(
    document: DividendRuntimeDecodeDto,
    is_legacy: bool,
) -> Result<DividendRuntimeOwnerV1, DividendRuntimeError> {
    let registry = decode_registry(document.actions, document.claims)?;
    let record_receipts = decode_record_receipts(document.record_receipts)?;
    let payment_receipts = decode_payment_receipts(document.payment_receipts)?;
    if is_legacy {
        return DividendRuntimeOwnerV1::from_legacy_v1_parts(
            document.runtime_id,
            registry,
            document.service_day,
            document.last_record_day,
            document.last_payment_day,
            record_receipts,
            payment_receipts,
            document.state_hash,
        );
    }
    let domain_claims = decode_domain_claims(
        document
            .domain_claims
            .ok_or_else(|| non_canonical("current dividend runtime requires domainClaims"))?,
    )?;
    DividendRuntimeOwnerV1::from_parts(
        document.schema_version,
        document.runtime_id,
        registry,
        document.service_day,
        document.last_record_day,
        document.last_payment_day,
        record_receipts,
        payment_receipts,
        domain_claims,
        document.state_hash,
    )
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DividendRuntimeDocument<'a> {
    schema_version: u32,
    runtime_id: &'a str,
    service_day: Option<u64>,
    last_record_day: Option<u64>,
    last_payment_day: Option<u64>,
    actions: Vec<ActionDocument<'a>>,
    claims: Vec<ClaimDocument<'a>>,
    record_receipts: Vec<RecordReceiptDocument<'a>>,
    payment_receipts: Vec<PaymentReceiptDocument<'a>>,
    domain_claims: Option<Vec<DomainClaimDocument<'a>>>,
    state_hash: &'a str,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ActionDocument<'a> {
    action_id: &'a str,
    company_id: &'a str,
    instrument_id: &'a str,
    announce_day: u64,
    record_day: u64,
    ex_day: u64,
    pay_day: u64,
    amount_per_share_minor_units: i64,
    status: &'a str,
    action_hash: &'a str,
}

impl<'a> From<&'a DividendActionV1> for ActionDocument<'a> {
    fn from(value: &'a DividendActionV1) -> Self {
        Self {
            action_id: value.action_id(),
            company_id: value.company_id(),
            instrument_id: value.instrument_id(),
            announce_day: value.announce_day(),
            record_day: value.record_day(),
            ex_day: value.ex_day(),
            pay_day: value.pay_day(),
            amount_per_share_minor_units: value.amount_per_share().minor_units(),
            status: value.status().persisted_name(),
            action_hash: value.action_hash(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ClaimDocument<'a> {
    claim_id: &'a str,
    action_id: &'a str,
    account_id: &'a str,
    instrument_id: &'a str,
    quantity_units: i64,
    direction: &'a str,
    amount_minor_units: i64,
    record_day: u64,
    claim_hash: &'a str,
}

impl<'a> From<&'a DividendClaimV1> for ClaimDocument<'a> {
    fn from(value: &'a DividendClaimV1) -> Self {
        Self {
            claim_id: value.claim_id(),
            action_id: value.action_id(),
            account_id: value.account_id(),
            instrument_id: value.instrument_id(),
            quantity_units: value.quantity_units(),
            direction: value.direction().persisted_name(),
            amount_minor_units: value.amount().minor_units(),
            record_day: value.record_day(),
            claim_hash: value.claim_hash(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct RecordReceiptDocument<'a> {
    action_id: &'a str,
    record_day: u64,
    input_hash: &'a str,
    claim_ids: &'a [String],
    receipt_hash: &'a str,
}

impl<'a> From<&'a DividendRecordInputReceiptV1> for RecordReceiptDocument<'a> {
    fn from(value: &'a DividendRecordInputReceiptV1) -> Self {
        Self {
            action_id: value.action_id(),
            record_day: value.record_day(),
            input_hash: value.input_hash(),
            claim_ids: value.claim_ids(),
            receipt_hash: value.receipt_hash(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PaymentReceiptDocument<'a> {
    claim_id: &'a str,
    action_id: &'a str,
    ledger_transaction_id: Option<&'a str>,
    status: &'a str,
    previous_cumulative_paid_minor_units: i64,
    cumulative_paid_minor_units: i64,
    payment_amount_minor_units: i64,
    remaining_minor_units: i64,
    observed_day: u64,
    receipt_hash: &'a str,
}

impl<'a> From<&'a DividendPaymentReceiptV1> for PaymentReceiptDocument<'a> {
    fn from(value: &'a DividendPaymentReceiptV1) -> Self {
        Self {
            claim_id: value.claim_id(),
            action_id: value.action_id(),
            ledger_transaction_id: value.ledger_transaction_id(),
            status: value.status().persisted_name(),
            previous_cumulative_paid_minor_units: value
                .previous_cumulative_paid_amount()
                .minor_units(),
            cumulative_paid_minor_units: value.cumulative_paid_amount().minor_units(),
            payment_amount_minor_units: value.payment_amount().minor_units(),
            remaining_minor_units: value.remaining_amount().minor_units(),
            observed_day: value.observed_day(),
            receipt_hash: value.receipt_hash(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DomainClaimDocument<'a> {
    domain: &'a str,
    account_id: &'a str,
    instrument_id: &'a str,
    period: u64,
    owner_id: &'a str,
    record_day: u64,
    pay_day: u64,
    signed_units: i64,
    clean_mark_raw: i64,
    amount_minor_units: i64,
    payable: bool,
    policy_version: &'a str,
    payload_hash: &'a str,
}

impl<'a> From<&'a DividendIncomeDomainClaimV1> for DomainClaimDocument<'a> {
    fn from(value: &'a DividendIncomeDomainClaimV1) -> Self {
        Self {
            domain: value.domain().persisted_name(),
            account_id: value.account_id(),
            instrument_id: value.instrument_id(),
            period: value.period(),
            owner_id: value.owner_id(),
            record_day: value.record_day(),
            pay_day: value.pay_day(),
            signed_units: value.signed_units(),
            clean_mark_raw: value.clean_mark_raw(),
            amount_minor_units: value.amount_minor_units(),
            payable: value.payable(),
            policy_version: value.policy_version(),
            payload_hash: value.payload_hash(),
        }
    }
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DividendRuntimeDecodeDto {
    schema_version: u32,
    runtime_id: String,
    service_day: Option<u64>,
    last_record_day: Option<u64>,
    last_payment_day: Option<u64>,
    actions: Vec<ActionDecodeDto>,
    claims: Vec<ClaimDecodeDto>,
    record_receipts: Vec<RecordReceiptDecodeDto>,
    payment_receipts: Vec<PaymentReceiptDecodeDto>,
    #[serde(skip_serializing_if = "Option::is_none")]
    domain_claims: Option<Vec<DomainClaimDecodeDto>>,
    state_hash: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ActionDecodeDto {
    action_id: String,
    company_id: String,
    instrument_id: String,
    announce_day: u64,
    record_day: u64,
    ex_day: u64,
    pay_day: u64,
    amount_per_share_minor_units: i64,
    status: String,
    action_hash: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ClaimDecodeDto {
    claim_id: String,
    action_id: String,
    account_id: String,
    instrument_id: String,
    quantity_units: i64,
    direction: String,
    amount_minor_units: i64,
    record_day: u64,
    claim_hash: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RecordReceiptDecodeDto {
    action_id: String,
    record_day: u64,
    input_hash: String,
    claim_ids: Vec<String>,
    receipt_hash: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PaymentReceiptDecodeDto {
    claim_id: String,
    action_id: String,
    ledger_transaction_id: Option<String>,
    status: String,
    previous_cumulative_paid_minor_units: i64,
    cumulative_paid_minor_units: i64,
    payment_amount_minor_units: i64,
    remaining_minor_units: i64,
    observed_day: u64,
    receipt_hash: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DomainClaimDecodeDto {
    domain: String,
    account_id: String,
    instrument_id: String,
    period: u64,
    owner_id: String,
    record_day: u64,
    pay_day: u64,
    signed_units: i64,
    clean_mark_raw: i64,
    amount_minor_units: i64,
    payable: bool,
    policy_version: String,
    payload_hash: String,
}

fn decode_registry(
    actions: Vec<ActionDecodeDto>,
    claims: Vec<ClaimDecodeDto>,
) -> Result<DividendRegistryV1, DividendRuntimeError> {
    let mut registry = DividendRegistryV1::empty();
    let mut statuses = BTreeMap::new();
    let mut action_ids = BTreeSet::new();
    for value in actions {
        if !action_ids.insert(value.action_id.clone()) {
            return Err(corrupted("duplicate dividend action identity"));
        }
        let mut action = DividendActionV1::new(
            value.action_id.clone(),
            value.company_id,
            value.instrument_id,
            value.announce_day,
            value.record_day,
            value.ex_day,
            value.pay_day,
            sxb_types::Money::from_minor_units(value.amount_per_share_minor_units),
        )
        .map_err(map_dividend_error)?;
        if action.action_hash() != value.action_hash {
            return Err(corrupted("dividend action hash mismatch"));
        }
        let status = parse_action_status(&value.status)?;
        statuses.insert(value.action_id.clone(), status);
        match status {
            DividendActionStatusV1::Announced => {}
            DividendActionStatusV1::Cancelled => {
                action
                    .cancel(action.announce_day())
                    .map_err(map_dividend_error)?;
            }
            DividendActionStatusV1::Recorded
            | DividendActionStatusV1::Payable
            | DividendActionStatusV1::Paid => {
                action
                    .mark_recorded(action.record_day())
                    .map_err(map_dividend_error)?;
            }
        }
        registry.announce(action).map_err(map_dividend_error)?;
    }
    let mut claim_ids = BTreeSet::new();
    for value in claims {
        if !claim_ids.insert(value.claim_id.clone()) {
            return Err(corrupted("duplicate dividend claim identity"));
        }
        let signed_units = match parse_direction(&value.direction)? {
            DividendEntitlementDirectionV1::Receivable => value.quantity_units,
            DividendEntitlementDirectionV1::Payable => value
                .quantity_units
                .checked_neg()
                .ok_or_else(|| corrupted("claim quantity cannot be negated"))?,
        };
        let generated = registry
            .record_claim(
                &value.action_id,
                &value.account_id,
                &value.instrument_id,
                signed_units,
                value.record_day,
            )
            .map_err(map_dividend_error)?
            .ok_or_else(|| corrupted("snapshot claim hides a zero quantity"))?
            .0;
        if generated.claim_id() != value.claim_id
            || generated.direction() != parse_direction(&value.direction)?
            || generated.quantity_units() != value.quantity_units
            || generated.amount().minor_units() != value.amount_minor_units
            || generated.record_day() != value.record_day
            || generated.claim_hash() != value.claim_hash
        {
            return Err(corrupted(
                "snapshot claim does not match constructor-derived claim",
            ));
        }
    }
    let action_statuses = statuses.into_iter().collect::<Vec<_>>();
    for (action_id, status) in action_statuses {
        match status {
            DividendActionStatusV1::Payable => {
                let pay_day = registry
                    .action(&action_id)
                    .ok_or_else(|| corrupted("snapshot action is missing"))?
                    .pay_day();
                registry
                    .action_mut(&action_id)
                    .ok_or_else(|| corrupted("snapshot action is missing"))?
                    .mark_payable(pay_day)
                    .map_err(map_dividend_error)?;
            }
            DividendActionStatusV1::Paid => {
                let pay_day = registry
                    .action(&action_id)
                    .ok_or_else(|| corrupted("snapshot action is missing"))?
                    .pay_day();
                registry
                    .action_mut(&action_id)
                    .ok_or_else(|| corrupted("snapshot action is missing"))?
                    .mark_payable(pay_day)
                    .map_err(map_dividend_error)?;
                registry
                    .action_mut(&action_id)
                    .ok_or_else(|| corrupted("snapshot action is missing"))?
                    .mark_paid()
                    .map_err(map_dividend_error)?;
            }
            DividendActionStatusV1::Announced
            | DividendActionStatusV1::Recorded
            | DividendActionStatusV1::Cancelled => {}
        }
    }
    Ok(registry)
}

fn decode_record_receipts(
    values: Vec<RecordReceiptDecodeDto>,
) -> Result<BTreeMap<String, DividendRecordInputReceiptV1>, DividendRuntimeError> {
    let mut receipts = BTreeMap::new();
    for value in values {
        let receipt = DividendRecordInputReceiptV1::from_parts(
            value.action_id.clone(),
            value.record_day,
            value.input_hash,
            value.claim_ids,
            value.receipt_hash,
        )?;
        if receipts.insert(value.action_id, receipt).is_some() {
            return Err(corrupted("duplicate record-day receipt identity"));
        }
    }
    Ok(receipts)
}

fn decode_payment_receipts(
    values: Vec<PaymentReceiptDecodeDto>,
) -> Result<BTreeMap<String, DividendPaymentReceiptV1>, DividendRuntimeError> {
    let mut receipts = BTreeMap::new();
    for value in values {
        let receipt = DividendPaymentReceiptV1::from_parts(
            value.claim_id.clone(),
            value.action_id,
            value.ledger_transaction_id,
            parse_payment_status(&value.status)?,
            value.previous_cumulative_paid_minor_units,
            value.cumulative_paid_minor_units,
            value.payment_amount_minor_units,
            value.remaining_minor_units,
            value.observed_day,
            value.receipt_hash,
        )?;
        if receipts.insert(value.claim_id, receipt).is_some() {
            return Err(corrupted("duplicate payment receipt identity"));
        }
    }
    Ok(receipts)
}

fn decode_domain_claims(
    values: Vec<DomainClaimDecodeDto>,
) -> Result<
    BTreeMap<crate::dividend_runtime::DividendIncomeDomainKeyV1, DividendIncomeDomainClaimV1>,
    DividendRuntimeError,
> {
    let mut claims = BTreeMap::new();
    for value in values {
        let claim = DividendIncomeDomainClaimV1::from_parts(
            parse_domain_kind(&value.domain)?,
            value.account_id,
            value.instrument_id,
            value.period,
            value.owner_id,
            value.record_day,
            value.pay_day,
            value.signed_units,
            value.clean_mark_raw,
            value.amount_minor_units,
            value.payable,
            value.policy_version,
            value.payload_hash,
        )?;
        let key = claim.key()?;
        if claims.insert(key, claim).is_some() {
            return Err(corrupted(
                "duplicate dividend income domain claim account, instrument and period",
            ));
        }
    }
    Ok(claims)
}

fn parse_action_status(value: &str) -> Result<DividendActionStatusV1, DividendRuntimeError> {
    match value {
        "ANNOUNCED" => Ok(DividendActionStatusV1::Announced),
        "RECORDED" => Ok(DividendActionStatusV1::Recorded),
        "PAYABLE" => Ok(DividendActionStatusV1::Payable),
        "PAID" => Ok(DividendActionStatusV1::Paid),
        "CANCELLED" => Ok(DividendActionStatusV1::Cancelled),
        _ => Err(corrupted("unknown dividend action status")),
    }
}

fn parse_direction(value: &str) -> Result<DividendEntitlementDirectionV1, DividendRuntimeError> {
    match value {
        "RECEIVABLE" => Ok(DividendEntitlementDirectionV1::Receivable),
        "PAYABLE" => Ok(DividendEntitlementDirectionV1::Payable),
        _ => Err(corrupted("unknown dividend claim direction")),
    }
}

fn parse_payment_status(value: &str) -> Result<DividendPaymentStatusV1, DividendRuntimeError> {
    match value {
        "FAILED" => Ok(DividendPaymentStatusV1::Failed),
        "PARTIALLY_PAID" => Ok(DividendPaymentStatusV1::PartiallyPaid),
        "PAID" => Ok(DividendPaymentStatusV1::Paid),
        _ => Err(corrupted("unknown dividend payment status")),
    }
}

fn parse_domain_kind(value: &str) -> Result<DividendIncomeDomainKindV1, DividendRuntimeError> {
    match value {
        "MONTHLY_REPORT" => Ok(DividendIncomeDomainKindV1::MonthlyReport),
        "EXPLICIT_DIVIDEND" => Ok(DividendIncomeDomainKindV1::ExplicitDividend),
        _ => Err(corrupted("unknown dividend income domain kind")),
    }
}

fn non_canonical(diagnostic: impl Into<String>) -> DividendRuntimeError {
    DividendRuntimeError::new(
        DividendRuntimeErrorCodeV1::NonCanonicalJson,
        "dividendRuntimeSnapshot",
        diagnostic,
    )
}

fn corrupted(diagnostic: &'static str) -> DividendRuntimeError {
    DividendRuntimeError::new(
        DividendRuntimeErrorCodeV1::CorruptedSnapshot,
        "dividendRuntimeSnapshot",
        diagnostic,
    )
}
