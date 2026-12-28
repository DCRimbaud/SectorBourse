//! live runtime 错误响应的 Rust 单源契约。
//!
//! 职责：把稳定诊断码映射为严重度、可恢复性、重试语义、玩家文案键和订单原因码，
//! 并为每次错误响应生成不截断的操作标识。
//!
//! 边界：只描述协议错误含义，不读取或修改金融状态；未知诊断码必须 fail-closed。

use crate::live_runtime_operation_context::current_operation_id;
use std::sync::{Mutex, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};

/// 错误响应的严重度；由 Rust 统一决定，Java 不再按诊断码猜测。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(super) enum LiveErrorSeverity {
    /// 可拒绝当前操作但仍可继续使用同一 authority。
    Error,
    /// 当前协议、完整性或生命周期已不可信，必须停止写入并进入恢复。
    Critical,
}

impl LiveErrorSeverity {
    pub(super) const fn as_str(self) -> &'static str {
        match self {
            Self::Error => "ERROR",
            Self::Critical => "CRITICAL",
        }
    }
}

/// 调用方在失败后允许采取的最高恢复动作。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(super) enum LiveErrorRecoverability {
    /// authority 仍健康，只需拒绝当前操作。
    Recoverable,
    /// 必须重新读取快照、恢复或重建当前 runtime。
    RecoveryRequired,
    /// 当前会话或协议已不可继续使用，必须关闭并重新初始化。
    Fatal,
}

impl LiveErrorRecoverability {
    pub(super) const fn as_str(self) -> &'static str {
        match self {
            Self::Recoverable => "RECOVERABLE",
            Self::RecoveryRequired => "RECOVERY_REQUIRED",
            Self::Fatal => "FATAL",
        }
    }
}

/// Rust 返回给 Java 宿主的不可重解释错误契约。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(super) struct LiveErrorContract {
    severity: LiveErrorSeverity,
    recoverability: LiveErrorRecoverability,
    retryable: bool,
    player_message_key: &'static str,
    domain_reason_code: Option<&'static str>,
}

impl LiveErrorContract {
    /// 返回错误严重度。
    pub(super) const fn severity(self) -> LiveErrorSeverity {
        self.severity
    }

    /// 返回调用方允许执行的恢复级别。
    pub(super) const fn recoverability(self) -> LiveErrorRecoverability {
        self.recoverability
    }

    /// 返回相同业务操作是否可在刷新观察后重试。
    pub(super) const fn retryable(self) -> bool {
        self.retryable
    }

    /// 返回本地化文案键；不携带原始异常文本或业务载荷。
    pub(super) const fn player_message_key(self) -> &'static str {
        self.player_message_key
    }

    /// 返回订单域稳定原因码；非订单可恢复错误为空。
    pub(super) const fn domain_reason_code(self) -> Option<&'static str> {
        self.domain_reason_code
    }
}

const PLAYER_READ_FAILED: &str = "sxb.error.ui.read_failed";
const PLAYER_STALE_SNAPSHOT: &str = "sxb.error.ui.stale_snapshot";
const PLAYER_RECOVERY_REQUIRED: &str = "sxb.error.ui.recovery_required";
const PLAYER_INCONSISTENT_SNAPSHOT: &str = "sxb.error.ui.inconsistent_snapshot";

const ORDER_STALE_VERSION: &str = "STALE_VERSION";
const ORDER_INSTRUMENT_NOT_TRADABLE: &str = "INSTRUMENT_NOT_TRADABLE";
const ORDER_INVALID_COMMAND: &str = "INVALID_COMMAND";
const ORDER_INSUFFICIENT_CASH: &str = "INSUFFICIENT_CASH";
const ORDER_INSUFFICIENT_POSITION: &str = "INSUFFICIENT_POSITION";
const ORDER_INSUFFICIENT_MARGIN: &str = "INSUFFICIENT_MARGIN";
const ORDER_IDEMPOTENCY_CONFLICT: &str = "IDEMPOTENCY_CONFLICT";
const ORDER_LEDGER_REJECTED: &str = "LEDGER_REJECTED";
const ORDER_RESERVATION_REJECTED: &str = "RESERVATION_REJECTED";
const ORDER_ACCOUNT_INDEBTED: &str = "ACCOUNT_INDEBTED";

