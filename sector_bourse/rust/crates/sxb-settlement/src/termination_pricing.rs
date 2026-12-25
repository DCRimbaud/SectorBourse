//! NPC 终止参考价策略、已提交收盘历史、评估请求与结构化结果。
//!
//! 所有输入在构造时完成强类型校验；样本窗口、精确候选键和策略身份沿用跨语言规范哈希。
//! 本模块不读取实时市场，不执行结算，也不访问持久化或宿主副作用。

use sxb_canonical::CanonicalWriter;
use sxb_types::{Price, RatePpm};

use super::{
    SettlementError, TerminationKindV1, TerminationMedianRuleV1, TerminationPriceReasonCodeV1,
    TerminationPriceRecordV1, TerminationPriceSampleStatusV1, TerminationPriceSampleV1,
    TerminationReferenceBasisV1, TerminationValueKindV1,
};

const POLICY_HASH_DOMAIN: &str = "sector_bourse.termination-pricing-policy/v1";
const SAMPLE_WINDOW_HASH_DOMAIN: &str = "sector_bourse.termination-sample-window/v2";
const EXACT_CANDIDATE_HASH_DOMAIN: &str = "TERMINATION_PRICE_EXACT_CANDIDATE_V1";
const CLOSING_HISTORY_HASH_DOMAIN: &str = "COMMITTED_CLOSING_PRICE_HISTORY_V1";
const DERIVED_ID_HASH_DOMAIN: &str = "NPC_TERMINATION_DERIVED_ID_V1";
const EQUAL_SAMPLE_WEIGHT_PPM: i64 = 100_000;

/// 已提交官方收盘价历史的完整性状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationClosingPriceHistoryStatusV1 {
    /// 请求窗口完整。
    Complete,
    /// 部分请求观测不可用。
    Partial,
    /// 请求窗口内部存在缺口。
    Gapped,
    /// 最新观测落后于允许窗口。
    Stale,
}

impl TerminationClosingPriceHistoryStatusV1 {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::Complete => "COMPLETE",
            Self::Partial => "PARTIAL",
            Self::Gapped => "GAPPED",
            Self::Stale => "STALE",
        }
    }
}

/// 观测窗口不可用时的终止定价回退策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationPriceFallbackV1 {
    /// 允许在策略延迟窗口内收集截止后样本。
    Defer,
    /// 禁止截止后样本。
    Forbid,
}

impl TerminationPriceFallbackV1 {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::Defer => "DEFER",
            Self::Forbid => "FORBID",
        }
    }
}

/// 仅追加终止价格评估的稳定结果类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationPriceRecordOutcomeV1 {
    /// 已追加新记录。
    Created,
    /// 精确候选已存在。
    Existing,
    /// 已追加不可变延迟记录。
    Deferred,
    /// 候选与已提交记录冲突。
    Conflict,
    /// 请求在追加前被拒绝。
    Rejected,
}

/// 一条已提交官方收盘价快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationClosingPriceSnapshotV1 {
    snapshot_id: String,
    instrument_id: String,
    game_day: u64,
    official_close: Price,
    committed_tick: u64,
    state_version: u64,
    source_hash: String,
    certified: bool,
}

impl TerminationClosingPriceSnapshotV1 {
    /// 创建一个已校验的已提交官方收盘价快照。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        snapshot_id: String,
        instrument_id: String,
        game_day: u64,
        official_close: Price,
        committed_tick: u64,
        state_version: u64,
        source_hash: String,
        certified: bool,
    ) -> Result<Self, SettlementError> {
        if game_day > i64::MAX as u64
            || committed_tick > i64::MAX as u64
            || state_version > i64::MAX as u64
        {
            return Err(SettlementError::new(
                "closing snapshot time or version exceeds signed 64-bit range",
            ));
        }
        Ok(Self {
            snapshot_id: require_identifier(snapshot_id, "snapshot_id", 160)?,
            instrument_id: require_identifier(instrument_id, "instrument_id", 128)?,
            game_day,
            official_close,
            committed_tick,
            state_version,
            source_hash: require_hash(source_hash, "source_hash")?,
            certified,
        })
    }

    /// 返回来源快照标识。
    #[must_use]
    pub fn snapshot_id(&self) -> &str {
        &self.snapshot_id
    }

    /// 返回绑定标的标识。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回官方收盘游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回官方收盘价。
    #[must_use]
    pub const fn official_close(&self) -> Price {
        self.official_close
    }

    /// 返回来源市场 tick。
    #[must_use]
    pub const fn committed_tick(&self) -> u64 {
        self.committed_tick
    }

    /// 返回来源市场状态版本。
    #[must_use]
    pub const fn state_version(&self) -> u64 {
        self.state_version
    }

    /// 返回来源证据哈希。
    #[must_use]
    pub fn source_hash(&self) -> &str {
        &self.source_hash
    }

    /// 返回该样本是否已认证。
    #[must_use]
    pub const fn certified(&self) -> bool {
        self.certified
    }
}

