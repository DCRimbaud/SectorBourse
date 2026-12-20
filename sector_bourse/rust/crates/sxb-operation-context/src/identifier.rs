//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-operation-context/src/identifier.rs
//! Crate：sxb-operation-context
//!
//! 职责：
//!   定义 OperationId、AttemptId 与 IncidentId 的有界可见 ASCII 值类型，并按领域分离规则
//!   确定性地派生稳定身份。
//!
//! 边界与不变量：
//!   每个标识符都非空、无空格、只含 0x21..=0x7e ASCII 字节且不超过对应上限。
//!   attemptId 仅由 operationId 与 attemptNumber 派生；派生结果使用完整 64 位小写十六进制
//!   SHA-256 摘要，不截断、不使用计数器。
//!
//! 失败语义：
//!   原始标识非法、尝试号为零或规范写入失败时返回稳定错误，不生成部分身份。
//!
//! 已知风险：
//!   派生 ID 的跨操作隔离依赖完整 SHA-256 的抗碰撞性；修改领域标签、字段顺序或摘要截断
//!   都会改变既有身份契约。
//!
//! 最近修改：2026-12-19 21:38:16 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::{OperationContextError, OperationContextErrorCode, Origin};
use std::fmt::{Display, Formatter};
use std::str::FromStr;
use sxb_canonical::CanonicalWriter;

/// OperationId 的稳定派生前缀。
pub const OPERATION_ID_PREFIX: &str = "sxb-op-v1-";
/// AttemptId 的稳定派生前缀。
pub const ATTEMPT_ID_PREFIX: &str = "sxb-attempt-v1-";
/// IncidentId 的稳定派生前缀。
pub const INCIDENT_ID_PREFIX: &str = "sxb-incident-v1-";

/// OperationId 允许的最大 UTF-8 字节数。
pub const MAX_OPERATION_ID_BYTES: usize = 160;
/// AttemptId 允许的最大 UTF-8 字节数。
pub const MAX_ATTEMPT_ID_BYTES: usize = 128;
/// IncidentId 允许的最大 UTF-8 字节数。
pub const MAX_INCIDENT_ID_BYTES: usize = 160;
/// 逻辑操作键允许的最大 UTF-8 字节数。
pub const MAX_LOGICAL_KEY_BYTES: usize = 256;
/// incident 失败码允许的最大 UTF-8 字节数。
pub const MAX_FAILURE_CODE_BYTES: usize = 96;

const OPERATION_ID_DOMAIN: &str = "SXB_OPERATION_ID_V1";
const ATTEMPT_ID_DOMAIN: &str = "SXB_ATTEMPT_ID_V1";
const INCIDENT_ID_DOMAIN: &str = "SXB_INCIDENT_ID_V1";

/// 显式逻辑操作身份；重试、重绘和重放不得替换同一逻辑操作的实例。
#[derive(Clone, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub struct OperationId(String);

impl OperationId {
    /// 校验一个有界、非空、无空格的可见 ASCII 操作身份。
    pub fn new(value: impl AsRef<str>) -> Result<Self, OperationContextError> {
        let value = value.as_ref();
        validate_visible_ascii(
            value,
            MAX_OPERATION_ID_BYTES,
            OperationContextErrorCode::InvalidOperationId,
            "operationId must be 1..=160 visible ASCII bytes without spaces",
        )?;
        Ok(Self(value.to_owned()))
    }

    /// 从已有文本解析 OperationId。
    pub fn parse(value: &str) -> Result<Self, OperationContextError> {
        Self::new(value)
    }

