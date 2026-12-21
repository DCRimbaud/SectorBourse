//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/monthly_dividend_wallet_candidates.rs
//! Crate：sxb-application
//!
//! 职责：
//!   验证生产月度模拟股息投影冻结为钱包候选批次时的多空方向、精确金额、确定性排序、跨
//!   attempt 稳定身份，以及重复、零、不一致、溢出和冻结失败路径的整体拒绝。
//!
//! 边界与不变量：
//!   测试只使用 Rust 生产投影与候选类型，不写账本、磁盘、JNI 或宿主状态；期望候选直接复用
//!   生产 `WalletEffectCandidateSourceV1::MonthlyReportDividend` 冻结链。
//!
//! 已知风险：
//!   SXB-LIMITATION：本测试不证明真实宿主钱包动作和跨进程回调时序。
//!
//! 最近修改：2026-12-20 16:12:49 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::collections::BTreeSet;
use std::error::Error;

use sxb_application::{
    default_monthly_dividend_income_projection, freeze_monthly_dividend_wallet_candidates,
    MonthlyDividendIncomeLineV1, MonthlyDividendIncomeProjectionV1, MonthlyDividendMarkInputV1,
    MonthlyDividendPositionInputV1, MonthlyDividendWalletCandidateErrorV1,
    WalletEffectCandidateSourceV1, WalletEffectCandidateV1, WalletEffectDirectionV1,
    WalletEffectKindV1, DEFAULT_MONTHLY_DIVIDEND_YIELD_PPM, MONTHLY_DIVIDEND_INCOME_POLICY_VERSION,
    WALLET_EFFECT_POSTING_DOMAIN_V1,
};
use sxb_types::Money;

const PERIOD_KEY: &str = "service-day-000012";
const ACCOUNT_ID: &str = "player-wallet";

#[test]
fn mixed_long_and_short_projection_freezes_exact_candidates_in_business_order(
) -> Result<(), Box<dyn Error>> {
    let projection = mixed_projection()?;
    assert_eq!(projection.lines.len(), 2);

    let actual = freeze_monthly_dividend_wallet_candidates(&projection, PERIOD_KEY, ACCOUNT_ID, 1)?;
    let alpha = expected_candidate(
        "eq.alpha",
        WalletEffectDirectionV1::CreditWallet,
        100_000_000,
        1,
    )?;
    let beta = expected_candidate(
        "eq.beta",
        WalletEffectDirectionV1::DebitWallet,
        20_000_000,
        1,
    )?;
    let mut expected = vec![alpha.clone(), beta.clone()];
    expected.sort_unstable_by(|left, right| left.business_key().cmp(right.business_key()));

    assert_eq!(actual, expected);
    assert_eq!(actual.len(), projection.lines.len());
    assert!(actual
        .windows(2)
        .all(|window| window[0].business_key() <= window[1].business_key()));
    assert!(actual.iter().any(|candidate| candidate == &alpha));
    assert!(actual.iter().any(|candidate| candidate == &beta));
    assert_eq!(alpha.posting_domain(), WALLET_EFFECT_POSTING_DOMAIN_V1);
    assert_eq!(beta.posting_domain(), WALLET_EFFECT_POSTING_DOMAIN_V1);
    assert_eq!(alpha.kind(), WalletEffectKindV1::MonthlyReportDividend);
    assert_eq!(beta.kind(), WalletEffectKindV1::MonthlyReportDividend);
    assert_eq!(alpha.direction(), WalletEffectDirectionV1::CreditWallet);
    assert_eq!(beta.direction(), WalletEffectDirectionV1::DebitWallet);
    assert_eq!(alpha.account_id(), ACCOUNT_ID);
    assert_eq!(beta.account_id(), ACCOUNT_ID);
    assert_eq!(alpha.amount(), Money::from_minor_units(100_000_000));
    assert_eq!(beta.amount(), Money::from_minor_units(20_000_000));
    assert_eq!(
        actual
            .iter()
            .map(WalletEffectCandidateV1::business_key)
            .collect::<BTreeSet<_>>()
            .len(),
        2
    );
    Ok(())
}

