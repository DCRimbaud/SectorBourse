//! 公开信号来源压力的共享定点计算。
//!
//! 职责：用同一半远离零舍入规则把原始压力与来源贡献权重缩放到有效压力。
//! 边界：只处理已由调用方校验的定点整数；溢出返回 `None`，不夹紧、不回退。

const RATE_PPM_DENOMINATOR: i128 = 1_000_000;
const RATE_PPM_HALF_DENOMINATOR: i128 = 500_000;

pub(crate) fn scale_signed_by_ppm(value: i64, source_weight_ppm: i64) -> Option<i64> {
    let negative = value < 0;
    let magnitude = i128::from(value).abs();
    let product = magnitude.checked_mul(i128::from(source_weight_ppm))?;
    let scaled = product
        .checked_add(RATE_PPM_HALF_DENOMINATOR)?
        .checked_div(RATE_PPM_DENOMINATOR)?;
    let signed = if negative {
        scaled.checked_neg()?
    } else {
        scaled
    };
    i64::try_from(signed).ok()
}

/// 用共享半远离零规则计算公开信号的有效加权压力（bps 原始单位）。
pub fn effective_pressure_delta_bps(
    pressure_delta_bps: i64,
    source_weight_ppm: i64,
) -> Option<i64> {
    scale_signed_by_ppm(pressure_delta_bps, source_weight_ppm)
}

#[cfg(test)]
mod tests {
    use super::effective_pressure_delta_bps;

    #[test]
    fn rounds_positive_and_negative_half_away_from_zero() {
        assert_eq!(effective_pressure_delta_bps(3, 500_000), Some(2));
        assert_eq!(effective_pressure_delta_bps(-3, 500_000), Some(-2));
        assert_eq!(
            effective_pressure_delta_bps(-3_000_000, 800_000),
            Some(-2_400_000)
        );
    }
}
