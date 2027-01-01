//! 公司日原子事务域。
//!
//! 本模块把完整每日公司生命周期观察与停产基线原始事实账收进同一个不可变 committed
//! side domain。每个观察先在候选副本上完成网格覆盖闭合、目录身份、幂等、乱序和旧日回退
//! 校验，全部通过后才同时发布生命周期与停产基线。

use crate::quarterly_financial::{
    CompanyQuarterlyFinancialObservationV1, QuarterlyFinancialHistoryV1,
};
use crate::{
    category_for_sector, compute_portable_company_id,
    decode_company_lifecycle_snapshot_binary_with_state_hash_candidates,
    decode_company_lifecycle_snapshot_with_state_hash_candidates,
    encode_company_lifecycle_snapshot, encode_company_lifecycle_snapshot_binary,
    shutdown_baseline::{
        decode_industry_disruption_ledger_binary, decode_industry_disruption_ledger_value,
        encode_industry_disruption_ledger, encode_industry_disruption_ledger_binary,
    },
    CompanyAggregationKindV1, CompanyCatalogEntryV1, CompanyCatalogOriginV1, CompanyCatalogV1,
    CompanyError, CompanyIdentityV1, CompanyLifecycleEngineV1, CompanyLifecycleMutationResultV1,
    CompanyLifecycleMutationStatusV1, CompanyLifecyclePolicyV1, CompanyLifecycleReasonCodeV1,
    CompanyLifecycleSnapshotV1, CompanyMarketObservationV1, CompanyObservationBatchV1,
    CompanyScanStatus, IndustryDisruptionFacilityEvidenceV1, IndustryDisruptionLedgerSnapshotV1,
    MobileOperatingLedgerV1, MobileOperatingObservationV1,
};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};
use std::fmt::{Display, Formatter};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind, CanonicalWriter,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};

const COMPANY_DAY_SCHEMA_VERSION_V1: u32 = 1;
const COMPANY_DAY_ENCODING_VERSION_V1: u32 = 1;
// 二进制公司日快照携带移动经营账本时的封装版本。
const COMPANY_DAY_BINARY_ENCODING_VERSION_V2: u32 = 2;
// 二进制公司日快照携带季度财务历史时的封装版本。
const COMPANY_DAY_BINARY_ENCODING_VERSION_V3: u32 = 3;
const COMPANY_DAY_STATE_HASH_DOMAIN_V1: &str = "SXB_COMPANY_DAY_SNAPSHOT_V1";
const MOBILE_OPERATING_STATE_HASH_MARKER_V1: &str = "mobile-operating-ledger-v1";
const QUARTERLY_FINANCIAL_STATE_HASH_MARKER_V1: &str = "quarterly-financial-history-v1";
/// 证据摘要派生市场实例标识的兼容前缀长度。
const LEGACY_MARKET_INSTANCE_HASH_PREFIX_LEN_V1: usize = 24;

static NEXT_COMPANY_DAY_OWNER_ID_V1: AtomicU64 = AtomicU64::new(1);

/// 公司日事务错误类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyDayErrorCodeV1 {
    /// 输入字段或原始证据非法。
    InvalidInput,
    /// 快照损坏、版本不兼容或哈希不匹配。
    SnapshotCorrupt,
    /// 候选来自另一个域所有者。
    CandidateOwnerMismatch,
    /// 候选准备后 committed 状态已经推进。
    CandidateStale,
    /// 候选已经被发布。
    CandidateAlreadyPublished,
    /// 规范编码或哈希计算失败。
    CanonicalEncoding,
}

impl CompanyDayErrorCodeV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput => "SXB-COMPANY-DAY-INPUT",
            Self::SnapshotCorrupt => "SXB-COMPANY-DAY-SNAPSHOT",
            Self::CandidateOwnerMismatch => "SXB-COMPANY-DAY-OWNER",
            Self::CandidateStale => "SXB-COMPANY-DAY-STALE",
            Self::CandidateAlreadyPublished => "SXB-COMPANY-DAY-PUBLISHED",
            Self::CanonicalEncoding => "SXB-COMPANY-DAY-CANONICAL",
        }
    }
}

/// 公司日事务域错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyDayError {
    code: CompanyDayErrorCodeV1,
    diagnostic: String,
}

impl CompanyDayError {
    /// 创建稳定错误。
    #[must_use]
    pub fn new(code: CompanyDayErrorCodeV1, message: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: message.into(),
        }
    }

    /// 返回错误类别。
    #[must_use]
    pub const fn code(&self) -> CompanyDayErrorCodeV1 {
        self.code
    }

    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(&self) -> &'static str {
        self.code.diagnostic_code()
    }

    /// 返回诊断文本。
    #[must_use]
    pub fn message(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for CompanyDayError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{}: {}", self.diagnostic_code(), self.diagnostic)
    }
}

impl std::error::Error for CompanyDayError {}

impl From<CompanyError> for CompanyDayError {
    fn from(failure: CompanyError) -> Self {
        Self::new(
            CompanyDayErrorCodeV1::SnapshotCorrupt,
            failure.message().to_owned(),
        )
    }
}

/// 公司日事务的稳定拒绝原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyDayReasonCodeV1 {
    /// 批次与显式提交的游戏日不一致。
    GameDayMismatch,
    /// 新批次回退到已提交游戏日之前。
    GameDayRegressed,
    /// 同一游戏日的捕获序列未严格前进。
    CaptureSequenceOutOfOrder,
    /// 每日扫描不是完整启用状态。
    IncompleteObservation,
    /// 已有市场基线时 batch 未声明 baseline ready。
    BaselineNotReady,
    /// 已提交市场没有出现在观察或显式删除证据中。
    MarketCoverageMissing,
    /// 显式删除证据包含生命周期从未见过的市场。
    UnexpectedDeletionMarket,
    /// 同一市场同时被声明存在和缺失。
    OverlappingMarketEvidence,
    /// 同一目标公司/市场在批次中重复。
    DuplicateMarketObservation,
    /// 已提交市场身份变化缺少显式替换证据。
    MarketIdentityConflict,
    /// 目录条目或已提交公司身份与目录不一致。
    CatalogIdentityMismatch,
    /// 幂等键被不同载荷复用。
    IdempotencyConflict,
    /// 生命周期层拒绝了观察。
    LifecycleRejected,
    /// 停产观察日与公司日不一致。
    ShutdownGameDayMismatch,
    /// 停产基线回退到已提交观察日之前。
    ShutdownDayRegressed,
    /// 同一停产观察日出现不同证据。
    ShutdownDayConflict,
}

impl CompanyDayReasonCodeV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::GameDayMismatch => "GAME_DAY_MISMATCH",
            Self::GameDayRegressed => "GAME_DAY_REGRESSED",
            Self::CaptureSequenceOutOfOrder => "CAPTURE_SEQUENCE_OUT_OF_ORDER",
            Self::IncompleteObservation => "INCOMPLETE_OBSERVATION",
            Self::BaselineNotReady => "BASELINE_NOT_READY",
            Self::MarketCoverageMissing => "MARKET_COVERAGE_MISSING",
            Self::UnexpectedDeletionMarket => "UNEXPECTED_DELETION_MARKET",
            Self::OverlappingMarketEvidence => "OVERLAPPING_MARKET_EVIDENCE",
            Self::DuplicateMarketObservation => "DUPLICATE_MARKET_OBSERVATION",
            Self::MarketIdentityConflict => "MARKET_IDENTITY_CONFLICT",
            Self::CatalogIdentityMismatch => "CATALOG_IDENTITY_MISMATCH",
            Self::IdempotencyConflict => "IDEMPOTENCY_CONFLICT",
            Self::LifecycleRejected => "LIFECYCLE_REJECTED",
            Self::ShutdownGameDayMismatch => "SHUTDOWN_GAME_DAY_MISMATCH",
            Self::ShutdownDayRegressed => "SHUTDOWN_DAY_REGRESSED",
            Self::ShutdownDayConflict => "SHUTDOWN_DAY_CONFLICT",
        }
    }
}

/// 公司日事务状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyDayMutationStatusV1 {
    /// 新状态已经提交。
    Applied,
    /// 相同请求已经提交。
    Replayed,
    /// 幂等键冲突。
    Conflict,
    /// 请求未通过领域校验。
    Rejected,
}

impl CompanyDayMutationStatusV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Applied => "APPLIED",
            Self::Replayed => "REPLAYED",
            Self::Conflict => "CONFLICT",
            Self::Rejected => "REJECTED",
        }
    }
}

/// 停产基线在本次公司日事务中的处置。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ShutdownBaselineDispositionV1 {
    /// 本次未提交停产观察，基线保持原样。
    Unchanged,
    /// 新基线已经提交。
    Applied,
    /// 相同基线已经存在。
    Replayed,
}

impl ShutdownBaselineDispositionV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Unchanged => "UNCHANGED",
            Self::Applied => "APPLIED",
            Self::Replayed => "REPLAYED",
        }
    }
}

/// 停产基线输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum ShutdownBaselineObservationV1 {
    /// 本次没有完整停产扫描，保留已提交基线。
    NotObserved,
    /// 本次包含完整原始设施证据；空列表表示完整观察为空。
    Complete(Vec<IndustryDisruptionFacilityEvidenceV1>),
}

/// 一次完整公司日原子观察输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyDayObservationV1 {
    batch: CompanyObservationBatchV1,
    policy: CompanyLifecyclePolicyV1,
    game_day: u64,
    shutdown_baseline: ShutdownBaselineObservationV1,
    mobile_operating_observations: Vec<MobileOperatingObservationV1>,
    quarterly_financial_observations: Vec<CompanyQuarterlyFinancialObservationV1>,
}

impl CompanyDayObservationV1 {
    /// 创建包含完整停产原始证据的公司日观察。
    #[must_use]
    pub fn new(
        batch: CompanyObservationBatchV1,
        policy: CompanyLifecyclePolicyV1,
        game_day: u64,
        shutdown_evidence: Vec<IndustryDisruptionFacilityEvidenceV1>,
    ) -> Self {
        Self {
            batch,
            policy,
            game_day,
            shutdown_baseline: ShutdownBaselineObservationV1::Complete(shutdown_evidence),
            mobile_operating_observations: Vec::new(),
            quarterly_financial_observations: Vec::new(),
        }
    }

    /// 创建不推进停产基线的公司日观察。
    #[must_use]
    pub fn without_shutdown_baseline(
        batch: CompanyObservationBatchV1,
        policy: CompanyLifecyclePolicyV1,
        game_day: u64,
    ) -> Self {
        Self {
            batch,
            policy,
            game_day,
            shutdown_baseline: ShutdownBaselineObservationV1::NotObserved,
            mobile_operating_observations: Vec::new(),
            quarterly_financial_observations: Vec::new(),
        }
    }

    /// 附加本次固定市场观察之外捕获的活跃移动经营贡献。
    #[must_use]
    pub fn with_mobile_operating_observations(
        mut self,
        mobile_operating_observations: Vec<MobileOperatingObservationV1>,
    ) -> Self {
        self.mobile_operating_observations = mobile_operating_observations;
        self
    }

    /// 附加季末公司财务原始观察；非季末日应保持为空。
    #[must_use]
    pub fn with_quarterly_financial_observations(
        mut self,
        quarterly_financial_observations: Vec<CompanyQuarterlyFinancialObservationV1>,
    ) -> Self {
        self.quarterly_financial_observations = quarterly_financial_observations;
        self
    }

    /// 返回生命周期观察批次。
    #[must_use]
    pub const fn batch(&self) -> &CompanyObservationBatchV1 {
        &self.batch
    }

    /// 返回生命周期策略。
    #[must_use]
    pub const fn policy(&self) -> &CompanyLifecyclePolicyV1 {
        &self.policy
    }

    /// 返回显式公司日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回停产基线输入。
    #[must_use]
    pub const fn shutdown_baseline(&self) -> &ShutdownBaselineObservationV1 {
        &self.shutdown_baseline
    }

    /// 返回本次观察到的活跃移动经营来源；缺失的市场由账本按休眠策略处理。
    #[must_use]
    pub fn mobile_operating_observations(&self) -> &[MobileOperatingObservationV1] {
        &self.mobile_operating_observations
    }

    /// 返回随本次观察提交的季末财务事实；非季末为空。
    #[must_use]
    pub fn quarterly_financial_observations(&self) -> &[CompanyQuarterlyFinancialObservationV1] {
        &self.quarterly_financial_observations
    }
}

/// 公司日观察的事务结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyDayMutationResultV1 {
    status: CompanyDayMutationStatusV1,
    reason_code: Option<CompanyDayReasonCodeV1>,
    lifecycle_status: Option<CompanyLifecycleMutationStatusV1>,
    lifecycle_reason_code: Option<CompanyLifecycleReasonCodeV1>,
    events: Vec<crate::CompanyLifecycleEventV1>,
    shutdown_baseline: ShutdownBaselineDispositionV1,
    state_hash: String,
}

