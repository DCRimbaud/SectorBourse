//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/contract_text.rs
//! Crate：sxb-application
//!
//! 职责：
//!   集中校验成交证据和记录使用的可见 ASCII 标识符及小写 SHA-256 引用。
//!
//! 边界与不变量：
//!   只做格式校验，不规范化、不修复输入，也不访问持久化、发布、游戏、UI 或 JNI。
//!
//! 已知风险：
//!   校验范围必须与共享协议合同一致，否则合法输入可能被拒绝或无效输入被放行。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use crate::{ApplicationError, ApplicationErrorCode};

/// 要求可见 ASCII 标识符不超过合同规定的字节上限。
pub(crate) fn require_identifier(
    value: String,
    label: &str,
    maximum: usize,
) -> Result<String, ApplicationError> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(failure(format!(
            "{label} must be visible ASCII without spaces"
        )));
    }
    Ok(value)
}

/// 要求精确的 64 位小写 SHA-256 十六进制引用。
pub(crate) fn require_sha256(value: String, label: &str) -> Result<String, ApplicationError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(failure(format!(
            "{label} must be a lower-case SHA-256 value"
        )));
    }
    Ok(value)
}

fn failure(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::Fill, message)
}
