//! 期限化产业停产现金流暴露与差分重估引擎。
//!
//! 职责：把显式设施证据或行业观察投影为覆盖感知的停产暴露，并只按期限、永久损伤和
//! 重启成本变化计算相邻投影之间的差分。
//! 边界：不读取价格、市值、游戏 API 或持久化状态；缺失证据保持不可用，不以零补齐。
//! 失败语义：非法标识、负金额、重复设施、覆盖缺失和定点溢出均返回稳定错误，不产生半结果。

use std::collections::{BTreeMap, BTreeSet};
use std::fmt::{Display, Formatter};

/// 当前停产现金流政策的规范版本。
pub const INDUSTRY_DISRUPTION_POLICY_VERSION_V1: &str = "industry-disruption-cashflow-v1";
/// 月收入换算口径；不按实际月份天数变化。
pub const DAYS_PER_MONTH_V1: i64 = 30;
/// 剩余期限内部单位。
pub const MILLI_DAYS_PER_DAY_V1: i64 = 1_000;
/// 一日场景期限。
pub const ONE_DAY_MILLI_V1: i64 = MILLI_DAYS_PER_DAY_V1;
/// 六十日场景期限。
pub const SIXTY_DAY_MILLI_V1: i64 = 60 * MILLI_DAYS_PER_DAY_V1;
/// 一百二十日场景期限。
pub const ONE_HUNDRED_TWENTY_DAY_MILLI_V1: i64 = 120 * MILLI_DAYS_PER_DAY_V1;

const DENOMINATOR_V1: i128 = (DAYS_PER_MONTH_V1 as i128) * (MILLI_DAYS_PER_DAY_V1 as i128);
const IDENTIFIER_LIMIT_V1: usize = 256;

/// 停产估值错误的稳定类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum IndustryDisruptionErrorCodeV1 {
    /// 标识符、文本或布尔/可选字段组合非法。
    InvalidInput,
    /// 已知金额或期限为负。
    NegativeValue,
    /// 同一投影中出现重复设施身份。
    DuplicateFacility,
    /// 分类批次出现重复分类哈希。
    DuplicateClassification,
    /// 公司投影要求的来源分类未被批次覆盖。
    CoverageMissing,
    /// 公司投影批次出现重复证券标识。
    DuplicateInstrument,
    /// 受检整数运算溢出。
    ArithmeticOverflow,
}

impl IndustryDisruptionErrorCodeV1 {
    /// 返回跨语言稳定的诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput => "SXB-DISRUPTION-INPUT",
            Self::NegativeValue => "SXB-DISRUPTION-NEGATIVE",
            Self::DuplicateFacility => "SXB-DISRUPTION-FACILITY-DUPLICATE",
            Self::DuplicateClassification => "SXB-DISRUPTION-CLASSIFICATION-DUPLICATE",
            Self::CoverageMissing => "SXB-DISRUPTION-COVERAGE",
            Self::DuplicateInstrument => "SXB-DISRUPTION-INSTRUMENT-DUPLICATE",
            Self::ArithmeticOverflow => "SXB-DISRUPTION-OVERFLOW",
        }
    }
}

/// 停产估值失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IndustryDisruptionErrorV1 {
    code: IndustryDisruptionErrorCodeV1,
    diagnostic: String,
}

impl IndustryDisruptionErrorV1 {
    fn new(code: IndustryDisruptionErrorCodeV1, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> IndustryDisruptionErrorCodeV1 {
        self.code
    }

    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(&self) -> &'static str {
        self.code.diagnostic_code()
    }

    /// 返回诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for IndustryDisruptionErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{}: {}", self.diagnostic_code(), self.diagnostic)
    }
}

impl std::error::Error for IndustryDisruptionErrorV1 {}

/// 单个设施的期限化停产估值输入证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IndustryDisruptionFacilityEvidenceV1 {
    facility_id: String,
    monthly_income_minor_units: Option<i64>,
    remaining_disrupted_days_milli: Option<i64>,
    permanent_damage_minor_units: Option<i64>,
    restart_cost_minor_units: Option<i64>,
    functional: bool,
    disrupted: bool,
}

impl IndustryDisruptionFacilityEvidenceV1 {
    /// 创建经边界校验的设施证据。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        facility_id: String,
        monthly_income_minor_units: Option<i64>,
        remaining_disrupted_days_milli: Option<i64>,
        permanent_damage_minor_units: Option<i64>,
        restart_cost_minor_units: Option<i64>,
        functional: bool,
        disrupted: bool,
    ) -> Result<Self, IndustryDisruptionErrorV1> {
        let facility_id = require_identifier(&facility_id, "facilityId")?;
        Ok(Self {
            facility_id,
            monthly_income_minor_units: require_non_negative(
                monthly_income_minor_units,
                "monthlyIncomeMinorUnits",
            )?,
            remaining_disrupted_days_milli: require_non_negative(
                remaining_disrupted_days_milli,
                "remainingDisruptedDaysMilli",
            )?,
            permanent_damage_minor_units: require_non_negative(
                permanent_damage_minor_units,
                "permanentDamageMinorUnits",
            )?,
            restart_cost_minor_units: require_non_negative(
                restart_cost_minor_units,
                "restartCostMinorUnits",
            )?,
            functional,
            disrupted,
        })
    }

    /// 返回设施稳定身份。
    #[must_use]
    pub fn facility_id(&self) -> &str {
        &self.facility_id
    }

    /// 返回可选月收入，单位万分之一信用点。
    #[must_use]
    pub const fn monthly_income_minor_units(&self) -> Option<i64> {
        self.monthly_income_minor_units
    }

    /// 返回可选剩余中断期限，单位千分之一日。
    #[must_use]
    pub const fn remaining_disrupted_days_milli(&self) -> Option<i64> {
        self.remaining_disrupted_days_milli
    }

    /// 返回可选永久损伤金额。
    #[must_use]
    pub const fn permanent_damage_minor_units(&self) -> Option<i64> {
        self.permanent_damage_minor_units
    }

    /// 返回可选重启成本。
    #[must_use]
    pub const fn restart_cost_minor_units(&self) -> Option<i64> {
        self.restart_cost_minor_units
    }

    /// 返回设施是否具有功能证据。
    #[must_use]
    pub const fn functional(&self) -> bool {
        self.functional
    }

    /// 返回设施是否被标记为中断。
    #[must_use]
    pub const fn disrupted(&self) -> bool {
        self.disrupted
    }
}

/// 单条真实行业观察中参与停产现金流估值的证据字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IndustryDisruptionObservationV1 {
    /// 源市场标识。
    pub market_id: String,
    /// 源行业标识。
    pub industry_id: String,
    /// 可选月收入。
    pub monthly_income_minor_units: Option<i64>,
    /// 可选剩余中断期限。
    pub remaining_disrupted_days_milli: Option<i64>,
    /// 可选永久损伤金额。
    pub permanent_damage_minor_units: Option<i64>,
    /// 可选重启成本。
    pub restart_cost_minor_units: Option<i64>,
    /// 源运行证据中的 functional 标志。
    pub functional: bool,
    /// 源运行证据中的 disrupted 标志。
    pub disrupted: bool,
}

