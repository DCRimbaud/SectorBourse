//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/equity_valuation.rs
//! Crate：sxb-application
//!
//! 职责：
//!   根据公司收入、维护、停产、资产负债表、股本与相对市盈率证据，生成确定性的股权估值组件、聚合区间、质量与就绪状态。
//!
//! 边界与不变量：
//!   只接受不可变输入并使用整数定点算术；缺失证据保持不可用并记录原因，绝不以零替代。候选、组件和批次按稳定顺序排序并计算规范 SHA-256。
//!
//! 失败语义：
//!   非法输入、重复方法或标的、策略不一致与规范编码长度溢出显式失败；受检算术失败只降级受影响估值方法。
//!
//! 已知风险：
//!   规范哈希字段顺序、领域标签和舍入规则改变会破坏跨语言审计一致性；bootstrap lifecycle 仅作为冷启动派生证据，不能冒充已提交生命周期。
//!
//! 最近修改：2026-12-19 22:55:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::economy_company_projection::{EconomyCompanyProjectionV1, EconomyMetricAggregateV1};
use sha2::{Digest, Sha256};
use std::cmp::Ordering;
use std::collections::BTreeSet;
use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_corporate::{
    CompanyLifecycleStateV1, HistoryMaturity, InstrumentLifecycle, MarketExistence,
    ObservationQuality, OwnershipReview,
};
use sxb_market::{InstrumentKind, InstrumentStatus};
use sxb_types::{Price, RatePpm, MAX_PRICE_RAW, RATE_PPM_UNIT_DENOMINATOR};

/// 当前股权估值 schema 版本。
pub const EQUITY_VALUATION_SCHEMA_VERSION: u32 = 1;
/// 当前股权估值规范编码版本。
pub const EQUITY_VALUATION_CANONICAL_ENCODING_VERSION: u32 = 1;

const NPC_EQUITY_BOOTSTRAP_VALUATION_EVIDENCE_DOMAIN_V1: &str =
    "SECTOR_BOURSE_NPC_EQUITY_VALUATION_EVIDENCE_V1";
const NPC_EQUITY_BOOTSTRAP_DISRUPTION_EVIDENCE_DOMAIN_V1: &str =
    "SECTOR_BOURSE_INDUSTRY_DISRUPTION_EVIDENCE_V1";

const RATIO_DENOMINATOR: i128 = 1_000_000;
const POLICY_VERSION_MAXIMUM_CODE_UNITS: usize = 96;

const RELATIVE_INPUT_HASH_DOMAIN: &str = "SXB_RELATIVE_VALUATION_INPUT_V1";
const INPUT_HASH_DOMAIN: &str = "SXB_EQUITY_VALUATION_INPUT_V1";
const POLICY_HASH_DOMAIN: &str = "SXB_EQUITY_VALUATION_POLICY_V1";
const COMPONENT_HASH_DOMAIN: &str = "SXB_EQUITY_VALUATION_COMPONENT_V1";
const CANDIDATE_HASH_DOMAIN: &str = "SXB_EQUITY_VALUATION_CANDIDATE_V1";
const BATCH_HASH_DOMAIN: &str = "SXB_EQUITY_VALUATION_BATCH_V1";

/// 股权估值输入、策略或输出契约失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum EquityValuationErrorV1 {
    /// 输入字段为空、越界或跨字段关系无效。
    InvalidInput(&'static str),
    /// 候选组件包含重复估值方法。
    DuplicateValuationMethod,
    /// 批次包含重复金融工具身份。
    DuplicateInstrumentIdentity,
    /// 批次候选未共享同一策略哈希。
    MismatchedPolicy,
    /// 候选状态与区间、标价、质量或权重不闭合。
    InvalidCandidateState(&'static str),
    /// 规范文本 UTF-8 字节长度超出四字节大端前缀。
    CanonicalLengthOverflow,
}

impl EquityValuationErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput(_) => "SXB-EQUITY-VALUATION-INPUT",
            Self::DuplicateValuationMethod => "SXB-EQUITY-VALUATION-DUPLICATE-METHOD",
            Self::DuplicateInstrumentIdentity => "SXB-EQUITY-VALUATION-DUPLICATE-INSTRUMENT",
            Self::MismatchedPolicy => "SXB-EQUITY-VALUATION-POLICY-MISMATCH",
            Self::InvalidCandidateState(_) => "SXB-EQUITY-VALUATION-CANDIDATE-STATE",
            Self::CanonicalLengthOverflow => "SXB-EQUITY-VALUATION-CANONICAL-LENGTH",
        }
    }
}

impl Display for EquityValuationErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::InvalidInput(field) => write!(formatter, "invalid input: {field}"),
            Self::DuplicateValuationMethod => {
                formatter.write_str("candidate contains duplicate valuation method")
            }
            Self::DuplicateInstrumentIdentity => {
                formatter.write_str("batch contains duplicate instrument identity")
            }
            Self::MismatchedPolicy => formatter.write_str("batch candidates must share one policy"),
            Self::InvalidCandidateState(reason) => {
                write!(formatter, "invalid candidate state: {reason}")
            }
            Self::CanonicalLengthOverflow => {
                formatter.write_str("canonical text length exceeds u32")
            }
        }
    }
}

impl Error for EquityValuationErrorV1 {}

/// 估值方法类型，声明顺序决定组件稳定排序。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum ValuationMethodKindV1 {
    /// 按调整后的市现率倍数对年化经营现金流进行资本化。
    OperatingCashFlow,
    /// 按明确的市销率倍数对年化收入进行资本化。
    Revenue,
    /// 将正的净资产按政策倍数与流通股本折算为每股价值。
    BookValue,
}

impl ValuationMethodKindV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::OperatingCashFlow => "OPERATING_CASH_FLOW",
            Self::Revenue => "REVENUE",
            Self::BookValue => "BOOK_VALUE",
        }
    }
}

/// 股权估值候选的稳定就绪状态。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum ValuationCandidateStatusV1 {
    /// 可在下游流动性、点差与冲击规则下进入报价构建。
    QuoteCandidate,
    /// 估值可用，但生命周期或置信度阻止正常报价。
    MarkOnly,
    /// 无法形成可辩护的正估值。
    InsufficientData,
}

impl ValuationCandidateStatusV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::QuoteCandidate => "QUOTE_CANDIDATE",
            Self::MarkOnly => "MARK_ONLY",
            Self::InsufficientData => "INSUFFICIENT_DATA",
        }
    }
}

/// 估值数据质量分级。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum ValuationQualityV1 {
    /// 高置信度估值。
    High,
    /// 可用但存在降级维度。
    Medium,
    /// 证据稀疏或受限。
    Low,
    /// 无法形成正向候选。
    Insufficient,
}

impl ValuationQualityV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::High => "HIGH",
            Self::Medium => "MEDIUM",
            Self::Low => "LOW",
            Self::Insufficient => "INSUFFICIENT",
        }
    }
}

/// 候选对象的稳定机器可读解释码；声明顺序决定候选内排序。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum ValuationReasonCodeV1 {
    /// 正经营现金流已被估值。
    OperatingCashFlowAvailable,
    /// 至少缺少一条收入观测。
    IncomeCoveragePartial,
    /// 至少缺少一条维护费用观测。
    UpkeepCoveragePartial,
    /// 月至经营现金流为零或负值。
    OperatingCashFlowNonPositive,
    /// 完整收入已用于收入资本化。
    RevenueAvailable,
    /// 收入资本化所需收入不可用。
    RevenueUnavailable,
    /// 收入为零或负值。
    RevenueNonPositive,
    /// 正净资产已用于账面价值估值。
    BookValueAvailable,
    /// 可选资产负债表配对数据缺失。
    BalanceSheetUnavailable,
    /// 净资产为零或负值。
    BookValueNonPositive,
    /// 行业滚动市盈率已混入收益倍数。
    RelativeSectorApplied,
    /// 宽基指数滚动市盈率已混入收益倍数。
    RelativeIndexApplied,
    /// 相对估值证据未达到样本阈值。
    RelativeSampleInsufficient,
    /// 相对调整倍数已被策略范围夹紧。
    RelativeMultipleClamped,
    /// 公司当前未上市。
    LifecycleNotListed,
    /// 公司生命周期工具未激活。
    LifecycleInstrumentNotActive,
    /// 工具规格当前未激活。
    InstrumentSpecNotActive,
    /// 至少一个覆盖市场不存在。
    LifecycleMarketNotPresent,
    /// 公司观测质量不是有效状态。
    LifecycleObservationNotValid,
    /// 公司历史尚未成熟。
    LifecycleHistoryNotMature,
    /// 公司处于未解决股权审查中。
    LifecycleOwnershipReview,
    /// 公司存在活跃生命周期阻碍因素。
    LifecycleBlockersPresent,
    /// 完整中断证据报告正的中断持续时间。
    DisruptionPresent,
    /// 中断证据覆盖不完整。
    DisruptionCoveragePartial,
    /// 受检定点中间值溢出。
    FixedPointOverflow,
    /// 每股价值落在规范正价格范围之外。
    PriceOutOfRange,
    /// 没有任何已配置方法产出可用组件。
    NoUsableValuationMethod,
}

impl ValuationReasonCodeV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::OperatingCashFlowAvailable => "OPERATING_CASH_FLOW_AVAILABLE",
            Self::IncomeCoveragePartial => "INCOME_COVERAGE_PARTIAL",
            Self::UpkeepCoveragePartial => "UPKEEP_COVERAGE_PARTIAL",
            Self::OperatingCashFlowNonPositive => "OPERATING_CASH_FLOW_NON_POSITIVE",
            Self::RevenueAvailable => "REVENUE_AVAILABLE",
            Self::RevenueUnavailable => "REVENUE_UNAVAILABLE",
            Self::RevenueNonPositive => "REVENUE_NON_POSITIVE",
            Self::BookValueAvailable => "BOOK_VALUE_AVAILABLE",
            Self::BalanceSheetUnavailable => "BALANCE_SHEET_UNAVAILABLE",
            Self::BookValueNonPositive => "BOOK_VALUE_NON_POSITIVE",
            Self::RelativeSectorApplied => "RELATIVE_SECTOR_APPLIED",
            Self::RelativeIndexApplied => "RELATIVE_INDEX_APPLIED",
            Self::RelativeSampleInsufficient => "RELATIVE_SAMPLE_INSUFFICIENT",
            Self::RelativeMultipleClamped => "RELATIVE_MULTIPLE_CLAMPED",
            Self::LifecycleNotListed => "LIFECYCLE_NOT_LISTED",
            Self::LifecycleInstrumentNotActive => "LIFECYCLE_INSTRUMENT_NOT_ACTIVE",
            Self::InstrumentSpecNotActive => "INSTRUMENT_SPEC_NOT_ACTIVE",
            Self::LifecycleMarketNotPresent => "LIFECYCLE_MARKET_NOT_PRESENT",
            Self::LifecycleObservationNotValid => "LIFECYCLE_OBSERVATION_NOT_VALID",
            Self::LifecycleHistoryNotMature => "LIFECYCLE_HISTORY_NOT_MATURE",
            Self::LifecycleOwnershipReview => "LIFECYCLE_OWNERSHIP_REVIEW",
            Self::LifecycleBlockersPresent => "LIFECYCLE_BLOCKERS_PRESENT",
            Self::DisruptionPresent => "DISRUPTION_PRESENT",
            Self::DisruptionCoveragePartial => "DISRUPTION_COVERAGE_PARTIAL",
            Self::FixedPointOverflow => "FIXED_POINT_OVERFLOW",
            Self::PriceOutOfRange => "PRICE_OUT_OF_RANGE",
            Self::NoUsableValuationMethod => "NO_USABLE_VALUATION_METHOD",
        }
    }
}

/// 有序的正每股公允价值区间。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct FairValueRangeV1 {
    low: Price,
    base: Price,
    high: Price,
}

impl FairValueRangeV1 {
    /// 创建满足 `low <= base <= high` 的正区间。
    pub fn new(low: Price, base: Price, high: Price) -> Result<Self, EquityValuationErrorV1> {
        if low.raw() > base.raw() || base.raw() > high.raw() {
            return Err(EquityValuationErrorV1::InvalidInput("fairValueRange"));
        }
        Ok(Self { low, base, high })
    }

