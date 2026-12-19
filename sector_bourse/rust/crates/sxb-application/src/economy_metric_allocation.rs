//! 市场级财务证据到行业级证据的保守分摊器。
//!
//! 职责：把可选市场总量确定性分摊到缺失或无效行业值，保留已有正行业值并按顺序分配余数。
//! 边界：只处理不可变数值列表，不读取经济观察、游戏 API、账户或持久化状态。

/// 行业指标分摊失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum EconomyMetricAllocationErrorV1 {
    /// 已有正行业值求和或余数运算溢出。
    ArithmeticOverflow,
}

impl EconomyMetricAllocationErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        "SXB-ECONOMY-ALLOCATION-OVERFLOW"
    }
}

/// 将市场总量分摊到缺少有效行业拆分的条目。
pub fn allocate_economy_metric(
    market_total: Option<i64>,
    industry_values: &[Option<i64>],
) -> Result<Vec<Option<i64>>, EconomyMetricAllocationErrorV1> {
    let mut copied = industry_values.to_vec();
    let has_positive = copied.iter().flatten().any(|value| *value > 0);
    let Some(total) = market_total else {
        return Ok(copied);
    };
    if total <= 0 || copied.is_empty() {
        return Ok(copied);
    }

    let mut known_positive_total = 0_i64;
    let mut targets = Vec::new();
    for (index, value) in copied.iter().enumerate() {
        if let Some(positive) = value.filter(|value| *value > 0) {
            known_positive_total = known_positive_total
                .checked_add(positive)
                .ok_or(EconomyMetricAllocationErrorV1::ArithmeticOverflow)?;
        } else if value.is_none() || !has_positive {
            targets.push(index);
        }
    }
    let remaining = total
        .checked_sub(known_positive_total)
        .ok_or(EconomyMetricAllocationErrorV1::ArithmeticOverflow)?;
    if targets.is_empty() || remaining <= 0 {
        return Ok(copied);
    }

    let target_count = i64::try_from(targets.len())
        .map_err(|_| EconomyMetricAllocationErrorV1::ArithmeticOverflow)?;
    let base = remaining
        .checked_div(target_count)
        .ok_or(EconomyMetricAllocationErrorV1::ArithmeticOverflow)?;
    let remainder = remaining
        .checked_rem(target_count)
        .ok_or(EconomyMetricAllocationErrorV1::ArithmeticOverflow)?;
    for (offset, index) in targets.into_iter().enumerate() {
        let offset_i64 = i64::try_from(offset)
            .map_err(|_| EconomyMetricAllocationErrorV1::ArithmeticOverflow)?;
        let value = base
            .checked_add(i64::from(offset_i64 < remainder))
            .ok_or(EconomyMetricAllocationErrorV1::ArithmeticOverflow)?;
        if value > 0 {
            copied[index] = Some(value);
        }
    }
    Ok(copied)
}

#[cfg(test)]
mod tests {
    use super::{allocate_economy_metric, EconomyMetricAllocationErrorV1};

    #[test]
    fn all_zero_or_missing_values_fill_with_stable_remainder() {
        assert_eq!(
            allocate_economy_metric(Some(10), &[Some(0), Some(0), Some(0)]),
            Ok(vec![Some(4), Some(3), Some(3)])
        );
    }

    #[test]
    fn positive_values_are_preserved_and_only_missing_entries_receive_remaining_total() {
        assert_eq!(
            allocate_economy_metric(Some(1_000), &[Some(300), None, Some(0), None]),
            Ok(vec![Some(300), Some(350), Some(0), Some(350)])
        );
    }

    #[test]
    fn absent_or_insufficient_total_does_not_change_evidence() {
        let source = vec![None, Some(0), Some(20)];
        assert_eq!(allocate_economy_metric(None, &source), Ok(source.clone()));
        assert_eq!(allocate_economy_metric(Some(10), &source), Ok(source));
    }

    #[test]
    fn overflowing_known_positive_total_fails_closed() {
        assert_eq!(
            allocate_economy_metric(Some(i64::MAX), &[Some(i64::MAX), Some(i64::MAX), None]),
            Err(EconomyMetricAllocationErrorV1::ArithmeticOverflow)
        );
    }
}
