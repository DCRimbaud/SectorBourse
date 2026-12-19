//! 终止引用价格记录、官方收盘样本和中位数认证证据。
//!
//! 记录绑定公司、标的、generation、交易窗口、样本来源、认证状态、保守中位数选择和规范哈希。
//! 历史缺口、样本过期、来源不可用或窗口不闭合时必须保留明确 deferred 原因，不能生成可结算价格。
//!
//! 本模块只拥有价格证据，不执行退市、不下达成交、不写 StateStore，也不访问实时游戏市场。
//! 所有排序、舍入和新鲜度边界必须由跨语言共享 fixture 固定。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use sxb_canonical::CanonicalWriter;
use sxb_types::{Price, RatePpm};

use super::{SettlementError, TerminationKindV1};

/// 规范编码版本使用由 termination-price 记录。
pub const TERMINATION_PRICE_RECORD_ENCODING_VERSION: u32 = 1;

/// MVP 终止引用价格支持的稳定价值来源。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationValueKindV1 {
    /// official 已提交 end-的-日关闭。
    OfficialClose,
}

impl TerminationValueKindV1 {
    pub(crate) const fn persisted_name(self) -> &'static str {
        match self {
            Self::OfficialClose => "OFFICIAL_CLOSE",
        }
    }
}

/// 稳定 median selection rule 用于已认证 closing samples。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationMedianRuleV1 {
    /// Select lower center 值用于 even 样本数量。
    LowerCenter,
    /// Average 两个 center 值用于 even 样本数量。
    AverageCenter,
}

impl TerminationMedianRuleV1 {
    pub(crate) const fn persisted_name(self) -> &'static str {
        match self {
            Self::LowerCenter => "LOWER_CENTER",
            Self::AverageCenter => "AVERAGE_CENTER",
        }
    }
}

/// 稳定 source-window 分类用于已认证终止价格。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationReferenceBasisV1 {
    /// 每个已选样本都必须在该定价截止日或之前观察。
    ObservedWindow,
    /// 至少一个已选样本认证后的截止日。
    PostCutoffDeferredMedian,
}

impl TerminationReferenceBasisV1 {
    pub(crate) const fn persisted_name(self) -> &'static str {
        match self {
            Self::ObservedWindow => "OBSERVED_WINDOW",
            Self::PostCutoffDeferredMedian => "POST_CUTOFF_DEFERRED_MEDIAN",
        }
    }
}

/// 已提交终止引用价格的发布状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationPriceStatusV1 {
    /// 记录 carries consumable 已认证 median。
    Certified,
    /// 该记录是不可变证据，结算必须继续保持延期。
    Deferred,
}

impl TerminationPriceStatusV1 {
    pub(crate) const fn persisted_name(self) -> &'static str {
        match self {
            Self::Certified => "CERTIFIED",
            Self::Deferred => "DEFERRED",
        }
    }
}

/// 稳定 certification 状态的一个 closing-price 样本。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationPriceSampleStatusV1 {
    /// 样本 came 从已提交已认证 official 关闭。
    Certified,
}

impl TerminationPriceSampleStatusV1 {
    pub(crate) const fn persisted_name(self) -> &'static str {
        match self {
            Self::Certified => "CERTIFIED",
        }
    }
}

/// 稳定 reasons 用于 termination-price 评估且持久化。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationPriceReasonCodeV1 {
    /// 已选择窗口 produced 已认证引用价格。
    Certified,
    /// 策略或请求违反契约不变量。
    InvalidRequest,
    /// 已提交 closing-price 历史来源可能不 provide 有效结果。
    HistoryUnavailable,
    /// 历史曾 incomplete。
    HistoryPartial,
    /// 历史 contained gap。
    HistoryGapped,
    /// 最新已认证样本曾 too old。
    HistoryStale,
    /// Fewer 比 minimum 编号的已认证 samples 曾可用。
    SampleInsufficient,
    /// 最新已选择样本 exceeded freshness 栅栏。
    SampleStale,
    /// 相同精确候选此前已以不同证据保存。
    Conflict,
    /// 持久化记录失败规范哈希 verification。
    HashMismatch,
}