impl IndustryDisruptionObservationV1 {
    /// 将行业观察映射为设施证据；设施身份固定为 `marketId:industryId`。
    pub fn into_facility_evidence(
        self,
    ) -> Result<IndustryDisruptionFacilityEvidenceV1, IndustryDisruptionErrorV1> {
        let market_id = require_identifier(&self.market_id, "marketId")?;
        let industry_id = require_identifier(&self.industry_id, "industryId")?;
        IndustryDisruptionFacilityEvidenceV1::new(
            format!("{market_id}:{industry_id}"),
            self.monthly_income_minor_units,
            self.remaining_disrupted_days_milli,
            self.permanent_damage_minor_units,
            self.restart_cost_minor_units,
            self.functional,
            self.disrupted,
        )
    }
}

/// 单条分类结果中停产估值所需的稳定哈希与观察。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IndustryDisruptionClassificationV1 {
    /// 分类结果规范哈希。
    pub classification_hash: String,
    /// 分类保留的原始行业观察。
    pub observation: IndustryDisruptionObservationV1,
}

/// 公司投影中停产估值所需的证券身份与来源分类哈希。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IndustryDisruptionCompanyProjectionV1 {
    /// 关联证券稳定标识。
    pub instrument_id: String,
    /// 公司投影依赖的分类哈希集合。
    pub source_classification_hashes: Vec<String>,
}

/// 设施估值缺失证据或期限冲突的稳定原因。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum IndustryDisruptionReasonV1 {
    /// 缺少月收入。
    IncomeMissing,
    /// 缺少剩余中断期限。
    DurationMissing,
    /// 未中断但报告了正剩余期限。
    DurationInconsistent,
    /// 缺少永久损伤金额。
    PermanentDamageMissing,
    /// 缺少重启成本。
    RestartCostMissing,
}

impl IndustryDisruptionReasonV1 {
    /// 返回跨语言协议枚举名。
    #[must_use]
    pub const fn protocol_name(self) -> &'static str {
        match self {
            Self::IncomeMissing => "INCOME_MISSING",
            Self::DurationMissing => "DURATION_MISSING",
            Self::DurationInconsistent => "DURATION_INCONSISTENT",
            Self::PermanentDamageMissing => "PERMANENT_DAMAGE_MISSING",
            Self::RestartCostMissing => "RESTART_COST_MISSING",
        }
    }

    /// 从协议枚举名严格解析。
    #[must_use]
    pub fn from_protocol_name(value: &str) -> Option<Self> {
        match value {
            "INCOME_MISSING" => Some(Self::IncomeMissing),
            "DURATION_MISSING" => Some(Self::DurationMissing),
            "DURATION_INCONSISTENT" => Some(Self::DurationInconsistent),
            "PERMANENT_DAMAGE_MISSING" => Some(Self::PermanentDamageMissing),
            "RESTART_COST_MISSING" => Some(Self::RestartCostMissing),
            _ => None,
        }
    }
}

/// 单个设施的停产现金流估值结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IndustryDisruptionFacilityValuationV1 {
    facility_id: String,
    monthly_income_minor_units: Option<i64>,
    effective_remaining_disrupted_days_milli: Option<i64>,
    current_remaining_lost_income_minor_units: Option<i64>,
    one_day_income_loss_minor_units: Option<i64>,
    sixty_day_income_loss_minor_units: Option<i64>,
    one_hundred_twenty_day_income_loss_minor_units: Option<i64>,
    permanent_damage_minor_units: Option<i64>,
    restart_cost_minor_units: Option<i64>,
    reasons: Vec<IndustryDisruptionReasonV1>,
}

impl IndustryDisruptionFacilityValuationV1 {
    /// 从已计算字段重建单个设施估值；仅用于严格协议解码。
    #[allow(clippy::too_many_arguments)]
    pub fn from_parts(
        facility_id: String,
        monthly_income_minor_units: Option<i64>,
        effective_remaining_disrupted_days_milli: Option<i64>,
        current_remaining_lost_income_minor_units: Option<i64>,
        one_day_income_loss_minor_units: Option<i64>,
        sixty_day_income_loss_minor_units: Option<i64>,
        one_hundred_twenty_day_income_loss_minor_units: Option<i64>,
        permanent_damage_minor_units: Option<i64>,
        restart_cost_minor_units: Option<i64>,
        mut reasons: Vec<IndustryDisruptionReasonV1>,
    ) -> Result<Self, IndustryDisruptionErrorV1> {
        let facility_id = require_identifier(&facility_id, "facilityId")?;
        reasons.sort();
        reasons.dedup();
        Ok(Self {
            facility_id,
            monthly_income_minor_units: require_non_negative(
                monthly_income_minor_units,
                "monthlyIncomeMinorUnits",
            )?,
            effective_remaining_disrupted_days_milli: require_non_negative(
                effective_remaining_disrupted_days_milli,
                "effectiveRemainingDisruptedDaysMilli",
            )?,
            current_remaining_lost_income_minor_units: require_non_negative(
                current_remaining_lost_income_minor_units,
                "currentRemainingLostIncomeMinorUnits",
            )?,
            one_day_income_loss_minor_units: require_non_negative(
                one_day_income_loss_minor_units,
                "oneDayIncomeLossMinorUnits",
            )?,
            sixty_day_income_loss_minor_units: require_non_negative(
                sixty_day_income_loss_minor_units,
                "sixtyDayIncomeLossMinorUnits",
            )?,
            one_hundred_twenty_day_income_loss_minor_units: require_non_negative(
                one_hundred_twenty_day_income_loss_minor_units,
                "oneHundredTwentyDayIncomeLossMinorUnits",
            )?,
            permanent_damage_minor_units: require_non_negative(
                permanent_damage_minor_units,
                "permanentDamageMinorUnits",
            )?,
            restart_cost_minor_units: require_non_negative(
                restart_cost_minor_units,
                "restartCostMinorUnits",
            )?,
            reasons,
        })
    }

    /// 返回设施身份。
    #[must_use]
    pub fn facility_id(&self) -> &str {
        &self.facility_id
    }

    /// 返回月收入证据。
    #[must_use]
    pub const fn monthly_income_minor_units(&self) -> Option<i64> {
        self.monthly_income_minor_units
    }

    /// 返回有效剩余中断期限。
    #[must_use]
    pub const fn effective_remaining_disrupted_days_milli(&self) -> Option<i64> {
        self.effective_remaining_disrupted_days_milli
    }

    /// 返回当前剩余损失。
    #[must_use]
    pub const fn current_remaining_lost_income_minor_units(&self) -> Option<i64> {
        self.current_remaining_lost_income_minor_units
    }

    /// 返回一日收入损失。
    #[must_use]
    pub const fn one_day_income_loss_minor_units(&self) -> Option<i64> {
        self.one_day_income_loss_minor_units
    }