    /// 从来源和调用方的稳定逻辑键派生 v1 OperationId。
    ///
    /// 同一逻辑操作必须在首次创建时保存该结果并跨重试与界面重绘复用；传入会随绘制变化的键
    /// 不会得到稳定身份。
    pub fn derive_v1(origin: Origin, logical_key: &str) -> Result<Self, OperationContextError> {
        validate_visible_ascii(
            logical_key,
            MAX_LOGICAL_KEY_BYTES,
            OperationContextErrorCode::InvalidLogicalKey,
            "logicalKey must be 1..=256 visible ASCII bytes without spaces",
        )?;
        let mut writer = CanonicalWriter::new(OPERATION_ID_DOMAIN)
            .map_err(|_| OperationContextError::canonical_encoding())?;
        writer
            .text(origin.as_str())
            .map_err(|_| OperationContextError::canonical_encoding())?;
        writer
            .text(logical_key)
            .map_err(|_| OperationContextError::canonical_encoding())?;
        Ok(Self(format!(
            "{OPERATION_ID_PREFIX}{}",
            writer.finish_hex()
        )))
    }

    /// 返回原始稳定文本。
    #[must_use]
    pub fn as_str(&self) -> &str {
        &self.0
    }

    /// 消耗值并返回底层文本。
    #[must_use]
    pub fn into_string(self) -> String {
        self.0
    }
}

impl AsRef<str> for OperationId {
    fn as_ref(&self) -> &str {
        self.as_str()
    }
}

impl Display for OperationId {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(self.as_str())
    }
}

impl FromStr for OperationId {
    type Err = OperationContextError;

    fn from_str(value: &str) -> Result<Self, Self::Err> {
        Self::parse(value)
    }
}

impl TryFrom<&str> for OperationId {
    type Error = OperationContextError;

    fn try_from(value: &str) -> Result<Self, Self::Error> {
        Self::parse(value)
    }
}

impl TryFrom<String> for OperationId {
    type Error = OperationContextError;

    fn try_from(value: String) -> Result<Self, Self::Error> {
        Self::new(value)
    }
}

impl From<OperationId> for String {
    fn from(value: OperationId) -> Self {
        value.into_string()
    }
}

/// 单次尝试的确定性身份，由 operationId 和正整数 attemptNumber 唯一派生。
#[derive(Clone, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub struct AttemptId(String);

impl AttemptId {
    /// 校验已有 AttemptId 文本；新上下文应使用 [`AttemptId::derive_v1`] 而不是任意文本。
    pub fn new(value: impl AsRef<str>) -> Result<Self, OperationContextError> {
        let value = value.as_ref();
        validate_visible_ascii(
            value,
            MAX_ATTEMPT_ID_BYTES,
            OperationContextErrorCode::InvalidAttemptId,
            "attemptId must be 1..=128 visible ASCII bytes without spaces",
        )?;
        Ok(Self(value.to_owned()))
    }

    /// 从已有文本解析 AttemptId。
    pub fn parse(value: &str) -> Result<Self, OperationContextError> {
        Self::new(value)
    }

    /// 从 operationId 与正尝试号确定性派生 v1 AttemptId。
    pub fn derive_v1(
        operation_id: &OperationId,
        attempt_number: u32,
    ) -> Result<Self, OperationContextError> {
        require_non_zero_attempt(attempt_number)?;
        let mut writer = CanonicalWriter::new(ATTEMPT_ID_DOMAIN)
            .map_err(|_| OperationContextError::canonical_encoding())?;
        writer
            .text(operation_id.as_str())
            .map_err(|_| OperationContextError::canonical_encoding())?;
        writer
            .unsigned_int("attemptNumber", attempt_number)
            .map_err(|_| OperationContextError::canonical_encoding())?;
        Ok(Self(format!("{ATTEMPT_ID_PREFIX}{}", writer.finish_hex())))
    }

    /// 返回稳定文本。
    #[must_use]
    pub fn as_str(&self) -> &str {
        &self.0
    }

    /// 消耗值并返回底层文本。
    #[must_use]
    pub fn into_string(self) -> String {
        self.0
    }
}

impl AsRef<str> for AttemptId {
    fn as_ref(&self) -> &str {
        self.as_str()
    }
}

impl Display for AttemptId {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(self.as_str())
    }
}

impl FromStr for AttemptId {
    type Err = OperationContextError;

    fn from_str(value: &str) -> Result<Self, Self::Err> {
        Self::parse(value)
    }
}

impl TryFrom<&str> for AttemptId {
    type Error = OperationContextError;

