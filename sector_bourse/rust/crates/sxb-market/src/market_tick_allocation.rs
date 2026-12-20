//! 市场开盘 tick 分配策略与确定性预算曲线。
//!
//! 职责：从已冻结的策略身份、分配种子和每日玩家预算派生逐 tick 预算、累计预算及规范哈希。
//! 边界：只做纯定点计算和规范编码，不读取运行时、订单、成交、持久化或游戏 API。

use crate::{
    error, map_canonical, require_lower_identifier, MarketError, MarketErrorCode,
    MARKET_CANONICAL_ENCODING_VERSION, MARKET_SCHEMA_VERSION,
};
use sxb_canonical::CanonicalWriter;
use sxb_types::{GenerationId, RatePpm};

const POLICY_HASH_DOMAIN: &str = "TICK_ALLOCATION_POLICY_V1";
const WEIGHT_HASH_DOMAIN: &str = "TICK_ALLOCATION_WEIGHT_V1";
const CURVE_HASH_DOMAIN: &str = "TICK_ALLOCATION_CURVE_V1";
const CDF_ALGORITHM_VERSION: &str = "sha256-tilt-cdf-v1";
const PPM_DENOMINATOR: i128 = 1_000_000;

/// tick 分配策略的外部冻结输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketTickAllocationInputV1 {
    /// 规范标的身份。
    pub instrument_id: String,
    /// 目标市场日。
    pub day_id: u64,
    /// 十字节数字代次身份。
    pub generation_id: String,
    /// 当日可执行 tick 总数。
    pub ticks_per_day: u32,
    /// 策略版本。
    pub policy_version: u64,
    /// 已冻结的确定性分配种子。
    pub seed: i64,
    /// 当日玩家总预算数量，必须非负。
    pub daily_player_budget_units: i64,
    /// 线性倾斜份额因子，必须位于单位区间。
    pub tick_share_factor: RatePpm,
}

/// 已校验的 tick 分配策略与预算曲线。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DerivedMarketTickAllocationV1 {
    policy_version: u64,
    policy_hash: String,
    curve_hash: String,
    cumulative_budgets: Vec<i64>,
    tick_budgets: Vec<i64>,
}

impl DerivedMarketTickAllocationV1 {
    /// 返回策略版本。
    #[must_use]
    pub const fn policy_version(&self) -> u64 {
        self.policy_version
    }

    /// 返回规范策略哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }

    /// 返回规范曲线哈希。
    #[must_use]
    pub fn curve_hash(&self) -> &str {
        &self.curve_hash
    }

    /// 返回逐 tick 累计玩家预算。
    #[must_use]
    pub fn cumulative_budgets(&self) -> &[i64] {
        &self.cumulative_budgets
    }

    /// 返回逐 tick 玩家预算。
    #[must_use]
    pub fn tick_budgets(&self) -> &[i64] {
        &self.tick_budgets
    }
}