    /// 返回六十日收入损失。
    #[must_use]
    pub const fn sixty_day_income_loss_minor_units(&self) -> Option<i64> {
        self.sixty_day_income_loss_minor_units
    }

    /// 返回一百二十日收入损失。
    #[must_use]
    pub const fn one_hundred_twenty_day_income_loss_minor_units(&self) -> Option<i64> {
        self.one_hundred_twenty_day_income_loss_minor_units
    }

    /// 返回永久损伤金额。
    #[must_use]
    pub const fn permanent_damage_minor_units(&self) -> Option<i64> {
        self.permanent_damage_minor_units
    }

    /// 返回重启成本。
    #[must_use]
    pub const fn restart_cost_minor_units(&self) -> Option<i64> {
        self.restart_cost_minor_units
    }

    /// 返回按稳定枚举顺序排列的缺失原因。
    #[must_use]
    pub fn reasons(&self) -> &[IndustryDisruptionReasonV1] {
        &self.reasons
    }

    /// 当且仅当不存在缺失或冲突原因时返回 true。
    #[must_use]
    pub fn complete(&self) -> bool {
        self.reasons.is_empty()
    }
}

/// 公司或设施集合的覆盖感知停产现金流暴露投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IndustryDisruptionProjectionV1 {
    policy_version: String,
    facilities: Vec<IndustryDisruptionFacilityValuationV1>,
    known_current_remaining_loss_minor_units: Option<i64>,
    known_one_day_income_loss_minor_units: Option<i64>,
    known_sixty_day_income_loss_minor_units: Option<i64>,
    known_one_hundred_twenty_day_income_loss_minor_units: Option<i64>,
    known_permanent_damage_minor_units: Option<i64>,
    known_restart_cost_minor_units: Option<i64>,
    known_total_exposure_minor_units: Option<i64>,
    complete_facility_count: usize,
    all_current_remaining_loss_known: bool,
    all_scenarios_known: bool,
    all_permanent_damage_known: bool,
    all_restart_cost_known: bool,
    fully_complete: bool,
}

impl IndustryDisruptionProjectionV1 {
    /// 从设施估值构建排序、唯一且汇总闭合的投影。
    pub fn from_facilities(
        policy_version: &str,
        mut facilities: Vec<IndustryDisruptionFacilityValuationV1>,
    ) -> Result<Self, IndustryDisruptionErrorV1> {
        let policy_version = require_identifier(policy_version, "policyVersion")?;
        facilities.sort_by(|left, right| left.facility_id.cmp(&right.facility_id));
        for pair in facilities.windows(2) {
            if pair[0].facility_id == pair[1].facility_id {
                return Err(error(
                    IndustryDisruptionErrorCodeV1::DuplicateFacility,
                    "duplicate disruption facility identity",
                ));
            }
        }
        let known_current = sum_known(&facilities, |value| {
            value.current_remaining_lost_income_minor_units
        })?;
        let known_one_day = sum_known(&facilities, |value| value.one_day_income_loss_minor_units)?;
        let known_sixty = sum_known(&facilities, |value| value.sixty_day_income_loss_minor_units)?;
        let known_one_twenty = sum_known(&facilities, |value| {
            value.one_hundred_twenty_day_income_loss_minor_units
        })?;
        let known_permanent = sum_known(&facilities, |value| value.permanent_damage_minor_units)?;
        let known_restart = sum_known(&facilities, |value| value.restart_cost_minor_units)?;
        let known_total = sum_optional_known(&[known_current, known_permanent, known_restart])?;
        let complete_facility_count = facilities.iter().filter(|value| value.complete()).count();
        let all_current_remaining_loss_known = facilities
            .iter()
            .all(|value| value.current_remaining_lost_income_minor_units.is_some());
        let all_scenarios_known = facilities.iter().all(|value| {
            value.one_day_income_loss_minor_units.is_some()
                && value.sixty_day_income_loss_minor_units.is_some()
                && value
                    .one_hundred_twenty_day_income_loss_minor_units
                    .is_some()
        });
        let all_permanent_damage_known = facilities
            .iter()
            .all(|value| value.permanent_damage_minor_units.is_some());
        let all_restart_cost_known = facilities
            .iter()
            .all(|value| value.restart_cost_minor_units.is_some());
        let fully_complete = complete_facility_count == facilities.len();
        Ok(Self {
            policy_version,
            facilities,
            known_current_remaining_loss_minor_units: known_current,
            known_one_day_income_loss_minor_units: known_one_day,
            known_sixty_day_income_loss_minor_units: known_sixty,
            known_one_hundred_twenty_day_income_loss_minor_units: known_one_twenty,
            known_permanent_damage_minor_units: known_permanent,
            known_restart_cost_minor_units: known_restart,
            known_total_exposure_minor_units: known_total,
            complete_facility_count,
            all_current_remaining_loss_known,
            all_scenarios_known,
            all_permanent_damage_known,
            all_restart_cost_known,
            fully_complete,
        })
    }

    /// 返回政策版本。
    #[must_use]
    pub fn policy_version(&self) -> &str {
        &self.policy_version
    }

    /// 返回按设施身份排序的估值。
    #[must_use]
    pub fn facilities(&self) -> &[IndustryDisruptionFacilityValuationV1] {
        &self.facilities
    }

    /// 按设施身份精确查找。
    #[must_use]
    pub fn facility(&self, facility_id: &str) -> Option<&IndustryDisruptionFacilityValuationV1> {
        self.facilities
            .binary_search_by(|value| value.facility_id.as_str().cmp(facility_id))
            .ok()
            .map(|index| &self.facilities[index])
    }

    /// 返回设施数量。
    #[must_use]
    pub fn facility_count(&self) -> usize {
        self.facilities.len()
    }

    /// 返回完整设施数量。
    #[must_use]
    pub const fn complete_facility_count(&self) -> usize {
        self.complete_facility_count
    }

    /// 返回已知当前剩余损失汇总。
    #[must_use]
    pub const fn known_current_remaining_loss_minor_units(&self) -> Option<i64> {
        self.known_current_remaining_loss_minor_units
    }

    /// 返回已知一日损失汇总。
    #[must_use]
    pub const fn known_one_day_income_loss_minor_units(&self) -> Option<i64> {
        self.known_one_day_income_loss_minor_units
    }

    /// 返回已知六十日损失汇总。
    #[must_use]
    pub const fn known_sixty_day_income_loss_minor_units(&self) -> Option<i64> {
        self.known_sixty_day_income_loss_minor_units
    }

    /// 返回已知一百二十日损失汇总。
    #[must_use]
    pub const fn known_one_hundred_twenty_day_income_loss_minor_units(&self) -> Option<i64> {
        self.known_one_hundred_twenty_day_income_loss_minor_units
    }

    /// 返回已知永久损伤汇总。
    #[must_use]
    pub const fn known_permanent_damage_minor_units(&self) -> Option<i64> {
        self.known_permanent_damage_minor_units
    }

    /// 返回已知重启成本汇总。
    #[must_use]
    pub const fn known_restart_cost_minor_units(&self) -> Option<i64> {
        self.known_restart_cost_minor_units
    }

