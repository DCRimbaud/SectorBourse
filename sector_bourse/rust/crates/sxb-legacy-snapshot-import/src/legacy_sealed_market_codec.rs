//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/legacy_sealed_market_codec.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   严格解码旧 MARKET v5 sealed 分区，校验账本引用、归档封条、近期窗口、展示历史、前缀承诺与规范哈希。
//!
//! 边界与不变量：
//!   只构造不可变只读值，不执行成交、裁剪或持久化；原格式已删除的完整前缀只保留封条与摘要，不反推历史。
//!
//! 失败语义：
//!   未知版本、缺失或未知字段、重复身份、非规范 JSON、引用缺失、窗口/展示历史失配和任一哈希不一致均拒绝。
//!
//! 已知风险：
//!   旧快照不能反推已裁剪的完整前缀；非空参与者上下文保留规范载荷并可按需合并为生产市场状态。
//!
//! 最近修改：2026-12-22
//! SXB-RUST-FILE-HEADER:END

use crate::encoding::{is_raw_sha256, is_visible_ascii};
use crate::json::{parse_object, JsonObject, JsonValue};
use crate::legacy_fill_snapshot::{
    decode_legacy_fill_snapshot_object, decode_legacy_market_state_object,
    encode_legacy_market_state_object, LegacyFillSnapshotV1,
};
use crate::legacy_json::{
    exact_keys, expand_transaction_references, required_array, required_array_mut, required_i64,
    required_object, required_string, set_integer, LegacyLedgerIndex,
};
use crate::legacy_participant_context::LegacyParticipantMarketContextV1;
use std::collections::{BTreeMap, HashSet};
use sxb_application::RuntimeFillSnapshotV1;
use sxb_canonical::CanonicalWriter;
use sxb_market::FillStagedCommitMarketStateV1;
use sxb_types::Price;

const SEALED_PORTFOLIO_SCHEMA_VERSION: u32 = 1;
const SEALED_PORTFOLIO_CANONICAL_ENCODING_VERSION: u32 = 5;
const SEALED_SNAPSHOT_CANONICAL_ENCODING_VERSION: u32 = 2;
const LEGACY_SEALED_SCHEMA_VERSION: u32 = 1;
pub(crate) const CURRENT_SEALED_SCHEMA_VERSION: u32 = 2;
const ARCHIVE_SCHEMA_VERSION: u32 = 1;
const ARCHIVE_CANONICAL_ENCODING_VERSION: u32 = 1;
const SEAL_SCHEMA_VERSION: u32 = 1;
const MAX_DISPLAY_HISTORY_SAMPLES: usize = 5_000;
const MAX_CANONICAL_JAVA_CHARS: usize = 128 * 1024 * 1024;

const PORTFOLIO_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "primary_instrument_id",
    "markets",
    "portfolio_hash",
];
const PORTFOLIO_MARKET_KEYS: &[&str] = &["instrument_id", "sealed_fills"];
const SEALED_SNAPSHOT_KEYS_CURRENT: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "initial_market_state",
    "retained_snapshot",
    "archived_records",
    "display_history",
    "removed_prefix_digest",
    "state_hash",
];
const SEALED_SNAPSHOT_KEYS_LEGACY: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "initial_market_state",
    "retained_snapshot",
    "archived_records",
    "removed_prefix_digest",
    "state_hash",
];
const ARCHIVE_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "archived_records",
    "state_hash",
];
const SEAL_KEYS: &[&str] = &[
    "schema_version",
    "fill_id",
    "account_id",
    "generation_id",
    "journal_idempotency_key",
    "ledger_transaction_id",
    "ledger_staging_token_id",
    "instrument_id",
    "day_id",
    "tick",
    "impact_transition_policy_hash",
    "record_digest",
    "before_market_state_digest",
    "after_market_state_digest",
];
const DISPLAY_SAMPLE_KEYS: &[&str] = &["day_id", "tick", "price_raw", "activity_volume_units"];
const FILL_SNAPSHOT_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "initial_market_state_hash",
    "impact_policy",
    "market_history",
    "journal_records",
    "state_hash",
];

const SEALED_PORTFOLIO_HASH_DOMAIN: &str = "SECTOR_BOURSE_RUNTIME_FILL_SEALED_PORTFOLIO_V1";
const SEALED_SNAPSHOT_HASH_DOMAIN: &str = "SECTOR_BOURSE_RUNTIME_FILL_SEALED_SNAPSHOT_V1";
const ARCHIVE_HASH_DOMAIN: &str = "SECTOR_BOURSE_RUNTIME_FILL_HISTORY_ARCHIVE_V1";
const SEAL_CANONICAL_HASH_DOMAIN: &str = "SECTOR_BOURSE_RUNTIME_FILL_RECORD_SEAL_CANONICAL_V1";
const REMOVED_PREFIX_DIGEST_DOMAIN_V1: &str = "SECTOR_BOURSE_RUNTIME_FILL_REMOVED_PREFIX_V1";
const REMOVED_PREFIX_CHAIN_DOMAIN_V2: &str = "SECTOR_BOURSE_RUNTIME_FILL_REMOVED_PREFIX_CHAIN_V2";

/// MARKET v5 sealed 解码失败类别。
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) enum SealedMarketCodecError {
    Invalid(String),
}

impl From<String> for SealedMarketCodecError {
    fn from(value: String) -> Self {
        Self::Invalid(value)
    }
}

/// 一条被移除前缀成交的不可逆审计封条。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LegacySealedRecordSealV1 {
    fill_id: String,
    account_id: String,
    generation_id: String,
    journal_idempotency_key: String,
    ledger_transaction_id: String,
    ledger_staging_token_id: String,
    instrument_id: String,
    day_id: u64,
    tick: u64,
    impact_transition_policy_hash: String,
    record_digest: String,
    before_market_state_digest: String,
    after_market_state_digest: String,
}

impl LegacySealedRecordSealV1 {
    #[allow(clippy::too_many_arguments)]
    fn new(
        fill_id: String,
        account_id: String,
        generation_id: String,
        journal_idempotency_key: String,
        ledger_transaction_id: String,
        ledger_staging_token_id: String,
        instrument_id: String,
        day_id: u64,
        tick: u64,
        impact_transition_policy_hash: String,
        record_digest: String,
        before_market_state_digest: String,
        after_market_state_digest: String,
    ) -> Result<Self, String> {
        Ok(Self {
            fill_id: require_identifier(fill_id, "fillId", 128)?,
            account_id: require_identifier(account_id, "accountId", 128)?,
            generation_id: require_identifier(generation_id, "generationId", 128)?,
            journal_idempotency_key: require_identifier(
                journal_idempotency_key,
                "journalIdempotencyKey",
                128,
            )?,
            ledger_transaction_id: require_identifier(
                ledger_transaction_id,
                "ledgerTransactionId",
                128,
            )?,
            ledger_staging_token_id: require_identifier(
                ledger_staging_token_id,
                "ledgerStagingTokenId",
                128,
            )?,
            instrument_id: require_identifier(instrument_id, "instrumentId", 128)?,
            day_id,
            tick,
            impact_transition_policy_hash: require_raw_hash(
                impact_transition_policy_hash,
                "impactTransitionPolicyHash",
            )?,
            record_digest: require_raw_hash(record_digest, "recordDigest")?,
            before_market_state_digest: require_raw_hash(
                before_market_state_digest,
                "beforeMarketStateDigest",
            )?,
            after_market_state_digest: require_raw_hash(
                after_market_state_digest,
                "afterMarketStateDigest",
            )?,
        })
    }