/// 已提交官方收盘价历史读取结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationClosingPriceHistoryV1 {
    instrument_id: String,
    through_game_day: u64,
    status: TerminationClosingPriceHistoryStatusV1,
    samples: Vec<TerminationClosingPriceSnapshotV1>,
    history_hash: String,
}

impl TerminationClosingPriceHistoryV1 {
    /// 创建一份排序且哈希闭合的收盘价历史。
    pub fn new(
        instrument_id: String,
        through_game_day: u64,
        status: TerminationClosingPriceHistoryStatusV1,
        mut samples: Vec<TerminationClosingPriceSnapshotV1>,
    ) -> Result<Self, SettlementError> {
        let instrument_id = require_identifier(instrument_id, "instrument_id", 128)?;
        if through_game_day > i64::MAX as u64 {
            return Err(SettlementError::new(
                "closing-history through_game_day exceeds signed 64-bit range",
            ));
        }
        for sample in &samples {
            if sample.instrument_id != instrument_id || sample.game_day > through_game_day {
                return Err(SettlementError::new(
                    "closing-history sample instrument or cutoff does not close",
                ));
            }
        }
        samples.sort_by(|left, right| {
            left.game_day
                .cmp(&right.game_day)
                .then_with(|| left.snapshot_id.cmp(&right.snapshot_id))
        });
        if samples
            .windows(2)
            .any(|pair| pair[0].game_day == pair[1].game_day)
        {
            return Err(SettlementError::new(
                "closing history contains duplicate game days",
            ));
        }
        let mut history = Self {
            instrument_id,
            through_game_day,
            status,
            samples,
            history_hash: String::new(),
        };
        history.history_hash = history.compute_hash()?;
        Ok(history)
    }

    /// 返回绑定标的标识。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回包含端点的历史截止日。
    #[must_use]
    pub const fn through_game_day(&self) -> u64 {
        self.through_game_day
    }

    /// 返回历史完整性状态。
    #[must_use]
    pub const fn status(&self) -> TerminationClosingPriceHistoryStatusV1 {
        self.status
    }

    /// 返回按游戏日和快照标识排序的样本。
    #[must_use]
    pub fn samples(&self) -> &[TerminationClosingPriceSnapshotV1] {
        &self.samples
    }

    /// 返回规范历史哈希。
    #[must_use]
    pub fn history_hash(&self) -> &str {
        &self.history_hash
    }

    /// 重新计算规范历史哈希。
    pub fn recompute_hash(&self) -> Result<String, SettlementError> {
        self.compute_hash()
    }

    fn compute_hash(&self) -> Result<String, SettlementError> {
        let mut writer = writer(CLOSING_HISTORY_HASH_DOMAIN)?;
        text(&mut writer, &self.instrument_id)?;
        text(&mut writer, &self.through_game_day.to_string())?;
        text(&mut writer, self.status.persisted_name())?;
        text(&mut writer, &self.samples.len().to_string())?;
        for sample in &self.samples {
            text(&mut writer, &sample.snapshot_id)?;
            text(&mut writer, &sample.instrument_id)?;
            text(&mut writer, &sample.game_day.to_string())?;
            text(&mut writer, &sample.official_close.raw().to_string())?;
            text(&mut writer, &sample.committed_tick.to_string())?;
            text(&mut writer, &sample.state_version.to_string())?;
            text(&mut writer, &sample.source_hash)?;
            text(&mut writer, if sample.certified { "true" } else { "false" })?;
        }
        Ok(writer.finish_hex())
    }
}

