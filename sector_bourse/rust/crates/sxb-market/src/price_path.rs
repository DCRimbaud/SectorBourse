//! 版本化的一日内部定点价格路径核。
//!
//! 职责：
//!   定义可校准的价格路径参数、每日计划、可恢复日状态、真实步进、成交投影和日终聚合。
//!   价格方程将确定性漂移、波动、跳跃、向日内基准锚回归和库存/永久冲击衰减统一在固定步长中。
//!
//! 边界与不变量：
//!   只处理纯市场值，不访问游戏、IO、UI、订单账户、保证金或协议。
//!   计划与状态哈希在构造和恢复时使用 `CanonicalWriter` 校验；热步进使用同规范栈上流式哈希，
//!   不保存中间样本数组，成功步进不进行堆分配。
//!   成交预览与实际成交共用同一投影；成交价来自成交后的真实执行侧报价，并立即改变后续路径。
//!
//! 失败语义：
//!   参数、身份、哈希、价格域、数量、步进顺序或定点运算任一失败都拒绝转换；状态转换在全部检查
//!   通过前不修改调用方状态。

use crate::{FillImpactTransitionPolicyV1, ImpactState};
use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_canonical::{CanonicalError, CanonicalWriter};
use sxb_math::{checked_add, checked_subtract, mul_div_half_away, round_half_away, MathError};
use sxb_types::{
    DomainError, OrderSide, Price, Quantity, RateBps, RatePpm, MAX_PRICE_RAW,
    RATE_BPS_RATIO_DENOMINATOR,
};

/// 价格路径参数与日状态的固定 schema 版本。
pub const PRICE_PATH_SCHEMA_VERSION: u32 = 1;

/// 价格路径规范编码版本。
pub const PRICE_PATH_CANONICAL_ENCODING_VERSION: u32 = 1;

/// 校准候选模型的版本标识。
pub const PRICE_PATH_MODEL_VERSION: &str = "price-path-fixedpoint-v1";

const PPM_DENOMINATOR: i64 = 1_000_000;
const PPM_DENOMINATOR_I64_U64: u64 = 1_000_000;
const HALF_SPREAD_DENOMINATOR: i128 = (RATE_BPS_RATIO_DENOMINATOR as i128) * 2;

const PARAMETER_HASH_DOMAIN: &str = "PRICE_PATH_PARAMETERS_V1";
const PLAN_SEED_DOMAIN: &str = "PRICE_PATH_DAILY_SEED_V1";
const PLAN_HASH_DOMAIN: &str = "PRICE_PATH_DAILY_PLAN_V1";
const STATE_HASH_DOMAIN: &str = "PRICE_PATH_DAY_STATE_V1";
const FILL_PARTICIPANT_HASH_DOMAIN: &str = "PRICE_PATH_FILL_PARTICIPANT_V1";
const IMPACT_STATE_HASH_DOMAIN: &str = "IMPACT_STATE_V1";

const SPLITMIX_ADDEND: u64 = 0x9e37_79b9_7f4a_7c15;
const SPLITMIX_MULTIPLIER: u64 = 0xbf58_476d_1ce4_e5b9;
const MIX_MULTIPLIER_B: u64 = 0x94d0_49bb_1331_11eb;
const MIX_SHIFT_A: u32 = 30;
const MIX_SHIFT_B: u32 = 27;
const MIX_SHIFT_C: u32 = 31;
const NOISE_LANE: u64 = 0x243f_6a88_85a3_08d3;
const JUMP_TRIGGER_LANE: u64 = 0x1319_8a2e_0370_7344;
const JUMP_SIZE_LANE: u64 = 0xa409_3822_299f_31d0;
const JUMP_SIGN_LANE: u64 = 0x082e_fa98_ec4e_6c89;

const CANDIDATE_PRICE_STEPS_PER_DAY: u32 = 12;
const CANDIDATE_DRIFT_PER_STEP_PPM: i64 = 150;
const CANDIDATE_VOLATILITY_PER_STEP_PPM: i64 = 2_500;
const CANDIDATE_JUMP_PROBABILITY_PER_STEP_PPM: i64 = 8_333;
const CANDIDATE_JUMP_MIN_PPM: i64 = 5_000;
const CANDIDATE_JUMP_MAX_PPM: i64 = 35_000;
const CANDIDATE_ANCHOR_REVERSION_PER_STEP_PPM: i64 = 25_000;
const CANDIDATE_PRESSURE_DECAY_PER_STEP_PPM: i64 = 120_000;
const CANDIDATE_PERMANENT_DECAY_PER_STEP_PPM: i64 = 5_000;
const CANDIDATE_IMPACT_PASS_THROUGH_PER_STEP_PPM: i64 = 80_000;
const CANDIDATE_PERMANENT_IMPACT_PER_TURNOVER_BPS: i64 = 25;

/// 价格路径核的稳定错误类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum PricePathErrorCodeV1 {
    /// 参数超出声明范围或字段组合不成立。
    InvalidParameters,
    /// 日计划字段、报价派生或计划身份不成立。
    InvalidPlan,
    /// 日状态进度、OHLC、报价、成交量或版本不满足不变量。
    InvalidState,
    /// 标的、代次或日身份在计划与状态之间不一致。
    InvalidIdentity,
    /// 声明的规范哈希格式错误或与字段重算结果不一致。
    InvalidHash,
    /// 成交数量、方向、步次或成交上下文不合法。
    InvalidFill,
    /// 当日所有内部步已完成，不能继续步进或成交。
    DayComplete,
    /// 当日尚未完成全部内部步，不能生成日终聚合。
    DayNotComplete,
    /// 受检整数、价格域或规范有符号 long 范围溢出。
    ArithmeticOverflow,
    /// 规范哈希编码失败。
    HashEncoding,
    /// 现有成交冲击策略拒绝本次成交迁移。
    ImpactPolicy,
}

impl PricePathErrorCodeV1 {
    /// 返回稳定的跨边界诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidParameters => "SXB-PRICE-PATH-PARAMETERS",
            Self::InvalidPlan => "SXB-PRICE-PATH-PLAN",
            Self::InvalidState => "SXB-PRICE-PATH-STATE",
            Self::InvalidIdentity => "SXB-PRICE-PATH-IDENTITY",
            Self::InvalidHash => "SXB-PRICE-PATH-HASH",
            Self::InvalidFill => "SXB-PRICE-PATH-FILL",
            Self::DayComplete => "SXB-PRICE-PATH-DAY-COMPLETE",
            Self::DayNotComplete => "SXB-PRICE-PATH-DAY-INCOMPLETE",
            Self::ArithmeticOverflow => "SXB-PRICE-PATH-OVERFLOW",
            Self::HashEncoding => "SXB-PRICE-PATH-HASH-ENCODING",
            Self::ImpactPolicy => "SXB-PRICE-PATH-IMPACT",
        }
    }
}

/// 价格路径核失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PricePathErrorV1 {
    code: PricePathErrorCodeV1,
    diagnostic: String,
}

impl PricePathErrorV1 {
    fn new(code: PricePathErrorCodeV1, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> PricePathErrorCodeV1 {
        self.code
    }

    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(&self) -> &'static str {
        self.code.diagnostic_code()
    }

    /// 返回当前失败的具体诊断。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for PricePathErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{}: {}", self.diagnostic_code(), self.diagnostic)
    }
}

impl Error for PricePathErrorV1 {}

/// 版本化价格路径参数的可编辑输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PricePathParametersInputV1 {
    /// 模型版本标识，必须为非空规范小写标识。
    pub model_version: String,
    /// 每个外部市场日执行的内部价格步数，必须大于零。
    pub price_steps_per_day: u32,
    /// 每步确定性漂移百万分率。
    pub drift_per_step_ppm: RatePpm,
    /// 每步确定性波动最大振幅百万分率。
    pub volatility_per_step_ppm: RatePpm,
    /// 每步触发跳跃的概率百万分率。
    pub jump_probability_per_step_ppm: RatePpm,
    /// 跳跃最小相对振幅百万分率。
    pub jump_min_ppm: RatePpm,
    /// 跳跃最大相对振幅百万分率。
    pub jump_max_ppm: RatePpm,
    /// 每步向日内基准锚回归的比例百万分率。
    pub anchor_reversion_per_step_ppm: RatePpm,
    /// 每步库存压力衰减比例百万分率。
    pub pressure_decay_per_step_ppm: RatePpm,
    /// 每步永久冲击衰减比例百万分率。
    pub permanent_impact_decay_per_step_ppm: RatePpm,
    /// 每步将现有冲击存量传递到价格的百万分率权重。
    pub impact_pass_through_per_step_ppm: RatePpm,
    /// 每单位日基础成交量产生并锁定的永久冲击基点。
    pub permanent_impact_per_turnover_bps: RateBps,
}

/// 经严格校验并带有规范策略哈希的价格路径参数。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PricePathParametersV1 {
    schema_version: u32,
    canonical_encoding_version: u32,
    model_version: String,
    price_steps_per_day: u32,
    drift_per_step_ppm: RatePpm,
    volatility_per_step_ppm: RatePpm,
    jump_probability_per_step_ppm: RatePpm,
    jump_min_ppm: RatePpm,
    jump_max_ppm: RatePpm,
    anchor_reversion_per_step_ppm: RatePpm,
    pressure_decay_per_step_ppm: RatePpm,
    permanent_impact_decay_per_step_ppm: RatePpm,
    impact_pass_through_per_step_ppm: RatePpm,
    permanent_impact_per_turnover_bps: RateBps,
    policy_hash: String,
}

impl PricePathParametersV1 {
    /// 创建并校验参数，同时派生规范策略哈希。
    pub fn new(input: PricePathParametersInputV1) -> Result<Self, PricePathErrorV1> {
        validate_model_version(&input.model_version)?;
        if input.price_steps_per_day == 0 {
            return Err(failure(
                PricePathErrorCodeV1::InvalidParameters,
                "priceStepsPerDay must be positive",
            ));
        }
        validate_signed_step_ppm(input.drift_per_step_ppm, "driftPerStepPpm")?;
        validate_unit_ppm(input.volatility_per_step_ppm, "volatilityPerStepPpm")?;
        validate_unit_ppm(
            input.jump_probability_per_step_ppm,
            "jumpProbabilityPerStepPpm",
        )?;
        validate_unit_ppm(input.jump_min_ppm, "jumpMinPpm")?;
        validate_unit_ppm(input.jump_max_ppm, "jumpMaxPpm")?;
        if input.jump_max_ppm < input.jump_min_ppm {
            return Err(failure(
                PricePathErrorCodeV1::InvalidParameters,
                "jumpMaxPpm must not be below jumpMinPpm",
            ));
        }
        validate_unit_ppm(
            input.anchor_reversion_per_step_ppm,
            "anchorReversionPerStepPpm",
        )?;
        validate_unit_ppm(input.pressure_decay_per_step_ppm, "pressureDecayPerStepPpm")?;
        validate_unit_ppm(
            input.permanent_impact_decay_per_step_ppm,
            "permanentImpactDecayPerStepPpm",
        )?;
        validate_unit_ppm(
            input.impact_pass_through_per_step_ppm,
            "impactPassThroughPerStepPpm",
        )?;
        if input.permanent_impact_per_turnover_bps.minor_units() < 0 {
            return Err(failure(
                PricePathErrorCodeV1::InvalidParameters,
                "permanentImpactPerTurnoverBps must be non-negative",
            ));
        }
        let mut parameters = Self {
            schema_version: PRICE_PATH_SCHEMA_VERSION,
            canonical_encoding_version: PRICE_PATH_CANONICAL_ENCODING_VERSION,
            model_version: input.model_version,
            price_steps_per_day: input.price_steps_per_day,
            drift_per_step_ppm: input.drift_per_step_ppm,
            volatility_per_step_ppm: input.volatility_per_step_ppm,
            jump_probability_per_step_ppm: input.jump_probability_per_step_ppm,
            jump_min_ppm: input.jump_min_ppm,
            jump_max_ppm: input.jump_max_ppm,
            anchor_reversion_per_step_ppm: input.anchor_reversion_per_step_ppm,
            pressure_decay_per_step_ppm: input.pressure_decay_per_step_ppm,
            permanent_impact_decay_per_step_ppm: input.permanent_impact_decay_per_step_ppm,
            impact_pass_through_per_step_ppm: input.impact_pass_through_per_step_ppm,
            permanent_impact_per_turnover_bps: input.permanent_impact_per_turnover_bps,
            policy_hash: String::new(),
        };
        parameters.policy_hash = parameters.compute_hash()?;
        Ok(parameters)
    }

    /// 从声明哈希恢复参数，并拒绝与当前字段不一致的哈希。
    pub fn with_declared_hash(
        input: PricePathParametersInputV1,
        declared_policy_hash: String,
    ) -> Result<Self, PricePathErrorV1> {
        validate_hash_reference(&declared_policy_hash, "policyHash")?;
        let parameters = Self::new(input)?;
        if parameters.policy_hash != declared_policy_hash {
            return Err(failure(
                PricePathErrorCodeV1::InvalidHash,
                "policyHash does not match canonical parameter fields",
            ));
        }
        Ok(parameters)
    }