    /// 返回合同 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        SEAL_SCHEMA_VERSION
    }
    /// 返回成交身份。
    #[must_use]
    pub fn fill_id(&self) -> &str {
        &self.fill_id
    }
    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }
    /// 返回 generation 身份。
    #[must_use]
    pub fn generation_id(&self) -> &str {
        &self.generation_id
    }
    /// 返回 journal 幂等键。
    #[must_use]
    pub fn journal_idempotency_key(&self) -> &str {
        &self.journal_idempotency_key
    }
    /// 返回账本交易身份。
    #[must_use]
    pub fn ledger_transaction_id(&self) -> &str {
        &self.ledger_transaction_id
    }
    /// 返回账本 staging token 身份。
    #[must_use]
    pub fn ledger_staging_token_id(&self) -> &str {
        &self.ledger_staging_token_id
    }
    /// 返回工具身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }
    /// 返回游戏日。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }
    /// 返回日内 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }
    /// 返回冲击策略哈希。
    #[must_use]
    pub fn impact_transition_policy_hash(&self) -> &str {
        &self.impact_transition_policy_hash
    }
    /// 返回完整记录规范摘要。
    #[must_use]
    pub fn record_digest(&self) -> &str {
        &self.record_digest
    }
    /// 返回移除前市场组合摘要。
    #[must_use]
    pub fn before_market_state_digest(&self) -> &str {
        &self.before_market_state_digest
    }
    /// 返回移除后市场组合摘要。
    #[must_use]
    pub fn after_market_state_digest(&self) -> &str {
        &self.after_market_state_digest
    }

    fn canonical_hash(&self) -> Result<String, String> {
        let mut writer = canonical_writer(SEAL_CANONICAL_HASH_DOMAIN)?;
        canonical_text(&mut writer, &SEAL_SCHEMA_VERSION.to_string())?;
        for value in [
            self.fill_id.as_str(),
            self.account_id.as_str(),
            self.generation_id.as_str(),
            self.journal_idempotency_key.as_str(),
            self.ledger_transaction_id.as_str(),
            self.ledger_staging_token_id.as_str(),
            self.instrument_id.as_str(),
        ] {
            canonical_text(&mut writer, value)?;
        }
        canonical_text(&mut writer, &self.day_id.to_string())?;
        canonical_text(&mut writer, &self.tick.to_string())?;
        for value in [
            self.impact_transition_policy_hash.as_str(),
            self.record_digest.as_str(),
            self.before_market_state_digest.as_str(),
            self.after_market_state_digest.as_str(),
        ] {
            canonical_text(&mut writer, value)?;
        }
        Ok(writer.finish_hex())
    }
}

/// 按 journal 幂等键排序的旧前缀封条归档。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LegacySealedHistoryArchiveV1 {
    seals: Vec<LegacySealedRecordSealV1>,
    state_hash: String,
}

impl LegacySealedHistoryArchiveV1 {
    pub(crate) fn from_seals(mut seals: Vec<LegacySealedRecordSealV1>) -> Result<Self, String> {
        seals.sort_by(|left, right| {
            left.journal_idempotency_key
                .cmp(&right.journal_idempotency_key)
        });
        let mut journals = HashSet::new();
        let mut fills = HashSet::new();
        let mut transactions = HashSet::new();
        for seal in &seals {
            if !journals.insert(seal.journal_idempotency_key.as_str())
                || !fills.insert(seal.fill_id.as_str())
                || !transactions.insert(seal.ledger_transaction_id.as_str())
            {
                return Err("fill history archive contains a duplicate identity".to_owned());
            }
        }
        let state_hash = compute_archive_state_hash(&seals)?;
        Ok(Self { seals, state_hash })
    }

    /// 返回按 journal 幂等键排序的封条。
    #[must_use]
    pub fn seals(&self) -> &[LegacySealedRecordSealV1] {
        &self.seals
    }
    /// 返回归档记录数。
    #[must_use]
    pub fn len(&self) -> usize {
        self.seals.len()
    }
    /// 判断归档是否为空。
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.seals.is_empty()
    }
    /// 返回归档规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    fn has_any_identity(&self, journal_key: &str, fill_id: &str, transaction_id: &str) -> bool {
        self.seals.iter().any(|seal| {
            seal.journal_idempotency_key == journal_key
                || seal.fill_id == fill_id
                || seal.ledger_transaction_id == transaction_id
        })
    }
}

/// 一个不带市场活动上下文的已提交展示价格样本。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LegacySealedDisplaySampleV1 {
    day_id: u64,
    tick: u64,
    price_raw: i64,
    activity_volume_units: u64,
}

impl LegacySealedDisplaySampleV1 {
    fn new(
        day_id: u64,
        tick: u64,
        price_raw: i64,
        activity_volume_units: u64,
    ) -> Result<Self, String> {
        let _ = Price::from_raw(price_raw)
            .map_err(|error| format!("display price_raw is invalid: {error}"))?;
        Ok(Self {
            day_id,
            tick,
            price_raw,
            activity_volume_units,
        })
    }

    /// 返回游戏日。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }
    /// 返回日内 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }
    /// 返回原始价格单位。
    #[must_use]
    pub const fn price_raw(&self) -> i64 {
        self.price_raw
    }
    /// 返回模型活动量。
    #[must_use]
    pub const fn activity_volume_units(&self) -> u64 {
        self.activity_volume_units
    }
}

/// 单 lane 的 MARKET v5 sealed 分区完整只读模型。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LegacySealedMarketLaneV1 {
    schema_version: u32,
    initial_state_snapshot: RuntimeFillSnapshotV1,
    initial_participant_context: Option<LegacyParticipantMarketContextV1>,
    retained_snapshot: RuntimeFillSnapshotV1,
    retained_participant_contexts: Vec<Option<LegacyParticipantMarketContextV1>>,
    retained_state_hash: String,
    archived_records: LegacySealedHistoryArchiveV1,
    removed_prefix_digest: String,
    display_history: Vec<LegacySealedDisplaySampleV1>,
    state_hash: String,
}