impl CompanyDayMutationResultV1 {
    fn from_lifecycle(
        status: CompanyDayMutationStatusV1,
        reason_code: Option<CompanyDayReasonCodeV1>,
        lifecycle: Option<&CompanyLifecycleMutationResultV1>,
        shutdown_baseline: ShutdownBaselineDispositionV1,
        state_hash: String,
    ) -> Self {
        Self {
            status,
            reason_code,
            lifecycle_status: lifecycle.map(CompanyLifecycleMutationResultV1::status),
            lifecycle_reason_code: lifecycle
                .and_then(CompanyLifecycleMutationResultV1::reason_code),
            events: lifecycle.map_or_else(Vec::new, |value| value.events().to_vec()),
            shutdown_baseline,
            state_hash,
        }
    }

    fn rejected(
        reason_code: CompanyDayReasonCodeV1,
        state_hash: &str,
        lifecycle_status: Option<CompanyLifecycleMutationStatusV1>,
        lifecycle_reason_code: Option<CompanyLifecycleReasonCodeV1>,
    ) -> Self {
        let status = if reason_code == CompanyDayReasonCodeV1::IdempotencyConflict {
            CompanyDayMutationStatusV1::Conflict
        } else {
            CompanyDayMutationStatusV1::Rejected
        };
        Self {
            status,
            reason_code: Some(reason_code),
            lifecycle_status,
            lifecycle_reason_code,
            events: Vec::new(),
            shutdown_baseline: ShutdownBaselineDispositionV1::Unchanged,
            state_hash: state_hash.to_owned(),
        }
    }

    /// 返回事务状态。
    #[must_use]
    pub const fn status(&self) -> CompanyDayMutationStatusV1 {
        self.status
    }

    /// 返回拒绝/冲突原因。
    #[must_use]
    pub const fn reason_code(&self) -> Option<CompanyDayReasonCodeV1> {
        self.reason_code
    }

    /// 返回生命周期层原始状态。
    #[must_use]
    pub const fn lifecycle_status(&self) -> Option<CompanyLifecycleMutationStatusV1> {
        self.lifecycle_status
    }

    /// 返回生命周期层原始原因。
    #[must_use]
    pub const fn lifecycle_reason_code(&self) -> Option<CompanyLifecycleReasonCodeV1> {
        self.lifecycle_reason_code
    }

    /// 返回本次产生或重放的生命周期事件。
    #[must_use]
    pub fn events(&self) -> &[crate::CompanyLifecycleEventV1] {
        &self.events
    }

    /// 返回停产基线处置。
    #[must_use]
    pub const fn shutdown_baseline(&self) -> ShutdownBaselineDispositionV1 {
        self.shutdown_baseline
    }

    /// 返回事务完成后的 committed 组合状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// 公司生命周期与停产基线在同一个 committed side domain 中的不可变快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyDaySnapshotV1 {
    lifecycle: CompanyLifecycleSnapshotV1,
    shutdown_baseline: IndustryDisruptionLedgerSnapshotV1,
    mobile_operating: MobileOperatingLedgerV1,
    // Arc 让普通日切快照只复制指针；只有季末追加事实时才构造新的有界映射。
    quarterly_financial_history: Arc<QuarterlyFinancialHistoryV1>,
    last_lifecycle_game_day: Option<u64>,
    last_capture_sequence: Option<u64>,
    state_hash: String,
}

impl CompanyDaySnapshotV1 {
    /// 从生命周期快照和停产基线构造组合快照。
    pub fn new(
        lifecycle: CompanyLifecycleSnapshotV1,
        shutdown_baseline: IndustryDisruptionLedgerSnapshotV1,
    ) -> Result<Self, CompanyDayError> {
        Self::new_with_mobile_operating(
            lifecycle,
            shutdown_baseline,
            MobileOperatingLedgerV1::empty(),
        )
    }

    /// 从生命周期快照、停产基线与移动经营平滑账本构造组合快照。
    pub fn new_with_mobile_operating(
        lifecycle: CompanyLifecycleSnapshotV1,
        shutdown_baseline: IndustryDisruptionLedgerSnapshotV1,
        mobile_operating: MobileOperatingLedgerV1,
    ) -> Result<Self, CompanyDayError> {
        Self::new_with_components(
            lifecycle,
            shutdown_baseline,
            mobile_operating,
            Arc::new(QuarterlyFinancialHistoryV1::empty()),
        )
    }

    /// 从生命周期、停产基线、移动经营账本与季度财务历史构造组合快照。
    pub fn new_with_quarterly_financial_history(
        lifecycle: CompanyLifecycleSnapshotV1,
        shutdown_baseline: IndustryDisruptionLedgerSnapshotV1,
        mobile_operating: MobileOperatingLedgerV1,
        quarterly_financial_history: QuarterlyFinancialHistoryV1,
    ) -> Result<Self, CompanyDayError> {
        Self::new_with_components(
            lifecycle,
            shutdown_baseline,
            mobile_operating,
            Arc::new(quarterly_financial_history),
        )
    }

    fn new_with_components(
        lifecycle: CompanyLifecycleSnapshotV1,
        shutdown_baseline: IndustryDisruptionLedgerSnapshotV1,
        mobile_operating: MobileOperatingLedgerV1,
        quarterly_financial_history: Arc<QuarterlyFinancialHistoryV1>,
    ) -> Result<Self, CompanyDayError> {
        let (last_lifecycle_game_day, last_capture_sequence) = lifecycle_watermark(&lifecycle);
        let mut snapshot = Self {
            lifecycle,
            shutdown_baseline,
            mobile_operating,
            quarterly_financial_history,
            last_lifecycle_game_day,
            last_capture_sequence,
            state_hash: String::new(),
        };
        snapshot.state_hash = snapshot.compute_state_hash()?;
        Ok(snapshot)
    }

    /// 把旧档生命周期快照包装为空停产基线的新组合快照。
    pub fn from_legacy_lifecycle_snapshot(
        lifecycle: CompanyLifecycleSnapshotV1,
    ) -> Result<Self, CompanyDayError> {
        Self::new(lifecycle, IndustryDisruptionLedgerSnapshotV1::empty()?)
    }

    /// 创建空组合快照。
    pub fn empty() -> Result<Self, CompanyDayError> {
        Self::from_legacy_lifecycle_snapshot(CompanyLifecycleSnapshotV1::empty()?)
    }

    /// 返回公司生命周期快照。
    #[must_use]
    pub const fn lifecycle(&self) -> &CompanyLifecycleSnapshotV1 {
        &self.lifecycle
    }

    /// 返回停产基线原始事实账。
    #[must_use]
    pub const fn shutdown_baseline(&self) -> &IndustryDisruptionLedgerSnapshotV1 {
        &self.shutdown_baseline
    }

    /// 返回已提交的移动经营平滑账本。
    #[must_use]
    pub const fn mobile_operating(&self) -> &MobileOperatingLedgerV1 {
        &self.mobile_operating
    }

    /// 返回随公司日组合快照提交的有界季度财务历史。
    #[must_use]
    pub fn quarterly_financial_history(&self) -> &QuarterlyFinancialHistoryV1 {
        &self.quarterly_financial_history
    }

    /// 返回已提交生命周期观察的最高游戏日；旧空档返回 `None`。
    #[must_use]
    pub const fn last_lifecycle_game_day(&self) -> Option<u64> {
        self.last_lifecycle_game_day
    }

    /// 返回最高游戏日上已提交的最大捕获序列。
    #[must_use]
    pub const fn last_capture_sequence(&self) -> Option<u64> {
        self.last_capture_sequence
    }

    /// 返回组合状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 重新计算组合状态哈希。
    pub fn recompute_state_hash(&self) -> Result<String, CompanyDayError> {
        self.compute_state_hash()
    }

    fn compute_state_hash(&self) -> Result<String, CompanyDayError> {
        let mobile_hash = if self.mobile_operating.is_empty() {
            None
        } else {
            Some(
                self.mobile_operating
                    .state_hash()
                    .map_err(CompanyDayError::from)?,
            )
        };
        let financial_hash = if self.quarterly_financial_history.is_empty() {
            None
        } else {
            Some(
                self.quarterly_financial_history
                    .state_hash()
                    .map_err(CompanyDayError::from)?,
            )
        };
        compute_company_day_state_hash(
            self.lifecycle.state_hash(),
            self.shutdown_baseline.state_hash(),
            self.last_lifecycle_game_day,
            self.last_capture_sequence,
            mobile_hash.as_deref(),
            financial_hash.as_deref(),
        )
    }
}

fn compute_company_day_state_hash(
    lifecycle_state_hash: &str,
    shutdown_baseline_state_hash: &str,
    last_lifecycle_game_day: Option<u64>,
    last_capture_sequence: Option<u64>,
    mobile_operating_state_hash: Option<&str>,
    quarterly_financial_history_state_hash: Option<&str>,
) -> Result<String, CompanyDayError> {
    let mut writer = CanonicalWriter::new(COMPANY_DAY_STATE_HASH_DOMAIN_V1).map_err(|failure| {
        error(
            CompanyDayErrorCodeV1::CanonicalEncoding,
            format!("company day state hash failed: {failure}"),
        )
    })?;
    hash_text(&mut writer, &COMPANY_DAY_SCHEMA_VERSION_V1.to_string())?;
    hash_text(&mut writer, &COMPANY_DAY_ENCODING_VERSION_V1.to_string())?;
    hash_text(&mut writer, lifecycle_state_hash)?;
    hash_text(&mut writer, shutdown_baseline_state_hash)?;
    hash_optional_u64(&mut writer, last_lifecycle_game_day)?;
    hash_optional_u64(&mut writer, last_capture_sequence)?;
    if let Some(mobile_hash) = mobile_operating_state_hash {
        hash_text(&mut writer, MOBILE_OPERATING_STATE_HASH_MARKER_V1)?;
        hash_text(&mut writer, mobile_hash)?;
    }
    if let Some(financial_hash) = quarterly_financial_history_state_hash {
        hash_text(&mut writer, QUARTERLY_FINANCIAL_STATE_HASH_MARKER_V1)?;
        hash_text(&mut writer, financial_hash)?;
    }
    Ok(writer.finish_hex())
}

fn committed_snapshot_hashes_for(
    lifecycle: &CompanyLifecycleEngineV1,
    shutdown_baseline: &IndustryDisruptionLedgerSnapshotV1,
    mobile_operating: &MobileOperatingLedgerV1,
    quarterly_financial_history: &QuarterlyFinancialHistoryV1,
) -> Result<(String, String), CompanyDayError> {
    let (lifecycle_state_hash, (last_lifecycle_game_day, last_capture_sequence)) =
        lifecycle.lifecycle_state_hash_and_watermark()?;
    let mobile_hash = if mobile_operating.is_empty() {
        None
    } else {
        Some(
            mobile_operating
                .state_hash()
                .map_err(CompanyDayError::from)?,
        )
    };
    let financial_hash = if quarterly_financial_history.is_empty() {
        None
    } else {
        Some(
            quarterly_financial_history
                .state_hash()
                .map_err(CompanyDayError::from)?,
        )
    };
    let snapshot_hash = compute_company_day_state_hash(
        &lifecycle_state_hash,
        shutdown_baseline.state_hash(),
        last_lifecycle_game_day,
        last_capture_sequence,
        mobile_hash.as_deref(),
        financial_hash.as_deref(),
    )?;
    Ok((snapshot_hash, lifecycle_state_hash))
}

/// 公司生命周期与停产基线共享的 committed side domain。
#[derive(Clone)]
pub struct CompanyDayDomainV1 {
    owner_id: u64,
    lifecycle: CompanyLifecycleEngineV1,
    shutdown_baseline: IndustryDisruptionLedgerSnapshotV1,
    mobile_operating: MobileOperatingLedgerV1,
    // 与快照共享同一写时复制历史，避免每次日切深拷贝历史映射。
    quarterly_financial_history: Arc<QuarterlyFinancialHistoryV1>,
    cached_hashes: Option<(String, String)>,
    catalog_closure_validated: bool,
}

impl CompanyDayDomainV1 {
    /// 创建空公司日域。
    pub fn new(catalog: CompanyCatalogV1) -> Result<Self, CompanyDayError> {
        validate_catalog_entries(&catalog)?;
        let lifecycle = CompanyLifecycleEngineV1::new(catalog);
        let shutdown_baseline = IndustryDisruptionLedgerSnapshotV1::empty()?;
        let mobile_operating = MobileOperatingLedgerV1::empty();
        let quarterly_financial_history = Arc::new(QuarterlyFinancialHistoryV1::empty());
        let cached_hashes = committed_snapshot_hashes_for(
            &lifecycle,
            &shutdown_baseline,
            &mobile_operating,
            &quarterly_financial_history,
        )?;
        Ok(Self {
            owner_id: NEXT_COMPANY_DAY_OWNER_ID_V1.fetch_add(1, Ordering::Relaxed),
            lifecycle,
            shutdown_baseline,
            mobile_operating,
            quarterly_financial_history,
            cached_hashes: Some(cached_hashes),
            catalog_closure_validated: true,
        })
    }

