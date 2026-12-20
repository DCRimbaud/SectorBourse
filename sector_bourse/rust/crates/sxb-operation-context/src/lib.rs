//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-operation-context/src/lib.rs
//! Crate：sxb-operation-context
//!
//! 职责：
//!   提供操作来源、OperationId、AttemptId、IncidentId 和不可变 OperationContextV1，
//!   并为操作身份与上下文提供确定性派生、规范字节编码和 SHA-256 摘要。
//!
//! 边界与不变量：
//!   所有派生只依赖显式值，不读取时钟、进程号、游戏对象或文件；crate 内不存在静态可变计数器、
//!   缓存和尝试历史。重试共享 operationId，attemptNumber 从 1 开始且只能随受检递增前进。
//!
//! 失败语义：
//!   标识符必须是有界、非空、无空格的可见 ASCII；零尝试号、尝试号溢出和非法派生输入均
//!   fail-closed 返回稳定错误码。失败不修改任何既有上下文。
//!
//! 并发与生命周期：
//!   所有类型均为不可变值并实现 Send 和 Sync。并发调用只产生局部结果，不共享可变状态；
//!   调用方负责串行提交选定的重试上下文。
//!
//! 已知风险：
//!   operationId 与 incidentId 的跨战役唯一性由调用方选择的稳定输入保证；本 crate 只保证相同
//!   输入得到相同身份、不同显式输入得到领域分离的派生结果。
//!
//! 最近修改：2026-12-19 21:38:16 +08:00
//! SXB-RUST-FILE-HEADER:END

#![deny(missing_docs)]

mod context;
mod error;
mod identifier;
mod origin;

pub use context::{
    OperationContextV1, OPERATION_CONTEXT_CANONICAL_DOMAIN, OPERATION_CONTEXT_SCHEMA_VERSION,
};
pub use error::{OperationContextError, OperationContextErrorCode};
pub use identifier::{
    AttemptId, IncidentId, OperationId, ATTEMPT_ID_PREFIX, INCIDENT_ID_PREFIX,
    MAX_ATTEMPT_ID_BYTES, MAX_FAILURE_CODE_BYTES, MAX_INCIDENT_ID_BYTES, MAX_LOGICAL_KEY_BYTES,
    MAX_OPERATION_ID_BYTES, OPERATION_ID_PREFIX,
};
pub use origin::Origin;