impl LegacySealedMarketLaneV1 {
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_parts(
        schema_version: u32,
        initial_state_snapshot: RuntimeFillSnapshotV1,
        initial_participant_context: Option<LegacyParticipantMarketContextV1>,
        retained_snapshot: RuntimeFillSnapshotV1,
        retained_participant_contexts: Vec<Option<LegacyParticipantMarketContextV1>>,
        retained_state_hash: String,
        archived_records: LegacySealedHistoryArchiveV1,
        removed_prefix_digest: String,
        provided_display_history: Vec<LegacySealedDisplaySampleV1>,
    ) -> Result<Self, String> {
        if schema_version != LEGACY_SEALED_SCHEMA_VERSION
            && schema_version != CURRENT_SEALED_SCHEMA_VERSION
        {
            return Err("sealed fill snapshot schema_version mismatch".to_owned());
        }
        let removed_prefix_digest = require_raw_hash(removed_prefix_digest, "removedPrefixDigest")?;
        if initial_state_snapshot.market_history().len() != 1
            || !initial_state_snapshot.records().is_empty()
        {
            return Err(
                "sealed fill initial_state_snapshot must wrap one state and zero records"
                    .to_owned(),
            );
        }
        let initial_market_state = &initial_state_snapshot.market_history()[0];
        if let Some(context) = initial_participant_context.as_ref() {
            crate::legacy_fill_snapshot::validate_context_chain(
                &initial_state_snapshot,
                &[Some(context.clone())],
            )?;
        }
        let history = retained_snapshot.market_history();
        if retained_participant_contexts.len() != history.len() {
            return Err(
                "sealed retained participant context length differs from market history".to_owned(),
            );
        }
        crate::legacy_fill_snapshot::validate_context_chain(
            &retained_snapshot,
            &retained_participant_contexts,
        )?;
        let expected_retained_state_hash =
            crate::legacy_fill_snapshot::compute_context_aware_snapshot_hash(
                &retained_snapshot,
                &retained_participant_contexts,
            )?;
        if retained_state_hash != expected_retained_state_hash {
            return Err("sealed retained snapshot state_hash mismatch".to_owned());
        }
        let first_retained = history
            .first()
            .ok_or_else(|| "sealed fill retained_snapshot history must not be empty".to_owned())?;
        let first_retained_context = retained_participant_contexts
            .first()
            .and_then(Option::as_ref);
        let retained_window_base = if first_retained == initial_market_state
            && first_retained_context == initial_participant_context.as_ref()
        {
            None
        } else {
            Some(first_retained)
        };
        let base = retained_window_base.unwrap_or(initial_market_state);
        if base.snapshot().generation_id() != initial_market_state.snapshot().generation_id()
            || base.snapshot().instrument_id() != initial_market_state.snapshot().instrument_id()
        {
            return Err(
                "sealed fill retained window identity differs from the initial state".to_owned(),
            );
        }
        for seal in archived_records.seals() {
            if seal.generation_id != initial_market_state.snapshot().generation_id()
                || seal.instrument_id != initial_market_state.snapshot().instrument_id()
                || seal.impact_transition_policy_hash
                    != retained_snapshot.impact_transition_policy().policy_hash()
            {
                return Err(
                    "archived fill seal differs from the sealed snapshot identity or policy"
                        .to_owned(),
                );
            }
        }
        for record in retained_snapshot.records() {
            if archived_records.has_any_identity(
                record.journal_entry().journal_idempotency_key(),
                record.fill_id(),
                record.ledger_transaction().transaction_id(),
            ) {
                return Err(
                    "retained fill record overlaps an archived record seal identity".to_owned(),
                );
            }
        }
        let empty_digest = empty_removed_prefix_digest(schema_version)?;
        if retained_window_base.is_none() {
            if !archived_records.is_empty() || removed_prefix_digest != empty_digest {
                return Err(
                    "uncompacted fill snapshot cannot carry archived records or a removed prefix digest"
                        .to_owned(),
                );
            }
        } else if removed_prefix_digest == empty_digest {
            return Err(
                "compacted fill snapshot must commit a non-empty removed prefix digest".to_owned(),
            );
        }
        let display_history =
            normalize_display_history(provided_display_history, &retained_snapshot)?;
        let state_hash = compute_lane_state_hash(
            schema_version,
            &initial_state_snapshot,
            initial_participant_context.as_ref(),
            &retained_snapshot,
            &retained_participant_contexts,
            &archived_records,
            &removed_prefix_digest,
            &display_history,
        )?;
        Ok(Self {
            schema_version,
            initial_state_snapshot,
            initial_participant_context,
            retained_snapshot,
            retained_participant_contexts,
            retained_state_hash,
            archived_records,
            removed_prefix_digest,
            display_history,
            state_hash,
        })
    }

    /// 返回分区 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }
    /// 返回仅包装原始初始市场状态的只读快照。
    #[must_use]
    pub const fn initial_state_snapshot(&self) -> &RuntimeFillSnapshotV1 {
        &self.initial_state_snapshot
    }
    /// 返回原始初始市场状态绑定的旧参与者上下文。
    #[must_use]
    pub const fn initial_participant_context(&self) -> Option<&LegacyParticipantMarketContextV1> {
        self.initial_participant_context.as_ref()
    }
    /// 返回近期完整成交快照。
    #[must_use]
    pub const fn retained_snapshot(&self) -> &RuntimeFillSnapshotV1 {
        &self.retained_snapshot
    }
    /// 返回与近期市场历史逐项对齐的旧参与者上下文。
    #[must_use]
    pub fn retained_participant_contexts(&self) -> &[Option<LegacyParticipantMarketContextV1>] {
        &self.retained_participant_contexts
    }

    /// 返回与原始初始市场状态合并后的生产市场状态。
    pub fn initial_market_state_with_context(
        &self,
    ) -> Result<FillStagedCommitMarketStateV1, String> {
        let state = self
            .initial_state_snapshot
            .market_history()
            .first()
            .cloned()
            .ok_or_else(|| "sealed initial market state is missing".to_owned())?;
        state
            .with_participant_context(self.initial_participant_context.clone())
            .map_err(|error| error.to_string())
    }

    /// 返回与近期窗口上下文逐项合并后的生产市场状态。
    pub fn retained_market_states_with_context(
        &self,
    ) -> Result<Vec<FillStagedCommitMarketStateV1>, String> {
        if self.retained_snapshot.market_history().len() != self.retained_participant_contexts.len()
        {
            return Err("sealed retained context count is inconsistent".to_owned());
        }
        self.retained_snapshot
            .market_history()
            .iter()
            .cloned()
            .zip(self.retained_participant_contexts.iter().cloned())
            .map(|(state, context)| {
                state
                    .with_participant_context(context)
                    .map_err(|error| error.to_string())
            })
            .collect()
    }
    /// 返回计入旧参与者上下文哈希后的近期快照状态哈希。
    #[must_use]
    pub fn retained_state_hash(&self) -> &str {
        &self.retained_state_hash
    }
    /// 返回近期窗口内仍完整保存的市场状态数。
    #[must_use]
    pub fn retained_market_state_count(&self) -> usize {
        self.retained_snapshot.market_history().len()
    }
    /// 返回窗口边界之后仍完整保存的状态数。
    #[must_use]
    pub fn retained_tail_state_count(&self) -> usize {
        self.retained_snapshot
            .market_history()
            .len()
            .saturating_sub(1)
    }
    /// 返回近期窗口内的完整成交记录。
    #[must_use]
    pub fn retained_records(&self) -> &[sxb_application::FillStagedCommitRecordV1] {
        self.retained_snapshot.records()
    }
    /// 返回旧前缀封条归档。
    #[must_use]
    pub const fn archived_records(&self) -> &LegacySealedHistoryArchiveV1 {
        &self.archived_records
    }
    /// 返回移除前缀承诺摘要。
    #[must_use]
    pub fn removed_prefix_digest(&self) -> &str {
        &self.removed_prefix_digest
    }
    /// 返回独立有界展示价格历史。
    #[must_use]
    pub fn display_history(&self) -> &[LegacySealedDisplaySampleV1] {
        &self.display_history
    }
    /// 返回共享冲击迁移策略 hash；完整策略对象由 retained snapshot 持有。
    #[must_use]
    pub fn impact_transition_policy_hash(&self) -> &str {
        self.retained_snapshot
            .impact_transition_policy()
            .policy_hash()
    }
    /// 判断近期窗口是否已经裁剪。
    #[must_use]
    pub fn is_compacted(&self) -> bool {
        let context_differs = self
            .retained_participant_contexts
            .first()
            .and_then(Option::as_ref)
            != self.initial_participant_context.as_ref();
        self.initial_state_snapshot.market_history()[0]
            != self.retained_snapshot.market_history()[0]
            || context_differs
    }
    /// 返回分区规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// 多 lane MARKET v5 sealed portfolio 完整只读模型。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LegacySealedMarketPortfolioV1 {
    primary_instrument_id: String,
    markets: BTreeMap<String, LegacySealedMarketLaneV1>,
    instrument_ids: Vec<String>,
    impact_transition_policy_hash: String,
    state_hash: String,
}

