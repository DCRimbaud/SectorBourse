//! 商品现金结算合约的保证金策略与确定性名义价值计算。
//!
//! 该模块只计算金额，不提交账本或修改持仓。初始保证金向上取整，维持保证金向下取整；
//! 所有中间乘积使用受检 `i128`，最终结果必须能放入有符号 64 位整数范围的 `Money`。

use crate::{error, map_canonical, require_lower_identifier, ProductErrorCode, ProductResult};
use sxb_canonical::CanonicalWriter;
use sxb_types::{Money, Price, Quantity, RatePpm, RATE_PPM_UNIT_DENOMINATOR};

const POLICY_HASH_DOMAIN: &str = "SXB_COMMODITY_MARGIN_POLICY_V1";
const MAX_LEVERAGE_INITIAL_MARGIN_PPM: i64 = RATE_PPM_UNIT_DENOMINATOR / 2;

/// 商品现金结算合约的版本化保证金策略。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityMarginPolicyV1 {
    policy_id: String,
    initial_margin_ppm: RatePpm,
    maintenance_margin_ppm: RatePpm,
    policy_hash: String,
}

impl CommodityMarginPolicyV1 {
    /// 创建保证金策略；初始保证金不得低于 50%，即杠杆不得超过 2 倍。
    pub fn new(
        policy_id: String,
        initial_margin_ppm: RatePpm,
        maintenance_margin_ppm: RatePpm,
    ) -> ProductResult<Self> {
        let policy_id = require_lower_identifier(policy_id, "marginPolicyId", 96)?;
        let initial = initial_margin_ppm.ppm();
        let maintenance = maintenance_margin_ppm.ppm();
        if !(MAX_LEVERAGE_INITIAL_MARGIN_PPM..=RATE_PPM_UNIT_DENOMINATOR).contains(&initial) {
            return Err(error(
                ProductErrorCode::InvalidPolicy,
                "commodity initial margin must be between 50% and 100%",
            ));
        }
        if maintenance <= 0 || maintenance > initial {
            return Err(error(
                ProductErrorCode::InvalidPolicy,
                "commodity maintenance margin must be positive and no greater than initial margin",
            ));
        }
        let policy_hash = compute_policy_hash(&policy_id, initial, maintenance)?;
        Ok(Self {
            policy_id,
            initial_margin_ppm,
            maintenance_margin_ppm,
            policy_hash,
        })
    }

    /// 创建阶段 4 默认策略：初始保证金 50%，维持保证金 30%。
    pub fn current_default() -> ProductResult<Self> {
        Self::new(
            "commodity-margin-v1".to_owned(),
            RatePpm::from_unit_interval(500_000).map_err(|_| {
                error(
                    ProductErrorCode::InvalidPolicy,
                    "default commodity initial margin is invalid",
                )
            })?,
            RatePpm::from_unit_interval(300_000).map_err(|_| {
                error(
                    ProductErrorCode::InvalidPolicy,
                    "default commodity maintenance margin is invalid",
                )
            })?,
        )
    }

    /// 返回策略身份。
    #[must_use]
    pub fn policy_id(&self) -> &str {
        &self.policy_id
    }

    /// 返回初始保证金 PPM。
    #[must_use]
    pub const fn initial_margin_ppm(&self) -> RatePpm {
        self.initial_margin_ppm
    }

    /// 返回维持保证金 PPM。
    #[must_use]
    pub const fn maintenance_margin_ppm(&self) -> RatePpm {
        self.maintenance_margin_ppm
    }

    /// 返回策略规范哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }

    /// 计算初始保证金，按向上取整保守占用。
    pub fn initial_margin(&self, notional: Money) -> ProductResult<Money> {
        apply_margin_ppm(notional, self.initial_margin_ppm, true)
    }

    /// 计算维持保证金，按向下取整用于风险判断。
    pub fn maintenance_margin(&self, notional: Money) -> ProductResult<Money> {
        apply_margin_ppm(notional, self.maintenance_margin_ppm, false)
    }

    /// 计算价格、数量和合约乘数对应的名义价值。
    pub fn notional(
        &self,
        price: Price,
        quantity: Quantity,
        multiplier_units: Quantity,
    ) -> ProductResult<Money> {
        commodity_notional(price, quantity, multiplier_units)
    }
}

/// 计算商品合约名义价值。`Price` 与 `Money` 均为 10^-4 标度，差额直接得到金额最小单位。
pub fn commodity_notional(
    price: Price,
    quantity: Quantity,
    multiplier_units: Quantity,
) -> ProductResult<Money> {
    if quantity.units() <= 0 || multiplier_units.units() <= 0 {
        return Err(error(
            ProductErrorCode::InvalidQuantity,
            "commodity notional quantity and multiplier must be positive",
        ));
    }
    let product = i128::from(price.raw())
        .checked_mul(i128::from(quantity.units()))
        .and_then(|value| value.checked_mul(i128::from(multiplier_units.units())))
        .ok_or_else(|| {
            error(
                ProductErrorCode::InvalidQuantity,
                "commodity notional overflow",
            )
        })?;
    let value = i64::try_from(product).map_err(|_| {
        error(
            ProductErrorCode::InvalidQuantity,
            "commodity notional exceeds Java long",
        )
    })?;
    Ok(Money::from_minor_units(value))
}

fn apply_margin_ppm(notional: Money, rate: RatePpm, round_up: bool) -> ProductResult<Money> {
    if notional.is_negative() {
        return Err(error(
            ProductErrorCode::InvalidQuantity,
            "commodity margin notional must be non-negative",
        ));
    }
    let product = i128::from(notional.minor_units())
        .checked_mul(i128::from(rate.ppm()))
        .ok_or_else(|| {
            error(
                ProductErrorCode::InvalidQuantity,
                "commodity margin multiplication overflow",
            )
        })?;
    let divisor = i128::from(RATE_PPM_UNIT_DENOMINATOR);
    let mut result = product.checked_div(divisor).ok_or_else(|| {
        error(
            ProductErrorCode::InvalidQuantity,
            "commodity margin division failed",
        )
    })?;
    let remainder = product.checked_rem(divisor).ok_or_else(|| {
        error(
            ProductErrorCode::InvalidQuantity,
            "commodity margin remainder failed",
        )
    })?;
    if round_up && remainder != 0 {
        result = result.checked_add(1).ok_or_else(|| {
            error(
                ProductErrorCode::InvalidQuantity,
                "commodity margin rounding overflow",
            )
        })?;
    }
    let value = i64::try_from(result).map_err(|_| {
        error(
            ProductErrorCode::InvalidQuantity,
            "commodity margin exceeds Java long",
        )
    })?;
    Ok(Money::from_minor_units(value))
}

fn compute_policy_hash(
    policy_id: &str,
    initial_margin_ppm: i64,
    maintenance_margin_ppm: i64,
) -> ProductResult<String> {
    let mut writer = CanonicalWriter::new(POLICY_HASH_DOMAIN).map_err(map_canonical)?;
    writer.text("policyId").map_err(map_canonical)?;
    writer.text(policy_id).map_err(map_canonical)?;
    writer
        .signed_long("initialMarginPpm", initial_margin_ppm)
        .map_err(map_canonical)?;
    writer
        .signed_long("maintenanceMarginPpm", maintenance_margin_ppm)
        .map_err(map_canonical)?;
    Ok(writer.finish_hex())
}