    /// 返回已知总暴露汇总。
    #[must_use]
    pub const fn known_total_exposure_minor_units(&self) -> Option<i64> {
        self.known_total_exposure_minor_units
    }

    /// 返回是否所有当前剩余损失均已知。
    #[must_use]
    pub const fn all_current_remaining_loss_known(&self) -> bool {
        self.all_current_remaining_loss_known
    }

    /// 返回是否所有固定场景均已知。
    #[must_use]
    pub const fn all_scenarios_known(&self) -> bool {
        self.all_scenarios_known
    }

    /// 返回是否所有永久损伤均已知。
    #[must_use]
    pub const fn all_permanent_damage_known(&self) -> bool {
        self.all_permanent_damage_known
    }

    /// 返回是否所有重启成本均已知。
    #[must_use]
    pub const fn all_restart_cost_known(&self) -> bool {
        self.all_restart_cost_known
    }

    /// 返回是否全部设施完整。
    #[must_use]
    pub const fn fully_complete(&self) -> bool {
        self.fully_complete
    }
}

/// 设施相对上一投影的出现状态。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum IndustryDisruptionDeltaKindV1 {
    /// 两期均存在。
    Matched,
    /// 本期新增。
    Added,
    /// 本期消失。
    Removed,
}

impl IndustryDisruptionDeltaKindV1 {
    /// 返回协议枚举名。
    #[must_use]
    pub const fn protocol_name(self) -> &'static str {
        match self {
            Self::Matched => "MATCHED",
            Self::Added => "ADDED",
            Self::Removed => "REMOVED",
        }
    }

    /// 从协议枚举名严格解析。
    #[must_use]
    pub fn from_protocol_name(value: &str) -> Option<Self> {
        match value {
            "MATCHED" => Some(Self::Matched),
            "ADDED" => Some(Self::Added),
            "REMOVED" => Some(Self::Removed),
            _ => None,
        }
    }
}

/// 差分无法闭合的稳定原因。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum IndustryDisruptionDeltaReasonV1 {
    /// 上期缺少收入。
    PreviousIncomeMissing,
    /// 本期缺少收入。
    CurrentIncomeMissing,
    /// 上期缺少期限。
    PreviousDurationMissing,
    /// 本期缺少期限。
    CurrentDurationMissing,
    /// 上期缺少永久损伤。
    PreviousPermanentDamageMissing,
    /// 本期缺少永久损伤。
    CurrentPermanentDamageMissing,
    /// 上期缺少重启成本。
    PreviousRestartCostMissing,
    /// 本期缺少重启成本。
    CurrentRestartCostMissing,
    /// 收入口径改变。
    IncomeBasisChanged,
    /// 设施在本期消失。
    RemovedFacility,
}

impl IndustryDisruptionDeltaReasonV1 {
    /// 返回协议枚举名。
    #[must_use]
    pub const fn protocol_name(self) -> &'static str {
        match self {
            Self::PreviousIncomeMissing => "PREVIOUS_INCOME_MISSING",
            Self::CurrentIncomeMissing => "CURRENT_INCOME_MISSING",
            Self::PreviousDurationMissing => "PREVIOUS_DURATION_MISSING",
            Self::CurrentDurationMissing => "CURRENT_DURATION_MISSING",
            Self::PreviousPermanentDamageMissing => "PREVIOUS_PERMANENT_DAMAGE_MISSING",
            Self::CurrentPermanentDamageMissing => "CURRENT_PERMANENT_DAMAGE_MISSING",
            Self::PreviousRestartCostMissing => "PREVIOUS_RESTART_COST_MISSING",
            Self::CurrentRestartCostMissing => "CURRENT_RESTART_COST_MISSING",
            Self::IncomeBasisChanged => "INCOME_BASIS_CHANGED",
            Self::RemovedFacility => "REMOVED_FACILITY",
        }
    }

    /// 从协议枚举名严格解析。
    #[must_use]
    pub fn from_protocol_name(value: &str) -> Option<Self> {
        match value {
            "PREVIOUS_INCOME_MISSING" => Some(Self::PreviousIncomeMissing),
            "CURRENT_INCOME_MISSING" => Some(Self::CurrentIncomeMissing),
            "PREVIOUS_DURATION_MISSING" => Some(Self::PreviousDurationMissing),
            "CURRENT_DURATION_MISSING" => Some(Self::CurrentDurationMissing),
            "PREVIOUS_PERMANENT_DAMAGE_MISSING" => Some(Self::PreviousPermanentDamageMissing),
            "CURRENT_PERMANENT_DAMAGE_MISSING" => Some(Self::CurrentPermanentDamageMissing),
            "PREVIOUS_RESTART_COST_MISSING" => Some(Self::PreviousRestartCostMissing),
            "CURRENT_RESTART_COST_MISSING" => Some(Self::CurrentRestartCostMissing),
            "INCOME_BASIS_CHANGED" => Some(Self::IncomeBasisChanged),
            "REMOVED_FACILITY" => Some(Self::RemovedFacility),
            _ => None,
        }
    }
}

/// 单个设施相对预期剩余暴露的差分结果；增量字段允许为负。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IndustryDisruptionFacilityDeltaV1 {
    facility_id: String,
    kind: IndustryDisruptionDeltaKindV1,
    expected_remaining_disrupted_days_milli: Option<i64>,
    remaining_disrupted_days_delta_milli: Option<i64>,
    expected_remaining_loss_minor_units: Option<i64>,
    remaining_loss_delta_minor_units: Option<i64>,
    permanent_damage_delta_minor_units: Option<i64>,
    restart_cost_delta_minor_units: Option<i64>,
    total_delta_minor_units: Option<i64>,
    income_basis_changed: bool,
    duplicate_stable: bool,
    reasons: Vec<IndustryDisruptionDeltaReasonV1>,
}

impl IndustryDisruptionFacilityDeltaV1 {
    /// 返回设施身份。
    #[must_use]
    pub fn facility_id(&self) -> &str {
        &self.facility_id
    }

    /// 返回出现状态。
    #[must_use]
    pub const fn kind(&self) -> IndustryDisruptionDeltaKindV1 {
        self.kind
    }

    /// 返回预期剩余期限。
    #[must_use]
    pub const fn expected_remaining_disrupted_days_milli(&self) -> Option<i64> {
        self.expected_remaining_disrupted_days_milli
    }

    /// 返回剩余期限差分。
    #[must_use]
    pub const fn remaining_disrupted_days_delta_milli(&self) -> Option<i64> {
        self.remaining_disrupted_days_delta_milli
    }

    /// 返回预期剩余损失。
    #[must_use]
    pub const fn expected_remaining_loss_minor_units(&self) -> Option<i64> {
        self.expected_remaining_loss_minor_units
    }

    /// 返回剩余损失差分。
    #[must_use]
    pub const fn remaining_loss_delta_minor_units(&self) -> Option<i64> {
        self.remaining_loss_delta_minor_units
    }

