//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident/tests/roundtrip.rs
//! Crate：sxb-incident
//!
//! 职责：
//!   验证完整/省略可选 section 的包往返、确定性编码、动作环淘汰计数和离线校验报告。
//!
//! 边界与不变量：
//!   测试只使用内存中的合成诊断数据，不接触文件、正式存档或生产路径。
//!
//! 失败语义：
//!   编解码或断言失败直接使测试返回错误，不吞掉任何损坏或计数偏差。
//!
//! 最近修改：2026-12-19 21:14:57 +08:00
//! SXB-RUST-FILE-HEADER:END

mod common;

use common::{minimal_package, sample_package, TestResult};
use sxb_incident::{
    validate_offline, IncidentPackage, SectionId, INCIDENT_SCHEMA_VERSION, WIRE_FORMAT_VERSION,
};

#[test]
fn complete_package_roundtrips_and_offline_validator_reports_contract() -> TestResult {
    let package = sample_package()?;
    let encoded = package.encode()?;
    let decoded = IncidentPackage::decode(&encoded)?;
    assert_eq!(decoded, package);
    assert_eq!(decoded.encode()?, encoded);
    assert_eq!(decoded.schema_version(), INCIDENT_SCHEMA_VERSION);
    assert_eq!(decoded.wire_format_version(), WIRE_FORMAT_VERSION);

    let report = validate_offline(&encoded)?;
    assert_eq!(report.schema_version(), INCIDENT_SCHEMA_VERSION);
    assert_eq!(report.wire_format_version(), WIRE_FORMAT_VERSION);
    assert_eq!(report.package_bytes(), u64::try_from(encoded.len())?);
    assert_eq!(report.checksum_sha256().to_hex().len(), 64);
    assert_eq!(
        report.present_sections(),
        &[
            SectionId::Environment,
            SectionId::Config,
            SectionId::Ui,
            SectionId::RecentActions,
            SectionId::Failure,
        ]
    );
    assert_eq!(report.action_count(), 3);
    assert_eq!(report.discarded_action_count(), 2);
    assert_eq!(report.incident_occurrence_count(), 4);
    Ok(())
}

#[test]
fn optional_sections_can_be_omitted() -> TestResult {
    let package = minimal_package()?;
    assert!(package.config().is_none());
    assert!(package.ui().is_none());
    let encoded = package.encode()?;
    let decoded = IncidentPackage::decode(&encoded)?;
    assert_eq!(decoded, package);
    let report = validate_offline(&encoded)?;
    assert_eq!(
        report.present_sections(),
        &[
            SectionId::Environment,
            SectionId::RecentActions,
            SectionId::Failure,
        ]
    );
    assert_eq!(report.action_count(), 3);
    assert_eq!(report.discarded_action_count(), 2);
    Ok(())
}

#[test]
fn encoding_is_deterministic_across_repeated_roundtrips() -> TestResult {
    let first = sample_package()?.encode()?;
    let second = IncidentPackage::decode(&first)?.encode()?;
    let third = IncidentPackage::decode(&second)?.encode()?;
    assert_eq!(first, second);
    assert_eq!(second, third);
    Ok(())
}

#[test]
fn action_ring_retains_latest_window_and_discard_count() -> TestResult {
    let package = sample_package()?;
    let ring = package.recent_actions();
    assert_eq!(ring.capacity(), 3);
    assert_eq!(ring.len(), 3);
    assert_eq!(ring.discarded_count(), 2);
    let sequences: Vec<u64> = ring
        .actions()
        .iter()
        .map(|action| action.sequence)
        .collect();
    assert_eq!(sequences, vec![3, 4, 5]);
    Ok(())
}
