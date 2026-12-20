//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident/tests/fault_injection.rs
//! Crate：sxb-incident
//!
//! 职责：
//!   注入高频诊断洪峰、ring 顺序失败、超长/控制字符和重复时间回退，验证诊断失败不截断业务值。
//!
//! 边界与不变量：
//!   模拟的业务状态只存在于测试局部变量，诊断 ring 不持有或修改它；丢弃计数必须准确。
//!
//! 失败语义：
//!   构造失败、ring 失败或重复时间回退后，原对象和业务模拟状态必须逐字段保持不变。
//!
//! 最近修改：2026-12-19 21:14:57 +08:00
//! SXB-RUST-FILE-HEADER:END

#![allow(clippy::arithmetic_side_effects)]

mod common;

use common::{identifier, redacted, sample_package, section_span, TestResult};
use sxb_incident::{
    ActionBoundary, ActionPhase, ActionRecord, BusinessStateEffect, FailureOperation,
    FailureRecoverability, FailureSemantics, FailureSeverity, IncidentCodecError, RecentActionRing,
    RedactedText, RetrySemantics, SectionId, MAX_TEXT_BYTES,
};

#[derive(Clone, Debug, Eq, PartialEq)]
struct BusinessState {
    cash_minor_units: i64,
    open_order_ids: Vec<u64>,
}

fn action(sequence: u64, summary: RedactedText) -> TestResult<ActionRecord> {
    Ok(ActionRecord {
        sequence,
        at_unix_millis: 1_700_000_000_000_u64.saturating_add(sequence),
        boundary: ActionBoundary::Diagnostics,
        action: identifier("diag.record")?,
        phase: ActionPhase::Completed,
        operation_id: identifier("op.diagnostic")?,
        attempt_id: u32::try_from(sequence % 32)?,
        outcome_code: Some(identifier("OK")?),
        summary,
    })
}

#[test]
fn diagnostic_flood_is_bounded_counted_and_leaf_business_state_unchanged() -> TestResult {
    let business = BusinessState {
        cash_minor_units: 9_876_543_210,
        open_order_ids: vec![11, 22, 33, 44],
    };
    let business_before = business.clone();

    let mut ring = RecentActionRing::new(16)?;
    let summary = redacted("bounded high-frequency diagnostic")?;
    for sequence in 1_u64..=10_000_u64 {
        ring.push(action(sequence, summary.clone())?)?;
    }

    assert_eq!(ring.len(), 16);
    assert_eq!(ring.discarded_count(), 10_000 - 16);
    assert_eq!(
        ring.actions().first().map(|item| item.sequence),
        Some(9_985)
    );
    assert_eq!(
        ring.actions().last().map(|item| item.sequence),
        Some(10_000)
    );
    assert_eq!(business, business_before);
    assert_eq!(business.cash_minor_units, 9_876_543_210);
    assert_eq!(business.open_order_ids, vec![11, 22, 33, 44]);
    Ok(())
}

#[test]
fn failed_ring_push_does_not_mutate_window_or_discard_count() -> TestResult {
    let mut ring = RecentActionRing::new(2)?;
    let summary = redacted("bounded diagnostic")?;
    ring.push(action(1, summary.clone())?)?;
    ring.push(action(2, summary.clone())?)?;
    let before = ring.clone();

    assert_eq!(
        ring.push(action(2, summary)?),
        Err(IncidentCodecError::ActionSequenceNotIncreasing {
            previous: 2,
            current: 2,
        })
    );
    assert_eq!(ring, before);
    assert_eq!(ring.discarded_count(), 0);
    Ok(())
}

#[test]
fn oversized_and_control_diagnostic_text_is_rejected_without_truncation() -> TestResult {
    let oversized = "x".repeat(MAX_TEXT_BYTES + 1);
    let original = oversized.clone();
    assert!(matches!(
        RedactedText::from_untrusted(&oversized),
        Err(IncidentCodecError::FieldTooLong {
            length,
            maximum,
            ..
        }) if length == MAX_TEXT_BYTES + 1 && maximum == MAX_TEXT_BYTES
    ));
    assert_eq!(oversized, original);

    assert_eq!(
        RedactedText::from_untrusted("bad\nvalue"),
        Err(IncidentCodecError::ControlCharacter { field: "text" })
    );
    Ok(())
}

#[test]
fn repeated_incident_updates_first_last_and_count_atomically() -> TestResult {
    let mut failure = FailureSemantics::new(
        identifier("INC-FAULT-1")?,
        identifier("SXB-FAULT-INJECT")?,
        identifier("sxb.error.fault")?,
        FailureSeverity::Error,
        FailureRecoverability::Recoverable,
        BusinessStateEffect::Unchanged,
        FailureOperation {
            operation_id: identifier("operation-1")?,
            attempt_id: 1,
        },
        RetrySemantics {
            retryable: true,
            idempotent_replay: true,
            same_operation_id_required: true,
        },
        1_000,
        1_000,
        1,
        redacted("injected diagnostic failure")?,
    )?;
    failure.observe_repetition(1_250)?;
    assert_eq!(failure.first_seen_unix_millis, 1_000);
    assert_eq!(failure.last_seen_unix_millis, 1_250);
    assert_eq!(failure.occurrence_count, 2);

    let before_regression = failure.clone();
    assert_eq!(
        failure.observe_repetition(1_100),
        Err(IncidentCodecError::RepetitionTimeRegression {
            previous: 1_250,
            current: 1_100,
        })
    );
    assert_eq!(failure, before_regression);

    failure.occurrence_count = u64::MAX;
    let before_overflow = failure.clone();
    assert_eq!(
        failure.observe_repetition(1_300),
        Err(IncidentCodecError::CounterOverflow)
    );
    assert_eq!(failure, before_overflow);
    Ok(())
}

#[test]
fn inconsistent_ring_discard_state_is_rejected() -> TestResult {
    let mut encoded = sample_package()?.encode()?;
    let history = section_span(&encoded, SectionId::RecentActions)?;
    // capacity=4、discarded=2 但仅保留 3 条，破坏“发生淘汰后必满容量”的 ring 不变量。
    common::write_bytes(&mut encoded, history.body_offset, &4_u32.to_be_bytes())?;
    common::refresh_checksum(&mut encoded)?;
    assert_eq!(
        sxb_incident::IncidentPackage::decode(&encoded),
        Err(IncidentCodecError::RingDiscardStateInvalid)
    );
    Ok(())
}

#[test]
fn oversized_ring_declaration_is_rejected_before_allocation() -> TestResult {
    let mut encoded = sample_package()?.encode()?;
    let history = section_span(&encoded, SectionId::RecentActions)?;
    common::write_bytes(&mut encoded, history.body_offset, &u32::MAX.to_be_bytes())?;
    common::write_bytes(
        &mut encoded,
        history.body_offset + 12,
        &u32::MAX.to_be_bytes(),
    )?;
    common::refresh_checksum(&mut encoded)?;
    assert_eq!(
        sxb_incident::IncidentPackage::decode(&encoded),
        Err(IncidentCodecError::RingCapacityInvalid { capacity: u32::MAX })
    );
    Ok(())
}
