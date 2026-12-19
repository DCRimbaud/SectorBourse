//! 市场开日参考价的双边报价计算。
//!
//! 职责：按参考价与基点价差计算半价差并生成规范 bid/ask。
//! 边界：只处理不可变价格和整数，不读取订单、运行时、游戏 API 或持久化。
//! 最近修改：2026-12-19。

use crate::market_price_transition::{rounded_half_spread_raw, MarketPriceTransitionErrorV1};
use sxb_types::{Price, MAX_PRICE_RAW};

/// 市场开日双边报价计算失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MarketDayOpenQuoteErrorV1 {
    /// 参考价不在规范正价格范围内。
    InvalidReferencePrice,
    /// 受检整数运算无法表示价差或报价。
    ArithmeticOverflow,
}

impl MarketDayOpenQuoteErrorV1 {
    /// 返回跨 ABI 稳定的诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidReferencePrice => "SXB-DAY-OPEN-QUOTE-PRICE",
            Self::ArithmeticOverflow => "SXB-DAY-OPEN-QUOTE-OVERFLOW",
        }
    }
}

/// 市场开日不可变双边报价。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct MarketDayOpenQuoteV1 {
    bid: Price,
    ask: Price,
}

impl MarketDayOpenQuoteV1 {
    /// 返回不低于一个原始价格单位的 bid。
    #[must_use]
    pub const fn bid(self) -> Price {
        self.bid
    }

    /// 返回不高于最大规范价格且不小于 bid 的 ask。
    #[must_use]
    pub const fn ask(self) -> Price {
        self.ask
    }
}

/// 按参考价与基点价差生成市场开日双边报价。
pub fn calculate_market_day_open_quote_v1(
    reference_price_raw: i64,
    spread_bps: i64,
) -> Result<MarketDayOpenQuoteV1, MarketDayOpenQuoteErrorV1> {
    let reference = Price::from_raw(reference_price_raw)
        .map_err(|_| MarketDayOpenQuoteErrorV1::InvalidReferencePrice)?;
    let half_spread =
        rounded_half_spread_raw(reference.raw(), spread_bps).map_err(|error| match error {
            MarketPriceTransitionErrorV1::ArithmeticOverflow => {
                MarketDayOpenQuoteErrorV1::ArithmeticOverflow
            }
            MarketPriceTransitionErrorV1::InvalidCleanMark => {
                MarketDayOpenQuoteErrorV1::InvalidReferencePrice
            }
        })?;
    let bid_raw = reference.raw().saturating_sub(half_spread).max(1);
    let ask_raw = reference
        .raw()
        .checked_add(half_spread)
        .ok_or(MarketDayOpenQuoteErrorV1::ArithmeticOverflow)?
        .min(MAX_PRICE_RAW);
    let bid =
        Price::from_raw(bid_raw).map_err(|_| MarketDayOpenQuoteErrorV1::ArithmeticOverflow)?;
    let ask =
        Price::from_raw(ask_raw).map_err(|_| MarketDayOpenQuoteErrorV1::ArithmeticOverflow)?;
    Ok(MarketDayOpenQuoteV1 { bid, ask })
}

#[cfg(test)]
#[allow(clippy::expect_used)]
mod tests {
    use super::calculate_market_day_open_quote_v1;
    use sxb_types::MAX_PRICE_RAW;

    #[test]
    fn rounds_half_spread_up_and_clamps_quote_bounds() {
        let normal = calculate_market_day_open_quote_v1(100_000, 100).expect("normal quote");
        assert_eq!(normal.bid().raw(), 99_500);
        assert_eq!(normal.ask().raw(), 100_500);

        let minimum = calculate_market_day_open_quote_v1(1, -20_000).expect("minimum quote");
        assert_eq!(minimum.bid().raw(), 1);
        assert_eq!(minimum.ask().raw(), 2);

        let maximum =
            calculate_market_day_open_quote_v1(MAX_PRICE_RAW, 20_000).expect("maximum quote");
        assert_eq!(maximum.bid().raw(), 1);
        assert_eq!(maximum.ask().raw(), MAX_PRICE_RAW);
    }

    #[test]
    fn rejects_invalid_price_and_overflowing_spread() {
        assert_eq!(
            calculate_market_day_open_quote_v1(0, 100).map_err(|error| error.diagnostic_code()),
            Err("SXB-DAY-OPEN-QUOTE-PRICE")
        );
        assert_eq!(
            calculate_market_day_open_quote_v1(MAX_PRICE_RAW, i64::MAX)
                .map_err(|error| error.diagnostic_code()),
            Err("SXB-DAY-OPEN-QUOTE-OVERFLOW")
        );
    }
}
