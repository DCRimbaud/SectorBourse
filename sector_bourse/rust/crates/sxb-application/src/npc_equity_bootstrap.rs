//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/npc_equity_bootstrap.rs
//! Crate：sxb-application
//!
//! 职责：
//!   从已分类经济公司构建 NPC 股票 bootstrap 计划，统一生命周期策略、目录去重、
//!   基本面估值、停产重定价、流动性策略、选择/计划证据哈希、公开市场 fallback
//!   以及 ABI114 host 市场范围和顺序。
//!
//! 边界与不变量：
//!   只消费不可变领域事实，不访问游戏 API、UI、JNI 或文件。普通计划按基本面可用优先、
//!   工具标识和公司标识排序；同一计划不得出现重复工具。价格与数量保持显式单位，
//!   所有哈希沿用冻结的 domain 与字段顺序。
//!
//! 失败语义：
//!   非法日期、股数、价格、哈希、重复工具或领域计算失败均返回稳定诊断，不产生半份计划。
//!   fallback 只在可作为公开 NPC 股票的观察市场中按稳定键选择，市场集合为空时拒绝。
//!
//! 最近修改：2026-12-21
//! SXB-RUST-FILE-HEADER:END

use crate::company_valuation_gap::CompanyValuationMetricV1;
use crate::economy_company_observation_factory::{
    project_economy_company_observations, EconomyCompanyObservationProjectionFactV1,
    EconomyCompanyObservationSourceFactV1, EconomyCompanyObservationSourceKindV1,
};
use crate::economy_company_projection::{
    create_catalog_equity_instrument_link, create_equity_instrument_link,
    select_unique_catalog_company_indices, EconomyCompanyCatalogSelectionFactV1,
    EconomyCompanyProjectionErrorV1, EconomyCompanyProjectionV1, EquityInstrumentLinkV1,
};
use crate::equity_market_liquidity_policy::project_equity_market_liquidity_policy as project_liquidity;
use crate::equity_valuation::{
    compute_bootstrap_disruption_evidence_hash_v1, compute_bootstrap_valuation_evidence_hash_v1,
    EquityValuationErrorV1, EquityValuationInputV1, EquityValuationLifecycleV1,
    EquityValuationPolicyV1, EquityValuationProjectionV1, EquityValuationServiceV1,
};
use crate::industry_disruption_valuation::IndustryDisruptionProjectionV1;
use crate::npc_equity_bootstrap_valuation::{
    evaluate_npc_equity_bootstrap_valuation_v1, NpcEquityBootstrapValuationErrorV1,
    NpcEquityBootstrapValuationPolicyV1, INDUSTRY_DISRUPTION_REPRICING_POLICY_VERSION,
};
use sha2::{Digest, Sha256};
use std::collections::BTreeSet;
use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_canonical::CanonicalWriter;
use sxb_corporate::{
    company_market_fingerprint_set_hash, company_ownership_evidence_hash, CompanyAggregationKindV1,
    CompanyCatalogEntryV1, CompanyIdentityV1, CompanyLifecyclePolicyV1, CompanyLifecycleStateV1,
    HistoryMaturity, InstrumentLifecycle, MarketExistence, ObservationQuality, OwnershipReview,
};
use sxb_types::{Price, RatePpm};

/// 默认 bootstrap 股数，单位为股。
pub const BOOTSTRAP_SHARES_OUTSTANDING_UNITS_V1: i64 = 10_000_000;
/// 普通计划投影沿用的冻结工具每手单位；fallback 仍使用调用方显式 board lot。
pub const BOOTSTRAP_PLAN_PROJECTION_LOT_SIZE_UNITS_V1: i64 = 1;

const BOOTSTRAP_POLICY_VERSION: &str = "equity-bootstrap-v1";
const SELECTION_HASH_DOMAIN: &str = "SECTOR_BOURSE_NPC_EQUITY_BOOTSTRAP_SELECTION_V1";
const PLAN_HASH_DOMAIN: &str = "SECTOR_BOURSE_NPC_EQUITY_BOOTSTRAP_PLAN_V1";
const FALLBACK_COMPANY_HASH_DOMAIN: &str = "SECTOR_BOURSE_NPC_EQUITY_FALLBACK_COMPANY_EVIDENCE_V1";
const FALLBACK_VALUATION_HASH_DOMAIN: &str =
    "SECTOR_BOURSE_NPC_EQUITY_FALLBACK_VALUATION_EVIDENCE_V1";
const DEFAULT_LIQUIDITY_RATE_PPM: i64 = 10_000;
const DEFAULT_TOTAL_SPREAD_RATE_PPM: i64 = 10_000;
const DEFAULT_MAXIMUM_DAILY_VOLUME_UNITS: i64 = 1_000_000_000;

/// bootstrap 计划错误的稳定类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum NpcEquityBootstrapErrorCodeV1 {
    /// 输入、领域依赖或哈希不满足契约。
    InvalidInput,
    /// 计划内出现重复金融工具身份。
    DuplicateInstrument,
    /// 空计划不存在主选择。
    EmptyPlan,
}

/// NPC 股票 bootstrap 输入、计算或状态错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct NpcEquityBootstrapErrorV1 {
    code: NpcEquityBootstrapErrorCodeV1,
    diagnostic_code: &'static str,
    detail: String,
}

impl NpcEquityBootstrapErrorV1 {
    fn new(
        code: NpcEquityBootstrapErrorCodeV1,
        diagnostic_code: &'static str,
        detail: impl Into<String>,
    ) -> Self {
        Self {
            code,
            diagnostic_code,
            detail: detail.into(),
        }
    }

    fn invalid(diagnostic_code: &'static str, detail: impl Into<String>) -> Self {
        Self::new(
            NpcEquityBootstrapErrorCodeV1::InvalidInput,
            diagnostic_code,
            detail,
        )
    }

    fn duplicate_instrument(instrument_id: &str) -> Self {
        Self::new(
            NpcEquityBootstrapErrorCodeV1::DuplicateInstrument,
            "SXB-NPC-BOOTSTRAP-DUPLICATE-INSTRUMENT",
            format!("bootstrap plan contains duplicate instrument {instrument_id}"),
        )
    }

    fn empty_plan() -> Self {
        Self::new(
            NpcEquityBootstrapErrorCodeV1::EmptyPlan,
            "SXB-NPC-BOOTSTRAP-EMPTY",
            "no eligible NPC equity is available for bootstrap",
        )
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> NpcEquityBootstrapErrorCodeV1 {
        self.code
    }

    /// 返回跨语言稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(&self) -> &'static str {
        self.diagnostic_code
    }

