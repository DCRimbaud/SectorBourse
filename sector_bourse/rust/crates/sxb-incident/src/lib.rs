//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident/src/lib.rs
//! Crate：sxb-incident
//!
//! 职责：
//!   提供独立于正式存档的 incident 诊断包模型、确定性二进制 codec 与离线校验入口。
//!
//! 边界与不变量：
//!   不访问文件、正式存档、游戏、UI、JNI 或生产状态；所有文本先脱敏并拒绝控制字符，
//!   动作环与日志中继只保存有界诊断记录并显式累计丢弃、背压与重入抑制数量。
//!   生产由 `sxb-application` 会话 owner 经 ABI144–147 组合；本 crate 不直接接触宿主。
//!
//! 失败语义：
//!   版本、长度、校验和、section 集合、文本与枚举任一不一致都返回稳定错误，不截断输入；
//!   外部日志器错误或 panic 由中继吞并，不向业务事务传播。
//!
//! 已知风险：
//!   schema 或 wire layout 变化必须提升版本并保留明确迁移边界，不能改写 v1 字段顺序。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

#![deny(missing_docs)]
#![forbid(unsafe_code)]

mod codec;
mod error;
mod log_delivery;
mod model;
mod redaction;
mod schema;

pub use codec::{validate_offline, IncidentPackage};
pub use error::IncidentCodecError;
pub use log_delivery::{
    DiagnosticLogCounters, DiagnosticLogEnqueue, DiagnosticLogFlushReport, DiagnosticLogRelay,
    DiagnosticLogRelayError, DiagnosticLogSink, DiagnosticLogWriteFailure,
};
pub use model::{
    AbiContext, ActionBoundary, ActionPhase, ActionRecord, BuildContext, BusinessStateEffect,
    ConfigContext, EnvironmentContext, FailureOperation, FailureRecoverability, FailureSemantics,
    FailureSeverity, GameContext, ModContext, ProtocolContext, RecentActionRing, RetrySemantics,
    SchemaContext, UiContext,
};
pub use redaction::{
    FormalSaveContentPolicy, RedactedText, RedactionContext, SafeIdentifier,
    DEFAULT_ACTION_RING_CAPACITY, MAX_ACTION_RING_CAPACITY, MAX_TEXT_BYTES,
};
pub use schema::{
    OfflineValidationReport, SectionId, Sha256Digest, CHECKSUM_ALGORITHM, CHECKSUM_LEN, HEADER_LEN,
    INCIDENT_SCHEMA_VERSION, MAGIC, MAX_PACKAGE_BYTES, MIN_PACKAGE_LEN, SECTION_HEADER_LEN,
    SECTION_VERSION_V1, WIRE_FORMAT_VERSION,
};
