//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/monthly_dividend_wallet_candidates.rs
//! Crate：sxb-application
//!
//! 职责：
//!   将已提交的月度模拟股息投影逐非零行转换为冻结的钱包副作用候选批次，多头应收记为贷记玩家
//!   钱包、空头应付记为借记玩家钱包，并保持全部候选处于唯一主账入账域。
//!
//! 边界与不变量：
//!   只校验生产投影、构造生产候选来源并复用 `into_request` 与 `freeze` 派生稳定身份，不复制
//!   operationId、幂等 token、attemptId 或请求指纹算法；输入行顺序不决定批次顺序，批次按冻结
//!   候选的稳定业务键排序。每一条非零投影行都必须生成金额完全一致的候选，重复、零或不一致行
//!   以及投影总计失配均整体 fail closed，不产生部分批次。
//!
//! 失败语义：
//!   身份字段无效、重复行、零行、方向与金额不一致、金额合计溢出、投影总计不一致或生产候选
//!   冻结失败时返回错误，不写账本、磁盘、JNI 或宿主 API。
//!
//! 已知风险：
//!   SXB-LIMITATION：本模块只冻结候选，尚未接入真实宿主钱包动作与跨进程结果确认。
//!
//! 最近修改：2026-12-20 16:12:49 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::collections::BTreeSet;
use std::error::Error;
use std::fmt::{Display, Formatter};

use sxb_types::Money;

use crate::{
    MonthlyDividendIncomeProjectionV1, WalletEffectCandidateSourceV1, WalletEffectCandidateV1,
    WalletEffectDirectionV1,
};

const MAX_PERIOD_KEY_BYTES: usize = 256;
const MAX_ACCOUNT_ID_BYTES: usize = 128;

/// 月度股息钱包候选批次的稳定拒绝原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MonthlyDividendWalletCandidateErrorV1 {
    /// 月报周期键为空、过长或含不可见 ASCII 字节。
    InvalidPeriodKey,
    /// 外部钱包账户标识为空、过长或含不可见 ASCII 字节。
    InvalidAccountId,
    /// 尝试序号为零或无效。
    InvalidAttemptNumber,
    /// 投影中出现同一稳定业务身份的多条候选行。
    DuplicateLine,
    /// 投影行持仓或金额为零。
    ZeroLine,
    /// 投影行金额为负，或多空方向与带符号持仓不一致。
    InconsistentLine,
    /// 多头或空头金额合计超出 `i64` 最小货币单位范围。
    AmountOverflow,
    /// 投影总计与逐行金额合计不一致。
    InconsistentTotals,
    /// 生产候选来源或冻结链路拒绝了投影行。
    CandidateFreezeFailed,
}

impl MonthlyDividendWalletCandidateErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidPeriodKey => "SXB-MONTHLY-DIVIDEND-WALLET-PERIOD",
            Self::InvalidAccountId => "SXB-MONTHLY-DIVIDEND-WALLET-ACCOUNT",
            Self::InvalidAttemptNumber => "SXB-MONTHLY-DIVIDEND-WALLET-ATTEMPT",
            Self::DuplicateLine => "SXB-MONTHLY-DIVIDEND-WALLET-DUPLICATE",
            Self::ZeroLine => "SXB-MONTHLY-DIVIDEND-WALLET-ZERO",
            Self::InconsistentLine => "SXB-MONTHLY-DIVIDEND-WALLET-LINE",
            Self::AmountOverflow => "SXB-MONTHLY-DIVIDEND-WALLET-AMOUNT",
            Self::InconsistentTotals => "SXB-MONTHLY-DIVIDEND-WALLET-TOTAL",
            Self::CandidateFreezeFailed => "SXB-MONTHLY-DIVIDEND-WALLET-FREEZE",
        }
    }
}

impl Display for MonthlyDividendWalletCandidateErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(self.diagnostic_code())
    }
}

impl Error for MonthlyDividendWalletCandidateErrorV1 {}