    /// 返回默认候选校准参数；这些数值仍须经真实 Campaign 校准冻结。
    pub fn calibration_candidate_v1() -> Result<Self, PricePathErrorV1> {
        Self::new(PricePathParametersInputV1 {
            model_version: PRICE_PATH_MODEL_VERSION.to_owned(),
            price_steps_per_day: CANDIDATE_PRICE_STEPS_PER_DAY,
            drift_per_step_ppm: RatePpm::from_ppm(CANDIDATE_DRIFT_PER_STEP_PPM)
                .map_err(map_domain)?,
            volatility_per_step_ppm: RatePpm::from_unit_interval(CANDIDATE_VOLATILITY_PER_STEP_PPM)
                .map_err(map_domain)?,
            jump_probability_per_step_ppm: RatePpm::from_unit_interval(
                CANDIDATE_JUMP_PROBABILITY_PER_STEP_PPM,
            )
            .map_err(map_domain)?,
            jump_min_ppm: RatePpm::from_unit_interval(CANDIDATE_JUMP_MIN_PPM)
                .map_err(map_domain)?,
            jump_max_ppm: RatePpm::from_unit_interval(CANDIDATE_JUMP_MAX_PPM)
                .map_err(map_domain)?,
            anchor_reversion_per_step_ppm: RatePpm::from_unit_interval(
                CANDIDATE_ANCHOR_REVERSION_PER_STEP_PPM,
            )
            .map_err(map_domain)?,
            pressure_decay_per_step_ppm: RatePpm::from_unit_interval(
                CANDIDATE_PRESSURE_DECAY_PER_STEP_PPM,
            )
            .map_err(map_domain)?,
            permanent_impact_decay_per_step_ppm: RatePpm::from_unit_interval(
                CANDIDATE_PERMANENT_DECAY_PER_STEP_PPM,
            )
            .map_err(map_domain)?,
            impact_pass_through_per_step_ppm: RatePpm::from_unit_interval(
                CANDIDATE_IMPACT_PASS_THROUGH_PER_STEP_PPM,
            )
            .map_err(map_domain)?,
            permanent_impact_per_turnover_bps: RateBps::from_bps(
                CANDIDATE_PERMANENT_IMPACT_PER_TURNOVER_BPS,
            )
            .map_err(map_domain)?,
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

    /// 返回模型版本标识。
    #[must_use]
    pub fn model_version(&self) -> &str {
        &self.model_version
    }

    /// 返回每日内部价格步数。
    #[must_use]
    pub const fn price_steps_per_day(&self) -> u32 {
        self.price_steps_per_day
    }

    /// 返回每步确定性漂移。
    #[must_use]
    pub const fn drift_per_step_ppm(&self) -> RatePpm {
        self.drift_per_step_ppm
    }

    /// 返回每步波动振幅。
    #[must_use]
    pub const fn volatility_per_step_ppm(&self) -> RatePpm {
        self.volatility_per_step_ppm
    }

    /// 返回每步跳跃概率。
    #[must_use]
    pub const fn jump_probability_per_step_ppm(&self) -> RatePpm {
        self.jump_probability_per_step_ppm
    }

    /// 返回跳跃最小相对振幅。
    #[must_use]
    pub const fn jump_min_ppm(&self) -> RatePpm {
        self.jump_min_ppm
    }

    /// 返回跳跃最大相对振幅。
    #[must_use]
    pub const fn jump_max_ppm(&self) -> RatePpm {
        self.jump_max_ppm
    }

    /// 返回每步向日内基准锚回归的比例。
    #[must_use]
    pub const fn anchor_reversion_per_step_ppm(&self) -> RatePpm {
        self.anchor_reversion_per_step_ppm
    }

    /// 返回每步库存压力衰减比例。
    #[must_use]
    pub const fn pressure_decay_per_step_ppm(&self) -> RatePpm {
        self.pressure_decay_per_step_ppm
    }

    /// 返回每步永久冲击衰减比例。
    #[must_use]
    pub const fn permanent_impact_decay_per_step_ppm(&self) -> RatePpm {
        self.permanent_impact_decay_per_step_ppm
    }

    /// 返回每步冲击传递到价格的比例。
    #[must_use]
    pub const fn impact_pass_through_per_step_ppm(&self) -> RatePpm {
        self.impact_pass_through_per_step_ppm
    }

    /// 返回每单位换手产生的永久冲击。
    #[must_use]
    pub const fn permanent_impact_per_turnover_bps(&self) -> RateBps {
        self.permanent_impact_per_turnover_bps
    }

    /// 返回规范策略哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }

    /// 使用 `CanonicalWriter` 重新计算规范策略哈希。
    pub fn recompute_hash(&self) -> Result<String, PricePathErrorV1> {
        self.compute_hash()
    }

    fn compute_hash(&self) -> Result<String, PricePathErrorV1> {
        canonical_writer_hash(PARAMETER_HASH_DOMAIN, |sink| encode_parameters(sink, self))
    }
}

/// 每日价格路径计划的闭合输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DailyPricePathPlanInputV1 {
    /// 标的稳定标识。
    pub instrument_id: String,
    /// 十位数字保存代标识。
    pub generation_id: String,
    /// 当前市场日编号。
    pub day_id: u64,
    /// 当日基本面与市场输入冻结的日内基准锚。
    pub intraday_anchor: Price,
    /// 当日第一步报价使用的开盘参考价。
    pub opening_reference_price: Price,
    /// 基准完整价差。
    pub spread_bps: RateBps,
    /// 实际报价使用的有效完整价差。
    pub effective_spread_bps: RateBps,
    /// 开日期初基础活动量，必须为正。
    pub base_volume_at_open: Quantity,
}

/// 确定性每日价格路径计划，不保存中间样本数组。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DailyPricePathPlanV1 {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    generation_id: String,
    day_id: u64,
    intraday_anchor: Price,
    opening_reference_price: Price,
    spread_bps: RateBps,
    effective_spread_bps: RateBps,
    base_volume_at_open: Quantity,
    parameters: PricePathParametersV1,
    parameter_hash: String,
    seed: u64,
    plan_hash: String,
}

impl DailyPricePathPlanV1 {
    /// 从闭合输入与参数创建计划，并派生确定性 seed 与规范计划哈希。
    pub fn new(
        input: DailyPricePathPlanInputV1,
        parameters: PricePathParametersV1,
    ) -> Result<Self, PricePathErrorV1> {
        parameters_verify(&parameters)?;
        validate_lower_identifier(&input.instrument_id, "instrumentId")?;
        validate_generation_id(&input.generation_id)?;
        validate_plan_day_id(input.day_id)?;
        if input.spread_bps.minor_units() < 0
            || input.effective_spread_bps.minor_units() < 0
            || input.effective_spread_bps < input.spread_bps
        {
            return Err(failure(
                PricePathErrorCodeV1::InvalidPlan,
                "spread rates must be non-negative and effective spread must cover base spread",
            ));
        }
        if input.base_volume_at_open.units() <= 0 {
            return Err(failure(
                PricePathErrorCodeV1::InvalidPlan,
                "baseVolumeAtOpen must be positive",
            ));
        }
        quote_for_clean(input.opening_reference_price, input.effective_spread_bps)?;
        let parameter_hash = parameters.policy_hash.clone();
        let seed = derive_plan_seed(&input, &parameter_hash)?;
        let mut plan = Self {
            schema_version: PRICE_PATH_SCHEMA_VERSION,
            canonical_encoding_version: PRICE_PATH_CANONICAL_ENCODING_VERSION,
            instrument_id: input.instrument_id,
            generation_id: input.generation_id,
            day_id: input.day_id,
            intraday_anchor: input.intraday_anchor,
            opening_reference_price: input.opening_reference_price,
            spread_bps: input.spread_bps,
            effective_spread_bps: input.effective_spread_bps,
            base_volume_at_open: input.base_volume_at_open,
            parameters,
            parameter_hash,
            seed,
            plan_hash: String::new(),
        };
        plan.plan_hash = plan.compute_hash()?;
        Ok(plan)
    }

    /// 从声明哈希恢复计划；seed 仍按输入确定性重算并受哈希校验保护。
    pub fn with_declared_hash(
        input: DailyPricePathPlanInputV1,
        parameters: PricePathParametersV1,
        declared_plan_hash: String,
    ) -> Result<Self, PricePathErrorV1> {
        validate_hash_reference(&declared_plan_hash, "planHash")?;
        let plan = Self::new(input, parameters)?;
        if plan.plan_hash != declared_plan_hash {
            return Err(failure(
                PricePathErrorCodeV1::InvalidHash,
                "planHash does not match canonical plan fields",
            ));
        }
        Ok(plan)
    }

    /// 从持久化 seed 与声明哈希恢复计划，并拒绝任一字段不一致。
    pub fn restore(
        input: DailyPricePathPlanInputV1,
        parameters: PricePathParametersV1,
        declared_seed: u64,
        declared_plan_hash: String,
    ) -> Result<Self, PricePathErrorV1> {
        validate_hash_reference(&declared_plan_hash, "planHash")?;
        let plan = Self::new(input, parameters)?;
        if plan.seed != declared_seed {
            return Err(failure(
                PricePathErrorCodeV1::InvalidHash,
                "declared seed does not match the deterministic plan seed",
            ));
        }
        if plan.plan_hash != declared_plan_hash {
            return Err(failure(
                PricePathErrorCodeV1::InvalidHash,
                "planHash does not match canonical plan fields",
            ));
        }
        Ok(plan)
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

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回保存代身份。
    #[must_use]
    pub fn generation_id(&self) -> &str {
        &self.generation_id
    }

    /// 返回市场日编号。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回日内基准锚。
    #[must_use]
    pub const fn intraday_anchor(&self) -> Price {
        self.intraday_anchor
    }

    /// 返回开盘参考价。
    #[must_use]
    pub const fn opening_reference_price(&self) -> Price {
        self.opening_reference_price
    }

    /// 返回基准完整价差。
    #[must_use]
    pub const fn spread_bps(&self) -> RateBps {
        self.spread_bps
    }

    /// 返回有效完整价差。
    #[must_use]
    pub const fn effective_spread_bps(&self) -> RateBps {
        self.effective_spread_bps
    }

    /// 返回开日期初基础活动量。
    #[must_use]
    pub const fn base_volume_at_open(&self) -> Quantity {
        self.base_volume_at_open
    }

    /// 返回完整版本化参数。
    #[must_use]
    pub const fn parameters(&self) -> &PricePathParametersV1 {
        &self.parameters
    }

    /// 返回规范参数哈希。
    #[must_use]
    pub fn parameter_hash(&self) -> &str {
        &self.parameter_hash
    }

    /// 返回确定性随机种子。
    #[must_use]
    pub const fn seed(&self) -> u64 {
        self.seed
    }

    /// 返回规范计划哈希。
    #[must_use]
    pub fn plan_hash(&self) -> &str {
        &self.plan_hash
    }

    /// 使用 `CanonicalWriter` 重算计划哈希。
    pub fn recompute_hash(&self) -> Result<String, PricePathErrorV1> {
        self.compute_hash()
    }

    /// 校验参数哈希、声明哈希和计划字段闭合。
    pub fn validate(&self) -> Result<(), PricePathErrorV1> {
        parameters_verify(&self.parameters)?;
        if self.parameter_hash != self.parameters.policy_hash {
            return Err(failure(
                PricePathErrorCodeV1::InvalidHash,
                "plan parameterHash does not match embedded parameters",
            ));
        }
        validate_plan_day_id(self.day_id)?;
        if self.plan_hash != self.compute_hash()? {
            return Err(failure(
                PricePathErrorCodeV1::InvalidHash,
                "planHash does not re-derive from canonical plan fields",
            ));
        }
        Ok(())
    }

    fn compute_hash(&self) -> Result<String, PricePathErrorV1> {
        canonical_writer_hash(PLAN_HASH_DOMAIN, |sink| encode_plan(sink, self))
    }
}

/// 日状态恢复时的完整持久化输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PricePathDayStateInputV1 {
    /// 恢复的标的身份。
    pub instrument_id: String,
    /// 恢复的保存代身份。
    pub generation_id: String,
    /// 恢复的市场日编号。
    pub day_id: u64,
    /// 已完成或当前所在的内部步索引，范围为 `[0, priceStepsPerDay]`。
    pub step_index: u32,
    /// 当前 clean mark。
    pub clean_mark: Price,
    /// 当前 bid。
    pub bid: Price,
    /// 当前 ask。
    pub ask: Price,
    /// 当日真实开盘价。
    pub open: Price,
    /// 当日真实最高价。
    pub high: Price,
    /// 当日真实最低价。
    pub low: Price,
    /// 当日最新真实价格。
    pub last: Price,
    /// 当日累计成交量。
    pub volume: Quantity,
    /// 当日累计成交笔数。
    pub fill_count: u64,
    /// 当前完整冲击状态。
    pub impact_state: ImpactState,
    /// 日状态转换版本。
    pub state_version: u64,
}

/// 可持久化并可直接恢复步进的日内路径状态。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PricePathDayStateV1 {
    schema_version: u32,
    canonical_encoding_version: u32,
    plan_hash: String,
    instrument_id: String,
    generation_id: String,
    day_id: u64,
    step_index: u32,
    clean_mark: Price,
    bid: Price,
    ask: Price,
    open: Price,
    high: Price,
    low: Price,
    last: Price,
    volume: Quantity,
    fill_count: u64,
    impact_state: ImpactState,
    state_version: u64,
    state_hash: String,
}

impl PricePathDayStateV1 {
    /// 在日初创建真实开盘状态；OHLC 初始值全部等于开盘参考价。
    pub fn start_day(
        plan: &DailyPricePathPlanV1,
        initial_impact: ImpactState,
    ) -> Result<Self, PricePathErrorV1> {
        plan.validate()?;
        validate_impact_state(&initial_impact)?;
        if initial_impact.instrument_id() != plan.instrument_id {
            return Err(failure(
                PricePathErrorCodeV1::InvalidIdentity,
                "initial ImpactState instrument does not match the daily plan",
            ));
        }
        let quote = quote_for_clean(plan.opening_reference_price, plan.effective_spread_bps)?;
        let mut state = Self {
            schema_version: PRICE_PATH_SCHEMA_VERSION,
            canonical_encoding_version: PRICE_PATH_CANONICAL_ENCODING_VERSION,
            plan_hash: plan.plan_hash.clone(),
            instrument_id: plan.instrument_id.clone(),
            generation_id: plan.generation_id.clone(),
            day_id: plan.day_id,
            step_index: 0,
            clean_mark: plan.opening_reference_price,
            bid: quote.bid,
            ask: quote.ask,
            open: plan.opening_reference_price,
            high: plan.opening_reference_price,
            low: plan.opening_reference_price,
            last: plan.opening_reference_price,
            volume: Quantity::from_units(0).map_err(map_domain)?,
            fill_count: 0,
            impact_state: initial_impact,
            state_version: 0,
            state_hash: String::new(),
        };
        state.state_hash = state.compute_hash()?;
        Ok(state)
    }

