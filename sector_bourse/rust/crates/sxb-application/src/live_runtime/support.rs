//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/live_runtime/support.rs
//! Crate：sxb-application
//!
//! 职责：
//!   运行时稳定身份、失败构造与通用校验辅助。
//!
//! 边界与不变量：
//!   仅通过 LiveCashStockRuntimeV1 的单一事务 facade 调用；方法在同一候选状态上校验并提交，
//!   失败不得留下半状态，公开类型与序列化格式由父模块统一维护。
//!
//! 最近修改：2026-12-24
//! SXB-RUST-FILE-HEADER:END

use super::*;

pub(super) fn require_identifier(
    value: String,
    label: &str,
    maximum: usize,
) -> Result<String, LiveRuntimeError> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            format!("{label} must be visible ASCII without spaces"),
        ));
    }
    Ok(value)
}
pub(super) fn require_commodity_long(
    side: CommodityPositionSideV1,
) -> Result<(), LiveRuntimeError> {
    if side != CommodityPositionSideV1::Long {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "commodity cash trading currently supports LONG only",
        ));
    }
    Ok(())
}
pub(super) fn stable_id(prefix: &str, parts: &[&str]) -> String {
    let token = stable_token(prefix, parts);
    format!("{prefix}-{}", &token[..40])
}
pub(super) fn liquidation_order_key(plan_id: &str, batch_sequence: u64) -> String {
    stable_id("liquidation-order", &[plan_id, &batch_sequence.to_string()])
}
pub(super) fn stock_borrow_pool_id(instrument_id: &str) -> String {
    stable_id("borrow-pool", &[instrument_id])
}
pub(super) fn automatic_buy_in_evidence(borrow_id: &str, deadline_tick: i64) -> String {
    stable_token("auto-buy-in", &[borrow_id, &deadline_tick.to_string()])
}
pub(super) fn is_equity_instrument(instrument_id: &str) -> bool {
    instrument_id.starts_with("equity:") || instrument_id.starts_with("eq.")
}
pub(super) fn is_workflow_termination_transaction(transaction: &LedgerTransaction) -> bool {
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
        && transaction.settlement_cashflow_version() == Some(1)
}
pub(super) fn is_abi6_legacy_termination_transaction(transaction: &LedgerTransaction) -> bool {
    transaction.kind() == LedgerTransactionKind::TerminationSettlement
        && transaction
            .source_event_id()
            .and_then(|value| value.strip_prefix(ABI6_LEGACY_TERMINATION_EVENT_PREFIX))
            .is_some_and(is_lower_hex_64)
}
pub(super) fn is_lower_hex_64(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}
pub(super) fn stable_token(prefix: &str, parts: &[&str]) -> String {
    let mut digest = Sha256::new();
    for part in std::iter::once(&prefix).chain(parts.iter()) {
        digest.update(u64::try_from(part.len()).unwrap_or(u64::MAX).to_be_bytes());
        digest.update(part.as_bytes());
    }
    let bytes = digest.finalize();
    let mut output = String::with_capacity(64);
    for byte in bytes {
        output.push(char::from_digit(u32::from(byte >> 4), 16).unwrap_or('0'));
        output.push(char::from_digit(u32::from(byte & 0x0f), 16).unwrap_or('0'));
    }
    output
}
pub(super) fn child(code: LiveRuntimeErrorCode, error: impl Display) -> LiveRuntimeError {
    failure(code, error.to_string())
}
/// tick 回执的证据集合使用稳定字典序；fill-10 与 fill-9 不能按生成顺序直接写入。
pub(super) fn sorted_evidence_ids(mut values: Vec<String>) -> Vec<String> {
    values.sort();
    values
}
pub(super) fn sorted_unique_evidence_ids(mut values: Vec<String>) -> Vec<String> {
    values.sort();
    values.dedup();
    values
}
pub(super) fn validate_commodity_contract_owner(
    account_ids: &BTreeSet<String>,
    day_id: u64,
    contract_policy: &CommodityContractPolicyV1,
    margin_policy: &CommodityMarginPolicyV1,
    book: &CommodityContractBookV1,
) -> Result<CommodityContractBookV1, LiveRuntimeError> {
    if contract_policy.margin_policy_id() != margin_policy.policy_id() {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidConfig,
            "commodity contract policy and margin policy identities disagree",
        ));
    }
    let encoded =
        encode_commodity_contract_book(&CommodityContractBookSnapshotV1::new(book.clone()))
            .map_err(|error| {
                child(
                    LiveRuntimeErrorCode::InvalidConfig,
                    format!("commodity contract book is not canonical: {error}"),
                )
            })?;
    let decoded = decode_commodity_contract_book(&encoded)
        .map_err(|error| {
            child(
                LiveRuntimeErrorCode::InvalidConfig,
                format!("commodity contract book cannot be restored: {error}"),
            )
        })?
        .into_book();
    if decoded.current_game_day() > day_id {
        return Err(failure(
            LiveRuntimeErrorCode::SnapshotMismatch,
            "commodity contract book game day exceeds the live runtime day",
        ));
    }
    for position in decoded.positions().values() {
        if !account_ids.contains(position.account_id())
            || position.margin_policy_id() != margin_policy.policy_id()
            || position.margin_policy_hash() != margin_policy.policy_hash()
            || position.contract().margin_policy_id() != margin_policy.policy_id()
        {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                format!(
                    "commodity position {} is outside the runtime account or policy",
                    position.position_id()
                ),
            ));
        }
    }
    for intent in decoded.intents().values() {
        if !account_ids.contains(intent.account_id())
            || intent.margin_policy_id() != margin_policy.policy_id()
            || intent.margin_policy_hash() != margin_policy.policy_hash()
        {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                format!(
                    "commodity intent {} is outside the runtime account or policy",
                    intent.intent_id()
                ),
            ));
        }
    }
    for expiry in decoded.expiries().values() {
        if !account_ids.contains(expiry.account_id()) {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                format!(
                    "commodity expiry {} is outside the runtime account registry",
                    expiry.account_id()
                ),
            ));
        }
    }
    Ok(decoded)
}
pub(super) fn short_trade_failure(error: ShortTradeError) -> LiveRuntimeError {
    let code = match error.code() {
        ShortTradeErrorCode::InsufficientCash => LiveRuntimeErrorCode::InsufficientCash,
        _ => LiveRuntimeErrorCode::InvalidCommand,
    };
    failure(code, error.to_string())
}
pub(super) fn failure(
    code: LiveRuntimeErrorCode,
    diagnostic: impl Into<String>,
) -> LiveRuntimeError {
    LiveRuntimeError::new(code, diagnostic)
}
