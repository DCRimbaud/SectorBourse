//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-operation-context/tests/operation_context.rs
//! Crate：sxb-operation-context
//!
//! 职责：
//!   验证操作上下文身份格式、确定性、重试单调性、跨操作隔离、非法输入、canonical 摘要和并发纯函数行为。
//!
//! 边界与不变量：
//!   测试只使用公开值和纯函数，不访问文件、时钟、游戏对象或生产状态；并发测试通过共享不可变值
//!   证明结果不依赖线程调度。
//!
//! 失败语义：
//!   任一非法输入被接受、重试改变 operationId、不同操作复用同一 attemptId 或并发结果不一致时，
//!   测试必须失败。
//!
//! 最近修改：2026-12-22 05:52:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::collections::BTreeSet;
use std::error::Error;
use std::str::FromStr;
use std::sync::Arc;
use std::thread;
use sxb_operation_context::{
    AttemptId, IncidentId, OperationContextErrorCode, OperationContextV1, OperationId, Origin,
    ATTEMPT_ID_PREFIX, INCIDENT_ID_PREFIX, MAX_ATTEMPT_ID_BYTES, MAX_FAILURE_CODE_BYTES,
    MAX_INCIDENT_ID_BYTES, MAX_LOGICAL_KEY_BYTES, MAX_OPERATION_ID_BYTES,
    OPERATION_CONTEXT_CANONICAL_DOMAIN, OPERATION_ID_PREFIX,
};

fn error_code<T>(
    result: Result<T, sxb_operation_context::OperationContextError>,
) -> Option<OperationContextErrorCode> {
    result.err().map(|error| error.code())
}

fn context(
    operation_id: &str,
    origin: Origin,
    incident_id: &str,
) -> Result<OperationContextV1, Box<dyn Error>> {
    Ok(OperationContextV1::new(
        OperationId::parse(operation_id)?,
        origin,
        IncidentId::parse(incident_id)?,
    )?)
}

#[test]
fn origin_table_is_complete_strict_and_round_trips() -> Result<(), Box<dyn Error>> {
    let expected = [
        (Origin::UiClick, "UI_CLICK"),
        (Origin::Tick, "TICK"),
        (Origin::TimeRateChange, "TIME_RATE_CHANGE"),
        (Origin::Save, "SAVE"),
        (Origin::Load, "LOAD"),
        (Origin::Restart, "RESTART"),
        (Origin::MonthlyReport, "MONTHLY_REPORT"),
        (Origin::Observer, "OBSERVER"),
        (Origin::Wallet, "WALLET"),
        (Origin::Dividend, "DIVIDEND"),
        (Origin::Fee, "FEE"),
        (Origin::Settlement, "SETTLEMENT"),
    ];
    assert_eq!(Origin::ALL.len(), expected.len());
    for (origin, code) in expected {
        assert!(Origin::ALL.contains(&origin));
        assert_eq!(origin.as_str(), code);
        assert_eq!(Origin::from_str(code)?, origin);
    }
    assert_eq!(
        error_code(Origin::parse("ui_click")),
        Some(OperationContextErrorCode::InvalidOrigin)
    );
    assert_eq!(
        error_code(Origin::parse("UNKNOWN")),
        Some(OperationContextErrorCode::InvalidOrigin)
    );
    Ok(())
}

#[test]
fn error_code_table_is_stable_and_complete() {
    let expected = [
        (
            OperationContextErrorCode::InvalidOperationId,
            "SXB-OPERATION-CONTEXT-OPERATION-ID",
        ),
        (
            OperationContextErrorCode::InvalidAttemptId,
            "SXB-OPERATION-CONTEXT-ATTEMPT-ID",
        ),
        (
            OperationContextErrorCode::InvalidIncidentId,
            "SXB-OPERATION-CONTEXT-INCIDENT-ID",
        ),
        (
            OperationContextErrorCode::InvalidOrigin,
            "SXB-OPERATION-CONTEXT-ORIGIN",
        ),
        (
            OperationContextErrorCode::InvalidLogicalKey,
            "SXB-OPERATION-CONTEXT-LOGICAL-KEY",
        ),
        (
            OperationContextErrorCode::InvalidFailureCode,
            "SXB-OPERATION-CONTEXT-FAILURE-CODE",
        ),
        (
            OperationContextErrorCode::InvalidAttemptNumber,
            "SXB-OPERATION-CONTEXT-ATTEMPT-NUMBER",
        ),
        (
            OperationContextErrorCode::AttemptNumberOverflow,
            "SXB-OPERATION-CONTEXT-ATTEMPT-OVERFLOW",
        ),
        (
            OperationContextErrorCode::CanonicalEncoding,
            "SXB-OPERATION-CONTEXT-CANONICAL",
        ),
    ];
    assert_eq!(OperationContextErrorCode::ALL.len(), expected.len());
    for (code, text) in expected {
        assert!(OperationContextErrorCode::ALL.contains(&code));
        assert_eq!(code.as_str(), text);
    }
}