    /// 返回下界。
    #[must_use]
    pub const fn low(self) -> Price {
        self.low
    }

    /// 返回中心值。
    #[must_use]
    pub const fn base(self) -> Price {
        self.base
    }

    /// 返回上界。
    #[must_use]
    pub const fn high(self) -> Price {
        self.high
    }

    /// 判断价格是否位于闭区间内。
    #[must_use]
    pub fn contains(self, value: Price) -> bool {
        self.low.raw() <= value.raw() && value.raw() <= self.high.raw()
    }
}

/// 带覆盖计数的定点经济指标聚合输入。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct EquityValuationMetricV1 {
    known_sum_minor_units: i64,
    source_count: i32,
    present_source_count: i32,
}

impl EquityValuationMetricV1 {
    /// 创建经覆盖计数校验的指标聚合。
    pub fn new(
        known_sum_minor_units: i64,
        source_count: i32,
        present_source_count: i32,
    ) -> Result<Self, EquityValuationErrorV1> {
        if source_count < 0 {
            return Err(EquityValuationErrorV1::InvalidInput("sourceCount"));
        }
        if present_source_count < 0 || present_source_count > source_count {
            return Err(EquityValuationErrorV1::InvalidInput("presentSourceCount"));
        }
        Ok(Self {
            known_sum_minor_units,
            source_count,
            present_source_count,
        })
    }

    /// 返回所有存在观测的受检合计。
    #[must_use]
    pub const fn known_sum_minor_units(self) -> i64 {
        self.known_sum_minor_units
    }

    /// 返回来源总数。
    #[must_use]
    pub const fn source_count(self) -> i32 {
        self.source_count
    }

    /// 返回实际提供指标的来源数。
    #[must_use]
    pub const fn present_source_count(self) -> i32 {
        self.present_source_count
    }

    /// 判断是否覆盖全部来源。
    #[must_use]
    pub const fn is_complete(self) -> bool {
        self.present_source_count == self.source_count
    }
}

impl TryFrom<&EconomyMetricAggregateV1> for EquityValuationMetricV1 {
    type Error = EquityValuationErrorV1;

    fn try_from(value: &EconomyMetricAggregateV1) -> Result<Self, Self::Error> {
        Self::new(
            value.known_sum_minor_units,
            value.source_count,
            value.present_source_count,
        )
    }
}

/// 可选的行业与宽基指数滚动市盈率证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RelativeValuationInputV1 {
    sector_trailing_pe: Option<RatePpm>,
    sector_sample_count: i32,
    index_trailing_pe: Option<RatePpm>,
    index_sample_count: i32,
    relative_input_hash: String,
}

impl RelativeValuationInputV1 {
    /// 创建经缺失值与样本数一致性校验的相对估值证据。
    pub fn new(
        sector_trailing_pe: Option<RatePpm>,
        sector_sample_count: i32,
        index_trailing_pe: Option<RatePpm>,
        index_sample_count: i32,
    ) -> Result<Self, EquityValuationErrorV1> {
        validate_relative_evidence(sector_trailing_pe, sector_sample_count, "sectorTrailingPe")?;
        validate_relative_evidence(index_trailing_pe, index_sample_count, "indexTrailingPe")?;
        let relative_input_hash = compute_relative_input_hash(
            sector_trailing_pe,
            sector_sample_count,
            index_trailing_pe,
            index_sample_count,
        )?;
        Ok(Self {
            sector_trailing_pe,
            sector_sample_count,
            index_trailing_pe,
            index_sample_count,
            relative_input_hash,
        })
    }

    /// 返回可选行业滚动市盈率。
    #[must_use]
    pub const fn sector_trailing_pe(&self) -> Option<RatePpm> {
        self.sector_trailing_pe
    }

    /// 返回行业支持样本数。
    #[must_use]
    pub const fn sector_sample_count(&self) -> i32 {
        self.sector_sample_count
    }

    /// 返回可选宽基指数滚动市盈率。
    #[must_use]
    pub const fn index_trailing_pe(&self) -> Option<RatePpm> {
        self.index_trailing_pe
    }

    /// 返回宽基指数支持样本数。
    #[must_use]
    pub const fn index_sample_count(&self) -> i32 {
        self.index_sample_count
    }

    /// 返回相对证据规范哈希。
    #[must_use]
    pub fn relative_input_hash(&self) -> &str {
        &self.relative_input_hash
    }
}

fn validate_relative_evidence(
    multiple: Option<RatePpm>,
    sample_count: i32,
    field: &'static str,
) -> Result<(), EquityValuationErrorV1> {
    if let Some(value) = multiple {
        if value.ppm() <= 0 {
            return Err(EquityValuationErrorV1::InvalidInput(field));
        }
        if sample_count <= 0 {
            return Err(EquityValuationErrorV1::InvalidInput("relativeSampleCount"));
        }
    } else if sample_count != 0 {
        return Err(EquityValuationErrorV1::InvalidInput("relativeSampleCount"));
    }
    Ok(())
}

/// 经营现金流资本化策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct EquityValuationEarningsPolicyV1 {
    base_multiple: RatePpm,
    minimum_multiple: RatePpm,
    maximum_multiple: RatePpm,
    range_half_width: RatePpm,
    weight: RatePpm,
    annualization_months: i32,
}

impl EquityValuationEarningsPolicyV1 {
    /// 创建经倍数范围、区间宽度、权重和年化期数校验的策略。
    pub fn new(
        base_multiple: RatePpm,
        minimum_multiple: RatePpm,
        maximum_multiple: RatePpm,
        range_half_width: RatePpm,
        weight: RatePpm,
        annualization_months: i32,
    ) -> Result<Self, EquityValuationErrorV1> {
        require_unit_interval(range_half_width, "rangeHalfWidth")?;
        require_unit_interval(weight, "weight")?;
        if base_multiple.ppm() <= 0
            || minimum_multiple.ppm() <= 0
            || maximum_multiple.ppm() < minimum_multiple.ppm()
            || base_multiple.ppm() < minimum_multiple.ppm()
            || base_multiple.ppm() > maximum_multiple.ppm()
        {
            return Err(EquityValuationErrorV1::InvalidInput(
                "earningsMultipleRange",
            ));
        }
        if weight.ppm() <= 0 {
            return Err(EquityValuationErrorV1::InvalidInput("earningsWeight"));
        }
        if !(1..=120).contains(&annualization_months) {
            return Err(EquityValuationErrorV1::InvalidInput("annualizationMonths"));
        }
        Ok(Self {
            base_multiple,
            minimum_multiple,
            maximum_multiple,
            range_half_width,
            weight,
            annualization_months,
        })
    }

    /// 返回基础倍数。
    #[must_use]
    pub const fn base_multiple(&self) -> RatePpm {
        self.base_multiple
    }

    /// 返回最小倍数。
    #[must_use]
    pub const fn minimum_multiple(&self) -> RatePpm {
        self.minimum_multiple
    }

    /// 返回最大倍数。
    #[must_use]
    pub const fn maximum_multiple(&self) -> RatePpm {
        self.maximum_multiple
    }

    /// 返回对称区间半宽。
    #[must_use]
    pub const fn range_half_width(&self) -> RatePpm {
        self.range_half_width
    }

    /// 返回配置权重。
    #[must_use]
    pub const fn weight(&self) -> RatePpm {
        self.weight
    }

    /// 返回年化月数。
    #[must_use]
    pub const fn annualization_months(&self) -> i32 {
        self.annualization_months
    }
}

/// 收入资本化策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct EquityValuationRevenuePolicyV1 {
    base_multiple: RatePpm,
    range_half_width: RatePpm,
    weight: RatePpm,
}

impl EquityValuationRevenuePolicyV1 {
    /// 创建经倍数、区间宽度和权重校验的策略。
    pub fn new(
        base_multiple: RatePpm,
        range_half_width: RatePpm,
        weight: RatePpm,
    ) -> Result<Self, EquityValuationErrorV1> {
        require_unit_interval(range_half_width, "rangeHalfWidth")?;
        require_unit_interval(weight, "weight")?;
        if base_multiple.ppm() <= 0 {
            return Err(EquityValuationErrorV1::InvalidInput("revenueMultiple"));
        }
        if weight.ppm() <= 0 {
            return Err(EquityValuationErrorV1::InvalidInput("revenueWeight"));
        }
        Ok(Self {
            base_multiple,
            range_half_width,
            weight,
        })
    }

    /// 返回基础市销率倍数。
    #[must_use]
    pub const fn base_multiple(&self) -> RatePpm {
        self.base_multiple
    }

    /// 返回对称区间半宽。
    #[must_use]
    pub const fn range_half_width(&self) -> RatePpm {
        self.range_half_width
    }

    /// 返回配置权重。
    #[must_use]
    pub const fn weight(&self) -> RatePpm {
        self.weight
    }
}

/// 净资产估值策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct EquityValuationBookValuePolicyV1 {
    base_multiple: RatePpm,
    range_half_width: RatePpm,
    weight: RatePpm,
}

impl EquityValuationBookValuePolicyV1 {
    /// 创建经倍数、区间宽度和权重校验的策略。
    pub fn new(
        base_multiple: RatePpm,
        range_half_width: RatePpm,
        weight: RatePpm,
    ) -> Result<Self, EquityValuationErrorV1> {
        require_unit_interval(range_half_width, "rangeHalfWidth")?;
        require_unit_interval(weight, "weight")?;
        if base_multiple.ppm() <= 0 {
            return Err(EquityValuationErrorV1::InvalidInput("bookValueMultiple"));
        }
        if weight.ppm() <= 0 {
            return Err(EquityValuationErrorV1::InvalidInput("bookValueWeight"));
        }
        Ok(Self {
            base_multiple,
            range_half_width,
            weight,
        })
    }

    /// 返回基础净资产倍数。
    #[must_use]
    pub const fn base_multiple(&self) -> RatePpm {
        self.base_multiple
    }

    /// 返回对称区间半宽。
    #[must_use]
    pub const fn range_half_width(&self) -> RatePpm {
        self.range_half_width
    }

    /// 返回配置权重。
    #[must_use]
    pub const fn weight(&self) -> RatePpm {
        self.weight
    }
}

/// 相对市盈率调整策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct EquityValuationRelativePolicyV1 {
    sector_weight: RatePpm,
    index_weight: RatePpm,
    minimum_sector_samples: i32,
    minimum_index_samples: i32,
}

impl EquityValuationRelativePolicyV1 {
    /// 创建受控的行业与宽基指数混合策略。
    pub fn new(
        sector_weight: RatePpm,
        index_weight: RatePpm,
        minimum_sector_samples: i32,
        minimum_index_samples: i32,
    ) -> Result<Self, EquityValuationErrorV1> {
        require_unit_interval(sector_weight, "sectorWeight")?;
        require_unit_interval(index_weight, "indexWeight")?;
        let total_weight = i128::from(sector_weight.ppm())
            .checked_add(i128::from(index_weight.ppm()))
            .ok_or(EquityValuationErrorV1::InvalidInput("relativeWeights"))?;
        if total_weight > RATIO_DENOMINATOR {
            return Err(EquityValuationErrorV1::InvalidInput("relativeWeights"));
        }
        if minimum_sector_samples < 1 || minimum_index_samples < 1 {
            return Err(EquityValuationErrorV1::InvalidInput(
                "relativeSampleThreshold",
            ));
        }
        Ok(Self {
            sector_weight,
            index_weight,
            minimum_sector_samples,
            minimum_index_samples,
        })
    }

    /// 返回行业混合权重。
    #[must_use]
    pub const fn sector_weight(&self) -> RatePpm {
        self.sector_weight
    }

    /// 返回宽基指数混合权重。
    #[must_use]
    pub const fn index_weight(&self) -> RatePpm {
        self.index_weight
    }

    /// 返回最小行业样本数。
    #[must_use]
    pub const fn minimum_sector_samples(&self) -> i32 {
        self.minimum_sector_samples
    }

    /// 返回最小宽基指数样本数。
    #[must_use]
    pub const fn minimum_index_samples(&self) -> i32 {
        self.minimum_index_samples
    }
}