    /// 从组合快照恢复公司日域，并再次校验目录/身份闭合。
    pub fn restore(
        snapshot: CompanyDaySnapshotV1,
        catalog: CompanyCatalogV1,
    ) -> Result<Self, CompanyDayError> {
        validate_catalog_entries(&catalog)?;
        if snapshot.recompute_state_hash()? != snapshot.state_hash() {
            return Err(corrupted("company day snapshot state hash mismatch"));
        }
        let cached_hashes = Some((
            snapshot.state_hash().to_owned(),
            snapshot.lifecycle().state_hash().to_owned(),
        ));
        let lifecycle = CompanyLifecycleEngineV1::restore(snapshot.lifecycle.clone(), catalog)?;
        validate_catalog_identity_closure(&lifecycle)?;
        Ok(Self {
            owner_id: NEXT_COMPANY_DAY_OWNER_ID_V1.fetch_add(1, Ordering::Relaxed),
            lifecycle,
            shutdown_baseline: snapshot.shutdown_baseline,
            mobile_operating: snapshot.mobile_operating,
            quarterly_financial_history: snapshot.quarterly_financial_history,
            cached_hashes,
            catalog_closure_validated: true,
        })
    }

    /// 捕获同时包含生命周期、停产基线、移动经营账本与季度财务历史的不可变快照。
    pub fn capture_snapshot(&self) -> Result<CompanyDaySnapshotV1, CompanyDayError> {
        CompanyDaySnapshotV1::new_with_components(
            self.lifecycle.capture_snapshot()?,
            self.shutdown_baseline.clone(),
            self.mobile_operating.clone(),
            self.quarterly_financial_history.clone(),
        )
    }

    /// 返回只读公司生命周期引擎。
    #[must_use]
    pub const fn lifecycle(&self) -> &CompanyLifecycleEngineV1 {
        &self.lifecycle
    }

    /// 返回可变公司生命周期引擎。
    ///
    /// 该入口供 live handle 在候选副本上执行结算或所有权命令；取得可变引用时立即作废旧摘要缓存，
    /// 下一次哈希读取再重新派生。
    pub fn lifecycle_mut(&mut self) -> &mut CompanyLifecycleEngineV1 {
        self.cached_hashes = None;
        self.catalog_closure_validated = false;
        &mut self.lifecycle
    }

    /// 以严格追加方式合并缺失目录条目，保留全部既有条目、身份和生命周期历史。
    ///
    /// 数据流与边界：调用方只提供旧档中不存在的新条目；本方法先校验公司编号、势力/行业
    /// 唯一键、双语名称和 Ticker 全局唯一，再把“旧目录 + additions”与本快照交给同一候选
    /// 副本恢复。既有条目绝不被覆盖、重命名或重算身份，旧公司状态也不会因补目录被删除。
    ///
    /// 不变量与失败语义：目录编号必须由来源 Mod、势力、行业和画像按可移植算法重新计算并
    /// 与输入一致；新目录必须同时通过身份闭包和快照哈希校验。任何重复、冲突或恢复失败都在
    /// 发布前返回错误，调用方只能提交旧候选，不能留下半追加目录或半重算生命周期状态。
    pub fn append_catalog_entries(
        &self,
        mut additions: Vec<CompanyCatalogEntryV1>,
    ) -> Result<Self, CompanyDayError> {
        if additions.is_empty() {
            return Ok(self.clone());
        }
        if !self.lifecycle.supports_catalog_continuation() {
            // 旧式财团状态没有 catalog_origin；恢复时会合法退回空目录。此时追加任何条目
            // 都无法保留在生命周期中，必须在候选发布前明确拒绝，不能返回“成功但目录为空”。
            return Err(corrupted(
                "legacy company lifecycle cannot append catalog entries without identity migration",
            ));
        }
        additions.sort_by(|left, right| {
            left.source_mod_id()
                .cmp(right.source_mod_id())
                .then_with(|| left.faction_id().cmp(right.faction_id()))
                .then_with(|| left.category_id().cmp(right.category_id()))
                .then_with(|| left.profile_id().cmp(right.profile_id()))
        });
        let existing = self.lifecycle.catalog();
        let mut company_ids: BTreeSet<String> = existing
            .entries()
            .iter()
            .map(|entry| entry.company_id().to_owned())
            .collect();
        let mut faction_categories: BTreeSet<(String, String)> = existing
            .entries()
            .iter()
            .map(|entry| {
                (
                    entry.faction_id().trim().to_lowercase(),
                    entry.category_id().trim().to_lowercase(),
                )
            })
            .collect();
        let mut chinese_names: BTreeSet<String> = existing
            .entries()
            .iter()
            .map(|entry| entry.chinese_name().to_owned())
            .collect();
        let mut english_names: BTreeSet<String> = existing
            .entries()
            .iter()
            .map(|entry| entry.english_name().trim().to_lowercase())
            .collect();
        let mut tickers: BTreeSet<String> = existing
            .entries()
            .iter()
            .map(|entry| entry.ticker().to_owned())
            .collect();
        for entry in &additions {
            let faction_category = (
                entry.faction_id().trim().to_lowercase(),
                entry.category_id().trim().to_lowercase(),
            );
            if !company_ids.insert(entry.company_id().to_owned())
                || !faction_categories.insert(faction_category)
                || !chinese_names.insert(entry.chinese_name().to_owned())
                || !english_names.insert(entry.english_name().trim().to_lowercase())
                || !tickers.insert(entry.ticker().to_owned())
            {
                return Err(corrupted(
                    "company catalog append must be strictly additive and globally unique",
                ));
            }
        }
        let mut merged_entries = existing.entries().to_vec();
        merged_entries.extend(additions);
        let catalog = CompanyCatalogV1::of(merged_entries)?;
        validate_catalog_entries(&catalog)?;
        let snapshot = self.capture_snapshot()?;
        Self::restore(snapshot, catalog)
    }

    /// 返回只读停产基线原始事实账。
    #[must_use]
    pub const fn shutdown_baseline(&self) -> &IndustryDisruptionLedgerSnapshotV1 {
        &self.shutdown_baseline
    }

    /// 返回只读移动经营平滑账本。
    #[must_use]
    pub const fn mobile_operating(&self) -> &MobileOperatingLedgerV1 {
        &self.mobile_operating
    }

    /// 返回只读季度财务历史。
    #[must_use]
    pub fn quarterly_financial_history(&self) -> &QuarterlyFinancialHistoryV1 {
        &self.quarterly_financial_history
    }

    /// 返回当前 committed 组合状态哈希。
    pub fn state_hash(&self) -> Result<String, CompanyDayError> {
        self.committed_snapshot_state_hash()
    }

    /// 直接从当前引擎和历史游标派生与不可变快照一致的组合哈希，避免为读哈希复制整份历史。
    pub fn committed_snapshot_state_hash(&self) -> Result<String, CompanyDayError> {
        Ok(self.committed_snapshot_hashes()?.0)
    }

    /// 一次遍历同时派生公司日组合哈希与生命周期快照哈希。
    pub fn committed_snapshot_hashes(&self) -> Result<(String, String), CompanyDayError> {
        if let Some(cached) = &self.cached_hashes {
            return Ok(cached.clone());
        }
        committed_snapshot_hashes_for(
            &self.lifecycle,
            &self.shutdown_baseline,
            &self.mobile_operating,
            &self.quarterly_financial_history,
        )
    }

    /// 直接派生当前生命周期引擎的规范快照哈希，不复制历史事件与批次。
    pub fn committed_lifecycle_state_hash(&self) -> Result<String, CompanyDayError> {
        if let Some((_, lifecycle_hash)) = &self.cached_hashes {
            return Ok(lifecycle_hash.clone());
        }
        Ok(self.lifecycle.lifecycle_state_hash()?)
    }

    /// 准备一次完整公司日事务候选，不修改当前 committed 状态。
    pub fn prepare(
        &self,
        observation: &CompanyDayObservationV1,
    ) -> Result<CompanyDayCandidateV1, CompanyDayError> {
        let base_snapshot = self.capture_snapshot()?;
        let batch = observation.batch();
        let policy = observation.policy();
        let game_day = observation.game_day();
        let allow_same_day_initialization_refresh = base_snapshot.last_lifecycle_game_day()
            == Some(game_day)
            && base_snapshot.last_capture_sequence() == Some(0)
            && batch.capture_sequence() > 0;

        if batch.game_day() != game_day {
            return Ok(self.rejected_candidate(
                base_snapshot,
                CompanyDayReasonCodeV1::GameDayMismatch,
                None,
                None,
            ));
        }

        if let Some(record) = base_snapshot
            .lifecycle()
            .batches()
            .iter()
            .find(|record| record.batch().idempotency_key() == batch.idempotency_key())
        {
            if record.batch() != batch || record.policy_hash() != policy.policy_hash() {
                return Ok(self.rejected_candidate(
                    base_snapshot,
                    CompanyDayReasonCodeV1::IdempotencyConflict,
                    Some(CompanyLifecycleMutationStatusV1::Conflict),
                    Some(CompanyLifecycleReasonCodeV1::IdempotencyConflict),
                ));
            }
            let (baseline, disposition, reject) = validate_shutdown_baseline(
                &base_snapshot,
                observation.shutdown_baseline(),
                game_day,
                allow_same_day_initialization_refresh,
            );
            if let Some(reason) = reject {
                return Ok(self.rejected_candidate(
                    base_snapshot,
                    reason,
                    Some(CompanyLifecycleMutationStatusV1::Replayed),
                    None,
                ));
            }
            let baseline = baseline.unwrap_or_else(|| base_snapshot.shutdown_baseline().clone());
            let after_snapshot = CompanyDaySnapshotV1::new_with_components(
                base_snapshot.lifecycle().clone(),
                baseline,
                base_snapshot.mobile_operating().clone(),
                base_snapshot.quarterly_financial_history.clone(),
            )?;
            let applied = disposition == ShutdownBaselineDispositionV1::Applied;
            let status = if applied {
                CompanyDayMutationStatusV1::Applied
            } else {
                CompanyDayMutationStatusV1::Replayed
            };
            let result = CompanyDayMutationResultV1 {
                status,
                reason_code: None,
                lifecycle_status: Some(CompanyLifecycleMutationStatusV1::Replayed),
                lifecycle_reason_code: None,
                events: record.events().to_vec(),
                shutdown_baseline: disposition,
                state_hash: after_snapshot.state_hash().to_owned(),
            };
            return Ok(CompanyDayCandidateV1 {
                owner_id: self.owner_id,
                base_snapshot,
                after_snapshot: applied.then_some(after_snapshot),
                result,
                published: false,
            });
        }

        if batch.scan_status() != CompanyScanStatus::Complete || !batch.adapter_enabled() {
            return Ok(self.rejected_candidate(
                base_snapshot,
                CompanyDayReasonCodeV1::IncompleteObservation,
                None,
                None,
            ));
        }
        if let Some(reason) = validate_order(&base_snapshot, batch) {
            return Ok(self.rejected_candidate(base_snapshot, reason, None, None));
        }

        if validate_catalog_entries(self.lifecycle.catalog()).is_err()
            || validate_catalog_identity_closure(&self.lifecycle).is_err()
        {
            return Ok(self.rejected_candidate(
                base_snapshot,
                CompanyDayReasonCodeV1::CatalogIdentityMismatch,
                None,
                None,
            ));
        }
        if let Err(reason) = validate_market_closure(&self.lifecycle, batch) {
            return Ok(self.rejected_candidate(base_snapshot, reason, None, None));
        }

        let (candidate_baseline, baseline_disposition, baseline_reject) =
            validate_shutdown_baseline(
                &base_snapshot,
                observation.shutdown_baseline(),
                game_day,
                allow_same_day_initialization_refresh,
            );
        if let Some(reason) = baseline_reject {
            return Ok(self.rejected_candidate(base_snapshot, reason, None, None));
        }

        let mut candidate_engine = self.lifecycle.clone();
        let eligible_companies = self
            .lifecycle
            .state_values()
            .filter(|state| state.listed())
            .map(|state| {
                (
                    state.identity().company_id().to_owned(),
                    state.identity().normalized_sector().to_owned(),
                )
            })
            .collect::<BTreeMap<_, _>>();
        let candidate_mobile = self
            .mobile_operating
            .advance(
                game_day,
                &eligible_companies,
                observation.mobile_operating_observations(),
            )
            .map_err(|failure| error(CompanyDayErrorCodeV1::InvalidInput, failure.to_string()))?;
        let candidate_financial_history = if observation
            .quarterly_financial_observations()
            .is_empty()
        {
            self.quarterly_financial_history.clone()
        } else {
            Arc::new(
                self.quarterly_financial_history
                    .record_quarter_close(game_day, observation.quarterly_financial_observations())
                    .map_err(|failure| {
                        error(CompanyDayErrorCodeV1::InvalidInput, failure.to_string())
                    })?,
            )
        };
        let lifecycle = candidate_engine.observe_with_mobile(batch, policy, &candidate_mobile);
        match lifecycle.status() {
            CompanyLifecycleMutationStatusV1::Applied => {
                let baseline =
                    candidate_baseline.unwrap_or_else(|| base_snapshot.shutdown_baseline().clone());
                let after_snapshot = CompanyDaySnapshotV1::new_with_components(
                    candidate_engine.capture_snapshot()?,
                    baseline,
                    candidate_mobile,
                    candidate_financial_history,
                )?;
                let result = CompanyDayMutationResultV1::from_lifecycle(
                    CompanyDayMutationStatusV1::Applied,
                    None,
                    Some(&lifecycle),
                    baseline_disposition,
                    after_snapshot.state_hash().to_owned(),
                );
                Ok(CompanyDayCandidateV1 {
                    owner_id: self.owner_id,
                    base_snapshot,
                    after_snapshot: Some(after_snapshot),
                    result,
                    published: false,
                })
            }
            CompanyLifecycleMutationStatusV1::Replayed => {
                let baseline =
                    candidate_baseline.unwrap_or_else(|| base_snapshot.shutdown_baseline().clone());
                let after_snapshot = CompanyDaySnapshotV1::new_with_components(
                    base_snapshot.lifecycle().clone(),
                    baseline,
                    base_snapshot.mobile_operating().clone(),
                    base_snapshot.quarterly_financial_history.clone(),
                )?;
                let applied = baseline_disposition == ShutdownBaselineDispositionV1::Applied;
                let result = CompanyDayMutationResultV1::from_lifecycle(
                    if applied {
                        CompanyDayMutationStatusV1::Applied
                    } else {
                        CompanyDayMutationStatusV1::Replayed
                    },
                    None,
                    Some(&lifecycle),
                    baseline_disposition,
                    after_snapshot.state_hash().to_owned(),
                );
                Ok(CompanyDayCandidateV1 {
                    owner_id: self.owner_id,
                    base_snapshot,
                    after_snapshot: applied.then_some(after_snapshot),
                    result,
                    published: false,
                })
            }
            CompanyLifecycleMutationStatusV1::Conflict => Ok(self.rejected_candidate(
                base_snapshot,
                CompanyDayReasonCodeV1::IdempotencyConflict,
                Some(lifecycle.status()),
                lifecycle.reason_code(),
            )),
            CompanyLifecycleMutationStatusV1::Rejected => Ok(self.rejected_candidate(
                base_snapshot,
                CompanyDayReasonCodeV1::LifecycleRejected,
                Some(lifecycle.status()),
                lifecycle.reason_code(),
            )),
        }
    }

