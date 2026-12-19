//! 交易总监离线训练的多窗口远期收益与最大回撤标签投影。
//!
//! 职责：对严格递增、日间连续的已提交净价序列生成 1..365 日远期标签。
//! 边界：不补缺失日、不读取游戏、存档或模型状态，也不执行运行时训练。

use std::collections::BTreeSet;
use sxb_types::{Price, RatePpm};

/// 支持的最长未来窗口。
pub const MAX_HORIZON_DAYS: u32 = 365;
/// 标准长期关系评估窗口。
pub const STANDARD_HORIZONS: [u32; 13] = [1, 2, 3, 5, 10, 20, 40, 60, 90, 120, 180, 240, 365];

const PPM_DENOMINATOR: i128 = 1_000_000;

/// 标签投影输入不合法或算术越界。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DirectorTrainingLabelErrorV1 {
    /// 标的身份不符合稳定标识符规则。
    InvalidInstrumentId,
    /// 价格点为空、非正、乱序或日 ID 非法。
    InvalidPath,
    /// 窗口为空或超出 `1..=365`。
    InvalidHorizon,
    /// 日 ID、收益或定点运算溢出。
    Overflow,
}

/// 单日已提交净价。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct DirectorTrainingPricePointV1 {
    /// 非负游戏日。
    pub day_id: i64,
    /// 正净价。
    pub clean_mark: Price,
}

/// 一个可重放的远期收益与最大回撤标签。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DirectorTrainingLabelV1 {
    /// 规范化标的身份。
    pub instrument_id: String,
    /// 锚点游戏日。
    pub anchor_day: i64,
    /// 目标游戏日。
    pub target_day: i64,
    /// 正未来窗口天数。
    pub horizon_days: u32,
    /// 锚点净价。
    pub anchor_mark: Price,
    /// 目标日净价。
    pub target_mark: Price,
    /// 锚点到目标日的远期收益。
    pub forward_return_ppm: RatePpm,
    /// 区间最大回撤。
    pub maximum_drawdown_ppm: RatePpm,
}

/// 使用标准窗口投影全部可用标签。
pub fn project_standard_director_training_labels(
    instrument_id: &str,
    points: &[DirectorTrainingPricePointV1],
) -> Result<Vec<DirectorTrainingLabelV1>, DirectorTrainingLabelErrorV1> {
    project_director_training_labels(instrument_id, points, &STANDARD_HORIZONS)
}

/// 使用显式窗口投影全部可用标签。
pub fn project_director_training_labels(
    instrument_id: &str,
    points: &[DirectorTrainingPricePointV1],
    horizons_days: &[u32],
) -> Result<Vec<DirectorTrainingLabelV1>, DirectorTrainingLabelErrorV1> {
    let instrument_id = require_instrument_id(instrument_id)?;
    let path = checked_path(points)?;
    let horizons = checked_horizons(horizons_days)?;
    let maximum_horizon = *horizons
        .last()
        .ok_or(DirectorTrainingLabelErrorV1::InvalidHorizon)?;
    let mut labels = Vec::new();
    for (anchor_index, anchor) in path.iter().enumerate() {
        append_anchor_labels(
            &instrument_id,
            &path,
            anchor_index,
            maximum_horizon,
            &horizons,
            &mut labels,
        )?;
        if anchor.day_id < 0 {
            return Err(DirectorTrainingLabelErrorV1::InvalidPath);
        }
    }
    Ok(labels)
}

