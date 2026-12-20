//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-operation-context/src/context.rs
//! Crate：sxb-operation-context
//!
//! 职责：
//!   组合逻辑操作身份、来源、非零尝试号和 incidentId 为不可变 OperationContextV1，
//!   提供首次创建、指定尝试、重试递增、规范字节编码和 SHA-256 摘要。
//!
//! 边界与不变量：
//!   `retry` 保留 operationId、origin 与 incidentId，只受检增加 attemptNumber 并重算 attemptId。
//!   上下文不保存尝试列表、失败记录或缓存，因此单个值的内存占用固定且不会形成无界历史。
//!
//! 失败语义：
//!   零尝试号、u32 最大尝试号后的重试以及规范写入失败均返回稳定错误；调用方原值保持不变。
//!
//! 并发与生命周期：
//!   类型完全不可变且可安全跨线程共享；多个线程并发派生同一重试会得到相等结果。选择并提交流程
//!   中哪一个重试上下文继续执行的串行责任仍由调用方 owner 承担。
//!
//! 已知风险：
//!   规范字段顺序、领域标签或版本变化会导致摘要不兼容；任何改变都必须升级显式版本。
//!
//! 最近修改：2026-12-19 21:38:16 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::{
    AttemptId, IncidentId, OperationContextError, OperationContextErrorCode, OperationId, Origin,
};
use std::num::NonZeroU32;
use sxb_canonical::CanonicalWriter;

/// OperationContextV1 的规范序列化版本。
pub const OPERATION_CONTEXT_SCHEMA_VERSION: u32 = 1;
/// OperationContextV1 规范字节与摘要的领域标签。
pub const OPERATION_CONTEXT_CANONICAL_DOMAIN: &str = "SXB_OPERATION_CONTEXT_V1";

/// 一次逻辑操作的不可变统一上下文。
#[derive(Clone, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub struct OperationContextV1 {
    operation_id: OperationId,
    attempt_id: AttemptId,
    attempt_number: NonZeroU32,
    incident_id: IncidentId,
    origin: Origin,
}

impl OperationContextV1 {
    /// 创建首次尝试上下文；operationId 必须由调用方跨重试与界面重绘稳定持有。
    pub fn new(
        operation_id: OperationId,
        origin: Origin,
        incident_id: IncidentId,
    ) -> Result<Self, OperationContextError> {
        Self::for_attempt(operation_id, origin, incident_id, 1)
    }

    /// 为同一逻辑操作创建指定正尝试号的上下文，并确定性派生 attemptId。
    pub fn for_attempt(
        operation_id: OperationId,
        origin: Origin,
        incident_id: IncidentId,
        attempt_number: u32,
    ) -> Result<Self, OperationContextError> {
        let attempt_number = NonZeroU32::new(attempt_number).ok_or_else(|| {
            OperationContextError::new(
                OperationContextErrorCode::InvalidAttemptNumber,
                "attemptNumber must be greater than zero",
            )
        })?;
        let attempt_id = AttemptId::derive_v1(&operation_id, attempt_number.get())?;
        Ok(Self {
            operation_id,
            attempt_id,
            attempt_number,
            incident_id,
            origin,
        })
    }

    /// 返回下一次尝试上下文；保持 operationId、origin 和 incidentId 不变。
    pub fn retry(&self) -> Result<Self, OperationContextError> {
        let attempt_number = self.attempt_number.get().checked_add(1).ok_or_else(|| {
            OperationContextError::new(
                OperationContextErrorCode::AttemptNumberOverflow,
                "attemptNumber cannot be incremented beyond u32::MAX",
            )
        })?;
        Self::for_attempt(
            self.operation_id.clone(),
            self.origin,
            self.incident_id.clone(),
            attempt_number,
        )
    }

    /// 返回跨重试稳定的逻辑操作身份。
    #[must_use]
    pub const fn operation_id(&self) -> &OperationId {
        &self.operation_id
    }

    /// 返回本次尝试的确定性身份。
    #[must_use]
    pub const fn attempt_id(&self) -> &AttemptId {
        &self.attempt_id
    }

    /// 返回大于零的尝试序号。
    #[must_use]
    pub const fn attempt_number(&self) -> u32 {
        self.attempt_number.get()
    }

    /// 返回与重复 incident 关联的稳定身份。
    #[must_use]
    pub const fn incident_id(&self) -> &IncidentId {
        &self.incident_id
    }

    /// 返回触发该操作的来源。
    #[must_use]
    pub const fn origin(&self) -> Origin {
        self.origin
    }

    /// 返回确定性规范字节；同一上下文在所有线程和进程中编码一致。
    pub fn canonical_bytes(&self) -> Result<Vec<u8>, OperationContextError> {
        Ok(self.canonical_writer()?.into_bytes())
    }

    /// 返回规范字节的完整 64 位小写 SHA-256 十六进制摘要。
    pub fn canonical_digest_hex(&self) -> Result<String, OperationContextError> {
        Ok(self.canonical_writer()?.finish_hex())
    }

    /// `canonical_digest_hex` 的短别名。
    pub fn digest_hex(&self) -> Result<String, OperationContextError> {
        self.canonical_digest_hex()
    }

    fn canonical_writer(&self) -> Result<CanonicalWriter, OperationContextError> {
        let mut writer = CanonicalWriter::new(OPERATION_CONTEXT_CANONICAL_DOMAIN)
            .map_err(|_| OperationContextError::canonical_encoding())?;
        writer
            .unsigned_int("schemaVersion", OPERATION_CONTEXT_SCHEMA_VERSION)
            .map_err(|_| OperationContextError::canonical_encoding())?;
        write_text_field(&mut writer, "origin", self.origin.as_str())?;
        write_text_field(&mut writer, "operationId", self.operation_id.as_str())?;
        writer
            .unsigned_int("attemptNumber", self.attempt_number.get())
            .map_err(|_| OperationContextError::canonical_encoding())?;
        write_text_field(&mut writer, "attemptId", self.attempt_id.as_str())?;
        write_text_field(&mut writer, "incidentId", self.incident_id.as_str())?;
        Ok(writer)
    }
}

fn write_text_field(
    writer: &mut CanonicalWriter,
    tag: &str,
    value: &str,
) -> Result<(), OperationContextError> {
    writer
        .text(tag)
        .map_err(|_| OperationContextError::canonical_encoding())?;
    writer
        .text(value)
        .map_err(|_| OperationContextError::canonical_encoding())
}