    /// 从计划与持久化输入恢复状态，并严格验证身份、字段闭合和声明哈希。
    pub fn restore(
        plan: &DailyPricePathPlanV1,
        input: PricePathDayStateInputV1,
        declared_state_hash: String,
    ) -> Result<Self, PricePathErrorV1> {
        plan.validate()?;
        validate_hash_reference(&declared_state_hash, "stateHash")?;
        let state = Self {
            schema_version: PRICE_PATH_SCHEMA_VERSION,
            canonical_encoding_version: PRICE_PATH_CANONICAL_ENCODING_VERSION,
            plan_hash: plan.plan_hash.clone(),
            instrument_id: input.instrument_id,
            generation_id: input.generation_id,
            day_id: input.day_id,
            step_index: input.step_index,
            clean_mark: input.clean_mark,
            bid: input.bid,
            ask: input.ask,
            open: input.open,
            high: input.high,
            low: input.low,
            last: input.last,
            volume: input.volume,
            fill_count: input.fill_count,
            impact_state: input.impact_state,
            state_version: input.state_version,
            state_hash: declared_state_hash,
        };
        state.validate(plan)?;
        Ok(state)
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

    /// 返回绑定的计划哈希。
    #[must_use]
    pub fn plan_hash(&self) -> &str {
        &self.plan_hash
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回保存代身份。
    #[must_use]
    pub fn generation_id(&self) -> &str {
        &self.generation_id
    }

    /// 返回市场日编号。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回当前内部步索引。
    #[must_use]
    pub const fn step_index(&self) -> u32 {
        self.step_index
    }

    /// 返回当前 clean mark。
    #[must_use]
    pub const fn clean_mark(&self) -> Price {
        self.clean_mark
    }

    /// 返回当前 bid。
    #[must_use]
    pub const fn bid(&self) -> Price {
        self.bid
    }

    /// 返回当前 ask。
    #[must_use]
    pub const fn ask(&self) -> Price {
        self.ask
    }

    /// 返回当日真实开盘价。
    #[must_use]
    pub const fn open(&self) -> Price {
        self.open
    }

    /// 返回当日真实最高价。
    #[must_use]
    pub const fn high(&self) -> Price {
        self.high
    }

    /// 返回当日真实最低价。
    #[must_use]
    pub const fn low(&self) -> Price {
        self.low
    }

    /// 返回当日最新真实价格。
    #[must_use]
    pub const fn last(&self) -> Price {
        self.last
    }

    /// 返回当日累计成交量。
    #[must_use]
    pub const fn volume(&self) -> Quantity {
        self.volume
    }

    /// 返回当日累计成交笔数。
    #[must_use]
    pub const fn fill_count(&self) -> u64 {
        self.fill_count
    }

    /// 返回当前完整冲击状态。
    #[must_use]
    pub const fn impact_state(&self) -> &ImpactState {
        &self.impact_state
    }

    /// 返回状态转换版本。
    #[must_use]
    pub const fn state_version(&self) -> u64 {
        self.state_version
    }

    /// 返回规范日状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 返回当日是否已经完成全部内部步。
    #[must_use]
    pub fn is_finished(&self, plan: &DailyPricePathPlanV1) -> bool {
        self.step_index == plan.parameters.price_steps_per_day
    }

    /// 用同 tick 的外部干净标记替换当前路径报价，并保留步号、成交量、成交数与冲击状态。
    ///
    /// <p>外部报价不是一次新的路径推进，因此 `state_version` 仍必须等于“已执行步数 + 成交数”；
    /// 新报价会同步更新 bid/ask 与当日高低区间并重算规范哈希，但不会伪造额外成交或内部步。
    pub fn with_external_clean_mark(
        &self,
        plan: &DailyPricePathPlanV1,
        clean_mark: Price,
    ) -> Result<Self, PricePathErrorV1> {
        self.validate(plan)?;
        if clean_mark == self.clean_mark {
            return Ok(self.clone());
        }
        let quote = quote_for_clean(clean_mark, plan.effective_spread_bps)?;
        let mut next = self.clone();
        next.clean_mark = clean_mark;
        next.bid = quote.bid;
        next.ask = quote.ask;
        next.last = clean_mark;
        if clean_mark > next.high {
            next.high = clean_mark;
        }
        if clean_mark < next.low {
            next.low = clean_mark;
        }
        next.state_hash = next.compute_hash()?;
        next.validate(plan)?;
        Ok(next)
    }

    /// 使用 `CanonicalWriter` 重新计算日状态哈希。
    pub fn recompute_hash(&self) -> Result<String, PricePathErrorV1> {
        self.compute_hash()
    }

    /// 严格校验计划身份、报价派生、OHLC、成交量、冲击哈希与状态哈希。
    pub fn validate(&self, plan: &DailyPricePathPlanV1) -> Result<(), PricePathErrorV1> {
        plan.validate()?;
        self.validate_structure(plan)?;
        validate_impact_state(&self.impact_state)?;
        if self.impact_state.instrument_id() != plan.instrument_id {
            return Err(failure(
                PricePathErrorCodeV1::InvalidIdentity,
                "ImpactState instrument does not match the daily plan",
            ));
        }
        if self.state_hash != self.compute_hash()? {
            return Err(failure(
                PricePathErrorCodeV1::InvalidHash,
                "stateHash does not re-derive from canonical state fields",
            ));
        }
        Ok(())
    }

    fn validate_structure(&self, plan: &DailyPricePathPlanV1) -> Result<(), PricePathErrorV1> {
        if self.plan_hash != plan.plan_hash
            || self.instrument_id != plan.instrument_id
            || self.generation_id != plan.generation_id
            || self.day_id != plan.day_id
        {
            return Err(failure(
                PricePathErrorCodeV1::InvalidIdentity,
                "state identity or plan hash does not match the daily plan",
            ));
        }
        if self.step_index > plan.parameters.price_steps_per_day {
            return Err(failure(
                PricePathErrorCodeV1::InvalidState,
                "stepIndex exceeds priceStepsPerDay",
            ));
        }
        let quote = quote_for_clean(self.clean_mark, plan.effective_spread_bps)?;
        if self.bid != quote.bid || self.ask != quote.ask {
            return Err(failure(
                PricePathErrorCodeV1::InvalidState,
                "state bid/ask do not match the effective-spread quote for cleanMark",
            ));
        }
        if self.open != plan.opening_reference_price {
            return Err(failure(
                PricePathErrorCodeV1::InvalidState,
                "state open does not match the plan opening reference price",
            ));
        }
        if self.low > self.open
            || self.open > self.high
            || self.low > self.clean_mark
            || self.clean_mark > self.high
            || self.low > self.last
            || self.last > self.high
        {
            return Err(failure(
                PricePathErrorCodeV1::InvalidState,
                "open, high, low, cleanMark, and last violate OHLC ordering",
            ));
        }
        if (self.fill_count == 0) != (self.volume.units() == 0) {
            return Err(failure(
                PricePathErrorCodeV1::InvalidState,
                "fillCount and non-zero volume must agree",
            ));
        }
        let expected_version = u64::from(self.step_index)
            .checked_add(self.fill_count)
            .ok_or_else(|| overflow("state version"))?;
        if self.state_version != expected_version {
            return Err(failure(
                PricePathErrorCodeV1::InvalidState,
                "stateVersion must equal completed steps plus fill count",
            ));
        }
        Ok(())
    }

    fn compute_hash(&self) -> Result<String, PricePathErrorV1> {
        canonical_writer_hash(STATE_HASH_DOMAIN, |sink| {
            encode_state(
                sink,
                self,
                HashReferenceInput::Text(&self.impact_state.impact_state_hash),
            )
        })
    }
}

/// 单步真实报价输出。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct PricePathStepQuoteV1 {
    step_index: u32,
    clean_mark: Price,
    bid: Price,
    ask: Price,
}

impl PricePathStepQuoteV1 {
    /// 返回本步完成后的步索引。
    #[must_use]
    pub const fn step_index(self) -> u32 {
        self.step_index
    }

    /// 返回本步真实 clean mark。
    #[must_use]
    pub const fn clean_mark(self) -> Price {
        self.clean_mark
    }

    /// 返回本步真实 bid。
    #[must_use]
    pub const fn bid(self) -> Price {
        self.bid
    }

    /// 返回本步真实 ask。
    #[must_use]
    pub const fn ask(self) -> Price {
        self.ask
    }
}

/// 成交前后基准盘口、执行冲击、成交后报价与最终成交价的闭合投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PricePathFillProjectionV1 {
    side: OrderSide,
    quantity: Quantity,
    baseline_clean_mark: Price,
    baseline_bid: Price,
    baseline_ask: Price,
    realized_permanent_impact: RateBps,
    execution_impact: RateBps,
    after_impact: ImpactState,
    after_clean_mark: Price,
    after_bid: Price,
    after_ask: Price,
    fill_price: Price,
    real_low: Price,
    real_high: Price,
}

impl PricePathFillProjectionV1 {
    /// 返回成交方向。
    #[must_use]
    pub const fn side(&self) -> OrderSide {
        self.side
    }

    /// 返回成交数量。
    #[must_use]
    pub const fn quantity(&self) -> Quantity {
        self.quantity
    }

    /// 返回成交前 clean mark。
    #[must_use]
    pub const fn baseline_clean_mark(&self) -> Price {
        self.baseline_clean_mark
    }

    /// 返回成交前 bid。
    #[must_use]
    pub const fn baseline_bid(&self) -> Price {
        self.baseline_bid
    }

    /// 返回成交前 ask。
    #[must_use]
    pub const fn baseline_ask(&self) -> Price {
        self.baseline_ask
    }

    /// 返回本笔成交主动锁定的永久冲击绝对值。
    #[must_use]
    pub const fn realized_permanent_impact(&self) -> RateBps {
        self.realized_permanent_impact
    }

    /// 返回现有冲击策略计算的平均执行冲击。
    #[must_use]
    pub const fn execution_impact(&self) -> RateBps {
        self.execution_impact
    }

    /// 返回成交后的完整冲击状态。
    #[must_use]
    pub const fn after_impact(&self) -> &ImpactState {
        &self.after_impact
    }

    /// 返回成交后 clean mark。
    #[must_use]
    pub const fn after_clean_mark(&self) -> Price {
        self.after_clean_mark
    }

    /// 返回成交后 bid。
    #[must_use]
    pub const fn after_bid(&self) -> Price {
        self.after_bid
    }

    /// 返回成交后 ask。
    #[must_use]
    pub const fn after_ask(&self) -> Price {
        self.after_ask
    }

    /// 返回本次真实成交价。
    #[must_use]
    pub const fn fill_price(&self) -> Price {
        self.fill_price
    }

    /// 返回本笔成交涉及的真实价格区间下界。
    #[must_use]
    pub const fn real_low(&self) -> Price {
        self.real_low
    }

    /// 返回本笔成交涉及的真实价格区间上界。
    #[must_use]
    pub const fn real_high(&self) -> Price {
        self.real_high
    }
}

/// 完整日终聚合，可直接交给应用层落日线。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DailyPricePathAggregateV1 {
    plan_hash: String,
    state_hash: String,
    instrument_id: String,
    generation_id: String,
    day_id: u64,
    open: Price,
    high: Price,
    low: Price,
    close: Price,
    volume: Quantity,
    final_clean_mark: Price,
    final_bid: Price,
    final_ask: Price,
    final_impact_state: ImpactState,
    state_version: u64,
}

impl DailyPricePathAggregateV1 {
    /// 返回规范计划哈希。
    #[must_use]
    pub fn plan_hash(&self) -> &str {
        &self.plan_hash
    }

    /// 返回完成日的规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回保存代身份。
    #[must_use]
    pub fn generation_id(&self) -> &str {
        &self.generation_id
    }

    /// 返回市场日编号。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回真实开盘价。
    #[must_use]
    pub const fn open(&self) -> Price {
        self.open
    }

    /// 返回真实最高价。
    #[must_use]
    pub const fn high(&self) -> Price {
        self.high
    }

    /// 返回真实最低价。
    #[must_use]
    pub const fn low(&self) -> Price {
        self.low
    }

    /// 返回真实收盘价。
    #[must_use]
    pub const fn close(&self) -> Price {
        self.close
    }

    /// 返回当日成交量。
    #[must_use]
    pub const fn volume(&self) -> Quantity {
        self.volume
    }

    /// 返回最终 clean mark。
    #[must_use]
    pub const fn final_clean_mark(&self) -> Price {
        self.final_clean_mark
    }

    /// 返回最终 bid。
    #[must_use]
    pub const fn final_bid(&self) -> Price {
        self.final_bid
    }

    /// 返回最终 ask。
    #[must_use]
    pub const fn final_ask(&self) -> Price {
        self.final_ask
    }

    /// 返回最终完整冲击状态。
    #[must_use]
    pub const fn final_impact_state(&self) -> &ImpactState {
        &self.final_impact_state
    }

    /// 返回最终状态版本。
    #[must_use]
    pub const fn state_version(&self) -> u64 {
        self.state_version
    }
}

/// 沿真实路径推进一步并聚合 OHLC。
///
/// 成功路径只原地更新固定大小字段与已分配哈希缓冲区，不构造中间样本或调用 `CanonicalWriter`。
pub fn advance_step(
    plan: &DailyPricePathPlanV1,
    state: &mut PricePathDayStateV1,
) -> Result<PricePathStepQuoteV1, PricePathErrorV1> {
    validate_plan_fast(plan)?;
    validate_state_fast(plan, state)?;
    let next_step = state
        .step_index
        .checked_add(1)
        .ok_or_else(|| overflow("step index"))?;
    if next_step > plan.parameters.price_steps_per_day {
        return Err(failure(
            PricePathErrorCodeV1::DayComplete,
            "all configured price steps have already completed",
        ));
    }
    let next_state_version = state
        .state_version
        .checked_add(1)
        .ok_or_else(|| overflow("state version"))?;
    require_signed_long(next_state_version, "stateVersion")?;

    let next_clean = compute_next_clean_mark(plan, state, next_step)?;
    let next_quote = quote_for_clean(next_clean, plan.effective_spread_bps)?;
    let next_high = state.high.max(next_clean);
    let next_low = state.low.min(next_clean);

    let pressure_decay = plan.parameters.pressure_decay_per_step_ppm.ppm();
    let permanent_decay = plan.parameters.permanent_impact_decay_per_step_ppm.ppm();
    let pressure_retention = PPM_DENOMINATOR
        .checked_sub(pressure_decay)
        .ok_or_else(|| overflow("pressure retention"))?;
    let permanent_retention = PPM_DENOMINATOR
        .checked_sub(permanent_decay)
        .ok_or_else(|| overflow("permanent impact retention"))?;
    let next_pressure = mul_div_half_away(
        state.impact_state.inventory_pressure_bps.minor_units(),
        pressure_retention,
        PPM_DENOMINATOR,
    )
    .map_err(map_math)?;
    let next_permanent = mul_div_half_away(
        state.impact_state.permanent_impact.minor_units(),
        permanent_retention,
        PPM_DENOMINATOR,
    )
    .map_err(map_math)?;
    let next_decay_tick = state
        .impact_state
        .last_decay_tick
        .checked_add(1)
        .ok_or_else(|| overflow("impact decay tick"))?;
    require_signed_long(next_decay_tick, "lastDecayTick")?;
    let next_impact_version = state
        .impact_state
        .state_version
        .checked_add(1)
        .ok_or_else(|| overflow("impact state version"))?;
    require_signed_long(next_impact_version, "impactStateVersion")?;
    let next_pressure_rate = RateBps::from_minor_units(next_pressure).map_err(map_domain)?;
    let next_permanent_rate = RateBps::from_minor_units(next_permanent).map_err(map_domain)?;

    let next_impact_digest = streaming_impact_digest(
        &state.impact_state,
        next_permanent,
        next_pressure,
        next_decay_tick,
        next_impact_version,
    )?;
    let next_state_digest = streaming_state_digest(StateHashView {
        state,
        step_index: next_step,
        clean_mark: next_clean,
        bid: next_quote.bid,
        ask: next_quote.ask,
        high: next_high,
        low: next_low,
        last: next_clean,
        state_version: next_state_version,
        impact_hash: HashReferenceInput::Bytes(&next_impact_digest),
    })?;

    state.step_index = next_step;
    state.clean_mark = next_clean;
    state.bid = next_quote.bid;
    state.ask = next_quote.ask;
    state.high = next_high;
    state.low = next_low;
    state.last = next_clean;
    state.state_version = next_state_version;
    state.impact_state.permanent_impact = next_permanent_rate;
    state.impact_state.inventory_pressure_bps = next_pressure_rate;
    state.impact_state.last_decay_tick = next_decay_tick;
    state.impact_state.state_version = next_impact_version;
    write_digest_hex(
        &mut state.impact_state.impact_state_hash,
        &next_impact_digest,
    );
    write_digest_hex(&mut state.state_hash, &next_state_digest);

    Ok(PricePathStepQuoteV1 {
        step_index: next_step,
        clean_mark: next_clean,
        bid: next_quote.bid,
        ask: next_quote.ask,
    })
}