/// 派生 tick 分配策略和预算曲线。
pub fn derive_market_tick_allocation_v1(
    input: MarketTickAllocationInputV1,
) -> Result<DerivedMarketTickAllocationV1, MarketError> {
    let instrument_id = require_lower_identifier(input.instrument_id, "instrumentId", 64)?;
    let _generation_id = GenerationId::parse(&input.generation_id).map_err(|_| {
        error(
            MarketErrorCode::InvalidIdentifier,
            "generationId must be a canonical ten-digit identifier",
        )
    })?;
    if input.ticks_per_day == 0 {
        return Err(error(
            MarketErrorCode::InvalidState,
            "ticksPerDay must be positive",
        ));
    }
    if input.tick_share_factor.ppm() < 0 || input.tick_share_factor.ppm() > 1_000_000 {
        return Err(error(
            MarketErrorCode::InvalidRate,
            "tickShareFactor must be in the unit interval",
        ));
    }
    if input.daily_player_budget_units < 0 {
        return Err(error(
            MarketErrorCode::InvalidRate,
            "dailyPlayerBudget must be non-negative",
        ));
    }
    let day_id = i64::try_from(input.day_id).map_err(|_| {
        error(
            MarketErrorCode::InvalidState,
            "dayId exceeds signed long range",
        )
    })?;
    let policy_version = i64::try_from(input.policy_version).map_err(|_| {
        error(
            MarketErrorCode::InvalidState,
            "policyVersion exceeds signed long range",
        )
    })?;
    let ticks = usize::try_from(input.ticks_per_day).map_err(|_| {
        error(
            MarketErrorCode::InvalidState,
            "ticksPerDay exceeds addressable range",
        )
    })?;

    let mut policy_writer = CanonicalWriter::new(POLICY_HASH_DOMAIN).map_err(map_canonical)?;
    policy_writer
        .unsigned_int("schemaVersion", MARKET_SCHEMA_VERSION)
        .and_then(|()| {
            policy_writer.unsigned_int(
                "canonicalEncodingVersion",
                MARKET_CANONICAL_ENCODING_VERSION,
            )
        })
        .and_then(|()| {
            policy_writer
                .text("instrumentId")
                .and_then(|()| policy_writer.text(&instrument_id))
        })
        .and_then(|()| policy_writer.signed_long("dayId", day_id))
        .and_then(|()| {
            policy_writer
                .text("generationId")
                .and_then(|()| policy_writer.text(&input.generation_id))
        })
        .and_then(|()| policy_writer.unsigned_int("ticksPerDay", input.ticks_per_day))
        .and_then(|()| policy_writer.signed_long("tickAllocationPolicyVersion", policy_version))
        .and_then(|()| {
            policy_writer
                .text("cdfAlgorithmVersion")
                .and_then(|()| policy_writer.text(CDF_ALGORITHM_VERSION))
        })
        .and_then(|()| policy_writer.signed_long("seed", input.seed))
        .and_then(|()| {
            policy_writer.signed_long("tickShareFactorPpm", input.tick_share_factor.ppm())
        })
        .map_err(map_canonical)?;
    let policy_hash = policy_writer.finish_hex();

    let span = if input.ticks_per_day > 1 {
        i64::from(input.ticks_per_day.checked_sub(1).ok_or_else(|| {
            error(
                MarketErrorCode::InvalidState,
                "tick allocation span underflow",
            )
        })?)
    } else {
        1
    };
    let mut weights = Vec::with_capacity(ticks);
    let mut weight_total = 0_i64;
    for tick in 0..ticks {
        let tick_u32 = u32::try_from(tick).map_err(|_| {
            error(
                MarketErrorCode::InvalidState,
                "tick index exceeds u32 range",
            )
        })?;
        let mut writer = CanonicalWriter::new(WEIGHT_HASH_DOMAIN).map_err(map_canonical)?;
        writer
            .hash_reference("tickAllocationPolicyHash", &policy_hash)
            .and_then(|()| writer.unsigned_int("tick", tick_u32))
            .map_err(map_canonical)?;
        let digest = writer.into_bytes();
        let mut raw = 0_i64;
        for byte in digest.iter().take(7) {
            raw = raw
                .checked_shl(8)
                .and_then(|value| value.checked_add(i64::from(*byte)))
                .ok_or_else(|| {
                    error(
                        MarketErrorCode::InvalidState,
                        "tick allocation weight overflow",
                    )
                })?;
        }
        let base_weight = raw
            .checked_rem(999_999)
            .and_then(|value| value.checked_add(1))
            .ok_or_else(|| {
                error(
                    MarketErrorCode::InvalidState,
                    "tick allocation weight overflow",
                )
            })?;
        let tick_i64 = i64::try_from(tick).map_err(|_| {
            error(
                MarketErrorCode::InvalidState,
                "tick index exceeds signed long range",
            )
        })?;
        let distance = span.checked_sub(tick_i64).ok_or_else(|| {
            error(
                MarketErrorCode::InvalidState,
                "tick allocation distance underflow",
            )
        })?;
        let tilt_delta = i128::from(input.tick_share_factor.ppm())
            .checked_mul(i128::from(distance))
            .and_then(|value| value.checked_div(i128::from(span)))
            .ok_or_else(|| {
                error(
                    MarketErrorCode::InvalidState,
                    "tick allocation tilt overflow",
                )
            })?;
        let tilt = PPM_DENOMINATOR.checked_add(tilt_delta).ok_or_else(|| {
            error(
                MarketErrorCode::InvalidState,
                "tick allocation tilt overflow",
            )
        })?;
        let tilt_i64 = i64::try_from(tilt).map_err(|_| {
            error(
                MarketErrorCode::InvalidState,
                "tick allocation tilt exceeds signed long range",
            )
        })?;
        let weight = mul_div_floor(base_weight, tilt_i64, 1_000_000)?.max(1);
        weights.push(weight);
        weight_total = weight_total.checked_add(weight).ok_or_else(|| {
            error(
                MarketErrorCode::InvalidState,
                "tick allocation weight total overflow",
            )
        })?;
    }
    if weight_total <= 0 {
        return Err(error(
            MarketErrorCode::InvalidState,
            "tick allocation weight total must be positive",
        ));
    }

    let daily_player_budget = input.daily_player_budget_units;
    let mut cumulative = Vec::with_capacity(ticks);
    let mut running_weight = 0_i64;
    for (tick, weight) in weights.into_iter().enumerate() {
        running_weight = running_weight.checked_add(weight).ok_or_else(|| {
            error(
                MarketErrorCode::InvalidState,
                "tick allocation running weight overflow",
            )
        })?;
        let is_final = tick.checked_add(1) == Some(ticks);
        let normalized = if is_final {
            1_000_000
        } else {
            mul_div_floor(running_weight, 1_000_000, weight_total)?
        };
        let budget = if is_final {
            daily_player_budget
        } else {
            mul_div_floor(daily_player_budget, normalized, 1_000_000)?
        };
        cumulative.push(budget);
    }
    let mut budgets = Vec::with_capacity(ticks);
    let mut previous = 0_i64;
    for value in &cumulative {
        budgets.push(value.checked_sub(previous).ok_or_else(|| {
            error(
                MarketErrorCode::InvalidState,
                "tick allocation budget underflow",
            )
        })?);
        previous = *value;
    }

    let mut curve_writer = CanonicalWriter::new(CURVE_HASH_DOMAIN).map_err(map_canonical)?;
    curve_writer
        .unsigned_int("schemaVersion", MARKET_SCHEMA_VERSION)
        .and_then(|()| {
            curve_writer.unsigned_int(
                "canonicalEncodingVersion",
                MARKET_CANONICAL_ENCODING_VERSION,
            )
        })
        .and_then(|()| {
            curve_writer
                .text("instrumentId")
                .and_then(|()| curve_writer.text(&instrument_id))
        })
        .and_then(|()| curve_writer.signed_long("dayId", day_id))
        .and_then(|()| {
            curve_writer
                .text("generationId")
                .and_then(|()| curve_writer.text(&input.generation_id))
        })
        .and_then(|()| curve_writer.unsigned_int("ticksPerDay", input.ticks_per_day))
        .and_then(|()| curve_writer.signed_long("tickAllocationPolicyVersion", policy_version))
        .and_then(|()| curve_writer.hash_reference("tickAllocationPolicyHash", &policy_hash))
        .and_then(|()| curve_writer.signed_long_list("tickCumulativeBudget", &cumulative))
        .and_then(|()| curve_writer.signed_long_list("tickBudget", &budgets))
        .map_err(map_canonical)?;
    let curve_hash = curve_writer.finish_hex();
    Ok(DerivedMarketTickAllocationV1 {
        policy_version: input.policy_version,
        policy_hash,
        curve_hash,
        cumulative_budgets: cumulative,
        tick_budgets: budgets,
    })
}

fn mul_div_floor(left: i64, right: i64, denominator: i64) -> Result<i64, MarketError> {
    if denominator <= 0 {
        return Err(error(
            MarketErrorCode::InvalidState,
            "division denominator must be positive",
        ));
    }
    let numerator = i128::from(left)
        .checked_mul(i128::from(right))
        .ok_or_else(|| {
            error(
                MarketErrorCode::InvalidState,
                "fixed-point multiply overflow",
            )
        })?;
    let value = numerator
        .checked_div(i128::from(denominator))
        .ok_or_else(|| error(MarketErrorCode::InvalidState, "fixed-point division failed"))?;
    i64::try_from(value).map_err(|_| {
        error(
            MarketErrorCode::InvalidState,
            "fixed-point result exceeds i64",
        )
    })
}
