//! 验证借券池 canonical snapshot 的供应闭包、合同快照和篡改拒绝。

use sxb_risk::{StockBorrowPoolSnapshotV1, StockBorrowPoolV1};
use sxb_types::{Quantity, RateBps};

#[test]
fn pool_snapshot_round_trips_with_reservations_and_contracts(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut pool = StockBorrowPoolV1::new(
        "pool-a".to_owned(),
        "equity:aaa".to_owned(),
        Quantity::from_units(10)?,
        RateBps::from_minor_units(50)?,
    )?;
    pool.reserve("request-release".to_owned(), Quantity::from_units(2)?, 1)?;
    pool.release("release-a".to_owned(), "request-release".to_owned())?;
    pool.reserve("request-commit".to_owned(), Quantity::from_units(3)?, 2)?;
    pool.commit(
        "request-commit".to_owned(),
        "borrow-a".to_owned(),
        "acct-a".to_owned(),
        2,
        4,
    )?;
    pool.close_borrowed(
        "borrow-a".to_owned(),
        "close-a".to_owned(),
        Quantity::from_units(1)?,
        5,
    )?;

    let snapshot = StockBorrowPoolSnapshotV1::new(pool.clone())?;
    let encoded = snapshot.canonical_json().to_owned();
    let restored = StockBorrowPoolSnapshotV1::decode(&encoded)?;
    assert_eq!(restored.pool(), &pool);
    assert_eq!(restored.state_hash(), snapshot.state_hash());

    let tampered_hash = encoded.replacen("\"stateHash\":\"", "\"stateHash\":\"0", 1);
    assert!(StockBorrowPoolSnapshotV1::decode(&tampered_hash).is_err());

    let unknown_field = encoded.replacen(
        "\"schemaVersion\":1",
        "\"schemaVersion\":1,\"unknown\":0",
        1,
    );
    assert!(StockBorrowPoolSnapshotV1::decode(&unknown_field).is_err());
    Ok(())
}