// 固定 seed 批次必须逐行保持方向与正金额语义，多空合计和净额闭合，并在总计被篡改时整体拒绝。
#[test]
fn monthly_dividend_fixed_seed_batches_close_direction_amount_and_totals(
) -> Result<(), Box<dyn Error>> {
    for seed in 0_u64..24 {
        let mut rng = FixedSeedRngV1::new(seed ^ 0x6d6f_6e74_686c_7901);
        let line_count = usize::try_from(
            rng.bounded(8)?
                .checked_add(1)
                .ok_or("line count overflow")?,
        )?;
        let mut positions = Vec::with_capacity(line_count);
        let mut marks = Vec::with_capacity(line_count);
        for index in 0..line_count {
            let instrument_id = format!("eq.property.{seed:02x}.{index:02x}");
            let magnitude = i64::try_from(
                rng.bounded(10_000)?
                    .checked_add(1)
                    .ok_or("position magnitude overflow")?,
            )?;
            let signed_units = if rng.bounded(2)? == 0 {
                magnitude
            } else {
                magnitude
                    .checked_neg()
                    .ok_or("position negation overflow")?
            };
            let price_raw = i64::try_from(
                rng.bounded(20_000_000)?
                    .checked_add(100_000)
                    .ok_or("mark overflow")?,
            )?;
            positions.push(MonthlyDividendPositionInputV1 {
                instrument_id: instrument_id.clone(),
                signed_units,
            });
            marks.push(MonthlyDividendMarkInputV1 {
                instrument_id,
                price_raw,
            });
        }

        let projection = default_monthly_dividend_income_projection(&positions, &marks)
            .map_err(|error| error.diagnostic_code().to_owned())?;
        let attempt_number = u32::try_from(
            seed.checked_rem(5)
                .ok_or("attempt remainder overflow")?
                .checked_add(1)
                .ok_or("attempt overflow")?,
        )?;
        let actual = freeze_monthly_dividend_wallet_candidates(
            &projection,
            PERIOD_KEY,
            ACCOUNT_ID,
            attempt_number,
        )?;
        let replay = freeze_monthly_dividend_wallet_candidates(
            &projection,
            PERIOD_KEY,
            ACCOUNT_ID,
            attempt_number,
        )?;
        assert_eq!(actual, replay);
        assert_eq!(actual.len(), projection.lines.len());

        let mut expected = Vec::with_capacity(projection.lines.len());
        let mut business_keys = BTreeSet::new();
        let mut income = Money::zero();
        let mut upkeep = Money::zero();
        for line in &projection.lines {
            assert_ne!(line.signed_units, 0);
            assert!(line.amount_minor_units > 0);
            assert_eq!(line.payable, line.signed_units < 0);
            let direction = if line.payable {
                WalletEffectDirectionV1::DebitWallet
            } else {
                WalletEffectDirectionV1::CreditWallet
            };
            let amount = Money::from_minor_units(line.amount_minor_units);
            if line.payable {
                upkeep = upkeep.checked_add(amount)?;
            } else {
                income = income.checked_add(amount)?;
            }
            let candidate = WalletEffectCandidateSourceV1::MonthlyReportDividend {
                period_key: PERIOD_KEY.to_owned(),
                instrument_id: line.instrument_id.clone(),
                account_id: ACCOUNT_ID.to_owned(),
                direction,
                amount,
                attempt_number,
            }
            .into_request()?
            .freeze()?;
            assert_eq!(candidate.kind(), WalletEffectKindV1::MonthlyReportDividend);
            assert_eq!(candidate.direction(), direction);
            assert_eq!(candidate.amount(), amount);
            assert_eq!(candidate.account_id(), ACCOUNT_ID);
            assert_eq!(candidate.attempt_number(), attempt_number);
            assert_eq!(candidate.posting_domain(), WALLET_EFFECT_POSTING_DOMAIN_V1);
            assert!(business_keys.insert(candidate.business_key().to_owned()));
            expected.push(candidate);
        }
        expected.sort_unstable_by(|left, right| left.business_key().cmp(right.business_key()));
        assert_eq!(actual, expected);
        assert!(actual
            .windows(2)
            .all(|window| window[0].business_key() <= window[1].business_key()));

        let net = income.checked_sub(upkeep)?;
        assert_eq!(projection.total_income_minor_units, income.minor_units());
        assert_eq!(projection.total_upkeep_minor_units, upkeep.minor_units());
        assert_eq!(projection.net_minor_units, net.minor_units());

        let mut reversed = projection.clone();
        reversed.lines.reverse();
        assert_eq!(
            freeze_monthly_dividend_wallet_candidates(
                &reversed,
                PERIOD_KEY,
                ACCOUNT_ID,
                attempt_number
            )?,
            actual
        );

        let mut wrong_income = projection.clone();
        wrong_income.total_income_minor_units = wrong_income
            .total_income_minor_units
            .checked_add(1)
            .ok_or("income total overflow")?;
        assert_eq!(
            freeze_monthly_dividend_wallet_candidates(
                &wrong_income,
                PERIOD_KEY,
                ACCOUNT_ID,
                attempt_number
            ),
            Err(MonthlyDividendWalletCandidateErrorV1::InconsistentTotals)
        );
        let mut wrong_upkeep = projection.clone();
        wrong_upkeep.total_upkeep_minor_units = wrong_upkeep
            .total_upkeep_minor_units
            .checked_add(1)
            .ok_or("upkeep total overflow")?;
        assert_eq!(
            freeze_monthly_dividend_wallet_candidates(
                &wrong_upkeep,
                PERIOD_KEY,
                ACCOUNT_ID,
                attempt_number
            ),
            Err(MonthlyDividendWalletCandidateErrorV1::InconsistentTotals)
        );
        let mut wrong_net = projection;
        wrong_net.net_minor_units = wrong_net
            .net_minor_units
            .checked_add(1)
            .ok_or("net total overflow")?;
        assert_eq!(
            freeze_monthly_dividend_wallet_candidates(
                &wrong_net,
                PERIOD_KEY,
                ACCOUNT_ID,
                attempt_number
            ),
            Err(MonthlyDividendWalletCandidateErrorV1::InconsistentTotals)
        );
    }
    Ok(())
}