fn append_anchor_labels(
    instrument_id: &str,
    path: &[&DirectorTrainingPricePointV1],
    anchor_index: usize,
    maximum_horizon: u32,
    horizons: &BTreeSet<u32>,
    output: &mut Vec<DirectorTrainingLabelV1>,
) -> Result<(), DirectorTrainingLabelErrorV1> {
    let anchor = path[anchor_index];
    let anchor_raw = i128::from(anchor.clean_mark.raw());
    let mut peak_raw = anchor.clean_mark.raw();
    let mut maximum_drawdown = 0_i64;
    for step in 1..=maximum_horizon {
        let target_index = anchor_index
            .checked_add(step as usize)
            .ok_or(DirectorTrainingLabelErrorV1::Overflow)?;
        if target_index >= path.len() {
            break;
        }
        let current = path[target_index];
        let expected_day = anchor
            .day_id
            .checked_add(i64::from(step))
            .ok_or(DirectorTrainingLabelErrorV1::Overflow)?;
        if current.day_id != expected_day {
            break;
        }
        peak_raw = peak_raw.max(current.clean_mark.raw());
        let drawdown_delta = i128::from(peak_raw)
            .checked_sub(i128::from(current.clean_mark.raw()))
            .ok_or(DirectorTrainingLabelErrorV1::Overflow)?;
        let drawdown = mul_div_half_away(drawdown_delta, PPM_DENOMINATOR, i128::from(peak_raw))?;
        maximum_drawdown = maximum_drawdown.max(drawdown);
        if !horizons.contains(&step) {
            continue;
        }
        let current_raw = i128::from(current.clean_mark.raw());
        let return_delta = current_raw
            .checked_sub(anchor_raw)
            .ok_or(DirectorTrainingLabelErrorV1::Overflow)?;
        let return_ppm = mul_div_half_away(return_delta, PPM_DENOMINATOR, anchor_raw)?;
        let forward_return_ppm =
            RatePpm::from_ppm(return_ppm).map_err(|_| DirectorTrainingLabelErrorV1::Overflow)?;
        let maximum_drawdown_ppm = RatePpm::from_unit_interval(maximum_drawdown)
            .map_err(|_| DirectorTrainingLabelErrorV1::Overflow)?;
        output.push(DirectorTrainingLabelV1 {
            instrument_id: instrument_id.to_owned(),
            anchor_day: anchor.day_id,
            target_day: expected_day,
            horizon_days: step,
            anchor_mark: anchor.clean_mark,
            target_mark: current.clean_mark,
            forward_return_ppm,
            maximum_drawdown_ppm,
        });
    }
    Ok(())
}

fn checked_path(
    points: &[DirectorTrainingPricePointV1],
) -> Result<Vec<&DirectorTrainingPricePointV1>, DirectorTrainingLabelErrorV1> {
    let mut result = Vec::with_capacity(points.len());
    let mut previous_day = None;
    for point in points {
        if point.day_id < 0 || previous_day.is_some_and(|day| point.day_id <= day) {
            return Err(DirectorTrainingLabelErrorV1::InvalidPath);
        }
        previous_day = Some(point.day_id);
        result.push(point);
    }
    Ok(result)
}

fn checked_horizons(horizons_days: &[u32]) -> Result<BTreeSet<u32>, DirectorTrainingLabelErrorV1> {
    let mut result = BTreeSet::new();
    for horizon in horizons_days {
        if *horizon == 0 || *horizon > MAX_HORIZON_DAYS {
            return Err(DirectorTrainingLabelErrorV1::InvalidHorizon);
        }
        result.insert(*horizon);
    }
    if result.is_empty() {
        return Err(DirectorTrainingLabelErrorV1::InvalidHorizon);
    }
    Ok(result)
}

fn require_instrument_id(value: &str) -> Result<String, DirectorTrainingLabelErrorV1> {
    let trimmed = value.trim();
    let bytes = trimmed.as_bytes();
    if bytes.is_empty()
        || bytes.len() > 96
        || !bytes[0].is_ascii_alphabetic()
        || !bytes[1..]
            .iter()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'.' | b'_' | b':' | b'-'))
    {
        return Err(DirectorTrainingLabelErrorV1::InvalidInstrumentId);
    }
    Ok(trimmed.to_owned())
}

fn mul_div_half_away(
    left: i128,
    right: i128,
    denominator: i128,
) -> Result<i64, DirectorTrainingLabelErrorV1> {
    if denominator <= 0 {
        return Err(DirectorTrainingLabelErrorV1::Overflow);
    }
    let product = left
        .checked_mul(right)
        .ok_or(DirectorTrainingLabelErrorV1::Overflow)?;
    let negative = product < 0;
    let magnitude = product
        .checked_abs()
        .ok_or(DirectorTrainingLabelErrorV1::Overflow)?;
    let quotient = magnitude
        .checked_div(denominator)
        .ok_or(DirectorTrainingLabelErrorV1::Overflow)?;
    let remainder = magnitude
        .checked_rem(denominator)
        .ok_or(DirectorTrainingLabelErrorV1::Overflow)?;
    let half_denominator = denominator
        .checked_sub(remainder)
        .ok_or(DirectorTrainingLabelErrorV1::Overflow)?;
    let rounded = if remainder >= half_denominator {
        quotient
            .checked_add(1)
            .ok_or(DirectorTrainingLabelErrorV1::Overflow)?
    } else {
        quotient
    };
    let signed = if negative {
        rounded
            .checked_neg()
            .ok_or(DirectorTrainingLabelErrorV1::Overflow)?
    } else {
        rounded
    };
    i64::try_from(signed).map_err(|_| DirectorTrainingLabelErrorV1::Overflow)
}