/// 只读计算一笔通用买卖成交在路径上的完整投影。
///
/// 该函数不修改状态，也不决定账户、保证金或持仓；现金买卖与空头开平仓共用相同方向与数量语义。
pub fn preview_fill_on_path(
    plan: &DailyPricePathPlanV1,
    state: &PricePathDayStateV1,
    side: OrderSide,
    quantity: Quantity,
    impact_policy: &FillImpactTransitionPolicyV1,
) -> Result<PricePathFillProjectionV1, PricePathErrorV1> {
    state.validate(plan)?;
    if quantity.units() <= 0 {
        return Err(failure(
            PricePathErrorCodeV1::InvalidFill,
            "fill quantity must be positive",
        ));
    }
    if state.step_index >= plan.parameters.price_steps_per_day {
        return Err(failure(
            PricePathErrorCodeV1::DayComplete,
            "cannot execute a fill after the final configured step",
        ));
    }
    let next_fill_sequence = state
        .impact_state
        .last_fill_seq
        .checked_add(1)
        .ok_or_else(|| overflow("fill sequence"))?;
    require_signed_long(next_fill_sequence, "lastFillSeq")?;
    let next_impact_version = state
        .impact_state
        .state_version
        .checked_add(1)
        .ok_or_else(|| overflow("impact state version"))?;
    require_signed_long(next_impact_version, "impactStateVersion")?;

    let realized_permanent_impact = realized_permanent_impact(plan, state, side, quantity)?;
    let participant_hash =
        derive_fill_participant_hash(plan, state, side, quantity, next_fill_sequence)?;
    let fill_id = format!("price.path.fill.{next_fill_sequence:016x}");
    let impact_projection = impact_policy
        .project(
            &state.impact_state,
            side,
            quantity,
            plan.base_volume_at_open,
            participant_hash,
            fill_id,
            state.impact_state.last_decay_tick,
            next_fill_sequence,
            realized_permanent_impact,
            next_impact_version,
        )
        .map_err(map_impact_policy)?;
    let execution_impact = impact_projection.execution_impact();
    let after_impact = impact_projection.into_after_state();
    let after_clean = move_price_by_impact(state.clean_mark, side, execution_impact)?;
    let after_quote = quote_for_clean(after_clean, plan.effective_spread_bps)?;
    let fill_price = match side {
        OrderSide::Buy => after_quote.ask,
        OrderSide::Sell => after_quote.bid,
    };
    let real_low = state
        .bid
        .min(after_quote.bid)
        .min(after_clean)
        .min(fill_price);
    let real_high = state
        .ask
        .max(after_quote.ask)
        .max(after_clean)
        .max(fill_price);
    Ok(PricePathFillProjectionV1 {
        side,
        quantity,
        baseline_clean_mark: state.clean_mark,
        baseline_bid: state.bid,
        baseline_ask: state.ask,
        realized_permanent_impact,
        execution_impact,
        after_impact,
        after_clean_mark: after_clean,
        after_bid: after_quote.bid,
        after_ask: after_quote.ask,
        fill_price,
        real_low,
        real_high,
    })
}

/// 校验并提交一笔通用买卖成交，同时返回与只读预览完全一致的投影。
pub fn apply_fill_on_path(
    plan: &DailyPricePathPlanV1,
    state: &mut PricePathDayStateV1,
    side: OrderSide,
    quantity: Quantity,
    impact_policy: &FillImpactTransitionPolicyV1,
) -> Result<PricePathFillProjectionV1, PricePathErrorV1> {
    let projection = preview_fill_on_path(plan, state, side, quantity, impact_policy)?;
    let next_volume = state
        .volume
        .units()
        .checked_add(quantity.units())
        .ok_or_else(|| overflow("day volume"))?;
    let next_volume = Quantity::from_units(next_volume).map_err(map_domain)?;
    let next_fill_count = state
        .fill_count
        .checked_add(1)
        .ok_or_else(|| overflow("fill count"))?;
    require_signed_long(next_fill_count, "fillCount")?;
    let next_state_version = state
        .state_version
        .checked_add(1)
        .ok_or_else(|| overflow("state version"))?;
    require_signed_long(next_state_version, "stateVersion")?;

    let mut candidate = state.clone();
    candidate.clean_mark = projection.after_clean_mark;
    candidate.bid = projection.after_bid;
    candidate.ask = projection.after_ask;
    candidate.high = candidate
        .high
        .max(projection.after_clean_mark)
        .max(projection.fill_price);
    candidate.low = candidate
        .low
        .min(projection.after_clean_mark)
        .min(projection.fill_price);
    candidate.last = projection.fill_price;
    candidate.volume = next_volume;
    candidate.fill_count = next_fill_count;
    candidate.impact_state = projection.after_impact.clone();
    candidate.state_version = next_state_version;
    candidate.state_hash = candidate.compute_hash()?;
    candidate.validate(plan)?;
    *state = candidate;
    Ok(projection)
}

/// 在全部内部步完成后产出日终聚合；未完成日拒绝生成或补造日线。
pub fn finish_day(
    plan: &DailyPricePathPlanV1,
    state: &PricePathDayStateV1,
) -> Result<DailyPricePathAggregateV1, PricePathErrorV1> {
    state.validate(plan)?;
    if state.step_index != plan.parameters.price_steps_per_day {
        return Err(failure(
            PricePathErrorCodeV1::DayNotComplete,
            "cannot finalize a day before all configured price steps complete",
        ));
    }
    Ok(DailyPricePathAggregateV1 {
        plan_hash: state.plan_hash.clone(),
        state_hash: state.state_hash.clone(),
        instrument_id: state.instrument_id.clone(),
        generation_id: state.generation_id.clone(),
        day_id: state.day_id,
        open: state.open,
        high: state.high,
        low: state.low,
        close: state.last,
        volume: state.volume,
        final_clean_mark: state.clean_mark,
        final_bid: state.bid,
        final_ask: state.ask,
        final_impact_state: state.impact_state.clone(),
        state_version: state.state_version,
    })
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct PricePathQuoteV1 {
    bid: Price,
    ask: Price,
}

#[derive(Clone, Copy)]
enum HashReferenceInput<'a> {
    Text(&'a str),
    Bytes(&'a [u8; 32]),
}

trait CanonicalSink {
    fn text(&mut self, value: &str) -> Result<(), PricePathErrorV1>;

    fn unsigned_int(&mut self, tag: &str, value: u32) -> Result<(), PricePathErrorV1>;

    fn signed_long(&mut self, tag: &str, value: i64) -> Result<(), PricePathErrorV1>;

    fn hash_reference(&mut self, tag: &str, value: &str) -> Result<(), PricePathErrorV1>;

    fn raw_hash_reference(&mut self, tag: &str, value: &[u8; 32]) -> Result<(), PricePathErrorV1>;

    fn optional_hash_reference(
        &mut self,
        tag: &str,
        value: Option<&str>,
    ) -> Result<(), PricePathErrorV1>;

    fn optional_text(&mut self, tag: &str, value: Option<&str>) -> Result<(), PricePathErrorV1>;
}

struct WriterSink<'a> {
    writer: &'a mut CanonicalWriter,
}

impl CanonicalSink for WriterSink<'_> {
    fn text(&mut self, value: &str) -> Result<(), PricePathErrorV1> {
        self.writer.text(value).map_err(map_canonical)
    }

    fn unsigned_int(&mut self, tag: &str, value: u32) -> Result<(), PricePathErrorV1> {
        self.writer.unsigned_int(tag, value).map_err(map_canonical)
    }

    fn signed_long(&mut self, tag: &str, value: i64) -> Result<(), PricePathErrorV1> {
        self.writer.signed_long(tag, value).map_err(map_canonical)
    }

    fn hash_reference(&mut self, tag: &str, value: &str) -> Result<(), PricePathErrorV1> {
        self.writer
            .hash_reference(tag, value)
            .map_err(map_canonical)
    }

    fn raw_hash_reference(&mut self, tag: &str, value: &[u8; 32]) -> Result<(), PricePathErrorV1> {
        let mut text = [0_u8; 64];
        for (index, byte) in value.iter().enumerate() {
            let offset = index.wrapping_mul(2);
            text[offset] = HEX_LOWER[usize::from(byte >> 4)];
            text[offset.wrapping_add(1)] = HEX_LOWER[usize::from(byte & 0x0f)];
        }
        let hash = std::str::from_utf8(&text).map_err(|_| {
            failure(
                PricePathErrorCodeV1::HashEncoding,
                "digest hex encoding is not UTF-8",
            )
        })?;
        self.writer.hash_reference(tag, hash).map_err(map_canonical)
    }

    fn optional_hash_reference(
        &mut self,
        tag: &str,
        value: Option<&str>,
    ) -> Result<(), PricePathErrorV1> {
        self.writer
            .optional_hash_reference(tag, value)
            .map_err(map_canonical)
    }

    fn optional_text(&mut self, tag: &str, value: Option<&str>) -> Result<(), PricePathErrorV1> {
        self.writer.optional_text(tag, value).map_err(map_canonical)
    }
}

struct StreamingCanonicalHasher {
    sha: Sha256Stream,
}

impl StreamingCanonicalHasher {
    fn new() -> Self {
        Self {
            sha: Sha256Stream::new(),
        }
    }

    fn finish(self) -> [u8; 32] {
        self.sha.finalize()
    }
}

impl CanonicalSink for StreamingCanonicalHasher {
    fn text(&mut self, value: &str) -> Result<(), PricePathErrorV1> {
        if value.chars().any(char::is_control) {
            return Err(failure(
                PricePathErrorCodeV1::HashEncoding,
                "canonical text contains a control character",
            ));
        }
        let length = u32::try_from(value.len()).map_err(|_| {
            failure(
                PricePathErrorCodeV1::HashEncoding,
                "canonical text length overflows u32",
            )
        })?;
        self.sha.update(&length.to_be_bytes());
        self.sha.update(value.as_bytes());
        Ok(())
    }

    fn unsigned_int(&mut self, tag: &str, value: u32) -> Result<(), PricePathErrorV1> {
        self.text(tag)?;
        self.sha.update(&value.to_be_bytes());
        Ok(())
    }

    fn signed_long(&mut self, tag: &str, value: i64) -> Result<(), PricePathErrorV1> {
        self.text(tag)?;
        self.sha.update(&value.to_be_bytes());
        Ok(())
    }

    fn hash_reference(&mut self, tag: &str, value: &str) -> Result<(), PricePathErrorV1> {
        self.text(tag)?;
        let bytes = decode_hash_reference(value)?;
        self.sha.update(&bytes);
        Ok(())
    }

    fn raw_hash_reference(&mut self, tag: &str, value: &[u8; 32]) -> Result<(), PricePathErrorV1> {
        self.text(tag)?;
        self.sha.update(value);
        Ok(())
    }

    fn optional_hash_reference(
        &mut self,
        tag: &str,
        value: Option<&str>,
    ) -> Result<(), PricePathErrorV1> {
        self.text(tag)?;
        match value {
            None => self.sha.update(&[0]),
            Some(value) => {
                self.sha.update(&[1]);
                let bytes = decode_hash_reference(value)?;
                self.sha.update(&bytes);
            }
        }
        Ok(())
    }

    fn optional_text(&mut self, tag: &str, value: Option<&str>) -> Result<(), PricePathErrorV1> {
        self.text(tag)?;
        match value {
            None => self.sha.update(&[0]),
            Some(value) => {
                self.sha.update(&[1]);
                self.text(value)?;
            }
        }
        Ok(())
    }
}

const HEX_LOWER: &[u8; 16] = b"0123456789abcdef";

// SHA-256 为固定规范字节流提供栈上增量压缩，避免热步进分配临时规范缓冲区。
struct Sha256Stream {
    state: [u32; 8],
    buffer: [u8; 64],
    buffer_len: usize,
    total_bytes: u64,
}

impl Sha256Stream {
    const fn new() -> Self {
        Self {
            state: [
                0x6a09_e667,
                0xbb67_ae85,
                0x3c6e_f372,
                0xa54f_f53a,
                0x510e_527f,
                0x9b05_688c,
                0x1f83_d9ab,
                0x5be0_cd19,
            ],
            buffer: [0; 64],
            buffer_len: 0,
            total_bytes: 0,
        }
    }