#[test]
fn input_line_order_does_not_change_frozen_batch() -> Result<(), Box<dyn Error>> {
    let projection = mixed_projection()?;
    let mut reversed = projection.clone();
    reversed.lines.reverse();

    let forward =
        freeze_monthly_dividend_wallet_candidates(&projection, PERIOD_KEY, ACCOUNT_ID, 3)?;
    let from_reversed =
        freeze_monthly_dividend_wallet_candidates(&reversed, PERIOD_KEY, ACCOUNT_ID, 3)?;
    assert_eq!(forward, from_reversed);
    assert!(forward
        .windows(2)
        .all(|window| window[0].business_key() <= window[1].business_key()));
    Ok(())
}

#[test]
fn attempts_keep_operation_and_idempotency_while_replacing_attempt_id() -> Result<(), Box<dyn Error>>
{
    let projection = mixed_projection()?;
    let first = freeze_monthly_dividend_wallet_candidates(&projection, PERIOD_KEY, ACCOUNT_ID, 1)?;
    let second = freeze_monthly_dividend_wallet_candidates(&projection, PERIOD_KEY, ACCOUNT_ID, 2)?;

    assert_eq!(first.len(), second.len());
    for (left, right) in first.iter().zip(second.iter()) {
        assert_eq!(left.business_key(), right.business_key());
        assert_eq!(left.operation_id(), right.operation_id());
        assert_eq!(left.idempotency_token(), right.idempotency_token());
        assert_eq!(left.request_fingerprint(), right.request_fingerprint());
        assert_ne!(left.attempt_id(), right.attempt_id());
        assert_eq!(left.amount(), right.amount());
        assert_eq!(left.direction(), right.direction());
    }
    Ok(())
}