impl LegacySealedMarketPortfolioV1 {
    pub(crate) fn new(
        primary_instrument_id: String,
        markets: BTreeMap<String, LegacySealedMarketLaneV1>,
    ) -> Result<Self, String> {
        let primary_instrument_id =
            require_identifier(primary_instrument_id, "primaryInstrumentId", 128)?;
        if markets.is_empty() {
            return Err("sealed fill portfolio markets must not be empty".to_owned());
        }
        if !markets.contains_key(&primary_instrument_id) {
            return Err(
                "primaryInstrumentId is not present in sealed fill portfolio markets".to_owned(),
            );
        }
        let mut baseline_lane: Option<&LegacySealedMarketLaneV1> = None;
        for (instrument_id, lane) in &markets {
            let _ = require_identifier(instrument_id.clone(), "instrumentId", 128)?;
            let initial = &lane.initial_state_snapshot().market_history()[0];
            let current = lane
                .retained_snapshot()
                .market_history()
                .last()
                .ok_or_else(|| "sealed fill retained history must not be empty".to_owned())?;
            if initial.snapshot().instrument_id() != instrument_id
                || current.snapshot().instrument_id() != instrument_id
            {
                return Err(
                    "sealed fill lane key differs from the lane instrument identity".to_owned(),
                );
            }
            if let Some(baseline) = baseline_lane {
                let baseline_initial = &baseline.initial_state_snapshot().market_history()[0];
                let baseline_current = baseline
                    .retained_snapshot()
                    .market_history()
                    .last()
                    .ok_or_else(|| "baseline sealed fill history must not be empty".to_owned())?;
                if baseline.retained_snapshot().impact_transition_policy()
                    != lane.retained_snapshot().impact_transition_policy()
                    || baseline_initial.snapshot().generation_id()
                        != initial.snapshot().generation_id()
                    || baseline_initial.snapshot().day_id() != initial.snapshot().day_id()
                    || baseline_initial.snapshot().tick() != initial.snapshot().tick()
                    || baseline_current.snapshot().day_id() != current.snapshot().day_id()
                    || baseline_current.snapshot().tick() != current.snapshot().tick()
                {
                    return Err(format!(
                        "sealed fill lane clock, generation, or policy differs from portfolio baseline: {instrument_id}"
                    ));
                }
            } else {
                baseline_lane = Some(lane);
            }
        }
        let impact_transition_policy_hash = baseline_lane
            .ok_or_else(|| "sealed fill portfolio markets must not be empty".to_owned())?
            .retained_snapshot()
            .impact_transition_policy()
            .policy_hash()
            .to_owned();
        let instrument_ids = markets.keys().cloned().collect();
        let state_hash = compute_portfolio_state_hash(
            &primary_instrument_id,
            &impact_transition_policy_hash,
            &markets,
        )?;
        Ok(Self {
            primary_instrument_id,
            markets,
            instrument_ids,
            impact_transition_policy_hash,
            state_hash,
        })
    }

    /// 返回主工具身份。
    #[must_use]
    pub fn primary_instrument_id(&self) -> &str {
        &self.primary_instrument_id
    }
    /// 返回按 lexical 顺序排列的工具身份。
    #[must_use]
    pub fn instrument_ids(&self) -> &[String] {
        &self.instrument_ids
    }
    /// 返回全部 lane。
    #[must_use]
    pub const fn markets(&self) -> &BTreeMap<String, LegacySealedMarketLaneV1> {
        &self.markets
    }
    /// 返回共享冲击策略 hash；完整策略对象由各 lane 的 retained snapshot 持有。
    #[must_use]
    pub fn impact_transition_policy_hash(&self) -> &str {
        &self.impact_transition_policy_hash
    }
    /// 返回共同 generation 身份。
    #[must_use]
    pub fn generation_id(&self) -> &str {
        self.markets[&self.primary_instrument_id]
            .initial_state_snapshot()
            .market_history()[0]
            .snapshot()
            .generation_id()
    }
    /// 返回组合规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
    /// 返回近期完整市场状态总数。
    #[must_use]
    pub fn retained_market_state_count(&self) -> u64 {
        self.markets
            .values()
            .map(|lane| lane.retained_market_state_count() as u64)
            .sum()
    }
    /// 返回近期完整记录总数。
    #[must_use]
    pub fn retained_fill_record_count(&self) -> u64 {
        self.markets
            .values()
            .map(|lane| lane.retained_records().len() as u64)
            .sum()
    }
    /// 返回不可逆归档封条总数。
    #[must_use]
    pub fn archived_fill_record_count(&self) -> u64 {
        self.markets
            .values()
            .map(|lane| lane.archived_records().len() as u64)
            .sum()
    }
    /// 返回展示价格样本总数。
    #[must_use]
    pub fn display_history_count(&self) -> u64 {
        self.markets
            .values()
            .map(|lane| lane.display_history().len() as u64)
            .sum()
    }
}

pub(crate) fn decode_sealed_market_portfolio_v1(
    source: &str,
    ledger: &LegacyLedgerIndex,
) -> Result<LegacySealedMarketPortfolioV1, SealedMarketCodecError> {
    check_canonical_size(source)?;
    let root = parse_object(source)
        .map_err(|error| format!("sealed MARKET JSON decode failed: {error}"))?;
    exact_keys(&root, PORTFOLIO_KEYS)?;
    if required_i64(&root, "schema_version")? != i64::from(SEALED_PORTFOLIO_SCHEMA_VERSION) {
        return Err(invalid("sealed MARKET portfolio schema_version mismatch"));
    }
    if required_i64(&root, "canonical_encoding_version")?
        != i64::from(SEALED_PORTFOLIO_CANONICAL_ENCODING_VERSION)
    {
        return Err(invalid(
            "sealed MARKET portfolio canonical_encoding_version mismatch",
        ));
    }
    let primary_instrument_id = required_string(&root, "primary_instrument_id")?.to_owned();
    let markets = required_array(&root, "markets")?;
    if markets.is_empty() {
        return Err(invalid("sealed MARKET portfolio markets must not be empty"));
    }
    let mut decoded_markets = BTreeMap::new();
    for value in markets {
        let market = value
            .as_object()
            .ok_or_else(|| invalid("sealed MARKET portfolio market must be an object"))?;
        exact_keys(market, PORTFOLIO_MARKET_KEYS)?;
        let instrument_id = required_string(market, "instrument_id")?.to_owned();
        let _ = require_identifier(instrument_id.clone(), "instrumentId", 128)?;
        let sealed_object = required_object(market, "sealed_fills")?;
        let sealed_source = JsonValue::Object(sealed_object.clone()).to_json_text();
        let lane = decode_lane(&sealed_source, ledger)?;
        if decoded_markets.insert(instrument_id, lane).is_some() {
            return Err(invalid(
                "sealed MARKET portfolio contains a duplicate instrument",
            ));
        }
    }
    let portfolio = LegacySealedMarketPortfolioV1::new(primary_instrument_id, decoded_markets)?;
    let stored_hash = required_string(&root, "portfolio_hash")?;
    if stored_hash != portfolio.state_hash() {
        return Err(invalid("sealed MARKET portfolio_hash mismatch"));
    }
    if encode_portfolio(&portfolio, ledger)? != source {
        return Err(invalid(
            "sealed MARKET portfolio is not exact canonical JSON",
        ));
    }
    Ok(portfolio)
}