#[test]
fn explicit_identifiers_accept_bounded_visible_ascii_only() -> Result<(), Box<dyn Error>> {
    let max_operation = "o".repeat(MAX_OPERATION_ID_BYTES);
    let max_attempt = "a".repeat(MAX_ATTEMPT_ID_BYTES);
    let max_incident = "i".repeat(MAX_INCIDENT_ID_BYTES);
    assert_eq!(
        OperationId::parse(&max_operation)?.as_str().len(),
        MAX_OPERATION_ID_BYTES
    );
    assert_eq!(
        AttemptId::parse(&max_attempt)?.as_str().len(),
        MAX_ATTEMPT_ID_BYTES
    );
    assert_eq!(
        IncidentId::parse(&max_incident)?.as_str().len(),
        MAX_INCIDENT_ID_BYTES
    );

    let invalid = [
        "",
        "has space",
        "line\nbreak",
        "tab\t",
        "snowman-\u{2603}",
        "del-\u{7f}",
    ];
    for value in invalid {
        assert_eq!(
            error_code(OperationId::parse(value)),
            Some(OperationContextErrorCode::InvalidOperationId),
            "OperationId accepted {value:?}"
        );
        assert_eq!(
            error_code(AttemptId::parse(value)),
            Some(OperationContextErrorCode::InvalidAttemptId),
            "AttemptId accepted {value:?}"
        );
        assert_eq!(
            error_code(IncidentId::parse(value)),
            Some(OperationContextErrorCode::InvalidIncidentId),
            "IncidentId accepted {value:?}"
        );
    }

    assert_eq!(
        error_code(OperationId::parse(&"x".repeat(MAX_OPERATION_ID_BYTES + 1))),
        Some(OperationContextErrorCode::InvalidOperationId)
    );
    assert_eq!(
        error_code(AttemptId::parse(&"x".repeat(MAX_ATTEMPT_ID_BYTES + 1))),
        Some(OperationContextErrorCode::InvalidAttemptId)
    );
    assert_eq!(
        error_code(IncidentId::parse(&"x".repeat(MAX_INCIDENT_ID_BYTES + 1))),
        Some(OperationContextErrorCode::InvalidIncidentId)
    );
    Ok(())
}

#[test]
fn deterministic_derivation_has_stable_full_width_formats() -> Result<(), Box<dyn Error>> {
    let operation = OperationId::derive_v1(Origin::UiClick, "campaign-7/order-submit/42")?;
    let same_operation = OperationId::derive_v1(Origin::UiClick, "campaign-7/order-submit/42")?;
    let other_origin = OperationId::derive_v1(Origin::Tick, "campaign-7/order-submit/42")?;
    let other_key = OperationId::derive_v1(Origin::UiClick, "campaign-7/order-submit/43")?;
    assert_eq!(operation, same_operation);
    assert_ne!(operation, other_origin);
    assert_ne!(operation, other_key);
    assert_derived_format(operation.as_str(), OPERATION_ID_PREFIX);

    let attempt = AttemptId::derive_v1(&operation, 2)?;
    let same_attempt = AttemptId::derive_v1(&operation, 2)?;
    let next_attempt = AttemptId::derive_v1(&operation, 3)?;
    assert_eq!(attempt, same_attempt);
    assert_ne!(attempt, next_attempt);
    assert_derived_format(attempt.as_str(), ATTEMPT_ID_PREFIX);

    let incident = IncidentId::derive_v1(&operation, "SXB-LIVE-REQUEST")?;
    let same_incident = IncidentId::derive_v1(&operation, "SXB-LIVE-REQUEST")?;
    let other_failure = IncidentId::derive_v1(&operation, "SXB-LIVE-ORDER")?;
    assert_eq!(incident, same_incident);
    assert_ne!(incident, other_failure);
    assert_derived_format(incident.as_str(), INCIDENT_ID_PREFIX);

    let first_context =
        OperationContextV1::new(operation.clone(), Origin::UiClick, incident.clone())?;
    let repaint_context =
        OperationContextV1::new(operation.clone(), Origin::UiClick, incident.clone())?;
    assert_eq!(first_context, repaint_context);
    assert_eq!(first_context.operation_id(), &operation);
    Ok(())
}