    /// 返回诊断详情。
    #[must_use]
    pub fn detail(&self) -> &str {
        &self.detail
    }
}

impl Display for NpcEquityBootstrapErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{}: {}", self.diagnostic_code, self.detail)
    }
}

impl Error for NpcEquityBootstrapErrorV1 {}

/// 单只 NPC 股票的 bootstrap 估值与流动性策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct NpcEquityBootstrapLiquidityPolicyV1 {
    daily_liquidity_rate_ppm: i64,
    total_spread_rate_ppm: i64,
    maximum_daily_volume_units: i64,
}

impl NpcEquityBootstrapLiquidityPolicyV1 {
    /// 返回无市值证据时使用的中性流动性策略。
    #[must_use]
    pub const fn defaults() -> Self {
        Self {
            daily_liquidity_rate_ppm: DEFAULT_LIQUIDITY_RATE_PPM,
            total_spread_rate_ppm: DEFAULT_TOTAL_SPREAD_RATE_PPM,
            maximum_daily_volume_units: DEFAULT_MAXIMUM_DAILY_VOLUME_UNITS,
        }
    }

    /// 返回每日流动性率，单位 ppm。
    #[must_use]
    pub const fn daily_liquidity_rate_ppm(self) -> i64 {
        self.daily_liquidity_rate_ppm
    }

    /// 返回完整买卖价差率，单位 ppm。
    #[must_use]
    pub const fn total_spread_rate_ppm(self) -> i64 {
        self.total_spread_rate_ppm
    }

    /// 返回每日数量上限。
    #[must_use]
    pub const fn maximum_daily_volume_units(self) -> i64 {
        self.maximum_daily_volume_units
    }
}

/// 一条不可变的 NPC 股票 bootstrap 选择。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct NpcEquityBootstrapSelectionV1 {
    instrument: EquityInstrumentLinkV1,
    reference_price: Price,
    shares_outstanding_units: i64,
    liquidity_policy: NpcEquityBootstrapLiquidityPolicyV1,
    fundamental_price_available: bool,
    company_evidence_hash: String,
    valuation_evidence_hash: String,
    selection_hash: String,
}

impl NpcEquityBootstrapSelectionV1 {
    /// 创建单条 bootstrap 选择并派生选择规范哈希。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        instrument: EquityInstrumentLinkV1,
        reference_price: Price,
        shares_outstanding_units: i64,
        liquidity_policy: NpcEquityBootstrapLiquidityPolicyV1,
        fundamental_price_available: bool,
        company_evidence_hash: String,
        valuation_evidence_hash: String,
    ) -> Result<Self, NpcEquityBootstrapErrorV1> {
        if shares_outstanding_units <= 0 {
            return Err(NpcEquityBootstrapErrorV1::invalid(
                "SXB-NPC-BOOTSTRAP-SHARES",
                "sharesOutstandingUnits must be positive",
            ));
        }
        require_sha256(&company_evidence_hash, "companyEvidenceHash")?;
        require_sha256(&valuation_evidence_hash, "valuationEvidenceHash")?;
        let reference_price_raw = reference_price.raw().to_string();
        let shares_outstanding_text = shares_outstanding_units.to_string();
        let daily_liquidity_text = liquidity_policy.daily_liquidity_rate_ppm.to_string();
        let total_spread_text = liquidity_policy.total_spread_rate_ppm.to_string();
        let maximum_daily_volume_text = liquidity_policy.maximum_daily_volume_units.to_string();
        let selection_hash = hash_fields(
            SELECTION_HASH_DOMAIN,
            &[
                instrument.instrument_spec.instrument_id(),
                instrument.company.company_id(),
                &reference_price_raw,
                &shares_outstanding_text,
                &daily_liquidity_text,
                &total_spread_text,
                &maximum_daily_volume_text,
                if fundamental_price_available {
                    "true"
                } else {
                    "false"
                },
                &company_evidence_hash,
                &valuation_evidence_hash,
            ],
        )?;
        Ok(Self {
            instrument,
            reference_price,
            shares_outstanding_units,
            liquidity_policy,
            fundamental_price_available,
            company_evidence_hash,
            valuation_evidence_hash,
            selection_hash,
        })
    }

    /// 返回公司到工具的不可变链接。
    #[must_use]
    pub fn instrument(&self) -> &EquityInstrumentLinkV1 {
        &self.instrument
    }

    /// 返回稳定公司编号。
    #[must_use]
    pub fn company_id(&self) -> &str {
        self.instrument.company.company_id()
    }

    /// 返回稳定工具编号。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        self.instrument.instrument_spec.instrument_id()
    }

    /// 返回初始参考价。
    #[must_use]
    pub const fn reference_price(&self) -> Price {
        self.reference_price
    }

    /// 返回 bootstrap 股数。
    #[must_use]
    pub const fn shares_outstanding_units(&self) -> i64 {
        self.shares_outstanding_units
    }

    /// 返回每日流动性策略。
    #[must_use]
    pub const fn liquidity_policy(&self) -> NpcEquityBootstrapLiquidityPolicyV1 {
        self.liquidity_policy
    }

    /// 判断参考价是否来自可用基本面 mark。
    #[must_use]
    pub const fn fundamental_price_available(&self) -> bool {
        self.fundamental_price_available
    }

    /// 返回公司和生命周期证据哈希。
    #[must_use]
    pub fn company_evidence_hash(&self) -> &str {
        &self.company_evidence_hash
    }

    /// 返回估值证据哈希。
    #[must_use]
    pub fn valuation_evidence_hash(&self) -> &str {
        &self.valuation_evidence_hash
    }

    /// 返回选择规范哈希。
    #[must_use]
    pub fn selection_hash(&self) -> &str {
        &self.selection_hash
    }
}

/// 按确定顺序保存的 NPC 股票 bootstrap 计划。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct NpcEquityBootstrapPlanV1 {
    selections: Vec<NpcEquityBootstrapSelectionV1>,
    plan_hash: String,
}