    fn update(&mut self, data: &[u8]) {
        self.total_bytes = self.total_bytes.wrapping_add(data.len() as u64);
        let mut offset = 0_usize;
        while offset < data.len() {
            let available = 64_usize.wrapping_sub(self.buffer_len);
            let remaining = data.len().wrapping_sub(offset);
            let take = available.min(remaining);
            let end = self.buffer_len.wrapping_add(take);
            self.buffer[self.buffer_len..end]
                .copy_from_slice(&data[offset..offset.wrapping_add(take)]);
            self.buffer_len = end;
            offset = offset.wrapping_add(take);
            if self.buffer_len == 64 {
                let block = self.buffer;
                self.compress(&block);
                self.buffer_len = 0;
            }
        }
    }

    fn finalize(mut self) -> [u8; 32] {
        let bit_len = self.total_bytes.wrapping_mul(8);
        let mut padded = [0_u8; 128];
        padded[..self.buffer_len].copy_from_slice(&self.buffer[..self.buffer_len]);
        padded[self.buffer_len] = 0x80;
        if self.buffer_len < 56 {
            padded[56..64].copy_from_slice(&bit_len.to_be_bytes());
            self.compress(&padded[..64]);
        } else {
            padded[120..128].copy_from_slice(&bit_len.to_be_bytes());
            self.compress(&padded[..64]);
            self.compress(&padded[64..128]);
        }
        let mut digest = [0_u8; 32];
        for (index, word) in self.state.iter().enumerate() {
            let offset = index.wrapping_mul(4);
            digest[offset..offset.wrapping_add(4)].copy_from_slice(&word.to_be_bytes());
        }
        digest
    }

    fn compress(&mut self, block: &[u8]) {
        let mut words = [0_u32; 64];
        for (index, word) in words.iter_mut().take(16).enumerate() {
            let offset = index.wrapping_mul(4);
            *word = u32::from_be_bytes([
                block[offset],
                block[offset.wrapping_add(1)],
                block[offset.wrapping_add(2)],
                block[offset.wrapping_add(3)],
            ]);
        }
        for index in 16..64_usize {
            let w15 = words[index.wrapping_sub(15)];
            let s0 = w15.rotate_right(7) ^ w15.rotate_right(18) ^ (w15 >> 3);
            let w2 = words[index.wrapping_sub(2)];
            let s1 = w2.rotate_right(17) ^ w2.rotate_right(19) ^ (w2 >> 10);
            words[index] = words[index.wrapping_sub(16)]
                .wrapping_add(s0)
                .wrapping_add(words[index.wrapping_sub(7)])
                .wrapping_add(s1);
        }

        let mut a = self.state[0];
        let mut b = self.state[1];
        let mut c = self.state[2];
        let mut d = self.state[3];
        let mut e = self.state[4];
        let mut f = self.state[5];
        let mut g = self.state[6];
        let mut h = self.state[7];
        for index in 0..64_usize {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let choose = (e & f) ^ ((!e) & g);
            let temp1 = h
                .wrapping_add(s1)
                .wrapping_add(choose)
                .wrapping_add(SHA256_K[index])
                .wrapping_add(words[index]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let majority = (a & b) ^ (a & c) ^ (b & c);
            let temp2 = s0.wrapping_add(majority);
            h = g;
            g = f;
            f = e;
            e = d.wrapping_add(temp1);
            d = c;
            c = b;
            b = a;
            a = temp1.wrapping_add(temp2);
        }
        self.state[0] = self.state[0].wrapping_add(a);
        self.state[1] = self.state[1].wrapping_add(b);
        self.state[2] = self.state[2].wrapping_add(c);
        self.state[3] = self.state[3].wrapping_add(d);
        self.state[4] = self.state[4].wrapping_add(e);
        self.state[5] = self.state[5].wrapping_add(f);
        self.state[6] = self.state[6].wrapping_add(g);
        self.state[7] = self.state[7].wrapping_add(h);
    }
}

const SHA256_K: [u32; 64] = [
    0x428a_2f98,
    0x7137_4491,
    0xb5c0_fbcf,
    0xe9b5_dba5,
    0x3956_c25b,
    0x59f1_11f1,
    0x923f_82a4,
    0xab1c_5ed5,
    0xd807_aa98,
    0x1283_5b01,
    0x2431_85be,
    0x550c_7dc3,
    0x72be_5d74,
    0x80de_b1fe,
    0x9bdc_06a7,
    0xc19b_f174,
    0xe49b_69c1,
    0xefbe_4786,
    0x0fc1_9dc6,
    0x240c_a1cc,
    0x2de9_2c6f,
    0x4a74_84aa,
    0x5cb0_a9dc,
    0x76f9_88da,
    0x983e_5152,
    0xa831_c66d,
    0xb003_27c8,
    0xbf59_7fc7,
    0xc6e0_0bf3,
    0xd5a7_9147,
    0x06ca_6351,
    0x1429_2967,
    0x27b7_0a85,
    0x2e1b_2138,
    0x4d2c_6dfc,
    0x5338_0d13,
    0x650a_7354,
    0x766a_0abb,
    0x81c2_c92e,
    0x9272_2c85,
    0xa2bf_e8a1,
    0xa81a_664b,
    0xc24b_8b70,
    0xc76c_51a3,
    0xd192_e819,
    0xd699_0624,
    0xf40e_3585,
    0x106a_a070,
    0x19a4_c116,
    0x1e37_6c08,
    0x2748_774c,
    0x34b0_bcb5,
    0x391c_0cb3,
    0x4ed8_aa4a,
    0x5b9c_ca4f,
    0x682e_6ff3,
    0x748f_82ee,
    0x78a5_636f,
    0x84c8_7814,
    0x8cc7_0208,
    0x90be_fffa,
    0xa450_6ceb,
    0xbef9_a3f7,
    0xc671_78f2,
];

fn validate_parameters_shape(parameters: &PricePathParametersV1) -> Result<(), PricePathErrorV1> {
    if parameters.schema_version != PRICE_PATH_SCHEMA_VERSION
        || parameters.canonical_encoding_version != PRICE_PATH_CANONICAL_ENCODING_VERSION
    {
        return Err(failure(
            PricePathErrorCodeV1::InvalidParameters,
            "parameter schema or canonical encoding version mismatch",
        ));
    }
    validate_model_version(&parameters.model_version)?;
    if parameters.price_steps_per_day == 0 {
        return Err(failure(
            PricePathErrorCodeV1::InvalidParameters,
            "priceStepsPerDay must be positive",
        ));
    }
    validate_signed_step_ppm(parameters.drift_per_step_ppm, "driftPerStepPpm")?;
    validate_unit_ppm(parameters.volatility_per_step_ppm, "volatilityPerStepPpm")?;
    validate_unit_ppm(
        parameters.jump_probability_per_step_ppm,
        "jumpProbabilityPerStepPpm",
    )?;
    validate_unit_ppm(parameters.jump_min_ppm, "jumpMinPpm")?;
    validate_unit_ppm(parameters.jump_max_ppm, "jumpMaxPpm")?;
    if parameters.jump_max_ppm < parameters.jump_min_ppm {
        return Err(failure(
            PricePathErrorCodeV1::InvalidParameters,
            "jumpMaxPpm must not be below jumpMinPpm",
        ));
    }
    validate_unit_ppm(
        parameters.anchor_reversion_per_step_ppm,
        "anchorReversionPerStepPpm",
    )?;
    validate_unit_ppm(
        parameters.pressure_decay_per_step_ppm,
        "pressureDecayPerStepPpm",
    )?;
    validate_unit_ppm(
        parameters.permanent_impact_decay_per_step_ppm,
        "permanentImpactDecayPerStepPpm",
    )?;
    validate_unit_ppm(
        parameters.impact_pass_through_per_step_ppm,
        "impactPassThroughPerStepPpm",
    )?;
    if parameters.permanent_impact_per_turnover_bps.minor_units() < 0 {
        return Err(failure(
            PricePathErrorCodeV1::InvalidParameters,
            "permanentImpactPerTurnoverBps must be non-negative",
        ));
    }
    Ok(())
}

fn parameters_verify(parameters: &PricePathParametersV1) -> Result<(), PricePathErrorV1> {
    validate_parameters_shape(parameters)?;
    validate_hash_reference(&parameters.policy_hash, "policyHash")?;
    if parameters.policy_hash != parameters.compute_hash()? {
        return Err(failure(
            PricePathErrorCodeV1::InvalidHash,
            "policyHash does not re-derive from canonical parameter fields",
        ));
    }
    Ok(())
}

fn canonical_writer_hash<F>(domain: &str, encode: F) -> Result<String, PricePathErrorV1>
where
    F: FnOnce(&mut dyn CanonicalSink) -> Result<(), PricePathErrorV1>,
{
    let mut writer = CanonicalWriter::new(domain).map_err(map_canonical)?;
    {
        let mut sink = WriterSink {
            writer: &mut writer,
        };
        encode(&mut sink)?;
    }
    Ok(writer.finish_hex())
}

fn streaming_hash<F>(domain: &str, encode: F) -> Result<[u8; 32], PricePathErrorV1>
where
    F: FnOnce(&mut dyn CanonicalSink) -> Result<(), PricePathErrorV1>,
{
    let mut hasher = StreamingCanonicalHasher::new();
    hasher.text(domain)?;
    encode(&mut hasher)?;
    Ok(hasher.finish())
}

fn encode_parameters(
    sink: &mut dyn CanonicalSink,
    parameters: &PricePathParametersV1,
) -> Result<(), PricePathErrorV1> {
    sink.unsigned_int("schemaVersion", parameters.schema_version)?;
    sink.unsigned_int(
        "canonicalEncodingVersion",
        parameters.canonical_encoding_version,
    )?;
    sink.text("modelVersion")?;
    sink.text(&parameters.model_version)?;
    sink.unsigned_int("priceStepsPerDay", parameters.price_steps_per_day)?;
    sink.signed_long("driftPerStepPpm", parameters.drift_per_step_ppm.ppm())?;
    sink.signed_long(
        "volatilityPerStepPpm",
        parameters.volatility_per_step_ppm.ppm(),
    )?;
    sink.signed_long(
        "jumpProbabilityPerStepPpm",
        parameters.jump_probability_per_step_ppm.ppm(),
    )?;
    sink.signed_long("jumpMinPpm", parameters.jump_min_ppm.ppm())?;
    sink.signed_long("jumpMaxPpm", parameters.jump_max_ppm.ppm())?;
    sink.signed_long(
        "anchorReversionPerStepPpm",
        parameters.anchor_reversion_per_step_ppm.ppm(),
    )?;
    sink.signed_long(
        "pressureDecayPerStepPpm",
        parameters.pressure_decay_per_step_ppm.ppm(),
    )?;
    sink.signed_long(
        "permanentImpactDecayPerStepPpm",
        parameters.permanent_impact_decay_per_step_ppm.ppm(),
    )?;
    sink.signed_long(
        "impactPassThroughPerStepPpm",
        parameters.impact_pass_through_per_step_ppm.ppm(),
    )?;
    sink.signed_long(
        "permanentImpactPerTurnoverBps",
        parameters.permanent_impact_per_turnover_bps.minor_units(),
    )?;
    Ok(())
}

fn encode_plan_seed_input(
    sink: &mut dyn CanonicalSink,
    input: &DailyPricePathPlanInputV1,
    parameter_hash: &str,
) -> Result<(), PricePathErrorV1> {
    sink.text("instrumentId")?;
    sink.text(&input.instrument_id)?;
    sink.text("generationId")?;
    sink.text(&input.generation_id)?;
    sink.signed_long("dayId", u64_to_i64(input.day_id, "dayId")?)?;
    sink.signed_long("intradayAnchor", input.intraday_anchor.raw())?;
    sink.signed_long("openingReferencePrice", input.opening_reference_price.raw())?;
    sink.signed_long("spreadBps", input.spread_bps.minor_units())?;
    sink.signed_long(
        "effectiveSpreadBps",
        input.effective_spread_bps.minor_units(),
    )?;
    sink.signed_long("baseVolumeAtOpen", input.base_volume_at_open.units())?;
    sink.hash_reference("parameterHash", parameter_hash)
}

fn encode_plan(
    sink: &mut dyn CanonicalSink,
    plan: &DailyPricePathPlanV1,
) -> Result<(), PricePathErrorV1> {
    sink.unsigned_int("schemaVersion", plan.schema_version)?;
    sink.unsigned_int("canonicalEncodingVersion", plan.canonical_encoding_version)?;
    sink.text("instrumentId")?;
    sink.text(&plan.instrument_id)?;
    sink.text("generationId")?;
    sink.text(&plan.generation_id)?;
    sink.signed_long("dayId", u64_to_i64(plan.day_id, "dayId")?)?;
    sink.signed_long("intradayAnchor", plan.intraday_anchor.raw())?;
    sink.signed_long("openingReferencePrice", plan.opening_reference_price.raw())?;
    sink.signed_long("spreadBps", plan.spread_bps.minor_units())?;
    sink.signed_long(
        "effectiveSpreadBps",
        plan.effective_spread_bps.minor_units(),
    )?;
    sink.signed_long("baseVolumeAtOpen", plan.base_volume_at_open.units())?;
    sink.hash_reference("parameterHash", &plan.parameter_hash)?;
    let seed_high = u32::try_from(plan.seed >> 32).map_err(|_| {
        failure(
            PricePathErrorCodeV1::ArithmeticOverflow,
            "seed high word exceeds u32",
        )
    })?;
    let seed_low = u32::try_from(plan.seed & 0xffff_ffff).map_err(|_| {
        failure(
            PricePathErrorCodeV1::ArithmeticOverflow,
            "seed low word exceeds u32",
        )
    })?;
    sink.unsigned_int("seedHigh", seed_high)?;
    sink.unsigned_int("seedLow", seed_low)
}

fn encode_state(
    sink: &mut dyn CanonicalSink,
    state: &PricePathDayStateV1,
    impact_hash: HashReferenceInput<'_>,
) -> Result<(), PricePathErrorV1> {
    sink.unsigned_int("schemaVersion", state.schema_version)?;
    sink.unsigned_int("canonicalEncodingVersion", state.canonical_encoding_version)?;
    sink.hash_reference("planHash", &state.plan_hash)?;
    sink.text("instrumentId")?;
    sink.text(&state.instrument_id)?;
    sink.text("generationId")?;
    sink.text(&state.generation_id)?;
    sink.signed_long("dayId", u64_to_i64(state.day_id, "dayId")?)?;
    sink.unsigned_int("stepIndex", state.step_index)?;
    sink.signed_long("cleanMark", state.clean_mark.raw())?;
    sink.signed_long("bid", state.bid.raw())?;
    sink.signed_long("ask", state.ask.raw())?;
    sink.signed_long("open", state.open.raw())?;
    sink.signed_long("high", state.high.raw())?;
    sink.signed_long("low", state.low.raw())?;
    sink.signed_long("last", state.last.raw())?;
    sink.signed_long("volume", state.volume.units())?;
    sink.signed_long("fillCount", u64_to_i64(state.fill_count, "fillCount")?)?;
    match impact_hash {
        HashReferenceInput::Text(value) => sink.hash_reference("impactStateHash", value)?,
        HashReferenceInput::Bytes(value) => sink.raw_hash_reference("impactStateHash", value)?,
    }
    sink.signed_long(
        "stateVersion",
        u64_to_i64(state.state_version, "stateVersion")?,
    )
}

struct StateHashView<'a> {
    state: &'a PricePathDayStateV1,
    step_index: u32,
    clean_mark: Price,
    bid: Price,
    ask: Price,
    high: Price,
    low: Price,
    last: Price,
    state_version: u64,
    impact_hash: HashReferenceInput<'a>,
}