/// 报价资格生命周期门控。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct EquityValuationLifecycleGateV1 {
    require_listed: bool,
    require_active_instrument: bool,
    require_present_market: bool,
    require_valid_observation: bool,
    require_mature_history: bool,
    reject_ownership_review: bool,
    require_no_blockers: bool,
}

impl EquityValuationLifecycleGateV1 {
    /// 创建显式门控。
    pub const fn new(
        require_listed: bool,
        require_active_instrument: bool,
        require_present_market: bool,
        require_valid_observation: bool,
        require_mature_history: bool,
        reject_ownership_review: bool,
        require_no_blockers: bool,
    ) -> Self {
        Self {
            require_listed,
            require_active_instrument,
            require_present_market,
            require_valid_observation,
            require_mature_history,
            reject_ownership_review,
            require_no_blockers,
        }
    }

    /// 返回全部条件启用的严格门控。
    #[must_use]
    pub const fn strict() -> Self {
        Self::new(true, true, true, true, true, true, true)
    }

    /// 返回是否要求上市。
    #[must_use]
    pub const fn require_listed(self) -> bool {
        self.require_listed
    }

    /// 返回是否要求生命周期工具活跃。
    #[must_use]
    pub const fn require_active_instrument(self) -> bool {
        self.require_active_instrument
    }

    /// 返回是否要求覆盖市场存在。
    #[must_use]
    pub const fn require_present_market(self) -> bool {
        self.require_present_market
    }

    /// 返回是否要求观测有效。
    #[must_use]
    pub const fn require_valid_observation(self) -> bool {
        self.require_valid_observation
    }

    /// 返回是否要求历史成熟。
    #[must_use]
    pub const fn require_mature_history(self) -> bool {
        self.require_mature_history
    }

    /// 返回是否拒绝未解决所有权审查。
    #[must_use]
    pub const fn reject_ownership_review(self) -> bool {
        self.reject_ownership_review
    }

    /// 返回是否要求无生命周期阻碍。
    #[must_use]
    pub const fn require_no_blockers(self) -> bool {
        self.require_no_blockers
    }
}

/// 置信度缩放、惩罚和质量阈值策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct EquityValuationConfidencePolicyV1 {
    base_confidence: RatePpm,
    degraded_data_penalty: RatePpm,
    lifecycle_penalty: RatePpm,
    disruption_penalty: RatePpm,
    minimum_quote_confidence: RatePpm,
    high_quality_threshold: RatePpm,
    medium_quality_threshold: RatePpm,
}

impl EquityValuationConfidencePolicyV1 {
    /// 创建经单位区间和阈值顺序校验的置信度策略。
    pub fn new(
        base_confidence: RatePpm,
        degraded_data_penalty: RatePpm,
        lifecycle_penalty: RatePpm,
        disruption_penalty: RatePpm,
        minimum_quote_confidence: RatePpm,
        high_quality_threshold: RatePpm,
        medium_quality_threshold: RatePpm,
    ) -> Result<Self, EquityValuationErrorV1> {
        for (value, field) in [
            (base_confidence, "baseConfidence"),
            (degraded_data_penalty, "degradedDataPenalty"),
            (lifecycle_penalty, "lifecyclePenalty"),
            (disruption_penalty, "disruptionPenalty"),
            (minimum_quote_confidence, "minimumQuoteConfidence"),
            (high_quality_threshold, "highQualityThreshold"),
            (medium_quality_threshold, "mediumQualityThreshold"),
        ] {
            require_unit_interval(value, field)?;
        }
        if medium_quality_threshold.ppm() > high_quality_threshold.ppm() {
            return Err(EquityValuationErrorV1::InvalidInput(
                "mediumQualityThreshold",
            ));
        }
        if minimum_quote_confidence.ppm() > high_quality_threshold.ppm() {
            return Err(EquityValuationErrorV1::InvalidInput(
                "minimumQuoteConfidence",
            ));
        }
        Ok(Self {
            base_confidence,
            degraded_data_penalty,
            lifecycle_penalty,
            disruption_penalty,
            minimum_quote_confidence,
            high_quality_threshold,
            medium_quality_threshold,
        })
    }

    /// 返回标准风险资本置信度策略。
    pub fn standard() -> Result<Self, EquityValuationErrorV1> {
        Self::new(
            unit_rate(900_000, "baseConfidence")?,
            unit_rate(100_000, "degradedDataPenalty")?,
            unit_rate(150_000, "lifecyclePenalty")?,
            unit_rate(50_000, "disruptionPenalty")?,
            unit_rate(250_000, "minimumQuoteConfidence")?,
            unit_rate(700_000, "highQualityThreshold")?,
            unit_rate(400_000, "mediumQualityThreshold")?,
        )
    }

    /// 返回基础置信度。
    #[must_use]
    pub const fn base_confidence(self) -> RatePpm {
        self.base_confidence
    }

    /// 返回降级数据惩罚。
    #[must_use]
    pub const fn degraded_data_penalty(self) -> RatePpm {
        self.degraded_data_penalty
    }

    /// 返回生命周期门控惩罚。
    #[must_use]
    pub const fn lifecycle_penalty(self) -> RatePpm {
        self.lifecycle_penalty
    }

    /// 返回停产惩罚。
    #[must_use]
    pub const fn disruption_penalty(self) -> RatePpm {
        self.disruption_penalty
    }

    /// 返回最小报价置信度。
    #[must_use]
    pub const fn minimum_quote_confidence(self) -> RatePpm {
        self.minimum_quote_confidence
    }

    /// 返回高质量阈值。
    #[must_use]
    pub const fn high_quality_threshold(self) -> RatePpm {
        self.high_quality_threshold
    }

    /// 返回中等质量阈值。
    #[must_use]
    pub const fn medium_quality_threshold(self) -> RatePpm {
        self.medium_quality_threshold
    }
}

/// 带版本的确定性股权估值策略。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EquityValuationPolicyV1 {
    policy_version: String,
    earnings: Option<EquityValuationEarningsPolicyV1>,
    revenue: Option<EquityValuationRevenuePolicyV1>,
    book_value: Option<EquityValuationBookValuePolicyV1>,
    relative: EquityValuationRelativePolicyV1,
    lifecycle: EquityValuationLifecycleGateV1,
    confidence: EquityValuationConfidencePolicyV1,
    total_configured_weight_ppm: i64,
    policy_hash: String,
}

impl EquityValuationPolicyV1 {
    /// 创建完整策略并派生规范哈希。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        policy_version: impl Into<String>,
        earnings: Option<EquityValuationEarningsPolicyV1>,
        revenue: Option<EquityValuationRevenuePolicyV1>,
        book_value: Option<EquityValuationBookValuePolicyV1>,
        relative: EquityValuationRelativePolicyV1,
        lifecycle: EquityValuationLifecycleGateV1,
        confidence: EquityValuationConfidencePolicyV1,
    ) -> Result<Self, EquityValuationErrorV1> {
        let policy_version = require_trimmed_text(
            &policy_version.into(),
            "policyVersion",
            Some(POLICY_VERSION_MAXIMUM_CODE_UNITS),
        )?;
        let mut total_weight = 0_i128;
        if let Some(value) = earnings {
            total_weight = total_weight
                .checked_add(i128::from(value.weight.ppm()))
                .ok_or(EquityValuationErrorV1::InvalidInput("componentWeights"))?;
        }
        if let Some(value) = revenue {
            total_weight = total_weight
                .checked_add(i128::from(value.weight.ppm()))
                .ok_or(EquityValuationErrorV1::InvalidInput("componentWeights"))?;
        }
        if let Some(value) = book_value {
            total_weight = total_weight
                .checked_add(i128::from(value.weight.ppm()))
                .ok_or(EquityValuationErrorV1::InvalidInput("componentWeights"))?;
        }
        if total_weight <= 0 || total_weight > RATIO_DENOMINATOR {
            return Err(EquityValuationErrorV1::InvalidInput("componentWeights"));
        }
        let total_configured_weight_ppm = i64::try_from(total_weight)
            .map_err(|_| EquityValuationErrorV1::InvalidInput("componentWeights"))?;
        let policy_hash = compute_policy_hash(
            &policy_version,
            earnings.as_ref(),
            revenue.as_ref(),
            book_value.as_ref(),
            &relative,
            &lifecycle,
            &confidence,
        )?;
        Ok(Self {
            policy_version,
            earnings,
            revenue,
            book_value,
            relative,
            lifecycle,
            confidence,
            total_configured_weight_ppm,
            policy_hash,
        })
    }

    /// 返回项目默认基本面估值策略。
    pub fn default_policy() -> Result<Self, EquityValuationErrorV1> {
        let earnings = EquityValuationEarningsPolicyV1::new(
            rate(18_000_000, "baseMultiple")?,
            rate(8_000_000, "minimumMultiple")?,
            rate(40_000_000, "maximumMultiple")?,
            unit_rate(200_000, "rangeHalfWidth")?,
            unit_rate(600_000, "weight")?,
            12,
        )?;
        let revenue = EquityValuationRevenuePolicyV1::new(
            rate(1_500_000, "revenueMultiple")?,
            unit_rate(300_000, "rangeHalfWidth")?,
            unit_rate(250_000, "weight")?,
        )?;
        let book_value = EquityValuationBookValuePolicyV1::new(
            rate(800_000, "bookValueMultiple")?,
            unit_rate(250_000, "rangeHalfWidth")?,
            unit_rate(150_000, "weight")?,
        )?;
        Self::new(
            "equity-fundamental-v1",
            Some(earnings),
            Some(revenue),
            Some(book_value),
            EquityValuationRelativePolicyV1::new(
                unit_rate(200_000, "sectorWeight")?,
                unit_rate(100_000, "indexWeight")?,
                5,
                10,
            )?,
            EquityValuationLifecycleGateV1::strict(),
            EquityValuationConfidencePolicyV1::standard()?,
        )
    }

    /// 返回策略版本。
    #[must_use]
    pub fn policy_version(&self) -> &str {
        &self.policy_version
    }

    /// 返回可选经营现金流策略。
    #[must_use]
    pub const fn earnings(&self) -> Option<&EquityValuationEarningsPolicyV1> {
        self.earnings.as_ref()
    }

    /// 返回可选收入策略。
    #[must_use]
    pub const fn revenue(&self) -> Option<&EquityValuationRevenuePolicyV1> {
        self.revenue.as_ref()
    }

    /// 返回可选净资产策略。
    #[must_use]
    pub const fn book_value(&self) -> Option<&EquityValuationBookValuePolicyV1> {
        self.book_value.as_ref()
    }

    /// 返回相对估值策略。
    #[must_use]
    pub const fn relative(&self) -> EquityValuationRelativePolicyV1 {
        self.relative
    }

    /// 返回生命周期门控。
    #[must_use]
    pub const fn lifecycle(&self) -> EquityValuationLifecycleGateV1 {
        self.lifecycle
    }

    /// 返回置信度策略。
    #[must_use]
    pub const fn confidence(&self) -> EquityValuationConfidencePolicyV1 {
        self.confidence
    }

    /// 返回所有配置组件权重之和。
    #[must_use]
    pub const fn total_configured_weight_ppm(&self) -> i64 {
        self.total_configured_weight_ppm
    }

    /// 返回规范策略哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }
}

/// 估值引擎读取的公司投影事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EquityValuationProjectionV1 {
    company_id: String,
    generation: u64,
    projection_hash: String,
    instrument_id: String,
    instrument_kind: InstrumentKind,
    instrument_status: InstrumentStatus,
    tick_size: Price,
    income: EquityValuationMetricV1,
    upkeep: EquityValuationMetricV1,
    disruption: EquityValuationMetricV1,
}