fn decode_lane(
    source: &str,
    ledger: &LegacyLedgerIndex,
) -> Result<LegacySealedMarketLaneV1, SealedMarketCodecError> {
    check_canonical_size(source)?;
    let root = parse_object(source)
        .map_err(|error| format!("sealed fill snapshot JSON decode failed: {error}"))?;
    let schema_version = required_i64(&root, "schema_version")?;
    let schema_version = u32::try_from(schema_version)
        .map_err(|_| invalid("sealed fill snapshot schema_version is negative or too large"))?;
    let expected_keys = if schema_version == LEGACY_SEALED_SCHEMA_VERSION {
        SEALED_SNAPSHOT_KEYS_LEGACY
    } else if schema_version == CURRENT_SEALED_SCHEMA_VERSION {
        SEALED_SNAPSHOT_KEYS_CURRENT
    } else {
        return Err(invalid("sealed fill snapshot schema_version mismatch"));
    };
    exact_keys(&root, expected_keys)?;
    if required_i64(&root, "canonical_encoding_version")?
        != i64::from(SEALED_SNAPSHOT_CANONICAL_ENCODING_VERSION)
    {
        return Err(invalid(
            "sealed fill snapshot canonical_encoding_version must be 2",
        ));
    }
    let retained_object = required_object(&root, "retained_snapshot")?;
    let retained_source = JsonValue::Object(retained_object.clone()).to_json_text();
    let retained_snapshot = decode_referenced_fill_snapshot(&retained_source, ledger)?;
    let (initial_state_snapshot, initial_participant_context) = decode_market_state_object(
        required_object(&root, "initial_market_state")?,
        retained_snapshot.base(),
        "sealed fill snapshot initial_market_state",
    )?;
    let archived_records = decode_archive(required_object(&root, "archived_records")?)?;
    let provided_display_history = if schema_version == CURRENT_SEALED_SCHEMA_VERSION {
        decode_display_history(&root)?
    } else {
        Vec::new()
    };
    let removed_prefix_digest = required_string(&root, "removed_prefix_digest")?.to_owned();
    let removed_prefix_digest = require_raw_hash(removed_prefix_digest, "removedPrefixDigest")?;
    let stored_state_hash = required_string(&root, "state_hash")?;
    if !is_raw_sha256(stored_state_hash) {
        return Err(invalid(
            "sealed fill snapshot state_hash must be 64 lower-case hex digits",
        ));
    }
    let lane = LegacySealedMarketLaneV1::from_parts(
        schema_version,
        initial_state_snapshot,
        initial_participant_context,
        retained_snapshot.base().clone(),
        retained_snapshot.participant_contexts().to_vec(),
        retained_snapshot.state_hash().to_owned(),
        archived_records,
        removed_prefix_digest,
        provided_display_history,
    )?;
    if stored_state_hash != lane.state_hash() {
        return Err(invalid("sealed fill snapshot state_hash mismatch"));
    }
    if encode_lane(&lane, ledger)? != source {
        return Err(invalid(
            "sealed fill snapshot is not exact canonical referenced JSON",
        ));
    }
    Ok(lane)
}

fn decode_market_state_object(
    object: &JsonObject,
    policy_source: &RuntimeFillSnapshotV1,
    path: &str,
) -> Result<
    (
        RuntimeFillSnapshotV1,
        Option<LegacyParticipantMarketContextV1>,
    ),
    SealedMarketCodecError,
> {
    decode_legacy_market_state_object(object, policy_source, path).map_err(invalid)
}

fn decode_referenced_fill_snapshot(
    source: &str,
    ledger: &LegacyLedgerIndex,
) -> Result<LegacyFillSnapshotV1, SealedMarketCodecError> {
    check_canonical_size(source)?;
    let mut object = parse_object(source)
        .map_err(|error| format!("retained fill snapshot JSON decode failed: {error}"))?;
    exact_keys(&object, FILL_SNAPSHOT_KEYS)?;
    if required_i64(&object, "schema_version")? != 1 {
        return Err(invalid("retained fill snapshot schema_version mismatch"));
    }
    if required_i64(&object, "canonical_encoding_version")?
        != i64::from(SEALED_SNAPSHOT_CANONICAL_ENCODING_VERSION)
    {
        return Err(invalid(
            "retained fill snapshot canonical_encoding_version must be 2",
        ));
    }
    expand_transaction_references(required_array_mut(&mut object, "journal_records")?, ledger)?;
    set_integer(&mut object, "canonical_encoding_version", i64::from(1_u32))?;
    let snapshot = decode_legacy_fill_snapshot_object(object).map_err(invalid)?;
    if snapshot
        .encode_referenced_json(2, ledger)
        .map_err(invalid)?
        != source
    {
        return Err(invalid(
            "retained fill snapshot is not exact canonical referenced JSON",
        ));
    }
    Ok(snapshot)
}

fn decode_archive(
    root: &JsonObject,
) -> Result<LegacySealedHistoryArchiveV1, SealedMarketCodecError> {
    exact_keys(root, ARCHIVE_KEYS)?;
    if required_i64(root, "schema_version")? != i64::from(ARCHIVE_SCHEMA_VERSION)
        || required_i64(root, "canonical_encoding_version")?
            != i64::from(ARCHIVE_CANONICAL_ENCODING_VERSION)
    {
        return Err(invalid(
            "fill history archive schema or canonical encoding version mismatch",
        ));
    }
    let values = required_array(root, "archived_records")?;
    let mut seals = Vec::with_capacity(values.len());
    for value in values {
        let seal = value
            .as_object()
            .ok_or_else(|| invalid("archived fill record seal must be an object"))?;
        exact_keys(seal, SEAL_KEYS)?;
        if required_i64(seal, "schema_version")? != i64::from(SEAL_SCHEMA_VERSION) {
            return Err(invalid("fill record seal schema_version mismatch"));
        }
        let day_id = non_negative_u64(required_i64(seal, "day_id")?, "day_id")?;
        let tick = non_negative_u64(required_i64(seal, "tick")?, "tick")?;
        seals.push(LegacySealedRecordSealV1::new(
            required_string(seal, "fill_id")?.to_owned(),
            required_string(seal, "account_id")?.to_owned(),
            required_string(seal, "generation_id")?.to_owned(),
            required_string(seal, "journal_idempotency_key")?.to_owned(),
            required_string(seal, "ledger_transaction_id")?.to_owned(),
            required_string(seal, "ledger_staging_token_id")?.to_owned(),
            required_string(seal, "instrument_id")?.to_owned(),
            day_id,
            tick,
            required_string(seal, "impact_transition_policy_hash")?.to_owned(),
            required_string(seal, "record_digest")?.to_owned(),
            required_string(seal, "before_market_state_digest")?.to_owned(),
            required_string(seal, "after_market_state_digest")?.to_owned(),
        )?);
    }
    let archive = LegacySealedHistoryArchiveV1::from_seals(seals)?;
    if required_string(root, "state_hash")? != archive.state_hash() {
        return Err(invalid("fill history archive state_hash mismatch"));
    }
    Ok(archive)
}

fn decode_display_history(
    root: &JsonObject,
) -> Result<Vec<LegacySealedDisplaySampleV1>, SealedMarketCodecError> {
    let values = required_array(root, "display_history")?;
    if values.len() > MAX_DISPLAY_HISTORY_SAMPLES {
        return Err(invalid(
            "display price history exceeds the bounded sample limit",
        ));
    }
    let mut samples = Vec::with_capacity(values.len());
    for value in values {
        let sample = value
            .as_object()
            .ok_or_else(|| invalid("display price sample must be an object"))?;
        exact_keys(sample, DISPLAY_SAMPLE_KEYS)?;
        let day_id = non_negative_u64(required_i64(sample, "day_id")?, "day_id")?;
        let tick = non_negative_u64(required_i64(sample, "tick")?, "tick")?;
        let activity_volume_units = non_negative_u64(
            required_i64(sample, "activity_volume_units")?,
            "activity_volume_units",
        )?;
        samples.push(LegacySealedDisplaySampleV1::new(
            day_id,
            tick,
            required_i64(sample, "price_raw")?,
            activity_volume_units,
        )?);
    }
    Ok(samples)
}

fn normalize_display_history(
    provided: Vec<LegacySealedDisplaySampleV1>,
    retained_snapshot: &RuntimeFillSnapshotV1,
) -> Result<Vec<LegacySealedDisplaySampleV1>, String> {
    if provided.len() > MAX_DISPLAY_HISTORY_SAMPLES {
        return Err("display price history exceeds the bounded sample limit".to_owned());
    }
    let retained_samples = derive_display_samples(retained_snapshot)?;
    let source = if provided.is_empty() {
        retained_samples.clone()
    } else {
        provided
    };
    let mut previous: Option<&LegacySealedDisplaySampleV1> = None;
    for sample in &source {
        if previous.is_some_and(|prior| (prior.day_id, prior.tick) > (sample.day_id, sample.tick)) {
            return Err("display price history must be ordered by day and tick".to_owned());
        }
        previous = Some(sample);
    }
    if source.len() < retained_samples.len() {
        return Err(
            "display price history does not cover the retained market state sequence".to_owned(),
        );
    }
    let offset = source
        .len()
        .checked_sub(retained_samples.len())
        .ok_or_else(|| "display price history retained suffix length overflow".to_owned())?;
    if source[offset..] != retained_samples {
        return Err(
            "display price history does not close over the retained market state sequence"
                .to_owned(),
        );
    }
    Ok(source)
}

