//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/automatic_monthly_report_effect.rs
//! Crate：sxb-application
//!
//! 职责：
//!   组合已冻结的自动月报投影、`DividendRuntimeOwnerV1` 唯一入账域 claim 与
//!   `WalletEffectCandidateSourceV1::MonthlyReportDividend` 候选冻结，给出仅由 Rust 权威状态
//!   派生的月报宿主动作计划。
//!
//! 边界与不变量：
//!   只有域 claim 首次 `Applied` 且投影存在非零金额行时，调用方才能获得需要执行一次宿主
//!   `MonthlyReport` 写入的冻结候选；相同载荷重放返回 `Replayed` 且不产生第二次写动作，
//!   同周期不同载荷、提前/迟到但非法月界和候选冻结失败均整体拒绝且不修改 owner。模块不拥有
//!   原版 `MonthlyReport`、钱包余额或第二套账本，也不定义宿主写入失败后的新恢复合同。
//!
//! 失败语义：
//!   投影、claim 或候选冻结任一失败时仅在克隆态尝试，失败不发布半成品状态；领域 claim 与
//!   月报投影使用同一份已提交输入，避免 Java 或仿真层重新推导金额、周期和方向。
//!
//! 线程与生命周期：
//!   纯 Rust 值对象，由单个 owner 线程独占；无全局状态、文件、系统时间、JNI 或游戏对象。
//!
//! 已知风险：
//!   SXB-LIMITATION：原版 `MonthlyReport` 的 Java 物理写入失败、补偿与幂等重写协议属于 B02
//!   未冻结合同；本模块只冻结“哪些结果允许写一次”的 Rust 边界，不补写该协议。
//!
//! 最近修改：2026-12-23 05:51:37 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::error::Error;
use std::fmt::{Display, Formatter};

use sxb_corporate::{
    decode_dividend_runtime_snapshot_binary, encode_dividend_runtime_snapshot_binary,
    DividendIncomeDomainKindV1, DividendMonthlyReportClaimLineV1, DividendRuntimeError,
    DividendRuntimeOutcomeV1, DividendRuntimeOwnerV1,
};

use crate::{
    default_monthly_dividend_income_projection, freeze_monthly_dividend_wallet_candidates,
    MonthlyDividendIncomeProjectionV1, MonthlyDividendMarkInputV1, MonthlyDividendPositionInputV1,
    WalletEffectCandidateV1,
};

const PERIOD_KEY_PREFIX: &str = "dividend-period-";

/// 自动月报 Rust 边界拒绝类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AutomaticMonthlyReportEffectErrorCodeV1 {
    /// 分红运行时标识或内部状态无效。
    InvalidRuntime,
    /// 钱包效果尝试序号无效。
    InvalidAttemptNumber,
    /// 已提交持仓与收盘价投影失败。
    ProjectionRejected,
    /// 唯一入账域 claim 拒绝当前周期输入。
    ClaimRejected,
    /// 首次应用后的钱包候选冻结失败。
    CandidateFreezeRejected,
    /// 分红运行时快照无法按当前规范编码。
    StateEncoding,
    /// 分红运行时快照未知、损坏或非规范。
    StateDecoding,
}

impl AutomaticMonthlyReportEffectErrorCodeV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidRuntime => "SXB-AUTO-MONTHLY-REPORT-RUNTIME",
            Self::InvalidAttemptNumber => "SXB-AUTO-MONTHLY-REPORT-ATTEMPT",
            Self::ProjectionRejected => "SXB-AUTO-MONTHLY-REPORT-PROJECTION",
            Self::ClaimRejected => "SXB-AUTO-MONTHLY-REPORT-CLAIM",
            Self::CandidateFreezeRejected => "SXB-AUTO-MONTHLY-REPORT-CANDIDATE",
            Self::StateEncoding => "SXB-AUTO-MONTHLY-REPORT-ENCODE",
            Self::StateDecoding => "SXB-AUTO-MONTHLY-REPORT-DECODE",
        }
    }
}