impl EquityValuationProjectionV1 {
    /// 创建经身份文本、哈希与工具字段校验的公司估值投影。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        company_id: String,
        generation: u64,
        projection_hash: String,
        instrument_id: String,
        instrument_kind: InstrumentKind,
        instrument_status: InstrumentStatus,
        tick_size: Price,
        income: EquityValuationMetricV1,
        upkeep: EquityValuationMetricV1,
        disruption: EquityValuationMetricV1,
    ) -> Result<Self, EquityValuationErrorV1> {
        require_non_empty_text(&company_id, "companyId")?;
        require_non_empty_text(&instrument_id, "instrumentId")?;
        require_sha256(&projection_hash, "projectionHash")?;
        Ok(Self {
            company_id,
            generation,
            projection_hash,
            instrument_id,
            instrument_kind,
            instrument_status,
            tick_size,
            income,
            upkeep,
            disruption,
        })
    }

    /// 返回稳定公司标识。
    #[must_use]
    pub fn company_id(&self) -> &str {
        &self.company_id
    }

    /// 返回公司代次。
    #[must_use]
    pub const fn generation(&self) -> u64 {
        self.generation
    }

    /// 返回源投影哈希。
    #[must_use]
    pub fn projection_hash(&self) -> &str {
        &self.projection_hash
    }

    /// 返回工具标识。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回工具种类。
    #[must_use]
    pub const fn instrument_kind(&self) -> InstrumentKind {
        self.instrument_kind
    }

    /// 返回工具长期状态。
    #[must_use]
    pub const fn instrument_status(&self) -> InstrumentStatus {
        self.instrument_status
    }

    /// 返回价格量化 tick。
    #[must_use]
    pub const fn tick_size(&self) -> Price {
        self.tick_size
    }

    /// 返回月度收入聚合。
    #[must_use]
    pub const fn income(&self) -> EquityValuationMetricV1 {
        self.income
    }

    /// 返回月度维护费用聚合。
    #[must_use]
    pub const fn upkeep(&self) -> EquityValuationMetricV1 {
        self.upkeep
    }

    /// 返回剩余中断聚合。
    #[must_use]
    pub const fn disruption(&self) -> EquityValuationMetricV1 {
        self.disruption
    }
}

impl TryFrom<&EconomyCompanyProjectionV1> for EquityValuationProjectionV1 {
    type Error = EquityValuationErrorV1;

    fn try_from(value: &EconomyCompanyProjectionV1) -> Result<Self, Self::Error> {
        Self::new(
            value.company.company_id().to_owned(),
            value.company.generation(),
            value.projection_hash.clone(),
            value.instrument.instrument_spec.instrument_id().to_owned(),
            value.instrument.instrument_spec.kind(),
            value.instrument.instrument_spec.status(),
            value.instrument.instrument_spec.tick_size(),
            EquityValuationMetricV1::try_from(&value.income)?,
            EquityValuationMetricV1::try_from(&value.upkeep)?,
            EquityValuationMetricV1::try_from(&value.disruption)?,
        )
    }
}

/// 估值引擎读取的生命周期事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EquityValuationLifecycleV1 {
    company_id: String,
    generation: u64,
    state_hash: String,
    listed: bool,
    market_existence: MarketExistence,
    observation_quality: ObservationQuality,
    history_maturity: HistoryMaturity,
    ownership_review: OwnershipReview,
    instrument_lifecycle: InstrumentLifecycle,
    blockers_present: bool,
}

impl EquityValuationLifecycleV1 {
    /// 创建经公司身份文本与状态哈希校验的生命周期事实。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        company_id: String,
        generation: u64,
        state_hash: String,
        listed: bool,
        market_existence: MarketExistence,
        observation_quality: ObservationQuality,
        history_maturity: HistoryMaturity,
        ownership_review: OwnershipReview,
        instrument_lifecycle: InstrumentLifecycle,
        blockers_present: bool,
    ) -> Result<Self, EquityValuationErrorV1> {
        require_non_empty_text(&company_id, "companyId")?;
        require_sha256(&state_hash, "lifecycleStateHash")?;
        Ok(Self {
            company_id,
            generation,
            state_hash,
            listed,
            market_existence,
            observation_quality,
            history_maturity,
            ownership_review,
            instrument_lifecycle,
            blockers_present,
        })
    }

    /// 返回稳定公司标识。
    #[must_use]
    pub fn company_id(&self) -> &str {
        &self.company_id
    }

    /// 返回公司代次。
    #[must_use]
    pub const fn generation(&self) -> u64 {
        self.generation
    }

    /// 返回生命周期状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 返回公司当前是否上市。
    #[must_use]
    pub const fn listed(&self) -> bool {
        self.listed
    }

    /// 返回市场存在维度。
    #[must_use]
    pub const fn market_existence(&self) -> MarketExistence {
        self.market_existence
    }

    /// 返回观察质量维度。
    #[must_use]
    pub const fn observation_quality(&self) -> ObservationQuality {
        self.observation_quality
    }

    /// 返回历史成熟度维度。
    #[must_use]
    pub const fn history_maturity(&self) -> HistoryMaturity {
        self.history_maturity
    }

    /// 返回所有权审查维度。
    #[must_use]
    pub const fn ownership_review(&self) -> OwnershipReview {
        self.ownership_review
    }

    /// 返回生命周期工具状态。
    #[must_use]
    pub const fn instrument_lifecycle(&self) -> InstrumentLifecycle {
        self.instrument_lifecycle
    }

    /// 判断当前是否存在生命周期阻碍因素。
    #[must_use]
    pub const fn blockers_present(&self) -> bool {
        self.blockers_present
    }
}

impl TryFrom<&CompanyLifecycleStateV1> for EquityValuationLifecycleV1 {
    type Error = EquityValuationErrorV1;

    fn try_from(value: &CompanyLifecycleStateV1) -> Result<Self, Self::Error> {
        Self::new(
            value.identity().company_id().to_owned(),
            value.identity().generation(),
            value.state_hash().to_owned(),
            value.listed(),
            value.market_existence(),
            value.observation_quality(),
            value.history_maturity(),
            value.ownership_review(),
            value.instrument_lifecycle(),
            !value.blockers().is_empty(),
        )
    }
}

/// 一次基本面股权估值所需的完整不可变输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EquityValuationInputV1 {
    projection: EquityValuationProjectionV1,
    lifecycle: EquityValuationLifecycleV1,
    shares_outstanding_units: i64,
    total_assets_minor_units: Option<i64>,
    total_liabilities_minor_units: Option<i64>,
    relative_context: Option<RelativeValuationInputV1>,
    input_hash: String,
}

impl EquityValuationInputV1 {
    /// 创建经跨字段校验并派生输入哈希的完整估值输入。
    pub fn new(
        projection: EquityValuationProjectionV1,
        lifecycle: EquityValuationLifecycleV1,
        shares_outstanding_units: i64,
        total_assets_minor_units: Option<i64>,
        total_liabilities_minor_units: Option<i64>,
        relative_context: Option<RelativeValuationInputV1>,
    ) -> Result<Self, EquityValuationErrorV1> {
        if shares_outstanding_units <= 0 {
            return Err(EquityValuationErrorV1::InvalidInput(
                "sharesOutstandingUnits",
            ));
        }
        if projection.instrument_kind != InstrumentKind::Stock {
            return Err(EquityValuationErrorV1::InvalidInput("instrumentKind"));
        }
        if projection.company_id != lifecycle.company_id
            || projection.generation != lifecycle.generation
        {
            return Err(EquityValuationErrorV1::InvalidInput("companyIdentity"));
        }
        if total_assets_minor_units.is_some() != total_liabilities_minor_units.is_some() {
            return Err(EquityValuationErrorV1::InvalidInput("balanceSheetPair"));
        }
        if total_assets_minor_units.is_some_and(|value| value < 0) {
            return Err(EquityValuationErrorV1::InvalidInput(
                "totalAssetsMinorUnits",
            ));
        }
        if total_liabilities_minor_units.is_some_and(|value| value < 0) {
            return Err(EquityValuationErrorV1::InvalidInput(
                "totalLiabilitiesMinorUnits",
            ));
        }
        let input_hash = compute_input_hash(
            &projection,
            &lifecycle,
            shares_outstanding_units,
            total_assets_minor_units,
            total_liabilities_minor_units,
            relative_context.as_ref(),
        )?;
        Ok(Self {
            projection,
            lifecycle,
            shares_outstanding_units,
            total_assets_minor_units,
            total_liabilities_minor_units,
            relative_context,
            input_hash,
        })
    }

    /// 从现有 Rust 公司投影与生命周期状态创建输入。
    #[allow(clippy::too_many_arguments)]
    pub fn from_committed(
        projection: &EconomyCompanyProjectionV1,
        lifecycle: &CompanyLifecycleStateV1,
        shares_outstanding_units: i64,
        total_assets_minor_units: Option<i64>,
        total_liabilities_minor_units: Option<i64>,
        relative_context: Option<RelativeValuationInputV1>,
    ) -> Result<Self, EquityValuationErrorV1> {
        if projection.company.ne(lifecycle.identity()) {
            return Err(EquityValuationErrorV1::InvalidInput("companyIdentity"));
        }
        Self::new(
            EquityValuationProjectionV1::try_from(projection)?,
            EquityValuationLifecycleV1::try_from(lifecycle)?,
            shares_outstanding_units,
            total_assets_minor_units,
            total_liabilities_minor_units,
            relative_context,
        )
    }

    /// 返回公司投影事实。
    #[must_use]
    pub const fn projection(&self) -> &EquityValuationProjectionV1 {
        &self.projection
    }

    /// 返回生命周期事实。
    #[must_use]
    pub const fn lifecycle(&self) -> &EquityValuationLifecycleV1 {
        &self.lifecycle
    }

    /// 返回流通股份数量。
    #[must_use]
    pub const fn shares_outstanding_units(&self) -> i64 {
        self.shares_outstanding_units
    }

    /// 返回可选总资产。
    #[must_use]
    pub const fn total_assets_minor_units(&self) -> Option<i64> {
        self.total_assets_minor_units
    }

    /// 返回可选总负债。
    #[must_use]
    pub const fn total_liabilities_minor_units(&self) -> Option<i64> {
        self.total_liabilities_minor_units
    }

    /// 返回可选相对估值上下文。
    #[must_use]
    pub const fn relative_context(&self) -> Option<&RelativeValuationInputV1> {
        self.relative_context.as_ref()
    }

    /// 返回输入规范哈希。
    #[must_use]
    pub fn input_hash(&self) -> &str {
        &self.input_hash
    }
}

/// 单个估值方法的不可变证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ValuationComponentV1 {
    kind: ValuationMethodKindV1,
    configured_weight: RatePpm,
    normalized_weight: RatePpm,
    applied_multiple: RatePpm,
    value_range: FairValueRangeV1,
    component_hash: String,
}

impl ValuationComponentV1 {
    /// 创建经权重、倍数和区间校验并计算组件哈希的组件。
    pub fn new(
        kind: ValuationMethodKindV1,
        configured_weight: RatePpm,
        normalized_weight: RatePpm,
        applied_multiple: RatePpm,
        value_range: FairValueRangeV1,
    ) -> Result<Self, EquityValuationErrorV1> {
        if configured_weight.ppm() <= 0 || normalized_weight.ppm() <= 0 {
            return Err(EquityValuationErrorV1::InvalidInput("componentWeights"));
        }
        if applied_multiple.ppm() <= 0 {
            return Err(EquityValuationErrorV1::InvalidInput("componentMultiple"));
        }
        let component_hash = compute_component_hash(
            kind,
            configured_weight,
            normalized_weight,
            applied_multiple,
            value_range,
        )?;
        Ok(Self {
            kind,
            configured_weight,
            normalized_weight,
            applied_multiple,
            value_range,
            component_hash,
        })
    }

    /// 返回估值方法。
    #[must_use]
    pub const fn kind(&self) -> ValuationMethodKindV1 {
        self.kind
    }

    /// 返回配置权重。
    #[must_use]
    pub const fn configured_weight(&self) -> RatePpm {
        self.configured_weight
    }

    /// 返回归一化权重。
    #[must_use]
    pub const fn normalized_weight(&self) -> RatePpm {
        self.normalized_weight
    }

    /// 返回实际应用倍数。
    #[must_use]
    pub const fn applied_multiple(&self) -> RatePpm {
        self.applied_multiple
    }

    /// 返回组件每股区间。
    #[must_use]
    pub const fn value_range(&self) -> FairValueRangeV1 {
        self.value_range
    }

    /// 返回组件规范哈希。
    #[must_use]
    pub fn component_hash(&self) -> &str {
        &self.component_hash
    }
}