fn derive_display_samples(
    retained_snapshot: &RuntimeFillSnapshotV1,
) -> Result<Vec<LegacySealedDisplaySampleV1>, String> {
    let history = retained_snapshot.market_history();
    let from = history.len().saturating_sub(MAX_DISPLAY_HISTORY_SAMPLES);
    let sample_count = history
        .len()
        .checked_sub(from)
        .ok_or_else(|| "display price history sample count overflow".to_owned())?;
    let mut samples = Vec::with_capacity(sample_count);
    for market in &history[from..] {
        let day_id = market.snapshot().day_id();
        let tick = market.snapshot().tick();
        let price_raw = market.snapshot().clean_mark().raw();
        let activity_volume_units = estimate_market_activity_units(
            market.snapshot().base_volume_at_open().units(),
            market.day_state().ticks_per_day(),
            market.snapshot().instrument_id(),
            day_id,
            tick,
        )?;
        samples.push(LegacySealedDisplaySampleV1::new(
            day_id,
            tick,
            price_raw,
            activity_volume_units,
        )?);
    }
    Ok(samples)
}

fn estimate_market_activity_units(
    base: i64,
    ticks_per_day: u32,
    instrument_id: &str,
    day_id: u64,
    tick: u64,
) -> Result<u64, String> {
    const PPM: i64 = 1_000_000;
    const NEUTRAL_MULTIPLIER_PPM: i64 = 750_000;
    const MIN_MULTIPLIER_PPM: i64 = 250_000;
    const MAX_MULTIPLIER_PPM: i64 = 2_500_000;

    if base <= 0 {
        return Ok(0);
    }
    let ticks_per_day = i64::from(ticks_per_day);
    if ticks_per_day <= 0 {
        return Err("ticksPerDay must be positive".to_owned());
    }
    let seed = i64::from(java_string_hash_code(instrument_id));
    let tick_divisor = ticks_per_day
        .checked_add(1)
        .ok_or_else(|| "ticksPerDay divisor overflow".to_owned())?;
    let per_tick_base = base
        .checked_div(tick_divisor)
        .ok_or_else(|| "ticksPerDay division failed".to_owned())?
        .max(1);
    let pulse = deterministic_pulse_ppm(seed, instrument_id, day_id, tick);
    let pulsed_multiplier = NEUTRAL_MULTIPLIER_PPM
        .checked_add(pulse)
        .ok_or_else(|| "market activity multiplier overflow".to_owned())?
        .clamp(MIN_MULTIPLIER_PPM, MAX_MULTIPLIER_PPM);
    let activity = mul_div_floor(per_tick_base, pulsed_multiplier, PPM)?;
    let bounded = activity.max(1).min(base);
    u64::try_from(bounded).map_err(|_| "market activity units are invalid".to_owned())
}

fn deterministic_pulse_ppm(seed: i64, instrument_id: &str, day_id: u64, tick: u64) -> i64 {
    const MAX_PULSE_PPM: i64 = 350_000;
    const DAY_MULTIPLIER: i64 = 0x9E37_79B9_7F4A_7C15_u64 as i64;
    const TICK_MULTIPLIER: i64 = 0xC2B2_AE3D_27D4_EB4F_u64 as i64;
    const MIX_MULTIPLIER_1: i64 = 0xFF51_AFD7_ED55_8CCD_u64 as i64;
    const MIX_MULTIPLIER_2: i64 = 0xC4CE_B9FE_1A85_EC53_u64 as i64;

    let mut mixed = seed;
    mixed ^= (day_id as i64).wrapping_mul(DAY_MULTIPLIER);
    mixed ^= (tick as i64).wrapping_mul(TICK_MULTIPLIER);
    mixed ^= i64::from(java_string_hash_code(instrument_id)).wrapping_shl(32);
    mixed ^= ((mixed as u64) >> 33) as i64;
    mixed = mixed.wrapping_mul(MIX_MULTIPLIER_1);
    mixed ^= ((mixed as u64) >> 33) as i64;
    mixed = mixed.wrapping_mul(MIX_MULTIPLIER_2);
    mixed ^= ((mixed as u64) >> 33) as i64;
    mixed.rem_euclid(700_001).saturating_sub(MAX_PULSE_PPM)
}

fn java_string_hash_code(value: &str) -> i32 {
    let mut hash = 0_i32;
    for unit in value.encode_utf16() {
        hash = hash.wrapping_mul(31).wrapping_add(i32::from(unit));
    }
    hash
}

fn mul_div_floor(value: i64, multiplier: i64, divisor: i64) -> Result<i64, String> {
    let product = i128::from(value)
        .checked_mul(i128::from(multiplier))
        .ok_or_else(|| "market activity multiplication overflow".to_owned())?;
    let quotient = product
        .checked_div(i128::from(divisor))
        .ok_or_else(|| "market activity division failed".to_owned())?;
    i64::try_from(quotient).map_err(|_| "market activity result overflow".to_owned())
}

fn encode_lane(
    lane: &LegacySealedMarketLaneV1,
    ledger: &LegacyLedgerIndex,
) -> Result<String, SealedMarketCodecError> {
    let initial = json_text_to_value(&encode_legacy_market_state_object(
        lane.initial_state_snapshot(),
        lane.initial_participant_context(),
    )?)?;
    let retained_snapshot = LegacyFillSnapshotV1::from_verified_parts(
        lane.retained_snapshot().clone(),
        lane.retained_participant_contexts().to_vec(),
        lane.retained_state_hash().to_owned(),
    )?;
    let retained = json_text_to_value(&retained_snapshot.encode_referenced_json(2, ledger)?)?;
    let archive = encode_archive_value(lane.archived_records())?;
    let mut members = vec![
        (
            "schema_version".to_owned(),
            json_u64(u64::from(lane.schema_version()))?,
        ),
        (
            "canonical_encoding_version".to_owned(),
            json_u64(u64::from(SEALED_SNAPSHOT_CANONICAL_ENCODING_VERSION))?,
        ),
        ("initial_market_state".to_owned(), initial),
        ("retained_snapshot".to_owned(), retained),
        ("archived_records".to_owned(), archive),
    ];
    if lane.schema_version() == CURRENT_SEALED_SCHEMA_VERSION {
        members.push((
            "display_history".to_owned(),
            JsonValue::Array(
                lane.display_history()
                    .iter()
                    .map(encode_display_sample)
                    .collect::<Result<Vec<_>, _>>()?,
            ),
        ));
    }
    members.push((
        "removed_prefix_digest".to_owned(),
        JsonValue::String(lane.removed_prefix_digest().to_owned()),
    ));
    members.push((
        "state_hash".to_owned(),
        JsonValue::String(lane.state_hash().to_owned()),
    ));
    Ok(JsonValue::Object(JsonObject { members }).to_json_text())
}

