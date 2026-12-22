//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-codec-fuzz/tests/legacy_codec_decisions.rs
//! Crate：sxb-codec-fuzz
//!
//! 职责：
//!   固定 WP7-4 两项 legacy codec 风险的正式保留口径与可复现边界证据。
//!
//! 边界与不变量：
//!   旧 v1 现金流载荷哈希保持冻结，不改变 Java 夹具哈希；兼容入口只做确定性规范化，
//!   规范化输出必须通过当前严格组合编解码器，并拒绝非规范文本。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

type TestResult<T = ()> = Result<T, Box<dyn std::error::Error>>;

const STORE_JSON: &str =
    include_str!("../../../fixtures/settlement/termination-store-snapshot-v1.json");
const FILL_SNAPSHOT_JSON: &str =
    include_str!("../../../fixtures/fill/runtime-fill-snapshot-v1.json");

#[test]
fn legacy_v1_cashflow_payload_hash_stays_frozen_in_canonical_store() -> TestResult {
    let source = STORE_JSON.trim_end_matches(['\r', '\n']);
    let snapshot = sxb_settlement::decode_termination_store_snapshot(source)?;
    let cashflows = snapshot.cashflows();
    if cashflows.is_empty() {
        return Err("termination store fixture contains no cashflow".into());
    }
    for cashflow in cashflows {
        if cashflow.cashflow_payload_hash().len() != 64 {
            return Err("legacy v1 cashflow payload hash is not a SHA-256 hex digest".into());
        }
    }
    if sxb_settlement::encode_termination_store_snapshot(&snapshot)? != source {
        return Err("canonical termination store roundtrip changed bytes".into());
    }
    let changed_hash = source.replacen(cashflows[0].cashflow_payload_hash(), &"0".repeat(64), 1);
    if changed_hash == source {
        return Err("cashflow hash field was not found in the store fixture".into());
    }
    if sxb_settlement::decode_termination_store_snapshot(&changed_hash).is_ok() {
        return Err("termination store accepted a mismatched cashflow payload hash".into());
    }
    Ok(())
}

#[test]
fn legacy_fill_market_part_normalizes_only_from_canonical_single_snapshot() -> TestResult {
    let source = FILL_SNAPSHOT_JSON.trim_end_matches(['\r', '\n']);
    let portfolio = sxb_application::decode_runtime_fill_market_part(source)?;
    let canonical = sxb_application::encode_runtime_fill_market_part(&portfolio)?;
    let normalized = sxb_application::decode_runtime_fill_portfolio_snapshot(&canonical)?;
    if portfolio.state_hash() != normalized.state_hash() {
        return Err("legacy fill normalization changed the portfolio state hash".into());
    }
    let noncanonical = format!("{source} ");
    if sxb_application::decode_runtime_fill_market_part(&noncanonical).is_ok() {
        return Err("legacy fill compatibility accepted a noncanonical source".into());
    }
    Ok(())
}