/// 不可变的可审计股权估值候选。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EquityValuationCandidateV1 {
    schema_version: u32,
    canonical_encoding_version: u32,
    company_id: String,
    generation: u64,
    instrument_id: String,
    input_hash: String,
    projection_hash: String,
    lifecycle_state_hash: String,
    policy_hash: String,
    status: ValuationCandidateStatusV1,
    quality: ValuationQualityV1,
    confidence: RatePpm,
    fair_value_range: Option<FairValueRangeV1>,
    mark_price: Option<Price>,
    components: Vec<ValuationComponentV1>,
    reason_codes: Vec<ValuationReasonCodeV1>,
    candidate_hash: String,
}

impl EquityValuationCandidateV1 {
    /// 创建经状态闭合校验、稳定排序并计算哈希的候选。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        input: &EquityValuationInputV1,
        policy: &EquityValuationPolicyV1,
        status: ValuationCandidateStatusV1,
        quality: ValuationQualityV1,
        confidence: RatePpm,
        fair_value_range: Option<FairValueRangeV1>,
        mark_price: Option<Price>,
        mut components: Vec<ValuationComponentV1>,
        mut reason_codes: Vec<ValuationReasonCodeV1>,
    ) -> Result<Self, EquityValuationErrorV1> {
        components.sort_by_key(ValuationComponentV1::kind);
        if components
            .windows(2)
            .any(|pair| pair[0].kind == pair[1].kind)
        {
            return Err(EquityValuationErrorV1::DuplicateValuationMethod);
        }
        reason_codes.sort_unstable();
        reason_codes.dedup();
        validate_candidate_state(status, quality, fair_value_range, mark_price, &components)?;
        let company_id = input.projection.company_id.clone();
        let generation = input.projection.generation;
        let instrument_id = input.projection.instrument_id.clone();
        let input_hash = input.input_hash.clone();
        let projection_hash = input.projection.projection_hash.clone();
        let lifecycle_state_hash = input.lifecycle.state_hash.clone();
        let policy_hash = policy.policy_hash.clone();
        let candidate_hash = compute_candidate_hash(
            company_id.as_str(),
            generation,
            instrument_id.as_str(),
            input_hash.as_str(),
            projection_hash.as_str(),
            lifecycle_state_hash.as_str(),
            policy_hash.as_str(),
            status,
            quality,
            confidence,
            fair_value_range,
            mark_price,
            &components,
            &reason_codes,
        )?;
        Ok(Self {
            schema_version: EQUITY_VALUATION_SCHEMA_VERSION,
            canonical_encoding_version: EQUITY_VALUATION_CANONICAL_ENCODING_VERSION,
            company_id,
            generation,
            instrument_id,
            input_hash,
            projection_hash,
            lifecycle_state_hash,
            policy_hash,
            status,
            quality,
            confidence,
            fair_value_range,
            mark_price,
            components,
            reason_codes,
            candidate_hash,
        })
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回规范编码版本。
    #[must_use]
    pub const fn canonical_encoding_version(&self) -> u32 {
        self.canonical_encoding_version
    }

    /// 返回公司标识。
    #[must_use]
    pub fn company_id(&self) -> &str {
        &self.company_id
    }

    /// 返回公司代次。
    #[must_use]
    pub const fn generation(&self) -> u64 {
        self.generation
    }

    /// 返回工具标识。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回输入哈希。
    #[must_use]
    pub fn input_hash(&self) -> &str {
        &self.input_hash
    }

    /// 返回源投影哈希。
    #[must_use]
    pub fn projection_hash(&self) -> &str {
        &self.projection_hash
    }

    /// 返回生命周期状态哈希。
    #[must_use]
    pub fn lifecycle_state_hash(&self) -> &str {
        &self.lifecycle_state_hash
    }

    /// 返回策略哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }

    /// 返回候选状态。
    #[must_use]
    pub const fn status(&self) -> ValuationCandidateStatusV1 {
        self.status
    }

    /// 返回质量分级。
    #[must_use]
    pub const fn quality(&self) -> ValuationQualityV1 {
        self.quality
    }

    /// 返回单位区间置信度。
    #[must_use]
    pub const fn confidence(&self) -> RatePpm {
        self.confidence
    }

    /// 返回可选聚合区间。
    #[must_use]
    pub const fn fair_value_range(&self) -> Option<FairValueRangeV1> {
        self.fair_value_range
    }

    /// 返回可选标记价格。
    #[must_use]
    pub const fn mark_price(&self) -> Option<Price> {
        self.mark_price
    }

    /// 返回按方法顺序排序的组件。
    #[must_use]
    pub fn components(&self) -> &[ValuationComponentV1] {
        &self.components
    }

    /// 返回按声明顺序排序的去重原因码。
    #[must_use]
    pub fn reason_codes(&self) -> &[ValuationReasonCodeV1] {
        &self.reason_codes
    }

    /// 判断候选是否可作为正常报价构建输入。
    #[must_use]
    pub const fn quote_eligible(&self) -> bool {
        matches!(self.status, ValuationCandidateStatusV1::QuoteCandidate)
    }

    /// 返回候选规范哈希。
    #[must_use]
    pub fn candidate_hash(&self) -> &str {
        &self.candidate_hash
    }
}

/// 共享同一策略并稳定排序的候选批次。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EquityValuationBatchV1 {
    policy_hash: String,
    candidates: Vec<EquityValuationCandidateV1>,
    batch_hash: String,
}

impl EquityValuationBatchV1 {
    /// 创建按工具、公司、代次排序并校验唯一性的批次。
    pub fn new(
        policy_hash: String,
        mut candidates: Vec<EquityValuationCandidateV1>,
    ) -> Result<Self, EquityValuationErrorV1> {
        require_sha256(&policy_hash, "policyHash")?;
        let mut instruments = BTreeSet::new();
        for candidate in &candidates {
            if candidate.policy_hash != policy_hash {
                return Err(EquityValuationErrorV1::MismatchedPolicy);
            }
            if !instruments.insert(candidate.instrument_id.clone()) {
                return Err(EquityValuationErrorV1::DuplicateInstrumentIdentity);
            }
        }
        candidates.sort_by(|left, right| {
            compare_java_text(&left.instrument_id, &right.instrument_id)
                .then_with(|| compare_java_text(&left.company_id, &right.company_id))
                .then_with(|| left.generation.cmp(&right.generation))
        });
        let batch_hash = compute_batch_hash(&policy_hash, &candidates)?;
        Ok(Self {
            policy_hash,
            candidates,
            batch_hash,
        })
    }

    /// 返回共享策略哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }

    /// 返回稳定排序的候选。
    #[must_use]
    pub fn candidates(&self) -> &[EquityValuationCandidateV1] {
        &self.candidates
    }

    /// 返回候选数量。
    #[must_use]
    pub fn size(&self) -> usize {
        self.candidates.len()
    }

    /// 返回批次规范哈希。
    #[must_use]
    pub fn batch_hash(&self) -> &str {
        &self.batch_hash
    }
}

/// 检查宽整数定点算术入口。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ValuationArithmeticV1;

impl ValuationArithmeticV1 {
    /// 返回有符号 64 位差值；溢出时为空。
    #[must_use]
    pub fn checked_difference(left: i64, right: i64) -> Option<i64> {
        left.checked_sub(right)
    }

    /// 按已提供来源比例估算完整指标；缺失来源不按零填补。
    #[must_use]
    pub fn coverage_adjusted_sum(metric: EquityValuationMetricV1) -> Option<i64> {
        if metric.source_count <= 0 || metric.present_source_count <= 0 {
            return None;
        }
        if metric.is_complete() {
            return Some(metric.known_sum_minor_units);
        }
        let numerator = i128::from(metric.known_sum_minor_units)
            .checked_mul(i128::from(metric.source_count))?;
        let denominator = i128::from(metric.present_source_count);
        let rounded = half_away_from_zero_divide(numerator, denominator)?;
        i64::try_from(rounded).ok()
    }

    /// 将正值按年化期数、倍数、区间半宽、股本与 tick 资本化为有序每股区间。
    #[allow(clippy::too_many_arguments)]
    #[must_use]
    pub fn capitalize_range(
        amount_minor_units: i64,
        annualization_periods: i32,
        multiple: RatePpm,
        range_half_width: RatePpm,
        shares_outstanding_units: i64,
        tick_size: Price,
    ) -> Option<FairValueRangeV1> {
        if amount_minor_units <= 0 || annualization_periods <= 0 || shares_outstanding_units <= 0 {
            return None;
        }
        let central_numerator = i128::from(amount_minor_units)
            .checked_mul(i128::from(annualization_periods))?
            .checked_mul(i128::from(multiple.ppm()))?;
        let central_denominator =
            RATIO_DENOMINATOR.checked_mul(i128::from(shares_outstanding_units))?;
        let base = price_from_ratio(central_numerator, central_denominator, tick_size)?;
        let half_width = i128::from(range_half_width.ppm());
        let low_factor = RATIO_DENOMINATOR.checked_sub(half_width)?;
        let high_factor = RATIO_DENOMINATOR.checked_add(half_width)?;
        let low_numerator = central_numerator.checked_mul(low_factor)?;
        let high_numerator = central_numerator.checked_mul(high_factor)?;
        let range_denominator = central_denominator.checked_mul(RATIO_DENOMINATOR)?;
        let low = price_from_ratio(low_numerator, range_denominator, tick_size)?;
        let high = price_from_ratio(high_numerator, range_denominator, tick_size)?;
        checked_range(low, base, high)
    }

    /// 将正配置权重归一化为总和恰为一百万 ppm；最后一项吸收余数。
    pub fn normalize_weights(
        configured_weights: &[i64],
    ) -> Result<Vec<i64>, EquityValuationErrorV1> {
        if configured_weights.is_empty() || configured_weights.iter().any(|weight| *weight <= 0) {
            return Err(EquityValuationErrorV1::InvalidInput("configuredWeights"));
        }
        let total = configured_weights.iter().try_fold(0_i128, |sum, weight| {
            sum.checked_add(i128::from(*weight))
                .ok_or(EquityValuationErrorV1::InvalidInput("configuredWeights"))
        })?;
        let mut normalized = Vec::with_capacity(configured_weights.len());
        let mut allocated = 0_i128;
        let last_index = configured_weights.len().saturating_sub(1);
        for (index, weight) in configured_weights.iter().enumerate() {
            let value = if index == last_index {
                RATIO_DENOMINATOR
                    .checked_sub(allocated)
                    .ok_or(EquityValuationErrorV1::InvalidInput("configuredWeights"))?
            } else {
                i128::from(*weight)
                    .checked_mul(RATIO_DENOMINATOR)
                    .and_then(|scaled| scaled.checked_div(total))
                    .ok_or(EquityValuationErrorV1::InvalidInput("configuredWeights"))?
            };
            if value <= 0 || value > RATIO_DENOMINATOR {
                return Err(EquityValuationErrorV1::InvalidInput("normalizedWeights"));
            }
            allocated = allocated
                .checked_add(value)
                .ok_or(EquityValuationErrorV1::InvalidInput("configuredWeights"))?;
            normalized.push(
                i64::try_from(value)
                    .map_err(|_| EquityValuationErrorV1::InvalidInput("normalizedWeights"))?,
            );
        }
        Ok(normalized)
    }

    /// 按归一化权重加权组件区间并量化到 tick。
    #[must_use]
    pub fn weighted_range(
        ranges: &[FairValueRangeV1],
        normalized_weights: &[i64],
        tick_size: Price,
    ) -> Option<FairValueRangeV1> {
        if ranges.is_empty() || ranges.len() != normalized_weights.len() {
            return None;
        }
        let mut low = 0_i128;
        let mut base = 0_i128;
        let mut high = 0_i128;
        for (range, weight) in ranges.iter().zip(normalized_weights) {
            let weight = i128::from(*weight);
            low = low.checked_add(i128::from(range.low.raw()).checked_mul(weight)?)?;
            base = base.checked_add(i128::from(range.base.raw()).checked_mul(weight)?)?;
            high = high.checked_add(i128::from(range.high.raw()).checked_mul(weight)?)?;
        }
        let low_price = price_from_ratio(low, RATIO_DENOMINATOR, tick_size)?;
        let base_price = price_from_ratio(base, RATIO_DENOMINATOR, tick_size)?;
        let high_price = price_from_ratio(high, RATIO_DENOMINATOR, tick_size)?;
        checked_range(low_price, base_price, high_price)
    }