/// 版本化 NPC 终止参考价策略。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationReferencePricePolicyV1 {
    policy_id: String,
    policy_version: u32,
    termination_kind: TerminationKindV1,
    value_kind: TerminationValueKindV1,
    target_window_days: u32,
    minimum_certified_days: u32,
    max_latest_snapshot_age_days: u32,
    max_deferred_collection_days: u32,
    median_rule: TerminationMedianRuleV1,
    price_quantum: Price,
    fallback: TerminationPriceFallbackV1,
    algorithm_version: String,
    policy_hash: String,
}

impl TerminationReferencePricePolicyV1 {
    /// 创建一个完整校验的终止参考价策略。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        policy_id: String,
        policy_version: u32,
        termination_kind: TerminationKindV1,
        value_kind: TerminationValueKindV1,
        target_window_days: u32,
        minimum_certified_days: u32,
        max_latest_snapshot_age_days: u32,
        max_deferred_collection_days: u32,
        median_rule: TerminationMedianRuleV1,
        price_quantum: Price,
        fallback: TerminationPriceFallbackV1,
        algorithm_version: String,
    ) -> Result<Self, SettlementError> {
        if policy_version == 0
            || policy_version > i32::MAX as u32
            || target_window_days == 0
            || target_window_days > i32::MAX as u32
            || minimum_certified_days == 0
            || minimum_certified_days > target_window_days
            || max_latest_snapshot_age_days > i32::MAX as u32
            || max_deferred_collection_days > i32::MAX as u32
            || termination_kind != TerminationKindV1::StockDelist
            || value_kind != TerminationValueKindV1::OfficialClose
        {
            return Err(SettlementError::new(
                "termination pricing policy counts, versions, or kind are invalid",
            ));
        }
        let mut policy = Self {
            policy_id: require_identifier(policy_id, "policy_id", 128)?,
            policy_version,
            termination_kind,
            value_kind,
            target_window_days,
            minimum_certified_days,
            max_latest_snapshot_age_days,
            max_deferred_collection_days,
            median_rule,
            price_quantum,
            fallback,
            algorithm_version: require_identifier(algorithm_version, "algorithm_version", 64)?,
            policy_hash: String::new(),
        };
        policy.policy_hash = policy.compute_hash()?;
        Ok(policy)
    }

    /// 创建默认十天认证官方收盘价策略。
    pub fn stock_default_v1(
        policy_id: String,
        policy_version: u32,
        price_quantum: Price,
    ) -> Result<Self, SettlementError> {
        Self::new(
            policy_id,
            policy_version,
            TerminationKindV1::StockDelist,
            TerminationValueKindV1::OfficialClose,
            10,
            10,
            3,
            10,
            TerminationMedianRuleV1::AverageCenter,
            price_quantum,
            TerminationPriceFallbackV1::Defer,
            "official-close-median-v1".to_owned(),
        )
    }

    /// 返回稳定策略标识。
    #[must_use]
    pub fn policy_id(&self) -> &str {
        &self.policy_id
    }

    /// 返回策略版本。
    #[must_use]
    pub const fn policy_version(&self) -> u32 {
        self.policy_version
    }

    /// 返回目标认证样本数。
    #[must_use]
    pub const fn target_window_days(&self) -> u32 {
        self.target_window_days
    }

    /// 返回最小认证样本数。
    #[must_use]
    pub const fn minimum_certified_days(&self) -> u32 {
        self.minimum_certified_days
    }

    /// 返回最新样本允许年龄。
    #[must_use]
    pub const fn max_latest_snapshot_age_days(&self) -> u32 {
        self.max_latest_snapshot_age_days
    }

    /// 返回最大延迟收集天数。
    #[must_use]
    pub const fn max_deferred_collection_days(&self) -> u32 {
        self.max_deferred_collection_days
    }

    /// 返回中值规则。
    #[must_use]
    pub const fn median_rule(&self) -> TerminationMedianRuleV1 {
        self.median_rule
    }

    /// 返回正价格量子。
    #[must_use]
    pub const fn price_quantum(&self) -> Price {
        self.price_quantum
    }

    /// 返回延迟回退策略。
    #[must_use]
    pub const fn fallback(&self) -> TerminationPriceFallbackV1 {
        self.fallback
    }

    /// 返回算法版本。
    #[must_use]
    pub fn algorithm_version(&self) -> &str {
        &self.algorithm_version
    }

    /// 返回规范策略哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }

    /// 重新计算完整定价策略的规范哈希。
    pub fn recompute_hash(&self) -> Result<String, SettlementError> {
        self.compute_hash()
    }

    fn compute_hash(&self) -> Result<String, SettlementError> {
        let mut writer = writer(POLICY_HASH_DOMAIN)?;
        text(&mut writer, "1")?;
        text(&mut writer, "1")?;
        text(&mut writer, &self.policy_id)?;
        text(&mut writer, &self.policy_version.to_string())?;
        text(&mut writer, self.termination_kind.persisted_name())?;
        text(&mut writer, self.value_kind.persisted_name())?;
        text(&mut writer, &self.target_window_days.to_string())?;
        text(&mut writer, &self.minimum_certified_days.to_string())?;
        text(&mut writer, &self.max_latest_snapshot_age_days.to_string())?;
        text(&mut writer, &self.max_deferred_collection_days.to_string())?;
        text(&mut writer, self.median_rule.persisted_name())?;
        text(&mut writer, &self.price_quantum.raw().to_string())?;
        text(&mut writer, self.fallback.persisted_name())?;
        text(&mut writer, &self.algorithm_version)?;
        Ok(writer.finish_hex())
    }
}

