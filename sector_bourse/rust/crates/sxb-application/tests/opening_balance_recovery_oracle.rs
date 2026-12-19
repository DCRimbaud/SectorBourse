//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/opening_balance_recovery_oracle.rs
//! Crate：sxb-application
//!
//! 职责：
//!   校验期初余额认领的恢复、冲突、并发和重启 oracle fixture 保持完整。
//!
//! 边界与不变量：
//!   只读取离线冻结向量，不执行旧权威算法，也不改变 live runtime 或存档路径。
//!
//! 已知风险：
//!   后续 WP2 Rust 导入器或恢复 owner 必须以该 fixture 对照结果，不能静默删改场景。
//!
//! 最近修改：2026-12-19 16:20:47 +08:00
//! SXB-RUST-FILE-HEADER:END
use serde_json::Value;

const ORACLE: &str =
    include_str!("../../../fixtures/ledger/opening-balance-recovery-oracle-v1.json");

const REQUIRED_SCENARIOS: [&str; 12] = [
    "reobservation-conflict-preserves-frozen-evidence",
    "positive-opening-posts-once-and-replays",
    "changed-payload-for-same-claim-key-conflicts-before-ledger",
    "zero-opening-freezes-applied-intent-without-ledger-cash",
    "unexpected-deterministic-ledger-payload-conflicts",
    "abandoned-intent-cannot-authorize-ledger-work",
    "initial-intent-save-failure-leaves-ledger-untouched",
    "applied-intent-save-failure-recovers-same-frozen-request",
    "claim-store-save-failure-recovers-from-durable-intent",
    "applied-claim-projection-loss-repairs-from-applied-intent",
    "concurrent-duplicate-claims-commit-once",
    "fresh-service-restart-replays-same-durable-intent",
];

#[test]
fn recovery_oracle_freezes_all_historical_scenarios() -> Result<(), Box<dyn std::error::Error>> {
    let root: Value = serde_json::from_str(ORACLE)?;
    assert_eq!(integer(&root, "schemaVersion")?, 1);
    let scenarios = root
        .get("scenarios")
        .and_then(Value::as_array)
        .ok_or("missing scenarios")?;
    assert_eq!(scenarios.len(), REQUIRED_SCENARIOS.len());
    for scenario_id in REQUIRED_SCENARIOS {
        let scenario = scenario(&root, scenario_id)?;
        text(scenario, "id")?;
        scenario
            .get("expected")
            .and_then(Value::as_object)
            .ok_or("missing expected")?;
    }
    Ok(())
}

#[test]
fn recovery_oracle_retains_crash_and_concurrency_expectations(
) -> Result<(), Box<dyn std::error::Error>> {
    let root: Value = serde_json::from_str(ORACLE)?;
    let applied_save = expected(
        &root,
        "applied-intent-save-failure-recovers-same-frozen-request",
    )?;
    assert_eq!(text(applied_save, "crashStatus")?, "RECOVERY_REQUIRED");
    assert_eq!(integer(applied_save, "crashLedgerTransactions")?, 1);
    assert_eq!(text(applied_save, "recoveryStatus")?, "REPLAYED");
    assert_eq!(integer(applied_save, "recoveredLedgerTransactions")?, 1);

    let claim_save = expected(
        &root,
        "claim-store-save-failure-recovers-from-durable-intent",
    )?;
    assert_eq!(text(claim_save, "recoveryStatus")?, "RECOVERED");
    assert_eq!(integer(claim_save, "cashFreeCredits")?, 75);

    let concurrent = expected(&root, "concurrent-duplicate-claims-commit-once")?;
    assert_eq!(integer(concurrent, "postedCount")?, 1);
    assert_eq!(integer(concurrent, "replayedCount")?, 7);
    assert_eq!(integer(concurrent, "ledgerTransactions")?, 1);
    Ok(())
}

fn scenario<'a>(root: &'a Value, scenario_id: &str) -> Result<&'a Value, String> {
    root.get("scenarios")
        .and_then(Value::as_array)
        .and_then(|values| {
            values
                .iter()
                .find(|value| value.get("id").and_then(Value::as_str) == Some(scenario_id))
        })
        .ok_or_else(|| format!("missing scenario {scenario_id}"))
}

fn expected<'a>(root: &'a Value, scenario_id: &str) -> Result<&'a Value, String> {
    scenario(root, scenario_id)?
        .get("expected")
        .ok_or_else(|| format!("missing expected block for {scenario_id}"))
}

fn text<'a>(value: &'a Value, key: &str) -> Result<&'a str, String> {
    value
        .get(key)
        .and_then(Value::as_str)
        .ok_or_else(|| format!("missing string {key}"))
}

fn integer(value: &Value, key: &str) -> Result<i64, String> {
    value
        .get(key)
        .and_then(Value::as_i64)
        .ok_or_else(|| format!("missing integer {key}"))
}
