//! 已提交账户、持仓批次和市场事实到股票风险结果的只读投影。
//!
//! 职责：按标的汇总已提交持仓数量、从市场事实推导风险标记、构造闭合风险输入并调用共享风险计算器。
//! 边界：只消费显式不可变事实，不读取游戏、UI、账本或持久化状态，也不修改任何账户或市场。

use std::collections::BTreeMap;

use sxb_market::{InstrumentAvailability, InstrumentStatus};
use sxb_risk::{
    StockRiskCalculator, StockRiskError, StockRiskInputV1, StockRiskMarkV1, StockRiskPolicyV1,
    StockRiskPositionV1, StockRiskReasonCodeV1, StockRiskResultV1,
};
use sxb_types::{Money, Price};

/// 一条已提交持仓批次的只读数量事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommittedStockRiskLotV1 {
    /// 稳定标的身份。
    pub instrument_id: String,
    /// 带符号持仓单位数。
    pub signed_units: i64,
}

/// 一条已提交市场状态的风险标记事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommittedStockRiskMarketV1 {
    /// 稳定标的身份。
    pub instrument_id: String,
    /// 已提交生命周期状态。
    pub status: InstrumentStatus,
    /// 已提交当前执行可用性。
    pub availability: InstrumentAvailability,
    /// 市场快照买价；仅在活跃可交易时作为风险退出标记。
    pub bid: Price,
    /// 市场快照 tick，即使不可交易也参与评估时点汇总。
    pub tick: i64,
    /// 市场快照证据哈希。
    pub snapshot_hash: String,
}

/// 从已提交事实评估一份封闭股票风险结果。
///
/// 持仓数量按批次的输入顺序做受检累加，任一累加溢出会返回显式 `OVERFLOW` 不可用结果，绝不发布
/// 部分快照。市场输入必须由调用方保证标的唯一；协议层在进入本函数前拒绝重复市场身份。
pub fn evaluate_committed_stock_risk(
    account_id: &str,
    cash_free: Money,
    order_reserved: Money,
    lots: &[CommittedStockRiskLotV1],
    markets: &[CommittedStockRiskMarketV1],
    policy: StockRiskPolicyV1,
) -> Result<StockRiskResultV1, StockRiskError> {
    let mut quantities = BTreeMap::<&str, i64>::new();
    for lot in lots {
        let quantity = quantities.entry(lot.instrument_id.as_str()).or_insert(0);
        let Some(next) = quantity.checked_add(lot.signed_units) else {
            return Ok(StockRiskResultV1::Unavailable(
                StockRiskReasonCodeV1::Overflow,
            ));
        };
        *quantity = next;
    }

    let markets_by_instrument = markets
        .iter()
        .map(|market| (market.instrument_id.as_str(), market))
        .collect::<BTreeMap<_, _>>();
    let mut positions = Vec::with_capacity(quantities.len());
    let mut as_of_tick = 0_i64;
    for (instrument_id, signed_units) in quantities {
        let market = markets_by_instrument.get(instrument_id).copied();
        let mark = match market {
            Some(market)
                if market.status == InstrumentStatus::Active
                    && market.availability == InstrumentAvailability::Tradable =>
            {
                StockRiskMarkV1::available(market.bid, market.tick, market.snapshot_hash.clone())?
            }
            Some(_) | None => StockRiskMarkV1::missing(),
        };
        if let Some(market) = market {
            as_of_tick = as_of_tick.max(market.tick);
        }
        positions.push(StockRiskPositionV1::new(
            instrument_id.to_owned(),
            signed_units,
            mark,
        )?);
    }

    let input = StockRiskInputV1::new(
        account_id.to_owned(),
        policy,
        as_of_tick,
        cash_free,
        order_reserved,
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        positions,
    )?;
    Ok(StockRiskCalculator.evaluate(&input))
}

#[cfg(test)]
mod tests {
    use super::{
        evaluate_committed_stock_risk, CommittedStockRiskLotV1, CommittedStockRiskMarketV1,
    };
    use sxb_market::{InstrumentAvailability, InstrumentStatus};
    use sxb_risk::{
        StockRiskPolicyV1, StockRiskReasonCodeV1, StockRiskResultV1, StockRiskStatusV1,
    };
    use sxb_types::{Money, Price};