const fn recoverable(
    player_message_key: &'static str,
    domain_reason_code: &'static str,
) -> LiveErrorContract {
    LiveErrorContract {
        severity: LiveErrorSeverity::Error,
        recoverability: LiveErrorRecoverability::Recoverable,
        retryable: false,
        player_message_key,
        domain_reason_code: Some(domain_reason_code),
    }
}

const fn recoverable_retryable(
    player_message_key: &'static str,
    domain_reason_code: &'static str,
) -> LiveErrorContract {
    LiveErrorContract {
        severity: LiveErrorSeverity::Error,
        recoverability: LiveErrorRecoverability::Recoverable,
        retryable: true,
        player_message_key,
        domain_reason_code: Some(domain_reason_code),
    }
}

const fn recovery_required(player_message_key: &'static str, retryable: bool) -> LiveErrorContract {
    LiveErrorContract {
        severity: LiveErrorSeverity::Critical,
        recoverability: LiveErrorRecoverability::RecoveryRequired,
        retryable,
        player_message_key,
        domain_reason_code: None,
    }
}

const fn fatal(player_message_key: &'static str) -> LiveErrorContract {
    LiveErrorContract {
        severity: LiveErrorSeverity::Critical,
        recoverability: LiveErrorRecoverability::Fatal,
        retryable: false,
        player_message_key,
        domain_reason_code: None,
    }
}