    /// 返回永久损伤差分。
    #[must_use]
    pub const fn permanent_damage_delta_minor_units(&self) -> Option<i64> {
        self.permanent_damage_delta_minor_units
    }

    /// 返回重启成本差分。
    #[must_use]
    pub const fn restart_cost_delta_minor_units(&self) -> Option<i64> {
        self.restart_cost_delta_minor_units
    }

    /// 返回总差额。
    #[must_use]
    pub const fn total_delta_minor_units(&self) -> Option<i64> {
        self.total_delta_minor_units
    }

    /// 返回收入口径是否改变。
    #[must_use]
    pub const fn income_basis_changed(&self) -> bool {
        self.income_basis_changed
    }

    /// 返回重复观察是否保持稳定。
    #[must_use]
    pub const fn duplicate_stable(&self) -> bool {
        self.duplicate_stable
    }

    /// 返回稳定排序的原因集合。
    #[must_use]
    pub fn reasons(&self) -> &[IndustryDisruptionDeltaReasonV1] {
        &self.reasons
    }

    /// 当且仅当原因集合为空且设施未消失时返回 true。
    #[must_use]
    pub fn complete(&self) -> bool {
        self.reasons.is_empty() && self.kind != IndustryDisruptionDeltaKindV1::Removed
    }
}

/// 两次停产投影之间由期限、永久损伤和重启成本变化形成的差分重估。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IndustryDisruptionRevaluationV1 {
    elapsed_days: i64,
    facilities: Vec<IndustryDisruptionFacilityDeltaV1>,
    matched_facility_count: usize,
    added_facility_count: usize,
    removed_facility_count: usize,
    complete_facility_count: usize,
    known_expected_remaining_loss_minor_units: Option<i64>,
    known_remaining_loss_delta_minor_units: Option<i64>,
    known_permanent_damage_delta_minor_units: Option<i64>,
    known_restart_cost_delta_minor_units: Option<i64>,
    known_total_delta_minor_units: Option<i64>,
    fully_complete: bool,
    duplicate_stable: bool,
}

impl IndustryDisruptionRevaluationV1 {
    /// 从已排序且唯一的设施差分构建汇总闭合的重估结果。
    pub fn from_facilities(
        elapsed_days: i64,
        mut facilities: Vec<IndustryDisruptionFacilityDeltaV1>,
    ) -> Result<Self, IndustryDisruptionErrorV1> {
        if elapsed_days < 0 {
            return Err(error(
                IndustryDisruptionErrorCodeV1::NegativeValue,
                "elapsedDays must be non-negative",
            ));
        }
        facilities.sort_by(|left, right| left.facility_id.cmp(&right.facility_id));
        for pair in facilities.windows(2) {
            if pair[0].facility_id == pair[1].facility_id {
                return Err(error(
                    IndustryDisruptionErrorCodeV1::DuplicateFacility,
                    "duplicate revaluation facility identity",
                ));
            }
        }
        let matched_facility_count = facilities
            .iter()
            .filter(|value| value.kind == IndustryDisruptionDeltaKindV1::Matched)
            .count();
        let added_facility_count = facilities
            .iter()
            .filter(|value| value.kind == IndustryDisruptionDeltaKindV1::Added)
            .count();
        let removed_facility_count = facilities
            .iter()
            .filter(|value| value.kind == IndustryDisruptionDeltaKindV1::Removed)
            .count();
        let complete_facility_count = facilities.iter().filter(|value| value.complete()).count();
        let all_duplicates = facilities.iter().all(|value| value.duplicate_stable);
        let known_expected = sum_known(&facilities, |value| {
            value.expected_remaining_loss_minor_units
        })?;
        let known_remaining_delta =
            sum_known(&facilities, |value| value.remaining_loss_delta_minor_units)?;
        let known_permanent_delta = sum_known(&facilities, |value| {
            value.permanent_damage_delta_minor_units
        })?;
        let known_restart_delta =
            sum_known(&facilities, |value| value.restart_cost_delta_minor_units)?;
        let known_total_delta = sum_known(&facilities, |value| value.total_delta_minor_units)?;
        let fully_complete =
            removed_facility_count == 0 && complete_facility_count == facilities.len();
        let duplicate_stable = fully_complete && all_duplicates;
        Ok(Self {
            elapsed_days,
            facilities,
            matched_facility_count,
            added_facility_count,
            removed_facility_count,
            complete_facility_count,
            known_expected_remaining_loss_minor_units: known_expected,
            known_remaining_loss_delta_minor_units: known_remaining_delta,
            known_permanent_damage_delta_minor_units: known_permanent_delta,
            known_restart_cost_delta_minor_units: known_restart_delta,
            known_total_delta_minor_units: known_total_delta,
            fully_complete,
            duplicate_stable,
        })
    }

    /// 返回经过天数。
    #[must_use]
    pub const fn elapsed_days(&self) -> i64 {
        self.elapsed_days
    }

    /// 返回排序后的设施差分。
    #[must_use]
    pub fn facilities(&self) -> &[IndustryDisruptionFacilityDeltaV1] {
        &self.facilities
    }

    /// 按设施身份查找差分。
    #[must_use]
    pub fn facility(&self, facility_id: &str) -> Option<&IndustryDisruptionFacilityDeltaV1> {
        self.facilities
            .binary_search_by(|value| value.facility_id.as_str().cmp(facility_id))
            .ok()
            .map(|index| &self.facilities[index])
    }

    /// 返回匹配设施数量。
    #[must_use]
    pub const fn matched_facility_count(&self) -> usize {
        self.matched_facility_count
    }

    /// 返回新增设施数量。
    #[must_use]
    pub const fn added_facility_count(&self) -> usize {
        self.added_facility_count
    }

    /// 返回消失设施数量。
    #[must_use]
    pub const fn removed_facility_count(&self) -> usize {
        self.removed_facility_count
    }

    /// 返回完整差分数量。
    #[must_use]
    pub const fn complete_facility_count(&self) -> usize {
        self.complete_facility_count
    }

    /// 返回已知预期剩余损失汇总。
    #[must_use]
    pub const fn known_expected_remaining_loss_minor_units(&self) -> Option<i64> {
        self.known_expected_remaining_loss_minor_units
    }

    /// 返回已知剩余损失差额汇总。
    #[must_use]
    pub const fn known_remaining_loss_delta_minor_units(&self) -> Option<i64> {
        self.known_remaining_loss_delta_minor_units
    }

    /// 返回已知永久损伤差额汇总。
    #[must_use]
    pub const fn known_permanent_damage_delta_minor_units(&self) -> Option<i64> {
        self.known_permanent_damage_delta_minor_units
    }

    /// 返回已知重启成本差额汇总。
    #[must_use]
    pub const fn known_restart_cost_delta_minor_units(&self) -> Option<i64> {
        self.known_restart_cost_delta_minor_units
    }

    /// 返回已知总差额汇总。
    #[must_use]
    pub const fn known_total_delta_minor_units(&self) -> Option<i64> {
        self.known_total_delta_minor_units
    }

    /// 返回是否全部设施差分完整且无设施消失。
    #[must_use]
    pub const fn fully_complete(&self) -> bool {
        self.fully_complete
    }