impl TerminationPriceReasonCodeV1 {
    pub(crate) const fn persisted_name(self) -> &'static str {
        match self {
            Self::Certified => "CERTIFIED",
            Self::InvalidRequest => "INVALID_REQUEST",
            Self::HistoryUnavailable => "HISTORY_UNAVAILABLE",
            Self::HistoryPartial => "HISTORY_PARTIAL",
            Self::HistoryGapped => "HISTORY_GAPPED",
            Self::HistoryStale => "HISTORY_STALE",
            Self::SampleInsufficient => "SAMPLE_INSUFFICIENT",
            Self::SampleStale => "SAMPLE_STALE",
            Self::Conflict => "CONFLICT",
            Self::HashMismatch => "HASH_MISMATCH",
        }
    }
}

/// 一个已认证样本已选择到 终止-价格记录。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationPriceSampleV1 {
    snapshot_id: String,
    game_day: u64,
    raw_value: Price,
    adjusted_value: Price,
    effective_weight: RatePpm,
    source_hash: String,
    certification_status: TerminationPriceSampleStatusV1,
}

impl TerminationPriceSampleV1 {
    /// 创建一个已认证样本。
    ///
    /// # 错误
    ///
    /// 出错时返回错误当快照 id 或来源哈希是无效。
    pub fn new(
        snapshot_id: String,
        game_day: u64,
        raw_value: Price,
        adjusted_value: Price,
        effective_weight: RatePpm,
        source_hash: String,
        certification_status: TerminationPriceSampleStatusV1,
    ) -> Result<Self, SettlementError> {
        Ok(Self {
            snapshot_id: require_identifier(snapshot_id, "snapshot_id", 160)?,
            game_day,
            raw_value,
            adjusted_value,
            effective_weight,
            source_hash: require_hash(source_hash, "source_hash")?,
            certification_status,
        })
    }

    /// 返回来源快照身份。
    #[must_use]
    pub fn snapshot_id(&self) -> &str {
        &self.snapshot_id
    }

    /// 返回来源游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回 raw official 关闭。
    #[must_use]
    pub const fn raw_value(&self) -> Price {
        self.raw_value
    }

    /// 返回 adjusted official 关闭。
    #[must_use]
    pub const fn adjusted_value(&self) -> Price {
        self.adjusted_value
    }

    /// 返回已认证 effective weight。
    #[must_use]
    pub const fn effective_weight(&self) -> RatePpm {
        self.effective_weight
    }

    /// 返回来源证据哈希。
    #[must_use]
    pub fn source_hash(&self) -> &str {
        &self.source_hash
    }

    /// 返回已认证样本状态。
    #[must_use]
    pub const fn certification_status(&self) -> TerminationPriceSampleStatusV1 {
        self.certification_status
    }
}

/// 不可变仅追加 NPC 终止引用-价格记录。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationPriceRecordV1 {
    record_schema_version: u32,
    canonical_encoding_version: u32,
    record_series_id: String,
    record_version: u32,
    record_id: String,
    idempotency_key: String,
    instrument_id: String,
    termination_event_id: String,
    termination_kind: TerminationKindV1,
    value_kind: TerminationValueKindV1,
    game_day: u64,
    collection_end_game_day: u64,
    target_window_days: u32,
    minimum_certified_days: u32,
    max_latest_snapshot_age_days: u32,
    max_deferred_collection_days: u32,
    price_quantum: Price,
    policy_id: String,
    policy_version: u32,
    policy_hash: String,
    algorithm_version: String,
    median_rule: TerminationMedianRuleV1,
    selected_samples: Vec<TerminationPriceSampleV1>,
    sample_window_hash: String,
    certified_median: Option<Price>,
    reference_basis: Option<TerminationReferenceBasisV1>,
    state_generation: u64,
    status: TerminationPriceStatusV1,
    reason_code: TerminationPriceReasonCodeV1,
    supersedes_record_id: Option<String>,
    created_tick: u64,
    certified_tick: Option<u64>,
    record_hash: String,
}

