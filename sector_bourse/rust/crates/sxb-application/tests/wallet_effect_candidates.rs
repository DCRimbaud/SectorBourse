//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/wallet_effect_candidates.rs
//! Crate：sxb-application
//!
//! 职责：
//!   验证钱包存取与还款、月报分红、分红支付、费用和终止清偿候选全部落在唯一入账域，且同一
//!   业务键在重试 attempt 间保持幂等 token、载荷变化只改变 requestFingerprint。
//!
//! 边界与不变量：
//!   测试只构造纯 Rust 候选，不写账本、钱包、ABI、文件或游戏状态。
//!
//! 已知风险：
//!   SXB-LIMITATION：本测试锁定候选身份契约，不代表宿主 API 的跨进程持久化去重已经接通。
//!
//! 最近修改：2026-12-20 02:57:02 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::collections::BTreeSet;
use std::error::Error;
use sxb_application::{
    WalletEffectCandidateSourceV1, WalletEffectCandidateV1, WalletEffectDirectionV1,
    WalletEffectErrorCodeV1, WalletEffectKindV1, WALLET_EFFECT_POSTING_DOMAIN_V1,
};
use sxb_types::Money;

const ACCOUNT_ID: &str = "player-wallet";

#[test]
fn wallet_effect_sources_share_one_posting_domain_and_stable_token_across_attempts(
) -> Result<(), Box<dyn Error>> {
    let first = candidates(1, 0)?;
    let second = candidates(2, 0)?;
    let mut kinds = BTreeSet::new();
    let mut business_keys = BTreeSet::new();

    for ((expected_kind, left), (right_kind, right)) in first.iter().zip(second.iter()) {
        assert_eq!(left.kind(), *expected_kind);
        assert_eq!(right_kind, expected_kind);
        assert_eq!(left.posting_domain(), WALLET_EFFECT_POSTING_DOMAIN_V1);
        assert_eq!(right.posting_domain(), WALLET_EFFECT_POSTING_DOMAIN_V1);
        assert_eq!(left.operation_id(), right.operation_id());
        assert_eq!(left.idempotency_token(), right.idempotency_token());
        assert_eq!(left.request_fingerprint(), right.request_fingerprint());
        assert_ne!(left.attempt_id(), right.attempt_id());
        assert!(left.operation_id().starts_with("wallet-op-v1-"));
        assert!(left.idempotency_token().starts_with("wallet-idem-v1-"));
        assert!(left.attempt_id().starts_with("wallet-attempt-v1-"));
        assert!(left.request_fingerprint().starts_with("wallet-request-v1-"));
        assert!(business_keys.insert(left.business_key().to_owned()));
        kinds.insert(left.kind());
    }
    assert_eq!(kinds.len(), 7);
    Ok(())
}

#[test]
fn same_source_with_changed_payload_reuses_token_and_exposes_fingerprint_conflict(
) -> Result<(), Box<dyn Error>> {
    let original = candidates(1, 0)?;
    let changed = candidates(1, 1)?;

    for ((_, left), (_, right)) in original.iter().zip(changed.iter()) {
        assert_eq!(left.operation_id(), right.operation_id());
        assert_eq!(left.idempotency_token(), right.idempotency_token());
        assert_eq!(left.attempt_id(), right.attempt_id());
        assert_eq!(left.kind(), right.kind());
        assert_ne!(left.request_fingerprint(), right.request_fingerprint());
    }
    Ok(())
}

#[test]
fn wallet_saga_reusing_one_intent_identity_for_another_mode_conflicts_without_new_token(
) -> Result<(), Box<dyn Error>> {
    let deposit = WalletEffectCandidateSourceV1::WalletDeposit {
        wallet_intent_id: "wallet-intent-0007".to_owned(),
        account_id: ACCOUNT_ID.to_owned(),
        amount: Money::from_minor_units(50_000),
        attempt_number: 1,
    }
    .into_request()?
    .freeze()?;
    let withdrawal = WalletEffectCandidateSourceV1::WalletWithdrawal {
        wallet_intent_id: "wallet-intent-0007".to_owned(),
        account_id: ACCOUNT_ID.to_owned(),
        amount: Money::from_minor_units(50_000),
        attempt_number: 1,
    }
    .into_request()?
    .freeze()?;

    assert_eq!(deposit.operation_id(), withdrawal.operation_id());
    assert_eq!(deposit.idempotency_token(), withdrawal.idempotency_token());
    assert_ne!(deposit.kind(), withdrawal.kind());
    assert_ne!(
        deposit.request_fingerprint(),
        withdrawal.request_fingerprint()
    );
    Ok(())
}

// 月报分红候选身份必须同时绑定账户、周期与标的；只有载荷方向或金额变化时才保持身份并改变指纹。
#[test]
fn monthly_report_candidate_identity_binds_account_period_and_instrument(
) -> Result<(), Box<dyn Error>> {
    let baseline = monthly_report_candidate(
        "player-wallet-a",
        "dividend-period-000001",
        "eq.alpha",
        WalletEffectDirectionV1::CreditWallet,
        500_000,
        1,
    )?;
    let other_instrument = monthly_report_candidate(
        "player-wallet-a",
        "dividend-period-000001",
        "eq.beta",
        WalletEffectDirectionV1::CreditWallet,
        500_000,
        1,
    )?;
    let other_period = monthly_report_candidate(
        "player-wallet-a",
        "dividend-period-000002",
        "eq.alpha",
        WalletEffectDirectionV1::CreditWallet,
        500_000,
        1,
    )?;
    let other_account = monthly_report_candidate(
        "player-wallet-b",
        "dividend-period-000001",
        "eq.alpha",
        WalletEffectDirectionV1::CreditWallet,
        500_000,
        1,
    )?;

    for distinct in [&other_instrument, &other_period, &other_account] {
        assert_ne!(baseline.business_key(), distinct.business_key());
        assert_ne!(baseline.operation_id(), distinct.operation_id());
        assert_ne!(baseline.idempotency_token(), distinct.idempotency_token());
    }

    let changed_payload = monthly_report_candidate(
        "player-wallet-a",
        "dividend-period-000001",
        "eq.alpha",
        WalletEffectDirectionV1::DebitWallet,
        500_001,
        1,
    )?;
    assert_eq!(baseline.business_key(), changed_payload.business_key());
    assert_eq!(baseline.operation_id(), changed_payload.operation_id());
    assert_eq!(
        baseline.idempotency_token(),
        changed_payload.idempotency_token()
    );
    assert_eq!(baseline.attempt_id(), changed_payload.attempt_id());
    assert_ne!(
        baseline.request_fingerprint(),
        changed_payload.request_fingerprint()
    );
    Ok(())
}