    /// 按可用方法权重占策略总权重比例缩放基础置信度。
    #[must_use]
    pub fn scaled_confidence(
        base: RatePpm,
        available_weight: i64,
        total_weight: i64,
    ) -> Option<i64> {
        if base.ppm() <= 0 || available_weight <= 0 || total_weight <= 0 {
            return Some(0);
        }
        let numerator = i128::from(base.ppm()).checked_mul(i128::from(available_weight))?;
        let value = numerator.checked_div(i128::from(total_weight))?;
        i64::try_from(value).ok()
    }

    /// 按顺序扣减非负惩罚并夹紧到单位区间。
    #[must_use]
    pub fn subtract_penalties(confidence: i64, penalties: &[i64]) -> i64 {
        let mut remaining = i128::from(confidence);
        for penalty in penalties {
            remaining = remaining
                .checked_sub(i128::from(*penalty))
                .unwrap_or(if *penalty >= 0 {
                    i128::from(i64::MIN)
                } else {
                    i128::from(i64::MAX)
                })
                .max(0);
        }
        remaining
            .min(RATIO_DENOMINATOR)
            .try_into()
            .unwrap_or(RATE_PPM_UNIT_DENOMINATOR)
    }

    /// 对整数比值执行半远离零舍入。
    #[must_use]
    pub fn half_away_from_zero_divide(numerator: i128, denominator: i128) -> Option<i128> {
        half_away_from_zero_divide(numerator, denominator)
    }
}

/// 确定性基本面股权估值服务。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EquityValuationServiceV1 {
    policy: EquityValuationPolicyV1,
}

impl EquityValuationServiceV1 {
    /// 使用默认策略创建服务。
    pub fn standard() -> Result<Self, EquityValuationErrorV1> {
        Ok(Self::new(EquityValuationPolicyV1::default_policy()?))
    }

    /// 使用显式策略创建服务。
    #[must_use]
    pub const fn new(policy: EquityValuationPolicyV1) -> Self {
        Self { policy }
    }

    /// 返回服务应用策略。
    #[must_use]
    pub const fn policy(&self) -> &EquityValuationPolicyV1 {
        &self.policy
    }

    /// 评估单家公司并返回可审计候选。
    pub fn evaluate(
        &self,
        input: &EquityValuationInputV1,
    ) -> Result<EquityValuationCandidateV1, EquityValuationErrorV1> {
        let mut reasons = BTreeSet::new();
        let mut components = Vec::new();
        self.add_cash_flow_and_revenue(input, &mut reasons, &mut components)?;
        self.add_book_value(input, &mut reasons, &mut components)?;
        let disruption_positive = inspect_disruption(input.projection.disruption, &mut reasons);
        let lifecycle = inspect_lifecycle(input, self.policy.lifecycle(), &mut reasons);

        if components.is_empty() {
            reasons.insert(ValuationReasonCodeV1::NoUsableValuationMethod);
            let confidence = self.confidence(
                input,
                &components,
                lifecycle.eligible,
                disruption_positive,
                &reasons,
            )?;
            return EquityValuationCandidateV1::new(
                input,
                &self.policy,
                ValuationCandidateStatusV1::InsufficientData,
                ValuationQualityV1::Insufficient,
                confidence,
                None,
                None,
                Vec::new(),
                reasons.into_iter().collect(),
            );
        }

        let configured_weights: Vec<i64> = components
            .iter()
            .map(|component| component.configured_weight.ppm())
            .collect();
        let normalized_weights = ValuationArithmeticV1::normalize_weights(&configured_weights)?;
        let ranges: Vec<FairValueRangeV1> = components
            .iter()
            .map(|component| component.value_range)
            .collect();
        let aggregate = ValuationArithmeticV1::weighted_range(
            &ranges,
            &normalized_weights,
            input.projection.tick_size,
        );
        let Some(value_range) = aggregate else {
            reasons.insert(ValuationReasonCodeV1::PriceOutOfRange);
            reasons.insert(ValuationReasonCodeV1::NoUsableValuationMethod);
            let confidence = self.confidence(
                input,
                &components,
                lifecycle.eligible,
                disruption_positive,
                &reasons,
            )?;
            return EquityValuationCandidateV1::new(
                input,
                &self.policy,
                ValuationCandidateStatusV1::InsufficientData,
                ValuationQualityV1::Insufficient,
                confidence,
                None,
                None,
                Vec::new(),
                reasons.into_iter().collect(),
            );
        };

        let component_results = materialize_components(&components, &normalized_weights)?;
        let confidence = self.confidence(
            input,
            &components,
            lifecycle.eligible,
            disruption_positive,
            &reasons,
        )?;
        let quality = quality_for_confidence(confidence, self.policy.confidence);
        let status = if lifecycle.eligible
            && confidence.ppm() >= self.policy.confidence.minimum_quote_confidence.ppm()
        {
            ValuationCandidateStatusV1::QuoteCandidate
        } else {
            ValuationCandidateStatusV1::MarkOnly
        };
        EquityValuationCandidateV1::new(
            input,
            &self.policy,
            status,
            quality,
            confidence,
            Some(value_range),
            Some(value_range.base()),
            component_results,
            reasons.into_iter().collect(),
        )
    }

    /// 评估批次并返回稳定排序的不可变结果。
    pub fn evaluate_batch(
        &self,
        inputs: &[EquityValuationInputV1],
    ) -> Result<EquityValuationBatchV1, EquityValuationErrorV1> {
        let mut candidates = Vec::with_capacity(inputs.len());
        for input in inputs {
            candidates.push(self.evaluate(input)?);
        }
        EquityValuationBatchV1::new(self.policy.policy_hash.clone(), candidates)
    }

    fn add_cash_flow_and_revenue(
        &self,
        input: &EquityValuationInputV1,
        reasons: &mut BTreeSet<ValuationReasonCodeV1>,
        components: &mut Vec<ComponentValue>,
    ) -> Result<(), EquityValuationErrorV1> {
        let income = input.projection.income;
        let upkeep = input.projection.upkeep;
        let income_complete = income.is_complete() && income.source_count() > 0;
        let upkeep_complete = upkeep.is_complete() && upkeep.source_count() > 0;
        let estimated_income = ValuationArithmeticV1::coverage_adjusted_sum(income);
        let estimated_upkeep = ValuationArithmeticV1::coverage_adjusted_sum(upkeep);
        if !income_complete {
            reasons.insert(ValuationReasonCodeV1::IncomeCoveragePartial);
        }
        if !upkeep_complete {
            reasons.insert(ValuationReasonCodeV1::UpkeepCoveragePartial);
        }

        if let Some(earnings) = self.policy.earnings {
            if let (Some(income_value), Some(upkeep_value)) = (estimated_income, estimated_upkeep) {
                if let Some(monthly_cash_flow) =
                    ValuationArithmeticV1::checked_difference(income_value, upkeep_value)
                {
                    if monthly_cash_flow > 0 {
                        let Some(adjusted_multiple) =
                            self.adjusted_earnings_multiple(input, earnings, reasons)
                        else {
                            reasons.insert(ValuationReasonCodeV1::FixedPointOverflow);
                            return Ok(());
                        };
                        if let Some(value_range) = ValuationArithmeticV1::capitalize_range(
                            monthly_cash_flow,
                            earnings.annualization_months,
                            adjusted_multiple,
                            earnings.range_half_width,
                            input.shares_outstanding_units,
                            input.projection.tick_size,
                        ) {
                            components.push(ComponentValue {
                                kind: ValuationMethodKindV1::OperatingCashFlow,
                                configured_weight: earnings.weight,
                                applied_multiple: adjusted_multiple,
                                value_range,
                            });
                            reasons.insert(ValuationReasonCodeV1::OperatingCashFlowAvailable);
                        } else {
                            reasons.insert(ValuationReasonCodeV1::PriceOutOfRange);
                        }
                    } else {
                        reasons.insert(ValuationReasonCodeV1::OperatingCashFlowNonPositive);
                    }
                } else {
                    reasons.insert(ValuationReasonCodeV1::FixedPointOverflow);
                }
            }
        }

        if let Some(revenue) = self.policy.revenue {
            if let Some(income_value) = estimated_income {
                if income_value <= 0 {
                    reasons.insert(ValuationReasonCodeV1::RevenueNonPositive);
                } else if let Some(value_range) = ValuationArithmeticV1::capitalize_range(
                    income_value,
                    12,
                    revenue.base_multiple,
                    revenue.range_half_width,
                    input.shares_outstanding_units,
                    input.projection.tick_size,
                ) {
                    components.push(ComponentValue {
                        kind: ValuationMethodKindV1::Revenue,
                        configured_weight: revenue.weight,
                        applied_multiple: revenue.base_multiple,
                        value_range,
                    });
                    reasons.insert(ValuationReasonCodeV1::RevenueAvailable);
                } else {
                    reasons.insert(ValuationReasonCodeV1::PriceOutOfRange);
                }
            } else {
                reasons.insert(ValuationReasonCodeV1::RevenueUnavailable);
            }
        }
        Ok(())
    }

    fn add_book_value(
        &self,
        input: &EquityValuationInputV1,
        reasons: &mut BTreeSet<ValuationReasonCodeV1>,
        components: &mut Vec<ComponentValue>,
    ) -> Result<(), EquityValuationErrorV1> {
        let Some(book) = self.policy.book_value else {
            return Ok(());
        };
        let (Some(total_assets), Some(total_liabilities)) = (
            input.total_assets_minor_units,
            input.total_liabilities_minor_units,
        ) else {
            reasons.insert(ValuationReasonCodeV1::BalanceSheetUnavailable);
            return Ok(());
        };
        let Some(net_assets) =
            ValuationArithmeticV1::checked_difference(total_assets, total_liabilities)
        else {
            reasons.insert(ValuationReasonCodeV1::FixedPointOverflow);
            return Ok(());
        };
        if net_assets <= 0 {
            reasons.insert(ValuationReasonCodeV1::BookValueNonPositive);
            return Ok(());
        }
        if let Some(value_range) = ValuationArithmeticV1::capitalize_range(
            net_assets,
            1,
            book.base_multiple,
            book.range_half_width,
            input.shares_outstanding_units,
            input.projection.tick_size,
        ) {
            components.push(ComponentValue {
                kind: ValuationMethodKindV1::BookValue,
                configured_weight: book.weight,
                applied_multiple: book.base_multiple,
                value_range,
            });
            reasons.insert(ValuationReasonCodeV1::BookValueAvailable);
        } else {
            reasons.insert(ValuationReasonCodeV1::PriceOutOfRange);
        }
        Ok(())
    }

    fn adjusted_earnings_multiple(
        &self,
        input: &EquityValuationInputV1,
        earnings: EquityValuationEarningsPolicyV1,
        reasons: &mut BTreeSet<ValuationReasonCodeV1>,
    ) -> Option<RatePpm> {
        let Some(relative_input) = input.relative_context.as_ref() else {
            return Some(earnings.base_multiple);
        };
        let relative_policy = self.policy.relative;
        let base_ppm = i128::from(earnings.base_multiple.ppm());
        let mut blended = base_ppm.checked_mul(RATIO_DENOMINATOR)?;
        let mut insufficient_sample = false;

        if let Some(sector_pe) = relative_input.sector_trailing_pe {
            if relative_input.sector_sample_count < relative_policy.minimum_sector_samples {
                insufficient_sample = true;
            } else {
                let difference = i128::from(sector_pe.ppm()).checked_sub(base_ppm)?;
                let weighted =
                    difference.checked_mul(i128::from(relative_policy.sector_weight.ppm()))?;
                blended = blended.checked_add(weighted)?;
                reasons.insert(ValuationReasonCodeV1::RelativeSectorApplied);
            }
        }
        if let Some(index_pe) = relative_input.index_trailing_pe {
            if relative_input.index_sample_count < relative_policy.minimum_index_samples {
                insufficient_sample = true;
            } else {
                let difference = i128::from(index_pe.ppm()).checked_sub(base_ppm)?;
                let weighted =
                    difference.checked_mul(i128::from(relative_policy.index_weight.ppm()))?;
                blended = blended.checked_add(weighted)?;
                reasons.insert(ValuationReasonCodeV1::RelativeIndexApplied);
            }
        }
        if insufficient_sample {
            reasons.insert(ValuationReasonCodeV1::RelativeSampleInsufficient);
        }
        let adjusted = i64::try_from(blended.checked_div(RATIO_DENOMINATOR)?).ok()?;
        let bounded = adjusted.clamp(
            earnings.minimum_multiple.ppm(),
            earnings.maximum_multiple.ppm(),
        );
        if bounded != adjusted {
            reasons.insert(ValuationReasonCodeV1::RelativeMultipleClamped);
        }
        RatePpm::from_ppm(bounded).ok()
    }