/// 不可变终止参考价评估请求。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationPriceRequestV1 {
    termination_event_id: String,
    instrument_id: String,
    game_day: u64,
    collection_end_game_day: u64,
    record_state_generation: u64,
    created_tick: u64,
}

impl TerminationPriceRequestV1 {
    /// 创建一个时间范围闭合的参考价评估请求。
    pub fn new(
        termination_event_id: String,
        instrument_id: String,
        game_day: u64,
        collection_end_game_day: u64,
        record_state_generation: u64,
        created_tick: u64,
    ) -> Result<Self, SettlementError> {
        if collection_end_game_day < game_day
            || game_day > i64::MAX as u64
            || collection_end_game_day > i64::MAX as u64
            || record_state_generation > i64::MAX as u64
            || created_tick > i64::MAX as u64
        {
            return Err(SettlementError::new(
                "termination price request day, generation, or tick is invalid",
            ));
        }
        Ok(Self {
            termination_event_id: require_identifier(
                termination_event_id,
                "termination_event_id",
                160,
            )?,
            instrument_id: require_identifier(instrument_id, "instrument_id", 128)?,
            game_day,
            collection_end_game_day,
            record_state_generation,
            created_tick,
        })
    }

    /// 返回终止事件标识。
    #[must_use]
    pub fn termination_event_id(&self) -> &str {
        &self.termination_event_id
    }

    /// 返回股票标的标识。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回定价截止日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回最终样本收集日。
    #[must_use]
    pub const fn collection_end_game_day(&self) -> u64 {
        self.collection_end_game_day
    }

    /// 返回历史源代次。
    #[must_use]
    pub const fn record_state_generation(&self) -> u64 {
        self.record_state_generation
    }

    /// 返回请求创建 tick。
    #[must_use]
    pub const fn created_tick(&self) -> u64 {
        self.created_tick
    }
}

/// 一次终止价格评估的结构化结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationPriceRecordResultV1 {
    outcome: TerminationPriceRecordOutcomeV1,
    record: Option<TerminationPriceRecordV1>,
    exact_candidate_key: Option<String>,
    reason_code: Option<TerminationPriceReasonCodeV1>,
}

impl TerminationPriceRecordResultV1 {
    /// 创建已追加记录结果。
    #[must_use]
    pub fn created(record: TerminationPriceRecordV1, exact_candidate_key: String) -> Self {
        Self {
            outcome: TerminationPriceRecordOutcomeV1::Created,
            record: Some(record),
            exact_candidate_key: Some(exact_candidate_key),
            reason_code: None,
        }
    }

    /// 创建精确既有记录结果。
    #[must_use]
    pub fn existing(record: TerminationPriceRecordV1, exact_candidate_key: String) -> Self {
        Self {
            outcome: TerminationPriceRecordOutcomeV1::Existing,
            record: Some(record),
            exact_candidate_key: Some(exact_candidate_key),
            reason_code: None,
        }
    }

