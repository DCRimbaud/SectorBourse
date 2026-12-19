//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-ledger/src/text.rs
//! Crate：sxb-ledger
//!
//! 职责：
//!   校验账本身份和审计哈希使用的可见 ASCII 与小写 SHA-256 规则。
//!
//! 边界与不变量：
//!   只校验输入，不做规范化、翻译或日志输出。
//!
//! 已知风险：
//!   过度宽松会污染持久化身份，过度收紧会拒绝合法 Java 数据。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00
//! SXB-RUST-FILE-HEADER:END
use crate::{LedgerError, LedgerErrorCode};

pub(crate) fn require_identifier(
    value: String,
    label: &'static str,
    maximum_length: usize,
) -> Result<String, LedgerError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(LedgerError::new(
            LedgerErrorCode::InvalidPosting,
            Some(format!(
                "{label} must be visible ASCII without spaces and at most {maximum_length} bytes"
            )),
        ));
    }
    Ok(value)
}

pub(crate) fn optional_identifier(
    value: Option<String>,
    label: &'static str,
    maximum_length: usize,
) -> Result<Option<String>, LedgerError> {
    value
        .map(|current| require_identifier(current, label, maximum_length))
        .transpose()
}

pub(crate) fn require_sha256(value: String, label: &'static str) -> Result<String, LedgerError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(LedgerError::new(
            LedgerErrorCode::InvalidAuditFence,
            Some(format!("{label} must be lower-case SHA-256")),
        ));
    }
    Ok(value)
}

pub(crate) fn optional_sha256(
    value: Option<String>,
    label: &'static str,
) -> Result<Option<String>, LedgerError> {
    value
        .map(|current| require_sha256(current, label))
        .transpose()
}
