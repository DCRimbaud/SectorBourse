//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/wallet_effect_spine.rs
//! Crate：sxb-application
//!
//! 职责：
//!   以固定脚本和注入故障验证钱包副作用短事务的唯一入账域、跨 attempt 稳定 token、载荷
//!   指纹、候选冻结、一次性宿主请求、显式补偿请求、重复回调幂等、确认后提交门、失败不伪造
//!   补偿以及未知结果恢复锁。
//!
//! 边界与不变量：
//!   测试只使用纯 Rust 内存候选和脚本化结果，不访问 ABI、Java、真实钱包、文件或游戏。
//!
//! 已知风险：
//!   SXB-LIMITATION：脚本覆盖本状态机契约，不代表真实宿主 API 的线程和失败时序验证。
//!
//! 最近修改：2026-12-20 02:57:02 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::cell::Cell;
use std::error::Error;
use sxb_application::{
    WalletEffectCallbackDispositionV1, WalletEffectCallbackOutcomeV1, WalletEffectCallbackV1,
    WalletEffectCommitErrorV1, WalletEffectDirectionV1, WalletEffectErrorCodeV1,
    WalletEffectKindV1, WalletEffectRequestV1, WalletEffectSpineV1, WalletEffectStateV1,
    WALLET_EFFECT_POSTING_DOMAIN_V1,
};
use sxb_types::Money;

const BUSINESS_KEY: &str = "deposit-settlement-0007";
const ACCOUNT_ID: &str = "player-wallet";

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct TestCapacityV1 {
    amount_minor_units: i64,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum FaultCaseV1 {
    ConfirmAndDuplicate,
    ExplicitFailureAndDuplicate,
    UnknownThenCompensate,
    UnknownThenConfirm,
    ConfirmThenCapacityCommitFailure,
    ConfirmThenCompensationRequestUnknown,
    ContradictoryCallback,
}

#[derive(Debug, Eq, PartialEq)]
struct FaultTraceV1 {
    operation_id: String,
    state: WalletEffectStateV1,
    capacity_committed: bool,
    capacity_commit_attempted: bool,
    compensation_requested: bool,
    commit_invocations: u32,
    candidate_retained: bool,
    final_disposition: WalletEffectCallbackDispositionV1,
}

#[test]
fn wallet_effect_spine_stable_token_survives_attempts_and_payload_changes_only_fingerprint(
) -> Result<(), Box<dyn Error>> {
    let first = request(1)?.freeze()?;
    let repeated = request(1)?.freeze()?;
    let next_attempt = request(2)?.freeze()?;
    let changed_amount = WalletEffectRequestV1::new(
        BUSINESS_KEY.to_owned(),
        WalletEffectKindV1::Deposit,
        WalletEffectDirectionV1::DebitWallet,
        1,
        ACCOUNT_ID.to_owned(),
        Money::from_minor_units(125_001),
    )?
    .freeze()?;

    assert_eq!(first, repeated);
    assert_eq!(
        first.operation_id(),
        "wallet-op-v1-68ae7e01e90cff6ed985cbff4c57c1d0e95f2d929ca478b26c151d949475cf0a"
    );
    assert_eq!(
        first.attempt_id(),
        "wallet-attempt-v1-6e76bb07e25952d40de95a6ef33d94b61ea588ddcec75213301aaa555a6d8e7e"
    );
    assert_eq!(
        first.idempotency_token(),
        "wallet-idem-v1-28cf058b4e6188802ec645226ba3da86b0ee03470dc171890b6c8acfa9efadb9"
    );
    assert_eq!(
        first.request_fingerprint(),
        "wallet-request-v1-3ee7d4a4cf90c226a873f8868aa2fc36910f7d1e7746ea857025a4e2524a9f30"
    );
    assert_eq!(first.posting_domain(), WALLET_EFFECT_POSTING_DOMAIN_V1);
    assert_eq!(first.operation_id().len(), 77);
    assert_eq!(first.attempt_id().len(), 82);
    assert_eq!(first.idempotency_token().len(), 79);
    assert_eq!(first.request_fingerprint().len(), 82);
    assert!(first.operation_id().starts_with("wallet-op-v1-"));
    assert!(first.attempt_id().starts_with("wallet-attempt-v1-"));
    assert!(first.idempotency_token().starts_with("wallet-idem-v1-"));
    assert!(first
        .request_fingerprint()
        .starts_with("wallet-request-v1-"));

    assert_eq!(first.operation_id(), next_attempt.operation_id());
    assert_ne!(first.attempt_id(), next_attempt.attempt_id());
    assert_eq!(first.idempotency_token(), next_attempt.idempotency_token());
    assert_eq!(
        first.request_fingerprint(),
        next_attempt.request_fingerprint()
    );
    assert_eq!(first.operation_id(), changed_amount.operation_id());
    assert_eq!(
        first.idempotency_token(),
        changed_amount.idempotency_token()
    );
    assert_ne!(
        first.request_fingerprint(),
        changed_amount.request_fingerprint()
    );
    Ok(())
}

#[test]
fn wallet_effect_spine_invalid_request_and_callback_inputs_fail_before_state_creation(
) -> Result<(), Box<dyn Error>> {
    let zero_attempt = WalletEffectRequestV1::new(
        BUSINESS_KEY.to_owned(),
        WalletEffectKindV1::Deposit,
        WalletEffectDirectionV1::DebitWallet,
        0,
        ACCOUNT_ID.to_owned(),
        Money::from_minor_units(100),
    );
    assert_eq!(
        zero_attempt.map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::InvalidRequest)
    );

    let zero_amount = WalletEffectRequestV1::new(
        BUSINESS_KEY.to_owned(),
        WalletEffectKindV1::Fee,
        WalletEffectDirectionV1::DebitWallet,
        1,
        ACCOUNT_ID.to_owned(),
        Money::zero(),
    );
    assert_eq!(
        zero_amount.map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::InvalidRequest)
    );

    let invalid_callback = WalletEffectCallbackV1::new(
        "bad id".to_owned(),
        "attempt".to_owned(),
        "token".to_owned(),
        "fingerprint".to_owned(),
        WalletEffectCallbackOutcomeV1::Confirmed,
    );
    assert_eq!(
        invalid_callback.map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::InvalidCallback)
    );
    Ok(())
}