    /// 创建延迟记录结果。
    #[must_use]
    pub fn deferred(record: TerminationPriceRecordV1, exact_candidate_key: String) -> Self {
        let reason_code = Some(record.reason_code());
        Self {
            outcome: TerminationPriceRecordOutcomeV1::Deferred,
            record: Some(record),
            exact_candidate_key: Some(exact_candidate_key),
            reason_code,
        }
    }

    /// 创建冲突结果。
    #[must_use]
    pub fn conflict(reason_code: TerminationPriceReasonCodeV1) -> Self {
        Self {
            outcome: TerminationPriceRecordOutcomeV1::Conflict,
            record: None,
            exact_candidate_key: None,
            reason_code: Some(reason_code),
        }
    }

    /// 创建拒绝结果。
    #[must_use]
    pub fn rejected(reason_code: TerminationPriceReasonCodeV1) -> Self {
        Self {
            outcome: TerminationPriceRecordOutcomeV1::Rejected,
            record: None,
            exact_candidate_key: None,
            reason_code: Some(reason_code),
        }
    }

    /// 返回结果类别。
    #[must_use]
    pub const fn outcome(&self) -> TerminationPriceRecordOutcomeV1 {
        self.outcome
    }

    /// 返回已追加或既有的价格记录。
    #[must_use]
    pub const fn record(&self) -> Option<&TerminationPriceRecordV1> {
        self.record.as_ref()
    }

    /// 返回精确候选键。
    #[must_use]
    pub fn exact_candidate_key(&self) -> Option<&str> {
        self.exact_candidate_key.as_deref()
    }

    /// 返回延迟、冲突或拒绝原因。
    #[must_use]
    pub const fn reason_code(&self) -> Option<TerminationPriceReasonCodeV1> {
        self.reason_code
    }
}

pub(crate) fn exact_candidate_key_for_record(
    record: &TerminationPriceRecordV1,
) -> Result<String, SettlementError> {
    exact_candidate_key(
        record.record_series_id(),
        record.collection_end_game_day(),
        record.sample_window_hash(),
        record.policy_hash(),
        record.policy_version(),
        record.algorithm_version(),
    )
}

pub(crate) fn exact_candidate_key(
    record_series_id: &str,
    collection_end_game_day: u64,
    sample_window_hash: &str,
    policy_hash: &str,
    policy_version: u32,
    algorithm_version: &str,
) -> Result<String, SettlementError> {
    if collection_end_game_day > i64::MAX as u64 || policy_version == 0 {
        return Err(SettlementError::new(
            "termination exact candidate day or policy version is invalid",
        ));
    }
    let mut writer = writer(EXACT_CANDIDATE_HASH_DOMAIN)?;
    for value in [
        record_series_id.to_owned(),
        collection_end_game_day.to_string(),
        sample_window_hash.to_owned(),
        policy_hash.to_owned(),
        policy_version.to_string(),
        algorithm_version.to_owned(),
    ] {
        text(&mut writer, &value)?;
    }
    Ok(writer.finish_hex())
}

/// 从稳定域标签与规范输入文本派生 64 位小写十六进制标识。
pub fn derived_id(domain: &str, canonical_input: &str) -> Result<String, SettlementError> {
    let _ = require_identifier(domain.to_owned(), "domain", 64)?;
    let _ = require_identifier(canonical_input.to_owned(), "canonical_input", 512)?;
    let mut writer = writer(DERIVED_ID_HASH_DOMAIN)?;
    text(&mut writer, domain)?;
    text(&mut writer, canonical_input)?;
    Ok(writer.finish_hex())
}

pub(crate) fn select_price_samples(
    history: &TerminationClosingPriceHistoryV1,
    policy: &TerminationReferencePricePolicyV1,
) -> Result<Vec<TerminationPriceSampleV1>, SettlementError> {
    let certified = history
        .samples
        .iter()
        .filter(|sample| sample.certified)
        .collect::<Vec<_>>();
    let target = usize::try_from(policy.target_window_days)
        .map_err(|_| SettlementError::new("target window does not fit platform"))?;
    let start = certified.len().saturating_sub(target);
    let weight = RatePpm::from_unit_interval(EQUAL_SAMPLE_WEIGHT_PPM)
        .map_err(|failure| SettlementError::new(failure.to_string()))?;
    certified[start..]
        .iter()
        .map(|sample| {
            TerminationPriceSampleV1::new(
                sample.snapshot_id.clone(),
                sample.game_day,
                sample.official_close,
                sample.official_close,
                weight,
                sample.source_hash.clone(),
                TerminationPriceSampleStatusV1::Certified,
            )
        })
        .collect()
}

