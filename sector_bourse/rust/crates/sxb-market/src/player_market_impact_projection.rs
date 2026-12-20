//! 玩家库存冲击到下一开日价格变化的只读投影。
//!
//! 职责：保留规范冲击原始单位，并换算为向零截断的有符号整基点变化。
//! 边界：只读取已校验 `RateBps`，不修改成交、冲击状态、报价、订单或持久化。

use sxb_types::{RateBps, RATE_BPS_RAW_PER_BPS};

/// 玩家库存压力对应的原始与整基点开盘变化。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct PlayerMarketImpactProjectionV1 {
    open_price_move_raw_bps: i64,
    open_price_move_bps: i64,
}

impl PlayerMarketImpactProjectionV1 {
    /// 返回不丢失亚基点精度的规范冲击原始单位。
    #[must_use]
    pub const fn open_price_move_raw_bps(self) -> i64 {
        self.open_price_move_raw_bps
    }

    /// 返回向零截断后的有符号整基点价格变化。
    #[must_use]
    pub const fn open_price_move_bps(self) -> i64 {
        self.open_price_move_bps
    }
}

/// 把当前库存压力投影为下一次市场开日价格变化。
#[must_use]
pub fn project_player_market_impact(
    inventory_pressure_bps: RateBps,
) -> PlayerMarketImpactProjectionV1 {
    let raw = inventory_pressure_bps.minor_units();
    let whole = raw.checked_div(RATE_BPS_RAW_PER_BPS).unwrap_or(0);
    PlayerMarketImpactProjectionV1 {
        open_price_move_raw_bps: raw,
        open_price_move_bps: whole,
    }
}

#[cfg(test)]
#[allow(clippy::expect_used)]
mod tests {
    use super::project_player_market_impact;
    use sxb_types::RateBps;

    #[test]
    fn preserves_raw_pressure_and_truncates_whole_bps_toward_zero() {
        let positive = project_player_market_impact(
            RateBps::from_minor_units(370_000).expect("positive pressure"),
        );
        assert_eq!(positive.open_price_move_raw_bps(), 370_000);
        assert_eq!(positive.open_price_move_bps(), 37);

        let negative = project_player_market_impact(
            RateBps::from_minor_units(-370_099).expect("negative pressure"),
        );
        assert_eq!(negative.open_price_move_raw_bps(), -370_099);
        assert_eq!(negative.open_price_move_bps(), -37);

        let sub_bps = project_player_market_impact(
            RateBps::from_minor_units(-9_999).expect("sub-bps pressure"),
        );
        assert_eq!(sub_bps.open_price_move_raw_bps(), -9_999);
        assert_eq!(sub_bps.open_price_move_bps(), 0);
    }
}