#[test]
fn retry_preserves_operation_and_increments_attempt_monotonically() -> Result<(), Box<dyn Error>> {
    let original = context("op-ui-42", Origin::UiClick, "incident-42")?;
    assert_eq!(original.attempt_number(), 1);
    assert_eq!(
        original.attempt_id(),
        &AttemptId::derive_v1(original.operation_id(), 1)?
    );

    let second = original.retry()?;
    assert_eq!(second.operation_id(), original.operation_id());
    assert_eq!(second.origin(), Origin::UiClick);
    assert_eq!(second.incident_id(), original.incident_id());
    assert_eq!(second.attempt_number(), 2);
    assert_ne!(second.attempt_id(), original.attempt_id());
    assert_eq!(
        second,
        OperationContextV1::for_attempt(
            original.operation_id().clone(),
            original.origin(),
            original.incident_id().clone(),
            2
        )?
    );

    let third = second.retry()?;
    assert_eq!(third.operation_id(), original.operation_id());
    assert_eq!(third.attempt_number(), 3);
    assert!(third.attempt_number() > second.attempt_number());
    assert_eq!(
        third.attempt_id(),
        &AttemptId::derive_v1(original.operation_id(), 3)?
    );
    Ok(())
}

#[test]
fn same_attempt_number_is_isolated_across_operations() -> Result<(), Box<dyn Error>> {
    let first = OperationId::parse("op-a")?;
    let second = OperationId::parse("op-b")?;
    let mut attempts = BTreeSet::new();
    for operation in [&first, &second] {
        for number in 1..=64 {
            let attempt = AttemptId::derive_v1(operation, number)?;
            assert!(
                attempts.insert(attempt),
                "attemptId was reused for {} attempt {number}",
                operation.as_str()
            );
        }
    }
    assert_eq!(attempts.len(), 128);
    Ok(())
}

#[test]
fn zero_attempt_overflow_and_invalid_derivation_inputs_fail_closed() -> Result<(), Box<dyn Error>> {
    let operation = OperationId::parse("op-boundary")?;
    let incident = IncidentId::parse("incident-boundary")?;
    assert_eq!(
        error_code(AttemptId::derive_v1(&operation, 0)),
        Some(OperationContextErrorCode::InvalidAttemptNumber)
    );
    assert_eq!(
        error_code(OperationContextV1::for_attempt(
            operation.clone(),
            Origin::Save,
            incident.clone(),
            0
        )),
        Some(OperationContextErrorCode::InvalidAttemptNumber)
    );

    let terminal = OperationContextV1::for_attempt(
        operation.clone(),
        Origin::Save,
        incident.clone(),
        u32::MAX,
    )?;
    assert_eq!(
        error_code(terminal.retry()),
        Some(OperationContextErrorCode::AttemptNumberOverflow)
    );
    assert_eq!(terminal.attempt_number(), u32::MAX);

    let invalid_values = ["", "has space", "bad\nkey", "非ASCII"];
    for value in invalid_values {
        assert_eq!(
            error_code(OperationId::derive_v1(Origin::UiClick, value)),
            Some(OperationContextErrorCode::InvalidLogicalKey)
        );
        assert_eq!(
            error_code(IncidentId::derive_v1(&operation, value)),
            Some(OperationContextErrorCode::InvalidFailureCode)
        );
    }
    assert_eq!(
        error_code(OperationId::derive_v1(
            Origin::UiClick,
            &"k".repeat(MAX_LOGICAL_KEY_BYTES + 1)
        )),
        Some(OperationContextErrorCode::InvalidLogicalKey)
    );
    assert_eq!(
        error_code(IncidentId::derive_v1(
            &operation,
            &"f".repeat(MAX_FAILURE_CODE_BYTES + 1)
        )),
        Some(OperationContextErrorCode::InvalidFailureCode)
    );
    Ok(())
}

#[test]
fn canonical_bytes_and_digest_are_deterministic_and_field_bound() -> Result<(), Box<dyn Error>> {
    let original = context("op-canonical", Origin::UiClick, "incident-canonical")?;
    let same = context("op-canonical", Origin::UiClick, "incident-canonical")?;
    let changed_origin = context("op-canonical", Origin::Tick, "incident-canonical")?;
    let changed_incident = context("op-canonical", Origin::UiClick, "incident-other")?;

    let bytes = original.canonical_bytes()?;
    let digest = original.canonical_digest_hex()?;
    assert_eq!(bytes, same.canonical_bytes()?);
    assert_eq!(digest, same.canonical_digest_hex()?);
    assert_eq!(digest, original.digest_hex()?);
    assert_eq!(digest.len(), 64);
    assert!(digest
        .bytes()
        .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte)));
    assert!(!bytes.is_empty());
    assert_ne!(digest, changed_origin.canonical_digest_hex()?);
    assert_ne!(digest, changed_incident.canonical_digest_hex()?);
    Ok(())
}