    fn confidence(
        &self,
        input: &EquityValuationInputV1,
        components: &[ComponentValue],
        lifecycle_eligible: bool,
        disruption_positive: bool,
        reasons: &BTreeSet<ValuationReasonCodeV1>,
    ) -> Result<RatePpm, EquityValuationErrorV1> {
        let mut available_weight = 0_i64;
        for component in components {
            available_weight = available_weight
                .checked_add(component.configured_weight.ppm())
                .ok_or(EquityValuationErrorV1::InvalidCandidateState(
                    "availableWeight",
                ))?;
        }
        let scaled = ValuationArithmeticV1::scaled_confidence(
            self.policy.confidence.base_confidence,
            available_weight,
            self.policy.total_configured_weight_ppm,
        )
        .ok_or(EquityValuationErrorV1::InvalidCandidateState("confidence"))?;
        let degraded_financials = [
            ValuationReasonCodeV1::IncomeCoveragePartial,
            ValuationReasonCodeV1::UpkeepCoveragePartial,
            ValuationReasonCodeV1::DisruptionCoveragePartial,
            ValuationReasonCodeV1::RelativeSampleInsufficient,
            ValuationReasonCodeV1::PriceOutOfRange,
            ValuationReasonCodeV1::FixedPointOverflow,
        ]
        .iter()
        .any(|reason| reasons.contains(reason));
        let degraded_lifecycle = input.lifecycle.observation_quality != ObservationQuality::Valid
            || input.lifecycle.history_maturity != HistoryMaturity::Mature
            || input.lifecycle.ownership_review == OwnershipReview::Review;
        let penalties = [
            if degraded_financials {
                self.policy.confidence.degraded_data_penalty.ppm()
            } else {
                0
            },
            if degraded_lifecycle {
                self.policy.confidence.degraded_data_penalty.ppm()
            } else {
                0
            },
            if lifecycle_eligible {
                0
            } else {
                self.policy.confidence.lifecycle_penalty.ppm()
            },
            if disruption_positive {
                self.policy.confidence.disruption_penalty.ppm()
            } else {
                0
            },
        ];
        let value = ValuationArithmeticV1::subtract_penalties(scaled, &penalties);
        RatePpm::from_unit_interval(value)
            .map_err(|_| EquityValuationErrorV1::InvalidCandidateState("confidence"))
    }
}

struct ComponentValue {
    kind: ValuationMethodKindV1,
    configured_weight: RatePpm,
    applied_multiple: RatePpm,
    value_range: FairValueRangeV1,
}

struct LifecycleAssessment {
    eligible: bool,
}

fn inspect_disruption(
    disruption: EquityValuationMetricV1,
    reasons: &mut BTreeSet<ValuationReasonCodeV1>,
) -> bool {
    if !disruption.is_complete() {
        reasons.insert(ValuationReasonCodeV1::DisruptionCoveragePartial);
        return false;
    }
    if disruption.known_sum_minor_units > 0 {
        reasons.insert(ValuationReasonCodeV1::DisruptionPresent);
        return true;
    }
    false
}

fn inspect_lifecycle(
    input: &EquityValuationInputV1,
    gate: EquityValuationLifecycleGateV1,
    reasons: &mut BTreeSet<ValuationReasonCodeV1>,
) -> LifecycleAssessment {
    let lifecycle = &input.lifecycle;
    let mut eligible = true;
    if gate.require_listed && !lifecycle.listed {
        eligible = false;
        reasons.insert(ValuationReasonCodeV1::LifecycleNotListed);
    }
    if gate.require_active_instrument
        && lifecycle.instrument_lifecycle != InstrumentLifecycle::Active
    {
        eligible = false;
        reasons.insert(ValuationReasonCodeV1::LifecycleInstrumentNotActive);
    }
    if input.projection.instrument_status != InstrumentStatus::Active {
        eligible = false;
        reasons.insert(ValuationReasonCodeV1::InstrumentSpecNotActive);
    }
    if gate.require_present_market && lifecycle.market_existence != MarketExistence::Present {
        eligible = false;
        reasons.insert(ValuationReasonCodeV1::LifecycleMarketNotPresent);
    }
    if gate.require_valid_observation && lifecycle.observation_quality != ObservationQuality::Valid
    {
        eligible = false;
        reasons.insert(ValuationReasonCodeV1::LifecycleObservationNotValid);
    }
    if gate.require_mature_history && lifecycle.history_maturity != HistoryMaturity::Mature {
        eligible = false;
        reasons.insert(ValuationReasonCodeV1::LifecycleHistoryNotMature);
    }
    if gate.reject_ownership_review && lifecycle.ownership_review == OwnershipReview::Review {
        eligible = false;
        reasons.insert(ValuationReasonCodeV1::LifecycleOwnershipReview);
    }
    if gate.require_no_blockers && lifecycle.blockers_present {
        eligible = false;
        reasons.insert(ValuationReasonCodeV1::LifecycleBlockersPresent);
    }
    LifecycleAssessment { eligible }
}

fn materialize_components(
    components: &[ComponentValue],
    normalized_weights: &[i64],
) -> Result<Vec<ValuationComponentV1>, EquityValuationErrorV1> {
    if components.len() != normalized_weights.len() {
        return Err(EquityValuationErrorV1::InvalidCandidateState(
            "normalizedWeights",
        ));
    }
    let mut values = Vec::with_capacity(components.len());
    for (component, normalized_weight) in components.iter().zip(normalized_weights) {
        values.push(ValuationComponentV1::new(
            component.kind,
            component.configured_weight,
            RatePpm::from_unit_interval(*normalized_weight)
                .map_err(|_| EquityValuationErrorV1::InvalidCandidateState("normalizedWeight"))?,
            component.applied_multiple,
            component.value_range,
        )?);
    }
    Ok(values)
}

fn quality_for_confidence(
    confidence: RatePpm,
    policy: EquityValuationConfidencePolicyV1,
) -> ValuationQualityV1 {
    if confidence.ppm() >= policy.high_quality_threshold.ppm() {
        ValuationQualityV1::High
    } else if confidence.ppm() >= policy.medium_quality_threshold.ppm() {
        ValuationQualityV1::Medium
    } else {
        ValuationQualityV1::Low
    }
}

fn validate_candidate_state(
    status: ValuationCandidateStatusV1,
    quality: ValuationQualityV1,
    fair_value_range: Option<FairValueRangeV1>,
    mark_price: Option<Price>,
    components: &[ValuationComponentV1],
) -> Result<(), EquityValuationErrorV1> {
    if status == ValuationCandidateStatusV1::InsufficientData {
        if fair_value_range.is_some() || mark_price.is_some() || !components.is_empty() {
            return Err(EquityValuationErrorV1::InvalidCandidateState(
                "insufficient-data candidate cannot contain value components",
            ));
        }
        if quality != ValuationQualityV1::Insufficient {
            return Err(EquityValuationErrorV1::InvalidCandidateState(
                "insufficient-data candidate must have insufficient quality",
            ));
        }
        return Ok(());
    }
    let (Some(range), Some(mark)) = (fair_value_range, mark_price) else {
        return Err(EquityValuationErrorV1::InvalidCandidateState(
            "ready candidate requires range, mark, and components",
        ));
    };
    if components.is_empty() {
        return Err(EquityValuationErrorV1::InvalidCandidateState(
            "ready candidate requires range, mark, and components",
        ));
    }
    if !range.contains(mark) {
        return Err(EquityValuationErrorV1::InvalidCandidateState(
            "mark price must lie inside the fair-value range",
        ));
    }
    if quality == ValuationQualityV1::Insufficient {
        return Err(EquityValuationErrorV1::InvalidCandidateState(
            "ready candidate cannot have insufficient quality",
        ));
    }
    let mut normalized_weight = 0_i128;
    for component in components {
        normalized_weight = normalized_weight
            .checked_add(i128::from(component.normalized_weight.ppm()))
            .ok_or(EquityValuationErrorV1::InvalidCandidateState(
                "normalizedWeight",
            ))?;
    }
    if normalized_weight != RATIO_DENOMINATOR {
        return Err(EquityValuationErrorV1::InvalidCandidateState(
            "candidate component weights must sum to one",
        ));
    }
    Ok(())
}

fn checked_range(low: Price, base: Price, high: Price) -> Option<FairValueRangeV1> {
    let low_price = if low.raw() <= base.raw() { low } else { base };
    let capped_base = if base.raw() <= high.raw() { base } else { high };
    let base_raw = low_price.raw().max(capped_base.raw());
    let base_price = Price::from_raw(base_raw).ok()?;
    let high_raw = high.raw().max(base_price.raw());
    let high_price = Price::from_raw(high_raw).ok()?;
    FairValueRangeV1::new(low_price, base_price, high_price).ok()
}

fn price_from_ratio(numerator: i128, denominator: i128, tick_size: Price) -> Option<Price> {
    if numerator < 0 || denominator <= 0 {
        return None;
    }
    let raw = half_away_from_zero_divide(numerator, denominator)?;
    let tick = i128::from(tick_size.raw());
    let ticks = half_away_from_zero_divide(raw, tick)?;
    let quantized_ticks = if ticks <= 0 { 1 } else { ticks };
    let maximum_ticks = i128::from(MAX_PRICE_RAW).checked_div(tick)?;
    if quantized_ticks > maximum_ticks {
        return None;
    }
    let quantized_raw = quantized_ticks.checked_mul(tick)?;
    let quantized_raw = i64::try_from(quantized_raw).ok()?;
    Price::from_raw(quantized_raw).ok()
}

fn half_away_from_zero_divide(numerator: i128, denominator: i128) -> Option<i128> {
    if denominator == 0 {
        return None;
    }
    let negative = (numerator < 0) != (denominator < 0);
    let absolute_numerator = numerator.checked_abs()?;
    let absolute_denominator = denominator.checked_abs()?;
    let mut quotient = absolute_numerator.checked_div(absolute_denominator)?;
    let remainder = absolute_numerator.checked_rem(absolute_denominator)?;
    if remainder
        .checked_mul(2)
        .is_some_and(|twice| twice >= absolute_denominator)
    {
        quotient = quotient.checked_add(1)?;
    }
    if negative {
        quotient.checked_neg()
    } else {
        Some(quotient)
    }
}

fn compare_java_text(left: &str, right: &str) -> Ordering {
    let mut left_units = left.encode_utf16();
    let mut right_units = right.encode_utf16();
    loop {
        match (left_units.next(), right_units.next()) {
            (Some(left), Some(right)) => {
                let order = left.cmp(&right);
                if order != Ordering::Equal {
                    return order;
                }
            }
            (Some(_), None) => return Ordering::Greater,
            (None, Some(_)) => return Ordering::Less,
            (None, None) => return Ordering::Equal,
        }
    }
}

fn rate(ppm: i64, field: &'static str) -> Result<RatePpm, EquityValuationErrorV1> {
    RatePpm::from_ppm(ppm).map_err(|_| EquityValuationErrorV1::InvalidInput(field))
}

fn unit_rate(ppm: i64, field: &'static str) -> Result<RatePpm, EquityValuationErrorV1> {
    RatePpm::from_unit_interval(ppm).map_err(|_| EquityValuationErrorV1::InvalidInput(field))
}

fn require_unit_interval(
    value: RatePpm,
    field: &'static str,
) -> Result<(), EquityValuationErrorV1> {
    if !(0..=RATE_PPM_UNIT_DENOMINATOR).contains(&value.ppm()) {
        return Err(EquityValuationErrorV1::InvalidInput(field));
    }
    Ok(())
}

