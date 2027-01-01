//! Sector Bourse Rust 内核共享的不可变值类型。
//!
//! 这些类型对应已冻结的 Java 值契约，不持有游戏、UI、持久化或 JNI 对象。
//! 构造器负责校验取值范围，所有算术都通过显式错误报告溢出。

#![deny(missing_docs)]

mod error;
mod generation;
mod leverage;
mod money;
mod price;
mod quantity;
mod rate;
mod side;

pub use error::{DomainError, DomainResult};
pub use generation::{GenerationId, GENERATION_MAX_VALUE, GENERATION_WIDTH};
pub use leverage::{
    MarginLeverageV1, DEFAULT_LEVERAGE_HALF_UNITS, DEFAULT_MAXIMUM_LEVERAGE_HALF_UNITS,
    HALF_UNITS_PER_TURN, MAX_LEVERAGE_HALF_UNITS, MIN_LEVERAGE_HALF_UNITS,
};
pub use money::{Money, MAX_WHOLE_CREDITS, MONEY_DECIMAL_SCALE, MONEY_SCALE};
pub use price::{Price, MAX_PRICE_RAW, PRICE_SCALE};
pub use quantity::{Quantity, MAX_QUANTITY_UNITS};
pub use rate::{
    RateBps, RatePpm, RATE_BPS_MAX_MINOR_UNITS, RATE_BPS_MIN_MINOR_UNITS,
    RATE_BPS_RATIO_DENOMINATOR, RATE_BPS_RAW_PER_BPS, RATE_PPM_MAX, RATE_PPM_MIN,
    RATE_PPM_UNIT_DENOMINATOR,
};
pub use side::OrderSide;
