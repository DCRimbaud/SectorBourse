//! 验证借券池初始化策略从市场开盘量派生供应和默认日费。

use sxb_risk::StockBorrowPoolPolicyV1;
use sxb_types::Quantity;

#[test]
fn default_policy_builds_a_bounded_empty_pool() -> Result<(), Box<dyn std::error::Error>> {
    let policy = StockBorrowPoolPolicyV1::current_default()?;
    assert_eq!(100_000, policy.supply_ratio().ppm());
    assert_eq!(500_000, policy.daily_fee_rate().minor_units());

    let pool = policy.pool_for(
        "pool-a".to_owned(),
        "equity:aaa".to_owned(),
        Quantity::from_units(1_000)?,
    )?;
    assert_eq!(pool.total_supply_quantity(), Quantity::from_units(100)?);
    assert_eq!(pool.unencumbered_quantity(), Quantity::from_units(100)?);
    assert!(pool.reserved_quantity().units() == 0);
    assert!(pool.borrowed_quantity().units() == 0);

    assert!(policy
        .pool_for(
            "pool-zero".to_owned(),
            "equity:aaa".to_owned(),
            Quantity::from_units(0)?,
        )
        .is_err());
    Ok(())
}