fn encode_state_scalars(
    sink: &mut dyn CanonicalSink,
    view: &StateHashView<'_>,
) -> Result<(), PricePathErrorV1> {
    let state = view.state;
    sink.unsigned_int("schemaVersion", state.schema_version)?;
    sink.unsigned_int("canonicalEncodingVersion", state.canonical_encoding_version)?;
    sink.hash_reference("planHash", &state.plan_hash)?;
    sink.text("instrumentId")?;
    sink.text(&state.instrument_id)?;
    sink.text("generationId")?;
    sink.text(&state.generation_id)?;
    sink.signed_long("dayId", u64_to_i64(state.day_id, "dayId")?)?;
    sink.unsigned_int("stepIndex", view.step_index)?;
    sink.signed_long("cleanMark", view.clean_mark.raw())?;
    sink.signed_long("bid", view.bid.raw())?;
    sink.signed_long("ask", view.ask.raw())?;
    sink.signed_long("open", state.open.raw())?;
    sink.signed_long("high", view.high.raw())?;
    sink.signed_long("low", view.low.raw())?;
    sink.signed_long("last", view.last.raw())?;
    sink.signed_long("volume", state.volume.units())?;
    sink.signed_long("fillCount", u64_to_i64(state.fill_count, "fillCount")?)?;
    match view.impact_hash {
        HashReferenceInput::Text(value) => sink.hash_reference("impactStateHash", value)?,
        HashReferenceInput::Bytes(value) => sink.raw_hash_reference("impactStateHash", value)?,
    }
    sink.signed_long(
        "stateVersion",
        u64_to_i64(view.state_version, "stateVersion")?,
    )
}

fn encode_impact_state(
    sink: &mut dyn CanonicalSink,
    impact: &ImpactState,
    permanent_impact: i64,
    inventory_pressure: i64,
    last_decay_tick: u64,
    state_version: u64,
) -> Result<(), PricePathErrorV1> {
    sink.unsigned_int("schemaVersion", impact.schema_version())?;
    sink.unsigned_int(
        "canonicalEncodingVersion",
        impact.canonical_encoding_version(),
    )?;
    sink.text("instrumentId")?;
    sink.text(impact.instrument_id())?;
    sink.signed_long("permanentImpact", permanent_impact)?;
    sink.signed_long(
        "permanentImpactCapBps",
        impact.permanent_impact_cap_bps().minor_units(),
    )?;
    sink.signed_long("inventoryPressureBps", inventory_pressure)?;
    sink.signed_long(
        "inventoryPressureCapBps",
        impact.inventory_pressure_cap_bps().minor_units(),
    )?;
    sink.optional_hash_reference("lastPressureInputHash", impact.last_pressure_input_hash())?;
    sink.optional_text("lastPressureFillId", impact.last_pressure_fill_id())?;
    sink.signed_long(
        "lastDecayTick",
        u64_to_i64(last_decay_tick, "lastDecayTick")?,
    )?;
    sink.signed_long(
        "lastFillSeq",
        u64_to_i64(impact.last_fill_seq(), "lastFillSeq")?,
    )?;
    sink.text("mathAlgorithmVersion")?;
    sink.text(impact.math_algorithm_version())?;
    sink.signed_long(
        "stateVersion",
        u64_to_i64(state_version, "impactStateVersion")?,
    )
}

fn streaming_impact_digest(
    impact: &ImpactState,
    permanent_impact: i64,
    inventory_pressure: i64,
    last_decay_tick: u64,
    state_version: u64,
) -> Result<[u8; 32], PricePathErrorV1> {
    streaming_hash(IMPACT_STATE_HASH_DOMAIN, |sink| {
        encode_impact_state(
            sink,
            impact,
            permanent_impact,
            inventory_pressure,
            last_decay_tick,
            state_version,
        )
    })
}

fn streaming_state_digest(view: StateHashView<'_>) -> Result<[u8; 32], PricePathErrorV1> {
    streaming_hash(STATE_HASH_DOMAIN, |sink| encode_state_scalars(sink, &view))
}

fn validate_plan_fast(plan: &DailyPricePathPlanV1) -> Result<(), PricePathErrorV1> {
    if plan.schema_version != PRICE_PATH_SCHEMA_VERSION
        || plan.canonical_encoding_version != PRICE_PATH_CANONICAL_ENCODING_VERSION
    {
        return Err(failure(
            PricePathErrorCodeV1::InvalidParameters,
            "plan schema or canonical encoding version mismatch",
        ));
    }
    validate_parameters_shape(&plan.parameters)?;
    let parameter_digest = streaming_hash(PARAMETER_HASH_DOMAIN, |sink| {
        encode_parameters(sink, &plan.parameters)
    })?;
    if !digest_hex_eq(&parameter_digest, &plan.parameters.policy_hash)
        || plan.parameter_hash != plan.parameters.policy_hash
    {
        return Err(failure(
            PricePathErrorCodeV1::InvalidHash,
            "embedded parameter hash does not match canonical parameter fields",
        ));
    }
    let plan_digest = streaming_hash(PLAN_HASH_DOMAIN, |sink| encode_plan(sink, plan))?;
    if !digest_hex_eq(&plan_digest, &plan.plan_hash) {
        return Err(failure(
            PricePathErrorCodeV1::InvalidHash,
            "planHash does not match canonical plan fields",
        ));
    }
    Ok(())
}

fn validate_state_fast(
    plan: &DailyPricePathPlanV1,
    state: &PricePathDayStateV1,
) -> Result<(), PricePathErrorV1> {
    if state.schema_version != PRICE_PATH_SCHEMA_VERSION
        || state.canonical_encoding_version != PRICE_PATH_CANONICAL_ENCODING_VERSION
    {
        return Err(failure(
            PricePathErrorCodeV1::InvalidState,
            "state schema or canonical encoding version mismatch",
        ));
    }
    state.validate_structure(plan)?;
    let impact_digest = streaming_impact_digest(
        &state.impact_state,
        state.impact_state.permanent_impact().minor_units(),
        state.impact_state.inventory_pressure_bps().minor_units(),
        state.impact_state.last_decay_tick(),
        state.impact_state.state_version(),
    )?;
    if !digest_hex_eq(&impact_digest, state.impact_state.impact_state_hash()) {
        return Err(failure(
            PricePathErrorCodeV1::InvalidHash,
            "ImpactState hash does not match canonical impact fields",
        ));
    }
    let state_digest = streaming_state_digest(StateHashView {
        state,
        step_index: state.step_index,
        clean_mark: state.clean_mark,
        bid: state.bid,
        ask: state.ask,
        high: state.high,
        low: state.low,
        last: state.last,
        state_version: state.state_version,
        impact_hash: HashReferenceInput::Text(state.impact_state.impact_state_hash()),
    })?;
    if !digest_hex_eq(&state_digest, &state.state_hash) {
        return Err(failure(
            PricePathErrorCodeV1::InvalidHash,
            "stateHash does not match canonical state fields",
        ));
    }
    Ok(())
}

fn compute_next_clean_mark(
    plan: &DailyPricePathPlanV1,
    state: &PricePathDayStateV1,
    next_step: u32,
) -> Result<Price, PricePathErrorV1> {
    let parameters = &plan.parameters;
    let current = state.clean_mark.raw();

    let drift = mul_div_half_away(
        current,
        parameters.drift_per_step_ppm.ppm(),
        PPM_DENOMINATOR,
    )
    .map_err(map_math)?;

    let signed_noise = signed_noise_ppm(plan.seed, next_step, NOISE_LANE)?;
    let volatility_component = mul_div_half_away(
        parameters.volatility_per_step_ppm.ppm(),
        signed_noise,
        PPM_DENOMINATOR,
    )
    .map_err(map_math)?;
    let volatility =
        mul_div_half_away(current, volatility_component, PPM_DENOMINATOR).map_err(map_math)?;

    let jump_trigger = uniform_ppm(plan.seed, next_step, JUMP_TRIGGER_LANE)?;
    let jump = if jump_trigger < parameters.jump_probability_per_step_ppm.ppm() {
        let jump_size_unit = uniform_ppm(plan.seed, next_step, JUMP_SIZE_LANE)?;
        let jump_span =
            checked_subtract(parameters.jump_max_ppm.ppm(), parameters.jump_min_ppm.ppm())
                .map_err(map_math)?;
        let jump_variation =
            mul_div_half_away(jump_span, jump_size_unit, PPM_DENOMINATOR).map_err(map_math)?;
        let jump_magnitude =
            checked_add(parameters.jump_min_ppm.ppm(), jump_variation).map_err(map_math)?;
        let sign_bit = step_word(plan.seed, next_step, JUMP_SIGN_LANE) & 1;
        let signed_jump = if sign_bit == 0 {
            jump_magnitude
        } else {
            jump_magnitude
                .checked_neg()
                .ok_or_else(|| overflow("jump sign"))?
        };
        mul_div_half_away(current, signed_jump, PPM_DENOMINATOR).map_err(map_math)?
    } else {
        0
    };

    let anchor_gap = plan
        .intraday_anchor
        .raw()
        .checked_sub(current)
        .ok_or_else(|| overflow("anchor gap"))?;
    let reversion = mul_div_half_away(
        anchor_gap,
        parameters.anchor_reversion_per_step_ppm.ppm(),
        PPM_DENOMINATOR,
    )
    .map_err(map_math)?;

    let combined_impact = state
        .impact_state
        .permanent_impact()
        .minor_units()
        .checked_add(state.impact_state.inventory_pressure_bps().minor_units())
        .ok_or_else(|| overflow("combined impact"))?;
    let impact_bps = mul_div_half_away(current, combined_impact, RATE_BPS_RATIO_DENOMINATOR)
        .map_err(map_math)?;
    let impact_delta = mul_div_half_away(
        impact_bps,
        parameters.impact_pass_through_per_step_ppm.ppm(),
        PPM_DENOMINATOR,
    )
    .map_err(map_math)?;

    let mut next = current;
    for delta in [drift, volatility, jump, reversion, impact_delta] {
        next = next
            .checked_add(delta)
            .ok_or_else(|| overflow("next clean mark"))?;
    }
    let bounded = next.clamp(1, MAX_PRICE_RAW);
    Price::from_raw(bounded).map_err(map_domain)
}

fn signed_noise_ppm(seed: u64, step: u32, lane: u64) -> Result<i64, PricePathErrorV1> {
    let word = step_word(seed, step, lane);
    let unit = i128::from((word >> 32) as u32);
    let maximum = i128::from(u32::MAX);
    let span = i128::from(PPM_DENOMINATOR)
        .checked_mul(2)
        .ok_or_else(|| overflow("noise span"))?;
    let scaled = unit
        .checked_mul(span)
        .and_then(|value| value.checked_div(maximum))
        .and_then(|value| value.checked_sub(i128::from(PPM_DENOMINATOR)))
        .ok_or_else(|| overflow("signed noise"))?;
    i64::try_from(scaled).map_err(|_| overflow("signed noise"))
}

fn uniform_ppm(seed: u64, step: u32, lane: u64) -> Result<i64, PricePathErrorV1> {
    let word = step_word(seed, step, lane);
    let value = word
        .checked_rem(PPM_DENOMINATOR_I64_U64)
        .ok_or_else(|| overflow("uniform sample"))?;
    i64::try_from(value).map_err(|_| overflow("uniform sample"))
}

fn step_word(seed: u64, step: u32, lane: u64) -> u64 {
    let mut value = seed ^ lane ^ u64::from(step).wrapping_mul(SPLITMIX_MULTIPLIER);
    value = value.wrapping_add(SPLITMIX_ADDEND);
    value = (value ^ (value >> MIX_SHIFT_A)).wrapping_mul(SPLITMIX_MULTIPLIER);
    value = (value ^ (value >> MIX_SHIFT_B)).wrapping_mul(MIX_MULTIPLIER_B);
    value ^ (value >> MIX_SHIFT_C)
}

fn quote_for_clean(
    clean_mark: Price,
    effective_spread_bps: RateBps,
) -> Result<PricePathQuoteV1, PricePathErrorV1> {
    let spread = effective_spread_bps.minor_units();
    if spread < 0 {
        return Err(failure(
            PricePathErrorCodeV1::InvalidPlan,
            "effective spread must be non-negative",
        ));
    }
    if spread == 0 {
        return Ok(PricePathQuoteV1 {
            bid: clean_mark,
            ask: clean_mark,
        });
    }
    let numerator = i128::from(clean_mark.raw())
        .checked_mul(i128::from(spread))
        .ok_or_else(|| overflow("half spread numerator"))?;
    let rounded = round_half_away(numerator, HALF_SPREAD_DENOMINATOR).map_err(map_math)?;
    let half_spread = rounded.max(1);
    let clean = i128::from(clean_mark.raw());
    let half = i128::from(half_spread);
    let bid = clean
        .checked_sub(half)
        .ok_or_else(|| overflow("bid"))?
        .max(1);
    let ask = clean
        .checked_add(half)
        .ok_or_else(|| overflow("ask"))?
        .min(i128::from(MAX_PRICE_RAW));
    let bid = i64::try_from(bid).map_err(|_| overflow("bid"))?;
    let ask = i64::try_from(ask).map_err(|_| overflow("ask"))?;
    Ok(PricePathQuoteV1 {
        bid: Price::from_raw(bid).map_err(map_domain)?,
        ask: Price::from_raw(ask).map_err(map_domain)?,
    })
}