    const HASH: &str = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    #[test]
    fn empty_positions_keep_cash_available_without_exposure() {
        let result = evaluate(
            Money::from_minor_units(1_000),
            Money::from_minor_units(100),
            Vec::new(),
            Vec::new(),
        )
        .expect("risk projection");
        let snapshot = result.snapshot().expect("available snapshot");
        assert_eq!(snapshot.status(), StockRiskStatusV1::NoExposure);
        assert_eq!(snapshot.cash().minor_units(), 1_100);
        assert_eq!(snapshot.available_margin().minor_units(), 1_000);
        assert_eq!(snapshot.as_of_tick(), 0);
        assert!(snapshot.positions().is_empty());
    }

    #[test]
    fn aggregates_lots_and_applies_available_market_mark() {
        let lots = vec![lot("equity:a", 2), lot("equity:a", 3), lot("equity:b", -1)];
        let markets = vec![
            market(
                "equity:a",
                InstrumentStatus::Active,
                InstrumentAvailability::Tradable,
                10,
                5,
            ),
            market(
                "equity:b",
                InstrumentStatus::Active,
                InstrumentAvailability::Tradable,
                10,
                7,
            ),
        ];
        let result = evaluate(
            Money::from_minor_units(10_000),
            Money::zero(),
            lots,
            markets,
        )
        .expect("risk projection");
        let snapshot = result.snapshot().expect("available snapshot");
        assert_eq!(snapshot.as_of_tick(), 7);
        assert_eq!(snapshot.positions().len(), 2);
        assert_eq!(snapshot.positions()[0].instrument_id(), "equity:a");
        assert_eq!(snapshot.positions()[0].signed_units(), 5);
        assert_eq!(snapshot.positions()[1].signed_units(), -1);
    }

    #[test]
    fn missing_or_non_tradable_market_returns_explicit_unavailable() {
        for market in [
            None,
            Some(market(
                "equity:a",
                InstrumentStatus::Suspended,
                InstrumentAvailability::Tradable,
                10,
                6,
            )),
            Some(market(
                "equity:a",
                InstrumentStatus::Active,
                InstrumentAvailability::Closed,
                10,
                6,
            )),
        ] {
            let result = evaluate(
                Money::from_minor_units(1_000),
                Money::zero(),
                vec![lot("equity:a", 1)],
                market.into_iter().collect(),
            )
            .expect("risk projection");
            assert_eq!(
                result,
                StockRiskResultV1::Unavailable(StockRiskReasonCodeV1::MissingMark)
            );
        }
    }

    #[test]
    fn quantity_overflow_returns_structured_unavailable_without_partial_snapshot() {
        let result = evaluate(
            Money::from_minor_units(1_000),
            Money::zero(),
            vec![lot("equity:a", i64::MAX), lot("equity:a", 1)],
            Vec::new(),
        )
        .expect("risk projection");
        assert_eq!(
            result,
            StockRiskResultV1::Unavailable(StockRiskReasonCodeV1::Overflow)
        );
    }

    fn evaluate(
        cash_free: Money,
        order_reserved: Money,
        lots: Vec<CommittedStockRiskLotV1>,
        markets: Vec<CommittedStockRiskMarketV1>,
    ) -> Result<StockRiskResultV1, sxb_risk::StockRiskError> {
        evaluate_committed_stock_risk(
            "account-a",
            cash_free,
            order_reserved,
            &lots,
            &markets,
            StockRiskPolicyV1::current_retail_default().expect("default policy"),
        )
    }

    fn lot(instrument_id: &str, signed_units: i64) -> CommittedStockRiskLotV1 {
        CommittedStockRiskLotV1 {
            instrument_id: instrument_id.to_owned(),
            signed_units,
        }
    }

    fn market(
        instrument_id: &str,
        status: InstrumentStatus,
        availability: InstrumentAvailability,
        bid_raw: i64,
        tick: i64,
    ) -> CommittedStockRiskMarketV1 {
        CommittedStockRiskMarketV1 {
            instrument_id: instrument_id.to_owned(),
            status,
            availability,
            bid: Price::from_raw(bid_raw).expect("price"),
            tick,
            snapshot_hash: HASH.to_owned(),
        }
    }
}