#[test]
fn wallet_effect_spine_confirmed_callback_is_idempotent_and_capacity_commits_once(
) -> Result<(), Box<dyn Error>> {
    let capacity = TestCapacityV1 {
        amount_minor_units: 125_000,
    };
    let mut spine = WalletEffectSpineV1::prepare(request(1)?, capacity)?;
    assert_eq!(spine.state(), WalletEffectStateV1::Pending);
    assert_eq!(spine.frozen_candidate(), Some(&capacity));
    assert!(!spine.capacity_commit_attempted());
    assert!(!spine.capacity_committed());

    let dispatch = spine.begin_host_effect_once()?;
    assert_eq!(spine.state(), WalletEffectStateV1::Requested);
    assert_eq!(dispatch.operation_id(), spine.effect().operation_id());
    assert_eq!(dispatch.attempt_id(), spine.effect().attempt_id());
    assert_eq!(
        dispatch.idempotency_token(),
        spine.effect().idempotency_token()
    );
    assert_eq!(
        spine.begin_host_effect_once().map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::HostEffectAlreadyRequested)
    );

    let confirmed = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Confirmed);
    assert_eq!(
        spine.observe_callback(&confirmed)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    assert_eq!(spine.state(), WalletEffectStateV1::Confirmed);
    assert_eq!(
        spine.observe_callback(&confirmed)?,
        WalletEffectCallbackDispositionV1::DuplicateIgnored
    );

    let commit_invocations = Cell::new(0_u32);
    let committed_amount = spine.commit_confirmed_capacity(|effect, frozen| {
        commit_invocations.set(commit_invocations.get().saturating_add(1));
        assert_eq!(effect.idempotency_token(), confirmed.idempotency_token());
        Ok::<_, &'static str>(frozen.amount_minor_units)
    })?;
    assert_eq!(committed_amount, capacity.amount_minor_units);
    assert_eq!(commit_invocations.get(), 1);
    assert!(spine.capacity_commit_attempted());
    assert!(spine.capacity_committed());
    assert_eq!(spine.frozen_candidate(), None);
    assert_eq!(
        spine
            .begin_compensation_once()
            .map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::CompensationNotAllowed)
    );
    assert_eq!(spine.state(), WalletEffectStateV1::Confirmed);

    assert_eq!(
        spine.observe_callback(&confirmed)?,
        WalletEffectCallbackDispositionV1::DuplicateIgnored
    );
    let second_commit = spine.commit_confirmed_capacity(|_, frozen| {
        commit_invocations.set(commit_invocations.get().saturating_add(1));
        Ok::<_, &'static str>(frozen.amount_minor_units)
    });
    assert!(matches!(
        second_commit,
        Err(WalletEffectCommitErrorV1::CapacityCommitRejected(error))
            if error.code() == WalletEffectErrorCodeV1::CapacityAlreadyCommitted
    ));
    assert_eq!(commit_invocations.get(), 1);
    Ok(())
}

// 同一次 attempt 的宿主动作与显式补偿都只允许发出一次，重复调用不得产生第二个外部动作。
#[test]
fn wallet_effect_spine_host_and_compensation_dispatch_are_single_use() -> Result<(), Box<dyn Error>>
{
    let capacity = TestCapacityV1 {
        amount_minor_units: 126_000,
    };
    let mut spine = WalletEffectSpineV1::prepare(request(1)?, capacity)?;

    let host_dispatch = spine.begin_host_effect_once()?;
    assert_eq!(spine.state(), WalletEffectStateV1::Requested);
    assert_eq!(
        spine.begin_host_effect_once().map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::HostEffectAlreadyRequested)
    );
    assert_eq!(spine.state(), WalletEffectStateV1::Requested);

    let confirmed = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Confirmed);
    assert_eq!(
        spine.observe_callback(&confirmed)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    let compensation_dispatch = spine.begin_compensation_once()?;
    assert_eq!(spine.state(), WalletEffectStateV1::CompensationRequested);
    assert_eq!(
        compensation_dispatch.operation_id(),
        host_dispatch.operation_id()
    );
    assert_eq!(
        spine
            .begin_compensation_once()
            .map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::CompensationAlreadyRequested)
    );
    assert_eq!(spine.state(), WalletEffectStateV1::CompensationRequested);
    Ok(())
}