pub(crate) fn deferral_reason(
    history: &TerminationClosingPriceHistoryV1,
    selected: &[TerminationPriceSampleV1],
    request: &TerminationPriceRequestV1,
    policy: &TerminationReferencePricePolicyV1,
) -> Option<TerminationPriceReasonCodeV1> {
    match history.status {
        TerminationClosingPriceHistoryStatusV1::Gapped => {
            return Some(TerminationPriceReasonCodeV1::HistoryGapped);
        }
        TerminationClosingPriceHistoryStatusV1::Stale => {
            return Some(TerminationPriceReasonCodeV1::HistoryStale);
        }
        TerminationClosingPriceHistoryStatusV1::Complete
        | TerminationClosingPriceHistoryStatusV1::Partial => {}
    }
    if request.collection_end_game_day > request.game_day
        && policy.fallback == TerminationPriceFallbackV1::Forbid
    {
        return Some(TerminationPriceReasonCodeV1::SampleInsufficient);
    }
    if selected.len() < policy.minimum_certified_days as usize {
        return Some(TerminationPriceReasonCodeV1::SampleInsufficient);
    }
    let latest_day = selected
        .last()
        .map_or(0, TerminationPriceSampleV1::game_day);
    if request.collection_end_game_day.saturating_sub(latest_day)
        > u64::from(policy.max_latest_snapshot_age_days)
    {
        return Some(TerminationPriceReasonCodeV1::SampleStale);
    }
    None
}

pub(crate) fn quantized_median(
    samples: &[TerminationPriceSampleV1],
    policy: &TerminationReferencePricePolicyV1,
) -> Result<Price, SettlementError> {
    if samples.is_empty() {
        return Err(SettlementError::new("median requires certified samples"));
    }
    let middle = samples.len() / 2;
    let value = if samples.len() % 2 == 1 {
        samples[middle].adjusted_value().raw()
    } else if policy.median_rule == TerminationMedianRuleV1::LowerCenter {
        let previous = middle
            .checked_sub(1)
            .ok_or_else(|| SettlementError::new("median lower-center index underflow"))?;
        samples[previous].adjusted_value().raw()
    } else {
        let previous = middle
            .checked_sub(1)
            .ok_or_else(|| SettlementError::new("median average-center index underflow"))?;
        let left = samples[previous].adjusted_value().raw();
        let right = samples[middle].adjusted_value().raw();
        let sum = left
            .checked_add(right)
            .ok_or_else(|| SettlementError::new("median center sum overflow"))?;
        sum.checked_add(1)
            .ok_or_else(|| SettlementError::new("median rounding overflow"))?
            / 2
    };
    let quantum = policy.price_quantum.raw();
    let mut quotient = value
        .checked_div(quantum)
        .ok_or_else(|| SettlementError::new("price quantization division failed"))?;
    let remainder = value
        .checked_rem(quantum)
        .ok_or_else(|| SettlementError::new("price quantization remainder failed"))?;
    let doubled = remainder
        .checked_mul(2)
        .ok_or_else(|| SettlementError::new("price quantization overflow"))?;
    if doubled >= quantum {
        quotient = quotient
            .checked_add(1)
            .ok_or_else(|| SettlementError::new("price quantization overflow"))?;
    }
    let raw = quotient
        .checked_mul(quantum)
        .ok_or_else(|| SettlementError::new("price quantization overflow"))?;
    Price::from_raw(raw).map_err(|failure| SettlementError::new(failure.to_string()))
}

pub(crate) fn reference_basis(
    samples: &[TerminationPriceSampleV1],
    cutoff_day: u64,
) -> TerminationReferenceBasisV1 {
    if samples.iter().any(|sample| sample.game_day() > cutoff_day) {
        TerminationReferenceBasisV1::PostCutoffDeferredMedian
    } else {
        TerminationReferenceBasisV1::ObservedWindow
    }
}

