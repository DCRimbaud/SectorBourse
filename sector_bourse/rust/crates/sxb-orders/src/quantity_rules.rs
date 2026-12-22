//! 现金股票订单的确定性整数数量规则。
//!
//! 职责：统一买卖方向的最小数量、步长、合法数量、快捷数量向上取整和最大整手数量。
//! 边界：只处理纯整数规则，不读取账户、价格、市场或 UI 状态。

use crate::error::error;
use crate::{OrderError, OrderErrorCode};
use sxb_types::{OrderSide, MAX_QUANTITY_UNITS};

/// 返回指定方向允许的最小有效数量与加减步长。
pub fn minimum_quantity(side: OrderSide, board_lot_size: i64) -> Result<i64, OrderError> {
    require_positive_lot(board_lot_size)?;
    Ok(match side {
        OrderSide::Buy => board_lot_size,
        OrderSide::Sell => 1,
    })
}

/// 返回指定方向数量控件的加减步长。
pub fn quantity_step(side: OrderSide, board_lot_size: i64) -> Result<i64, OrderError> {
    minimum_quantity(side, board_lot_size)
}

/// 判断数量是否满足方向相关的最小数量与整手规则。
pub fn is_valid_quantity(
    side: OrderSide,
    quantity_units: i64,
    board_lot_size: i64,
) -> Result<bool, OrderError> {
    require_positive_lot(board_lot_size)?;
    if quantity_units <= 0 {
        return Ok(false);
    }
    Ok(match side {
        OrderSide::Buy => {
            quantity_units
                .checked_rem(board_lot_size)
                .ok_or_else(|| arithmetic_error("quantity remainder overflow"))?
                == 0
        }
        OrderSide::Sell => true,
    })
}

/// 将快捷按钮或配置数量规范化为方向允许的有效数量。
pub fn normalize_requested_quantity(
    side: OrderSide,
    quantity_units: i64,
    board_lot_size: i64,
) -> Result<i64, OrderError> {
    require_positive_lot(board_lot_size)?;
    let positive = quantity_units.max(1);
    if side == OrderSide::Sell {
        return Ok(positive);
    }
    let mut lots = positive
        .checked_div(board_lot_size)
        .ok_or_else(|| arithmetic_error("normalize quantity division overflow"))?;
    if positive
        .checked_rem(board_lot_size)
        .ok_or_else(|| arithmetic_error("normalize quantity remainder overflow"))?
        != 0
    {
        lots = lots
            .checked_add(1)
            .ok_or_else(|| arithmetic_error("normalize quantity lot overflow"))?;
    }
    let maximum_lots = i64::MAX
        .checked_div(board_lot_size)
        .ok_or_else(|| arithmetic_error("normalize quantity division overflow"))?;
    if lots > maximum_lots {
        return Ok(board_lot_size);
    }
    lots.checked_mul(board_lot_size)
        .ok_or_else(|| arithmetic_error("normalize quantity overflow"))
}

/// 计算在剩余 tick 与当日预算约束下当前可执行的整数数量。
pub fn executable_quantity(
    side: OrderSide,
    requested_units: i64,
    tick_budget_remaining_units: i64,
    day_budget_remaining_units: i64,
    board_lot_size: i64,
) -> Result<i64, OrderError> {
    require_positive_lot(board_lot_size)?;
    let executable = requested_units
        .max(0)
        .min(tick_budget_remaining_units.max(0))
        .min(day_budget_remaining_units.max(0));
    Ok(match side {
        OrderSide::Buy => executable
            .checked_div(board_lot_size)
            .ok_or_else(|| arithmetic_error("executable quantity division overflow"))?
            .checked_mul(board_lot_size)
            .ok_or_else(|| arithmetic_error("executable quantity overflow"))?,
        OrderSide::Sell => executable,
    })
}

/// 返回不超过输入上限的最大整手买入数量。
pub fn maximum_buy_quantity(maximum_units: i64, board_lot_size: i64) -> Result<i64, OrderError> {
    require_positive_lot(board_lot_size)?;
    let lots = maximum_units
        .max(0)
        .checked_div(board_lot_size)
        .ok_or_else(|| arithmetic_error("maximum buy quantity division overflow"))?;
    lots.checked_mul(board_lot_size)
        .ok_or_else(|| arithmetic_error("maximum buy quantity overflow"))
}