impl TerminationPriceRecordV1 {
    /// 创建一个完整地已校验终止-价格记录。
    ///
    /// # 错误
    ///
    /// 出错时返回错误当 identifiers, ranges, 样本 ordering, 状态载荷, 或哈希字段
    /// 违反冻结契约。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        record_series_id: String,
        record_version: u32,
        record_id: String,
        idempotency_key: String,
        instrument_id: String,
        termination_event_id: String,
        termination_kind: TerminationKindV1,
        value_kind: TerminationValueKindV1,
        game_day: u64,
        collection_end_game_day: u64,
        target_window_days: u32,
        minimum_certified_days: u32,
        max_latest_snapshot_age_days: u32,
        max_deferred_collection_days: u32,
        price_quantum: Price,
        policy_id: String,
        policy_version: u32,
        policy_hash: String,
        algorithm_version: String,
        median_rule: TerminationMedianRuleV1,
        selected_samples: Vec<TerminationPriceSampleV1>,
        sample_window_hash: String,
        certified_median: Option<Price>,
        reference_basis: Option<TerminationReferenceBasisV1>,
        state_generation: u64,
        status: TerminationPriceStatusV1,
        reason_code: TerminationPriceReasonCodeV1,
        supersedes_record_id: Option<String>,
        created_tick: u64,
        certified_tick: Option<u64>,
    ) -> Result<Self, SettlementError> {
        if record_version == 0 {
            return Err(SettlementError::new("record_version must be positive"));
        }
        if termination_kind != TerminationKindV1::StockDelist
            || value_kind != TerminationValueKindV1::OfficialClose
        {
            return Err(SettlementError::new(
                "MVP termination price records support stock official closes",
            ));
        }
        if collection_end_game_day < game_day
            || target_window_days == 0
            || minimum_certified_days == 0
            || minimum_certified_days > target_window_days
            || policy_version == 0
        {
            return Err(SettlementError::new(
                "price-record date, window, or policy version is invalid",
            ));
        }
        let mut samples = selected_samples;
        if samples.len()
            > usize::try_from(target_window_days)
                .map_err(|_| SettlementError::new("target_window_days does not fit the platform"))?
        {
            return Err(SettlementError::new(
                "selected sample count exceeds the target window",
            ));
        }
        samples.sort_by(|left, right| {
            left.game_day
                .cmp(&right.game_day)
                .then_with(|| left.snapshot_id.cmp(&right.snapshot_id))
        });
        for pair in samples.windows(2) {
            if pair[0].game_day == pair[1].game_day {
                return Err(SettlementError::new(
                    "selected samples contain duplicate game days",
                ));
            }
        }
        if status == TerminationPriceStatusV1::Certified {
            if certified_median.is_none()
                || reference_basis.is_none()
                || certified_tick.is_none()
                || samples.len()
                    < usize::try_from(minimum_certified_days).map_err(|_| {
                        SettlementError::new("minimum_certified_days does not fit the platform")
                    })?
            {
                return Err(SettlementError::new(
                    "certified record payload is incomplete",
                ));
            }
        } else if certified_median.is_some()
            || reference_basis.is_some()
            || certified_tick.is_some()
        {
            return Err(SettlementError::new(
                "deferred record must not carry a certified value",
            ));
        }
        let supersedes_record_id = supersedes_record_id
            .map(|value| require_identifier(value, "supersedes_record_id", 160))
            .transpose()?;
        if (record_version == 1) != supersedes_record_id.is_none() {
            return Err(SettlementError::new(
                "only later record versions may supersede a record",
            ));
        }
        let mut record = Self {
            record_schema_version: 1,
            canonical_encoding_version: TERMINATION_PRICE_RECORD_ENCODING_VERSION,
            record_series_id: require_identifier(record_series_id, "record_series_id", 160)?,
            record_version,
            record_id: require_identifier(record_id, "record_id", 160)?,
            idempotency_key: require_identifier(idempotency_key, "idempotency_key", 256)?,
            instrument_id: require_identifier(instrument_id, "instrument_id", 128)?,
            termination_event_id: require_identifier(
                termination_event_id,
                "termination_event_id",
                160,
            )?,
            termination_kind,
            value_kind,
            game_day,
            collection_end_game_day,
            target_window_days,
            minimum_certified_days,
            max_latest_snapshot_age_days,
            max_deferred_collection_days,
            price_quantum,
            policy_id: require_identifier(policy_id, "policy_id", 128)?,
            policy_version,
            policy_hash: require_hash(policy_hash, "policy_hash")?,
            algorithm_version: require_identifier(algorithm_version, "algorithm_version", 64)?,
            median_rule,
            selected_samples: samples,
            sample_window_hash: require_hash(sample_window_hash, "sample_window_hash")?,
            certified_median,
            reference_basis,
            state_generation,
            status,
            reason_code,
            supersedes_record_id,
            created_tick,
            certified_tick,
            record_hash: String::new(),
        };
        record.record_hash = record.compute_hash()?;
        Ok(record)
    }

    /// 重新计算规范记录哈希从 全部持久化字段。
    pub fn recompute_hash(&self) -> Result<String, SettlementError> {
        self.compute_hash()
    }

    /// 返回记录 schema 版本。
    #[must_use]
    pub const fn record_schema_version(&self) -> u32 {
        self.record_schema_version
    }

    /// 返回规范编码版本。
    #[must_use]
    pub const fn canonical_encoding_version(&self) -> u32 {
        self.canonical_encoding_version
    }

    /// 返回稳定 record-series 身份。
    #[must_use]
    pub fn record_series_id(&self) -> &str {
        &self.record_series_id
    }

    /// 返回 series-local 记录版本。
    #[must_use]
    pub const fn record_version(&self) -> u32 {
        self.record_version
    }

    /// 返回稳定记录身份。
    #[must_use]
    pub fn record_id(&self) -> &str {
        &self.record_id
    }

    /// 返回稳定 series-version 幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回绑定标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回绑定终止事件身份。
    #[must_use]
    pub fn termination_event_id(&self) -> &str {
        &self.termination_event_id
    }

    /// 返回绑定终止种类。
    #[must_use]
    pub const fn termination_kind(&self) -> TerminationKindV1 {
        self.termination_kind
    }

    /// 返回绑定值 种类。
    #[must_use]
    pub const fn value_kind(&self) -> TerminationValueKindV1 {
        self.value_kind
    }

    /// 返回定价截止游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回最终样本 collection 游戏日。
    #[must_use]
    pub const fn collection_end_game_day(&self) -> u64 {
        self.collection_end_game_day
    }

    /// 返回目标样本数量。
    #[must_use]
    pub const fn target_window_days(&self) -> u32 {
        self.target_window_days
    }

    /// 返回 minimum 已认证样本数量。
    #[must_use]
    pub const fn minimum_certified_days(&self) -> u32 {
        self.minimum_certified_days
    }

    /// 返回 latest-sample freshness 上限。
    #[must_use]
    pub const fn max_latest_snapshot_age_days(&self) -> u32 {
        self.max_latest_snapshot_age_days
    }

    /// 返回 deferred collection 上限。
    #[must_use]
    pub const fn max_deferred_collection_days(&self) -> u32 {
        self.max_deferred_collection_days
    }

    /// 返回正价格 quantum。
    #[must_use]
    pub const fn price_quantum(&self) -> Price {
        self.price_quantum
    }

    /// 返回定价策略身份。
    #[must_use]
    pub fn policy_id(&self) -> &str {
        &self.policy_id
    }

    /// 返回定价策略版本。
    #[must_use]
    pub const fn policy_version(&self) -> u32 {
        self.policy_version
    }

    /// 返回规范策略哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }

    /// 返回稳定定价 algorithm 版本。
    #[must_use]
    pub fn algorithm_version(&self) -> &str {
        &self.algorithm_version
    }

    /// 返回确定性 median rule。
    #[must_use]
    pub const fn median_rule(&self) -> TerminationMedianRuleV1 {
        self.median_rule
    }

    /// 返回已认证已选择 samples 在规范顺序。
    #[must_use]
    pub fn selected_samples(&self) -> &[TerminationPriceSampleV1] {
        &self.selected_samples
    }

    /// 返回规范 sample-window 哈希。
    #[must_use]
    pub fn sample_window_hash(&self) -> &str {
        &self.sample_window_hash
    }

    /// 返回已认证 median 当存在。
    #[must_use]
    pub const fn certified_median(&self) -> Option<Price> {
        self.certified_median
    }

    /// 返回已认证 reference-window 基准当存在。
    #[must_use]
    pub const fn reference_basis(&self) -> Option<TerminationReferenceBasisV1> {
        self.reference_basis
    }

    /// 返回 historical 来源代。
    #[must_use]
    pub const fn state_generation(&self) -> u64 {
        self.state_generation
    }

    /// 返回发布状态。
    #[must_use]
    pub const fn status(&self) -> TerminationPriceStatusV1 {
        self.status
    }

    /// 返回稳定评估原因。
    #[must_use]
    pub const fn reason_code(&self) -> TerminationPriceReasonCodeV1 {
        self.reason_code
    }

    /// 返回先前记录身份当 存在。
    #[must_use]
    pub fn supersedes_record_id(&self) -> Option<&str> {
        self.supersedes_record_id.as_deref()
    }

    /// 返回创建 tick。
    #[must_use]
    pub const fn created_tick(&self) -> u64 {
        self.created_tick
    }

    /// 返回已认证 tick 当存在。
    #[must_use]
    pub const fn certified_tick(&self) -> Option<u64> {
        self.certified_tick
    }

    /// 返回规范记录哈希。
    #[must_use]
    pub fn record_hash(&self) -> &str {
        &self.record_hash
    }

    fn compute_hash(&self) -> Result<String, SettlementError> {
        let mut writer = CanonicalWriter::new("sector_bourse.termination-price-record/v2")
            .map_err(|failure| SettlementError::new(failure.to_string()))?;
        let text = |writer: &mut CanonicalWriter, value: &str| {
            writer
                .text(value)
                .map_err(|failure| SettlementError::new(failure.to_string()))
        };
        text(&mut writer, &self.record_schema_version.to_string())?;
        text(&mut writer, &self.canonical_encoding_version.to_string())?;
        text(&mut writer, &self.record_series_id)?;
        text(&mut writer, &self.record_version.to_string())?;
        text(&mut writer, &self.record_id)?;
        text(&mut writer, &self.idempotency_key)?;
        text(&mut writer, &self.instrument_id)?;
        text(&mut writer, &self.termination_event_id)?;
        text(&mut writer, self.termination_kind.persisted_name())?;
        text(&mut writer, self.value_kind.persisted_name())?;
        text(&mut writer, &self.game_day.to_string())?;
        text(&mut writer, &self.collection_end_game_day.to_string())?;
        text(&mut writer, &self.target_window_days.to_string())?;
        text(&mut writer, &self.minimum_certified_days.to_string())?;
        text(&mut writer, &self.max_latest_snapshot_age_days.to_string())?;
        text(&mut writer, &self.max_deferred_collection_days.to_string())?;
        text(&mut writer, &self.price_quantum.raw().to_string())?;
        text(&mut writer, &self.policy_id)?;
        text(&mut writer, &self.policy_version.to_string())?;
        text(&mut writer, &self.policy_hash)?;
        text(&mut writer, &self.algorithm_version)?;
        text(&mut writer, self.median_rule.persisted_name())?;
        text(&mut writer, &self.selected_samples.len().to_string())?;
        for sample in &self.selected_samples {
            text(&mut writer, &sample.snapshot_id)?;
            text(&mut writer, &sample.game_day.to_string())?;
            text(&mut writer, &sample.raw_value.raw().to_string())?;
            text(&mut writer, &sample.adjusted_value.raw().to_string())?;
            text(&mut writer, &sample.effective_weight.ppm().to_string())?;
            text(&mut writer, &sample.source_hash)?;
            text(&mut writer, sample.certification_status.persisted_name())?;
        }
        text(&mut writer, &self.sample_window_hash)?;
        text(
            &mut writer,
            &self
                .certified_median
                .map_or_else(|| "none".to_owned(), |price| price.raw().to_string()),
        )?;
        text(
            &mut writer,
            self.reference_basis
                .map_or("none", TerminationReferenceBasisV1::persisted_name),
        )?;
        text(&mut writer, &self.state_generation.to_string())?;
        text(&mut writer, self.status.persisted_name())?;
        text(&mut writer, self.reason_code.persisted_name())?;
        text(
            &mut writer,
            self.supersedes_record_id.as_deref().unwrap_or("none"),
        )?;
        text(&mut writer, &self.created_tick.to_string())?;
        text(
            &mut writer,
            &self
                .certified_tick
                .map_or_else(|| "none".to_owned(), |tick| tick.to_string()),
        )?;
        Ok(writer.finish_hex())
    }
}