impl NpcEquityBootstrapPlanV1 {
    /// 规范化排序并创建计划，拒绝任意位置的重复工具身份。
    pub fn new(
        mut selections: Vec<NpcEquityBootstrapSelectionV1>,
    ) -> Result<Self, NpcEquityBootstrapErrorV1> {
        let mut instrument_ids = BTreeSet::new();
        for selection in &selections {
            if !instrument_ids.insert(selection.instrument_id().to_owned()) {
                return Err(NpcEquityBootstrapErrorV1::duplicate_instrument(
                    selection.instrument_id(),
                ));
            }
        }
        selections.sort_by(|left, right| {
            right
                .fundamental_price_available()
                .cmp(&left.fundamental_price_available())
                .then_with(|| compare_java_text(left.instrument_id(), right.instrument_id()))
                .then_with(|| compare_java_text(left.company_id(), right.company_id()))
        });
        let hashes = selections
            .iter()
            .map(|selection| selection.selection_hash().to_owned())
            .collect::<Vec<_>>();
        let hash_refs = hashes.iter().map(String::as_str).collect::<Vec<_>>();
        let plan_hash = hash_fields(PLAN_HASH_DOMAIN, &hash_refs)?;
        Ok(Self {
            selections,
            plan_hash,
        })
    }

    /// 返回按稳定顺序排列的选择。
    #[must_use]
    pub fn selections(&self) -> &[NpcEquityBootstrapSelectionV1] {
        &self.selections
    }

    /// 返回计划是否至少包含一条选择。
    #[must_use]
    pub fn has_selection(&self) -> bool {
        !self.selections.is_empty()
    }

    /// 返回首条选择；空计划显式拒绝。
    pub fn primary(&self) -> Result<&NpcEquityBootstrapSelectionV1, NpcEquityBootstrapErrorV1> {
        self.selections
            .first()
            .ok_or_else(NpcEquityBootstrapErrorV1::empty_plan)
    }

    /// 返回计划规范哈希。
    #[must_use]
    pub fn plan_hash(&self) -> &str {
        &self.plan_hash
    }
}

/// 为 host bootstrap 构造按配置范围选择、按工具身份排序的市场视图。
///
/// 选择子集仍严格遵循计划的冻结优先级；返回项只把工具规格中的每手股数替换为 host
/// 冻结值，选择和计划哈希保持原计划值，供 ABI114 市场元数据与原始日开共用。
/// `maximum_instrument_count=0` 表示无业务上限，返回全部合格公司；正整数是显式市场范围配置。
pub fn select_npc_equity_bootstrap_host_markets_v1(
    plan: &NpcEquityBootstrapPlanV1,
    multi_instrument_enabled: bool,
    maximum_instrument_count: u32,
    lot_size_units: i64,
) -> Result<Vec<NpcEquityBootstrapSelectionV1>, NpcEquityBootstrapErrorV1> {
    if lot_size_units <= 0 {
        return Err(NpcEquityBootstrapErrorV1::invalid(
            "SXB-NPC-BOOTSTRAP-LOT-SIZE",
            "lotSizeUnits must be positive",
        ));
    }
    let selections = plan.selections();
    let selected = if !multi_instrument_enabled {
        &selections[..selections.len().min(1)]
    } else if maximum_instrument_count == 0 {
        selections
    } else {
        let requested_count = usize::try_from(maximum_instrument_count).map_err(|_| {
            NpcEquityBootstrapErrorV1::invalid(
                "SXB-NPC-BOOTSTRAP-MARKETS",
                "maximumInstrumentCount exceeds addressable range",
            )
        })?;
        &selections[..requested_count.min(selections.len())]
    };
    let mut markets = Vec::with_capacity(selected.len());
    for selection in selected {
        let instrument = create_equity_instrument_link(
            &selection.instrument().company,
            selection.instrument().listing_game_day,
            lot_size_units,
        )
        .map_err(map_projection_error)?;
        markets.push(NpcEquityBootstrapSelectionV1::new(
            instrument,
            selection.reference_price(),
            selection.shares_outstanding_units(),
            selection.liquidity_policy(),
            selection.fundamental_price_available(),
            selection.company_evidence_hash().to_owned(),
            selection.valuation_evidence_hash().to_owned(),
        )?);
    }
    markets.sort_by(|left, right| {
        compare_java_text(left.instrument_id(), right.instrument_id())
            .then_with(|| compare_java_text(left.company_id(), right.company_id()))
    });
    Ok(markets)
}

/// 公开市场 fallback 选择所需的原始观察事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct NpcEquityBootstrapFallbackMarketFactV1 {
    /// 稳定市场标识。
    pub market_id: String,
    /// 市场所属势力原始标识。
    pub faction_id: String,
    /// 市场来源证据哈希。
    pub source_evidence_hash: String,
    /// 市场是否由玩家拥有。
    pub player_owned: bool,
    /// 从市场化工业实例观察到的原始行业 ID。
    pub observed_industry_ids: Vec<String>,
    /// 市场声明的兼容行业 ID。
    pub declared_industry_ids: Vec<String>,
}

/// 确定性选中的公开 NPC fallback 来源。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct NpcEquityBootstrapFallbackSelectionV1 {
    /// 由原始市场事实派生的公司身份。
    pub company: CompanyIdentityV1,
    /// 被选中的市场标识。
    pub market_id: String,
    /// 被选中的市场来源证据哈希。
    pub source_evidence_hash: String,
    /// 市场是否由玩家拥有；当前契约始终为非玩家市场。
    pub player_owned: bool,
}

/// 返回冻结的 bootstrap 公司生命周期策略。
pub fn bootstrap_npc_equity_lifecycle_policy_v1(
) -> Result<CompanyLifecyclePolicyV1, NpcEquityBootstrapErrorV1> {
    let unit = |value| {
        RatePpm::from_unit_interval(value).map_err(|_| {
            NpcEquityBootstrapErrorV1::invalid(
                "SXB-NPC-BOOTSTRAP-LIFECYCLE",
                "bootstrap lifecycle policy threshold is invalid",
            )
        })
    };
    CompanyLifecyclePolicyV1::new(
        1,
        1,
        BOOTSTRAP_POLICY_VERSION.to_owned(),
        1,
        0,
        0,
        unit(1_000_000)?,
        false,
        2,
        unit(1_000_000)?,
        0,
        0,
        2,
        1,
        2,
        1,
        2,
        365,
        unit(500_000)?,
        unit(200_000)?,
        2,
    )
    .map_err(|error| {
        NpcEquityBootstrapErrorV1::invalid(
            "SXB-NPC-BOOTSTRAP-LIFECYCLE",
            format!("bootstrap lifecycle policy is invalid: {error}"),
        )
    })
}

/// 把行业停产投影映射为稳定的 bootstrap 估值证据字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct NpcEquityBootstrapDisruptionFacilityEvidenceV1 {
    facility_id: String,
    monthly_income_minor_units: Option<i64>,
    effective_remaining_disrupted_days_milli: Option<i64>,
    current_remaining_lost_income_minor_units: Option<i64>,
    sixty_day_income_loss_minor_units: Option<i64>,
    one_hundred_twenty_day_income_loss_minor_units: Option<i64>,
    permanent_damage_minor_units: Option<i64>,
    restart_cost_minor_units: Option<i64>,
    reason_count: usize,
}

