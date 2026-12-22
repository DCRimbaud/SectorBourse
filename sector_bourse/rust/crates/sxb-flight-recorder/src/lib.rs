//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-flight-recorder/src/lib.rs
//! Crate：sxb-flight-recorder
//!
//! 职责：
//!   提供固定容量 flight recorder 核心，保存关键边界的单调时间、阶段、业务坐标、
//!   状态哈希与异常标记，并导出可离线解析的稳定二进制快照。
//!
//! 边界与不变量：
//!   调用方注入全部时间与故障结果；crate 不读取时钟、不执行文件或网络 I/O，也不修改业务状态。
//!   生产由 `sxb-application` 会话 owner 经 ABI144–147 组合；本 crate 不直接接触游戏宿主。
//!   记录主路径不分配内存，窗口满时淘汰最旧记录并受检累计丢弃数；累计计数无法递增时显式
//!   拒绝写入并保持窗口、计数与时间历史不变。快照输出顺序固定为最旧到最新。
//!
//! 已知风险：
//!   重复阶段检测只覆盖当前保留窗口；更早记录被淘汰后，其重复身份不再参与检测。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

#![deny(missing_docs)]

mod codec;
mod model;
mod recorder;

pub use codec::{
    decode_snapshot, encode_snapshot, SNAPSHOT_CHECKSUM_BYTES, SNAPSHOT_FORMAT_VERSION,
    SNAPSHOT_HEADER_BYTES, SNAPSHOT_MAGIC,
};
pub use model::{
    AnomalyFlags, BoundaryRecord, FlightSnapshot, Identifier, IdentifierError, MonotonicTimestamp,
    RecordKind, RecordReceipt, RecordedBoundary, SnapshotError, Stage, StateHash, StateHashError,
    MAX_IDENTIFIER_BYTES,
};
pub use recorder::{FlightRecorder, RecorderError};