    /// 按显式字段准备一次完整公司日观察候选。
    pub fn prepare_day(
        &self,
        batch: &CompanyObservationBatchV1,
        policy: &CompanyLifecyclePolicyV1,
        game_day: u64,
        shutdown_baseline: ShutdownBaselineObservationV1,
    ) -> Result<CompanyDayCandidateV1, CompanyDayError> {
        self.prepare(&CompanyDayObservationV1 {
            batch: batch.clone(),
            policy: policy.clone(),
            game_day,
            shutdown_baseline,
            mobile_operating_observations: Vec::new(),
            quarterly_financial_observations: Vec::new(),
        })
    }

    /// 原子提交此前准备的候选。
    pub fn commit_prepared(
        &mut self,
        candidate: &mut CompanyDayCandidateV1,
    ) -> Result<CompanyDayMutationResultV1, CompanyDayError> {
        self.check_candidate_owner(candidate)?;
        if candidate.published {
            return Err(error(
                CompanyDayErrorCodeV1::CandidateAlreadyPublished,
                "company day candidate was already published",
            ));
        }
        let current = self.capture_snapshot()?;
        if current != candidate.base_snapshot {
            return Err(error(
                CompanyDayErrorCodeV1::CandidateStale,
                "company day candidate became stale",
            ));
        }
        let Some(after) = candidate.after_snapshot.clone() else {
            return Ok(candidate.result.clone());
        };
        let lifecycle = CompanyLifecycleEngineV1::restore(
            after.lifecycle.clone(),
            self.lifecycle.catalog().clone(),
        )?;
        let cached_hashes = Some((
            after.state_hash().to_owned(),
            after.lifecycle().state_hash().to_owned(),
        ));
        self.lifecycle = lifecycle;
        self.shutdown_baseline = after.shutdown_baseline;
        self.mobile_operating = after.mobile_operating;
        self.quarterly_financial_history = after.quarterly_financial_history;
        self.cached_hashes = cached_hashes;
        candidate.published = true;
        Ok(candidate.result.clone())
    }

    /// 回滚已经提交的候选；若观察到后续 committed 状态则拒绝。
    pub fn rollback_prepared(
        &mut self,
        candidate: &mut CompanyDayCandidateV1,
    ) -> Result<(), CompanyDayError> {
        self.check_candidate_owner(candidate)?;
        if !candidate.published {
            return Ok(());
        }
        let Some(after) = candidate.after_snapshot.as_ref() else {
            return Ok(());
        };
        if self.capture_snapshot()? != *after {
            return Err(error(
                CompanyDayErrorCodeV1::CandidateStale,
                "company day rollback observed later state",
            ));
        }
        let restored = CompanyLifecycleEngineV1::restore(
            candidate.base_snapshot.lifecycle.clone(),
            self.lifecycle.catalog().clone(),
        )?;
        let cached_hashes = Some((
            candidate.base_snapshot.state_hash().to_owned(),
            candidate.base_snapshot.lifecycle().state_hash().to_owned(),
        ));
        self.lifecycle = restored;
        self.shutdown_baseline = candidate.base_snapshot.shutdown_baseline.clone();
        self.mobile_operating = candidate.base_snapshot.mobile_operating.clone();
        self.quarterly_financial_history =
            candidate.base_snapshot.quarterly_financial_history.clone();
        self.cached_hashes = cached_hashes;
        candidate.published = false;
        Ok(())
    }

    /// 在一个原子事务中执行公司日观察并立即提交。
    pub fn observe(
        &mut self,
        observation: &CompanyDayObservationV1,
    ) -> Result<CompanyDayMutationResultV1, CompanyDayError> {
        let batch = observation.batch();
        let policy = observation.policy();
        let game_day = observation.game_day();
        let (last_lifecycle_game_day, last_capture_sequence) = self.lifecycle.lifecycle_watermark();
        let allow_same_day_initialization_refresh = last_lifecycle_game_day == Some(game_day)
            && last_capture_sequence == Some(0)
            && batch.capture_sequence() > 0;

        if batch.game_day() != game_day {
            let state_hash = self.committed_snapshot_state_hash()?;
            return Ok(CompanyDayMutationResultV1::rejected(
                CompanyDayReasonCodeV1::GameDayMismatch,
                &state_hash,
                None,
                None,
            ));
        }

        if let Some(record) = self.lifecycle.batch_record(batch.idempotency_key())? {
            if record.batch() != batch || record.policy_hash() != policy.policy_hash() {
                let state_hash = self.committed_snapshot_state_hash()?;
                return Ok(CompanyDayMutationResultV1::rejected(
                    CompanyDayReasonCodeV1::IdempotencyConflict,
                    &state_hash,
                    Some(CompanyLifecycleMutationStatusV1::Conflict),
                    Some(CompanyLifecycleReasonCodeV1::IdempotencyConflict),
                ));
            }
            let (baseline, disposition, reject) = validate_shutdown_baseline_components(
                &self.shutdown_baseline,
                observation.shutdown_baseline(),
                game_day,
                allow_same_day_initialization_refresh,
            );
            if let Some(reason) = reject {
                let state_hash = self.committed_snapshot_state_hash()?;
                return Ok(CompanyDayMutationResultV1::rejected(
                    reason,
                    &state_hash,
                    Some(CompanyLifecycleMutationStatusV1::Replayed),
                    None,
                ));
            }
            if disposition == ShutdownBaselineDispositionV1::Applied {
                let baseline = baseline
                    .ok_or_else(|| corrupted("applied shutdown baseline candidate is missing"))?;
                self.shutdown_baseline = baseline;
                self.refresh_cached_hashes()?;
            }
            let state_hash = self.committed_snapshot_state_hash()?;
            let status = if disposition == ShutdownBaselineDispositionV1::Applied {
                CompanyDayMutationStatusV1::Applied
            } else {
                CompanyDayMutationStatusV1::Replayed
            };
            return Ok(CompanyDayMutationResultV1 {
                status,
                reason_code: None,
                lifecycle_status: Some(CompanyLifecycleMutationStatusV1::Replayed),
                lifecycle_reason_code: None,
                events: record.events().to_vec(),
                shutdown_baseline: disposition,
                state_hash,
            });
        }

        if batch.scan_status() != CompanyScanStatus::Complete || !batch.adapter_enabled() {
            let state_hash = self.committed_snapshot_state_hash()?;
            return Ok(CompanyDayMutationResultV1::rejected(
                CompanyDayReasonCodeV1::IncompleteObservation,
                &state_hash,
                None,
                None,
            ));
        }
        if let Some(reason) =
            validate_order_components(last_lifecycle_game_day, last_capture_sequence, batch)
        {
            let state_hash = self.committed_snapshot_state_hash()?;
            return Ok(CompanyDayMutationResultV1::rejected(
                reason,
                &state_hash,
                None,
                None,
            ));
        }
        if !self.catalog_closure_validated {
            if validate_catalog_entries(self.lifecycle.catalog()).is_err()
                || validate_catalog_identity_closure(&self.lifecycle).is_err()
            {
                let state_hash = self.committed_snapshot_state_hash()?;
                return Ok(CompanyDayMutationResultV1::rejected(
                    CompanyDayReasonCodeV1::CatalogIdentityMismatch,
                    &state_hash,
                    None,
                    None,
                ));
            }
            self.catalog_closure_validated = true;
        }
        if let Err(reason) = validate_market_closure(&self.lifecycle, batch) {
            let state_hash = self.committed_snapshot_state_hash()?;
            return Ok(CompanyDayMutationResultV1::rejected(
                reason,
                &state_hash,
                None,
                None,
            ));
        }
        let (candidate_baseline, baseline_disposition, baseline_reject) =
            validate_shutdown_baseline_components(
                &self.shutdown_baseline,
                observation.shutdown_baseline(),
                game_day,
                allow_same_day_initialization_refresh,
            );
        if let Some(reason) = baseline_reject {
            let state_hash = self.committed_snapshot_state_hash()?;
            return Ok(CompanyDayMutationResultV1::rejected(
                reason,
                &state_hash,
                None,
                None,
            ));
        }

        let eligible_companies = self
            .lifecycle
            .state_values()
            .filter(|state| state.listed())
            .map(|state| {
                (
                    state.identity().company_id().to_owned(),
                    state.identity().normalized_sector().to_owned(),
                )
            })
            .collect::<BTreeMap<_, _>>();
        let candidate_mobile = self
            .mobile_operating
            .advance(
                game_day,
                &eligible_companies,
                observation.mobile_operating_observations(),
            )
            .map_err(|failure| error(CompanyDayErrorCodeV1::InvalidInput, failure.to_string()))?;
        let candidate_financial_history = if observation
            .quarterly_financial_observations()
            .is_empty()
        {
            self.quarterly_financial_history.clone()
        } else {
            Arc::new(
                self.quarterly_financial_history
                    .record_quarter_close(game_day, observation.quarterly_financial_observations())
                    .map_err(|failure| {
                        error(CompanyDayErrorCodeV1::InvalidInput, failure.to_string())
                    })?,
            )
        };
        let lifecycle = self
            .lifecycle
            .observe_with_mobile(batch, policy, &candidate_mobile);
        match lifecycle.status() {
            CompanyLifecycleMutationStatusV1::Applied => {
                self.mobile_operating = candidate_mobile;
                self.quarterly_financial_history = candidate_financial_history;
                if baseline_disposition == ShutdownBaselineDispositionV1::Applied {
                    let baseline = candidate_baseline.ok_or_else(|| {
                        corrupted("applied shutdown baseline candidate is missing")
                    })?;
                    self.shutdown_baseline = baseline;
                }
                self.refresh_cached_hashes()?;
                let state_hash = self.committed_snapshot_state_hash()?;
                Ok(CompanyDayMutationResultV1::from_lifecycle(
                    CompanyDayMutationStatusV1::Applied,
                    None,
                    Some(&lifecycle),
                    baseline_disposition,
                    state_hash,
                ))
            }
            CompanyLifecycleMutationStatusV1::Replayed => {
                if baseline_disposition == ShutdownBaselineDispositionV1::Applied {
                    let baseline = candidate_baseline.ok_or_else(|| {
                        corrupted("applied shutdown baseline candidate is missing")
                    })?;
                    self.shutdown_baseline = baseline;
                    self.refresh_cached_hashes()?;
                }
                let state_hash = self.committed_snapshot_state_hash()?;
                let status = if baseline_disposition == ShutdownBaselineDispositionV1::Applied {
                    CompanyDayMutationStatusV1::Applied
                } else {
                    CompanyDayMutationStatusV1::Replayed
                };
                Ok(CompanyDayMutationResultV1::from_lifecycle(
                    status,
                    None,
                    Some(&lifecycle),
                    baseline_disposition,
                    state_hash,
                ))
            }
            CompanyLifecycleMutationStatusV1::Conflict => {
                let state_hash = self.committed_snapshot_state_hash()?;
                Ok(CompanyDayMutationResultV1::rejected(
                    CompanyDayReasonCodeV1::IdempotencyConflict,
                    &state_hash,
                    Some(CompanyLifecycleMutationStatusV1::Conflict),
                    Some(CompanyLifecycleReasonCodeV1::IdempotencyConflict),
                ))
            }
            CompanyLifecycleMutationStatusV1::Rejected => {
                let state_hash = self.committed_snapshot_state_hash()?;
                Ok(CompanyDayMutationResultV1::rejected(
                    CompanyDayReasonCodeV1::LifecycleRejected,
                    &state_hash,
                    Some(CompanyLifecycleMutationStatusV1::Rejected),
                    lifecycle.reason_code(),
                ))
            }
        }
    }