// 恢复锁中的未请求补偿回调必须拒绝，只有显式请求补偿后才能进入终态并释放冻结候选。
#[test]
fn wallet_effect_spine_unrequested_compensated_callback_requires_explicit_compensation(
) -> Result<(), Box<dyn Error>> {
    let capacity = TestCapacityV1 {
        amount_minor_units: 127_000,
    };
    let mut spine = WalletEffectSpineV1::prepare(request(1)?, capacity)?;
    let _host_dispatch = spine.begin_host_effect_once()?;
    let unknown = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Unknown);
    assert_eq!(
        spine.observe_callback(&unknown)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    assert_eq!(spine.state(), WalletEffectStateV1::RecoveryRequired);
    assert!(!spine.compensation_requested());
    assert_eq!(spine.frozen_candidate(), Some(&capacity));

    let unrequested_compensated = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Compensated);
    assert_eq!(
        spine
            .observe_callback(&unrequested_compensated)
            .map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::ContradictoryCallback)
    );
    assert_eq!(spine.state(), WalletEffectStateV1::RecoveryRequired);
    assert!(!spine.compensation_requested());
    assert!(!spine.compensation_evidence_seen());
    assert_eq!(spine.frozen_candidate(), Some(&capacity));

    let compensation_dispatch = spine.begin_compensation_once()?;
    assert!(compensation_dispatch
        .compensation_id()
        .starts_with("wallet-comp-v1-"));
    assert_eq!(spine.state(), WalletEffectStateV1::CompensationRequested);
    assert!(spine.compensation_requested());

    let compensated = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Compensated);
    assert_eq!(
        spine.observe_callback(&compensated)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    assert_eq!(spine.state(), WalletEffectStateV1::Compensated);
    assert!(spine.compensation_evidence_seen());
    assert_eq!(spine.frozen_candidate(), None);
    Ok(())
}

#[test]
fn wallet_effect_spine_capacity_commit_requires_confirmation_and_keeps_candidate_on_rejection(
) -> Result<(), Box<dyn Error>> {
    let capacity = TestCapacityV1 {
        amount_minor_units: 90_000,
    };
    let mut spine = WalletEffectSpineV1::prepare(request(1)?, capacity)?;
    let commit_invocations = Cell::new(0_u32);

    let pending = spine.commit_confirmed_capacity(|_, frozen| {
        commit_invocations.set(commit_invocations.get().saturating_add(1));
        Ok::<_, &'static str>(frozen.amount_minor_units)
    });
    assert!(matches!(
        pending,
        Err(WalletEffectCommitErrorV1::CapacityCommitRejected(error))
            if error.code() == WalletEffectErrorCodeV1::CapacityCommitNotConfirmed
    ));
    assert_eq!(spine.state(), WalletEffectStateV1::Pending);
    assert_eq!(spine.frozen_candidate(), Some(&capacity));

    let _dispatch = spine.begin_host_effect_once()?;
    let requested = spine.commit_confirmed_capacity(|_, frozen| {
        commit_invocations.set(commit_invocations.get().saturating_add(1));
        Ok::<_, &'static str>(frozen.amount_minor_units)
    });
    assert!(matches!(
        requested,
        Err(WalletEffectCommitErrorV1::CapacityCommitRejected(error))
            if error.code() == WalletEffectErrorCodeV1::CapacityCommitNotConfirmed
    ));
    assert_eq!(spine.state(), WalletEffectStateV1::Requested);
    assert_eq!(spine.frozen_candidate(), Some(&capacity));
    assert_eq!(commit_invocations.get(), 0);
    Ok(())
}

#[test]
fn wallet_effect_spine_explicit_failure_does_not_fake_compensation_or_mutate_candidate(
) -> Result<(), Box<dyn Error>> {
    let capacity = TestCapacityV1 {
        amount_minor_units: 77_000,
    };
    let mut spine = WalletEffectSpineV1::prepare(request(1)?, capacity)?;
    let _dispatch = spine.begin_host_effect_once()?;
    let failed = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Failed);

    assert_eq!(
        spine.observe_callback(&failed)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    assert_eq!(spine.state(), WalletEffectStateV1::Failed);
    assert_ne!(spine.state(), WalletEffectStateV1::Compensated);
    assert_eq!(spine.frozen_candidate(), Some(&capacity));
    assert!(!spine.capacity_commit_attempted());
    assert!(!spine.capacity_committed());
    assert_eq!(
        spine.observe_callback(&failed)?,
        WalletEffectCallbackDispositionV1::DuplicateIgnored
    );

    let commit_invocations = Cell::new(0_u32);
    let rejected = spine.commit_confirmed_capacity(|_, frozen| {
        commit_invocations.set(commit_invocations.get().saturating_add(1));
        Ok::<_, &'static str>(frozen.amount_minor_units)
    });
    assert!(matches!(
        rejected,
        Err(WalletEffectCommitErrorV1::CapacityCommitRejected(error))
            if error.code() == WalletEffectErrorCodeV1::CapacityCommitNotConfirmed
    ));
    assert_eq!(commit_invocations.get(), 0);
    assert_eq!(spine.frozen_candidate(), Some(&capacity));
    assert_eq!(spine.state(), WalletEffectStateV1::Failed);

    let contradictory_compensation = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Compensated);
    assert_eq!(
        spine.observe_callback(&contradictory_compensation)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    assert_eq!(spine.state(), WalletEffectStateV1::RecoveryRequired);
    assert!(!spine.compensation_requested());
    assert!(spine.compensation_evidence_seen());
    assert_eq!(spine.frozen_candidate(), Some(&capacity));
    let late_failed = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Failed);
    assert_eq!(
        spine.observe_callback(&late_failed)?,
        WalletEffectCallbackDispositionV1::DuplicateIgnored
    );
    assert_eq!(spine.state(), WalletEffectStateV1::RecoveryRequired);
    assert!(!spine.compensation_requested());
    assert_eq!(spine.frozen_candidate(), Some(&capacity));
    let compensation = spine.begin_compensation_once()?;
    assert_eq!(spine.state(), WalletEffectStateV1::CompensationRequested);
    assert!(spine.compensation_requested());
    assert_eq!(compensation.operation_id(), spine.effect().operation_id());
    assert_eq!(
        spine.observe_callback(&contradictory_compensation)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    assert_eq!(spine.state(), WalletEffectStateV1::Compensated);
    assert_eq!(spine.frozen_candidate(), None);
    assert_eq!(
        spine
            .begin_compensation_once()
            .map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::CompensationAlreadyRequested)
    );
    Ok(())
}