/// 自动月报 Rust 边界的有界结构化错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AutomaticMonthlyReportEffectErrorV1 {
    code: AutomaticMonthlyReportEffectErrorCodeV1,
    diagnostic: String,
}

impl AutomaticMonthlyReportEffectErrorV1 {
    fn new(code: AutomaticMonthlyReportEffectErrorCodeV1, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定拒绝类别。
    #[must_use]
    pub const fn code(&self) -> AutomaticMonthlyReportEffectErrorCodeV1 {
        self.code
    }

    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(&self) -> &'static str {
        self.code.diagnostic_code()
    }

    /// 返回底层诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for AutomaticMonthlyReportEffectErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{}: {}", self.diagnostic_code(), self.diagnostic)
    }
}

impl Error for AutomaticMonthlyReportEffectErrorV1 {}

/// 自动月报唯一入账域冻结结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AutomaticMonthlyReportOutcomeV1 {
    /// 首次冻结该账户月度周期的月报入账域。
    Applied,
    /// 相同周期与载荷已冻结，禁止再次执行宿主月报写入。
    Replayed,
}

impl AutomaticMonthlyReportOutcomeV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Applied => "APPLIED",
            Self::Replayed => "REPLAYED",
        }
    }
}

/// 已冻结月报域 claim 的只读投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AutomaticMonthlyReportClaimViewV1 {
    account_id: String,
    instrument_id: String,
    period: u64,
    record_day: u64,
    pay_day: u64,
    signed_units: i64,
    clean_mark_raw: i64,
    amount_minor_units: i64,
    payable: bool,
    policy_version: String,
    payload_hash: String,
}

impl AutomaticMonthlyReportClaimViewV1 {
    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回零起算月度周期。
    #[must_use]
    pub const fn period(&self) -> u64 {
        self.period
    }

    /// 返回记录日与月报结算归属日。
    #[must_use]
    pub const fn record_day(&self) -> u64 {
        self.record_day
    }

    /// 返回月报归属日。
    #[must_use]
    pub const fn pay_day(&self) -> u64 {
        self.pay_day
    }

    /// 返回带符号净持仓。
    #[must_use]
    pub const fn signed_units(&self) -> i64 {
        self.signed_units
    }

    /// 返回洁净收盘价原文。
    #[must_use]
    pub const fn clean_mark_raw(&self) -> i64 {
        self.clean_mark_raw
    }

    /// 返回正数金额最小货币单位。
    #[must_use]
    pub const fn amount_minor_units(&self) -> i64 {
        self.amount_minor_units
    }

    /// 返回是否为空头应付。
    #[must_use]
    pub const fn payable(&self) -> bool {
        self.payable
    }

    /// 返回投影策略版本。
    #[must_use]
    pub fn policy_version(&self) -> &str {
        &self.policy_version
    }

    /// 返回领域 claim 载荷哈希。
    #[must_use]
    pub fn payload_hash(&self) -> &str {
        &self.payload_hash
    }
}

/// 单次自动月报 Rust 边界输出；只有 `host_write_required` 为真时存在宿主写入动作。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AutomaticMonthlyReportHostPlanV1 {
    account_id: String,
    period: u64,
    reporting_day: u64,
    outcome: AutomaticMonthlyReportOutcomeV1,
    host_write_required: bool,
    projection: MonthlyDividendIncomeProjectionV1,
    candidates: Vec<WalletEffectCandidateV1>,
}

impl AutomaticMonthlyReportHostPlanV1 {
    /// 返回本次月报的账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回归属的零起算月度周期。
    #[must_use]
    pub const fn period(&self) -> u64 {
        self.period
    }

    /// 返回本次月界归属日期。
    #[must_use]
    pub const fn reporting_day(&self) -> u64 {
        self.reporting_day
    }