impl NpcEquityBootstrapDisruptionFacilityEvidenceV1 {
    /// 从已计算设施字段创建哈希证据。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        facility_id: String,
        monthly_income_minor_units: Option<i64>,
        effective_remaining_disrupted_days_milli: Option<i64>,
        current_remaining_lost_income_minor_units: Option<i64>,
        sixty_day_income_loss_minor_units: Option<i64>,
        one_hundred_twenty_day_income_loss_minor_units: Option<i64>,
        permanent_damage_minor_units: Option<i64>,
        restart_cost_minor_units: Option<i64>,
        reason_count: usize,
    ) -> Self {
        Self {
            facility_id,
            monthly_income_minor_units,
            effective_remaining_disrupted_days_milli,
            current_remaining_lost_income_minor_units,
            sixty_day_income_loss_minor_units,
            one_hundred_twenty_day_income_loss_minor_units,
            permanent_damage_minor_units,
            restart_cost_minor_units,
            reason_count,
        }
    }

    /// 返回稳定设施身份。
    #[must_use]
    pub fn facility_id(&self) -> &str {
        &self.facility_id
    }
}

/// 停产投影的 bootstrap 估价值摘要输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct NpcEquityBootstrapDisruptionEvidenceV1 {
    /// 停产现金流政策版本。
    pub policy_version: String,
    /// 按稳定顺序保留的设施证据字段。
    pub facilities: Vec<NpcEquityBootstrapDisruptionFacilityEvidenceV1>,
}

impl NpcEquityBootstrapDisruptionEvidenceV1 {
    /// 把领域停产投影映射为冻结 V1 证据字段。
    #[must_use]
    pub fn from_projection(projection: &IndustryDisruptionProjectionV1) -> Self {
        Self {
            policy_version: projection.policy_version().to_owned(),
            facilities: projection
                .facilities()
                .iter()
                .map(|facility| {
                    NpcEquityBootstrapDisruptionFacilityEvidenceV1::new(
                        facility.facility_id().to_owned(),
                        facility.monthly_income_minor_units(),
                        facility.effective_remaining_disrupted_days_milli(),
                        facility.current_remaining_lost_income_minor_units(),
                        facility.sixty_day_income_loss_minor_units(),
                        facility.one_hundred_twenty_day_income_loss_minor_units(),
                        facility.permanent_damage_minor_units(),
                        facility.restart_cost_minor_units(),
                        facility.reasons().len(),
                    )
                })
                .collect(),
        }
    }
}

/// 完整 bootstrap 估值证据哈希输入。
pub struct NpcEquityBootstrapValuationEvidenceV1<'a> {
    /// 源投影规范哈希。
    pub projection_hash: &'a str,
    /// 生命周期状态规范哈希。
    pub lifecycle_state_hash: &'a str,
    /// 估值输入规范哈希。
    pub input_hash: &'a str,
    /// 估值候选状态名称。
    pub candidate_status: &'a str,
    /// 估值候选质量名称。
    pub candidate_quality: &'a str,
    /// 估值候选规范哈希。
    pub candidate_hash: &'a str,
    /// 最终参考价 raw。
    pub reference_price_raw: i64,
    /// 可选模型市值。
    pub market_cap_credits: Option<i64>,
    /// bootstrap 估值政策哈希。
    pub bootstrap_policy_hash: &'a str,
    /// 参考价是否来自基本面 mark。
    pub fundamental_price_available: bool,
    /// 是否应用停产重定价。
    pub repricing_applied: bool,
    /// 可选停产重定价政策版本。
    pub repricing_policy_version: Option<&'a str>,
    /// 可选停产扣减。
    pub repricing_deduction_credits: Option<i64>,
    /// 停产扣减是否钳制到最小值。
    pub repricing_floored_at_minimum: bool,
    /// 可选停产证据。
    pub disruption: Option<&'a NpcEquityBootstrapDisruptionEvidenceV1>,
}

/// 按冻结 V1 字段顺序计算 bootstrap 估值证据哈希。
pub fn compute_npc_equity_bootstrap_valuation_evidence_hash_v1(
    evidence: &NpcEquityBootstrapValuationEvidenceV1<'_>,
) -> Result<String, EquityValuationErrorV1> {
    require_sha256_equity(evidence.projection_hash)?;
    require_sha256_equity(evidence.lifecycle_state_hash)?;
    require_sha256_equity(evidence.input_hash)?;
    require_sha256_equity(evidence.candidate_hash)?;
    require_sha256_equity(evidence.bootstrap_policy_hash)?;
    if Price::from_raw(evidence.reference_price_raw).is_err()
        || evidence.market_cap_credits.is_some_and(|value| value <= 0)
        || (evidence.fundamental_price_available && evidence.market_cap_credits.is_none())
    {
        return Err(EquityValuationErrorV1::InvalidInput("evidence"));
    }
    match evidence.candidate_status {
        "QUOTE_CANDIDATE" | "MARK_ONLY" | "INSUFFICIENT_DATA" => {}
        _ => return Err(EquityValuationErrorV1::InvalidInput("candidateStatus")),
    }
    match evidence.candidate_quality {
        "HIGH" | "MEDIUM" | "LOW" | "INSUFFICIENT" => {}
        _ => return Err(EquityValuationErrorV1::InvalidInput("candidateQuality")),
    }
    if evidence.repricing_applied {
        let policy_version = evidence
            .repricing_policy_version
            .filter(|value| !value.trim().is_empty())
            .ok_or(EquityValuationErrorV1::InvalidInput(
                "repricingPolicyVersion",
            ))?;
        let deduction = evidence
            .repricing_deduction_credits
            .filter(|value| *value > 0)
            .ok_or(EquityValuationErrorV1::InvalidInput(
                "repricingDeductionCredits",
            ))?;
        let disruption = evidence
            .disruption
            .ok_or(EquityValuationErrorV1::InvalidInput("disruption"))?;
        let disruption_hash = disruption_evidence_hash(disruption)?;
        let fields = vec![
            evidence.projection_hash.to_owned(),
            evidence.lifecycle_state_hash.to_owned(),
            evidence.input_hash.to_owned(),
            evidence.candidate_status.to_owned(),
            evidence.candidate_quality.to_owned(),
            evidence.reference_price_raw.to_string(),
            evidence.market_cap_credits.unwrap_or(0).to_string(),
            evidence.bootstrap_policy_hash.to_owned(),
            evidence.fundamental_price_available.to_string(),
            policy_version.to_owned(),
            deduction.to_string(),
            evidence.repricing_floored_at_minimum.to_string(),
            disruption_hash,
        ];
        return compute_bootstrap_valuation_evidence_hash_v1(&fields);
    }
    if evidence.repricing_policy_version.is_some() || evidence.repricing_deduction_credits.is_some()
    {
        return Err(EquityValuationErrorV1::InvalidInput("repricing"));
    }
    let fields = vec![
        evidence.projection_hash.to_owned(),
        evidence.lifecycle_state_hash.to_owned(),
        evidence.input_hash.to_owned(),
        evidence.candidate_status.to_owned(),
        evidence.candidate_quality.to_owned(),
        evidence.reference_price_raw.to_string(),
        evidence.market_cap_credits.unwrap_or(0).to_string(),
        evidence.bootstrap_policy_hash.to_owned(),
        evidence.fundamental_price_available.to_string(),
    ];
    compute_bootstrap_valuation_evidence_hash_v1(&fields)
}