#[test]
fn wallet_effect_spine_unknown_result_is_fail_closed_until_explicit_reconciliation(
) -> Result<(), Box<dyn Error>> {
    let capacity = TestCapacityV1 {
        amount_minor_units: 51_000,
    };
    let mut spine = WalletEffectSpineV1::prepare(request(1)?, capacity)?;
    let _dispatch = spine.begin_host_effect_once()?;

    assert_eq!(
        spine.mark_result_unknown()?,
        WalletEffectCallbackDispositionV1::Applied
    );
    assert_eq!(spine.state(), WalletEffectStateV1::RecoveryRequired);
    assert_eq!(
        spine.mark_result_unknown()?,
        WalletEffectCallbackDispositionV1::DuplicateIgnored
    );
    assert_eq!(
        spine.begin_host_effect_once().map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::InvalidTransition)
    );

    let commit_invocations = Cell::new(0_u32);
    let blocked = spine.commit_confirmed_capacity(|_, frozen| {
        commit_invocations.set(commit_invocations.get().saturating_add(1));
        Ok::<_, &'static str>(frozen.amount_minor_units)
    });
    assert!(matches!(
        blocked,
        Err(WalletEffectCommitErrorV1::CapacityCommitRejected(error))
            if error.code() == WalletEffectErrorCodeV1::CapacityCommitNotConfirmed
    ));
    assert_eq!(commit_invocations.get(), 0);
    assert_eq!(spine.state(), WalletEffectStateV1::RecoveryRequired);

    let confirmed = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Confirmed);
    assert_eq!(
        spine.observe_callback(&confirmed)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    assert_eq!(spine.state(), WalletEffectStateV1::Confirmed);

    let committed = spine.commit_confirmed_capacity(|_, frozen| {
        commit_invocations.set(commit_invocations.get().saturating_add(1));
        Ok::<_, &'static str>(frozen.amount_minor_units)
    })?;
    assert_eq!(committed, capacity.amount_minor_units);
    assert_eq!(commit_invocations.get(), 1);
    Ok(())
}

#[test]
fn wallet_effect_spine_capacity_commit_fault_enters_recovery_and_requires_explicit_compensation(
) -> Result<(), Box<dyn Error>> {
    let capacity = TestCapacityV1 {
        amount_minor_units: 33_000,
    };
    let mut spine = WalletEffectSpineV1::prepare(request(1)?, capacity)?;
    let _dispatch = spine.begin_host_effect_once()?;
    let confirmed = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Confirmed);
    assert_eq!(
        spine.observe_callback(&confirmed)?,
        WalletEffectCallbackDispositionV1::Applied
    );

    let failed_commit =
        spine.commit_confirmed_capacity(|_, _| Err::<i64, _>("injected-commit-fault"));
    assert_eq!(
        failed_commit,
        Err(WalletEffectCommitErrorV1::CapacityCommitFailed(
            "injected-commit-fault"
        ))
    );
    assert_eq!(spine.state(), WalletEffectStateV1::RecoveryRequired);
    assert!(spine.capacity_commit_attempted());
    assert!(!spine.capacity_committed());
    assert_eq!(spine.frozen_candidate(), None);

    assert_eq!(
        spine.observe_callback(&confirmed)?,
        WalletEffectCallbackDispositionV1::DuplicateIgnored
    );
    assert_eq!(spine.state(), WalletEffectStateV1::RecoveryRequired);
    let retry = spine
        .commit_confirmed_capacity(|_, frozen| Ok::<_, &'static str>(frozen.amount_minor_units));
    assert!(matches!(
        retry,
        Err(WalletEffectCommitErrorV1::CapacityCommitRejected(error))
            if error.code() == WalletEffectErrorCodeV1::CapacityCommitNotConfirmed
    ));

    let compensated = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Compensated);
    assert_eq!(
        spine
            .observe_callback(&compensated)
            .map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::ContradictoryCallback)
    );
    assert_eq!(spine.state(), WalletEffectStateV1::RecoveryRequired);
    assert!(!spine.compensation_requested());
    let _compensation = spine.begin_compensation_once()?;
    assert_eq!(spine.state(), WalletEffectStateV1::CompensationRequested);
    assert!(spine.compensation_requested());
    assert_eq!(
        spine.observe_callback(&compensated)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    assert_eq!(spine.state(), WalletEffectStateV1::Compensated);
    assert!(!spine.capacity_committed());
    Ok(())
}

