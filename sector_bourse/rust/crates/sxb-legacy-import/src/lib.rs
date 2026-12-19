//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-import/src/lib.rs
//! Crate：sxb-legacy-import
//!
//! 职责：
//!   对 v3 只读状态文本执行严格 JSON 识别、字段规范化、证据摘要、迁移预检和差异清单生成。
//!
//! 边界与不变量：
//!   只接收调用方传入的原始文本并返回不可变预览，不连接 live runtime、ABI、终端、存档或命令路径，也不执行迁移。
//!
//! 已知风险：
//!   输入文本通过 UTF-8 `str` 传入，无法表达未配对 UTF-16 代理项；JSON 转义中的未配对代理项仍会被严格拒绝。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

#![forbid(unsafe_code)]

mod json;
mod mapper;
mod model;
#[cfg(test)]
mod tests;

pub use mapper::precheck;
pub use model::{
    LegacyAccountSummary, LegacyCompanySummary, LegacyDifferenceEntry, LegacyFounderPendingOffer,
    LegacyFounderSummary, LegacyImportCategory, LegacyImportFinding, LegacyImportItem,
    LegacyImportPreview, LegacyImportStatus, LegacyPositionDirection, LegacyPositionSummary,
    LegacyReasonCode, LegacyRootSummary, LegacySourceEvidence, LegacyStringMap,
    LegacyWithheldEntry, LEGACY_SOURCE_KEY,
};