    /// 返回重复观察是否稳定为零差分。
    #[must_use]
    pub const fn duplicate_stable(&self) -> bool {
        self.duplicate_stable
    }
}

/// 按固定 30 日/月口径计算期限损失，结果按半远离零规则舍入。
pub fn lost_income_minor_units_v1(
    monthly_income_minor_units: i64,
    duration_milli: i64,
) -> Result<i64, IndustryDisruptionErrorV1> {
    if monthly_income_minor_units < 0 {
        return Err(error(
            IndustryDisruptionErrorCodeV1::NegativeValue,
            "monthlyIncomeMinorUnits must be non-negative",
        ));
    }
    if duration_milli < 0 {
        return Err(error(
            IndustryDisruptionErrorCodeV1::NegativeValue,
            "durationMilli must be non-negative",
        ));
    }
    if monthly_income_minor_units == 0 || duration_milli == 0 {
        return Ok(0);
    }
    let product = (monthly_income_minor_units as i128)
        .checked_mul(duration_milli as i128)
        .ok_or_else(|| {
            error(
                IndustryDisruptionErrorCodeV1::ArithmeticOverflow,
                "disruption loss product overflow",
            )
        })?;
    let rounded = product.checked_add(DENOMINATOR_V1 / 2).ok_or_else(|| {
        error(
            IndustryDisruptionErrorCodeV1::ArithmeticOverflow,
            "disruption loss rounding overflow",
        )
    })? / DENOMINATOR_V1;
    i64::try_from(rounded).map_err(|_| {
        error(
            IndustryDisruptionErrorCodeV1::ArithmeticOverflow,
            "disruption loss exceeds signed long range",
        )
    })
}

/// 从显式设施证据构建覆盖感知的停产现金流投影。
pub fn project_industry_disruption_v1(
    evidence: &[IndustryDisruptionFacilityEvidenceV1],
) -> Result<IndustryDisruptionProjectionV1, IndustryDisruptionErrorV1> {
    let mut values = Vec::with_capacity(evidence.len());
    for facility in evidence {
        values.push(value_facility(facility)?);
    }
    IndustryDisruptionProjectionV1::from_facilities(INDUSTRY_DISRUPTION_POLICY_VERSION_V1, values)
}

/// 从行业观察证据字段构建停产投影。
pub fn project_industry_disruption_from_observations_v1(
    observations: Vec<IndustryDisruptionObservationV1>,
) -> Result<IndustryDisruptionProjectionV1, IndustryDisruptionErrorV1> {
    let mut evidence = Vec::with_capacity(observations.len());
    for observation in observations {
        evidence.push(observation.into_facility_evidence()?);
    }
    project_industry_disruption_v1(&evidence)
}

/// 只取与公司投影来源哈希闭合的行业观察并构建停产投影。
pub fn project_industry_disruption_for_company_v1(
    source_classification_hashes: &[String],
    classifications: &[IndustryDisruptionClassificationV1],
) -> Result<IndustryDisruptionProjectionV1, IndustryDisruptionErrorV1> {
    let mut required = BTreeSet::new();
    for hash in source_classification_hashes {
        required.insert(require_identifier(hash, "classificationHash")?);
    }
    let mut observations = Vec::with_capacity(required.len());
    for classification in classifications {
        let hash = require_identifier(&classification.classification_hash, "classificationHash")?;
        if required.remove(&hash) {
            observations.push(classification.observation.clone());
        }
    }
    if !required.is_empty() {
        return Err(error(
            IndustryDisruptionErrorCodeV1::CoverageMissing,
            format!(
                "classification batch does not cover company projection sources: {}",
                required.into_iter().collect::<Vec<_>>().join(",")
            ),
        ));
    }
    project_industry_disruption_from_observations_v1(observations)
}

/// 一次索引完整分类批次，为所有公司投影生成按证券身份排序的停产投影。
pub fn project_industry_disruption_for_companies_v1(
    projections: &[IndustryDisruptionCompanyProjectionV1],
    classifications: &[IndustryDisruptionClassificationV1],
) -> Result<BTreeMap<String, IndustryDisruptionProjectionV1>, IndustryDisruptionErrorV1> {
    let mut by_hash = BTreeMap::new();
    for classification in classifications {
        let hash = require_identifier(&classification.classification_hash, "classificationHash")?;
        if by_hash
            .insert(hash.clone(), classification.observation.clone())
            .is_some()
        {
            return Err(error(
                IndustryDisruptionErrorCodeV1::DuplicateClassification,
                format!("classification batch contains duplicate classification hash: {hash}"),
            ));
        }
    }
    let mut result = BTreeMap::new();
    for projection in projections {
        let instrument_id = require_identifier(&projection.instrument_id, "instrumentId")?;
        let mut required = BTreeSet::new();
        for hash in &projection.source_classification_hashes {
            required.insert(require_identifier(hash, "classificationHash")?);
        }
        let mut observations = Vec::with_capacity(required.len());
        for hash in required {
            let Some(observation) = by_hash.get(&hash) else {
                return Err(error(
                    IndustryDisruptionErrorCodeV1::CoverageMissing,
                    format!(
                        "classification batch does not cover company projection source: {hash}"
                    ),
                ));
            };
            observations.push(observation.clone());
        }
        let value = project_industry_disruption_from_observations_v1(observations)?;
        if result.insert(instrument_id.clone(), value).is_some() {
            return Err(error(
                IndustryDisruptionErrorCodeV1::DuplicateInstrument,
                format!("multiple company projections share instrument identity: {instrument_id}"),
            ));
        }
    }
    Ok(result)
}

/// 比较两次停产投影，只计价期限、永久损伤与重启成本的差分。
pub fn revalue_industry_disruption_v1(
    previous: &IndustryDisruptionProjectionV1,
    current: &IndustryDisruptionProjectionV1,
    elapsed_days: i64,
) -> Result<IndustryDisruptionRevaluationV1, IndustryDisruptionErrorV1> {
    if elapsed_days < 0 {
        return Err(error(
            IndustryDisruptionErrorCodeV1::NegativeValue,
            "elapsedDays must be non-negative",
        ));
    }
    let elapsed_milli = elapsed_days
        .checked_mul(MILLI_DAYS_PER_DAY_V1)
        .ok_or_else(|| {
            error(
                IndustryDisruptionErrorCodeV1::ArithmeticOverflow,
                "elapsed day conversion overflow",
            )
        })?;
    let previous_by_id = previous
        .facilities
        .iter()
        .map(|value| (value.facility_id.as_str(), value))
        .collect::<BTreeMap<_, _>>();
    let current_by_id = current
        .facilities
        .iter()
        .map(|value| (value.facility_id.as_str(), value))
        .collect::<BTreeMap<_, _>>();
    let mut ids = BTreeSet::new();
    ids.extend(previous_by_id.keys().copied());
    ids.extend(current_by_id.keys().copied());
    let mut deltas = Vec::with_capacity(ids.len());
    for facility_id in ids {
        match (
            previous_by_id.get(facility_id).copied(),
            current_by_id.get(facility_id).copied(),
        ) {
            (Some(old), Some(new)) => {
                deltas.push(matched_delta(old, new, elapsed_days, elapsed_milli)?);
            }
            (None, Some(new)) => deltas.push(added_delta(new)),
            (Some(_), None) => deltas.push(removed_delta(facility_id)),
            (None, None) => {}
        }
    }
    IndustryDisruptionRevaluationV1::from_facilities(elapsed_days, deltas)
}