#[test]
fn wallet_effect_spine_unrequested_compensated_callback_keeps_candidate_and_recovery_lock(
) -> Result<(), Box<dyn Error>> {
    let capacity = TestCapacityV1 {
        amount_minor_units: 44_000,
    };
    let mut spine = WalletEffectSpineV1::prepare(request(1)?, capacity)?;
    let _dispatch = spine.begin_host_effect_once()?;
    let confirmed = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Confirmed);
    assert_eq!(
        spine.observe_callback(&confirmed)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    let compensated = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Compensated);
    assert_eq!(
        spine.observe_callback(&compensated)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    assert_eq!(spine.state(), WalletEffectStateV1::RecoveryRequired);
    assert!(!spine.compensation_requested());
    assert_eq!(spine.frozen_candidate(), Some(&capacity));
    assert!(!spine.capacity_commit_attempted());
    assert!(!spine.capacity_committed());
    let commit_invocations = Cell::new(0_u32);
    let blocked = spine.commit_confirmed_capacity(|_, frozen| {
        commit_invocations.set(commit_invocations.get().saturating_add(1));
        Ok::<_, &'static str>(frozen.amount_minor_units)
    });
    assert!(matches!(
        blocked,
        Err(WalletEffectCommitErrorV1::CapacityCommitRejected(error))
            if error.code() == WalletEffectErrorCodeV1::CapacityCommitNotConfirmed
    ));
    assert_eq!(commit_invocations.get(), 0);
    let _compensation = spine.begin_compensation_once()?;
    assert_eq!(spine.state(), WalletEffectStateV1::CompensationRequested);
    assert!(spine.compensation_requested());
    Ok(())
}

#[test]
#[allow(clippy::panic)]
fn wallet_effect_spine_capacity_commit_panic_enters_recovery_without_restoring_commit(
) -> Result<(), Box<dyn Error>> {
    let capacity = TestCapacityV1 {
        amount_minor_units: 34_000,
    };
    let mut spine = WalletEffectSpineV1::prepare(request(1)?, capacity)?;
    let _dispatch = spine.begin_host_effect_once()?;
    let confirmed = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Confirmed);
    assert_eq!(
        spine.observe_callback(&confirmed)?,
        WalletEffectCallbackDispositionV1::Applied
    );

    let commit_invocations = Cell::new(0_u32);
    let panicked: Result<i64, WalletEffectCommitErrorV1<&'static str>> = spine
        .commit_confirmed_capacity(|_, frozen| {
            commit_invocations.set(commit_invocations.get().saturating_add(1));
            panic!(
                "injected capacity commit panic: {}",
                frozen.amount_minor_units
            );
        });
    assert_eq!(
        panicked,
        Err(WalletEffectCommitErrorV1::CapacityCommitPanicked)
    );
    assert_eq!(commit_invocations.get(), 1);
    assert_eq!(spine.state(), WalletEffectStateV1::RecoveryRequired);
    assert!(spine.capacity_commit_attempted());
    assert!(!spine.capacity_committed());
    assert_eq!(spine.frozen_candidate(), None);

    assert_eq!(
        spine.observe_callback(&confirmed)?,
        WalletEffectCallbackDispositionV1::DuplicateIgnored
    );
    assert_eq!(spine.state(), WalletEffectStateV1::RecoveryRequired);
    let retry = spine.commit_confirmed_capacity(|_, frozen| {
        commit_invocations.set(commit_invocations.get().saturating_add(1));
        Ok::<_, &'static str>(frozen.amount_minor_units)
    });
    assert!(matches!(
        retry,
        Err(WalletEffectCommitErrorV1::CapacityCommitRejected(error))
            if error.code() == WalletEffectErrorCodeV1::CapacityCommitNotConfirmed
    ));
    assert_eq!(commit_invocations.get(), 1);
    assert_eq!(spine.state(), WalletEffectStateV1::RecoveryRequired);
    assert!(!spine.capacity_committed());
    Ok(())
}