pub(crate) fn encode_portfolio(
    portfolio: &LegacySealedMarketPortfolioV1,
    ledger: &LegacyLedgerIndex,
) -> Result<String, SealedMarketCodecError> {
    let markets = portfolio
        .markets()
        .iter()
        .map(|(instrument_id, lane)| {
            let encoded = encode_lane(lane, ledger)?;
            let sealed = parse_object(&encoded)
                .map_err(|error| format!("encoded sealed fill snapshot JSON failed: {error}"))?;
            Ok(JsonValue::Object(JsonObject {
                members: vec![
                    (
                        "instrument_id".to_owned(),
                        JsonValue::String(instrument_id.clone()),
                    ),
                    ("sealed_fills".to_owned(), JsonValue::Object(sealed)),
                ],
            }))
        })
        .collect::<Result<Vec<_>, SealedMarketCodecError>>()?;
    let root = JsonObject {
        members: vec![
            (
                "schema_version".to_owned(),
                json_u64(u64::from(SEALED_PORTFOLIO_SCHEMA_VERSION))?,
            ),
            (
                "canonical_encoding_version".to_owned(),
                json_u64(u64::from(SEALED_PORTFOLIO_CANONICAL_ENCODING_VERSION))?,
            ),
            (
                "primary_instrument_id".to_owned(),
                JsonValue::String(portfolio.primary_instrument_id().to_owned()),
            ),
            ("markets".to_owned(), JsonValue::Array(markets)),
            (
                "portfolio_hash".to_owned(),
                JsonValue::String(portfolio.state_hash().to_owned()),
            ),
        ],
    };
    Ok(JsonValue::Object(root).to_json_text())
}

fn encode_archive_value(
    archive: &LegacySealedHistoryArchiveV1,
) -> Result<JsonValue, SealedMarketCodecError> {
    let seals = archive
        .seals()
        .iter()
        .map(encode_seal_value)
        .collect::<Result<Vec<_>, _>>()?;
    Ok(JsonValue::Object(JsonObject {
        members: vec![
            (
                "schema_version".to_owned(),
                json_u64(u64::from(ARCHIVE_SCHEMA_VERSION))?,
            ),
            (
                "canonical_encoding_version".to_owned(),
                json_u64(u64::from(ARCHIVE_CANONICAL_ENCODING_VERSION))?,
            ),
            ("archived_records".to_owned(), JsonValue::Array(seals)),
            (
                "state_hash".to_owned(),
                JsonValue::String(archive.state_hash().to_owned()),
            ),
        ],
    }))
}

fn encode_seal_value(seal: &LegacySealedRecordSealV1) -> Result<JsonValue, SealedMarketCodecError> {
    Ok(JsonValue::Object(JsonObject {
        members: vec![
            (
                "schema_version".to_owned(),
                json_u64(u64::from(seal.schema_version()))?,
            ),
            (
                "fill_id".to_owned(),
                JsonValue::String(seal.fill_id.clone()),
            ),
            (
                "account_id".to_owned(),
                JsonValue::String(seal.account_id.clone()),
            ),
            (
                "generation_id".to_owned(),
                JsonValue::String(seal.generation_id.clone()),
            ),
            (
                "journal_idempotency_key".to_owned(),
                JsonValue::String(seal.journal_idempotency_key.clone()),
            ),
            (
                "ledger_transaction_id".to_owned(),
                JsonValue::String(seal.ledger_transaction_id.clone()),
            ),
            (
                "ledger_staging_token_id".to_owned(),
                JsonValue::String(seal.ledger_staging_token_id.clone()),
            ),
            (
                "instrument_id".to_owned(),
                JsonValue::String(seal.instrument_id.clone()),
            ),
            ("day_id".to_owned(), json_u64(seal.day_id)?),
            ("tick".to_owned(), json_u64(seal.tick)?),
            (
                "impact_transition_policy_hash".to_owned(),
                JsonValue::String(seal.impact_transition_policy_hash.clone()),
            ),
            (
                "record_digest".to_owned(),
                JsonValue::String(seal.record_digest.clone()),
            ),
            (
                "before_market_state_digest".to_owned(),
                JsonValue::String(seal.before_market_state_digest.clone()),
            ),
            (
                "after_market_state_digest".to_owned(),
                JsonValue::String(seal.after_market_state_digest.clone()),
            ),
        ],
    }))
}

fn encode_display_sample(
    sample: &LegacySealedDisplaySampleV1,
) -> Result<JsonValue, SealedMarketCodecError> {
    Ok(JsonValue::Object(JsonObject {
        members: vec![
            ("day_id".to_owned(), json_u64(sample.day_id)?),
            ("tick".to_owned(), json_u64(sample.tick)?),
            ("price_raw".to_owned(), JsonValue::Integer(sample.price_raw)),
            (
                "activity_volume_units".to_owned(),
                json_u64(sample.activity_volume_units)?,
            ),
        ],
    }))
}

fn compute_archive_state_hash(seals: &[LegacySealedRecordSealV1]) -> Result<String, String> {
    let mut writer = canonical_writer(ARCHIVE_HASH_DOMAIN)?;
    canonical_text(&mut writer, &ARCHIVE_SCHEMA_VERSION.to_string())?;
    canonical_text(&mut writer, &seals.len().to_string())?;
    for seal in seals {
        canonical_text(&mut writer, &seal.journal_idempotency_key)?;
        canonical_text(&mut writer, &seal.canonical_hash()?)?;
    }
    Ok(writer.finish_hex())
}

#[allow(clippy::too_many_arguments)]
fn compute_lane_state_hash(
    schema_version: u32,
    initial_state_snapshot: &RuntimeFillSnapshotV1,
    initial_participant_context: Option<&LegacyParticipantMarketContextV1>,
    retained_snapshot: &RuntimeFillSnapshotV1,
    retained_participant_contexts: &[Option<LegacyParticipantMarketContextV1>],
    archived_records: &LegacySealedHistoryArchiveV1,
    removed_prefix_digest: &str,
    display_history: &[LegacySealedDisplaySampleV1],
) -> Result<String, String> {
    let mut writer = canonical_writer(SEALED_SNAPSHOT_HASH_DOMAIN)?;
    canonical_text(&mut writer, &schema_version.to_string())?;
    RuntimeFillSnapshotV1::append_policy_fields(&mut writer, retained_snapshot)
        .map_err(|error| error.to_string())?;
    canonical_text(&mut writer, "initial")?;
    RuntimeFillSnapshotV1::append_market_state_fields(&mut writer, initial_state_snapshot, 0)
        .map_err(|error| error.to_string())?;
    if let Some(context) = initial_participant_context {
        canonical_text(&mut writer, context.context_hash())?;
    }
    let history = retained_snapshot.market_history();
    let first_retained_context = retained_participant_contexts
        .first()
        .and_then(Option::as_ref);
    let base_present = history[0] != initial_state_snapshot.market_history()[0]
        || first_retained_context != initial_participant_context;
    if base_present {
        canonical_text(&mut writer, "base-present")?;
        RuntimeFillSnapshotV1::append_market_state_fields(&mut writer, retained_snapshot, 0)
            .map_err(|error| error.to_string())?;
        if let Some(context) = first_retained_context {
            canonical_text(&mut writer, context.context_hash())?;
        }
    } else {
        canonical_text(&mut writer, "base-absent")?;
    }
    let tail_count = history.len().saturating_sub(1);
    canonical_text(&mut writer, &tail_count.to_string())?;
    for index in 1..history.len() {
        RuntimeFillSnapshotV1::append_market_state_fields(&mut writer, retained_snapshot, index)
            .map_err(|error| error.to_string())?;
        if let Some(context) = retained_participant_contexts
            .get(index)
            .and_then(Option::as_ref)
        {
            canonical_text(&mut writer, context.context_hash())?;
        }
    }
    canonical_text(&mut writer, &retained_snapshot.records().len().to_string())?;
    for record in retained_snapshot.records() {
        RuntimeFillSnapshotV1::append_record_fields(&mut writer, record)
            .map_err(|error| error.to_string())?;
    }
    canonical_text(&mut writer, archived_records.state_hash())?;
    canonical_text(&mut writer, removed_prefix_digest)?;
    if schema_version == CURRENT_SEALED_SCHEMA_VERSION {
        canonical_text(&mut writer, &display_history.len().to_string())?;
        for sample in display_history {
            canonical_text(&mut writer, &sample.day_id.to_string())?;
            canonical_text(&mut writer, &sample.tick.to_string())?;
            canonical_text(&mut writer, &sample.price_raw.to_string())?;
            canonical_text(&mut writer, &sample.activity_volume_units.to_string())?;
        }
    }
    Ok(writer.finish_hex())
}