#[test]
fn changed_payload_and_direction_reuse_identity_and_expose_fingerprint(
) -> Result<(), Box<dyn Error>> {
    let long = single_instrument_projection(1, 500_000)?;
    let changed_amount = single_instrument_projection(1, 501_000)?;
    let short = single_instrument_projection(-1, 500_000)?;

    let long_batch = freeze_monthly_dividend_wallet_candidates(&long, PERIOD_KEY, ACCOUNT_ID, 1)?;
    let changed_batch =
        freeze_monthly_dividend_wallet_candidates(&changed_amount, PERIOD_KEY, ACCOUNT_ID, 1)?;
    let short_batch = freeze_monthly_dividend_wallet_candidates(&short, PERIOD_KEY, ACCOUNT_ID, 1)?;
    let long_candidate = single_candidate(&long_batch)?;
    let changed_candidate = single_candidate(&changed_batch)?;
    let short_candidate = single_candidate(&short_batch)?;

    assert_eq!(
        long_candidate.business_key(),
        changed_candidate.business_key()
    );
    assert_eq!(
        long_candidate.business_key(),
        short_candidate.business_key()
    );
    assert_eq!(
        long_candidate.operation_id(),
        changed_candidate.operation_id()
    );
    assert_eq!(
        long_candidate.operation_id(),
        short_candidate.operation_id()
    );
    assert_eq!(
        long_candidate.idempotency_token(),
        changed_candidate.idempotency_token()
    );
    assert_eq!(
        long_candidate.idempotency_token(),
        short_candidate.idempotency_token()
    );
    assert_eq!(long_candidate.attempt_id(), changed_candidate.attempt_id());
    assert_eq!(long_candidate.amount(), Money::from_minor_units(500));
    assert_eq!(changed_candidate.amount(), Money::from_minor_units(501));
    assert_eq!(short_candidate.amount(), Money::from_minor_units(500));
    assert_eq!(
        long_candidate.direction(),
        WalletEffectDirectionV1::CreditWallet
    );
    assert_eq!(
        short_candidate.direction(),
        WalletEffectDirectionV1::DebitWallet
    );
    assert_ne!(
        long_candidate.request_fingerprint(),
        changed_candidate.request_fingerprint()
    );
    assert_ne!(
        long_candidate.request_fingerprint(),
        short_candidate.request_fingerprint()
    );
    Ok(())
}

#[test]
fn empty_projection_succeeds_but_invalid_identity_inputs_fail_closed() -> Result<(), Box<dyn Error>>
{
    let empty = projection_from_positions(&[], &[])?;
    assert_eq!(
        freeze_monthly_dividend_wallet_candidates(&empty, PERIOD_KEY, ACCOUNT_ID, 1)?,
        Vec::<WalletEffectCandidateV1>::new()
    );

    for account_id in ["", "bad account", "bad\taccount"] {
        assert_eq!(
            freeze_monthly_dividend_wallet_candidates(&empty, PERIOD_KEY, account_id, 1),
            Err(MonthlyDividendWalletCandidateErrorV1::InvalidAccountId)
        );
    }
    let oversized_account = "a".repeat(129);
    assert_eq!(
        freeze_monthly_dividend_wallet_candidates(&empty, PERIOD_KEY, &oversized_account, 1),
        Err(MonthlyDividendWalletCandidateErrorV1::InvalidAccountId)
    );
    for period_key in ["", "bad period"] {
        assert_eq!(
            freeze_monthly_dividend_wallet_candidates(&empty, period_key, ACCOUNT_ID, 1),
            Err(MonthlyDividendWalletCandidateErrorV1::InvalidPeriodKey)
        );
    }
    assert_eq!(
        freeze_monthly_dividend_wallet_candidates(&empty, PERIOD_KEY, ACCOUNT_ID, 0),
        Err(MonthlyDividendWalletCandidateErrorV1::InvalidAttemptNumber)
    );
    Ok(())
}

