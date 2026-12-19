//! 验证借券合同 canonical snapshot 的往返、状态哈希和严格字段拒绝。

use sxb_risk::{StockBorrowContractSnapshotV1, StockBorrowContractV1};
use sxb_types::{Quantity, RateBps};

fn contract() -> Result<StockBorrowContractV1, Box<dyn std::error::Error>> {
    Ok(StockBorrowContractV1::new(
        "borrow-a".to_owned(),
        "acct-a".to_owned(),
        "equity:aaa".to_owned(),
        "pool-a".to_owned(),
        Quantity::from_units(10)?,
        RateBps::from_minor_units(50)?,
        3,
        5,
    )?)
}

#[test]
fn contract_snapshot_round_trips_and_rejects_tampering() -> Result<(), Box<dyn std::error::Error>> {
    let source = contract()?;
    let snapshot = StockBorrowContractSnapshotV1::new(source.clone())?;
    let encoded = snapshot.canonical_json().to_owned();
    let restored = StockBorrowContractSnapshotV1::decode(&encoded)?;
    assert_eq!(restored.contract(), &source);
    assert_eq!(restored.state_hash(), snapshot.state_hash());

    let tampered_hash = encoded.replacen("\"stateHash\":\"", "\"stateHash\":\"0", 1);
    assert!(StockBorrowContractSnapshotV1::decode(&tampered_hash).is_err());

    let unknown_field = encoded.replacen(
        "\"schemaVersion\":1",
        "\"schemaVersion\":1,\"unknown\":0",
        1,
    );
    assert!(StockBorrowContractSnapshotV1::decode(&unknown_field).is_err());
    Ok(())
}