fn move_price_by_impact(
    price: Price,
    side: OrderSide,
    impact: RateBps,
) -> Result<Price, PricePathErrorV1> {
    if impact.minor_units() < 0 {
        return Err(failure(
            PricePathErrorCodeV1::ImpactPolicy,
            "execution impact must be non-negative",
        ));
    }
    if impact.minor_units() == 0 {
        return Ok(price);
    }
    let delta = mul_div_half_away(
        price.raw(),
        impact.minor_units(),
        RATE_BPS_RATIO_DENOMINATOR,
    )
    .map_err(map_math)?
    .max(1);
    let moved = match side {
        OrderSide::Buy => price
            .raw()
            .checked_add(delta)
            .ok_or_else(|| overflow("impacted buy price"))?,
        OrderSide::Sell => price
            .raw()
            .checked_sub(delta)
            .ok_or_else(|| overflow("impacted sell price"))?,
    }
    .clamp(1, MAX_PRICE_RAW);
    Price::from_raw(moved).map_err(map_domain)
}

fn realized_permanent_impact(
    plan: &DailyPricePathPlanV1,
    state: &PricePathDayStateV1,
    side: OrderSide,
    quantity: Quantity,
) -> Result<RateBps, PricePathErrorV1> {
    let raw = mul_div_half_away(
        plan.parameters
            .permanent_impact_per_turnover_bps
            .minor_units(),
        quantity.units(),
        plan.base_volume_at_open.units(),
    )
    .map_err(map_math)?;
    let signed = match side {
        OrderSide::Buy => raw,
        OrderSide::Sell => raw
            .checked_neg()
            .ok_or_else(|| overflow("permanent impact"))?,
    };
    let cap = state.impact_state.permanent_impact_cap_bps().minor_units();
    let desired = state
        .impact_state
        .permanent_impact()
        .minor_units()
        .checked_add(signed)
        .ok_or_else(|| overflow("permanent impact"))?;
    let negative_cap = cap
        .checked_neg()
        .ok_or_else(|| overflow("permanent impact cap"))?;
    let bounded = desired.clamp(negative_cap, cap);
    let delta = bounded
        .checked_sub(state.impact_state.permanent_impact().minor_units())
        .ok_or_else(|| overflow("realized permanent impact"))?;
    RateBps::from_minor_units(delta.abs()).map_err(map_domain)
}

fn derive_plan_seed(
    input: &DailyPricePathPlanInputV1,
    parameter_hash: &str,
) -> Result<u64, PricePathErrorV1> {
    let digest = canonical_writer_hash(PLAN_SEED_DOMAIN, |sink| {
        encode_plan_seed_input(sink, input, parameter_hash)
    })?;
    let prefix = digest.get(..16).ok_or_else(|| {
        failure(
            PricePathErrorCodeV1::HashEncoding,
            "seed digest is shorter than 16 hexadecimal characters",
        )
    })?;
    u64::from_str_radix(prefix, 16).map_err(|_| {
        failure(
            PricePathErrorCodeV1::HashEncoding,
            "seed digest prefix is not hexadecimal",
        )
    })
}

fn derive_fill_participant_hash(
    plan: &DailyPricePathPlanV1,
    state: &PricePathDayStateV1,
    side: OrderSide,
    quantity: Quantity,
    next_fill_sequence: u64,
) -> Result<String, PricePathErrorV1> {
    canonical_writer_hash(FILL_PARTICIPANT_HASH_DOMAIN, |sink| {
        sink.hash_reference("planHash", &plan.plan_hash)?;
        sink.unsigned_int("stepIndex", state.step_index)?;
        sink.signed_long("fillCount", u64_to_i64(state.fill_count, "fillCount")?)?;
        sink.text("side")?;
        sink.text(side.persisted_name())?;
        sink.signed_long("quantity", quantity.units())?;
        sink.signed_long(
            "fillSequence",
            u64_to_i64(next_fill_sequence, "fillSequence")?,
        )?;
        sink.hash_reference("impactStateHash", state.impact_state.impact_state_hash())
    })
}

fn validate_impact_state(impact: &ImpactState) -> Result<(), PricePathErrorV1> {
    validate_hash_reference(impact.impact_state_hash(), "impactStateHash")?;
    if impact.impact_state_hash() != impact.recompute_hash().map_err(map_impact)? {
        return Err(failure(
            PricePathErrorCodeV1::InvalidHash,
            "ImpactState hash does not re-derive from canonical impact fields",
        ));
    }
    Ok(())
}

fn validate_lower_identifier(value: &str, label: &str) -> Result<(), PricePathErrorV1> {
    let bytes = value.as_bytes();
    if bytes.is_empty()
        || !bytes[0].is_ascii_lowercase()
        || !bytes[1..].iter().all(|byte| {
            byte.is_ascii_lowercase()
                || byte.is_ascii_digit()
                || matches!(byte, b'_' | b'.' | b':' | b'-')
        })
    {
        return Err(failure(
            PricePathErrorCodeV1::InvalidIdentity,
            format!("{label} must be a canonical lower-case identifier"),
        ));
    }
    Ok(())
}

fn validate_model_version(value: &str) -> Result<(), PricePathErrorV1> {
    validate_lower_identifier(value, "modelVersion").map_err(|_| {
        failure(
            PricePathErrorCodeV1::InvalidParameters,
            "modelVersion must be a canonical lower-case identifier",
        )
    })
}

fn validate_generation_id(value: &str) -> Result<(), PricePathErrorV1> {
    if value.len() != 10 || !value.bytes().all(|byte| byte.is_ascii_digit()) {
        return Err(failure(
            PricePathErrorCodeV1::InvalidIdentity,
            "generationId must be a ten-digit identifier",
        ));
    }
    Ok(())
}

fn validate_plan_day_id(day_id: u64) -> Result<(), PricePathErrorV1> {
    u64_to_i64(day_id, "dayId")?;
    Ok(())
}

fn validate_hash_reference(value: &str, label: &str) -> Result<(), PricePathErrorV1> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(failure(
            PricePathErrorCodeV1::InvalidHash,
            format!("{label} must be a lower-case SHA-256 value"),
        ));
    }
    Ok(())
}

fn decode_hash_reference(value: &str) -> Result<[u8; 32], PricePathErrorV1> {
    validate_hash_reference(value, "hashReference")?;
    let bytes = value.as_bytes();
    let mut output = [0_u8; 32];
    for (index, slot) in output.iter_mut().enumerate() {
        let offset = index.wrapping_mul(2);
        let high = hex_nibble(bytes[offset])?;
        let low = hex_nibble(bytes[offset.wrapping_add(1)])?;
        *slot = high.checked_shl(4).ok_or_else(|| {
            failure(
                PricePathErrorCodeV1::InvalidHash,
                "hash nibble shift overflow",
            )
        })? | low;
    }
    Ok(output)
}

fn hex_nibble(value: u8) -> Result<u8, PricePathErrorV1> {
    match value {
        b'0'..=b'9' => value.checked_sub(b'0').ok_or_else(|| {
            failure(
                PricePathErrorCodeV1::InvalidHash,
                "decimal hash nibble decoding failed",
            )
        }),
        b'a'..=b'f' => value
            .checked_sub(b'a')
            .and_then(|nibble| nibble.checked_add(10))
            .ok_or_else(|| {
                failure(
                    PricePathErrorCodeV1::InvalidHash,
                    "hex hash nibble decoding failed",
                )
            }),
        _ => Err(failure(
            PricePathErrorCodeV1::InvalidHash,
            "hash reference contains a non-hex character",
        )),
    }
}

fn digest_hex_eq(digest: &[u8; 32], value: &str) -> bool {
    if value.len() != 64 {
        return false;
    }
    let bytes = value.as_bytes();
    for (index, byte) in digest.iter().enumerate() {
        let offset = index.wrapping_mul(2);
        if bytes[offset] != HEX_LOWER[usize::from(byte >> 4)]
            || bytes[offset.wrapping_add(1)] != HEX_LOWER[usize::from(byte & 0x0f)]
        {
            return false;
        }
    }
    true
}

fn write_digest_hex(target: &mut String, digest: &[u8; 32]) {
    target.clear();
    for byte in digest {
        target.push(char::from(HEX_LOWER[usize::from(byte >> 4)]));
        target.push(char::from(HEX_LOWER[usize::from(byte & 0x0f)]));
    }
}

fn validate_signed_step_ppm(value: RatePpm, label: &str) -> Result<(), PricePathErrorV1> {
    if !(-PPM_DENOMINATOR..=PPM_DENOMINATOR).contains(&value.ppm()) {
        return Err(failure(
            PricePathErrorCodeV1::InvalidParameters,
            format!("{label} must be in [-1000000, 1000000]"),
        ));
    }
    Ok(())
}

fn validate_unit_ppm(value: RatePpm, label: &str) -> Result<(), PricePathErrorV1> {
    if !(0..=PPM_DENOMINATOR).contains(&value.ppm()) {
        return Err(failure(
            PricePathErrorCodeV1::InvalidParameters,
            format!("{label} must be in [0, 1000000]"),
        ));
    }
    Ok(())
}

fn u64_to_i64(value: u64, label: &str) -> Result<i64, PricePathErrorV1> {
    i64::try_from(value).map_err(|_| {
        failure(
            PricePathErrorCodeV1::ArithmeticOverflow,
            format!("{label} exceeds signed long range"),
        )
    })
}

fn require_signed_long(value: u64, label: &str) -> Result<(), PricePathErrorV1> {
    let _ = u64_to_i64(value, label)?;
    Ok(())
}

fn overflow(label: &str) -> PricePathErrorV1 {
    failure(
        PricePathErrorCodeV1::ArithmeticOverflow,
        format!("{label} overflow"),
    )
}

fn failure(code: PricePathErrorCodeV1, diagnostic: impl Into<String>) -> PricePathErrorV1 {
    PricePathErrorV1::new(code, diagnostic)
}

fn map_canonical(error: CanonicalError) -> PricePathErrorV1 {
    failure(
        PricePathErrorCodeV1::HashEncoding,
        format!("canonical price-path encoding failed: {error}"),
    )
}

fn map_domain(error: DomainError) -> PricePathErrorV1 {
    failure(PricePathErrorCodeV1::InvalidState, error.to_string())
}

fn map_math(error: MathError) -> PricePathErrorV1 {
    failure(PricePathErrorCodeV1::ArithmeticOverflow, error.to_string())
}

fn map_impact(error: crate::MarketError) -> PricePathErrorV1 {
    failure(PricePathErrorCodeV1::InvalidState, error.to_string())
}