/// 把后端原始最大可买数量夹到规范数量上限并向下对齐整手。
pub fn bounded_maximum_buy_quantity(
    raw_maximum_units: i64,
    board_lot_size: i64,
) -> Result<i64, OrderError> {
    let capped = MAX_QUANTITY_UNITS.min(raw_maximum_units.max(0));
    maximum_buy_quantity(capped, board_lot_size)
}

fn require_positive_lot(board_lot_size: i64) -> Result<(), OrderError> {
    if board_lot_size <= 0 {
        return Err(error(
            OrderErrorCode::InvalidPolicy,
            "boardLotSize must be positive",
        ));
    }
    Ok(())
}

fn arithmetic_error(detail: &str) -> OrderError {
    error(OrderErrorCode::Overflow, detail)
}

#[cfg(test)]
mod tests {
    use super::{
        bounded_maximum_buy_quantity, executable_quantity, is_valid_quantity, maximum_buy_quantity,
        minimum_quantity, normalize_requested_quantity, quantity_step,
    };
    use sxb_types::{OrderSide, MAX_QUANTITY_UNITS};

    #[test]
    fn buys_use_board_lots_and_sells_may_use_any_positive_unit() {
        assert_eq!(is_valid_quantity(OrderSide::Buy, 1, 100), Ok(false));
        assert_eq!(is_valid_quantity(OrderSide::Buy, 100, 100), Ok(true));
        assert_eq!(is_valid_quantity(OrderSide::Sell, 1, 100), Ok(true));
        assert_eq!(is_valid_quantity(OrderSide::Sell, 0, 100), Ok(false));
        assert_eq!(minimum_quantity(OrderSide::Buy, 100), Ok(100));
        assert_eq!(minimum_quantity(OrderSide::Sell, 100), Ok(1));
        assert_eq!(quantity_step(OrderSide::Buy, 100), Ok(100));
        assert_eq!(quantity_step(OrderSide::Sell, 100), Ok(1));
    }

    #[test]
    fn quick_buy_quantities_round_up_while_sell_quantities_stay_exact() {
        assert_eq!(
            normalize_requested_quantity(OrderSide::Buy, 1, 100),
            Ok(100)
        );
        assert_eq!(
            normalize_requested_quantity(OrderSide::Buy, 101, 100),
            Ok(200)
        );
        assert_eq!(normalize_requested_quantity(OrderSide::Sell, 1, 100), Ok(1));
        assert_eq!(
            normalize_requested_quantity(OrderSide::Buy, i64::MAX, 100),
            Ok(100)
        );
    }

    #[test]
    fn executable_buy_rounds_down_to_lots_but_executable_sell_keeps_odd_lots() {
        assert_eq!(
            executable_quantity(OrderSide::Buy, 199, 199, 199, 100),
            Ok(100)
        );
        assert_eq!(
            executable_quantity(OrderSide::Sell, 99, 199, 199, 100),
            Ok(99)
        );
        assert_eq!(
            executable_quantity(OrderSide::Sell, -5, 199, 199, 100),
            Ok(0)
        );
    }

    #[test]
    fn maximum_buy_quantity_is_a_valid_board_lot_multiple() {
        assert_eq!(maximum_buy_quantity(44_444, 100), Ok(44_400));
        assert_eq!(maximum_buy_quantity(99, 100), Ok(0));
        assert_eq!(maximum_buy_quantity(-5, 100), Ok(0));
        assert_eq!(
            is_valid_quantity(
                OrderSide::Buy,
                maximum_buy_quantity(44_444, 100).unwrap_or(-1),
                100
            ),
            Ok(true)
        );
        assert_eq!(
            bounded_maximum_buy_quantity(i64::MAX, 100),
            Ok(MAX_QUANTITY_UNITS)
        );
    }

    #[test]
    fn invalid_board_lot_fails_closed() {
        assert!(minimum_quantity(OrderSide::Buy, 0).is_err());
        assert!(is_valid_quantity(OrderSide::Sell, 1, -100).is_err());
        assert!(maximum_buy_quantity(10, 0).is_err());
    }
}