#[test]
fn duplicate_zero_and_inconsistent_lines_fail_closed() -> Result<(), Box<dyn Error>> {
    let base = mixed_projection()?;

    let mut duplicate = base.clone();
    let duplicate_line = duplicate.lines[0].clone();
    duplicate.lines.push(duplicate_line);
    assert_eq!(
        freeze_monthly_dividend_wallet_candidates(&duplicate, PERIOD_KEY, ACCOUNT_ID, 1),
        Err(MonthlyDividendWalletCandidateErrorV1::DuplicateLine)
    );

    let mut zero_amount = base.clone();
    zero_amount.lines[0].amount_minor_units = 0;
    assert_eq!(
        freeze_monthly_dividend_wallet_candidates(&zero_amount, PERIOD_KEY, ACCOUNT_ID, 1),
        Err(MonthlyDividendWalletCandidateErrorV1::ZeroLine)
    );

    let mut zero_units = base.clone();
    zero_units.lines[0].signed_units = 0;
    assert_eq!(
        freeze_monthly_dividend_wallet_candidates(&zero_units, PERIOD_KEY, ACCOUNT_ID, 1),
        Err(MonthlyDividendWalletCandidateErrorV1::ZeroLine)
    );

    let mut wrong_direction = base.clone();
    wrong_direction.lines[0].payable = !wrong_direction.lines[0].payable;
    assert_eq!(
        freeze_monthly_dividend_wallet_candidates(&wrong_direction, PERIOD_KEY, ACCOUNT_ID, 1),
        Err(MonthlyDividendWalletCandidateErrorV1::InconsistentLine)
    );

    let mut negative_amount = base;
    negative_amount.lines[0].amount_minor_units = -1;
    assert_eq!(
        freeze_monthly_dividend_wallet_candidates(&negative_amount, PERIOD_KEY, ACCOUNT_ID, 1),
        Err(MonthlyDividendWalletCandidateErrorV1::InconsistentLine)
    );
    Ok(())
}

#[test]
fn amount_overflow_and_inconsistent_totals_fail_closed() -> Result<(), Box<dyn Error>> {
    let overflow = MonthlyDividendIncomeProjectionV1 {
        policy_version: MONTHLY_DIVIDEND_INCOME_POLICY_VERSION.to_owned(),
        monthly_yield_ppm: DEFAULT_MONTHLY_DIVIDEND_YIELD_PPM,
        lines: vec![
            overflow_line("eq.overflow.a"),
            overflow_line("eq.overflow.b"),
        ],
        total_income_minor_units: i64::MAX,
        total_upkeep_minor_units: 0,
        net_minor_units: i64::MAX,
    };
    assert_eq!(
        freeze_monthly_dividend_wallet_candidates(&overflow, PERIOD_KEY, ACCOUNT_ID, 1),
        Err(MonthlyDividendWalletCandidateErrorV1::AmountOverflow)
    );

    let mut changed_total = mixed_projection()?;
    changed_total.net_minor_units = 0;
    assert_eq!(
        freeze_monthly_dividend_wallet_candidates(&changed_total, PERIOD_KEY, ACCOUNT_ID, 1),
        Err(MonthlyDividendWalletCandidateErrorV1::InconsistentTotals)
    );

    let mut missing_line = mixed_projection()?;
    assert!(missing_line.lines.pop().is_some());
    assert_eq!(
        freeze_monthly_dividend_wallet_candidates(&missing_line, PERIOD_KEY, ACCOUNT_ID, 1),
        Err(MonthlyDividendWalletCandidateErrorV1::InconsistentTotals)
    );
    Ok(())
}