fn value_facility(
    facility: &IndustryDisruptionFacilityEvidenceV1,
) -> Result<IndustryDisruptionFacilityValuationV1, IndustryDisruptionErrorV1> {
    let mut reasons = BTreeSet::new();
    let income = facility.monthly_income_minor_units;
    let effective_remaining = effective_remaining(facility, &mut reasons);
    if income.is_none() {
        reasons.insert(IndustryDisruptionReasonV1::IncomeMissing);
    }
    let mut one_day = None;
    let mut sixty_day = None;
    let mut one_twenty_day = None;
    let mut current_loss = None;
    if let Some(monthly) = income {
        one_day = Some(lost_income_minor_units_v1(monthly, ONE_DAY_MILLI_V1)?);
        sixty_day = Some(lost_income_minor_units_v1(monthly, SIXTY_DAY_MILLI_V1)?);
        one_twenty_day = Some(lost_income_minor_units_v1(
            monthly,
            ONE_HUNDRED_TWENTY_DAY_MILLI_V1,
        )?);
        if let Some(remaining) = effective_remaining {
            current_loss = Some(lost_income_minor_units_v1(monthly, remaining)?);
        }
    }
    if facility.permanent_damage_minor_units.is_none() {
        reasons.insert(IndustryDisruptionReasonV1::PermanentDamageMissing);
    }
    if facility.restart_cost_minor_units.is_none() {
        reasons.insert(IndustryDisruptionReasonV1::RestartCostMissing);
    }
    Ok(IndustryDisruptionFacilityValuationV1 {
        facility_id: facility.facility_id.clone(),
        monthly_income_minor_units: income,
        effective_remaining_disrupted_days_milli: effective_remaining,
        current_remaining_lost_income_minor_units: current_loss,
        one_day_income_loss_minor_units: one_day,
        sixty_day_income_loss_minor_units: sixty_day,
        one_hundred_twenty_day_income_loss_minor_units: one_twenty_day,
        permanent_damage_minor_units: facility.permanent_damage_minor_units,
        restart_cost_minor_units: facility.restart_cost_minor_units,
        reasons: reasons.into_iter().collect(),
    })
}

fn effective_remaining(
    facility: &IndustryDisruptionFacilityEvidenceV1,
    reasons: &mut BTreeSet<IndustryDisruptionReasonV1>,
) -> Option<i64> {
    if let Some(observed) = facility.remaining_disrupted_days_milli {
        if !facility.disrupted && observed > 0 {
            reasons.insert(IndustryDisruptionReasonV1::DurationInconsistent);
            return None;
        }
        return Some(observed);
    }
    if !facility.disrupted && facility.functional {
        return Some(0);
    }
    reasons.insert(IndustryDisruptionReasonV1::DurationMissing);
    None
}

fn matched_delta(
    previous: &IndustryDisruptionFacilityValuationV1,
    current: &IndustryDisruptionFacilityValuationV1,
    elapsed_days: i64,
    elapsed_milli: i64,
) -> Result<IndustryDisruptionFacilityDeltaV1, IndustryDisruptionErrorV1> {
    let mut reasons = BTreeSet::new();
    let previous_income = previous.monthly_income_minor_units;
    let current_income = current.monthly_income_minor_units;
    if previous_income.is_none() {
        reasons.insert(IndustryDisruptionDeltaReasonV1::PreviousIncomeMissing);
    }
    if current_income.is_none() {
        reasons.insert(IndustryDisruptionDeltaReasonV1::CurrentIncomeMissing);
    }
    let income_changed = matches!(
        (previous_income, current_income),
        (Some(old), Some(new)) if old != new
    );
    if income_changed {
        reasons.insert(IndustryDisruptionDeltaReasonV1::IncomeBasisChanged);
    }
    let previous_remaining = previous.effective_remaining_disrupted_days_milli;
    let expected_remaining = if let Some(remaining) = previous_remaining {
        Some(remaining.saturating_sub(elapsed_milli).max(0))
    } else {
        reasons.insert(IndustryDisruptionDeltaReasonV1::PreviousDurationMissing);
        None
    };
    let current_remaining = current.effective_remaining_disrupted_days_milli;
    if current_remaining.is_none() {
        reasons.insert(IndustryDisruptionDeltaReasonV1::CurrentDurationMissing);
    }
    let duration_delta = match (expected_remaining, current_remaining) {
        (Some(expected), Some(actual)) => Some(actual.checked_sub(expected).ok_or_else(|| {
            error(
                IndustryDisruptionErrorCodeV1::ArithmeticOverflow,
                "remaining duration delta overflow",
            )
        })?),
        _ => None,
    };
    let mut expected_loss = None;
    let mut remaining_loss_delta = None;
    if let (Some(income), Some(expected_days)) = (previous_income, expected_remaining) {
        let expected = lost_income_minor_units_v1(income, expected_days)?;
        expected_loss = Some(expected);
        if let Some(actual_days) = current_remaining {
            let actual = lost_income_minor_units_v1(income, actual_days)?;
            remaining_loss_delta = Some(actual.checked_sub(expected).ok_or_else(|| {
                error(
                    IndustryDisruptionErrorCodeV1::ArithmeticOverflow,
                    "remaining loss delta overflow",
                )
            })?);
        }
    }
    let previous_permanent = previous.permanent_damage_minor_units;
    let current_permanent = current.permanent_damage_minor_units;
    if previous_permanent.is_none() {
        reasons.insert(IndustryDisruptionDeltaReasonV1::PreviousPermanentDamageMissing);
    }
    if current_permanent.is_none() {
        reasons.insert(IndustryDisruptionDeltaReasonV1::CurrentPermanentDamageMissing);
    }
    let permanent_delta = checked_difference(
        current_permanent,
        previous_permanent,
        "permanent damage delta overflow",
    )?;
    let previous_restart = previous.restart_cost_minor_units;
    let current_restart = current.restart_cost_minor_units;
    if previous_restart.is_none() {
        reasons.insert(IndustryDisruptionDeltaReasonV1::PreviousRestartCostMissing);
    }
    if current_restart.is_none() {
        reasons.insert(IndustryDisruptionDeltaReasonV1::CurrentRestartCostMissing);
    }
    let restart_delta = checked_difference(
        current_restart,
        previous_restart,
        "restart cost delta overflow",
    )?;
    let total_delta = if !income_changed {
        match (remaining_loss_delta, permanent_delta, restart_delta) {
            (Some(remaining), Some(permanent), Some(restart)) => Some(
                remaining
                    .checked_add(permanent)
                    .and_then(|value| value.checked_add(restart))
                    .ok_or_else(|| {
                        error(
                            IndustryDisruptionErrorCodeV1::ArithmeticOverflow,
                            "total disruption delta overflow",
                        )
                    })?,
            ),
            _ => None,
        }
    } else {
        None
    };
    let duplicate_stable = reasons.is_empty()
        && elapsed_days == 0
        && duration_delta == Some(0)
        && permanent_delta == Some(0)
        && restart_delta == Some(0)
        && total_delta == Some(0);
    Ok(IndustryDisruptionFacilityDeltaV1 {
        facility_id: previous.facility_id.clone(),
        kind: IndustryDisruptionDeltaKindV1::Matched,
        expected_remaining_disrupted_days_milli: expected_remaining,
        remaining_disrupted_days_delta_milli: duration_delta,
        expected_remaining_loss_minor_units: expected_loss,
        remaining_loss_delta_minor_units: remaining_loss_delta,
        permanent_damage_delta_minor_units: permanent_delta,
        restart_cost_delta_minor_units: restart_delta,
        total_delta_minor_units: total_delta,
        income_basis_changed: income_changed,
        duplicate_stable,
        reasons: reasons.into_iter().collect(),
    })
}