#[test]
fn wallet_effect_spine_compensation_request_is_explicit_single_use_and_fail_closed(
) -> Result<(), Box<dyn Error>> {
    let capacity = TestCapacityV1 {
        amount_minor_units: 36_000,
    };
    let mut spine = WalletEffectSpineV1::prepare(request(1)?, capacity)?;
    let dispatch = spine.begin_host_effect_once()?;
    let confirmed = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Confirmed);
    assert_eq!(
        spine.observe_callback(&confirmed)?,
        WalletEffectCallbackDispositionV1::Applied
    );

    let compensation = spine.begin_compensation_once()?;
    assert_eq!(spine.state(), WalletEffectStateV1::CompensationRequested);
    assert!(spine.compensation_requested());
    assert_eq!(
        compensation.posting_domain(),
        WALLET_EFFECT_POSTING_DOMAIN_V1
    );
    assert_eq!(compensation.operation_id(), dispatch.operation_id());
    assert_eq!(compensation.attempt_id(), dispatch.attempt_id());
    assert_eq!(
        compensation.idempotency_token(),
        dispatch.idempotency_token()
    );
    assert_eq!(
        compensation.request_fingerprint(),
        dispatch.request_fingerprint()
    );
    assert_eq!(compensation.compensation_id().len(), 79);
    assert_eq!(compensation.compensation_token().len(), 84);
    assert!(compensation
        .compensation_id()
        .starts_with("wallet-comp-v1-"));
    assert!(compensation
        .compensation_token()
        .starts_with("wallet-comp-idem-v1-"));
    assert_eq!(
        spine
            .begin_compensation_once()
            .map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::CompensationAlreadyRequested)
    );
    let commit_invocations = Cell::new(0_u32);
    let blocked = spine.commit_confirmed_capacity(|_, frozen| {
        commit_invocations.set(commit_invocations.get().saturating_add(1));
        Ok::<_, &'static str>(frozen.amount_minor_units)
    });
    assert!(matches!(
        blocked,
        Err(WalletEffectCommitErrorV1::CapacityCommitRejected(error))
            if error.code() == WalletEffectErrorCodeV1::CapacityCommitNotConfirmed
    ));
    assert_eq!(commit_invocations.get(), 0);

    assert_eq!(
        spine.observe_callback(&confirmed)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    assert_eq!(spine.state(), WalletEffectStateV1::RecoveryRequired);
    assert_eq!(
        spine.mark_result_unknown()?,
        WalletEffectCallbackDispositionV1::DuplicateIgnored
    );
    assert_eq!(
        spine
            .begin_compensation_once()
            .map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::CompensationAlreadyRequested)
    );
    assert_eq!(spine.state(), WalletEffectStateV1::RecoveryRequired);

    let compensated = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Compensated);
    assert_eq!(
        spine.observe_callback(&compensated)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    assert_eq!(spine.state(), WalletEffectStateV1::Compensated);
    assert_eq!(spine.frozen_candidate(), None);
    assert!(!spine.capacity_committed());
    Ok(())
}

#[test]
fn wallet_effect_spine_compensated_terminal_state_rejects_contradictory_callbacks(
) -> Result<(), Box<dyn Error>> {
    let capacity = TestCapacityV1 {
        amount_minor_units: 35_000,
    };
    let mut spine = WalletEffectSpineV1::prepare(request(1)?, capacity)?;
    let _dispatch = spine.begin_host_effect_once()?;
    let confirmed = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Confirmed);
    assert_eq!(
        spine.observe_callback(&confirmed)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    assert_eq!(
        spine.commit_confirmed_capacity(|_, _| Err::<i64, _>("injected-commit-fault")),
        Err(WalletEffectCommitErrorV1::CapacityCommitFailed(
            "injected-commit-fault"
        ))
    );
    let _compensation = spine.begin_compensation_once()?;

    let compensated = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Compensated);
    assert_eq!(
        spine.observe_callback(&compensated)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    assert_eq!(spine.state(), WalletEffectStateV1::Compensated);
    assert!(spine.capacity_commit_attempted());
    assert!(!spine.capacity_committed());
    assert_eq!(spine.frozen_candidate(), None);

    for outcome in [
        WalletEffectCallbackOutcomeV1::Confirmed,
        WalletEffectCallbackOutcomeV1::Failed,
        WalletEffectCallbackOutcomeV1::Unknown,
    ] {
        let contradictory = spine.effect().callback(outcome);
        assert_eq!(
            spine
                .observe_callback(&contradictory)
                .map_err(|error| error.code()),
            Err(WalletEffectErrorCodeV1::ContradictoryCallback)
        );
        assert_eq!(spine.state(), WalletEffectStateV1::Compensated);
        assert!(!spine.capacity_committed());
        assert_eq!(spine.frozen_candidate(), None);
    }

    assert_eq!(
        spine.observe_callback(&compensated)?,
        WalletEffectCallbackDispositionV1::DuplicateIgnored
    );
    assert_eq!(spine.state(), WalletEffectStateV1::Compensated);
    let commit_invocations = Cell::new(0_u32);
    let retry = spine.commit_confirmed_capacity(|_, frozen| {
        commit_invocations.set(commit_invocations.get().saturating_add(1));
        Ok::<_, &'static str>(frozen.amount_minor_units)
    });
    assert!(matches!(
        retry,
        Err(WalletEffectCommitErrorV1::CapacityCommitRejected(error))
            if error.code() == WalletEffectErrorCodeV1::CapacityCommitNotConfirmed
    ));
    assert_eq!(commit_invocations.get(), 0);
    assert_eq!(spine.state(), WalletEffectStateV1::Compensated);
    assert!(!spine.capacity_committed());
    assert_eq!(
        spine.mark_result_unknown().map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::ContradictoryCallback)
    );
    assert_eq!(
        spine
            .begin_compensation_once()
            .map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::CompensationAlreadyRequested)
    );
    assert_eq!(spine.state(), WalletEffectStateV1::Compensated);
    assert!(!spine.capacity_committed());
    Ok(())
}