/// 将已提交月度模拟股息投影冻结为全部处于唯一主账入账域的候选批次。
///
/// `period_key` 与 `account_id` 共同限定每行 `instrument_id` 的稳定业务身份；同一业务项跨
/// attempt 沿用生产冻结链的 operationId 与幂等 token，仅更换 attemptId。输出按冻结候选的
/// 稳定业务键升序排列，且逐行金额合计必须与投影的应收、应付和净额完全一致。
pub fn freeze_monthly_dividend_wallet_candidates(
    projection: &MonthlyDividendIncomeProjectionV1,
    period_key: &str,
    account_id: &str,
    attempt_number: u32,
) -> Result<Vec<WalletEffectCandidateV1>, MonthlyDividendWalletCandidateErrorV1> {
    if !is_visible_ascii(period_key, MAX_PERIOD_KEY_BYTES) {
        return Err(MonthlyDividendWalletCandidateErrorV1::InvalidPeriodKey);
    }
    if !is_visible_ascii(account_id, MAX_ACCOUNT_ID_BYTES) {
        return Err(MonthlyDividendWalletCandidateErrorV1::InvalidAccountId);
    }
    if attempt_number == 0 {
        return Err(MonthlyDividendWalletCandidateErrorV1::InvalidAttemptNumber);
    }

    let mut seen_instruments = BTreeSet::new();
    let mut total_income = Money::zero();
    let mut total_upkeep = Money::zero();
    let mut candidates = Vec::with_capacity(projection.lines.len());

    for line in &projection.lines {
        if line.signed_units == 0 || line.amount_minor_units == 0 {
            return Err(MonthlyDividendWalletCandidateErrorV1::ZeroLine);
        }
        if line.amount_minor_units < 0 || line.payable != (line.signed_units < 0) {
            return Err(MonthlyDividendWalletCandidateErrorV1::InconsistentLine);
        }
        if !seen_instruments.insert(line.instrument_id.as_str()) {
            return Err(MonthlyDividendWalletCandidateErrorV1::DuplicateLine);
        }

        let amount = Money::from_minor_units(line.amount_minor_units);
        let direction = if line.payable {
            total_upkeep = total_upkeep
                .checked_add(amount)
                .map_err(|_| MonthlyDividendWalletCandidateErrorV1::AmountOverflow)?;
            WalletEffectDirectionV1::DebitWallet
        } else {
            total_income = total_income
                .checked_add(amount)
                .map_err(|_| MonthlyDividendWalletCandidateErrorV1::AmountOverflow)?;
            WalletEffectDirectionV1::CreditWallet
        };
        let source = WalletEffectCandidateSourceV1::MonthlyReportDividend {
            period_key: period_key.to_owned(),
            instrument_id: line.instrument_id.clone(),
            account_id: account_id.to_owned(),
            direction,
            amount,
            attempt_number,
        };
        let request = source
            .into_request()
            .map_err(|_| MonthlyDividendWalletCandidateErrorV1::CandidateFreezeFailed)?;
        let candidate = request
            .freeze()
            .map_err(|_| MonthlyDividendWalletCandidateErrorV1::CandidateFreezeFailed)?;
        candidates.push(candidate);
    }

    let net = total_income
        .checked_sub(total_upkeep)
        .map_err(|_| MonthlyDividendWalletCandidateErrorV1::AmountOverflow)?;
    if projection.total_income_minor_units != total_income.minor_units()
        || projection.total_upkeep_minor_units != total_upkeep.minor_units()
        || projection.net_minor_units != net.minor_units()
    {
        return Err(MonthlyDividendWalletCandidateErrorV1::InconsistentTotals);
    }

    candidates.sort_unstable_by(|left, right| left.business_key().cmp(right.business_key()));
    Ok(candidates)
}

fn is_visible_ascii(value: &str, maximum_bytes: usize) -> bool {
    !value.is_empty()
        && value.len() <= maximum_bytes
        && value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
}