fn disruption_evidence_hash(
    disruption: &NpcEquityBootstrapDisruptionEvidenceV1,
) -> Result<String, EquityValuationErrorV1> {
    if disruption.policy_version.trim().is_empty() {
        return Err(EquityValuationErrorV1::InvalidInput(
            "disruptionPolicyVersion",
        ));
    }
    let mut fields = Vec::with_capacity(
        disruption
            .facilities
            .len()
            .saturating_mul(9)
            .saturating_add(2),
    );
    fields.push(disruption.policy_version.clone());
    fields.push(disruption.facilities.len().to_string());
    for facility in &disruption.facilities {
        if facility.facility_id.trim().is_empty()
            || [
                facility.monthly_income_minor_units,
                facility.effective_remaining_disrupted_days_milli,
                facility.current_remaining_lost_income_minor_units,
                facility.sixty_day_income_loss_minor_units,
                facility.one_hundred_twenty_day_income_loss_minor_units,
                facility.permanent_damage_minor_units,
                facility.restart_cost_minor_units,
            ]
            .into_iter()
            .flatten()
            .any(|value| value < 0)
        {
            return Err(EquityValuationErrorV1::InvalidInput("disruption"));
        }
        fields.push(facility.facility_id.clone());
        fields.push(optional_long_text(facility.monthly_income_minor_units));
        fields.push(optional_long_text(
            facility.effective_remaining_disrupted_days_milli,
        ));
        fields.push(optional_long_text(
            facility.current_remaining_lost_income_minor_units,
        ));
        fields.push(optional_long_text(
            facility.sixty_day_income_loss_minor_units,
        ));
        fields.push(optional_long_text(
            facility.one_hundred_twenty_day_income_loss_minor_units,
        ));
        fields.push(optional_long_text(facility.permanent_damage_minor_units));
        fields.push(optional_long_text(facility.restart_cost_minor_units));
        fields.push(facility.reason_count.to_string());
    }
    compute_bootstrap_disruption_evidence_hash_v1(&fields)
}

/// 规划全部合资格 NPC 股票的 bootstrap 计划。
pub fn plan_npc_equity_bootstrap_v1(
    projections: &[EconomyCompanyProjectionV1],
    disruptions_by_instrument: &std::collections::BTreeMap<String, IndustryDisruptionProjectionV1>,
    catalog: &[CompanyCatalogEntryV1],
    listing_game_day: i64,
    fallback_price: Price,
    shares_outstanding_units: i64,
    valuation_policy: NpcEquityBootstrapValuationPolicyV1,
) -> Result<NpcEquityBootstrapPlanV1, NpcEquityBootstrapErrorV1> {
    validate_plan_inputs(listing_game_day, shares_outstanding_units)?;
    let selection_facts = projections
        .iter()
        .map(|projection| EconomyCompanyCatalogSelectionFactV1 {
            company: projection.company.clone(),
            income_known_sum_minor_units: projection.income.known_sum_minor_units,
            projection_hash: projection.projection_hash.clone(),
        })
        .collect::<Vec<_>>();
    let selected_indices = select_unique_catalog_company_indices(&selection_facts, catalog)
        .map_err(map_projection_error)?;
    let equity_policy = EquityValuationPolicyV1::default_policy().map_err(map_equity_error)?;
    let lifecycle_policy = bootstrap_npc_equity_lifecycle_policy_v1()?;
    let mut selections = Vec::with_capacity(selected_indices.len());
    for index in selected_indices {
        let projection = projections.get(index).ok_or_else(|| {
            NpcEquityBootstrapErrorV1::invalid(
                "SXB-NPC-BOOTSTRAP-SELECTION",
                "selected projection index is out of range",
            )
        })?;
        let observations = observations_for_projection(projection)?;
        let lifecycle = lifecycle_state(
            projection,
            &observations,
            &lifecycle_policy,
            listing_game_day,
        )?;
        let valuation_lifecycle =
            EquityValuationLifecycleV1::try_from(&lifecycle).map_err(map_equity_error)?;
        let valuation_projection =
            EquityValuationProjectionV1::try_from(projection).map_err(map_equity_error)?;
        let input = EquityValuationInputV1::new(
            valuation_projection,
            valuation_lifecycle,
            shares_outstanding_units,
            None,
            None,
            None,
        )
        .map_err(map_equity_error)?;
        let candidate = EquityValuationServiceV1::new(equity_policy.clone())
            .evaluate(&input)
            .map_err(map_equity_error)?;
        let disruption =
            disruptions_by_instrument.get(projection.instrument.instrument_spec.instrument_id());
        let valuation = evaluate_npc_equity_bootstrap_valuation_v1(
            valuation_policy,
            valuation_sector_role(projection.role)?,
            valuation_metric(
                projection.income.known_sum_minor_units,
                projection.income.source_count,
                projection.income.present_source_count,
                "income",
            )?,
            valuation_metric(
                projection.upkeep.known_sum_minor_units,
                projection.upkeep.source_count,
                projection.upkeep.present_source_count,
                "upkeep",
            )?,
            projection.instrument.instrument_spec.tick_size(),
            disruption.is_some_and(IndustryDisruptionProjectionV1::fully_complete),
            disruption.and_then(IndustryDisruptionProjectionV1::known_total_exposure_minor_units),
            shares_outstanding_units,
            candidate.mark_price().is_some(),
        )
        .map_err(map_valuation_error)?;
        let liquidity_policy = liquidity_policy(projection, valuation.market_cap_credits())?;
        let fundamental_price = valuation.fundamental_reference_price();
        let reference_price = fundamental_price.unwrap_or(fallback_price);
        let fundamental_price_available = fundamental_price.is_some();
        let disruption_evidence =
            disruption.map(NpcEquityBootstrapDisruptionEvidenceV1::from_projection);
        let valuation_evidence_hash = compute_npc_equity_bootstrap_valuation_evidence_hash_v1(
            &NpcEquityBootstrapValuationEvidenceV1 {
                projection_hash: candidate.projection_hash(),
                lifecycle_state_hash: candidate.lifecycle_state_hash(),
                input_hash: candidate.input_hash(),
                candidate_status: candidate.status().persisted_name(),
                candidate_quality: candidate.quality().persisted_name(),
                candidate_hash: candidate.candidate_hash(),
                reference_price_raw: reference_price.raw(),
                market_cap_credits: valuation.market_cap_credits(),
                bootstrap_policy_hash: valuation.policy_hash(),
                fundamental_price_available,
                repricing_applied: valuation.repricing_applied(),
                repricing_policy_version: valuation
                    .repricing_applied()
                    .then_some(INDUSTRY_DISRUPTION_REPRICING_POLICY_VERSION),
                repricing_deduction_credits: valuation.repricing_deduction_credits(),
                repricing_floored_at_minimum: valuation.repricing_floored_at_minimum(),
                disruption: disruption_evidence.as_ref(),
            },
        )
        .map_err(map_equity_error)?;
        selections.push(NpcEquityBootstrapSelectionV1::new(
            projection.instrument.clone(),
            reference_price,
            shares_outstanding_units,
            liquidity_policy,
            fundamental_price_available,
            candidate.lifecycle_state_hash().to_owned(),
            valuation_evidence_hash,
        )?);
    }
    NpcEquityBootstrapPlanV1::new(selections)
}