fn require_non_empty_text(value: &str, field: &'static str) -> Result<(), EquityValuationErrorV1> {
    if trim_java_whitespace(value).is_empty() {
        return Err(EquityValuationErrorV1::InvalidInput(field));
    }
    Ok(())
}

fn require_trimmed_text(
    value: &str,
    field: &'static str,
    maximum_code_units: Option<usize>,
) -> Result<String, EquityValuationErrorV1> {
    let trimmed = trim_java_whitespace(value);
    if trimmed.is_empty()
        || maximum_code_units.is_some_and(|maximum| trimmed.encode_utf16().count() > maximum)
    {
        return Err(EquityValuationErrorV1::InvalidInput(field));
    }
    Ok(trimmed.to_owned())
}

fn trim_java_whitespace(value: &str) -> &str {
    value.trim_matches(|character: char| character <= '\u{20}')
}

fn require_sha256(value: &str, field: &'static str) -> Result<(), EquityValuationErrorV1> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(EquityValuationErrorV1::InvalidInput(field));
    }
    Ok(())
}

fn compute_relative_input_hash(
    sector_trailing_pe: Option<RatePpm>,
    sector_sample_count: i32,
    index_trailing_pe: Option<RatePpm>,
    index_sample_count: i32,
) -> Result<String, EquityValuationErrorV1> {
    let mut writer = CanonicalHashWriter::new(RELATIVE_INPUT_HASH_DOMAIN)?;
    writer.update_optional_rate(sector_trailing_pe)?;
    writer.update_decimal(sector_sample_count)?;
    writer.update_optional_rate(index_trailing_pe)?;
    writer.update_decimal(index_sample_count)?;
    Ok(writer.finish())
}

fn compute_input_hash(
    projection: &EquityValuationProjectionV1,
    lifecycle: &EquityValuationLifecycleV1,
    shares_outstanding_units: i64,
    total_assets_minor_units: Option<i64>,
    total_liabilities_minor_units: Option<i64>,
    relative_context: Option<&RelativeValuationInputV1>,
) -> Result<String, EquityValuationErrorV1> {
    let mut writer = CanonicalHashWriter::new(INPUT_HASH_DOMAIN)?;
    writer.update_text(projection.projection_hash())?;
    writer.update_text(lifecycle.state_hash())?;
    writer.update_decimal(shares_outstanding_units)?;
    writer.update_optional_long(total_assets_minor_units)?;
    writer.update_optional_long(total_liabilities_minor_units)?;
    if let Some(relative) = relative_context {
        writer.update_text("relative")?;
        writer.update_text(relative.relative_input_hash())?;
    } else {
        writer.update_text("no-relative")?;
    }
    Ok(writer.finish())
}

#[allow(clippy::too_many_arguments)]
fn compute_policy_hash(
    policy_version: &str,
    earnings: Option<&EquityValuationEarningsPolicyV1>,
    revenue: Option<&EquityValuationRevenuePolicyV1>,
    book_value: Option<&EquityValuationBookValuePolicyV1>,
    relative: &EquityValuationRelativePolicyV1,
    lifecycle: &EquityValuationLifecycleGateV1,
    confidence: &EquityValuationConfidencePolicyV1,
) -> Result<String, EquityValuationErrorV1> {
    let mut writer = CanonicalHashWriter::new(POLICY_HASH_DOMAIN)?;
    writer.update_decimal(EQUITY_VALUATION_SCHEMA_VERSION)?;
    writer.update_decimal(EQUITY_VALUATION_CANONICAL_ENCODING_VERSION)?;
    writer.update_text(policy_version)?;
    if let Some(value) = earnings {
        writer.update_text("earnings")?;
        writer.update_decimal(value.base_multiple.ppm())?;
        writer.update_decimal(value.minimum_multiple.ppm())?;
        writer.update_decimal(value.maximum_multiple.ppm())?;
        writer.update_decimal(value.range_half_width.ppm())?;
        writer.update_decimal(value.weight.ppm())?;
        writer.update_decimal(value.annualization_months)?;
    } else {
        writer.update_text("no-earnings")?;
    }
    if let Some(value) = revenue {
        writer.update_text("revenue")?;
        writer.update_decimal(value.base_multiple.ppm())?;
        writer.update_decimal(value.range_half_width.ppm())?;
        writer.update_decimal(value.weight.ppm())?;
    } else {
        writer.update_text("no-revenue")?;
    }
    if let Some(value) = book_value {
        writer.update_text("book")?;
        writer.update_decimal(value.base_multiple.ppm())?;
        writer.update_decimal(value.range_half_width.ppm())?;
        writer.update_decimal(value.weight.ppm())?;
    } else {
        writer.update_text("no-book")?;
    }
    writer.update_decimal(relative.sector_weight.ppm())?;
    writer.update_decimal(relative.index_weight.ppm())?;
    writer.update_decimal(relative.minimum_sector_samples)?;
    writer.update_decimal(relative.minimum_index_samples)?;
    writer.update_boolean(lifecycle.require_listed)?;
    writer.update_boolean(lifecycle.require_active_instrument)?;
    writer.update_boolean(lifecycle.require_present_market)?;
    writer.update_boolean(lifecycle.require_valid_observation)?;
    writer.update_boolean(lifecycle.require_mature_history)?;
    writer.update_boolean(lifecycle.reject_ownership_review)?;
    writer.update_boolean(lifecycle.require_no_blockers)?;
    writer.update_decimal(confidence.base_confidence.ppm())?;
    writer.update_decimal(confidence.degraded_data_penalty.ppm())?;
    writer.update_decimal(confidence.lifecycle_penalty.ppm())?;
    writer.update_decimal(confidence.disruption_penalty.ppm())?;
    writer.update_decimal(confidence.minimum_quote_confidence.ppm())?;
    writer.update_decimal(confidence.high_quality_threshold.ppm())?;
    writer.update_decimal(confidence.medium_quality_threshold.ppm())?;
    Ok(writer.finish())
}

fn compute_component_hash(
    kind: ValuationMethodKindV1,
    configured_weight: RatePpm,
    normalized_weight: RatePpm,
    applied_multiple: RatePpm,
    value_range: FairValueRangeV1,
) -> Result<String, EquityValuationErrorV1> {
    let mut writer = CanonicalHashWriter::new(COMPONENT_HASH_DOMAIN)?;
    writer.update_text(kind.persisted_name())?;
    writer.update_decimal(configured_weight.ppm())?;
    writer.update_decimal(normalized_weight.ppm())?;
    writer.update_decimal(applied_multiple.ppm())?;
    writer.update_decimal(value_range.low.raw())?;
    writer.update_decimal(value_range.base.raw())?;
    writer.update_decimal(value_range.high.raw())?;
    Ok(writer.finish())
}

#[allow(clippy::too_many_arguments)]
fn compute_candidate_hash(
    company_id: &str,
    generation: u64,
    instrument_id: &str,
    input_hash: &str,
    projection_hash: &str,
    lifecycle_state_hash: &str,
    policy_hash: &str,
    status: ValuationCandidateStatusV1,
    quality: ValuationQualityV1,
    confidence: RatePpm,
    fair_value_range: Option<FairValueRangeV1>,
    mark_price: Option<Price>,
    components: &[ValuationComponentV1],
    reason_codes: &[ValuationReasonCodeV1],
) -> Result<String, EquityValuationErrorV1> {
    let mut writer = CanonicalHashWriter::new(CANDIDATE_HASH_DOMAIN)?;
    writer.update_decimal(EQUITY_VALUATION_SCHEMA_VERSION)?;
    writer.update_decimal(EQUITY_VALUATION_CANONICAL_ENCODING_VERSION)?;
    writer.update_text(company_id)?;
    writer.update_decimal(generation)?;
    writer.update_text(instrument_id)?;
    writer.update_text(input_hash)?;
    writer.update_text(projection_hash)?;
    writer.update_text(lifecycle_state_hash)?;
    writer.update_text(policy_hash)?;
    writer.update_text(status.persisted_name())?;
    writer.update_text(quality.persisted_name())?;
    writer.update_decimal(confidence.ppm())?;
    if let Some(range) = fair_value_range {
        writer.update_text("range")?;
        writer.update_decimal(range.low.raw())?;
        writer.update_decimal(range.base.raw())?;
        writer.update_decimal(range.high.raw())?;
    } else {
        writer.update_text("no-range")?;
    }
    if let Some(price) = mark_price {
        writer.update_text("mark")?;
        writer.update_decimal(price.raw())?;
    } else {
        writer.update_text("no-mark")?;
    }
    writer.update_decimal(components.len())?;
    for component in components {
        writer.update_text(component.component_hash())?;
    }
    writer.update_decimal(reason_codes.len())?;
    for reason in reason_codes {
        writer.update_text(reason.persisted_name())?;
    }
    Ok(writer.finish())
}

fn compute_batch_hash(
    policy_hash: &str,
    candidates: &[EquityValuationCandidateV1],
) -> Result<String, EquityValuationErrorV1> {
    let mut writer = CanonicalHashWriter::new(BATCH_HASH_DOMAIN)?;
    writer.update_text(policy_hash)?;
    writer.update_decimal(candidates.len())?;
    for candidate in candidates {
        writer.update_text(candidate.candidate_hash())?;
    }
    Ok(writer.finish())
}

/// 按既有 V1 字段顺序计算 NPC bootstrap 估值证据哈希。
pub fn compute_bootstrap_valuation_evidence_hash_v1(
    fields: &[String],
) -> Result<String, EquityValuationErrorV1> {
    compute_domain_fields_hash(NPC_EQUITY_BOOTSTRAP_VALUATION_EVIDENCE_DOMAIN_V1, fields)
}

/// 按既有 V1 字段顺序计算行业停产证据哈希。
pub fn compute_bootstrap_disruption_evidence_hash_v1(
    fields: &[String],
) -> Result<String, EquityValuationErrorV1> {
    compute_domain_fields_hash(NPC_EQUITY_BOOTSTRAP_DISRUPTION_EVIDENCE_DOMAIN_V1, fields)
}

fn compute_domain_fields_hash(
    domain: &str,
    fields: &[String],
) -> Result<String, EquityValuationErrorV1> {
    let mut writer = CanonicalHashWriter::new(domain)?;
    for field in fields {
        writer.update_text(field)?;
    }
    Ok(writer.finish())
}

struct CanonicalHashWriter {
    digest: Sha256,
}

impl CanonicalHashWriter {
    fn new(domain: &str) -> Result<Self, EquityValuationErrorV1> {
        let mut writer = Self {
            digest: Sha256::new(),
        };
        writer.update_text(domain)?;
        Ok(writer)
    }

    fn update_text(&mut self, value: &str) -> Result<(), EquityValuationErrorV1> {
        let bytes = value.as_bytes();
        let length = u32::try_from(bytes.len())
            .map_err(|_| EquityValuationErrorV1::CanonicalLengthOverflow)?;
        self.digest.update(length.to_be_bytes());
        self.digest.update(bytes);
        Ok(())
    }

    fn update_decimal<T: ToString>(&mut self, value: T) -> Result<(), EquityValuationErrorV1> {
        self.update_text(&value.to_string())
    }

    fn update_boolean(&mut self, value: bool) -> Result<(), EquityValuationErrorV1> {
        self.update_text(if value { "true" } else { "false" })
    }

    fn update_optional_rate(
        &mut self,
        value: Option<RatePpm>,
    ) -> Result<(), EquityValuationErrorV1> {
        if let Some(rate) = value {
            self.update_text("some")?;
            self.update_decimal(rate.ppm())
        } else {
            self.update_text("none")
        }
    }

    fn update_optional_long(&mut self, value: Option<i64>) -> Result<(), EquityValuationErrorV1> {
        if let Some(number) = value {
            self.update_text("some")?;
            self.update_decimal(number)
        } else {
            self.update_text("none")
        }
    }

    fn finish(self) -> String {
        const HEX: &[u8; 16] = b"0123456789abcdef";
        let digest = self.digest.finalize();
        let mut output = String::with_capacity(digest.len().saturating_mul(2));
        for byte in digest {
            output.push(char::from(HEX[usize::from(byte >> 4)]));
            output.push(char::from(HEX[usize::from(byte & 0x0f)]));
        }
        output
    }
}
