//! 行情周期收益展示投影。
//!
//! 职责：区分真实持平、历史不足和历史读取失败，并为可用摘要计算整数 ppm 收益。
//! 边界：只处理展示值，不读取游戏 API、市场事实或持久化状态。

const PPM_SCALE: i128 = 1_000_000;

/// 行情周期收益的显式可用状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MarketReturnStatusV1 {
    /// 当前价和正参考价都存在。
    Available,
    /// 当前价存在，但选定周期尚未积累足够历史。
    InsufficientHistory,
    /// 历史读取失败，不能把失败当成零涨跌。
    HistoryUnavailable,
}

impl MarketReturnStatusV1 {
    /// 返回稳定 ABI 枚举名。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Available => "AVAILABLE",
            Self::InsufficientHistory => "INSUFFICIENT_HISTORY",
            Self::HistoryUnavailable => "HISTORY_UNAVAILABLE",
        }
    }
}

/// 一个周期收益摘要的不可变投影。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct MarketReturnPresentationV1 {
    display_price_raw: i64,
    reference_price_raw: Option<i64>,
    status: MarketReturnStatusV1,
    change_ppm: Option<i64>,
}

impl MarketReturnPresentationV1 {
    /// 返回当前展示价原始单位。
    #[must_use]
    pub const fn display_price_raw(self) -> i64 {
        self.display_price_raw
    }

    /// 可用时返回正参考价原始单位。
    #[must_use]
    pub const fn reference_price_raw(self) -> Option<i64> {
        self.reference_price_raw
    }

    /// 返回收益证据状态。
    #[must_use]
    pub const fn status(self) -> MarketReturnStatusV1 {
        self.status
    }

    /// 返回四舍五入到整数 ppm 的周期变化率。
    #[must_use]
    pub const fn change_ppm(self) -> Option<i64> {
        self.change_ppm
    }
}

/// 解析状态并创建周期收益展示投影。
pub fn project_market_return_presentation(
    display_price_raw: i64,
    reference_price_raw: Option<i64>,
    status: &str,
) -> Result<MarketReturnPresentationV1, &'static str> {
    if display_price_raw <= 0 {
        return Err("displayPriceRaw");
    }
    let status = match status {
        "AVAILABLE" => MarketReturnStatusV1::Available,
        "INSUFFICIENT_HISTORY" => MarketReturnStatusV1::InsufficientHistory,
        "HISTORY_UNAVAILABLE" => MarketReturnStatusV1::HistoryUnavailable,
        _ => return Err("status"),
    };
    let change_ppm = match (status, reference_price_raw) {
        (MarketReturnStatusV1::Available, Some(reference)) if reference > 0 => {
            Some(change_ppm(display_price_raw, reference)?)
        }
        (MarketReturnStatusV1::Available, _) => return Err("referencePriceRaw"),
        (
            MarketReturnStatusV1::InsufficientHistory | MarketReturnStatusV1::HistoryUnavailable,
            None,
        ) => None,
        _ => return Err("referencePriceRaw"),
    };
    Ok(MarketReturnPresentationV1 {
        display_price_raw,
        reference_price_raw,
        status,
        change_ppm,
    })
}

fn change_ppm(display_price_raw: i64, reference_price_raw: i64) -> Result<i64, &'static str> {
    let difference = i128::from(display_price_raw)
        .checked_sub(i128::from(reference_price_raw))
        .ok_or("changePpm")?;
    let numerator = difference.checked_mul(PPM_SCALE).ok_or("changePpm")?;
    let denominator = i128::from(reference_price_raw);
    let twice_denominator = denominator.checked_mul(2).ok_or("changePpm")?;
    let adjusted = numerator
        .checked_mul(2)
        .and_then(|value| value.checked_add(denominator))
        .ok_or("changePpm")?;
    let quotient = adjusted.checked_div(twice_denominator).ok_or("changePpm")?;
    let remainder = adjusted.checked_rem(twice_denominator).ok_or("changePpm")?;
    let floored = if remainder < 0 {
        quotient.checked_sub(1).ok_or("changePpm")?
    } else {
        quotient
    };
    i64::try_from(floored).map_err(|_| "changePpm")
}

#[cfg(test)]
mod tests {
    use super::{project_market_return_presentation, MarketReturnStatusV1};

    #[test]
    fn available_return_keeps_sign_and_ppm_precision() {
        let up = project_market_return_presentation(10_500, Some(10_000), "AVAILABLE").expect("up");
        let down =
            project_market_return_presentation(9_500, Some(10_000), "AVAILABLE").expect("down");
        let flat =
            project_market_return_presentation(10_000, Some(10_000), "AVAILABLE").expect("flat");
        assert_eq!(up.change_ppm(), Some(50_000));
        assert_eq!(down.change_ppm(), Some(-50_000));
        assert_eq!(flat.change_ppm(), Some(0));
        assert_eq!(flat.status(), MarketReturnStatusV1::Available);
    }

    #[test]
    fn rounding_matches_java_math_round_half_plus_floor_semantics() {
        let positive = project_market_return_presentation(2_000_001, Some(2_000_000), "AVAILABLE")
            .expect("positive half");
        let negative = project_market_return_presentation(1_999_999, Some(2_000_000), "AVAILABLE")
            .expect("negative half");
        assert_eq!(positive.change_ppm(), Some(1));
        assert_eq!(negative.change_ppm(), Some(0));
    }

    #[test]
    fn missing_history_is_not_equivalent_to_flat_price() {
        let waiting = project_market_return_presentation(10_000, None, "INSUFFICIENT_HISTORY")
            .expect("waiting");
        let failed = project_market_return_presentation(10_000, None, "HISTORY_UNAVAILABLE")
            .expect("failed");
        assert_eq!(waiting.status(), MarketReturnStatusV1::InsufficientHistory);
        assert_eq!(failed.status(), MarketReturnStatusV1::HistoryUnavailable);
        assert_eq!(waiting.change_ppm(), None);
        assert_eq!(failed.change_ppm(), None);
    }

    #[test]
    fn invalid_status_and_reference_combinations_fail_closed() {
        assert_eq!(
            project_market_return_presentation(0, None, "HISTORY_UNAVAILABLE"),
            Err("displayPriceRaw")
        );
        assert_eq!(
            project_market_return_presentation(1, None, "OTHER"),
            Err("status")
        );
        assert_eq!(
            project_market_return_presentation(1, None, "AVAILABLE"),
            Err("referencePriceRaw")
        );
        assert_eq!(
            project_market_return_presentation(1, Some(1), "INSUFFICIENT_HISTORY"),
            Err("referencePriceRaw")
        );
    }
}