#[test]
fn wallet_effect_spine_callbacks_before_request_and_foreign_identities_are_non_mutating(
) -> Result<(), Box<dyn Error>> {
    let capacity = TestCapacityV1 {
        amount_minor_units: 10_000,
    };
    let mut spine = WalletEffectSpineV1::prepare(request(1)?, capacity)?;
    let pending_callback = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Confirmed);
    assert_eq!(
        spine
            .observe_callback(&pending_callback)
            .map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::InvalidTransition)
    );
    assert_eq!(spine.state(), WalletEffectStateV1::Pending);

    let _dispatch = spine.begin_host_effect_once()?;
    let foreign = WalletEffectCallbackV1::new(
        "wallet-op-v1-foreign".to_owned(),
        spine.effect().attempt_id().to_owned(),
        spine.effect().idempotency_token().to_owned(),
        spine.effect().request_fingerprint().to_owned(),
        WalletEffectCallbackOutcomeV1::Confirmed,
    )?;
    assert_eq!(
        spine
            .observe_callback(&foreign)
            .map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::CallbackIdentityMismatch)
    );
    assert_eq!(spine.state(), WalletEffectStateV1::Requested);
    assert_eq!(spine.frozen_candidate(), Some(&capacity));

    let foreign_payload = WalletEffectCallbackV1::new(
        spine.effect().operation_id().to_owned(),
        spine.effect().attempt_id().to_owned(),
        spine.effect().idempotency_token().to_owned(),
        "wallet-request-v1-foreign".to_owned(),
        WalletEffectCallbackOutcomeV1::Confirmed,
    )?;
    assert_eq!(
        spine
            .observe_callback(&foreign_payload)
            .map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::CallbackIdentityMismatch)
    );
    assert_eq!(spine.state(), WalletEffectStateV1::Requested);
    assert_eq!(spine.frozen_candidate(), Some(&capacity));

    let failed = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Failed);
    assert_eq!(
        spine.observe_callback(&failed)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    assert_eq!(
        spine.observe_callback(&pending_callback)?,
        WalletEffectCallbackDispositionV1::Applied
    );
    assert_eq!(spine.state(), WalletEffectStateV1::RecoveryRequired);
    Ok(())
}

#[test]
fn wallet_effect_spine_deterministic_fault_matrix_replays_identical_safe_outcomes(
) -> Result<(), Box<dyn Error>> {
    let cases = [
        FaultCaseV1::ConfirmAndDuplicate,
        FaultCaseV1::ExplicitFailureAndDuplicate,
        FaultCaseV1::UnknownThenCompensate,
        FaultCaseV1::UnknownThenConfirm,
        FaultCaseV1::ConfirmThenCapacityCommitFailure,
        FaultCaseV1::ConfirmThenCompensationRequestUnknown,
        FaultCaseV1::ContradictoryCallback,
    ];
    for case in cases {
        let first = run_fault_case(case)?;
        let replay = run_fault_case(case)?;
        assert_eq!(first, replay);
        assert_eq!(first, expected_fault_trace(case)?);
    }
    Ok(())
}

fn request(attempt_number: u32) -> Result<WalletEffectRequestV1, Box<dyn Error>> {
    Ok(WalletEffectRequestV1::new(
        BUSINESS_KEY.to_owned(),
        WalletEffectKindV1::Deposit,
        WalletEffectDirectionV1::DebitWallet,
        attempt_number,
        ACCOUNT_ID.to_owned(),
        Money::from_minor_units(125_000),
    )?)
}