    fn try_from(value: &str) -> Result<Self, Self::Error> {
        Self::parse(value)
    }
}

impl TryFrom<String> for AttemptId {
    type Error = OperationContextError;

    fn try_from(value: String) -> Result<Self, Self::Error> {
        Self::new(value)
    }
}

impl From<AttemptId> for String {
    fn from(value: AttemptId) -> Self {
        value.into_string()
    }
}

/// 同一逻辑失败及其重复尝试共享的稳定 incident 身份。
#[derive(Clone, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub struct IncidentId(String);

impl IncidentId {
    /// 校验一个有界、非空、无空格的可见 ASCII incident 身份。
    pub fn new(value: impl AsRef<str>) -> Result<Self, OperationContextError> {
        let value = value.as_ref();
        validate_visible_ascii(
            value,
            MAX_INCIDENT_ID_BYTES,
            OperationContextErrorCode::InvalidIncidentId,
            "incidentId must be 1..=160 visible ASCII bytes without spaces",
        )?;
        Ok(Self(value.to_owned()))
    }

    /// 从已有文本解析 IncidentId。
    pub fn parse(value: &str) -> Result<Self, OperationContextError> {
        Self::new(value)
    }

    /// 从 operationId 与稳定失败码派生 v1 IncidentId。
    ///
    /// 同一逻辑操作和失败码在重试后继续得到相同 IncidentId，使重复 incident 可累计次数而不会
    /// 因 attemptNumber 变化产生新身份。
    pub fn derive_v1(
        operation_id: &OperationId,
        failure_code: &str,
    ) -> Result<Self, OperationContextError> {
        validate_visible_ascii(
            failure_code,
            MAX_FAILURE_CODE_BYTES,
            OperationContextErrorCode::InvalidFailureCode,
            "failureCode must be 1..=96 visible ASCII bytes without spaces",
        )?;
        let mut writer = CanonicalWriter::new(INCIDENT_ID_DOMAIN)
            .map_err(|_| OperationContextError::canonical_encoding())?;
        writer
            .text(operation_id.as_str())
            .map_err(|_| OperationContextError::canonical_encoding())?;
        writer
            .text(failure_code)
            .map_err(|_| OperationContextError::canonical_encoding())?;
        Ok(Self(format!("{INCIDENT_ID_PREFIX}{}", writer.finish_hex())))
    }

    /// 返回稳定文本。
    #[must_use]
    pub fn as_str(&self) -> &str {
        &self.0
    }

    /// 消耗值并返回底层文本。
    #[must_use]
    pub fn into_string(self) -> String {
        self.0
    }
}

impl AsRef<str> for IncidentId {
    fn as_ref(&self) -> &str {
        self.as_str()
    }
}

impl Display for IncidentId {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(self.as_str())
    }
}

impl FromStr for IncidentId {
    type Err = OperationContextError;

    fn from_str(value: &str) -> Result<Self, Self::Err> {
        Self::parse(value)
    }
}

impl TryFrom<&str> for IncidentId {
    type Error = OperationContextError;

    fn try_from(value: &str) -> Result<Self, Self::Error> {
        Self::parse(value)
    }
}

impl TryFrom<String> for IncidentId {
    type Error = OperationContextError;

    fn try_from(value: String) -> Result<Self, Self::Error> {
        Self::new(value)
    }
}

impl From<IncidentId> for String {
    fn from(value: IncidentId) -> Self {
        value.into_string()
    }
}

fn validate_visible_ascii(
    value: &str,
    maximum: usize,
    code: OperationContextErrorCode,
    detail: &'static str,
) -> Result<(), OperationContextError> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(OperationContextError::new(code, detail));
    }
    Ok(())
}

fn require_non_zero_attempt(attempt_number: u32) -> Result<(), OperationContextError> {
    if attempt_number == 0 {
        return Err(OperationContextError::new(
            OperationContextErrorCode::InvalidAttemptNumber,
            "attemptNumber must be greater than zero",
        ));
    }
    Ok(())
}