/// 按公开市场观察选择唯一 fallback 来源。
pub fn select_npc_equity_bootstrap_fallback_v1(
    markets: &[NpcEquityBootstrapFallbackMarketFactV1],
) -> Result<NpcEquityBootstrapFallbackSelectionV1, NpcEquityBootstrapErrorV1> {
    let mut candidates: Vec<(String, NpcEquityBootstrapFallbackSelectionV1)> = Vec::new();
    for market in markets {
        if market.player_owned {
            continue;
        }
        let generated_sector;
        let sectors: &[String] = if !market.observed_industry_ids.is_empty() {
            &market.observed_industry_ids
        } else if !market.declared_industry_ids.is_empty() {
            &market.declared_industry_ids
        } else {
            generated_sector = format!("market-{}", market.market_id);
            std::slice::from_ref(&generated_sector)
        };
        for sector in sectors {
            let normalized_sector = normalize_identifier(sector);
            let normalized_faction = normalize_identifier(&market.faction_id);
            let digest = short_hash(&[
                market.faction_id.as_str(),
                market.market_id.as_str(),
                normalized_sector.as_str(),
            ]);
            let company = CompanyIdentityV1::new(
                CompanyAggregationKindV1::FactionSectorConsortium,
                normalized_faction,
                normalized_sector.clone(),
                None,
                0,
                format!("sxb.company.equity.{digest}"),
            )
            .map_err(|error| {
                NpcEquityBootstrapErrorV1::invalid(
                    "SXB-NPC-BOOTSTRAP-FALLBACK-COMPANY",
                    format!("fallback company identity is invalid: {error}"),
                )
            })?;
            let key = format!("{}\0{}", market.market_id, normalized_sector);
            let selection = NpcEquityBootstrapFallbackSelectionV1 {
                company,
                market_id: market.market_id.clone(),
                source_evidence_hash: market.source_evidence_hash.clone(),
                player_owned: market.player_owned,
            };
            if let Some(existing) = candidates
                .iter_mut()
                .find(|(existing_key, _)| existing_key == &key)
            {
                existing.1 = selection;
            } else {
                candidates.push((key, selection));
            }
        }
    }
    if candidates.is_empty() {
        return Err(NpcEquityBootstrapErrorV1::invalid(
            "SXB-NPC-BOOTSTRAP-FALLBACK-MARKETS",
            "no public NPC market is available for fallback",
        ));
    }
    candidates.sort_by(|left, right| compare_java_text(&left.0, &right.0));
    let selected = candidates
        .into_iter()
        .next()
        .map(|(_, selection)| selection)
        .ok_or_else(|| {
            NpcEquityBootstrapErrorV1::invalid(
                "SXB-NPC-BOOTSTRAP-FALLBACK-MARKETS",
                "no public NPC market is available for fallback",
            )
        })?;
    require_sha256(&selected.source_evidence_hash, "sourceEvidenceHash")?;
    Ok(selected)
}

/// 为确定的公开 NPC 市场公司创建显式非基本面 fallback 计划。
#[allow(clippy::too_many_arguments)]
pub fn fallback_npc_equity_bootstrap_v1(
    company: &CompanyIdentityV1,
    catalog: &[CompanyCatalogEntryV1],
    listing_game_day: i64,
    fallback_price: Price,
    shares_outstanding_units: i64,
    lot_size_units: i64,
    source_evidence_hash: &str,
) -> Result<NpcEquityBootstrapPlanV1, NpcEquityBootstrapErrorV1> {
    if listing_game_day < 0 {
        return Err(NpcEquityBootstrapErrorV1::invalid(
            "SXB-NPC-BOOTSTRAP-DAY",
            "listingGameDay must be non-negative",
        ));
    }
    if shares_outstanding_units <= 0 {
        return Err(NpcEquityBootstrapErrorV1::invalid(
            "SXB-NPC-BOOTSTRAP-SHARES",
            "sharesOutstandingUnits must be positive",
        ));
    }
    if lot_size_units <= 0 {
        return Err(NpcEquityBootstrapErrorV1::invalid(
            "SXB-NPC-BOOTSTRAP-LOT-SIZE",
            "lotSizeUnits must be positive",
        ));
    }
    require_sha256(source_evidence_hash, "sourceEvidenceHash")?;
    let instrument =
        create_catalog_equity_instrument_link(company, catalog, listing_game_day, lot_size_units)
            .map_err(map_projection_error)?;
    let effective_company = &instrument.company;
    let company_evidence_hash = hash_fields(
        FALLBACK_COMPANY_HASH_DOMAIN,
        &[
            effective_company.company_id(),
            source_evidence_hash,
            &listing_game_day.to_string(),
        ],
    )?;
    let valuation_evidence_hash = hash_fields(
        FALLBACK_VALUATION_HASH_DOMAIN,
        &[
            effective_company.company_id(),
            &fallback_price.raw().to_string(),
            &shares_outstanding_units.to_string(),
            source_evidence_hash,
        ],
    )?;
    NpcEquityBootstrapPlanV1::new(vec![NpcEquityBootstrapSelectionV1::new(
        instrument,
        fallback_price,
        shares_outstanding_units,
        NpcEquityBootstrapLiquidityPolicyV1::defaults(),
        false,
        company_evidence_hash,
        valuation_evidence_hash,
    )?])
}