/// 将稳定诊断码映射到唯一错误契约；未登记码绝不默认可恢复。
pub(super) fn live_error_contract(diagnostic_code: &str) -> LiveErrorContract {
    match diagnostic_code {
        "SXB-JAVA-LIVE-STATE-FENCE"
        | "SXB-LIVE-COMMAND"
        | "SXB-LIVE-HANDLE-SEQUENCE"
        | "SXB-LIVE-HANDLE-GENERATION"
        | "SXB-LIVE-REPLAY-CONFLICT" => {
            recoverable_retryable(PLAYER_STALE_SNAPSHOT, ORDER_STALE_VERSION)
        }
        "SXB-LIVE-QUOTE-STALE" => {
            recoverable_retryable(PLAYER_STALE_SNAPSHOT, ORDER_INSTRUMENT_NOT_TRADABLE)
        }
        "SXB-LIVE-MARKET"
        | "SXB-LIVE-INSTRUMENT"
        | "SXB-LIVE-CIRCUIT-BREAKER"
        | "SXB-LIVE-LIFECYCLE-INVALID" => {
            recoverable(PLAYER_READ_FAILED, ORDER_INSTRUMENT_NOT_TRADABLE)
        }
        "SXB-LIVE-INSUFFICIENT-CASH" => recoverable(PLAYER_READ_FAILED, ORDER_INSUFFICIENT_CASH),
        "SXB-LIVE-INSUFFICIENT-POSITION" => {
            recoverable(PLAYER_READ_FAILED, ORDER_INSUFFICIENT_POSITION)
        }
        "SXB-LIVE-INSUFFICIENT-MARGIN" => {
            recoverable(PLAYER_READ_FAILED, ORDER_INSUFFICIENT_MARGIN)
        }
        // 欠款是正常业务拒绝而非协议/完整性故障；登记为可恢复原因，避免关闭整个 authority。
        "SXB-LIVE-ACCOUNT-INDEBTED" => recoverable(PLAYER_READ_FAILED, ORDER_ACCOUNT_INDEBTED),
        "SXB-LIVE-IDEMPOTENCY" => recoverable(PLAYER_READ_FAILED, ORDER_IDEMPOTENCY_CONFLICT),
        "SXB-LIVE-LEDGER" => recoverable(PLAYER_READ_FAILED, ORDER_LEDGER_REJECTED),
        "SXB-LIVE-ORDER-TYPE" | "SXB-LIVE-ORDER" | "SXB-LIVE-OVERFLOW" | "SXB-LIVE-REQUEST" => {
            recoverable(PLAYER_READ_FAILED, ORDER_INVALID_COMMAND)
        }
        "SXB-LIVE-OPERATION-CONTEXT-REQUEST"
        | "SXB-LIVE-OPERATION-CONTEXT-VERSION"
        | "SXB-LIVE-OPERATION-CONTEXT-ATTEMPT" => {
            recoverable(PLAYER_READ_FAILED, ORDER_INVALID_COMMAND)
        }
        "SXB-LIVE-POSITION"
        | "SXB-LIVE-INSUFFICIENT-BORROW"
        | "SXB-LIVE-RISK"
        | "SXB-LIVE-COMMAND-REJECTED"
        | "SXB-LIVE-ACCOUNT-LEDGER"
        | "SXB-LIVE-ACCOUNT-UNKNOWN"
        | "SXB-LIVE-BORROW-ACCOUNT"
        | "SXB-LIVE-BORROW-CAPACITY"
        | "SXB-LIVE-BORROW-FILTER"
        | "SXB-LIVE-BORROW-OVERFLOW"
        | "SXB-LIVE-COMMODITY"
        | "SXB-LIVE-COMMODITY-CONTRACT"
        | "SXB-LIVE-COMMODITY-KEY"
        | "SXB-LIVE-COMMODITY-MARK"
        | "SXB-LIVE-COMMODITY-QUANTITY"
        | "SXB-LIVE-COMMODITY-REQUEST"
        | "SXB-LIVE-COMMODITY-SCHEMA"
        | "SXB-LIVE-COMMODITY-SIDE"
        | "SXB-LIVE-COMMODITY-TIME"
        | "SXB-LIVE-DEBT-AMOUNT"
        | "SXB-LIVE-DIVIDEND"
        | "SXB-LIVE-DIVIDEND-RUNTIME-REQUIRED"
        | "SXB-LIVE-DIVIDEND-SETTLEMENT"
        | "SXB-LIVE-FUND"
        | "SXB-LIVE-FUND-RUNTIME-REQUIRED"
        | "SXB-LIVE-OFFICIAL-CLOSE-HISTORY"
        | "SXB-LIVE-OFFICIAL-CLOSE-INSTRUMENT"
        | "SXB-LIVE-OFFICIAL-CLOSE-WINDOW"
        | "SXB-LIVE-ORDER-ACCOUNT"
        | "SXB-LIVE-ORDER-FILTER"
        | "SXB-LIVE-ORDER-INSTRUMENT"
        | "SXB-LIVE-ORDER-RESERVATION"
        | "SXB-LIVE-ORDER-UNKNOWN"
        | "SXB-LIVE-PRODUCT-CATALOG"
        | "SXB-LIVE-PRODUCT-CATALOG-OBSERVATION"
        | "SXB-LIVE-PRODUCT-CATALOG-POLICY"
        | "SXB-LIVE-PRODUCT-CONTRACT"
        | "SXB-LIVE-PRODUCT-INDEX"
        | "SXB-LIVE-PRODUCT-QUOTE"
        | "SXB-LIVE-PRODUCT-QUOTE-CATALOG"
        | "SXB-LIVE-READ-ACCOUNT"
        | "SXB-LIVE-READ-INSTRUMENT"
        | "SXB-LIVE-READ-LEDGER"
        | "SXB-LIVE-READ-ORDER"
        | "SXB-LIVE-RISK-ACCOUNT"
        | "SXB-LIVE-RISK-BREAKER"
        | "SXB-LIVE-RISK-INPUT"
        | "SXB-LIVE-RISK-MARK"
        | "SXB-LIVE-RISK-POLICY" => recoverable(PLAYER_READ_FAILED, ORDER_RESERVATION_REJECTED),
        "SXB-LIVE-SNAPSHOT"
        | "SXB-LIVE-CANONICAL"
        | "SXB-LIVE-DIVIDEND-HASH"
        | "SXB-LIVE-FUND-HASH"
        | "SXB-LIVE-PRODUCT-CATALOG-HASH"
        | "SXB-LIVE-PRODUCT-QUOTE-HASH"
        | "SXB-LIVE-RISK-OVERFLOW" => recovery_required(PLAYER_INCONSISTENT_SNAPSHOT, false),
        "SXB-LIVE-ABI-PANIC"
        | "SXB-LIVE-RECOVERY"
        | "SXB-LIVE-RECOVERY-REQUIRED"
        | "SXB-LIVE-ATOMIC"
        | "SXB-LIVE-INTERNAL"
        | "SXB-LIVE-RISK-INTERNAL"
        | "SXB-LIVE-BORROW-SNAPSHOT"
        | "SXB-LIVE-ACCOUNT-SERIALIZE"
        | "SXB-LIVE-BORROW-SERIALIZE"
        | "SXB-LIVE-DEBT-SERIALIZE"
        | "SXB-LIVE-DIVIDEND-CAPACITY"
        | "SXB-LIVE-FUND-CAPACITY"
        | "SXB-LIVE-OFFICIAL-CLOSE-SERIALIZE"
        | "SXB-LIVE-ORDER-SERIALIZE"
        | "SXB-LIVE-PRODUCT-CATALOG-CAPACITY"
        | "SXB-LIVE-PRODUCT-QUOTE-CAPACITY"
        | "SXB-LIVE-READ-OVERFLOW"
        | "SXB-LIVE-READ-SERIALIZE"
        | "SXB-LIVE-RISK-SERIALIZE"
        | "SXB-LIVE-SERIALIZE"
        | "SXB-LIVE-SHORT-SERIALIZE" => recovery_required(PLAYER_RECOVERY_REQUIRED, false),
        "SXB-LIVE-CAPACITY"
        | "SXB-LIVE-CONFIG"
        | "SXB-LIVE-DUPLICATE-ACCOUNT"
        | "SXB-LIVE-DUPLICATE-INSTRUMENT"
        | "SXB-LIVE-GENERATION"
        | "SXB-LIVE-HANDLE-CAPACITY"
        | "SXB-LIVE-HANDLE-CLOSED"
        | "SXB-LIVE-HANDLE-EXHAUSTED"
        | "SXB-LIVE-HANDLE-NOT-FOUND"
        | "SXB-LIVE-HANDLE-REENTRANT"
        | "SXB-LIVE-HANDLE-THREAD"
        | "SXB-LIVE-SEQUENCE"
        | "SXB-LIVE-COMPANY-REKEY"
        | "SXB-LIVE-COMPANY-REKEY-PANIC"
        | "SXB-LIVE-TEST" => fatal(PLAYER_RECOVERY_REQUIRED),
        _ => fatal(PLAYER_RECOVERY_REQUIRED),
    }
}