#[test]
fn invalid_candidate_source_components_fail_before_identity_creation() -> Result<(), Box<dyn Error>>
{
    let space = WalletEffectCandidateSourceV1::MonthlyReportDividend {
        period_key: "bad period".to_owned(),
        instrument_id: "eq.long".to_owned(),
        account_id: ACCOUNT_ID.to_owned(),
        direction: WalletEffectDirectionV1::CreditWallet,
        amount: Money::from_minor_units(1_000),
        attempt_number: 1,
    };
    assert_eq!(
        space.into_request().map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::InvalidRequest)
    );

    let oversized = WalletEffectCandidateSourceV1::FeeCharge {
        fee_id: "x".repeat(257),
        account_id: ACCOUNT_ID.to_owned(),
        direction: WalletEffectDirectionV1::DebitWallet,
        amount: Money::from_minor_units(1_000),
        attempt_number: 1,
    };
    assert_eq!(
        oversized.into_request().map_err(|error| error.code()),
        Err(WalletEffectErrorCodeV1::InvalidRequest)
    );
    Ok(())
}

fn candidates(
    attempt_number: u32,
    amount_delta: i64,
) -> Result<Vec<(WalletEffectKindV1, WalletEffectCandidateV1)>, Box<dyn Error>> {
    let amount = |base: i64| Money::from_minor_units(base.saturating_add(amount_delta));
    let sources = [
        (
            WalletEffectKindV1::Deposit,
            WalletEffectCandidateSourceV1::WalletDeposit {
                wallet_intent_id: "wallet-intent-deposit-0001".to_owned(),
                account_id: ACCOUNT_ID.to_owned(),
                amount: amount(100_000),
                attempt_number,
            },
        ),
        (
            WalletEffectKindV1::Withdrawal,
            WalletEffectCandidateSourceV1::WalletWithdrawal {
                wallet_intent_id: "wallet-intent-withdraw-0001".to_owned(),
                account_id: ACCOUNT_ID.to_owned(),
                amount: amount(200_000),
                attempt_number,
            },
        ),
        (
            WalletEffectKindV1::Repayment,
            WalletEffectCandidateSourceV1::WalletRepayment {
                wallet_intent_id: "wallet-intent-repay-0001".to_owned(),
                account_id: ACCOUNT_ID.to_owned(),
                amount: amount(300_000),
                attempt_number,
            },
        ),
        (
            WalletEffectKindV1::MonthlyReportDividend,
            WalletEffectCandidateSourceV1::MonthlyReportDividend {
                period_key: "service-day-000012".to_owned(),
                instrument_id: "equity:aaa".to_owned(),
                account_id: ACCOUNT_ID.to_owned(),
                direction: WalletEffectDirectionV1::CreditWallet,
                amount: amount(400_000),
                attempt_number,
            },
        ),
        (
            WalletEffectKindV1::Dividend,
            WalletEffectCandidateSourceV1::DividendPayment {
                claim_id: "dividend-claim-0001".to_owned(),
                account_id: ACCOUNT_ID.to_owned(),
                direction: WalletEffectDirectionV1::DebitWallet,
                amount: amount(500_000),
                attempt_number,
            },
        ),
        (
            WalletEffectKindV1::Fee,
            WalletEffectCandidateSourceV1::FeeCharge {
                fee_id: "borrow-fee-day-000012".to_owned(),
                account_id: ACCOUNT_ID.to_owned(),
                direction: WalletEffectDirectionV1::DebitWallet,
                amount: amount(600_000),
                attempt_number,
            },
        ),
        (
            WalletEffectKindV1::TerminationSettlement,
            WalletEffectCandidateSourceV1::TerminationSettlement {
                idempotency_key: "termination-settlement-0001".to_owned(),
                account_id: ACCOUNT_ID.to_owned(),
                direction: WalletEffectDirectionV1::CreditWallet,
                amount: amount(700_000),
                attempt_number,
            },
        ),
    ];
    sources
        .into_iter()
        .map(|(kind, source)| Ok((kind, source.into_request()?.freeze()?)))
        .collect()
}

fn monthly_report_candidate(
    account_id: &str,
    period_key: &str,
    instrument_id: &str,
    direction: WalletEffectDirectionV1,
    amount_minor_units: i64,
    attempt_number: u32,
) -> Result<WalletEffectCandidateV1, Box<dyn Error>> {
    Ok(WalletEffectCandidateSourceV1::MonthlyReportDividend {
        period_key: period_key.to_owned(),
        instrument_id: instrument_id.to_owned(),
        account_id: account_id.to_owned(),
        direction,
        amount: Money::from_minor_units(amount_minor_units),
        attempt_number,
    }
    .into_request()?
    .freeze()?)
}