fn added_delta(
    current: &IndustryDisruptionFacilityValuationV1,
) -> IndustryDisruptionFacilityDeltaV1 {
    let mut reasons = BTreeSet::new();
    for reason in &current.reasons {
        let mapped = match reason {
            IndustryDisruptionReasonV1::IncomeMissing => {
                IndustryDisruptionDeltaReasonV1::CurrentIncomeMissing
            }
            IndustryDisruptionReasonV1::DurationMissing
            | IndustryDisruptionReasonV1::DurationInconsistent => {
                IndustryDisruptionDeltaReasonV1::CurrentDurationMissing
            }
            IndustryDisruptionReasonV1::PermanentDamageMissing => {
                IndustryDisruptionDeltaReasonV1::CurrentPermanentDamageMissing
            }
            IndustryDisruptionReasonV1::RestartCostMissing => {
                IndustryDisruptionDeltaReasonV1::CurrentRestartCostMissing
            }
        };
        reasons.insert(mapped);
    }
    let expected_loss = current.current_remaining_lost_income_minor_units.map(|_| 0);
    let total = match (
        current.current_remaining_lost_income_minor_units,
        current.permanent_damage_minor_units,
        current.restart_cost_minor_units,
    ) {
        (Some(current_loss), Some(permanent), Some(restart)) => current_loss
            .checked_add(permanent)
            .and_then(|value| value.checked_add(restart)),
        _ => None,
    };
    IndustryDisruptionFacilityDeltaV1 {
        facility_id: current.facility_id.clone(),
        kind: IndustryDisruptionDeltaKindV1::Added,
        expected_remaining_disrupted_days_milli: current.effective_remaining_disrupted_days_milli,
        remaining_disrupted_days_delta_milli: current.effective_remaining_disrupted_days_milli,
        expected_remaining_loss_minor_units: expected_loss,
        remaining_loss_delta_minor_units: current.current_remaining_lost_income_minor_units,
        permanent_damage_delta_minor_units: current.permanent_damage_minor_units,
        restart_cost_delta_minor_units: current.restart_cost_minor_units,
        total_delta_minor_units: total,
        income_basis_changed: false,
        duplicate_stable: false,
        reasons: reasons.into_iter().collect(),
    }
}

fn removed_delta(facility_id: &str) -> IndustryDisruptionFacilityDeltaV1 {
    IndustryDisruptionFacilityDeltaV1 {
        facility_id: facility_id.to_owned(),
        kind: IndustryDisruptionDeltaKindV1::Removed,
        expected_remaining_disrupted_days_milli: None,
        remaining_disrupted_days_delta_milli: None,
        expected_remaining_loss_minor_units: None,
        remaining_loss_delta_minor_units: None,
        permanent_damage_delta_minor_units: None,
        restart_cost_delta_minor_units: None,
        total_delta_minor_units: None,
        income_basis_changed: false,
        duplicate_stable: false,
        reasons: vec![IndustryDisruptionDeltaReasonV1::RemovedFacility],
    }
}

fn checked_difference(
    current: Option<i64>,
    previous: Option<i64>,
    diagnostic: &'static str,
) -> Result<Option<i64>, IndustryDisruptionErrorV1> {
    match (current, previous) {
        (Some(current), Some(previous)) => {
            current.checked_sub(previous).map(Some).ok_or_else(|| {
                error(
                    IndustryDisruptionErrorCodeV1::ArithmeticOverflow,
                    diagnostic,
                )
            })
        }
        _ => Ok(None),
    }
}

fn sum_known<T>(
    values: &[T],
    select: impl Fn(&T) -> Option<i64>,
) -> Result<Option<i64>, IndustryDisruptionErrorV1> {
    let mut any = false;
    let mut total = 0i64;
    for value in values {
        if let Some(selected) = select(value) {
            total = total.checked_add(selected).ok_or_else(|| {
                error(
                    IndustryDisruptionErrorCodeV1::ArithmeticOverflow,
                    "disruption aggregate overflow",
                )
            })?;
            any = true;
        }
    }
    Ok(any.then_some(total))
}

fn sum_optional_known(values: &[Option<i64>]) -> Result<Option<i64>, IndustryDisruptionErrorV1> {
    let mut any = false;
    let mut total = 0i64;
    for selected in values.iter().flatten() {
        total = total.checked_add(*selected).ok_or_else(|| {
            error(
                IndustryDisruptionErrorCodeV1::ArithmeticOverflow,
                "disruption exposure sum overflow",
            )
        })?;
        any = true;
    }
    Ok(any.then_some(total))
}

fn require_non_negative(
    value: Option<i64>,
    field: &str,
) -> Result<Option<i64>, IndustryDisruptionErrorV1> {
    if value.is_some_and(|number| number < 0) {
        return Err(error(
            IndustryDisruptionErrorCodeV1::NegativeValue,
            format!("{field} must be non-negative"),
        ));
    }
    Ok(value)
}

fn require_identifier(value: &str, field: &str) -> Result<String, IndustryDisruptionErrorV1> {
    let trimmed = value.trim();
    if trimmed.is_empty() || trimmed.chars().count() > IDENTIFIER_LIMIT_V1 {
        return Err(error(
            IndustryDisruptionErrorCodeV1::InvalidInput,
            format!("{field} must be 1..={IDENTIFIER_LIMIT_V1} non-blank characters"),
        ));
    }
    if trimmed.chars().any(char::is_control) {
        return Err(error(
            IndustryDisruptionErrorCodeV1::InvalidInput,
            format!("{field} must not contain control characters"),
        ));
    }
    Ok(trimmed.to_owned())
}

fn error(
    code: IndustryDisruptionErrorCodeV1,
    diagnostic: impl Into<String>,
) -> IndustryDisruptionErrorV1 {
    IndustryDisruptionErrorV1::new(code, diagnostic)
}