/// 错误总数没有业务上限；按 36 进制递增，避免固定宽度计数器回绕后复用操作 ID。
fn next_operation_id() -> String {
    static PROCESS_NONCE: OnceLock<String> = OnceLock::new();
    static COUNTER: OnceLock<Mutex<Vec<u8>>> = OnceLock::new();
    let nonce = PROCESS_NONCE.get_or_init(|| {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map_or(0, |duration| duration.as_nanos());
        format!("{:x}-{nanos:x}", std::process::id())
    });
    let mut digits = COUNTER
        .get_or_init(|| Mutex::new(vec![1]))
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    for digit in digits.iter_mut() {
        if *digit < 35 {
            *digit = (*digit).saturating_add(1);
            break;
        }
        *digit = 0;
    }
    if digits.iter().all(|digit| *digit == 0) {
        digits.push(1);
    }
    let mut counter = String::with_capacity(digits.len());
    for digit in digits.iter().rev() {
        counter.push(char::from_digit(u32::from(*digit), 36).unwrap_or('0'));
    }
    format!("sxb-op-{nonce}-{counter}")
}

/// 为失败响应构造 Rust 单源契约和本次操作标识。
pub(super) fn attach_error_contract(code: &'static str) -> (LiveErrorContract, String) {
    (
        live_error_contract(code),
        current_operation_id().unwrap_or_else(next_operation_id),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::live_runtime_handle::{LiveFailure, LiveHandleResponse};

    #[test]
    fn contract_projects_recoverable_domain_and_critical_integrity_failures() {
        let cash = live_error_contract("SXB-LIVE-INSUFFICIENT-CASH");
        assert_eq!(cash.severity(), LiveErrorSeverity::Error);
        assert_eq!(cash.recoverability(), LiveErrorRecoverability::Recoverable);
        assert!(!cash.retryable());
        assert_eq!(cash.player_message_key(), PLAYER_READ_FAILED);
        assert_eq!(cash.domain_reason_code(), Some(ORDER_INSUFFICIENT_CASH));

        let indebted = live_error_contract("SXB-LIVE-ACCOUNT-INDEBTED");
        assert_eq!(indebted.severity(), LiveErrorSeverity::Error);
        assert_eq!(
            indebted.recoverability(),
            LiveErrorRecoverability::Recoverable
        );
        assert!(!indebted.retryable());
        assert_eq!(indebted.domain_reason_code(), Some("ACCOUNT_INDEBTED"));

        let stale = live_error_contract("SXB-LIVE-HANDLE-SEQUENCE");
        assert!(stale.retryable());
        assert_eq!(stale.domain_reason_code(), Some(ORDER_STALE_VERSION));

        let panic = live_error_contract("SXB-LIVE-ABI-PANIC");
        assert_eq!(panic.severity(), LiveErrorSeverity::Critical);
        assert_eq!(
            panic.recoverability(),
            LiveErrorRecoverability::RecoveryRequired
        );
        assert!(!panic.retryable());
        assert_eq!(panic.player_message_key(), PLAYER_RECOVERY_REQUIRED);
    }

    #[test]
    fn unknown_diagnostic_code_fails_closed() {
        let unknown = live_error_contract("SXB-LIVE-UNREGISTERED-CODE");
        assert_eq!(unknown.severity(), LiveErrorSeverity::Critical);
        assert_eq!(unknown.recoverability(), LiveErrorRecoverability::Fatal);
        assert!(!unknown.retryable());
        assert_eq!(unknown.player_message_key(), PLAYER_RECOVERY_REQUIRED);
        assert_eq!(unknown.domain_reason_code(), None);
    }

    #[test]
    fn failure_response_serializes_complete_contract_and_unique_operation_id() {
        let first = serde_json::to_value(LiveHandleResponse::failure(
            None,
            LiveFailure::new("SXB-LIVE-INSUFFICIENT-CASH"),
        ))
        .expect("serialize first failure");
        let second = serde_json::to_value(LiveHandleResponse::failure(
            None,
            LiveFailure::new("SXB-LIVE-INSUFFICIENT-CASH"),
        ))
        .expect("serialize second failure");
        assert_eq!(first["status"], "ERROR");
        assert_eq!(first["diagnosticCode"], "SXB-LIVE-INSUFFICIENT-CASH");
        assert_eq!(first["severity"], "ERROR");
        assert_eq!(first["recoverability"], "RECOVERABLE");
        assert_eq!(first["retryable"], false);
        assert_eq!(first["playerMessageKey"], PLAYER_READ_FAILED);
        assert_eq!(first["domainReasonCode"], "INSUFFICIENT_CASH");
        let first_id = first["operationId"].as_str().expect("operation id");
        let second_id = second["operationId"].as_str().expect("operation id");
        assert!(first_id.starts_with("sxb-op-"));
        assert_ne!(first_id, second_id);
    }

    #[test]
    fn contextual_failure_and_success_share_request_identity() {
        let operation = sxb_operation_context::OperationId::derive_v1(
            sxb_operation_context::Origin::UiClick,
            "diag02/error-contract/1",
        )
        .expect("operation id");
        let first = crate::live_runtime_operation_context::OperationIdentity::from_parts(
            sxb_operation_context::Origin::UiClick,
            operation.as_str(),
            1,
        )
        .expect("attempt one");
        let second = crate::live_runtime_operation_context::OperationIdentity::from_parts(
            sxb_operation_context::Origin::UiClick,
            operation.as_str(),
            2,
        )
        .expect("attempt two");
        let _guard = crate::live_runtime_operation_context::enter(first.clone());
        let failure = serde_json::to_value(LiveHandleResponse::failure(
            None,
            LiveFailure::new("SXB-LIVE-INSUFFICIENT-CASH"),
        ))
        .expect("serialize failure");
        assert_eq!(
            failure["operationContext"]["operationId"],
            operation.as_str()
        );
        assert_eq!(
            failure["operationContext"]["attemptId"],
            first.response_view("SXB-LIVE-INSUFFICIENT-CASH").attempt_id
        );
        assert_eq!(failure["operationId"], operation.as_str());
        let incident = failure["operationContext"]["incidentId"].clone();
        drop(_guard);

        let _guard = crate::live_runtime_operation_context::enter(second.clone());
        let retry = serde_json::to_value(LiveHandleResponse::failure(
            None,
            LiveFailure::new("SXB-LIVE-INSUFFICIENT-CASH"),
        ))
        .expect("serialize retry");
        assert_eq!(retry["operationContext"]["operationId"], operation.as_str());
        assert_ne!(
            retry["operationContext"]["attemptId"],
            failure["operationContext"]["attemptId"]
        );
        assert_eq!(retry["operationContext"]["incidentId"], incident);
        let success = serde_json::to_value(LiveHandleResponse::success(
            "READ_VIEW",
            1,
            super::super::Observation {
                sequence: 1,
                generation: "0000000001".to_owned(),
                day_id: 1,
                tick: 0,
                ledger_tick: 0,
                state_hash: "0".repeat(64),
            },
            None,
            None,
        ))
        .expect("serialize success");
        assert_eq!(
            success["operationContext"]["attemptId"],
            second.response_view("SXB-LIVE-SUCCESS").attempt_id
        );
        assert!(success.get("operationId").is_none());
        drop(_guard);
    }
}