#[cfg(test)]
mod tests {
    use super::{
        project_director_training_labels, project_standard_director_training_labels,
        DirectorTrainingLabelErrorV1, DirectorTrainingPricePointV1, MAX_HORIZON_DAYS,
    };
    use sxb_types::{Price, RatePpm};

    #[test]
    fn projects_forward_return_and_maximum_drawdown() {
        let path = vec![
            point(10, 100),
            point(11, 120),
            point(12, 90),
            point(13, 110),
        ];
        let labels = project_director_training_labels("equity:a", &path, &[1, 3]).expect("labels");
        let day_three = labels
            .iter()
            .find(|label| label.anchor_day == 10 && label.horizon_days == 3)
            .expect("day three label");
        assert_eq!(
            day_three.forward_return_ppm,
            RatePpm::from_ppm(100_000).expect("rate")
        );
        assert_eq!(
            day_three.maximum_drawdown_ppm,
            RatePpm::from_unit_interval(250_000).expect("rate")
        );
        assert_eq!(
            day_three.target_mark,
            Price::from_raw(1_100_000).expect("price")
        );
    }

    #[test]
    fn day_gap_stops_further_labels_for_affected_anchor() {
        let path = vec![point(10, 100), point(11, 101), point(13, 105)];
        let labels =
            project_director_training_labels("equity:a", &path, &[1, 2, 3]).expect("labels");
        assert_eq!(
            1,
            labels.iter().filter(|label| label.anchor_day == 10).count()
        );
        assert_eq!(
            0,
            labels.iter().filter(|label| label.anchor_day == 11).count()
        );
        assert_eq!(
            0,
            labels.iter().filter(|label| label.anchor_day == 13).count()
        );
    }

    #[test]
    fn supports_three_hundred_sixty_five_day_labels() {
        let path = (0..=i64::from(MAX_HORIZON_DAYS))
            .map(|day| point(day, 100 + day))
            .collect::<Vec<_>>();
        let labels = project_director_training_labels("equity:long", &path, &[MAX_HORIZON_DAYS])
            .expect("labels");
        assert_eq!(1, labels.len());
        assert_eq!(MAX_HORIZON_DAYS, labels[0].horizon_days);
        assert!(labels[0].forward_return_ppm.ppm() > 0);
        assert_eq!(
            RatePpm::from_unit_interval(0).expect("zero rate"),
            labels[0].maximum_drawdown_ppm
        );
    }

    #[test]
    fn rejects_unordered_days_invalid_identity_and_out_of_range_horizons() {
        assert_eq!(
            project_director_training_labels("equity:a", &[point(10, 100), point(10, 101)], &[1],),
            Err(DirectorTrainingLabelErrorV1::InvalidPath)
        );
        assert_eq!(
            project_director_training_labels(
                "equity:a",
                &[point(10, 100)],
                &[MAX_HORIZON_DAYS + 1],
            ),
            Err(DirectorTrainingLabelErrorV1::InvalidHorizon)
        );
        assert_eq!(
            project_standard_director_training_labels("1bad", &[point(10, 100)]),
            Err(DirectorTrainingLabelErrorV1::InvalidInstrumentId)
        );
        assert_eq!(
            project_standard_director_training_labels("  equity:a  ", &[point(10, 100)])
                .expect("labels")
                .len(),
            0
        );
    }

    fn point(day_id: i64, credits: i64) -> DirectorTrainingPricePointV1 {
        DirectorTrainingPricePointV1 {
            day_id,
            clean_mark: Price::from_raw(credits * 10_000).expect("price"),
        }
    }
}