fn map_impact_policy(error: crate::MarketError) -> PricePathErrorV1 {
    failure(PricePathErrorCodeV1::ImpactPolicy, error.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::error::Error;

    type TestResult = Result<(), Box<dyn Error>>;

    fn ppm(value: i64) -> Result<RatePpm, DomainError> {
        RatePpm::from_ppm(value)
    }

    fn unit_ppm(value: i64) -> Result<RatePpm, DomainError> {
        RatePpm::from_unit_interval(value)
    }

    fn bps(value: i64) -> Result<RateBps, DomainError> {
        RateBps::from_bps(value)
    }

    fn parameters_input(
        steps: u32,
        reversion_ppm: i64,
        pressure_decay_ppm: i64,
        permanent_decay_ppm: i64,
        impact_pass_through_ppm: i64,
    ) -> Result<PricePathParametersInputV1, DomainError> {
        Ok(PricePathParametersInputV1 {
            model_version: "price-path-test-v1".to_owned(),
            price_steps_per_day: steps,
            drift_per_step_ppm: ppm(0)?,
            volatility_per_step_ppm: unit_ppm(0)?,
            jump_probability_per_step_ppm: unit_ppm(0)?,
            jump_min_ppm: unit_ppm(0)?,
            jump_max_ppm: unit_ppm(0)?,
            anchor_reversion_per_step_ppm: unit_ppm(reversion_ppm)?,
            pressure_decay_per_step_ppm: unit_ppm(pressure_decay_ppm)?,
            permanent_impact_decay_per_step_ppm: unit_ppm(permanent_decay_ppm)?,
            impact_pass_through_per_step_ppm: unit_ppm(impact_pass_through_ppm)?,
            permanent_impact_per_turnover_bps: bps(10)?,
        })
    }

    fn zero_parameters(steps: u32) -> Result<PricePathParametersV1, Box<dyn Error>> {
        Ok(PricePathParametersV1::new(parameters_input(
            steps, 0, 0, 0, 0,
        )?)?)
    }

    fn plan_input(
        anchor_raw: i64,
        opening_raw: i64,
    ) -> Result<DailyPricePathPlanInputV1, Box<dyn Error>> {
        Ok(DailyPricePathPlanInputV1 {
            instrument_id: "equity:aaa".to_owned(),
            generation_id: "0000000001".to_owned(),
            day_id: 42,
            intraday_anchor: Price::from_raw(anchor_raw)?,
            opening_reference_price: Price::from_raw(opening_raw)?,
            spread_bps: bps(10)?,
            effective_spread_bps: bps(10)?,
            base_volume_at_open: Quantity::from_units(1_000_000)?,
        })
    }

    fn create_plan(
        parameters: PricePathParametersV1,
        anchor_raw: i64,
        opening_raw: i64,
    ) -> Result<DailyPricePathPlanV1, Box<dyn Error>> {
        Ok(DailyPricePathPlanV1::new(
            plan_input(anchor_raw, opening_raw)?,
            parameters,
        )?)
    }

    fn impact(
        plan: &DailyPricePathPlanV1,
        permanent_bps: i64,
        pressure_bps: i64,
        last_decay_tick: u64,
    ) -> Result<ImpactState, Box<dyn Error>> {
        Ok(ImpactState::new(
            PRICE_PATH_SCHEMA_VERSION,
            PRICE_PATH_CANONICAL_ENCODING_VERSION,
            plan.instrument_id().to_owned(),
            bps(permanent_bps)?,
            bps(1_000)?,
            bps(pressure_bps)?,
            bps(1_000)?,
            None,
            None,
            last_decay_tick,
            0,
            "price-path-test-v1".to_owned(),
            0,
        )?)
    }

    fn policy() -> Result<FillImpactTransitionPolicyV1, Box<dyn Error>> {
        Ok(FillImpactTransitionPolicyV1::create(
            unit_ppm(500_000)?,
            bps(100)?,
            bps(50)?,
            bps(0)?,
            "price-path-test-v1".to_owned(),
        )?)
    }

    fn state_input(state: &PricePathDayStateV1) -> PricePathDayStateInputV1 {
        PricePathDayStateInputV1 {
            instrument_id: state.instrument_id.clone(),
            generation_id: state.generation_id.clone(),
            day_id: state.day_id,
            step_index: state.step_index,
            clean_mark: state.clean_mark,
            bid: state.bid,
            ask: state.ask,
            open: state.open,
            high: state.high,
            low: state.low,
            last: state.last,
            volume: state.volume,
            fill_count: state.fill_count,
            impact_state: state.impact_state.clone(),
            state_version: state.state_version,
        }
    }

    fn expect_error(result: Result<impl Sized, PricePathErrorV1>) -> PricePathErrorV1 {
        match result {
            Ok(_) => failure(
                PricePathErrorCodeV1::InvalidState,
                "test expected an error but the call succeeded",
            ),
            Err(error) => error,
        }
    }

    #[test]
    fn parameters_and_plan_hashes_use_canonical_spec_and_accept_full_u32_domain() -> TestResult {
        let parameters = PricePathParametersV1::calibration_candidate_v1()?;
        assert_eq!(parameters.price_steps_per_day(), 12);
        assert_eq!(parameters.policy_hash(), parameters.recompute_hash()?);
        assert_eq!(parameters.policy_hash().len(), 64);
        let parameter_digest = streaming_hash(PARAMETER_HASH_DOMAIN, |sink| {
            encode_parameters(sink, &parameters)
        })?;
        assert!(digest_hex_eq(&parameter_digest, parameters.policy_hash()));

        let plan_a = create_plan(parameters.clone(), 105_000, 100_000)?;
        let plan_b = create_plan(parameters.clone(), 105_000, 100_000)?;
        assert_eq!(plan_a.seed(), plan_b.seed());
        assert_eq!(plan_a.plan_hash(), plan_b.plan_hash());
        assert_eq!(plan_a.plan_hash(), plan_a.recompute_hash()?);
        assert_eq!(plan_a.parameter_hash(), parameters.policy_hash());
        let plan_digest = streaming_hash(PLAN_HASH_DOMAIN, |sink| encode_plan(sink, &plan_a))?;
        assert!(digest_hex_eq(&plan_digest, plan_a.plan_hash()));

        let large_domain = PricePathParametersV1::new(parameters_input(u32::MAX, 0, 0, 0, 0)?)?;
        assert_eq!(large_domain.price_steps_per_day(), u32::MAX);

        let zero_steps = expect_error(PricePathParametersV1::new(parameters_input(0, 0, 0, 0, 0)?));
        assert_eq!(zero_steps.code(), PricePathErrorCodeV1::InvalidParameters);
        Ok(())
    }

    #[test]
    fn deterministic_steps_and_restored_state_replay_byte_identically() -> TestResult {
        let parameters = PricePathParametersV1::calibration_candidate_v1()?;
        let plan = create_plan(parameters, 108_000, 100_000)?;
        let initial = impact(&plan, 2, 3, 7)?;
        let mut left = PricePathDayStateV1::start_day(&plan, initial.clone())?;
        let mut right = PricePathDayStateV1::start_day(&plan, initial)?;

        for _ in 0..5 {
            let left_quote = advance_step(&plan, &mut left)?;
            let right_quote = advance_step(&plan, &mut right)?;
            assert_eq!(left_quote, right_quote);
            assert_eq!(left, right);
            left.validate(&plan)?;
            assert_eq!(left.state_hash(), left.recompute_hash()?);
            assert_eq!(
                left.impact_state().impact_state_hash(),
                left.impact_state().recompute_hash()?
            );
            let impact_digest = streaming_impact_digest(
                left.impact_state(),
                left.impact_state().permanent_impact().minor_units(),
                left.impact_state().inventory_pressure_bps().minor_units(),
                left.impact_state().last_decay_tick(),
                left.impact_state().state_version(),
            )?;
            assert!(digest_hex_eq(
                &impact_digest,
                left.impact_state().impact_state_hash()
            ));
        }

        let mut restored =
            PricePathDayStateV1::restore(&plan, state_input(&left), left.state_hash().to_owned())?;
        while !left.is_finished(&plan) {
            let left_quote = advance_step(&plan, &mut left)?;
            let restored_quote = advance_step(&plan, &mut restored)?;
            assert_eq!(left_quote, restored_quote);
            assert_eq!(left, restored);
        }
        let aggregate = finish_day(&plan, &restored)?;
        assert_eq!(aggregate.plan_hash(), plan.plan_hash());
        assert_eq!(aggregate.state_hash(), restored.state_hash());
        assert_eq!(aggregate.close(), restored.last());
        Ok(())
    }

    #[test]
    fn open_high_low_track_real_steps_and_fills_only() -> TestResult {
        let parameters = PricePathParametersV1::new(parameters_input(5, 250_000, 0, 0, 0)?)?;
        let plan = create_plan(parameters, 200_000, 100_000)?;
        let mut state = PricePathDayStateV1::start_day(&plan, impact(&plan, 0, 0, 0)?)?;
        let mut path_prices = vec![state.open()];

        for _ in 0..2 {
            let quote = advance_step(&plan, &mut state)?;
            path_prices.push(quote.clean_mark());
        }
        let before_fill_high = state.high();
        let before_fill_low = state.low();
        let projection = apply_fill_on_path(
            &plan,
            &mut state,
            OrderSide::Buy,
            Quantity::from_units(50_000)?,
            &policy()?,
        )?;
        path_prices.push(projection.after_clean_mark());
        path_prices.push(projection.fill_price());
        assert_eq!(state.last(), projection.fill_price());
        assert_eq!(state.volume(), Quantity::from_units(50_000)?);
        assert_eq!(state.fill_count(), 1);
        assert!(state.high() >= before_fill_high);
        assert!(state.low() <= before_fill_low);

        while !state.is_finished(&plan) {
            let quote = advance_step(&plan, &mut state)?;
            path_prices.push(quote.clean_mark());
        }
        let real_high = path_prices
            .iter()
            .copied()
            .max()
            .ok_or("test path unexpectedly empty")?;
        let real_low = path_prices
            .iter()
            .copied()
            .min()
            .ok_or("test path unexpectedly empty")?;
        assert_eq!(state.open(), plan.opening_reference_price());
        assert_eq!(state.high(), real_high);
        assert_eq!(state.low(), real_low);

        let aggregate = finish_day(&plan, &state)?;
        assert_eq!(aggregate.open(), state.open());
        assert_eq!(aggregate.high(), state.high());
        assert_eq!(aggregate.low(), state.low());
        assert_eq!(aggregate.close(), state.last());
        assert_eq!(aggregate.volume(), state.volume());
        Ok(())
    }

    #[test]
    fn fill_preview_equals_apply_is_in_real_range_and_moves_future_path() -> TestResult {
        let parameters = PricePathParametersV1::new(parameters_input(3, 0, 100_000, 0, 0)?)?;
        let plan = create_plan(parameters, 100_000, 100_000)?;
        let initial = impact(&plan, 0, 0, 0)?;
        let mut state = PricePathDayStateV1::start_day(&plan, initial.clone())?;
        let untouched = state.clone();
        let quantity = Quantity::from_units(100_000)?;
        let impact_policy = policy()?;

        let preview =
            preview_fill_on_path(&plan, &state, OrderSide::Buy, quantity, &impact_policy)?;
        assert_eq!(state, untouched);
        let applied =
            apply_fill_on_path(&plan, &mut state, OrderSide::Buy, quantity, &impact_policy)?;
        assert_eq!(preview, applied);
        assert!(
            preview.real_low() <= preview.fill_price()
                && preview.fill_price() <= preview.real_high()
        );
        assert!(
            preview.after_bid() <= preview.fill_price()
                && preview.fill_price() <= preview.after_ask()
        );
        assert_eq!(preview.fill_price(), state.last());
        assert_eq!(preview.after_clean_mark(), state.clean_mark());
        assert_eq!(state.volume(), quantity);
        assert_eq!(state.fill_count(), 1);
        assert_eq!(
            state.impact_state().impact_state_hash(),
            preview.after_impact().impact_state_hash()
        );

        let mut unfilled = untouched;
        let filled_quote = advance_step(&plan, &mut state)?;
        let unfilled_quote = advance_step(&plan, &mut unfilled)?;
        assert_ne!(filled_quote.clean_mark(), unfilled_quote.clean_mark());
        assert_ne!(state.clean_mark(), unfilled.clean_mark());

        let mut sell_state = PricePathDayStateV1::start_day(&plan, initial)?;
        let sell = apply_fill_on_path(
            &plan,
            &mut sell_state,
            OrderSide::Sell,
            quantity,
            &impact_policy,
        )?;
        assert_eq!(sell.side(), OrderSide::Sell);
        assert_eq!(sell.fill_price(), sell.after_bid());
        assert!(sell.real_low() <= sell.fill_price());
        assert!(sell.fill_price() <= sell.baseline_bid());
        assert_eq!(sell_state.last(), sell.fill_price());
        Ok(())
    }

    #[test]
    fn anchor_reversion_and_pressure_decay_change_real_path_state() -> TestResult {
        let reversion_parameters =
            PricePathParametersV1::new(parameters_input(2, 250_000, 0, 0, 0)?)?;
        let reversion_plan = create_plan(reversion_parameters, 120_000, 100_000)?;
        let mut reversion_state =
            PricePathDayStateV1::start_day(&reversion_plan, impact(&reversion_plan, 0, 0, 0)?)?;
        let quote = advance_step(&reversion_plan, &mut reversion_state)?;
        assert_eq!(quote.clean_mark().raw(), 105_000);
        assert!((quote.clean_mark().raw() - 120_000).abs() < (100_000_i64 - 120_000).abs());

        let decay_parameters =
            PricePathParametersV1::new(parameters_input(2, 0, 250_000, 125_000, 0)?)?;
        let decay_plan = create_plan(decay_parameters, 100_000, 100_000)?;
        let mut decay_state =
            PricePathDayStateV1::start_day(&decay_plan, impact(&decay_plan, 20, 40, 3)?)?;
        assert_eq!(decay_state.clean_mark().raw(), 100_000);
        advance_step(&decay_plan, &mut decay_state)?;
        assert_eq!(
            decay_state
                .impact_state()
                .inventory_pressure_bps()
                .minor_units(),
            bps(30)?.minor_units()
        );
        assert_eq!(
            decay_state.impact_state().permanent_impact().minor_units(),
            mul_div_half_away(bps(20)?.minor_units(), 875_000, 1_000_000)?
        );
        assert_eq!(decay_state.clean_mark().raw(), 100_000);
        decay_state.validate(&decay_plan)?;
        Ok(())
    }

    #[test]
    fn tampered_parameter_plan_impact_and_state_hashes_fail_closed() -> TestResult {
        let input = parameters_input(4, 10_000, 10_000, 10_000, 10_000)?;
        let wrong_hash = "f".repeat(64);
        let parameter_error = expect_error(PricePathParametersV1::with_declared_hash(
            input.clone(),
            wrong_hash.clone(),
        ));
        assert_eq!(parameter_error.code(), PricePathErrorCodeV1::InvalidHash);
        let parameters = PricePathParametersV1::new(input.clone())?;
        let plan_input = plan_input(105_000, 100_000)?;
        let plan_error = expect_error(DailyPricePathPlanV1::with_declared_hash(
            plan_input.clone(),
            parameters.clone(),
            wrong_hash.clone(),
        ));
        assert_eq!(plan_error.code(), PricePathErrorCodeV1::InvalidHash);

        let plan = DailyPricePathPlanV1::new(plan_input.clone(), parameters.clone())?;
        let seed_error = expect_error(DailyPricePathPlanV1::restore(
            plan_input,
            parameters.clone(),
            plan.seed() ^ 1,
            plan.plan_hash().to_owned(),
        ));
        assert_eq!(seed_error.code(), PricePathErrorCodeV1::InvalidHash);
        let mut tampered_plan = plan.clone();
        tampered_plan.parameter_hash = wrong_hash.clone();
        assert_eq!(
            expect_error(tampered_plan.validate()).code(),
            PricePathErrorCodeV1::InvalidHash
        );

        let mut tampered_impact = impact(&plan, 0, 0, 0)?;
        tampered_impact.impact_state_hash = wrong_hash.clone();
        assert_eq!(
            expect_error(PricePathDayStateV1::start_day(&plan, tampered_impact)).code(),
            PricePathErrorCodeV1::InvalidHash
        );

        let valid = PricePathDayStateV1::start_day(&plan, impact(&plan, 0, 0, 0)?)?;
        let state_error = expect_error(PricePathDayStateV1::restore(
            &plan,
            state_input(&valid),
            wrong_hash,
        ));
        assert_eq!(state_error.code(), PricePathErrorCodeV1::InvalidHash);

        let mut tampered_parameters = parameters;
        tampered_parameters.policy_hash = "e".repeat(64);
        assert_eq!(
            expect_error(tampered_parameters.recompute_hash().and_then(|hash| {
                if hash == tampered_parameters.policy_hash {
                    Ok(())
                } else {
                    Err(failure(
                        PricePathErrorCodeV1::InvalidHash,
                        "tampered policy hash",
                    ))
                }
            }))
            .code(),
            PricePathErrorCodeV1::InvalidHash
        );
        Ok(())
    }

    #[test]
    fn checked_overflow_fails_atomically_and_incomplete_day_does_not_finish() -> TestResult {
        let parameters = zero_parameters(2)?;
        let plan = create_plan(parameters, 100_000, 100_000)?;
        let mut state =
            PricePathDayStateV1::start_day(&plan, impact(&plan, 0, 0, i64::MAX as u64)?)?;
        let before = state.clone();
        let overflow = expect_error(advance_step(&plan, &mut state));
        assert_eq!(overflow.code(), PricePathErrorCodeV1::ArithmeticOverflow);
        assert_eq!(state, before);

        let mut normal = PricePathDayStateV1::start_day(&plan, impact(&plan, 0, 0, 0)?)?;
        assert_eq!(
            expect_error(finish_day(&plan, &normal)).code(),
            PricePathErrorCodeV1::DayNotComplete
        );
        advance_step(&plan, &mut normal)?;
        advance_step(&plan, &mut normal)?;
        assert_eq!(
            expect_error(advance_step(&plan, &mut normal)).code(),
            PricePathErrorCodeV1::DayComplete
        );
        assert!(finish_day(&plan, &normal).is_ok());
        Ok(())
    }
}