    /// 返回唯一入账域冻结结果。
    #[must_use]
    pub const fn outcome(&self) -> AutomaticMonthlyReportOutcomeV1 {
        self.outcome
    }

    /// 返回是否必须执行一次原版月报宿主写入。
    #[must_use]
    pub const fn host_write_required(&self) -> bool {
        self.host_write_required
    }

    /// 返回与冻结输入一致的月度模拟股息投影。
    #[must_use]
    pub const fn projection(&self) -> &MonthlyDividendIncomeProjectionV1 {
        &self.projection
    }

    /// 返回按标的稳定业务键排序的钱包副作用候选；重放时为空。
    #[must_use]
    pub fn candidates(&self) -> &[WalletEffectCandidateV1] {
        &self.candidates
    }
}

/// 自动月报的 Rust 单写者协调器；唯一业务状态委托生产 `DividendRuntimeOwnerV1`。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AutomaticMonthlyReportEffectOwnerV1 {
    dividend_runtime: DividendRuntimeOwnerV1,
}

impl AutomaticMonthlyReportEffectOwnerV1 {
    /// 创建空自动月报效果 owner。
    pub fn new(runtime_id: String) -> Result<Self, AutomaticMonthlyReportEffectErrorV1> {
        Ok(Self {
            dividend_runtime: DividendRuntimeOwnerV1::new(runtime_id).map_err(|error| {
                AutomaticMonthlyReportEffectErrorV1::new(
                    AutomaticMonthlyReportEffectErrorCodeV1::InvalidRuntime,
                    error.to_string(),
                )
            })?,
        })
    }

    /// 领取月报唯一入账域，并在首次应用且存在非零投影行时冻结钱包候选。
    ///
    /// `month_boundary_observed` 为假时只返回非法月界错误，不提前占用未来周期。原版月报实际
    /// 写入后的失败处理不在本方法承诺范围内。
    pub fn claim_and_freeze(
        &mut self,
        account_id: &str,
        reporting_day: u64,
        month_boundary_observed: bool,
        positions: &[MonthlyDividendPositionInputV1],
        marks: &[MonthlyDividendMarkInputV1],
        attempt_number: u32,
    ) -> Result<AutomaticMonthlyReportHostPlanV1, AutomaticMonthlyReportEffectErrorV1> {
        if attempt_number == 0 {
            return Err(AutomaticMonthlyReportEffectErrorV1::new(
                AutomaticMonthlyReportEffectErrorCodeV1::InvalidAttemptNumber,
                "monthly report wallet attempt number must be positive",
            ));
        }
        let projection =
            default_monthly_dividend_income_projection(positions, marks).map_err(|error| {
                AutomaticMonthlyReportEffectErrorV1::new(
                    AutomaticMonthlyReportEffectErrorCodeV1::ProjectionRejected,
                    error.diagnostic_code(),
                )
            })?;
        let claim_lines = projection
            .lines
            .iter()
            .map(|line| {
                DividendMonthlyReportClaimLineV1::new(
                    line.instrument_id.clone(),
                    line.signed_units,
                    line.clean_mark_raw,
                    line.amount_minor_units,
                    line.payable,
                )
                .map_err(map_dividend_error)
            })
            .collect::<Result<Vec<_>, _>>()?;

        let mut candidate = self.dividend_runtime.clone();
        let claim_result = candidate
            .claim_monthly_report_period(
                account_id,
                reporting_day,
                month_boundary_observed,
                &projection.policy_version,
                &claim_lines,
            )
            .map_err(|error| {
                AutomaticMonthlyReportEffectErrorV1::new(
                    AutomaticMonthlyReportEffectErrorCodeV1::ClaimRejected,
                    error.to_string(),
                )
            })?;
        let outcome = match claim_result.outcome() {
            DividendRuntimeOutcomeV1::Applied => AutomaticMonthlyReportOutcomeV1::Applied,
            DividendRuntimeOutcomeV1::Replayed => AutomaticMonthlyReportOutcomeV1::Replayed,
        };

        if outcome == AutomaticMonthlyReportOutcomeV1::Replayed {
            return Ok(AutomaticMonthlyReportHostPlanV1 {
                account_id: account_id.to_owned(),
                period: claim_result.period(),
                reporting_day: claim_result.reporting_day(),
                outcome,
                host_write_required: false,
                projection,
                candidates: Vec::new(),
            });
        }

        let period_key = format!("{PERIOD_KEY_PREFIX}{:016x}", claim_result.period());
        let candidates = freeze_monthly_dividend_wallet_candidates(
            &projection,
            &period_key,
            account_id,
            attempt_number,
        )
        .map_err(|error| {
            AutomaticMonthlyReportEffectErrorV1::new(
                AutomaticMonthlyReportEffectErrorCodeV1::CandidateFreezeRejected,
                error.diagnostic_code(),
            )
        })?;
        let host_write_required = !candidates.is_empty();
        self.dividend_runtime = candidate;
        Ok(AutomaticMonthlyReportHostPlanV1 {
            account_id: account_id.to_owned(),
            period: claim_result.period(),
            reporting_day: claim_result.reporting_day(),
            outcome,
            host_write_required,
            projection,
            candidates,
        })
    }