    /// 在一个原子事务中执行标准公司日观察并立即提交。
    pub fn observe_day(
        &mut self,
        batch: &CompanyObservationBatchV1,
        policy: &CompanyLifecyclePolicyV1,
        game_day: u64,
        shutdown_baseline: ShutdownBaselineObservationV1,
    ) -> Result<CompanyDayMutationResultV1, CompanyDayError> {
        self.observe_day_with_mobile(batch, policy, game_day, shutdown_baseline, Vec::new())
    }

    /// 在一个原子事务中执行带活跃移动经营观察的公司日事务并立即提交。
    pub fn observe_day_with_mobile(
        &mut self,
        batch: &CompanyObservationBatchV1,
        policy: &CompanyLifecyclePolicyV1,
        game_day: u64,
        shutdown_baseline: ShutdownBaselineObservationV1,
        mobile_operating_observations: Vec<MobileOperatingObservationV1>,
    ) -> Result<CompanyDayMutationResultV1, CompanyDayError> {
        self.observe_day_with_mobile_and_quarterly_financials(
            batch,
            policy,
            game_day,
            shutdown_baseline,
            mobile_operating_observations,
            Vec::new(),
        )
    }

    /// 在原子事务中执行带移动经营与季末财务观察的公司日提交。
    ///
    /// 季末财务列表由上层仅在季度收盘日填充；非季末日必须为空，避免把日常投影误记成季度
    /// 事实或让高频路径承担额外历史复制。
    pub fn observe_day_with_mobile_and_quarterly_financials(
        &mut self,
        batch: &CompanyObservationBatchV1,
        policy: &CompanyLifecyclePolicyV1,
        game_day: u64,
        shutdown_baseline: ShutdownBaselineObservationV1,
        mobile_operating_observations: Vec<MobileOperatingObservationV1>,
        quarterly_financial_observations: Vec<CompanyQuarterlyFinancialObservationV1>,
    ) -> Result<CompanyDayMutationResultV1, CompanyDayError> {
        let observation = CompanyDayObservationV1 {
            batch: batch.clone(),
            policy: policy.clone(),
            game_day,
            shutdown_baseline,
            mobile_operating_observations,
            quarterly_financial_observations,
        };
        self.observe(&observation)
    }

    fn check_candidate_owner(
        &self,
        candidate: &CompanyDayCandidateV1,
    ) -> Result<(), CompanyDayError> {
        if candidate.owner_id != self.owner_id {
            return Err(error(
                CompanyDayErrorCodeV1::CandidateOwnerMismatch,
                "company day candidate belongs to another owner",
            ));
        }
        Ok(())
    }

    fn refresh_cached_hashes(&mut self) -> Result<(), CompanyDayError> {
        let hashes = committed_snapshot_hashes_for(
            &self.lifecycle,
            &self.shutdown_baseline,
            &self.mobile_operating,
            &self.quarterly_financial_history,
        )?;
        self.cached_hashes = Some(hashes);
        Ok(())
    }

    fn rejected_candidate(
        &self,
        base_snapshot: CompanyDaySnapshotV1,
        reason_code: CompanyDayReasonCodeV1,
        lifecycle_status: Option<CompanyLifecycleMutationStatusV1>,
        lifecycle_reason_code: Option<CompanyLifecycleReasonCodeV1>,
    ) -> CompanyDayCandidateV1 {
        let state_hash = base_snapshot.state_hash().to_owned();
        CompanyDayCandidateV1 {
            owner_id: self.owner_id,
            result: CompanyDayMutationResultV1::rejected(
                reason_code,
                &state_hash,
                lifecycle_status,
                lifecycle_reason_code,
            ),
            base_snapshot,
            after_snapshot: None,
            published: false,
        }
    }
}

/// 准备后尚未提交的公司日候选。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyDayCandidateV1 {
    owner_id: u64,
    base_snapshot: CompanyDaySnapshotV1,
    after_snapshot: Option<CompanyDaySnapshotV1>,
    result: CompanyDayMutationResultV1,
    published: bool,
}

impl CompanyDayCandidateV1 {
    /// 判断候选当前是否已经发布到其 owner。
    #[must_use]
    pub const fn is_published(&self) -> bool {
        self.published
    }

    /// 返回候选准备时计算的事务结果。
    #[must_use]
    pub const fn result(&self) -> &CompanyDayMutationResultV1 {
        &self.result
    }

    /// 返回候选基于的 committed 状态哈希。
    #[must_use]
    pub fn base_state_hash(&self) -> &str {
        self.base_snapshot.state_hash()
    }

    /// 返回候选提交后的预期状态哈希；拒绝或重放无变更时等于基于的状态。
    #[must_use]
    pub fn candidate_state_hash(&self) -> &str {
        self.after_snapshot.as_ref().map_or_else(
            || self.base_snapshot.state_hash(),
            CompanyDaySnapshotV1::state_hash,
        )
    }
}

/// 编码公司日组合快照。
pub fn encode_company_day_snapshot(
    snapshot: &CompanyDaySnapshotV1,
) -> Result<String, CompanyDayError> {
    let lifecycle = encode_company_lifecycle_snapshot(snapshot.lifecycle())?;
    let baseline_json = encode_industry_disruption_ledger(snapshot.shutdown_baseline())?;
    let baseline_value: Value = serde_json::from_str(&baseline_json).map_err(|failure| {
        error(
            CompanyDayErrorCodeV1::CanonicalEncoding,
            format!("company day baseline embedding failed: {failure}"),
        )
    })?;
    let mobile_operating = snapshot
        .mobile_operating()
        .encode_optional_value()
        .map_err(CompanyDayError::from)?;
    let quarterly_financial_history = snapshot
        .quarterly_financial_history()
        .encode_optional_value()
        .map_err(CompanyDayError::from)?;
    let document = CompanyDaySnapshotJson {
        schema_version: COMPANY_DAY_SCHEMA_VERSION_V1,
        canonical_encoding_version: COMPANY_DAY_ENCODING_VERSION_V1,
        lifecycle_snapshot: lifecycle,
        shutdown_baseline: Some(baseline_value),
        mobile_operating,
        quarterly_financial_history,
        last_lifecycle_game_day: snapshot.last_lifecycle_game_day(),
        last_capture_sequence: snapshot.last_capture_sequence(),
        state_hash: snapshot.state_hash().to_owned(),
    };
    serde_json::to_string(&document).map_err(|failure| {
        error(
            CompanyDayErrorCodeV1::CanonicalEncoding,
            format!("company day snapshot encoding failed: {failure}"),
        )
    })
}

/// 解码公司日组合快照，并兼容旧档仅含生命周期快照的载荷。
pub fn decode_company_day_snapshot(source: &str) -> Result<CompanyDaySnapshotV1, CompanyDayError> {
    decode_company_day_snapshot_with_state_hash_candidates(source).map(|value| value.0)
}

fn decode_company_day_snapshot_with_state_hash_candidates(
    source: &str,
) -> Result<(CompanyDaySnapshotV1, Vec<String>, Vec<String>, bool), CompanyDayError> {
    let root: Value = serde_json::from_str(source)
        .map_err(|failure| corrupted(format!("company day snapshot decoding failed: {failure}")))?;
    let object = root
        .as_object()
        .ok_or_else(|| corrupted("company day snapshot must be a JSON object"))?;
    if !object.contains_key("lifecycle_snapshot") {
        let (lifecycle, lifecycle_candidates, requires_canonical_rewrite) =
            decode_company_lifecycle_snapshot_with_state_hash_candidates(source)
                .map_err(CompanyDayError::from)?;
        let snapshot = CompanyDaySnapshotV1::from_legacy_lifecycle_snapshot(lifecycle)?;
        let mut snapshot_candidates = vec![snapshot.state_hash().to_owned()];
        if let Some(legacy_lifecycle_hash) = lifecycle_candidates.get(1) {
            snapshot_candidates.push(compute_company_day_state_hash(
                legacy_lifecycle_hash,
                snapshot.shutdown_baseline().state_hash(),
                snapshot.last_lifecycle_game_day(),
                snapshot.last_capture_sequence(),
                None,
                None,
            )?);
        }
        return Ok((
            snapshot,
            lifecycle_candidates,
            snapshot_candidates,
            requires_canonical_rewrite,
        ));
    }
    let document: CompanyDaySnapshotJson = serde_json::from_value(root)
        .map_err(|failure| corrupted(format!("company day snapshot decoding failed: {failure}")))?;
    if document.schema_version != COMPANY_DAY_SCHEMA_VERSION_V1
        || document.canonical_encoding_version != COMPANY_DAY_ENCODING_VERSION_V1
    {
        return Err(corrupted("company day snapshot version mismatch"));
    }
    let (lifecycle, lifecycle_candidates, requires_canonical_rewrite) =
        decode_company_lifecycle_snapshot_with_state_hash_candidates(&document.lifecycle_snapshot)
            .map_err(CompanyDayError::from)?;
    let had_shutdown_baseline = document
        .shutdown_baseline
        .as_ref()
        .is_some_and(|value| !value.is_null());
    let shutdown_baseline = match document.shutdown_baseline.clone() {
        Some(value) if !value.is_null() => decode_industry_disruption_ledger_value(value)?,
        _ => IndustryDisruptionLedgerSnapshotV1::empty()?,
    };
    let mobile_operating = match document.mobile_operating.as_ref() {
        Some(value) if !value.is_null() => MobileOperatingLedgerV1::decode_value(value)?,
        _ => MobileOperatingLedgerV1::empty(),
    };
    let quarterly_financial_history = match document.quarterly_financial_history.as_ref() {
        Some(value) if !value.is_null() => QuarterlyFinancialHistoryV1::decode_value(value)?,
        _ => QuarterlyFinancialHistoryV1::empty(),
    };
    let snapshot = CompanyDaySnapshotV1::new_with_quarterly_financial_history(
        lifecycle,
        shutdown_baseline,
        mobile_operating,
        quarterly_financial_history,
    )?;
    if snapshot.last_lifecycle_game_day() != document.last_lifecycle_game_day
        || snapshot.last_capture_sequence() != document.last_capture_sequence
    {
        return Err(corrupted("company day snapshot watermark mismatch"));
    }
    let snapshot_candidates = validate_company_day_snapshot_hash_candidates(
        &snapshot,
        &document.state_hash,
        &lifecycle_candidates,
    )?;
    if had_shutdown_baseline {
        let canonical = CompanyDaySnapshotJson {
            schema_version: document.schema_version,
            canonical_encoding_version: document.canonical_encoding_version,
            lifecycle_snapshot: document.lifecycle_snapshot,
            shutdown_baseline: document.shutdown_baseline,
            mobile_operating: document.mobile_operating,
            quarterly_financial_history: document.quarterly_financial_history,
            last_lifecycle_game_day: document.last_lifecycle_game_day,
            last_capture_sequence: document.last_capture_sequence,
            state_hash: document.state_hash,
        };
        if serde_json::to_string(&canonical).map_err(|failure| {
            corrupted(format!("company day snapshot encoding failed: {failure}"))
        })? != source
        {
            return Err(corrupted("company day snapshot JSON is not canonical"));
        }
    }
    Ok((
        snapshot,
        lifecycle_candidates,
        snapshot_candidates,
        requires_canonical_rewrite,
    ))
}

fn validate_company_day_snapshot_hash_candidates(
    snapshot: &CompanyDaySnapshotV1,
    stored_snapshot_hash: &str,
    lifecycle_candidates: &[String],
) -> Result<Vec<String>, CompanyDayError> {
    let current_snapshot_hash = snapshot.state_hash();
    if stored_snapshot_hash == current_snapshot_hash {
        return Ok(vec![current_snapshot_hash.to_owned()]);
    }
    let mobile_hash = if snapshot.mobile_operating().is_empty() {
        None
    } else {
        Some(
            snapshot
                .mobile_operating()
                .state_hash()
                .map_err(CompanyDayError::from)?,
        )
    };
    let financial_hash = if snapshot.quarterly_financial_history().is_empty() {
        None
    } else {
        Some(
            snapshot
                .quarterly_financial_history()
                .state_hash()
                .map_err(CompanyDayError::from)?,
        )
    };
    for legacy_lifecycle_hash in lifecycle_candidates.iter().skip(1) {
        let legacy_snapshot_hash = compute_company_day_state_hash(
            legacy_lifecycle_hash,
            snapshot.shutdown_baseline().state_hash(),
            snapshot.last_lifecycle_game_day(),
            snapshot.last_capture_sequence(),
            mobile_hash.as_deref(),
            financial_hash.as_deref(),
        )?;
        if legacy_snapshot_hash == stored_snapshot_hash {
            return Ok(vec![
                current_snapshot_hash.to_owned(),
                stored_snapshot_hash.to_owned(),
            ]);
        }
    }
    Err(corrupted("company day snapshot hash mismatch"))
}