fn run_fault_case(case: FaultCaseV1) -> Result<FaultTraceV1, Box<dyn Error>> {
    let capacity = TestCapacityV1 {
        amount_minor_units: 125_000,
    };
    let mut spine = WalletEffectSpineV1::prepare(request(1)?, capacity)?;
    let dispatch = spine.begin_host_effect_once()?;
    let commit_invocations = Cell::new(0_u32);

    let confirmed = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Confirmed);
    let failed = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Failed);
    let unknown = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Unknown);
    let compensated = spine
        .effect()
        .callback(WalletEffectCallbackOutcomeV1::Compensated);

    let final_disposition = match case {
        FaultCaseV1::ConfirmAndDuplicate => {
            assert_eq!(
                spine.observe_callback(&confirmed)?,
                WalletEffectCallbackDispositionV1::Applied
            );
            assert_eq!(
                spine.observe_callback(&confirmed)?,
                WalletEffectCallbackDispositionV1::DuplicateIgnored
            );
            assert_eq!(
                spine.commit_confirmed_capacity(|_, frozen| {
                    commit_invocations.set(commit_invocations.get().saturating_add(1));
                    Ok::<_, &'static str>(frozen.amount_minor_units)
                })?,
                capacity.amount_minor_units
            );
            spine.observe_callback(&confirmed)?
        }
        FaultCaseV1::ExplicitFailureAndDuplicate => {
            assert_eq!(
                spine.observe_callback(&failed)?,
                WalletEffectCallbackDispositionV1::Applied
            );
            assert_eq!(
                spine.observe_callback(&failed)?,
                WalletEffectCallbackDispositionV1::DuplicateIgnored
            );
            let rejected = spine.commit_confirmed_capacity(|_, frozen| {
                commit_invocations.set(commit_invocations.get().saturating_add(1));
                Ok::<_, &'static str>(frozen.amount_minor_units)
            });
            assert!(matches!(
                rejected,
                Err(WalletEffectCommitErrorV1::CapacityCommitRejected(error))
                    if error.code() == WalletEffectErrorCodeV1::CapacityCommitNotConfirmed
            ));
            WalletEffectCallbackDispositionV1::DuplicateIgnored
        }
        FaultCaseV1::UnknownThenCompensate => {
            assert_eq!(
                spine.observe_callback(&unknown)?,
                WalletEffectCallbackDispositionV1::Applied
            );
            assert_eq!(
                spine.observe_callback(&unknown)?,
                WalletEffectCallbackDispositionV1::DuplicateIgnored
            );
            let _compensation = spine.begin_compensation_once()?;
            spine.observe_callback(&compensated)?
        }
        FaultCaseV1::UnknownThenConfirm => {
            assert_eq!(
                spine.mark_result_unknown()?,
                WalletEffectCallbackDispositionV1::Applied
            );
            assert_eq!(
                spine.observe_callback(&confirmed)?,
                WalletEffectCallbackDispositionV1::Applied
            );
            assert_eq!(
                spine.commit_confirmed_capacity(|_, frozen| {
                    commit_invocations.set(commit_invocations.get().saturating_add(1));
                    Ok::<_, &'static str>(frozen.amount_minor_units)
                })?,
                capacity.amount_minor_units
            );
            spine.observe_callback(&confirmed)?
        }
        FaultCaseV1::ConfirmThenCapacityCommitFailure => {
            assert_eq!(
                spine.observe_callback(&confirmed)?,
                WalletEffectCallbackDispositionV1::Applied
            );
            let failed_commit = spine.commit_confirmed_capacity(|_, _| {
                commit_invocations.set(commit_invocations.get().saturating_add(1));
                Err::<i64, _>("injected-capacity-commit-fault")
            });
            assert_eq!(
                failed_commit,
                Err(WalletEffectCommitErrorV1::CapacityCommitFailed(
                    "injected-capacity-commit-fault"
                ))
            );
            assert_eq!(
                spine.observe_callback(&confirmed)?,
                WalletEffectCallbackDispositionV1::DuplicateIgnored
            );
            let _compensation = spine.begin_compensation_once()?;
            spine.observe_callback(&compensated)?
        }
        FaultCaseV1::ConfirmThenCompensationRequestUnknown => {
            assert_eq!(
                spine.observe_callback(&confirmed)?,
                WalletEffectCallbackDispositionV1::Applied
            );
            let _compensation = spine.begin_compensation_once()?;
            assert_eq!(
                spine.mark_result_unknown()?,
                WalletEffectCallbackDispositionV1::Applied
            );
            WalletEffectCallbackDispositionV1::Applied
        }
        FaultCaseV1::ContradictoryCallback => {
            assert_eq!(
                spine.observe_callback(&confirmed)?,
                WalletEffectCallbackDispositionV1::Applied
            );
            assert_eq!(
                spine.observe_callback(&failed)?,
                WalletEffectCallbackDispositionV1::Applied
            );
            let _compensation = spine.begin_compensation_once()?;
            spine.observe_callback(&compensated)?
        }
    };

    Ok(FaultTraceV1 {
        operation_id: dispatch.operation_id().to_owned(),
        state: spine.state(),
        capacity_committed: spine.capacity_committed(),
        capacity_commit_attempted: spine.capacity_commit_attempted(),
        compensation_requested: spine.compensation_requested(),
        commit_invocations: commit_invocations.get(),
        candidate_retained: spine.frozen_candidate().is_some(),
        final_disposition,
    })
}

fn expected_fault_trace(case: FaultCaseV1) -> Result<FaultTraceV1, Box<dyn Error>> {
    let (
        state,
        capacity_committed,
        capacity_commit_attempted,
        compensation_requested,
        commit_invocations,
        candidate_retained,
        final_disposition,
    ) = match case {
        FaultCaseV1::ConfirmAndDuplicate => (
            WalletEffectStateV1::Confirmed,
            true,
            true,
            false,
            1,
            false,
            WalletEffectCallbackDispositionV1::DuplicateIgnored,
        ),
        FaultCaseV1::ExplicitFailureAndDuplicate => (
            WalletEffectStateV1::Failed,
            false,
            false,
            false,
            0,
            true,
            WalletEffectCallbackDispositionV1::DuplicateIgnored,
        ),
        FaultCaseV1::UnknownThenCompensate => (
            WalletEffectStateV1::Compensated,
            false,
            false,
            true,
            0,
            false,
            WalletEffectCallbackDispositionV1::Applied,
        ),
        FaultCaseV1::UnknownThenConfirm => (
            WalletEffectStateV1::Confirmed,
            true,
            true,
            false,
            1,
            false,
            WalletEffectCallbackDispositionV1::DuplicateIgnored,
        ),
        FaultCaseV1::ConfirmThenCapacityCommitFailure => (
            WalletEffectStateV1::Compensated,
            false,
            true,
            true,
            1,
            false,
            WalletEffectCallbackDispositionV1::Applied,
        ),
        FaultCaseV1::ConfirmThenCompensationRequestUnknown => (
            WalletEffectStateV1::RecoveryRequired,
            false,
            false,
            true,
            0,
            true,
            WalletEffectCallbackDispositionV1::Applied,
        ),
        FaultCaseV1::ContradictoryCallback => (
            WalletEffectStateV1::Compensated,
            false,
            false,
            true,
            0,
            false,
            WalletEffectCallbackDispositionV1::Applied,
        ),
    };
    Ok(FaultTraceV1 {
        operation_id: request(1)?.freeze()?.operation_id().to_owned(),
        state,
        capacity_committed,
        capacity_commit_attempted,
        compensation_requested,
        commit_invocations,
        candidate_retained,
        final_disposition,
    })
}