#[test]
fn candidate_freeze_failure_is_not_silently_skipped() -> Result<(), Box<dyn Error>> {
    let mut projection = single_instrument_projection(1, 500_000)?;
    projection.lines[0].instrument_id = "bad instrument".to_owned();

    assert_eq!(
        freeze_monthly_dividend_wallet_candidates(&projection, PERIOD_KEY, ACCOUNT_ID, 1),
        Err(MonthlyDividendWalletCandidateErrorV1::CandidateFreezeFailed)
    );
    Ok(())
}

fn mixed_projection() -> Result<MonthlyDividendIncomeProjectionV1, Box<dyn Error>> {
    projection_from_positions(
        &[("eq.alpha", 10_000), ("eq.beta", -2_500), ("eq.zero", 0)],
        &[("eq.alpha", 10_000_000), ("eq.beta", 8_000_000)],
    )
}

fn single_instrument_projection(
    signed_units: i64,
    mark_raw: i64,
) -> Result<MonthlyDividendIncomeProjectionV1, Box<dyn Error>> {
    projection_from_positions(&[("eq.alpha", signed_units)], &[("eq.alpha", mark_raw)])
}

fn projection_from_positions(
    positions: &[(&str, i64)],
    marks: &[(&str, i64)],
) -> Result<MonthlyDividendIncomeProjectionV1, Box<dyn Error>> {
    let positions = positions
        .iter()
        .map(
            |(instrument_id, signed_units)| MonthlyDividendPositionInputV1 {
                instrument_id: (*instrument_id).to_owned(),
                signed_units: *signed_units,
            },
        )
        .collect::<Vec<_>>();
    let marks = marks
        .iter()
        .map(|(instrument_id, price_raw)| MonthlyDividendMarkInputV1 {
            instrument_id: (*instrument_id).to_owned(),
            price_raw: *price_raw,
        })
        .collect::<Vec<_>>();
    Ok(
        default_monthly_dividend_income_projection(&positions, &marks)
            .map_err(|error| error.diagnostic_code().to_owned())?,
    )
}

fn expected_candidate(
    instrument_id: &str,
    direction: WalletEffectDirectionV1,
    amount_minor_units: i64,
    attempt_number: u32,
) -> Result<WalletEffectCandidateV1, Box<dyn Error>> {
    Ok(WalletEffectCandidateSourceV1::MonthlyReportDividend {
        period_key: PERIOD_KEY.to_owned(),
        instrument_id: instrument_id.to_owned(),
        account_id: ACCOUNT_ID.to_owned(),
        direction,
        amount: Money::from_minor_units(amount_minor_units),
        attempt_number,
    }
    .into_request()?
    .freeze()?)
}

fn single_candidate(
    candidates: &[WalletEffectCandidateV1],
) -> Result<&WalletEffectCandidateV1, Box<dyn Error>> {
    let mut iter = candidates.iter();
    let candidate = iter.next().ok_or("missing candidate")?;
    if iter.next().is_some() {
        return Err("unexpected extra candidate".into());
    }
    Ok(candidate)
}

fn overflow_line(instrument_id: &str) -> MonthlyDividendIncomeLineV1 {
    MonthlyDividendIncomeLineV1 {
        instrument_id: instrument_id.to_owned(),
        signed_units: 1,
        clean_mark_raw: 1,
        amount_minor_units: i64::MAX,
        payable: false,
    }
}

/// 测试专用的固定 seed SplitMix64，只生成可重复序列，不读取系统随机源。
struct FixedSeedRngV1 {
    state: u64,
}

impl FixedSeedRngV1 {
    const GAMMA: u64 = 0x9e37_79b9_7f4a_7c15;

    const fn new(seed: u64) -> Self {
        Self { state: seed }
    }

    fn bounded(&mut self, upper: u64) -> Result<u64, Box<dyn Error>> {
        if upper == 0 {
            return Err("bounded generator upper limit must be nonzero".into());
        }
        Ok(self.next_u64() % upper)
    }

    fn next_u64(&mut self) -> u64 {
        self.state = self.state.wrapping_add(Self::GAMMA);
        let mut value = self.state;
        value = (value ^ (value >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        value = (value ^ (value >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        value ^ (value >> 31)
    }
}