fn compute_portfolio_state_hash(
    primary_instrument_id: &str,
    impact_transition_policy_hash: &str,
    markets: &BTreeMap<String, LegacySealedMarketLaneV1>,
) -> Result<String, String> {
    let mut writer = canonical_writer(SEALED_PORTFOLIO_HASH_DOMAIN)?;
    canonical_text(&mut writer, primary_instrument_id)?;
    canonical_text(&mut writer, impact_transition_policy_hash)?;
    canonical_text(&mut writer, &markets.len().to_string())?;
    for (instrument_id, lane) in markets {
        canonical_text(&mut writer, instrument_id)?;
        canonical_text(&mut writer, lane.state_hash())?;
    }
    Ok(writer.finish_hex())
}

pub(crate) fn empty_removed_prefix_digest(schema_version: u32) -> Result<String, String> {
    let (domain, fields): (&str, &[&str]) = if schema_version == LEGACY_SEALED_SCHEMA_VERSION {
        (REMOVED_PREFIX_DIGEST_DOMAIN_V1, &["1", "0", "0"][..])
    } else {
        (REMOVED_PREFIX_CHAIN_DOMAIN_V2, &["2", "empty"][..])
    };
    let mut writer = canonical_writer(domain)?;
    for field in fields {
        canonical_text(&mut writer, field)?;
    }
    Ok(writer.finish_hex())
}

fn canonical_writer(domain: &str) -> Result<CanonicalWriter, String> {
    CanonicalWriter::new(domain).map_err(|error| format!("canonical writer failed: {error}"))
}

fn canonical_text(writer: &mut CanonicalWriter, value: &str) -> Result<(), String> {
    writer
        .text(value)
        .map_err(|error| format!("canonical text encoding failed: {error}"))
}

fn check_canonical_size(source: &str) -> Result<(), SealedMarketCodecError> {
    if source.encode_utf16().count() > MAX_CANONICAL_JAVA_CHARS {
        return Err(invalid(
            "sealed fill snapshot exceeds the compatibility character limit",
        ));
    }
    Ok(())
}

fn json_text_to_value(source: &str) -> Result<JsonValue, SealedMarketCodecError> {
    parse_object(source)
        .map(JsonValue::Object)
        .map_err(|error| SealedMarketCodecError::Invalid(error.to_string()))
}

fn json_u64(value: u64) -> Result<JsonValue, SealedMarketCodecError> {
    i64::try_from(value)
        .map(JsonValue::Integer)
        .map_err(|_| invalid("canonical market integer is outside signed 64-bit range"))
}

fn non_negative_u64(value: i64, label: &str) -> Result<u64, String> {
    u64::try_from(value).map_err(|_| format!("{label} must be non-negative"))
}

fn require_identifier(value: String, label: &str, maximum: usize) -> Result<String, String> {
    if value.is_empty() || value.len() > maximum || !is_visible_ascii(&value) {
        return Err(format!(
            "{label} must be visible ASCII without spaces and at most {maximum} bytes"
        ));
    }
    Ok(value)
}

fn require_raw_hash(value: String, label: &str) -> Result<String, String> {
    if !is_raw_sha256(&value) {
        return Err(format!(
            "{label} must contain 64 lower-case hexadecimal digits"
        ));
    }
    Ok(value)
}

fn invalid(message: impl Into<String>) -> SealedMarketCodecError {
    SealedMarketCodecError::Invalid(message.into())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::legacy_accounts_codec::extract_accounts_ledger;
    use crate::legacy_market_codec::{decode_market, DecodedMarket};
    use sxb_types::GenerationId;

    const ACCOUNTS_V2: &str = include_str!("../tests/vectors/accounts-v2.json");
    const MARKET_V2: &str = include_str!("../tests/vectors/market-v2.json");

    #[test]
    fn referenced_retained_records_and_legacy_schema_round_trip_strictly(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let ledger_snapshot =
            extract_accounts_ledger(ACCOUNTS_V2, 2).ok_or("missing accounts ledger")?;
        let ledger = LegacyLedgerIndex::from_snapshot(&ledger_snapshot)?;
        let DecodedMarket::Full { portfolio, .. } =
            decode_market(MARKET_V2, 2, GenerationId::parse("0000000001")?, &ledger)
                .map_err(|error| format!("{error:?}"))?
        else {
            return Err("MARKET_V2 should decode as a full portfolio".into());
        };
        let full_lane = portfolio.primary();
        let instrument_id = portfolio.primary_instrument_id().to_owned();
        let initial_state_snapshot = RuntimeFillSnapshotV1::new(
            vec![full_lane.market_history()[0].clone()],
            Vec::new(),
            portfolio.impact_transition_policy().clone(),
        )?;
        let sealed_lane = LegacySealedMarketLaneV1::from_parts(
            CURRENT_SEALED_SCHEMA_VERSION,
            initial_state_snapshot,
            None,
            full_lane.clone(),
            vec![None; full_lane.market_history().len()],
            full_lane.state_hash().to_owned(),
            LegacySealedHistoryArchiveV1::from_seals(Vec::new())?,
            empty_removed_prefix_digest(CURRENT_SEALED_SCHEMA_VERSION)?,
            derive_display_samples(full_lane)?,
        )?;
        let sealed_portfolio = LegacySealedMarketPortfolioV1::new(
            portfolio.primary_instrument_id().to_owned(),
            BTreeMap::from([(instrument_id.clone(), sealed_lane)]),
        )?;
        let encoded =
            encode_portfolio(&sealed_portfolio, &ledger).map_err(|error| format!("{error:?}"))?;
        assert!(encoded.contains("\"transaction_id\":\"fill-ledger-1\""));
        assert!(!encoded.contains("\"transaction\":{"));
        let decoded = decode_sealed_market_portfolio_v1(&encoded, &ledger)
            .map_err(|error| format!("{error:?}"))?;
        assert_eq!(sealed_portfolio, decoded);
        assert_eq!(decoded.retained_fill_record_count(), 1);

        let lane = decoded
            .markets()
            .get(&instrument_id)
            .ok_or("missing decoded lane")?;
        let legacy_lane = LegacySealedMarketLaneV1::from_parts(
            LEGACY_SEALED_SCHEMA_VERSION,
            lane.initial_state_snapshot().clone(),
            None,
            lane.retained_snapshot().clone(),
            vec![None; lane.retained_snapshot().market_history().len()],
            lane.retained_state_hash().to_owned(),
            lane.archived_records().clone(),
            empty_removed_prefix_digest(LEGACY_SEALED_SCHEMA_VERSION)?,
            Vec::new(),
        )?;
        let legacy_portfolio = LegacySealedMarketPortfolioV1::new(
            decoded.primary_instrument_id().to_owned(),
            BTreeMap::from([(instrument_id, legacy_lane)]),
        )?;
        let encoded_legacy =
            encode_portfolio(&legacy_portfolio, &ledger).map_err(|error| format!("{error:?}"))?;
        assert!(!encoded_legacy.contains("\"display_history\""));
        assert_eq!(
            legacy_portfolio,
            decode_sealed_market_portfolio_v1(&encoded_legacy, &ledger)
                .map_err(|error| format!("{error:?}"))?
        );

        assert!(matches!(
            decode_sealed_market_portfolio_v1(&encoded, &LegacyLedgerIndex::default()),
            Err(SealedMarketCodecError::Invalid(message))
                if message.contains("missing from ledger")
        ));
        Ok(())
    }
}