#[test]
fn canonical_identity_and_digest_match_fixed_golden_vector() -> Result<(), Box<dyn Error>> {
    let operation = OperationId::derive_v1(Origin::UiClick, "campaign-7/order-submit/42")?;
    let incident = IncidentId::derive_v1(&operation, "SXB-LIVE-REQUEST")?;
    let context =
        OperationContextV1::for_attempt(operation.clone(), Origin::UiClick, incident.clone(), 2)?;
    assert_eq!(
        operation.as_str(),
        "sxb-op-v1-3cef4a10f15dbbd1f32c87bc740833d501271c8222a4048ad813d21ce3c6365d"
    );
    assert_eq!(
        context.attempt_id().as_str(),
        "sxb-attempt-v1-2d24374ca158112ec01d87eb6777a884bec731de6d227167217b2e52030e3251"
    );
    assert_eq!(
        incident.as_str(),
        "sxb-incident-v1-cfb70989c1a9fd9d85ede7be630073fc959603fc4fb835b4834ed56176676c68"
    );
    assert_eq!(
        context.canonical_digest_hex()?,
        "d99b4ed6f4d52c36af82ec0024a22e291401f0d994b3446def95215d09119e50"
    );
    assert_eq!(context.canonical_bytes()?.len(), 379);
    assert_eq!(
        context
            .canonical_bytes()?
            .get(..OPERATION_CONTEXT_CANONICAL_DOMAIN.len() + 4),
        Some(
            [
                0,
                0,
                0,
                u8::try_from(OPERATION_CONTEXT_CANONICAL_DOMAIN.len())?,
            ]
            .iter()
            .copied()
            .chain(OPERATION_CONTEXT_CANONICAL_DOMAIN.bytes())
            .collect::<Vec<_>>()
            .as_slice()
        )
    );
    Ok(())
}

#[test]
fn concurrent_derivation_is_pure_and_consistent() -> Result<(), Box<dyn Error>> {
    fn assert_send_sync<T: Send + Sync>() {}
    assert_send_sync::<OperationContextV1>();
    assert_send_sync::<OperationId>();
    assert_send_sync::<AttemptId>();
    assert_send_sync::<IncidentId>();

    let shared = Arc::new(context(
        "op-concurrent",
        Origin::Observer,
        "incident-concurrent",
    )?);
    let expected_retry = Arc::new(shared.retry()?);
    let expected_bytes = Arc::new(shared.canonical_bytes()?);
    let expected_digest = Arc::new(shared.canonical_digest_hex()?);
    let mut handles = Vec::new();
    for _ in 0..8 {
        let current = Arc::clone(&shared);
        let retry = Arc::clone(&expected_retry);
        let bytes = Arc::clone(&expected_bytes);
        let digest = Arc::clone(&expected_digest);
        handles.push(thread::spawn(
            move || -> Result<(), sxb_operation_context::OperationContextError> {
                for _ in 0..128 {
                    assert_eq!(current.retry()?, *retry);
                    assert_eq!(current.canonical_bytes()?, *bytes);
                    assert_eq!(current.canonical_digest_hex()?, *digest);
                    assert_eq!(
                        AttemptId::derive_v1(current.operation_id(), 2)?,
                        *retry.attempt_id()
                    );
                }
                Ok(())
            },
        ));
    }
    for handle in handles {
        let result = handle
            .join()
            .map_err(|_| std::io::Error::other("concurrency worker panicked"))?;
        result?;
    }
    Ok(())
}

#[test]
fn malformed_control_flood_cannot_change_existing_context_or_digest() -> Result<(), Box<dyn Error>>
{
    let stable = context("op-stable", Origin::Settlement, "incident-stable")?;
    let expected_bytes = stable.canonical_bytes()?;
    let expected_digest = stable.canonical_digest_hex()?;

    for index in 0..4_096_u32 {
        let malformed = format!("op-{index}\u{1b}[31m\n");
        assert_eq!(
            error_code(OperationId::parse(&malformed)),
            Some(OperationContextErrorCode::InvalidOperationId)
        );
        assert_eq!(
            error_code(OperationId::derive_v1(Origin::UiClick, &malformed)),
            Some(OperationContextErrorCode::InvalidLogicalKey)
        );
        assert_eq!(
            error_code(IncidentId::derive_v1(stable.operation_id(), &malformed)),
            Some(OperationContextErrorCode::InvalidFailureCode)
        );
    }

    assert_eq!(stable.canonical_bytes()?, expected_bytes);
    assert_eq!(stable.canonical_digest_hex()?, expected_digest);
    assert_eq!(stable.attempt_number(), 1);
    Ok(())
}

fn assert_derived_format(value: &str, prefix: &str) {
    assert!(value.starts_with(prefix));
    let digest = value.strip_prefix(prefix).unwrap_or("");
    assert_eq!(digest.len(), 64);
    assert!(digest
        .bytes()
        .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte)));
}