fn require_identifier(
    value: String,
    label: &str,
    maximum_length: usize,
) -> Result<String, SettlementError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(SettlementError::new(format!(
            "{label} must be visible ASCII without spaces and within length limits"
        )));
    }
    Ok(value)
}

fn require_hash(value: String, label: &str) -> Result<String, SettlementError> {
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

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::BTreeMap;

    const VALUES: &str =
        include_str!("../../../fixtures/settlement/termination-price-record-v1.properties");

    #[test]
    fn deferred_price_record_matches_java_hash_fixture() -> Result<(), Box<dyn std::error::Error>> {
        let values = parse_values(VALUES);
        let record = fixture_record(&values)?;
        let expected = required(&values, "RecordHash")?;
        assert_eq!(record.record_hash(), expected);
        assert_eq!(record.recompute_hash()?, expected);
        assert_eq!(record.selected_samples().len(), 1);
        assert_eq!(record.termination_kind(), TerminationKindV1::StockDelist);
        assert_eq!(record.value_kind(), TerminationValueKindV1::OfficialClose);
        assert_eq!(record.status(), TerminationPriceStatusV1::Deferred);
        assert_eq!(
            record.reason_code(),
            TerminationPriceReasonCodeV1::SampleInsufficient
        );
        assert_eq!(record.certified_median(), None);
        assert_eq!(record.reference_basis(), None);
        assert_eq!(record.certified_tick(), None);
        Ok(())
    }

    #[test]
    fn certified_payload_and_window_validation_are_fail_closed(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let values = parse_values(VALUES);
        let record = fixture_record(&values)?;
        let sample = record
            .selected_samples()
            .first()
            .cloned()
            .ok_or("fixture sample missing")?;
        let certified = TerminationPriceRecordV1::new(
            record.record_series_id().to_owned(),
            1,
            record.record_id().to_owned(),
            record.idempotency_key().to_owned(),
            record.instrument_id().to_owned(),
            record.termination_event_id().to_owned(),
            TerminationKindV1::StockDelist,
            TerminationValueKindV1::OfficialClose,
            record.game_day(),
            record.collection_end_game_day(),
            record.target_window_days(),
            record.minimum_certified_days(),
            record.max_latest_snapshot_age_days(),
            record.max_deferred_collection_days(),
            record.price_quantum(),
            record.policy_id().to_owned(),
            record.policy_version(),
            record.policy_hash().to_owned(),
            record.algorithm_version().to_owned(),
            record.median_rule(),
            vec![sample],
            record.sample_window_hash().to_owned(),
            Some(Price::from_raw(100_000)?),
            Some(TerminationReferenceBasisV1::ObservedWindow),
            record.state_generation(),
            TerminationPriceStatusV1::Certified,
            TerminationPriceReasonCodeV1::Certified,
            None,
            record.created_tick(),
            Some(200),
        )?;
        assert_eq!(certified.status(), TerminationPriceStatusV1::Certified);
        assert_eq!(certified.certified_median().map(Price::raw), Some(100_000));
        assert_eq!(certified.certified_tick(), Some(200));

        let invalid = TerminationPriceRecordV1::new(
            record.record_series_id().to_owned(),
            1,
            record.record_id().to_owned(),
            record.idempotency_key().to_owned(),
            record.instrument_id().to_owned(),
            record.termination_event_id().to_owned(),
            TerminationKindV1::StockDelist,
            TerminationValueKindV1::OfficialClose,
            record.game_day(),
            record.collection_end_game_day(),
            record.target_window_days(),
            record.minimum_certified_days(),
            record.max_latest_snapshot_age_days(),
            record.max_deferred_collection_days(),
            record.price_quantum(),
            record.policy_id().to_owned(),
            record.policy_version(),
            record.policy_hash().to_owned(),
            record.algorithm_version().to_owned(),
            record.median_rule(),
            record.selected_samples().to_vec(),
            record.sample_window_hash().to_owned(),
            None,
            Some(TerminationReferenceBasisV1::ObservedWindow),
            record.state_generation(),
            TerminationPriceStatusV1::Deferred,
            TerminationPriceReasonCodeV1::SampleInsufficient,
            None,
            record.created_tick(),
            None,
        );
        assert!(invalid.is_err());
        Ok(())
    }

    fn fixture_record(
        values: &BTreeMap<String, String>,
    ) -> Result<TerminationPriceRecordV1, Box<dyn std::error::Error>> {
        let sample = TerminationPriceSampleV1::new(
            required(values, "SampleSnapshotId")?.to_owned(),
            required(values, "SampleGameDay")?.parse()?,
            Price::from_raw(required(values, "SampleRawValue")?.parse()?)?,
            Price::from_raw(required(values, "SampleAdjustedValue")?.parse()?)?,
            RatePpm::from_unit_interval(required(values, "SampleEffectiveWeightPpm")?.parse()?)?,
            required(values, "SampleSourceHash")?.to_owned(),
            TerminationPriceSampleStatusV1::Certified,
        )?;
        Ok(TerminationPriceRecordV1::new(
            required(values, "RecordSeriesId")?.to_owned(),
            required(values, "RecordVersion")?.parse()?,
            required(values, "RecordId")?.to_owned(),
            required(values, "IdempotencyKey")?.to_owned(),
            required(values, "InstrumentId")?.to_owned(),
            required(values, "TerminationEventId")?.to_owned(),
            TerminationKindV1::StockDelist,
            TerminationValueKindV1::OfficialClose,
            required(values, "GameDay")?.parse()?,
            required(values, "CollectionEndGameDay")?.parse()?,
            required(values, "TargetWindowDays")?.parse()?,
            required(values, "MinimumCertifiedDays")?.parse()?,
            required(values, "MaxLatestSnapshotAgeDays")?.parse()?,
            required(values, "MaxDeferredCollectionDays")?.parse()?,
            Price::from_raw(required(values, "PriceQuantumRaw")?.parse()?)?,
            required(values, "PolicyId")?.to_owned(),
            required(values, "PolicyVersion")?.parse()?,
            required(values, "PolicyHash")?.to_owned(),
            required(values, "AlgorithmVersion")?.to_owned(),
            TerminationMedianRuleV1::LowerCenter,
            vec![sample],
            required(values, "SampleWindowHash")?.to_owned(),
            None,
            None,
            required(values, "StateGeneration")?.parse()?,
            TerminationPriceStatusV1::Deferred,
            TerminationPriceReasonCodeV1::SampleInsufficient,
            None,
            required(values, "CreatedTick")?.parse()?,
            None,
        )?)
    }

    fn parse_values(source: &str) -> BTreeMap<String, String> {
        source
            .lines()
            .filter_map(|line| line.split_once('='))
            .map(|(key, value)| (key.to_owned(), value.to_owned()))
            .collect()
    }

    fn required<'a>(
        values: &'a BTreeMap<String, String>,
        key: &str,
    ) -> Result<&'a str, Box<dyn std::error::Error>> {
        values
            .get(key)
            .map(String::as_str)
            .ok_or_else(|| format!("missing fixture key: {key}").into())
    }
}
