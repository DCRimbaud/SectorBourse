//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/lib.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   离线识别旧六域 StateStore 快照、根信封、manifest 与 journal，并输出不可变只读预览、结构化重建结果与显式确认后的迁移交接结果。
//!
//! 边界与不变量：
//!   仅读取调用方传入的原始字节，不连接持久化、JNI、游戏或生产写入路径；预览、重建与确认不修改源 bytes，也不补默认值。
//!
//! 已知风险：
//!   旧快照中的参与者上下文由生产市场模型严格解码并以只读位置绑定输出，不修改源 bytes 或生产状态。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

#![forbid(unsafe_code)]

mod confirmation;
mod diagnostics;
mod domain;
mod encoding;
mod importer;
mod json;
mod legacy_accounts_codec;
mod legacy_fill_snapshot;
mod legacy_journal_codec;
mod legacy_json;
mod legacy_live_runtime;
mod legacy_market_codec;
mod legacy_participant_context;
mod legacy_sealed_market_codec;
mod model;
mod reconstruction;
mod root;

#[cfg(test)]
mod legacy_import_corruption_matrix;

pub use confirmation::{
    confirm, LegacyConfirmationError, LegacyConfirmationErrorCode, LegacyConfirmationToken,
    LegacyMigrationHandoff,
};
pub use importer::preview;
pub use legacy_fill_snapshot::{LegacyFillSnapshotV1, LegacyParticipantFillPortfolioV1};
pub use legacy_participant_context::{
    decode_legacy_participant_market_context, LegacyConflictAdaptationStateV1,
    LegacyMarketParticipantContextV1, LegacyParticipantContextError,
    LegacyParticipantContextScopeV1, LegacyParticipantDataQualityV1, LegacyParticipantFlowPolicyV1,
    LegacyParticipantFlowStateV1, LegacyParticipantMarketContextV1, LegacyParticipantOpenInputV1,
    LegacyPublicMarketSignalKindV1, LegacyPublicMarketSignalV1,
};
pub use legacy_sealed_market_codec::{
    LegacySealedDisplaySampleV1, LegacySealedHistoryArchiveV1, LegacySealedMarketLaneV1,
    LegacySealedMarketPortfolioV1, LegacySealedRecordSealV1,
};
pub use model::{
    LegacyDomain, LegacyDomainSummary, LegacyEvidence, LegacyFinding, LegacyHistoryKind,
    LegacyImportPreview, LegacyImportStatus, LegacyIssueCode, LegacySnapshotInput,
    LegacySourceRecord, LegacyStorageEntry, LegacyVersions, ROOT_KEY,
};
pub use reconstruction::{
    reconstruct, LegacyAccountsModel, LegacyCompaniesModel, LegacyCorporateModel,
    LegacyDomainModel, LegacyDomainOutcome, LegacyDomainReconstruction, LegacyGapCode,
    LegacyHistoryComponentSummary, LegacyHistoryModel, LegacyJournalArchiveModel,
    LegacyJournalCampaignStartModel, LegacyJournalDisruptionModel, LegacyJournalModel,
    LegacyMarketModel, LegacyMarketPayload, LegacyMarketRepresentation, LegacyReconstruction,
    LegacyReconstructionGap, LegacyReconstructionStatus, LegacyRootModel,
};