    /// 返回生产分红 owner 的规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        self.dividend_runtime.state_hash()
    }

    /// 返回已冻结的自动月报域 claim 数。
    #[must_use]
    pub fn claim_count(&self) -> usize {
        self.dividend_runtime.domain_claims().len()
    }

    /// 查询指定账户、标的和周期的月报域 claim 只读投影。
    #[must_use]
    pub fn monthly_claim(
        &self,
        account_id: &str,
        instrument_id: &str,
        period: u64,
    ) -> Option<AutomaticMonthlyReportClaimViewV1> {
        let claim = self
            .dividend_runtime
            .domain_claim(account_id, instrument_id, period)?;
        if claim.domain() != DividendIncomeDomainKindV1::MonthlyReport {
            return None;
        }
        Some(AutomaticMonthlyReportClaimViewV1 {
            account_id: claim.account_id().to_owned(),
            instrument_id: claim.instrument_id().to_owned(),
            period: claim.period(),
            record_day: claim.record_day(),
            pay_day: claim.pay_day(),
            signed_units: claim.signed_units(),
            clean_mark_raw: claim.clean_mark_raw(),
            amount_minor_units: claim.amount_minor_units(),
            payable: claim.payable(),
            policy_version: claim.policy_version().to_owned(),
            payload_hash: claim.payload_hash().to_owned(),
        })
    }

    /// 导出带版本与摘要的生产分红运行时二进制快照。
    pub fn encode_binary(&self) -> Result<Vec<u8>, AutomaticMonthlyReportEffectErrorV1> {
        encode_dividend_runtime_snapshot_binary(&self.dividend_runtime).map_err(|error| {
            AutomaticMonthlyReportEffectErrorV1::new(
                AutomaticMonthlyReportEffectErrorCodeV1::StateEncoding,
                error.to_string(),
            )
        })
    }

    /// 严格解码生产分红运行时二进制快照并重新校验全部 claim 与哈希闭包。
    pub fn decode_binary(source: &[u8]) -> Result<Self, AutomaticMonthlyReportEffectErrorV1> {
        let dividend_runtime =
            decode_dividend_runtime_snapshot_binary(source).map_err(|error| {
                AutomaticMonthlyReportEffectErrorV1::new(
                    AutomaticMonthlyReportEffectErrorCodeV1::StateDecoding,
                    error.to_string(),
                )
            })?;
        Ok(Self { dividend_runtime })
    }
}

fn map_dividend_error(error: DividendRuntimeError) -> AutomaticMonthlyReportEffectErrorV1 {
    AutomaticMonthlyReportEffectErrorV1::new(
        AutomaticMonthlyReportEffectErrorCodeV1::ClaimRejected,
        error.to_string(),
    )
}
