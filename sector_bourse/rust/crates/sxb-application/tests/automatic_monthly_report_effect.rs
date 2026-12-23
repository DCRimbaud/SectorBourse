//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/automatic_monthly_report_effect.rs
//! Crate：sxb-application
//!
//! 职责：
//!   验证自动月报 Rust 边界只组合现有唯一入账域、月度投影和钱包候选冻结：首次应用才允许一次
//!   宿主月报写入，同载荷重放与编码重载不产生第二次写入，迟到月界仍归属上一关闭周期。
//!
//! 边界与不变量：
//!   测试只使用已提交持仓和收盘价输入，不访问游戏、JNI、文件或正式存档；不构造显式公告、
//!   支付批次或月报宿主写入失败后的新业务恢复协议。
//!
//! 失败语义：
//!   非法月界、提前周期、同周期不同载荷与无效尝试序号必须拒绝且保持生产分红 owner 不变。
//!
//! 最近修改：2026-12-23 05:51:37 +08:00
//! SXB-RUST-FILE-HEADER:END

use sxb_application::{
    AutomaticMonthlyReportEffectErrorCodeV1, AutomaticMonthlyReportEffectOwnerV1,
    AutomaticMonthlyReportOutcomeV1, MonthlyDividendMarkInputV1, MonthlyDividendPositionInputV1,
    WalletEffectDirectionV1, WalletEffectKindV1,
};

fn positions() -> Vec<MonthlyDividendPositionInputV1> {
    vec![
        MonthlyDividendPositionInputV1 {
            instrument_id: "equity:alpha".to_owned(),
            signed_units: 10,
        },
        MonthlyDividendPositionInputV1 {
            instrument_id: "equity:beta".to_owned(),
            signed_units: -5,
        },
    ]
}

fn marks() -> Vec<MonthlyDividendMarkInputV1> {
    vec![
        MonthlyDividendMarkInputV1 {
            instrument_id: "equity:alpha".to_owned(),
            price_raw: 100_000,
        },
        MonthlyDividendMarkInputV1 {
            instrument_id: "equity:beta".to_owned(),
            price_raw: 200_000,
        },
    ]
}

#[test]
fn applied_once_replayed_and_reloaded_without_second_host_write(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut owner = AutomaticMonthlyReportEffectOwnerV1::new("auto-monthly-rust-v1".to_owned())?;
    let first = owner.claim_and_freeze("acct-alpha", 60, true, &positions(), &marks(), 1)?;
    assert_eq!(first.outcome(), AutomaticMonthlyReportOutcomeV1::Applied);
    assert!(first.host_write_required());
    assert_eq!(first.period(), 1);
    assert_eq!(first.reporting_day(), 60);
    assert_eq!(first.candidates().len(), 2);
    assert_eq!(owner.claim_count(), 2);
    assert!(first.candidates().iter().all(|candidate| {
        candidate.kind() == WalletEffectKindV1::MonthlyReportDividend
            && candidate.attempt_number() == 1
    }));
    assert!(first
        .candidates()
        .iter()
        .any(|candidate| candidate.direction() == WalletEffectDirectionV1::DebitWallet));
    assert!(first
        .candidates()
        .iter()
        .any(|candidate| candidate.direction() == WalletEffectDirectionV1::CreditWallet));

    let frozen_hash = owner.state_hash().to_owned();
    let replay = owner.claim_and_freeze("acct-alpha", 60, true, &positions(), &marks(), 1)?;
    assert_eq!(replay.outcome(), AutomaticMonthlyReportOutcomeV1::Replayed);
    assert!(!replay.host_write_required());
    assert!(replay.candidates().is_empty());
    assert_eq!(owner.state_hash(), frozen_hash);

    let encoded = owner.encode_binary()?;
    let mut reloaded = AutomaticMonthlyReportEffectOwnerV1::decode_binary(&encoded)?;
    assert_eq!(reloaded.state_hash(), frozen_hash);
    let after_reload =
        reloaded.claim_and_freeze("acct-alpha", 60, true, &positions(), &marks(), 1)?;
    assert_eq!(
        after_reload.outcome(),
        AutomaticMonthlyReportOutcomeV1::Replayed
    );
    assert!(!after_reload.host_write_required());
    assert!(after_reload.candidates().is_empty());
    assert_eq!(reloaded.state_hash(), frozen_hash);
    Ok(())
}

#[test]
fn late_month_boundary_claim_keeps_previous_period_and_is_reloadable(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut owner = AutomaticMonthlyReportEffectOwnerV1::new("late-month-boundary".to_owned())?;
    let plan = owner.claim_and_freeze("acct-late", 61, true, &positions(), &marks(), 2)?;
    assert_eq!(plan.period(), 1);
    assert_eq!(plan.reporting_day(), 61);
    assert!(plan.host_write_required());
    let claim = owner
        .monthly_claim("acct-late", "equity:alpha", 1)
        .ok_or("missing late monthly report claim")?;
    assert_eq!(claim.record_day(), 61);
    assert_eq!(claim.pay_day(), 61);
    assert_eq!(claim.period(), 1);

    let encoded = owner.encode_binary()?;
    let decoded = AutomaticMonthlyReportEffectOwnerV1::decode_binary(&encoded)?;
    let claim_after_reload = decoded
        .monthly_claim("acct-late", "equity:alpha", 1)
        .ok_or("reloaded late monthly report claim is missing")?;
    assert_eq!(claim_after_reload, claim);
    Ok(())
}

#[test]
fn boundary_conflict_and_invalid_attempt_fail_closed_without_mutation(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut owner = AutomaticMonthlyReportEffectOwnerV1::new("monthly-conflict-v1".to_owned())?;
    let initial_hash = owner.state_hash().to_owned();

    let premature = owner.claim_and_freeze("acct-conflict", 60, false, &positions(), &marks(), 1);
    assert!(matches!(
        premature,
        Err(error)
            if error.code() == AutomaticMonthlyReportEffectErrorCodeV1::ClaimRejected
    ));
    assert_eq!(owner.state_hash(), initial_hash);

    let zero_attempt = owner.claim_and_freeze("acct-conflict", 60, true, &positions(), &marks(), 0);
    assert!(matches!(
        zero_attempt,
        Err(error)
            if error.code() == AutomaticMonthlyReportEffectErrorCodeV1::InvalidAttemptNumber
    ));
    assert_eq!(owner.state_hash(), initial_hash);

    let applied = owner.claim_and_freeze("acct-conflict", 60, true, &positions(), &marks(), 1)?;
    assert!(applied.host_write_required());
    let claimed_hash = owner.state_hash().to_owned();

    let mut changed_marks = marks();
    if let Some(first) = changed_marks.first_mut() {
        first.price_raw = 100_001;
    }
    let conflict =
        owner.claim_and_freeze("acct-conflict", 60, true, &positions(), &changed_marks, 1);
    assert!(matches!(
        conflict,
        Err(error)
            if error.code() == AutomaticMonthlyReportEffectErrorCodeV1::ClaimRejected
    ));
    assert_eq!(owner.state_hash(), claimed_hash);
    assert_eq!(owner.claim_count(), 2);

    let empty = owner.claim_and_freeze("acct-empty", 30, true, &[], &[], 1)?;
    assert_eq!(empty.outcome(), AutomaticMonthlyReportOutcomeV1::Applied);
    assert!(!empty.host_write_required());
    assert!(empty.candidates().is_empty());
    assert_eq!(owner.claim_count(), 2);
    Ok(())
}