pub(crate) fn sample_window_hash(
    samples: &[TerminationPriceSampleV1],
    collection_end_game_day: u64,
    policy: &TerminationReferencePricePolicyV1,
) -> Result<String, SettlementError> {
    if collection_end_game_day > i64::MAX as u64 {
        return Err(SettlementError::new(
            "collection_end_game_day exceeds signed 64-bit range",
        ));
    }
    let mut writer = writer(SAMPLE_WINDOW_HASH_DOMAIN)?;
    text(&mut writer, &samples.len().to_string())?;
    for sample in samples {
        text(&mut writer, sample.snapshot_id())?;
        text(&mut writer, &sample.game_day().to_string())?;
        text(&mut writer, &sample.raw_value().raw().to_string())?;
        text(&mut writer, &sample.adjusted_value().raw().to_string())?;
        text(&mut writer, &sample.effective_weight().ppm().to_string())?;
        text(&mut writer, sample.source_hash())?;
        text(&mut writer, sample.certification_status().persisted_name())?;
    }
    text(&mut writer, &collection_end_game_day.to_string())?;
    text(&mut writer, policy.policy_hash())?;
    text(&mut writer, &policy.policy_version.to_string())?;
    text(&mut writer, &policy.algorithm_version)?;
    text(&mut writer, "NONE")?;
    text(&mut writer, &policy.target_window_days.to_string())?;
    text(&mut writer, &policy.minimum_certified_days.to_string())?;
    text(
        &mut writer,
        &super::TERMINATION_PRICE_RECORD_ENCODING_VERSION.to_string(),
    )?;
    Ok(writer.finish_hex())
}

/// 重新计算已提交样本窗口的规范哈希。
pub fn sample_window_hash_v1(
    samples: &[TerminationPriceSampleV1],
    collection_end_game_day: u64,
    policy: &TerminationReferencePricePolicyV1,
) -> Result<String, SettlementError> {
    sample_window_hash(samples, collection_end_game_day, policy)
}

/// 校验标识文本并重新计算精确候选键。
#[allow(clippy::too_many_arguments)]
pub fn exact_candidate_key_v1(
    record_series_id: &str,
    collection_end_game_day: u64,
    sample_window_hash: &str,
    policy_hash: &str,
    policy_version: u32,
    algorithm_version: &str,
) -> Result<String, SettlementError> {
    if collection_end_game_day > i64::MAX as u64
        || policy_version == 0
        || policy_version > i32::MAX as u32
    {
        return Err(SettlementError::new(
            "termination exact candidate day or policy version is invalid",
        ));
    }
    let record_series_id =
        require_identifier(record_series_id.to_owned(), "record_series_id", 160)?;
    let sample_window_hash = require_hash(sample_window_hash.to_owned(), "sample_window_hash")?;
    let policy_hash = require_hash(policy_hash.to_owned(), "policy_hash")?;
    let algorithm_version =
        require_identifier(algorithm_version.to_owned(), "algorithm_version", 64)?;
    exact_candidate_key(
        &record_series_id,
        collection_end_game_day,
        &sample_window_hash,
        &policy_hash,
        policy_version,
        &algorithm_version,
    )
}

pub(crate) fn price_series_id(
    request: &TerminationPriceRequestV1,
    policy: &TerminationReferencePricePolicyV1,
) -> Result<String, SettlementError> {
    derived_id(
        "termination-price-series",
        &format!(
            "{}|{}|{}|{}|{}",
            request.instrument_id,
            request.termination_event_id,
            request.game_day,
            policy.policy_id,
            policy.policy_version
        ),
    )
}

pub(crate) fn writer(domain: &str) -> Result<CanonicalWriter, SettlementError> {
    CanonicalWriter::new(domain)
        .map_err(|failure| SettlementError::new(format!("settlement hash failed: {failure}")))
}

pub(crate) fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), SettlementError> {
    writer
        .text(value)
        .map_err(|failure| SettlementError::new(format!("settlement hash failed: {failure}")))
}

pub(crate) fn require_identifier(
    value: String,
    label: &str,
    maximum_length: usize,
) -> Result<String, SettlementError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(SettlementError::new(format!(
            "{label} must contain visible ASCII without spaces and within length limits"
        )));
    }
    Ok(value)
}

pub(crate) fn require_hash(value: String, label: &str) -> Result<String, SettlementError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(SettlementError::new(format!(
            "{label} must contain 64 lower-case hexadecimal digits"
        )));
    }
    Ok(value)
}