fn validate_plan_inputs(
    listing_game_day: i64,
    shares_outstanding_units: i64,
) -> Result<(), NpcEquityBootstrapErrorV1> {
    if listing_game_day < 0 {
        return Err(NpcEquityBootstrapErrorV1::invalid(
            "SXB-NPC-BOOTSTRAP-DAY",
            "listingGameDay must be non-negative",
        ));
    }
    if shares_outstanding_units <= 0 {
        return Err(NpcEquityBootstrapErrorV1::invalid(
            "SXB-NPC-BOOTSTRAP-SHARES",
            "sharesOutstandingUnits must be positive",
        ));
    }
    Ok(())
}

fn observations_for_projection(
    projection: &EconomyCompanyProjectionV1,
) -> Result<Vec<sxb_corporate::CompanyMarketObservationV1>, NpcEquityBootstrapErrorV1> {
    let fact = EconomyCompanyObservationProjectionFactV1 {
        company_id: projection.company.company_id().to_owned(),
        faction_id: projection.company.faction_id().to_owned(),
        normalized_sector: projection.company.normalized_sector().to_owned(),
        income_known_sum_minor_units: projection.income.known_sum_minor_units,
        sources: projection
            .sources
            .iter()
            .map(|source| EconomyCompanyObservationSourceFactV1 {
                market_id: source.market_id.clone(),
                classification_hash: source.classification_hash.clone(),
                kind: match source.kind {
                    crate::economy_company_projection::EconomyIndustryKindV1::Industry => {
                        EconomyCompanyObservationSourceKindV1::Industry
                    }
                    crate::economy_company_projection::EconomyIndustryKindV1::Structure => {
                        EconomyCompanyObservationSourceKindV1::Structure
                    }
                    crate::economy_company_projection::EconomyIndustryKindV1::Other => {
                        EconomyCompanyObservationSourceKindV1::Other
                    }
                    crate::economy_company_projection::EconomyIndustryKindV1::Unknown => {
                        EconomyCompanyObservationSourceKindV1::Unknown
                    }
                },
                player_owned: source.operational_evidence.player_owned,
                functional: source.operational_evidence.functional,
                disrupted: source.operational_evidence.disrupted,
            })
            .collect(),
    };
    project_economy_company_observations(&fact).map_err(|error| {
        NpcEquityBootstrapErrorV1::invalid(
            "SXB-NPC-BOOTSTRAP-OBSERVATION",
            format!("company observation projection failed: {error:?}"),
        )
    })
}

fn lifecycle_state(
    projection: &EconomyCompanyProjectionV1,
    observations: &[sxb_corporate::CompanyMarketObservationV1],
    policy: &CompanyLifecyclePolicyV1,
    listing_game_day: i64,
) -> Result<CompanyLifecycleStateV1, NpcEquityBootstrapErrorV1> {
    let economic_flow_proxy = u64::try_from(projection.income.known_sum_minor_units.max(0))
        .map_err(|_| {
            NpcEquityBootstrapErrorV1::invalid(
                "SXB-NPC-BOOTSTRAP-LIFECYCLE",
                "economicFlowProxy is outside u64 range",
            )
        })?;
    let asset_proxy_value = projection
        .upkeep
        .known_sum_minor_units
        .max(0)
        .checked_mul(12)
        .unwrap_or(i64::MAX);
    let asset_proxy = u64::try_from(asset_proxy_value).map_err(|_| {
        NpcEquityBootstrapErrorV1::invalid(
            "SXB-NPC-BOOTSTRAP-LIFECYCLE",
            "assetProxy is outside u64 range",
        )
    })?;
    let covered_market_ids = observations
        .iter()
        .map(|observation| observation.market_id().to_owned())
        .collect::<Vec<_>>();
    let market_fingerprint_set_hash =
        company_market_fingerprint_set_hash(observations).map_err(|error| {
            NpcEquityBootstrapErrorV1::invalid(
                "SXB-NPC-BOOTSTRAP-LIFECYCLE",
                format!("market fingerprint set failed: {error}"),
            )
        })?;
    let ownership_evidence_hash =
        company_ownership_evidence_hash(observations).map_err(|error| {
            NpcEquityBootstrapErrorV1::invalid(
                "SXB-NPC-BOOTSTRAP-LIFECYCLE",
                format!("ownership evidence failed: {error}"),
            )
        })?;
    let coverage = RatePpm::from_unit_interval(1_000_000).map_err(|_| {
        NpcEquityBootstrapErrorV1::invalid(
            "SXB-NPC-BOOTSTRAP-LIFECYCLE",
            "full coverage rate is invalid",
        )
    })?;
    CompanyLifecycleStateV1::new(
        projection.company.clone(),
        MarketExistence::Present,
        ObservationQuality::Valid,
        HistoryMaturity::ColdStart,
        OwnershipReview::None,
        InstrumentLifecycle::Active,
        true,
        1,
        1,
        1,
        0,
        0,
        1,
        0,
        listing_game_day,
        Some(projection.projection_hash.clone()),
        market_fingerprint_set_hash,
        ownership_evidence_hash,
        coverage,
        economic_flow_proxy,
        asset_proxy,
        covered_market_ids,
        observations.to_vec(),
        Vec::new(),
        Vec::new(),
        policy.policy_hash().to_owned(),
    )
    .map_err(|error| {
        NpcEquityBootstrapErrorV1::invalid(
            "SXB-NPC-BOOTSTRAP-LIFECYCLE",
            format!("bootstrap lifecycle state is invalid: {error}"),
        )
    })
}