/// 把公司日组合快照编码为版本化二进制快照。
pub fn encode_company_day_snapshot_binary(
    snapshot: &CompanyDaySnapshotV1,
) -> Result<Vec<u8>, CompanyDayError> {
    let lifecycle_snapshot = encode_company_lifecycle_snapshot_binary(snapshot.lifecycle())?;
    let shutdown_baseline = encode_industry_disruption_ledger_binary(snapshot.shutdown_baseline())?;
    let encode_failure = |failure| {
        error(
            CompanyDayErrorCodeV1::CanonicalEncoding,
            format!("company day binary snapshot encoding failed: {failure}"),
        )
    };
    let mobile_operating = if snapshot.mobile_operating().is_empty() {
        None
    } else {
        let mobile_value = snapshot
            .mobile_operating()
            .encode_optional_value()
            .map_err(CompanyDayError::from)?
            .ok_or_else(|| corrupted("non-empty mobile ledger encoded as empty"))?;
        Some(serde_json::to_vec(&mobile_value).map_err(|failure| {
            error(
                CompanyDayErrorCodeV1::CanonicalEncoding,
                format!("company day mobile ledger embedding failed: {failure}"),
            )
        })?)
    };
    let quarterly_financial_history = if snapshot.quarterly_financial_history().is_empty() {
        None
    } else {
        let financial_value = snapshot
            .quarterly_financial_history()
            .encode_optional_value()
            .map_err(CompanyDayError::from)?
            .ok_or_else(|| corrupted("non-empty quarterly financial history encoded as empty"))?;
        Some(serde_json::to_vec(&financial_value).map_err(|failure| {
            error(
                CompanyDayErrorCodeV1::CanonicalEncoding,
                format!("company day quarterly financial history embedding failed: {failure}"),
            )
        })?)
    };
    if let Some(quarterly_financial_history) = quarterly_financial_history {
        let document = CompanyDayBinaryDtoV3 {
            schema_version: COMPANY_DAY_SCHEMA_VERSION_V1,
            canonical_encoding_version: COMPANY_DAY_BINARY_ENCODING_VERSION_V3,
            lifecycle_snapshot,
            shutdown_baseline,
            last_lifecycle_game_day: snapshot.last_lifecycle_game_day(),
            last_capture_sequence: snapshot.last_capture_sequence(),
            state_hash: snapshot.state_hash().to_owned(),
            mobile_operating,
            quarterly_financial_history,
        };
        return encode_binary_snapshot(
            BinarySnapshotKind::CompanyDay,
            &document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(encode_failure);
    }
    if let Some(mobile_operating) = mobile_operating {
        let document = CompanyDayBinaryDtoV2 {
            schema_version: COMPANY_DAY_SCHEMA_VERSION_V1,
            canonical_encoding_version: COMPANY_DAY_BINARY_ENCODING_VERSION_V2,
            lifecycle_snapshot,
            shutdown_baseline,
            last_lifecycle_game_day: snapshot.last_lifecycle_game_day(),
            last_capture_sequence: snapshot.last_capture_sequence(),
            state_hash: snapshot.state_hash().to_owned(),
            mobile_operating,
        };
        return encode_binary_snapshot(
            BinarySnapshotKind::CompanyDay,
            &document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(encode_failure);
    }
    {
        let document = CompanyDayBinaryDto {
            schema_version: COMPANY_DAY_SCHEMA_VERSION_V1,
            canonical_encoding_version: COMPANY_DAY_ENCODING_VERSION_V1,
            lifecycle_snapshot,
            shutdown_baseline,
            last_lifecycle_game_day: snapshot.last_lifecycle_game_day(),
            last_capture_sequence: snapshot.last_capture_sequence(),
            state_hash: snapshot.state_hash().to_owned(),
        };
        encode_binary_snapshot(
            BinarySnapshotKind::CompanyDay,
            &document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(encode_failure)
    }
}

/// 严格解码版本化二进制公司日组合快照并复核水位与组合哈希。
pub fn decode_company_day_snapshot_binary(
    source: &[u8],
) -> Result<CompanyDaySnapshotV1, CompanyDayError> {
    decode_company_day_snapshot_binary_with_state_hash_candidates(source).map(|value| value.0)
}

/// 解码二进制公司日快照，并返回哈希候选与规范重写标记。
///
/// 返回值依次为迁移后的快照、生命周期哈希候选、公司日组哈希候选、源文档是否需要规范重写；
/// 每个列表首项是当前哈希，仅当旧组件哈希确实匹配存档原值时才追加历史候选。
pub fn decode_company_day_snapshot_binary_with_state_hash_candidates(
    source: &[u8],
) -> Result<(CompanyDaySnapshotV1, Vec<String>, Vec<String>, bool), CompanyDayError> {
    let decoded = match decode_binary_snapshot::<CompanyDayBinaryDtoV3>(
        BinarySnapshotKind::CompanyDay,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    ) {
        Ok(document) => {
            if document.schema_version != COMPANY_DAY_SCHEMA_VERSION_V1
                || document.canonical_encoding_version != COMPANY_DAY_BINARY_ENCODING_VERSION_V3
            {
                return Err(corrupted("company day binary snapshot version mismatch"));
            }
            DecodedCompanyDayBinary {
                lifecycle_snapshot: document.lifecycle_snapshot,
                shutdown_baseline: document.shutdown_baseline,
                mobile_operating: document.mobile_operating,
                quarterly_financial_history: Some(document.quarterly_financial_history),
                last_lifecycle_game_day: document.last_lifecycle_game_day,
                last_capture_sequence: document.last_capture_sequence,
                state_hash: document.state_hash,
            }
        }
        Err(_) => {
            match decode_binary_snapshot::<CompanyDayBinaryDtoV2>(
                BinarySnapshotKind::CompanyDay,
                source,
                BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
            ) {
                Ok(document) => {
                    if document.schema_version != COMPANY_DAY_SCHEMA_VERSION_V1
                        || document.canonical_encoding_version
                            != COMPANY_DAY_BINARY_ENCODING_VERSION_V2
                    {
                        return Err(corrupted("company day binary snapshot version mismatch"));
                    }
                    DecodedCompanyDayBinary {
                        lifecycle_snapshot: document.lifecycle_snapshot,
                        shutdown_baseline: document.shutdown_baseline,
                        mobile_operating: Some(document.mobile_operating),
                        quarterly_financial_history: None,
                        last_lifecycle_game_day: document.last_lifecycle_game_day,
                        last_capture_sequence: document.last_capture_sequence,
                        state_hash: document.state_hash,
                    }
                }
                Err(_) => {
                    let document = decode_binary_snapshot::<CompanyDayBinaryDto>(
                        BinarySnapshotKind::CompanyDay,
                        source,
                        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
                    )
                    .map_err(|failure| {
                        error(
                            CompanyDayErrorCodeV1::SnapshotCorrupt,
                            format!("company day binary snapshot decoding failed: {failure}"),
                        )
                    })?;
                    if document.schema_version != COMPANY_DAY_SCHEMA_VERSION_V1
                        || document.canonical_encoding_version != COMPANY_DAY_ENCODING_VERSION_V1
                    {
                        return Err(corrupted("company day binary snapshot version mismatch"));
                    }
                    DecodedCompanyDayBinary {
                        lifecycle_snapshot: document.lifecycle_snapshot,
                        shutdown_baseline: document.shutdown_baseline,
                        mobile_operating: None,
                        quarterly_financial_history: None,
                        last_lifecycle_game_day: document.last_lifecycle_game_day,
                        last_capture_sequence: document.last_capture_sequence,
                        state_hash: document.state_hash,
                    }
                }
            }
        }
    };
    let (lifecycle, lifecycle_candidates, requires_canonical_rewrite) =
        decode_company_lifecycle_snapshot_binary_with_state_hash_candidates(
            &decoded.lifecycle_snapshot,
        )?;
    let shutdown_baseline = decode_industry_disruption_ledger_binary(&decoded.shutdown_baseline)?;
    let mobile_operating = match decoded.mobile_operating {
        Some(source) => {
            let value: Value = serde_json::from_slice(&source).map_err(|failure| {
                corrupted(format!(
                    "company day mobile ledger decoding failed: {failure}"
                ))
            })?;
            let ledger = MobileOperatingLedgerV1::decode_value(&value)?;
            if ledger.is_empty() {
                return Err(corrupted(
                    "company day binary v2 mobile ledger must be non-empty",
                ));
            }
            ledger
        }
        None => MobileOperatingLedgerV1::empty(),
    };
    let quarterly_financial_history = match decoded.quarterly_financial_history {
        Some(source) => {
            let value: Value = serde_json::from_slice(&source).map_err(|failure| {
                corrupted(format!(
                    "company day quarterly financial history decoding failed: {failure}"
                ))
            })?;
            let history = QuarterlyFinancialHistoryV1::decode_value(&value)?;
            if history.is_empty() {
                return Err(corrupted(
                    "company day binary v3 quarterly financial history must be non-empty",
                ));
            }
            history
        }
        None => QuarterlyFinancialHistoryV1::empty(),
    };
    let snapshot = CompanyDaySnapshotV1::new_with_quarterly_financial_history(
        lifecycle,
        shutdown_baseline,
        mobile_operating,
        quarterly_financial_history,
    )?;
    if snapshot.last_lifecycle_game_day() != decoded.last_lifecycle_game_day
        || snapshot.last_capture_sequence() != decoded.last_capture_sequence
    {
        return Err(corrupted("company day binary snapshot watermark mismatch"));
    }
    let snapshot_candidates = validate_company_day_snapshot_hash_candidates(
        &snapshot,
        &decoded.state_hash,
        &lifecycle_candidates,
    )?;
    Ok((
        snapshot,
        lifecycle_candidates,
        snapshot_candidates,
        requires_canonical_rewrite,
    ))
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct CompanyDaySnapshotJson {
    schema_version: u32,
    canonical_encoding_version: u32,
    lifecycle_snapshot: String,
    shutdown_baseline: Option<Value>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    mobile_operating: Option<Value>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    quarterly_financial_history: Option<Value>,
    last_lifecycle_game_day: Option<u64>,
    last_capture_sequence: Option<u64>,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct CompanyDayBinaryDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    lifecycle_snapshot: Vec<u8>,
    shutdown_baseline: Vec<u8>,
    last_lifecycle_game_day: Option<u64>,
    last_capture_sequence: Option<u64>,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct CompanyDayBinaryDtoV2 {
    schema_version: u32,
    canonical_encoding_version: u32,
    lifecycle_snapshot: Vec<u8>,
    shutdown_baseline: Vec<u8>,
    last_lifecycle_game_day: Option<u64>,
    last_capture_sequence: Option<u64>,
    state_hash: String,
    mobile_operating: Vec<u8>,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct CompanyDayBinaryDtoV3 {
    schema_version: u32,
    canonical_encoding_version: u32,
    lifecycle_snapshot: Vec<u8>,
    shutdown_baseline: Vec<u8>,
    last_lifecycle_game_day: Option<u64>,
    last_capture_sequence: Option<u64>,
    state_hash: String,
    mobile_operating: Option<Vec<u8>>,
    quarterly_financial_history: Vec<u8>,
}

struct DecodedCompanyDayBinary {
    lifecycle_snapshot: Vec<u8>,
    shutdown_baseline: Vec<u8>,
    mobile_operating: Option<Vec<u8>>,
    quarterly_financial_history: Option<Vec<u8>>,
    last_lifecycle_game_day: Option<u64>,
    last_capture_sequence: Option<u64>,
    state_hash: String,
}

fn validate_catalog_entries(catalog: &CompanyCatalogV1) -> Result<(), CompanyDayError> {
    for entry in catalog.entries() {
        let origin = CompanyCatalogOriginV1::new(
            entry.source_mod_id().to_owned(),
            entry.faction_id().to_owned(),
            entry.category_id().to_owned(),
            entry.profile_id().to_owned(),
        )
        .map_err(|_| corrupted("company catalog entry contains an invalid origin"))?;
        let expected = compute_portable_company_id(&origin)?;
        if expected != entry.company_id() {
            return Err(corrupted(format!(
                "company catalog entry id does not recompute: {}",
                entry.company_id()
            )));
        }
    }
    Ok(())
}

fn validate_catalog_identity_closure(
    lifecycle: &CompanyLifecycleEngineV1,
) -> Result<(), CompanyDayError> {
    for state in lifecycle.state_values() {
        if state.identity().aggregation_kind() != CompanyAggregationKindV1::CatalogPortableCompany {
            continue;
        }
        let entry = lifecycle
            .catalog()
            .find_by_company_id(state.identity().company_id())
            .ok_or_else(|| corrupted("catalog-backed company is missing from committed catalog"))?;
        let origin = state
            .identity()
            .catalog_origin()
            .ok_or_else(|| corrupted("catalog-backed company is missing catalog origin"))?;
        let rebuilt = CompanyIdentityV1::from_catalog(
            origin.clone(),
            state.identity().normalized_sector().to_owned(),
            state.identity().generation(),
            state.identity().display_name_key().to_owned(),
        )?;
        if rebuilt != *state.identity()
            || entry.source_mod_id() != origin.source_mod_id()
            || entry.faction_id() != origin.faction_id()
            || entry.category_id() != origin.category_id()
            || entry.profile_id() != origin.profile_id()
            || entry.company_id() != rebuilt.company_id()
        {
            return Err(corrupted(
                "catalog-backed company identity disagrees with committed catalog",
            ));
        }
    }
    Ok(())
}

fn validate_market_closure(
    lifecycle: &CompanyLifecycleEngineV1,
    batch: &CompanyObservationBatchV1,
) -> Result<(), CompanyDayReasonCodeV1> {
    // 已提交市场集合仍用于基线就绪判断、识别删除证据是否指向未知市场以及检测显式冲突。
    // 某个历史市场没有出现在本批 observation 中不一定表示数据缺失：公司投影会排除
    // 已转手但新所有者不允许成立公司、暂时停业/升级或不再满足公开公司资格的市场，
    // 这些市场仍存在于宿主星区，不能伪造为 deletion evidence，也不能要求它们必须
    // 被投影成某个公司观察。完整扫描下，组装层已经把真正从整个星区消失的市场放入
    // deletionEvidence；其余未出现的历史市场由生命周期引擎视为“不再属于当前公司”，
    // 在存在其它观察时从覆盖集合移除，在整家公司都无观察时进入缺失/替换流程。
    let mut known = BTreeSet::new();
    for state in lifecycle.state_values() {
        known.extend(state.covered_market_ids().iter().cloned());
        known.extend(state.missing_market_ids().iter().cloned());
    }
    if !known.is_empty() && !batch.baseline_ready() {
        return Err(CompanyDayReasonCodeV1::BaselineNotReady);
    }
    let present: BTreeSet<&str> = batch
        .observations()
        .iter()
        .map(CompanyMarketObservationV1::market_id)
        .collect();
    let deleted: BTreeSet<&str> = batch
        .deletion_evidence_market_ids()
        .iter()
        .map(String::as_str)
        .collect();
    if present.iter().any(|market| deleted.contains(market)) {
        return Err(CompanyDayReasonCodeV1::OverlappingMarketEvidence);
    }
    if deleted.iter().any(|market| !known.contains(*market)) {
        return Err(CompanyDayReasonCodeV1::UnexpectedDeletionMarket);
    }
    validate_batch_market_identity(lifecycle, batch)
}

fn validate_batch_market_identity(
    lifecycle: &CompanyLifecycleEngineV1,
    batch: &CompanyObservationBatchV1,
) -> Result<(), CompanyDayReasonCodeV1> {
    let mut instances = BTreeSet::new();
    let mut targets = BTreeMap::<(String, String), String>::new();
    let prior_by_target_and_market = prior_observations(lifecycle);
    for observation in batch.observations() {
        if !instances.insert(observation.market_instance_id()) {
            return Err(CompanyDayReasonCodeV1::DuplicateMarketObservation);
        }
        let target = target_group_key(lifecycle.catalog(), observation);
        if targets
            .insert(
                (target.clone(), observation.market_id().to_owned()),
                observation.market_instance_id().to_owned(),
            )
            .is_some()
        {
            return Err(CompanyDayReasonCodeV1::DuplicateMarketObservation);
        }
        let prior =
            prior_by_target_and_market.get(&(target.clone(), observation.market_id().to_owned()));
        let changed_instance = prior.is_some_and(|values| {
            values
                .iter()
                .any(|value| value.market_instance_id() != observation.market_instance_id())
        });
        let only_legacy_identity_migration = prior.is_some_and(|values| {
            values.iter().all(|value| {
                value.market_instance_id() == observation.market_instance_id()
                    || is_legacy_evidence_derived_market_instance(value)
            })
        });
        if changed_instance
            && !only_legacy_identity_migration
            && !observation.replacement_evidence()
        {
            return Err(CompanyDayReasonCodeV1::MarketIdentityConflict);
        }
    }
    Ok(())
}

fn is_legacy_evidence_derived_market_instance(observation: &CompanyMarketObservationV1) -> bool {
    let fingerprint = observation.market_fingerprint_hash();
    observation.market_instance_id()
        == format!(
            "eqm-{}",
            &fingerprint[..LEGACY_MARKET_INSTANCE_HASH_PREFIX_LEN_V1]
        )
}

fn prior_observations(
    lifecycle: &CompanyLifecycleEngineV1,
) -> BTreeMap<(String, String), Vec<&CompanyMarketObservationV1>> {
    let mut result: BTreeMap<(String, String), Vec<&CompanyMarketObservationV1>> = BTreeMap::new();
    for state in lifecycle.state_values() {
        for observation in state.market_observations() {
            result
                .entry((
                    target_group_key(lifecycle.catalog(), observation),
                    observation.market_id().to_owned(),
                ))
                .or_default()
                .push(observation);
        }
    }
    result
}

fn target_group_key(
    catalog: &CompanyCatalogV1,
    observation: &CompanyMarketObservationV1,
) -> String {
    let faction = observation.owner_faction_id().unwrap_or("unknown");
    if let Some(entry) = catalog.find_for_faction_sector(
        faction,
        category_for_sector(observation.normalized_sector()),
        observation.normalized_sector(),
    ) {
        return format!("catalog:{}", entry.company_id());
    }
    format!(
        "group:{}|{}",
        faction.to_ascii_lowercase(),
        observation.normalized_sector().to_ascii_lowercase()
    )
}

fn validate_order(
    base: &CompanyDaySnapshotV1,
    batch: &CompanyObservationBatchV1,
) -> Option<CompanyDayReasonCodeV1> {
    validate_order_components(
        base.last_lifecycle_game_day(),
        base.last_capture_sequence(),
        batch,
    )
}

fn validate_order_components(
    last_day: Option<u64>,
    last_sequence: Option<u64>,
    batch: &CompanyObservationBatchV1,
) -> Option<CompanyDayReasonCodeV1> {
    let last_day = last_day?;
    if batch.game_day() < last_day {
        return Some(CompanyDayReasonCodeV1::GameDayRegressed);
    }
    if batch.game_day() == last_day {
        let last_sequence = last_sequence.unwrap_or(0);
        if batch.capture_sequence() <= last_sequence {
            return Some(CompanyDayReasonCodeV1::CaptureSequenceOutOfOrder);
        }
    }
    None
}

type BaselineValidation = (
    Option<IndustryDisruptionLedgerSnapshotV1>,
    ShutdownBaselineDispositionV1,
    Option<CompanyDayReasonCodeV1>,
);

fn validate_shutdown_baseline(
    base: &CompanyDaySnapshotV1,
    observation: &ShutdownBaselineObservationV1,
    game_day: u64,
    allow_same_day_initialization_refresh: bool,
) -> BaselineValidation {
    validate_shutdown_baseline_components(
        base.shutdown_baseline(),
        observation,
        game_day,
        allow_same_day_initialization_refresh,
    )
}

fn validate_shutdown_baseline_components(
    current: &IndustryDisruptionLedgerSnapshotV1,
    observation: &ShutdownBaselineObservationV1,
    game_day: u64,
    allow_same_day_initialization_refresh: bool,
) -> BaselineValidation {
    let evidence = match observation {
        ShutdownBaselineObservationV1::NotObserved => {
            return (None, ShutdownBaselineDispositionV1::Unchanged, None);
        }
        ShutdownBaselineObservationV1::Complete(evidence) => evidence,
    };
    let Ok(day) = i64::try_from(game_day) else {
        return (
            None,
            ShutdownBaselineDispositionV1::Unchanged,
            Some(CompanyDayReasonCodeV1::ShutdownGameDayMismatch),
        );
    };
    let Ok(candidate) = IndustryDisruptionLedgerSnapshotV1::new(day, evidence.clone()) else {
        return (
            None,
            ShutdownBaselineDispositionV1::Unchanged,
            Some(CompanyDayReasonCodeV1::ShutdownGameDayMismatch),
        );
    };
    if current.is_empty() {
        return (
            Some(candidate),
            ShutdownBaselineDispositionV1::Applied,
            None,
        );
    }
    if day < current.last_game_day() {
        return (
            None,
            ShutdownBaselineDispositionV1::Unchanged,
            Some(CompanyDayReasonCodeV1::ShutdownDayRegressed),
        );
    }
    if day == current.last_game_day() {
        if *current == candidate {
            return (
                Some(candidate),
                ShutdownBaselineDispositionV1::Replayed,
                None,
            );
        }
        if allow_same_day_initialization_refresh {
            return (
                Some(candidate),
                ShutdownBaselineDispositionV1::Applied,
                None,
            );
        }
        return (
            None,
            ShutdownBaselineDispositionV1::Unchanged,
            Some(CompanyDayReasonCodeV1::ShutdownDayConflict),
        );
    }
    (
        Some(candidate),
        ShutdownBaselineDispositionV1::Applied,
        None,
    )
}

fn lifecycle_watermark(snapshot: &CompanyLifecycleSnapshotV1) -> (Option<u64>, Option<u64>) {
    let mut best: Option<(u64, u64)> = None;
    for record in snapshot.batches() {
        let day = record.batch().game_day();
        let sequence = record.batch().capture_sequence();
        best = match best {
            None => Some((day, sequence)),
            Some((current_day, _)) if day > current_day => Some((day, sequence)),
            Some((current_day, current_sequence))
                if day == current_day && sequence > current_sequence =>
            {
                Some((day, sequence))
            }
            Some(current) => Some(current),
        };
    }
    match best {
        Some((day, sequence)) => (Some(day), Some(sequence)),
        None => (None, None),
    }
}

fn hash_text(writer: &mut CanonicalWriter, value: &str) -> Result<(), CompanyDayError> {
    writer.text(value).map_err(|failure| {
        error(
            CompanyDayErrorCodeV1::CanonicalEncoding,
            format!("company day state hash failed: {failure}"),
        )
    })
}

fn hash_optional_u64(
    writer: &mut CanonicalWriter,
    value: Option<u64>,
) -> Result<(), CompanyDayError> {
    match value {
        Some(value) => {
            hash_text(writer, "some")?;
            hash_text(writer, &value.to_string())
        }
        None => hash_text(writer, "none"),
    }
}

fn error(code: CompanyDayErrorCodeV1, message: impl Into<String>) -> CompanyDayError {
    CompanyDayError::new(code, message)
}

fn corrupted(message: impl Into<String>) -> CompanyDayError {
    error(CompanyDayErrorCodeV1::SnapshotCorrupt, message)
}

#[cfg(test)]
mod migration_tests {
    use super::*;
    use crate::{
        company_lifecycle_snapshot_document,
        encode_company_lifecycle_snapshot_with_event_order_and_hash, CompanyMarketOwnership,
        CompanyMarketVisibility, SnapshotBinaryJson,
    };

    type TestResult = Result<(), Box<dyn std::error::Error>>;

    fn encode_legacy_company_day(
        snapshot: &CompanyDaySnapshotV1,
    ) -> Result<Vec<u8>, CompanyDayError> {
        let legacy_lifecycle_hash = snapshot.lifecycle().compute_legacy_state_hash()?;
        let legacy_lifecycle_binary = encode_binary_snapshot(
            BinarySnapshotKind::CompanyLifecycle,
            &SnapshotBinaryJson::from(company_lifecycle_snapshot_document(
                snapshot.lifecycle(),
                false,
                &legacy_lifecycle_hash,
                1,
            )),
            crate::MAX_CANONICAL_BYTES,
        )
        .map_err(|failure| corrupted(failure.to_string()))?;
        let legacy_day_hash = compute_company_day_state_hash(
            &legacy_lifecycle_hash,
            snapshot.shutdown_baseline().state_hash(),
            snapshot.last_lifecycle_game_day(),
            snapshot.last_capture_sequence(),
            None,
            None,
        )?;
        let document = CompanyDayBinaryDto {
            schema_version: COMPANY_DAY_SCHEMA_VERSION_V1,
            canonical_encoding_version: COMPANY_DAY_ENCODING_VERSION_V1,
            lifecycle_snapshot: legacy_lifecycle_binary,
            shutdown_baseline: encode_industry_disruption_ledger_binary(
                snapshot.shutdown_baseline(),
            )?,
            last_lifecycle_game_day: snapshot.last_lifecycle_game_day(),
            last_capture_sequence: snapshot.last_capture_sequence(),
            state_hash: legacy_day_hash,
        };
        encode_binary_snapshot(
            BinarySnapshotKind::CompanyDay,
            &document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(|failure| corrupted(failure.to_string()))
    }

    #[test]
    fn legacy_lifecycle_and_company_day_hashes_remain_verifiable_without_tamper_bypass(
    ) -> TestResult {
        let snapshot = CompanyDaySnapshotV1::empty()?;
        let legacy_lifecycle_hash = snapshot.lifecycle().compute_legacy_state_hash()?;
        let legacy_day_hash = compute_company_day_state_hash(
            &legacy_lifecycle_hash,
            snapshot.shutdown_baseline().state_hash(),
            snapshot.last_lifecycle_game_day(),
            snapshot.last_capture_sequence(),
            None,
            None,
        )?;
        let legacy_binary = encode_legacy_company_day(&snapshot)?;
        let (decoded, lifecycle_candidates, day_candidates, requires_canonical_rewrite) =
            decode_company_day_snapshot_binary_with_state_hash_candidates(&legacy_binary)?;
        assert_eq!(decoded, snapshot);
        assert!(requires_canonical_rewrite);
        assert_eq!(
            lifecycle_candidates,
            vec![
                snapshot.lifecycle().state_hash().to_owned(),
                legacy_lifecycle_hash.clone()
            ]
        );
        assert_eq!(
            day_candidates,
            vec![snapshot.state_hash().to_owned(), legacy_day_hash.clone()]
        );

        let legacy_lifecycle_json = encode_company_lifecycle_snapshot_with_event_order_and_hash(
            snapshot.lifecycle(),
            false,
            &legacy_lifecycle_hash,
            1,
        )?;
        let baseline_json = encode_industry_disruption_ledger(snapshot.shutdown_baseline())?;
        let legacy_day_json = serde_json::to_string(&CompanyDaySnapshotJson {
            schema_version: COMPANY_DAY_SCHEMA_VERSION_V1,
            canonical_encoding_version: COMPANY_DAY_ENCODING_VERSION_V1,
            lifecycle_snapshot: legacy_lifecycle_json,
            shutdown_baseline: Some(serde_json::from_str(&baseline_json)?),
            mobile_operating: None,
            quarterly_financial_history: None,
            last_lifecycle_game_day: snapshot.last_lifecycle_game_day(),
            last_capture_sequence: snapshot.last_capture_sequence(),
            state_hash: legacy_day_hash.clone(),
        })?;
        let (json_decoded, _, json_day_candidates, json_requires_rewrite) =
            decode_company_day_snapshot_with_state_hash_candidates(&legacy_day_json)?;
        assert_eq!(json_decoded, snapshot);
        assert!(json_requires_rewrite);
        assert_eq!(
            json_day_candidates,
            vec![snapshot.state_hash().to_owned(), legacy_day_hash]
        );

        let mut tampered_document: CompanyDayBinaryDto = decode_binary_snapshot(
            BinarySnapshotKind::CompanyDay,
            &legacy_binary,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )?;
        tampered_document.state_hash = "0".repeat(64);
        let tampered = encode_binary_snapshot(
            BinarySnapshotKind::CompanyDay,
            &tampered_document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )?;
        assert!(decode_company_day_snapshot_binary_with_state_hash_candidates(&tampered).is_err());
        Ok(())
    }

    #[test]
    fn mobile_operating_ledger_round_trips_inside_json_and_binary_snapshots() -> TestResult {
        let base = CompanyDaySnapshotV1::empty()?;
        let eligible = BTreeMap::from([("company-a".to_owned(), "industry".to_owned())]);
        let ledger = MobileOperatingLedgerV1::empty().advance(
            1,
            &eligible,
            &[MobileOperatingObservationV1::new(
                "company-a".to_owned(),
                "market-mobile".to_owned(),
                "industry".to_owned(),
                "a".repeat(64),
                1_000_000,
                2_000_000,
            )?],
        )?;
        let snapshot = CompanyDaySnapshotV1::new_with_mobile_operating(
            base.lifecycle().clone(),
            base.shutdown_baseline().clone(),
            ledger.clone(),
        )?;
        assert_ne!(base.state_hash(), snapshot.state_hash());

        let json = encode_company_day_snapshot(&snapshot)?;
        let from_json = decode_company_day_snapshot(&json)?;
        assert_eq!(snapshot, from_json);
        assert_eq!(&ledger, from_json.mobile_operating());

        let binary = encode_company_day_snapshot_binary(&snapshot)?;
        let from_binary = decode_company_day_snapshot_binary(&binary)?;
        assert_eq!(snapshot, from_binary);

        let restored = CompanyDayDomainV1::restore(from_binary, CompanyCatalogV1::empty())?;
        assert_eq!(snapshot, restored.capture_snapshot()?);
        Ok(())
    }

    #[test]
    fn quarterly_financial_history_round_trips_inside_json_and_binary_snapshots() -> TestResult {
        let base = CompanyDaySnapshotV1::empty()?;
        let history = QuarterlyFinancialHistoryV1::empty().record_quarter_close(
            89,
            &[CompanyQuarterlyFinancialObservationV1::new(
                "company-a".to_owned(),
                "equity:a".to_owned(),
                10_000,
                2,
                2,
                4_000,
                2,
                1,
                Some(10_000),
            )?],
        )?;
        let snapshot = CompanyDaySnapshotV1::new_with_quarterly_financial_history(
            base.lifecycle().clone(),
            base.shutdown_baseline().clone(),
            MobileOperatingLedgerV1::empty(),
            history.clone(),
        )?;
        assert_ne!(base.state_hash(), snapshot.state_hash());

        let json = encode_company_day_snapshot(&snapshot)?;
        let from_json = decode_company_day_snapshot(&json)?;
        assert_eq!(snapshot, from_json);
        assert_eq!(&history, from_json.quarterly_financial_history());

        let binary = encode_company_day_snapshot_binary(&snapshot)?;
        let from_binary = decode_company_day_snapshot_binary(&binary)?;
        assert_eq!(snapshot, from_binary);
        assert_eq!(&history, from_binary.quarterly_financial_history());

        let restored = CompanyDayDomainV1::restore(from_binary, CompanyCatalogV1::empty())?;
        assert_eq!(snapshot, restored.capture_snapshot()?);
        Ok(())
    }

    #[test]
    fn quarterly_financial_observation_commits_only_on_quarter_close_day() -> TestResult {
        let policy = CompanyLifecyclePolicyV1::new(
            1,
            1,
            "quarterly-financial-domain-test-v1".to_owned(),
            2,
            100,
            200,
            crate::RatePpm::from_unit_interval(500_000)?,
            true,
            1,
            crate::RatePpm::from_unit_interval(600_000)?,
            200,
            300,
            2,
            2,
            2,
            1,
            2,
            3,
            crate::RatePpm::from_unit_interval(400_000)?,
            crate::RatePpm::from_unit_interval(250_000)?,
            2,
        )?;
        let batch = |day: u64| {
            CompanyObservationBatchV1::new(
                format!("quarter-scan-{day}"),
                format!("quarter-batch-{day}"),
                day,
                day,
                CompanyScanStatus::Complete,
                true,
                false,
                1,
                "b".repeat(64),
                Vec::new(),
                Vec::new(),
            )
        };
        let financial = CompanyQuarterlyFinancialObservationV1::new(
            "company-a".to_owned(),
            "equity:a".to_owned(),
            10_000,
            2,
            2,
            4_000,
            2,
            2,
            Some(10_000),
        )?;
        let mut domain = CompanyDayDomainV1::new(CompanyCatalogV1::empty())?;
        assert!(domain
            .observe_day_with_mobile_and_quarterly_financials(
                &batch(88)?,
                &policy,
                88,
                ShutdownBaselineObservationV1::NotObserved,
                Vec::new(),
                vec![financial.clone()],
            )
            .is_err());
        assert!(domain.quarterly_financial_history().is_empty());

        let result = domain.observe_day_with_mobile_and_quarterly_financials(
            &batch(89)?,
            &policy,
            89,
            ShutdownBaselineObservationV1::NotObserved,
            Vec::new(),
            vec![financial],
        )?;
        assert_eq!(result.status(), CompanyDayMutationStatusV1::Applied);
        let stored = domain
            .quarterly_financial_history()
            .for_instrument("equity:a")
            .ok_or("quarterly financial history missing")?;
        assert_eq!(stored.company_id(), "company-a");
        assert_eq!(stored.quarters().len(), 1);
        assert_eq!(stored.quarters()[0].quarter_index(), 0);
        assert_eq!(stored.quarters()[0].game_day(), 89);
        Ok(())
    }

    #[test]
    fn stored_mobile_market_freezes_then_retrieves_without_fixed_coverage_or_listing_jitter(
    ) -> TestResult {
        let policy = CompanyLifecyclePolicyV1::new(
            1,
            1,
            "mobile-domain-test-v1".to_owned(),
            2,
            100,
            200,
            crate::RatePpm::from_unit_interval(500_000)?,
            true,
            1,
            crate::RatePpm::from_unit_interval(600_000)?,
            200,
            300,
            2,
            2,
            2,
            1,
            2,
            3,
            crate::RatePpm::from_unit_interval(400_000)?,
            crate::RatePpm::from_unit_interval(250_000)?,
            2,
        )?;
        let fixed = || {
            CompanyMarketObservationV1::new(
                "market-fixed".to_owned(),
                "instance-market-fixed".to_owned(),
                "a".repeat(64),
                Some("hegemony".to_owned()),
                CompanyMarketOwnership::Npc,
                CompanyMarketVisibility::Visible,
                "heavy_industry".to_owned(),
                true,
                crate::RatePpm::from_unit_interval(800_000)?,
                100_000,
                200_000,
                true,
                true,
                1,
                false,
            )
        };
        let batch = |day: u64, observations: Vec<CompanyMarketObservationV1>| {
            CompanyObservationBatchV1::new(
                format!("scan-{day}"),
                format!("batch-{day}"),
                day,
                day,
                CompanyScanStatus::Complete,
                true,
                true,
                1,
                "b".repeat(64),
                observations,
                Vec::new(),
            )
        };
        let mut domain = CompanyDayDomainV1::new(CompanyCatalogV1::empty())?;
        let first = domain.observe_day(
            &batch(1, vec![fixed()?])?,
            &policy,
            1,
            ShutdownBaselineObservationV1::NotObserved,
        )?;
        assert_eq!(CompanyDayMutationStatusV1::Applied, first.status());
        let company_id = first
            .events()
            .first()
            .ok_or_else(|| corrupted("first day event missing"))?
            .after_state()
            .identity()
            .company_id()
            .to_owned();
        let mobile = || {
            MobileOperatingObservationV1::new(
                company_id.clone(),
                "market-mobile".to_owned(),
                "heavy_industry".to_owned(),
                "c".repeat(64),
                200_000,
                400_000,
            )
        };

        let listed = domain.observe_day_with_mobile(
            &batch(2, vec![fixed()?])?,
            &policy,
            2,
            ShutdownBaselineObservationV1::NotObserved,
            vec![mobile()?],
        )?;
        let listed_state = listed.events()[0].after_state();
        assert!(listed_state.listed());
        assert_eq!(0, listed_state.mobile_economic_flow_proxy());

        let active = domain.observe_day_with_mobile(
            &batch(3, vec![fixed()?])?,
            &policy,
            3,
            ShutdownBaselineObservationV1::NotObserved,
            vec![mobile()?],
        )?;
        let active_mobile = active.events()[0]
            .after_state()
            .mobile_economic_flow_proxy();
        assert!(active_mobile > 0);

        let stored = domain.observe_day_with_mobile(
            &batch(4, vec![fixed()?])?,
            &policy,
            4,
            ShutdownBaselineObservationV1::NotObserved,
            Vec::new(),
        )?;
        let stored_state = stored.events()[0].after_state();
        assert!(stored_state.listed());
        assert_eq!(active_mobile, stored_state.mobile_economic_flow_proxy());
        assert_eq!(
            vec!["market-fixed".to_owned()],
            stored_state.covered_market_ids()
        );
        assert!(stored_state.missing_market_ids().is_empty());

        let snapshot = domain.capture_snapshot()?;
        let restored = CompanyDayDomainV1::restore(snapshot, CompanyCatalogV1::empty())?;
        let mut restored = restored;
        let retrieved = restored.observe_day_with_mobile(
            &batch(5, vec![fixed()?])?,
            &policy,
            5,
            ShutdownBaselineObservationV1::NotObserved,
            vec![mobile()?],
        )?;
        let retrieved_state = retrieved.events()[0].after_state();
        assert!(retrieved_state.listed());
        assert!(retrieved_state.mobile_economic_flow_proxy() > active_mobile);
        assert_eq!(
            vec!["market-fixed".to_owned()],
            retrieved_state.covered_market_ids()
        );
        assert!(retrieved_state.missing_market_ids().is_empty());
        Ok(())
    }
}
