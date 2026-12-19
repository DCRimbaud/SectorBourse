//! 当前商品主力合约的确定性选择策略。
//! 本模块只从商品身份、游戏日和版本化周期派生当前合约，不读取市场报价、不建仓、不自动移仓。
//! 合约身份包含商品和周期哈希；实体持仓必须继续绑定旧合约 ID，不能因选择器前进而改写。
//!
//! 最近修改：2026-12-08 21:10:00 +08:00

use crate::commodity::{CommodityContractV1, CommodityKeyV1};
use crate::{error, map_canonical, require_lower_identifier, ProductErrorCode, ProductResult};
use sxb_canonical::CanonicalWriter;
use sxb_types::Quantity;

const SERIES_HASH_DOMAIN: &str = "SXB_COMMODITY_CONTRACT_SERIES_V1";

/// 当前主力合约的版本化周期策略。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityContractPolicyV1 {
    policy_id: String,
    cycle_game_days: u64,
    settlement_window_game_days: u64,
    multiplier_units: Quantity,
    margin_policy_id: String,
}

impl CommodityContractPolicyV1 {
    /// 创建商品合约选择策略。
    pub fn new(
        policy_id: String,
        cycle_game_days: u64,
        settlement_window_game_days: u64,
        multiplier_units: Quantity,
        margin_policy_id: String,
    ) -> ProductResult<Self> {
        if cycle_game_days < 2 {
            return Err(error(
                ProductErrorCode::InvalidPolicy,
                "commodity contract cycle must contain at least two game days",
            ));
        }
        if settlement_window_game_days == 0 || settlement_window_game_days >= cycle_game_days {
            return Err(error(
                ProductErrorCode::InvalidPolicy,
                "commodity settlement window must be positive and shorter than the cycle",
            ));
        }
        if multiplier_units.units() <= 0 {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "commodity contract multiplier must be positive",
            ));
        }
        Ok(Self {
            policy_id: require_lower_identifier(policy_id, "policyId", 96)?,
            cycle_game_days,
            settlement_window_game_days,
            multiplier_units,
            margin_policy_id: require_lower_identifier(margin_policy_id, "marginPolicyId", 96)?,
        })
    }

    /// 返回当前冻结默认策略：30 个游戏日周期、最后两个游戏日停止新开仓。
    pub fn current_default() -> ProductResult<Self> {
        Self::new(
            "commodity-contract-v1".to_owned(),
            30,
            2,
            Quantity::from_units(100).map_err(|_| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "default commodity multiplier is invalid",
                )
            })?,
            "commodity-margin-v1".to_owned(),
        )
    }

    /// 返回策略身份。
    #[must_use]
    pub fn policy_id(&self) -> &str {
        &self.policy_id
    }

    /// 返回合约周期长度。
    #[must_use]
    pub const fn cycle_game_days(&self) -> u64 {
        self.cycle_game_days
    }

    /// 返回到期前停止新开仓的游戏日窗口。
    #[must_use]
    pub const fn settlement_window_game_days(&self) -> u64 {
        self.settlement_window_game_days
    }

    /// 返回每张合约数量乘数。
    #[must_use]
    pub const fn multiplier_units(&self) -> Quantity {
        self.multiplier_units
    }

    /// 返回保证金策略身份。
    #[must_use]
    pub fn margin_policy_id(&self) -> &str {
        &self.margin_policy_id
    }

    /// 为商品和游戏日派生唯一当前主力合约。
    ///
    /// 在周期最后一个游戏日仍返回旧合约，但 `allows_new_position` 已为假；下一游戏日才返回新序列。
    pub fn current_contract(
        &self,
        commodity: &CommodityKeyV1,
        game_day: u64,
    ) -> ProductResult<CommodityContractV1> {
        if game_day > 9_223_372_036_854_775_807 {
            return Err(error(
                ProductErrorCode::InvalidQuantity,
                "contract game day exceeds Java long",
            ));
        }
        let cycle = game_day.checked_div(self.cycle_game_days).ok_or_else(|| {
            error(
                ProductErrorCode::InvalidQuantity,
                "commodity contract cycle divisor is zero",
            )
        })?;
        let cycle_start = cycle.checked_mul(self.cycle_game_days).ok_or_else(|| {
            error(
                ProductErrorCode::InvalidQuantity,
                "commodity contract cycle start overflow",
            )
        })?;
        let expiry_game_day = cycle_start
            .checked_add(self.cycle_game_days)
            .ok_or_else(|| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "commodity contract expiry overflow",
                )
            })?;
        let last_trade_game_day = expiry_game_day
            .checked_sub(self.settlement_window_game_days)
            .ok_or_else(|| {
                error(
                    ProductErrorCode::InvalidQuantity,
                    "commodity last-trade day underflow",
                )
            })?;
        let identity_hash = self.contract_hash(commodity, cycle)?;
        CommodityContractV1::new(
            format!("commodity-{identity_hash}"),
            commodity.clone(),
            format!("commodity-contract:{identity_hash}:{cycle}"),
            last_trade_game_day,
            expiry_game_day,
            self.multiplier_units,
            self.margin_policy_id.clone(),
        )
    }

    fn contract_hash(&self, commodity: &CommodityKeyV1, cycle: u64) -> ProductResult<String> {
        let mut writer = CanonicalWriter::new(SERIES_HASH_DOMAIN).map_err(map_canonical)?;
        writer.text("policyId").map_err(map_canonical)?;
        writer.text(&self.policy_id).map_err(map_canonical)?;
        writer.text("commoditySourceModId").map_err(map_canonical)?;
        writer
            .text(commodity.source_mod_id())
            .map_err(map_canonical)?;
        writer.text("commodityId").map_err(map_canonical)?;
        writer
            .text(commodity.commodity_id())
            .map_err(map_canonical)?;
        writer
            .signed_long("cycle", java_long(cycle, "commodity contract cycle")?)
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "cycleGameDays",
                java_long(self.cycle_game_days, "commodity contract cycle length")?,
            )
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "settlementWindowGameDays",
                java_long(
                    self.settlement_window_game_days,
                    "commodity settlement window",
                )?,
            )
            .map_err(map_canonical)?;
        writer
            .signed_long("multiplierUnits", self.multiplier_units.units())
            .map_err(map_canonical)?;
        writer.text("marginPolicyId").map_err(map_canonical)?;
        writer.text(&self.margin_policy_id).map_err(map_canonical)?;
        Ok(writer.finish_hex())
    }
}

fn java_long(value: u64, label: &'static str) -> ProductResult<i64> {
    i64::try_from(value).map_err(|_| {
        error(
            ProductErrorCode::InvalidQuantity,
            format!("{label} exceeds Java long"),
        )
    })
}