fn liquidity_policy(
    projection: &EconomyCompanyProjectionV1,
    market_cap_credits: Option<i64>,
) -> Result<NpcEquityBootstrapLiquidityPolicyV1, NpcEquityBootstrapErrorV1> {
    let Some(market_cap_credits) = market_cap_credits else {
        return Ok(NpcEquityBootstrapLiquidityPolicyV1::defaults());
    };
    let market_count = projection
        .sources
        .iter()
        .map(|source| source.market_id.as_str())
        .collect::<BTreeSet<_>>()
        .len();
    let market_count = u32::try_from(market_count).map_err(|_| {
        NpcEquityBootstrapErrorV1::invalid(
            "SXB-NPC-BOOTSTRAP-LIQUIDITY",
            "market count is outside u32 range",
        )
    })?;
    let projected = project_liquidity(
        market_cap_credits,
        projection.income.known_sum_minor_units,
        projection.upkeep.known_sum_minor_units,
        projection.disruption.known_sum_minor_units,
        market_count,
    )
    .map_err(|error| {
        NpcEquityBootstrapErrorV1::invalid(
            error.diagnostic_code(),
            "liquidity policy projection failed",
        )
    })?;
    Ok(NpcEquityBootstrapLiquidityPolicyV1 {
        daily_liquidity_rate_ppm: projected.daily_liquidity_rate_ppm,
        total_spread_rate_ppm: projected.total_spread_rate_ppm,
        maximum_daily_volume_units: projected.maximum_daily_volume_units,
    })
}

fn valuation_sector_role(
    role: crate::economy_sector_classifier::EconomySectorRoleV1,
) -> Result<crate::company_valuation_gap::CompanyValuationSectorRoleV1, NpcEquityBootstrapErrorV1> {
    use crate::company_valuation_gap::CompanyValuationSectorRoleV1 as Target;
    use crate::economy_sector_classifier::EconomySectorRoleV1 as Source;
    Ok(match role {
        Source::Productive => Target::Productive,
        Source::Processing => Target::Processing,
        Source::Manufacturing => Target::Manufacturing,
        Source::Logistics => Target::Logistics,
        Source::Services => Target::Services,
        Source::Defense => Target::Defense,
        Source::Governance => Target::Governance,
        Source::Social => Target::Social,
        Source::CapitalProject => Target::CapitalProject,
        Source::Research => Target::Research,
        Source::Finance => Target::Finance,
        Source::Unclassified => {
            return Err(NpcEquityBootstrapErrorV1::invalid(
                "SXB-NPC-BOOTSTRAP-ROLE",
                "bootstrap projections cannot use an unclassified sector role",
            ))
        }
    })
}

fn valuation_metric(
    known_sum_minor_units: i64,
    source_count: i32,
    present_source_count: i32,
    label: &'static str,
) -> Result<CompanyValuationMetricV1, NpcEquityBootstrapErrorV1> {
    let source_count = u32::try_from(source_count)
        .map_err(|_| NpcEquityBootstrapErrorV1::invalid("SXB-NPC-BOOTSTRAP-METRIC", label))?;
    let present_source_count = u32::try_from(present_source_count)
        .map_err(|_| NpcEquityBootstrapErrorV1::invalid("SXB-NPC-BOOTSTRAP-METRIC", label))?;
    CompanyValuationMetricV1::new(known_sum_minor_units, source_count, present_source_count)
        .map_err(|_| NpcEquityBootstrapErrorV1::invalid("SXB-NPC-BOOTSTRAP-METRIC", label))
}

fn hash_fields(domain: &str, fields: &[&str]) -> Result<String, NpcEquityBootstrapErrorV1> {
    let mut writer = CanonicalWriter::new(domain).map_err(|error| {
        NpcEquityBootstrapErrorV1::invalid("SXB-NPC-BOOTSTRAP-HASH", error.to_string())
    })?;
    for field in fields {
        writer.text(field).map_err(|error| {
            NpcEquityBootstrapErrorV1::invalid("SXB-NPC-BOOTSTRAP-HASH", error.to_string())
        })?;
    }
    Ok(writer.finish_hex())
}

fn short_hash(values: &[&str]) -> String {
    let mut digest = Sha256::new();
    for value in values {
        let length = u32::try_from(value.len()).unwrap_or(u32::MAX);
        digest.update(length.to_be_bytes());
        digest.update(value.as_bytes());
    }
    lower_hex(&digest.finalize())[..24].to_owned()
}

fn lower_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut output = String::with_capacity(bytes.len().saturating_mul(2));
    for byte in bytes {
        output.push(char::from(HEX[usize::from(byte >> 4)]));
        output.push(char::from(HEX[usize::from(byte & 0x0f)]));
    }
    output
}

fn normalize_identifier(value: &str) -> String {
    let mut normalized = String::new();
    for character in value.to_lowercase().chars() {
        if character.is_ascii_lowercase() || character.is_ascii_digit() {
            normalized.push(character);
        } else if !normalized.ends_with('-') {
            normalized.push('-');
        }
    }
    let trimmed = normalized.trim_matches('-');
    let fallback = if trimmed.is_empty() {
        "sector"
    } else {
        trimmed
    };
    fallback.chars().take(96).collect()
}

fn optional_long_text(value: Option<i64>) -> String {
    value.map_or_else(|| "none".to_owned(), |number| number.to_string())
}

fn require_sha256(value: &str, field: &'static str) -> Result<(), NpcEquityBootstrapErrorV1> {
    if value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        Ok(())
    } else {
        Err(NpcEquityBootstrapErrorV1::invalid(
            "SXB-NPC-BOOTSTRAP-HASH",
            format!("{field} must be a lower-case SHA-256 hash"),
        ))
    }
}

fn require_sha256_equity(value: &str) -> Result<(), EquityValuationErrorV1> {
    if value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        Ok(())
    } else {
        Err(EquityValuationErrorV1::InvalidInput("hash"))
    }
}

fn compare_java_text(left: &str, right: &str) -> std::cmp::Ordering {
    let mut left_units = left.encode_utf16();
    let mut right_units = right.encode_utf16();
    loop {
        match (left_units.next(), right_units.next()) {
            (Some(left), Some(right)) => {
                let order = left.cmp(&right);
                if order != std::cmp::Ordering::Equal {
                    return order;
                }
            }
            (Some(_), None) => return std::cmp::Ordering::Greater,
            (None, Some(_)) => return std::cmp::Ordering::Less,
            (None, None) => return std::cmp::Ordering::Equal,
        }
    }
}

fn map_projection_error(error: EconomyCompanyProjectionErrorV1) -> NpcEquityBootstrapErrorV1 {
    NpcEquityBootstrapErrorV1::invalid(error.diagnostic_code(), error.to_string())
}

fn map_equity_error(error: EquityValuationErrorV1) -> NpcEquityBootstrapErrorV1 {
    NpcEquityBootstrapErrorV1::invalid(error.diagnostic_code(), error.to_string())
}

fn map_valuation_error(error: NpcEquityBootstrapValuationErrorV1) -> NpcEquityBootstrapErrorV1 {
    NpcEquityBootstrapErrorV1::invalid(error.diagnostic_code(), format!("{error:?}"))
}
