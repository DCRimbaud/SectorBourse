//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-corporate/src/dividend_runtime.rs
//! Crate：sxb-corporate
//!
//! 职责：
//!   在现有 `DividendRegistryV1` 上协调服务日推进、记录日持仓冻结、支付批次、
//!   外部结算回执、action 支付终态、自动月报/显式分红唯一入账域 claim 和运行时规范状态。
//!
//! 边界与不变量：
//!   不复制 action/claim 公式；记录日只能消费当时冻结输入；空头生成 payable，
//!   多头生成 receivable；缺失外部交易身份不能标记已支付；同一 `(account, instrument, period)`
//!   只能属于一个可支付域；周期与月末归属只由本模块的固定历法函数计算，不读取游戏、UI 或账本。
//!
//! 失败恢复：
//!   所有写操作先修改候选 owner，全部校验通过后才替换；支付失败和部分支付保留可重试回执，
//!   已支付 claim 不得重放第二笔不同交易。
//!
//! 已知风险：
//!   当前支付回执只保留每 claim 最新聚合状态，完整账本历史仍由外层账本 owner 保存；
//!   live runtime 必须把外部交易身份、账本提交和本快照保存纳入同一提交围栏。
//!
//! 最近修改：2026-12-22
//! SXB-RUST-FILE-HEADER:END

use std::collections::{BTreeMap, BTreeSet};
use std::fmt::{Display, Formatter};

use sxb_canonical::CanonicalWriter;
use sxb_types::{Money, Price};

use crate::dividend::{
    DividendActionStatusV1, DividendActionV1, DividendClaimStatusV1, DividendClaimV1,
    DividendEntitlementDirectionV1, DividendError, DividendRegistryV1,
};

/// 分红运行时快照 schema。
pub const DIVIDEND_RUNTIME_SCHEMA_VERSION: u32 = 2;
/// 自动月报域领取收益的稳定 owner 身份。
pub const MONTHLY_REPORT_DIVIDEND_DOMAIN_OWNER_V1: &str = "starsector.monthly-report-income-v1";
/// 显式公告域 claim 的策略版本。
pub const EXPLICIT_DIVIDEND_DOMAIN_POLICY_VERSION_V1: &str = "explicit-dividend-action-v1";
/// 单 owner 允许的最大公告数量。
pub const MAX_DIVIDEND_ACTIONS_V1: usize = 4_096;
/// 单 owner 允许的最大 claim 数量。
pub const MAX_DIVIDEND_CLAIMS_V1: usize = 100_000;
/// 单 owner 允许的最大支付回执数量。
pub const MAX_DIVIDEND_PAYMENT_RECEIPTS_V1: usize = 100_000;
/// 单 owner 允许的最大快照字节数。
pub const MAX_DIVIDEND_RUNTIME_SNAPSHOT_BYTES_V1: usize = 32 * 1024 * 1024;

pub(crate) const LEGACY_DIVIDEND_RUNTIME_SCHEMA_VERSION: u32 = 1;
const GAME_DAYS_PER_DIVIDEND_PERIOD_V1: u64 = 30;
const RUNTIME_STATE_DOMAIN: &str = "SXB_DIVIDEND_RUNTIME_V2";
const LEGACY_RUNTIME_STATE_DOMAIN: &str = "SXB_DIVIDEND_RUNTIME_V1";
const DOMAIN_CLAIM_HASH_DOMAIN: &str = "SXB_DIVIDEND_INCOME_DOMAIN_CLAIM_V1";
const RECORD_INPUT_DOMAIN: &str = "SXB_DIVIDEND_RECORD_INPUT_V1";
const RECORD_RECEIPT_DOMAIN: &str = "SXB_DIVIDEND_RECORD_RECEIPT_V1";
const PAYMENT_RECEIPT_DOMAIN: &str = "SXB_DIVIDEND_PAYMENT_RECEIPT_V1";
const PAYMENT_BATCH_DOMAIN: &str = "SXB_DIVIDEND_PAYMENT_BATCH_V1";

/// 按 `instrumentId -> accountId -> signedUnits` 表示的一份记录日持仓输入。
pub type DividendPositionSnapshotV1 = BTreeMap<String, BTreeMap<String, i64>>;

/// 单一权益某一奖金周期的唯一入账域类型。
#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub enum DividendIncomeDomainKindV1 {
    /// 原版 MonthlyReport 自动模拟月股息。
    MonthlyReport,
    /// Rust 显式公告或真实公司行动的分红支付。
    ExplicitDividend,
}

impl DividendIncomeDomainKindV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::MonthlyReport => "MONTHLY_REPORT",
            Self::ExplicitDividend => "EXPLICIT_DIVIDEND",
        }
    }
}

/// 分红入账域 claim 的严格键。
#[derive(Clone, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub struct DividendIncomeDomainKeyV1 {
    account_id: String,
    instrument_id: String,
    period: u64,
}

impl DividendIncomeDomainKeyV1 {
    /// 创建经过标识与周期校验的域 claim 键。
    pub fn new(
        account_id: String,
        instrument_id: String,
        period: u64,
    ) -> Result<Self, DividendRuntimeError> {
        Ok(Self {
            account_id: require_identifier(account_id, "domainClaim.accountId", 160)?,
            instrument_id: require_identifier(instrument_id, "domainClaim.instrumentId", 128)?,
            period: validate_period(period)?,
        })
    }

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

    /// 返回零起算的月度周期序号。
    #[must_use]
    pub const fn period(&self) -> u64 {
        self.period
    }
}

/// 一次月报刷新相对当前宿主时钟的周期归属。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct MonthlyReportPeriodResolutionV1 {
    period: u64,
    closes_month: bool,
}

impl MonthlyReportPeriodResolutionV1 {
    /// 返回本次刷新归属的零起算月度周期。
    #[must_use]
    pub const fn period(self) -> u64 {
        self.period
    }

    /// 返回本次刷新是否正在提交上一份月报。
    #[must_use]
    pub const fn closes_month(self) -> bool {
        self.closes_month
    }
}

/// 月度模拟股息在单个权益上的领取输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendMonthlyReportClaimLineV1 {
    instrument_id: String,
    signed_units: i64,
    clean_mark_raw: i64,
    amount_minor_units: i64,
    payable: bool,
}

impl DividendMonthlyReportClaimLineV1 {
    /// 创建一条已由 Rust 投影得到的月度股息领取输入。
    pub fn new(
        instrument_id: String,
        signed_units: i64,
        clean_mark_raw: i64,
        amount_minor_units: i64,
        payable: bool,
    ) -> Result<Self, DividendRuntimeError> {
        let instrument_id = require_identifier(instrument_id, "monthlyClaim.instrumentId", 128)?;
        if signed_units == 0 || payable != (signed_units < 0) {
            return Err(invalid_input(
                "monthlyClaim.signedUnits",
                "monthly claim direction does not match non-zero signed units",
            ));
        }
        Price::from_raw(clean_mark_raw)
            .map_err(|_| invalid_input("monthlyClaim.cleanMarkRaw", "clean mark is invalid"))?;
        if amount_minor_units <= 0 {
            return Err(invalid_input(
                "monthlyClaim.amountMinorUnits",
                "monthly claim amount must be positive",
            ));
        }
        Ok(Self {
            instrument_id,
            signed_units,
            clean_mark_raw,
            amount_minor_units,
            payable,
        })
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回带符号净持仓。
    #[must_use]
    pub const fn signed_units(&self) -> i64 {
        self.signed_units
    }

    /// 返回洁净收盘价原始单位。
    #[must_use]
    pub const fn clean_mark_raw(&self) -> i64 {
        self.clean_mark_raw
    }

    /// 返回正数金额最小货币单位。
    #[must_use]
    pub const fn amount_minor_units(&self) -> i64 {
        self.amount_minor_units
    }

    /// 返回空头应付方向。
    #[must_use]
    pub const fn payable(&self) -> bool {
        self.payable
    }
}

/// 单条分红入账域 claim 的持久化闭合记录。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendIncomeDomainClaimV1 {
    domain: DividendIncomeDomainKindV1,
    account_id: String,
    instrument_id: String,
    period: u64,
    owner_id: String,
    record_day: u64,
    pay_day: u64,
    signed_units: i64,
    clean_mark_raw: i64,
    amount_minor_units: i64,
    payable: bool,
    policy_version: String,
    payload_hash: String,
}

impl DividendIncomeDomainClaimV1 {
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_parts(
        domain: DividendIncomeDomainKindV1,
        account_id: String,
        instrument_id: String,
        period: u64,
        owner_id: String,
        record_day: u64,
        pay_day: u64,
        signed_units: i64,
        clean_mark_raw: i64,
        amount_minor_units: i64,
        payable: bool,
        policy_version: String,
        payload_hash: String,
    ) -> Result<Self, DividendRuntimeError> {
        let period = validate_period(period)?;
        require_java_long(record_day, "domainClaim.recordDay")?;
        require_java_long(pay_day, "domainClaim.payDay")?;
        if signed_units == 0 || payable != (signed_units < 0) || amount_minor_units <= 0 {
            return Err(corrupted("dividend domain claim payload is invalid"));
        }
        match domain {
            DividendIncomeDomainKindV1::MonthlyReport => {
                Price::from_raw(clean_mark_raw)
                    .map_err(|_| corrupted("monthly dividend domain claim mark is invalid"))?;
            }
            DividendIncomeDomainKindV1::ExplicitDividend => {
                if clean_mark_raw != 0 {
                    return Err(corrupted(
                        "explicit dividend domain claim must not carry a valuation mark",
                    ));
                }
            }
        }
        let value = Self {
            domain,
            account_id: require_identifier(account_id, "domainClaim.accountId", 160)?,
            instrument_id: require_identifier(instrument_id, "domainClaim.instrumentId", 128)?,
            period,
            owner_id: require_identifier(owner_id, "domainClaim.ownerId", 128)?,
            record_day,
            pay_day,
            signed_units,
            clean_mark_raw,
            amount_minor_units,
            payable,
            policy_version: require_identifier(policy_version, "domainClaim.policyVersion", 128)?,
            payload_hash: require_hash(payload_hash, "domainClaim.payloadHash")?,
        };
        value.validate()?;
        Ok(value)
    }

    fn monthly_report(
        account_id: &str,
        reporting_day: u64,
        month_boundary_observed: bool,
        policy_version: &str,
        line: &DividendMonthlyReportClaimLineV1,
    ) -> Result<Self, DividendRuntimeError> {
        let resolution = resolve_monthly_report_period(reporting_day, month_boundary_observed)?;
        if !resolution.closes_month {
            return Err(invalid_day(
                "monthlyClaim.reportingDay",
                "monthly report claim requires a month-closing callback day",
            ));
        }
        let mut value = Self {
            domain: DividendIncomeDomainKindV1::MonthlyReport,
            account_id: require_identifier(account_id.to_owned(), "domainClaim.accountId", 160)?,
            instrument_id: line.instrument_id.clone(),
            period: resolution.period,
            owner_id: MONTHLY_REPORT_DIVIDEND_DOMAIN_OWNER_V1.to_owned(),
            record_day: reporting_day,
            pay_day: reporting_day,
            signed_units: line.signed_units,
            clean_mark_raw: line.clean_mark_raw,
            amount_minor_units: line.amount_minor_units,
            payable: line.payable,
            policy_version: require_identifier(
                policy_version.to_owned(),
                "domainClaim.policyVersion",
                128,
            )?,
            payload_hash: String::new(),
        };
        value.payload_hash = value.compute_payload_hash()?;
        Ok(value)
    }

    fn explicit_dividend(
        action: &DividendActionV1,
        claim: &DividendClaimV1,
    ) -> Result<Self, DividendRuntimeError> {
        let period = explicit_dividend_period(action.record_day())?;
        let signed_units = match claim.direction() {
            DividendEntitlementDirectionV1::Receivable => claim.quantity_units(),
            DividendEntitlementDirectionV1::Payable => claim
                .quantity_units()
                .checked_neg()
                .ok_or_else(|| corrupted("dividend claim quantity cannot be negated"))?,
        };
        let mut value = Self {
            domain: DividendIncomeDomainKindV1::ExplicitDividend,
            account_id: require_identifier(
                claim.account_id().to_owned(),
                "domainClaim.accountId",
                160,
            )?,
            instrument_id: claim.instrument_id().to_owned(),
            period,
            owner_id: action.action_id().to_owned(),
            record_day: claim.record_day(),
            pay_day: action.pay_day(),
            signed_units,
            clean_mark_raw: 0,
            amount_minor_units: claim.amount().minor_units(),
            payable: claim.direction() == DividendEntitlementDirectionV1::Payable,
            policy_version: EXPLICIT_DIVIDEND_DOMAIN_POLICY_VERSION_V1.to_owned(),
            payload_hash: String::new(),
        };
        value.payload_hash = value.compute_payload_hash()?;
        Ok(value)
    }

    fn rekeyed(&self, instrument_id: String) -> Result<Self, DividendRuntimeError> {
        let mut claim = self.clone();
        claim.instrument_id = require_identifier(instrument_id, "domainClaim.instrumentId", 128)?;
        claim.payload_hash = claim.compute_payload_hash()?;
        claim.validate()?;
        Ok(claim)
    }

    /// 返回入账域类型。
    #[must_use]
    pub const fn domain(&self) -> DividendIncomeDomainKindV1 {
        self.domain
    }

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

    /// 返回零起算的月度周期。
    #[must_use]
    pub const fn period(&self) -> u64 {
        self.period
    }

    /// 返回稳定 owner 身份。
    #[must_use]
    pub fn owner_id(&self) -> &str {
        &self.owner_id
    }

    /// 返回记录日或月报结算归属日。
    #[must_use]
    pub const fn record_day(&self) -> u64 {
        self.record_day
    }

    /// 返回支付日或月报结算归属日。
    #[must_use]
    pub const fn pay_day(&self) -> u64 {
        self.pay_day
    }

    /// 返回带符号持仓数量。
    #[must_use]
    pub const fn signed_units(&self) -> i64 {
        self.signed_units
    }

    /// 返回自动月报使用的洁净价；显式公告为 0。
    #[must_use]
    pub const fn clean_mark_raw(&self) -> i64 {
        self.clean_mark_raw
    }

    /// 返回正数金额最小货币单位。
    #[must_use]
    pub const fn amount_minor_units(&self) -> i64 {
        self.amount_minor_units
    }

    /// 返回空头应付方向。
    #[must_use]
    pub const fn payable(&self) -> bool {
        self.payable
    }

    /// 返回策略版本。
    #[must_use]
    pub fn policy_version(&self) -> &str {
        &self.policy_version
    }

    /// 返回闭合载荷哈希。
    #[must_use]
    pub fn payload_hash(&self) -> &str {
        &self.payload_hash
    }

    pub(crate) fn key(&self) -> Result<DividendIncomeDomainKeyV1, DividendRuntimeError> {
        DividendIncomeDomainKeyV1::new(
            self.account_id.clone(),
            self.instrument_id.clone(),
            self.period,
        )
    }

    fn validate(&self) -> Result<(), DividendRuntimeError> {
        require_identifier(self.account_id.clone(), "domainClaim.accountId", 160)?;
        require_identifier(self.instrument_id.clone(), "domainClaim.instrumentId", 128)?;
        validate_period(self.period)?;
        require_identifier(self.owner_id.clone(), "domainClaim.ownerId", 128)?;
        require_java_long(self.record_day, "domainClaim.recordDay")?;
        require_java_long(self.pay_day, "domainClaim.payDay")?;
        require_identifier(
            self.policy_version.clone(),
            "domainClaim.policyVersion",
            128,
        )?;
        require_hash(self.payload_hash.clone(), "domainClaim.payloadHash")?;
        if self.compute_payload_hash()? != self.payload_hash {
            return Err(corrupted("dividend domain claim payload hash mismatch"));
        }
        Ok(())
    }

    fn compute_payload_hash(&self) -> Result<String, DividendRuntimeError> {
        let mut writer = new_writer(DOMAIN_CLAIM_HASH_DOMAIN)?;
        hash_text(&mut writer, self.domain.persisted_name())?;
        hash_text(&mut writer, &self.account_id)?;
        hash_text(&mut writer, &self.instrument_id)?;
        hash_day(&mut writer, self.period, "period")?;
        hash_text(&mut writer, &self.owner_id)?;
        hash_day(&mut writer, self.record_day, "recordDay")?;
        hash_day(&mut writer, self.pay_day, "payDay")?;
        hash_long(&mut writer, self.signed_units, "signedUnits")?;
        hash_long(&mut writer, self.clean_mark_raw, "cleanMarkRaw")?;
        hash_long(&mut writer, self.amount_minor_units, "amountMinorUnits")?;
        hash_text(
            &mut writer,
            if self.payable {
                "PAYABLE"
            } else {
                "RECEIVABLE"
            },
        )?;
        hash_text(&mut writer, &self.policy_version)?;
        Ok(writer.finish_hex())
    }
}

/// 一次月报域领取写入结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct DividendMonthlyReportDomainResultV1 {
    period: u64,
    reporting_day: u64,
    outcome: DividendRuntimeOutcomeV1,
}

impl DividendMonthlyReportDomainResultV1 {
    /// 返回被领取或重放的月度周期。
    #[must_use]
    pub const fn period(self) -> u64 {
        self.period
    }

    /// 返回用于归属周期的月末回调日。
    #[must_use]
    pub const fn reporting_day(self) -> u64 {
        self.reporting_day
    }

    /// 返回首次应用或完全重放。
    #[must_use]
    pub const fn outcome(self) -> DividendRuntimeOutcomeV1 {
        self.outcome
    }
}

/// 按 Rust 单一日历公式解析一次月报回调所属周期。
///
/// 游戏历法每年 12 个等长月、每月 30 日，`game_day` 从 0 起算。原版经济步进器
/// 在进入新月份时先回调上一月最后 tick 再紧接月结；`month_boundary_observed` 表示宿主
/// 本次回调首次观察到月份切换。该回调归属上一个已关闭周期，即使时间加速令日期落到
/// 次月第 2 日也仍闭合上一周期；其余回调只作预投影，不产生 claim。
pub fn resolve_monthly_report_period(
    game_day: u64,
    month_boundary_observed: bool,
) -> Result<MonthlyReportPeriodResolutionV1, DividendRuntimeError> {
    require_java_long(game_day, "gameDay")?;
    if month_boundary_observed {
        Ok(MonthlyReportPeriodResolutionV1 {
            period: resolve_monthly_report_close_period(game_day)?,
            closes_month: true,
        })
    } else {
        Ok(MonthlyReportPeriodResolutionV1 {
            period: game_day / GAME_DAYS_PER_DIVIDEND_PERIOD_V1,
            closes_month: false,
        })
    }
}

fn resolve_monthly_report_close_period(game_day: u64) -> Result<u64, DividendRuntimeError> {
    let current_period = validate_period(game_day / GAME_DAYS_PER_DIVIDEND_PERIOD_V1)?;
    current_period.checked_sub(1).ok_or_else(|| {
        invalid_day(
            "gameDay",
            "monthly report boundary precedes the first month",
        )
    })
}

/// 返回显式分红按其权益记录日归属的月度周期。
pub fn explicit_dividend_period(record_day: u64) -> Result<u64, DividendRuntimeError> {
    require_java_long(record_day, "recordDay")?;
    validate_period(record_day / GAME_DAYS_PER_DIVIDEND_PERIOD_V1)
}

/// 运行时写操作结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DividendRuntimeOutcomeV1 {
    /// 首次应用。
    Applied,
    /// 相同身份和载荷重放。
    Replayed,
}

/// 支付回执状态。
#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub enum DividendPaymentStatusV1 {
    /// 外部账本失败，未形成支付。
    Failed,
    /// 外部账本仅完成部分金额。
    PartiallyPaid,
    /// 外部账本完成完整金额。
    Paid,
}

impl DividendPaymentStatusV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Failed => "FAILED",
            Self::PartiallyPaid => "PARTIALLY_PAID",
            Self::Paid => "PAID",
        }
    }
}

/// 公告注册或取消结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendActionMutationV1 {
    action: DividendActionV1,
    outcome: DividendRuntimeOutcomeV1,
}

impl DividendActionMutationV1 {
    /// 返回公告当前状态。
    #[must_use]
    pub const fn action(&self) -> &DividendActionV1 {
        &self.action
    }

    /// 返回操作结果类别。
    #[must_use]
    pub const fn outcome(&self) -> DividendRuntimeOutcomeV1 {
        self.outcome
    }
}

/// 记录日冻结输入回执。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendRecordInputReceiptV1 {
    action_id: String,
    record_day: u64,
    input_hash: String,
    claim_ids: Vec<String>,
    receipt_hash: String,
}

impl DividendRecordInputReceiptV1 {
    fn new(
        action_id: String,
        record_day: u64,
        input_hash: String,
        mut claim_ids: Vec<String>,
    ) -> Result<Self, DividendRuntimeError> {
        claim_ids.sort();
        claim_ids.dedup();
        let mut value = Self {
            action_id: require_identifier(action_id, "recordReceipt.actionId", 128)?,
            record_day,
            input_hash: require_hash(input_hash, "recordReceipt.inputHash")?,
            claim_ids,
            receipt_hash: String::new(),
        };
        value.receipt_hash = value.compute_hash()?;
        Ok(value)
    }

    pub(crate) fn from_parts(
        action_id: String,
        record_day: u64,
        input_hash: String,
        claim_ids: Vec<String>,
        receipt_hash: String,
    ) -> Result<Self, DividendRuntimeError> {
        let value = Self {
            action_id: require_identifier(action_id, "recordReceipt.actionId", 128)?,
            record_day,
            input_hash: require_hash(input_hash, "recordReceipt.inputHash")?,
            claim_ids,
            receipt_hash: require_hash(receipt_hash, "recordReceipt.receiptHash")?,
        };
        value.validate()?;
        if value.receipt_hash != value.compute_hash()? {
            return Err(corrupted("record receipt hash mismatch"));
        }
        Ok(value)
    }

    /// 返回公告身份。
    #[must_use]
    pub fn action_id(&self) -> &str {
        &self.action_id
    }

    /// 返回记录日。
    #[must_use]
    pub const fn record_day(&self) -> u64 {
        self.record_day
    }

    /// 返回冻结持仓输入哈希。
    #[must_use]
    pub fn input_hash(&self) -> &str {
        &self.input_hash
    }

    /// 返回本次生成的 claim 身份。
    #[must_use]
    pub fn claim_ids(&self) -> &[String] {
        &self.claim_ids
    }

    /// 返回回执规范哈希。
    #[must_use]
    pub fn receipt_hash(&self) -> &str {
        &self.receipt_hash
    }

    fn validate(&self) -> Result<(), DividendRuntimeError> {
        require_identifier(self.action_id.clone(), "recordReceipt.actionId", 128)?;
        require_hash(self.input_hash.clone(), "recordReceipt.inputHash")?;
        require_hash(self.receipt_hash.clone(), "recordReceipt.receiptHash")?;
        let mut previous: Option<&str> = None;
        for claim_id in &self.claim_ids {
            require_identifier(claim_id.clone(), "recordReceipt.claimId", 160)?;
            if previous.is_some_and(|value| value >= claim_id.as_str()) {
                return Err(corrupted(
                    "record receipt claim IDs are not strictly sorted",
                ));
            }
            previous = Some(claim_id);
        }
        Ok(())
    }

    fn compute_hash(&self) -> Result<String, DividendRuntimeError> {
        let mut writer = new_writer(RECORD_RECEIPT_DOMAIN)?;
        hash_text(&mut writer, &self.action_id)?;
        hash_day(&mut writer, self.record_day, "recordDay")?;
        hash_text(&mut writer, &self.input_hash)?;
        hash_count(&mut writer, self.claim_ids.len(), "claimCount")?;
        for claim_id in &self.claim_ids {
            hash_text(&mut writer, claim_id)?;
        }
        Ok(writer.finish_hex())
    }
}

/// 一次记录日处理结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendRecordDayResultV1 {
    receipt: DividendRecordInputReceiptV1,
    claims: Vec<DividendClaimV1>,
    claim_statuses: Vec<DividendClaimStatusV1>,
    outcome: DividendRuntimeOutcomeV1,
}

impl DividendRecordDayResultV1 {
    /// 返回冻结输入回执。
    #[must_use]
    pub const fn receipt(&self) -> &DividendRecordInputReceiptV1 {
        &self.receipt
    }

    /// 返回本次输入的 claim。
    #[must_use]
    pub fn claims(&self) -> &[DividendClaimV1] {
        &self.claims
    }

    /// 返回各 claim 是首次应用还是重放。
    #[must_use]
    pub fn claim_statuses(&self) -> &[DividendClaimStatusV1] {
        &self.claim_statuses
    }

    /// 返回输入回执结果。
    #[must_use]
    pub const fn outcome(&self) -> DividendRuntimeOutcomeV1 {
        self.outcome
    }
}

/// 支付批次中的单笔待支付金额。
///
/// claimAmount 是原始权益，cumulativePaid 是前序已确认支付，remainingAmount 才是本批次
/// 唯一允许提交给账本的金额；ledgerSource 是稳定的账本来源键，不是外部交易 ID。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendPaymentItemV1 {
    claim_id: String,
    action_id: String,
    account_id: String,
    instrument_id: String,
    direction: DividendEntitlementDirectionV1,
    claim_amount: Money,
    cumulative_paid_amount: Money,
    remaining_amount: Money,
    ledger_source: String,
    claim_hash: String,
}

impl DividendPaymentItemV1 {
    fn new(
        claim: &DividendClaimV1,
        receipt: Option<&DividendPaymentReceiptV1>,
    ) -> Result<Self, DividendRuntimeError> {
        let cumulative = receipt.map_or(
            Money::zero(),
            DividendPaymentReceiptV1::cumulative_paid_amount,
        );
        Self::from_claim_cumulative(claim, cumulative)
    }

    /// 从 claim 和前序累计已支付额重建待支付项身份，供只读重放和跨 owner 回归核对。
    pub fn from_claim_cumulative(
        claim: &DividendClaimV1,
        cumulative: Money,
    ) -> Result<Self, DividendRuntimeError> {
        if cumulative.minor_units() < 0 || cumulative.minor_units() > claim.amount().minor_units() {
            return Err(corrupted(
                "payment batch receipt cumulative amount is outside the claim",
            ));
        }
        let remaining = claim.amount().checked_sub(cumulative)?;
        if remaining.minor_units() <= 0 {
            return Err(invalid_state(
                "fully paid claim cannot enter a payment batch",
            ));
        }
        Ok(Self {
            claim_id: claim.claim_id().to_owned(),
            action_id: claim.action_id().to_owned(),
            account_id: claim.account_id().to_owned(),
            instrument_id: claim.instrument_id().to_owned(),
            direction: claim.direction(),
            claim_amount: claim.amount(),
            cumulative_paid_amount: cumulative,
            remaining_amount: remaining,
            ledger_source: format!("sector_bourse.dividend-payment/{}", claim.claim_id()),
            claim_hash: claim.claim_hash().to_owned(),
        })
    }

    /// 返回 claim 身份。
    #[must_use]
    pub fn claim_id(&self) -> &str {
        &self.claim_id
    }

    /// 返回公告身份。
    #[must_use]
    pub fn action_id(&self) -> &str {
        &self.action_id
    }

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

    /// 返回权益方向。
    #[must_use]
    pub const fn direction(&self) -> DividendEntitlementDirectionV1 {
        self.direction
    }

    /// 返回原始 claim 金额。
    #[must_use]
    pub const fn claim_amount(&self) -> Money {
        self.claim_amount
    }

    /// 返回前序累计已支付金额。
    #[must_use]
    pub const fn cumulative_paid_amount(&self) -> Money {
        self.cumulative_paid_amount
    }

    /// 返回本批次唯一允许支付的剩余金额。
    #[must_use]
    pub const fn remaining_amount(&self) -> Money {
        self.remaining_amount
    }

    /// 返回账本来源键。
    #[must_use]
    pub fn ledger_source(&self) -> &str {
        &self.ledger_source
    }

    /// 返回 claim 规范哈希。
    #[must_use]
    pub fn claim_hash(&self) -> &str {
        &self.claim_hash
    }

    /// 返回支付项的规范哈希身份，供外部账本交易身份绑定。
    pub fn identity_hash(&self) -> Result<String, DividendRuntimeError> {
        let mut writer = new_writer("SXB_DIVIDEND_PAYMENT_ITEM_V1")?;
        hash_text(&mut writer, &self.claim_id)?;
        hash_text(&mut writer, &self.action_id)?;
        hash_text(&mut writer, &self.account_id)?;
        hash_text(&mut writer, &self.instrument_id)?;
        hash_text(&mut writer, self.direction.persisted_name())?;
        hash_long(
            &mut writer,
            self.claim_amount.minor_units(),
            "claimAmountMinorUnits",
        )?;
        hash_long(
            &mut writer,
            self.cumulative_paid_amount.minor_units(),
            "cumulativePaidAmountMinorUnits",
        )?;
        hash_long(
            &mut writer,
            self.remaining_amount.minor_units(),
            "remainingAmountMinorUnits",
        )?;
        hash_text(&mut writer, &self.ledger_source)?;
        hash_text(&mut writer, &self.claim_hash)?;
        Ok(writer.finish_hex())
    }
}

/// 支付批次中的不可变待支付项。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendPaymentBatchV1 {
    batch_id: String,
    action_id: String,
    pay_day: u64,
    items: Vec<DividendPaymentItemV1>,
    batch_hash: String,
}

impl DividendPaymentBatchV1 {
    fn new(
        action_id: String,
        pay_day: u64,
        items: Vec<DividendPaymentItemV1>,
    ) -> Result<Self, DividendRuntimeError> {
        let mut items = items;
        items.sort_by(|left, right| left.claim_id().cmp(right.claim_id()));
        let batch_hash = compute_payment_batch_hash(&action_id, pay_day, &items)?;
        Ok(Self {
            batch_id: format!("dividend-payment-batch-{}", &batch_hash[..32]),
            action_id,
            pay_day,
            items,
            batch_hash,
        })
    }

    /// 返回批次身份。
    #[must_use]
    pub fn batch_id(&self) -> &str {
        &self.batch_id
    }

    /// 返回公告身份。
    #[must_use]
    pub fn action_id(&self) -> &str {
        &self.action_id
    }

    /// 返回支付日。
    #[must_use]
    pub const fn pay_day(&self) -> u64 {
        self.pay_day
    }

    /// 返回本批待支付项。
    #[must_use]
    pub fn items(&self) -> &[DividendPaymentItemV1] {
        &self.items
    }

    /// 返回批次规范哈希。
    #[must_use]
    pub fn batch_hash(&self) -> &str {
        &self.batch_hash
    }
}

/// claim 最新外部支付回执。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendPaymentReceiptV1 {
    claim_id: String,
    action_id: String,
    ledger_transaction_id: Option<String>,
    status: DividendPaymentStatusV1,
    previous_cumulative_paid_amount: Money,
    cumulative_paid_amount: Money,
    payment_amount: Money,
    remaining_amount: Money,
    observed_day: u64,
    receipt_hash: String,
}

impl DividendPaymentReceiptV1 {
    #[allow(clippy::too_many_arguments)]
    fn new(
        claim_id: String,
        action_id: String,
        ledger_transaction_id: Option<String>,
        status: DividendPaymentStatusV1,
        previous_cumulative_paid_amount: Money,
        cumulative_paid_amount: Money,
        claim_amount: Money,
        observed_day: u64,
    ) -> Result<Self, DividendRuntimeError> {
        let ledger_transaction_id = ledger_transaction_id
            .map(|value| require_identifier(value, "paymentReceipt.ledgerTransactionId", 160))
            .transpose()?;
        if matches!(
            status,
            DividendPaymentStatusV1::PartiallyPaid | DividendPaymentStatusV1::Paid
        ) && ledger_transaction_id.is_none()
        {
            return Err(DividendRuntimeError::new(
                DividendRuntimeErrorCodeV1::MissingLedgerTransaction,
                "paymentReceipt.ledgerTransactionId",
                "partial or paid receipt requires an external ledger transaction identity",
            ));
        }
        if previous_cumulative_paid_amount.minor_units() < 0
            || cumulative_paid_amount.minor_units() < 0
            || cumulative_paid_amount.minor_units() > claim_amount.minor_units()
            || previous_cumulative_paid_amount.minor_units() > cumulative_paid_amount.minor_units()
        {
            return Err(invalid_input(
                "paymentReceipt.cumulativePaidAmount",
                "paid amount is outside the claim amount",
            ));
        }
        let payment_amount = cumulative_paid_amount.checked_sub(previous_cumulative_paid_amount)?;
        match status {
            DividendPaymentStatusV1::Failed
                if payment_amount.minor_units() != 0
                    || cumulative_paid_amount != previous_cumulative_paid_amount =>
            {
                return Err(invalid_input(
                    "paymentReceipt.status",
                    "failed receipt cannot report a payment delta",
                ));
            }
            DividendPaymentStatusV1::PartiallyPaid
                if payment_amount.minor_units() <= 0
                    || cumulative_paid_amount.minor_units() >= claim_amount.minor_units() =>
            {
                return Err(invalid_input(
                    "paymentReceipt.status",
                    "partially paid receipt requires a positive partial amount",
                ));
            }
            DividendPaymentStatusV1::Paid
                if payment_amount.minor_units() <= 0 || cumulative_paid_amount != claim_amount =>
            {
                return Err(invalid_input(
                    "paymentReceipt.status",
                    "paid receipt must add a positive amount to the complete claim amount",
                ));
            }
            _ => {}
        }
        let remaining_amount = claim_amount.checked_sub(cumulative_paid_amount)?;
        let mut value = Self {
            claim_id: require_identifier(claim_id, "paymentReceipt.claimId", 160)?,
            action_id: require_identifier(action_id, "paymentReceipt.actionId", 128)?,
            ledger_transaction_id,
            status,
            previous_cumulative_paid_amount,
            cumulative_paid_amount,
            payment_amount,
            remaining_amount,
            observed_day,
            receipt_hash: String::new(),
        };
        value.receipt_hash = value.compute_hash()?;
        Ok(value)
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_parts(
        claim_id: String,
        action_id: String,
        ledger_transaction_id: Option<String>,
        status: DividendPaymentStatusV1,
        previous_cumulative_paid_minor_units: i64,
        cumulative_paid_minor_units: i64,
        payment_amount_minor_units: i64,
        remaining_minor_units: i64,
        observed_day: u64,
        receipt_hash: String,
    ) -> Result<Self, DividendRuntimeError> {
        let previous = Money::from_minor_units(previous_cumulative_paid_minor_units);
        let cumulative = Money::from_minor_units(cumulative_paid_minor_units);
        let payment_amount = Money::from_minor_units(payment_amount_minor_units);
        let remaining = Money::from_minor_units(remaining_minor_units);
        let claim_amount = cumulative.checked_add(remaining)?;
        if payment_amount != cumulative.checked_sub(previous)? {
            return Err(corrupted(
                "payment receipt payment amount does not match cumulative progress",
            ));
        }
        let mut value = Self::new(
            claim_id,
            action_id,
            ledger_transaction_id,
            status,
            previous,
            cumulative,
            claim_amount,
            observed_day,
        )?;
        value.receipt_hash = require_hash(receipt_hash, "paymentReceipt.receiptHash")?;
        if value.receipt_hash != value.compute_hash()? {
            return Err(corrupted("payment receipt hash mismatch"));
        }
        Ok(value)
    }

    /// 返回 claim 身份。
    #[must_use]
    pub fn claim_id(&self) -> &str {
        &self.claim_id
    }

    /// 返回公告身份。
    #[must_use]
    pub fn action_id(&self) -> &str {
        &self.action_id
    }

    /// 返回外部账本交易身份。
    #[must_use]
    pub fn ledger_transaction_id(&self) -> Option<&str> {
        self.ledger_transaction_id.as_deref()
    }

    /// 返回最新支付状态。
    #[must_use]
    pub const fn status(&self) -> DividendPaymentStatusV1 {
        self.status
    }

    /// 返回前序累计已支付金额。
    #[must_use]
    pub const fn previous_cumulative_paid_amount(&self) -> Money {
        self.previous_cumulative_paid_amount
    }

    /// 返回累计已支付金额。
    #[must_use]
    pub const fn cumulative_paid_amount(&self) -> Money {
        self.cumulative_paid_amount
    }

    /// 返回本笔外部账本交易实际支付的增量金额。
    #[must_use]
    pub const fn payment_amount(&self) -> Money {
        self.payment_amount
    }

    /// 返回剩余金额。
    #[must_use]
    pub const fn remaining_amount(&self) -> Money {
        self.remaining_amount
    }

    /// 返回观测日。
    #[must_use]
    pub const fn observed_day(&self) -> u64 {
        self.observed_day
    }

    /// 返回回执规范哈希。
    #[must_use]
    pub fn receipt_hash(&self) -> &str {
        &self.receipt_hash
    }

    pub(crate) fn validate(&self) -> Result<(), DividendRuntimeError> {
        let claim_amount = self
            .cumulative_paid_amount
            .checked_add(self.remaining_amount)?;
        let check = Self::new(
            self.claim_id.clone(),
            self.action_id.clone(),
            self.ledger_transaction_id.clone(),
            self.status,
            self.previous_cumulative_paid_amount,
            self.cumulative_paid_amount,
            claim_amount,
            self.observed_day,
        )?;
        if check.compute_hash()? != self.receipt_hash {
            return Err(corrupted("payment receipt hash mismatch"));
        }
        Ok(())
    }

    fn compute_hash(&self) -> Result<String, DividendRuntimeError> {
        let mut writer = new_writer(PAYMENT_RECEIPT_DOMAIN)?;
        hash_text(&mut writer, &self.claim_id)?;
        hash_text(&mut writer, &self.action_id)?;
        hash_optional_text(&mut writer, self.ledger_transaction_id.as_deref())?;
        hash_text(&mut writer, self.status.persisted_name())?;
        hash_long(
            &mut writer,
            self.previous_cumulative_paid_amount.minor_units(),
            "previousCumulativePaidAmountMinorUnits",
        )?;
        hash_long(
            &mut writer,
            self.cumulative_paid_amount.minor_units(),
            "cumulativePaidAmountMinorUnits",
        )?;
        hash_long(
            &mut writer,
            self.payment_amount.minor_units(),
            "paymentAmountMinorUnits",
        )?;
        hash_long(
            &mut writer,
            self.remaining_amount.minor_units(),
            "remainingAmountMinorUnits",
        )?;
        hash_day(&mut writer, self.observed_day, "observedDay")?;
        Ok(writer.finish_hex())
    }
}

/// 一次支付回执写入结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendPaymentMutationV1 {
    receipt: DividendPaymentReceiptV1,
    action_paid: bool,
    outcome: DividendRuntimeOutcomeV1,
}

impl DividendPaymentMutationV1 {
    /// 返回最新支付回执。
    #[must_use]
    pub const fn receipt(&self) -> &DividendPaymentReceiptV1 {
        &self.receipt
    }

    /// 判断本次是否把 action 推进到 PAID。
    #[must_use]
    pub const fn action_paid(&self) -> bool {
        self.action_paid
    }

    /// 返回操作结果类别。
    #[must_use]
    pub const fn outcome(&self) -> DividendRuntimeOutcomeV1 {
        self.outcome
    }
}

/// 服务日推进结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendServiceAdvanceV1 {
    previous_day: Option<u64>,
    current_day: u64,
    newly_payable_action_ids: Vec<String>,
}

impl DividendServiceAdvanceV1 {
    /// 返回推进前服务日。
    #[must_use]
    pub const fn previous_day(&self) -> Option<u64> {
        self.previous_day
    }

    /// 返回推进后服务日。
    #[must_use]
    pub const fn current_day(&self) -> u64 {
        self.current_day
    }

    /// 返回本次首次转为 PAYABLE 的 action。
    #[must_use]
    pub fn newly_payable_action_ids(&self) -> &[String] {
        &self.newly_payable_action_ids
    }
}

/// NPC 分红运行时 owner。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendRuntimeOwnerV1 {
    schema_version: u32,
    runtime_id: String,
    registry: DividendRegistryV1,
    service_day: Option<u64>,
    last_record_day: Option<u64>,
    last_payment_day: Option<u64>,
    record_receipts: BTreeMap<String, DividendRecordInputReceiptV1>,
    payment_receipts: BTreeMap<String, DividendPaymentReceiptV1>,
    domain_claims: BTreeMap<DividendIncomeDomainKeyV1, DividendIncomeDomainClaimV1>,
    state_hash: String,
}

/// 分红 owner 公司目录迁移结果及跨账本派生身份映射。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendRuntimeRekeyV1 {
    owner: DividendRuntimeOwnerV1,
    claim_ids: BTreeMap<String, String>,
    payment_item_identities: BTreeMap<String, String>,
}

impl DividendRuntimeRekeyV1 {
    /// 返回按目标公司目录身份重建的分红 owner。
    #[must_use]
    pub const fn owner(&self) -> &DividendRuntimeOwnerV1 {
        &self.owner
    }

    /// 返回旧 claim 身份到目标 claim 身份的完整映射。
    #[must_use]
    pub const fn claim_ids(&self) -> &BTreeMap<String, String> {
        &self.claim_ids
    }

    /// 返回可恢复的支付项旧身份到目标身份映射。
    #[must_use]
    pub const fn payment_item_identities(&self) -> &BTreeMap<String, String> {
        &self.payment_item_identities
    }
}

impl DividendRuntimeOwnerV1 {
    /// 创建空分红运行时。
    pub fn new(runtime_id: String) -> Result<Self, DividendRuntimeError> {
        let mut value = Self {
            schema_version: DIVIDEND_RUNTIME_SCHEMA_VERSION,
            runtime_id: require_identifier(runtime_id, "runtimeId", 128)?,
            registry: DividendRegistryV1::empty(),
            service_day: None,
            last_record_day: None,
            last_payment_day: None,
            record_receipts: BTreeMap::new(),
            payment_receipts: BTreeMap::new(),
            domain_claims: BTreeMap::new(),
            state_hash: String::new(),
        };
        value.state_hash = value.compute_state_hash()?;
        Ok(value)
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_parts(
        schema_version: u32,
        runtime_id: String,
        registry: DividendRegistryV1,
        service_day: Option<u64>,
        last_record_day: Option<u64>,
        last_payment_day: Option<u64>,
        record_receipts: BTreeMap<String, DividendRecordInputReceiptV1>,
        payment_receipts: BTreeMap<String, DividendPaymentReceiptV1>,
        domain_claims: BTreeMap<DividendIncomeDomainKeyV1, DividendIncomeDomainClaimV1>,
        state_hash: String,
    ) -> Result<Self, DividendRuntimeError> {
        if schema_version != DIVIDEND_RUNTIME_SCHEMA_VERSION {
            return Err(DividendRuntimeError::new(
                DividendRuntimeErrorCodeV1::UnsupportedVersion,
                "dividendRuntime.schemaVersion",
                "unsupported dividend runtime snapshot schema",
            ));
        }
        let value = Self {
            schema_version,
            runtime_id: require_identifier(runtime_id, "runtimeId", 128)?,
            registry,
            service_day,
            last_record_day,
            last_payment_day,
            record_receipts,
            payment_receipts,
            domain_claims,
            state_hash: require_hash(state_hash, "dividendRuntime.stateHash")?,
        };
        value.validate()?;
        Ok(value)
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_legacy_v1_parts(
        runtime_id: String,
        registry: DividendRegistryV1,
        service_day: Option<u64>,
        last_record_day: Option<u64>,
        last_payment_day: Option<u64>,
        record_receipts: BTreeMap<String, DividendRecordInputReceiptV1>,
        payment_receipts: BTreeMap<String, DividendPaymentReceiptV1>,
        state_hash: String,
    ) -> Result<Self, DividendRuntimeError> {
        let legacy = Self {
            schema_version: LEGACY_DIVIDEND_RUNTIME_SCHEMA_VERSION,
            runtime_id: require_identifier(runtime_id, "runtimeId", 128)?,
            registry,
            service_day,
            last_record_day,
            last_payment_day,
            record_receipts,
            payment_receipts,
            domain_claims: BTreeMap::new(),
            state_hash: require_hash(state_hash, "dividendRuntime.stateHash")?,
        };
        legacy.validate_common()?;
        if legacy.compute_legacy_v1_state_hash()? != legacy.state_hash {
            return Err(corrupted("legacy dividend runtime state hash mismatch"));
        }
        let mut domain_claims = BTreeMap::new();
        for claim in legacy.registry.claims().values() {
            let action = legacy
                .registry
                .action(claim.action_id())
                .ok_or_else(|| corrupted("legacy dividend claim references a missing action"))?;
            let domain_claim = DividendIncomeDomainClaimV1::explicit_dividend(action, claim)?;
            let key = domain_claim.key()?;
            if domain_claims.insert(key, domain_claim).is_some() {
                return Err(corrupted(
                    "legacy dividend claims collide on account, instrument and period",
                ));
            }
        }
        let mut migrated = legacy;
        migrated.schema_version = DIVIDEND_RUNTIME_SCHEMA_VERSION;
        migrated.domain_claims = domain_claims;
        migrated.state_hash = migrated.compute_state_hash()?;
        migrated.validate()?;
        Ok(migrated)
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回运行时身份。
    #[must_use]
    pub fn runtime_id(&self) -> &str {
        &self.runtime_id
    }

    /// 返回当前服务日。
    #[must_use]
    pub const fn service_day(&self) -> Option<u64> {
        self.service_day
    }

    /// 返回最近记录日高水位。
    #[must_use]
    pub const fn last_record_day(&self) -> Option<u64> {
        self.last_record_day
    }

    /// 返回最近支付观测日高水位。
    #[must_use]
    pub const fn last_payment_day(&self) -> Option<u64> {
        self.last_payment_day
    }

    /// 返回底层公告/claim 注册表。
    #[must_use]
    pub const fn registry(&self) -> &DividendRegistryV1 {
        &self.registry
    }

    /// 返回记录日输入回执。
    #[must_use]
    pub fn record_receipt(&self, action_id: &str) -> Option<&DividendRecordInputReceiptV1> {
        self.record_receipts.get(action_id)
    }

    pub(crate) fn record_receipts_for_encoding(
        &self,
    ) -> &BTreeMap<String, DividendRecordInputReceiptV1> {
        &self.record_receipts
    }

    /// 返回 claim 最新支付回执。
    #[must_use]
    pub fn payment_receipt(&self, claim_id: &str) -> Option<&DividendPaymentReceiptV1> {
        self.payment_receipts.get(claim_id)
    }

    /// 返回全部支付回执。
    #[must_use]
    pub const fn payment_receipts(&self) -> &BTreeMap<String, DividendPaymentReceiptV1> {
        &self.payment_receipts
    }

    /// 返回全部唯一入账域 claim。
    #[must_use]
    pub const fn domain_claims(
        &self,
    ) -> &BTreeMap<DividendIncomeDomainKeyV1, DividendIncomeDomainClaimV1> {
        &self.domain_claims
    }

    pub(crate) fn domain_claims_for_encoding(
        &self,
    ) -> &BTreeMap<DividendIncomeDomainKeyV1, DividendIncomeDomainClaimV1> {
        &self.domain_claims
    }

    /// 查询指定账户、标的与周期的唯一入账域 claim。
    #[must_use]
    pub fn domain_claim(
        &self,
        account_id: &str,
        instrument_id: &str,
        period: u64,
    ) -> Option<&DividendIncomeDomainClaimV1> {
        let key =
            DividendIncomeDomainKeyV1::new(account_id.to_owned(), instrument_id.to_owned(), period)
                .ok()?;
        self.domain_claims.get(&key)
    }

    /// 返回运行时规范哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 按公司目录公司/股票映射重建完整分红运行时及其派生身份。
    pub fn rekey_company_catalog(
        &self,
        company_ids: &BTreeMap<String, String>,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<DividendRuntimeRekeyV1, DividendRuntimeError> {
        self.validate()?;
        let (registry, claim_ids) = self
            .registry
            .rekey_company_catalog(company_ids, instrument_ids)
            .map_err(map_dividend_error)?;

        let mut record_receipts = BTreeMap::new();
        for (action_id, legacy_receipt) in &self.record_receipts {
            let legacy_action = self
                .registry
                .action(action_id)
                .ok_or_else(|| corrupted("record receipt references a missing action"))?;
            let legacy_positions = dividend_positions_for_action(
                &self.registry,
                action_id,
                legacy_action.instrument_id(),
            )?;
            if compute_input_hash(legacy_action.instrument_id(), &legacy_positions)?
                != legacy_receipt.input_hash()
            {
                return Err(corrupted(
                    "record receipt input hash does not close against claim-derived positions",
                ));
            }
            let target_action = registry
                .action(action_id)
                .ok_or_else(|| corrupted("migrated record receipt action is missing"))?;
            if legacy_receipt.record_day() != target_action.record_day() {
                return Err(corrupted(
                    "migrated record receipt day differs from its action",
                ));
            }
            let target_positions =
                dividend_positions_for_action(&registry, action_id, target_action.instrument_id())?;
            let input_hash = compute_input_hash(target_action.instrument_id(), &target_positions)?;
            let mut mapped_claim_ids = Vec::with_capacity(legacy_receipt.claim_ids().len());
            for claim_id in legacy_receipt.claim_ids() {
                mapped_claim_ids.push(
                    claim_ids
                        .get(claim_id)
                        .cloned()
                        .ok_or_else(|| corrupted("record receipt references an unmapped claim"))?,
                );
            }
            mapped_claim_ids.sort();
            if mapped_claim_ids.windows(2).any(|pair| pair[0] == pair[1]) {
                return Err(corrupted(
                    "migrated record receipt claim identities collide",
                ));
            }
            record_receipts.insert(
                action_id.clone(),
                DividendRecordInputReceiptV1::new(
                    action_id.clone(),
                    legacy_receipt.record_day(),
                    input_hash,
                    mapped_claim_ids,
                )?,
            );
        }

        let mut payment_receipts = BTreeMap::new();
        let mut payment_item_identities = BTreeMap::new();
        for (legacy_claim_id, legacy_receipt) in &self.payment_receipts {
            let legacy_claim = self
                .registry
                .claim(legacy_claim_id)
                .ok_or_else(|| corrupted("payment receipt references a missing claim"))?;
            let target_claim_id = claim_ids
                .get(legacy_claim_id)
                .cloned()
                .ok_or_else(|| corrupted("payment receipt claim identity is unmapped"))?;
            let target_claim = registry
                .claim(&target_claim_id)
                .ok_or_else(|| corrupted("migrated payment receipt claim is missing"))?;
            if target_claim.action_id() != legacy_receipt.action_id()
                || target_claim.amount() != legacy_claim.amount()
            {
                return Err(corrupted(
                    "migrated payment receipt does not close with its claim",
                ));
            }
            let legacy_item = DividendPaymentItemV1::from_claim_cumulative(
                legacy_claim,
                legacy_receipt.previous_cumulative_paid_amount(),
            )?;
            let target_item = DividendPaymentItemV1::from_claim_cumulative(
                target_claim,
                legacy_receipt.previous_cumulative_paid_amount(),
            )?;
            let legacy_item_identity = legacy_item.identity_hash()?;
            let target_item_identity = target_item.identity_hash()?;
            if payment_item_identities
                .insert(legacy_item_identity.clone(), target_item_identity.clone())
                .is_some()
            {
                return Err(corrupted(
                    "payment item identity is duplicated during company migration",
                ));
            }
            let ledger_transaction_id = rekey_payment_receipt_ledger_transaction_id(
                legacy_receipt.ledger_transaction_id(),
                legacy_claim_id,
                &target_claim_id,
                &legacy_item_identity,
                &target_item_identity,
            )?;
            let target_receipt = DividendPaymentReceiptV1::new(
                target_claim_id.clone(),
                legacy_receipt.action_id().to_owned(),
                ledger_transaction_id,
                legacy_receipt.status(),
                legacy_receipt.previous_cumulative_paid_amount(),
                legacy_receipt.cumulative_paid_amount(),
                target_claim.amount(),
                legacy_receipt.observed_day(),
            )?;
            if payment_receipts
                .insert(target_claim_id, target_receipt)
                .is_some()
            {
                return Err(corrupted(
                    "migrated payment receipts collide on claim identity",
                ));
            }
        }

        let mut domain_claims = BTreeMap::new();
        for (legacy_key, legacy_claim) in &self.domain_claims {
            let mapped_instrument = instrument_ids
                .get(legacy_claim.instrument_id())
                .cloned()
                .ok_or_else(|| {
                    corrupted(
                        "missing company catalog mapping for dividend domain claim instrument",
                    )
                })?;
            let mapped_claim = legacy_claim.rekeyed(mapped_instrument)?;
            let mapped_key = mapped_claim.key()?;
            if mapped_key.account_id() != legacy_key.account_id()
                || mapped_key.period() != legacy_key.period()
            {
                return Err(corrupted(
                    "dividend domain claim key changed outside instrument migration",
                ));
            }
            if domain_claims.insert(mapped_key, mapped_claim).is_some() {
                return Err(corrupted(
                    "migrated dividend domain claims collide on account, instrument and period",
                ));
            }
        }

        let candidate = Self {
            schema_version: self.schema_version,
            runtime_id: self.runtime_id.clone(),
            registry,
            service_day: self.service_day,
            last_record_day: self.last_record_day,
            last_payment_day: self.last_payment_day,
            record_receipts,
            payment_receipts,
            domain_claims,
            state_hash: String::new(),
        };
        Ok(DividendRuntimeRekeyV1 {
            owner: finalize(candidate)?,
            claim_ids,
            payment_item_identities,
        })
    }

    /// 注册公告；同身份同载荷幂等。
    pub fn register_action(
        &mut self,
        action: DividendActionV1,
    ) -> Result<DividendActionMutationV1, DividendRuntimeError> {
        if let Some(existing) = self.registry.action(action.action_id()) {
            if existing == &action {
                return Ok(DividendActionMutationV1 {
                    action: existing.clone(),
                    outcome: DividendRuntimeOutcomeV1::Replayed,
                });
            }
            return Err(conflict(
                "dividendAction",
                "action identity has a different payload or lifecycle",
            ));
        }
        if self.registry.actions().len() >= MAX_DIVIDEND_ACTIONS_V1 {
            return Err(limit_error("dividend action limit is exhausted"));
        }
        let record_period = explicit_dividend_period(action.record_day())?;
        if self.domain_claims.iter().any(|(key, claim)| {
            claim.domain() == DividendIncomeDomainKindV1::MonthlyReport
                && key.instrument_id() == action.instrument_id()
                && key.period() == record_period
        }) {
            return Err(conflict(
                "dividendAction",
                "automatic monthly report already owns this instrument and entitlement period",
            ));
        }
        if self
            .service_day
            .is_some_and(|day| day > action.record_day())
        {
            return Err(invalid_day(
                "recordDay",
                "cannot register a dividend whose record day already passed",
            ));
        }
        let mut candidate = self.clone();
        candidate
            .registry
            .announce(action.clone())
            .map_err(map_dividend_error)?;
        *self = finalize(candidate)?;
        Ok(DividendActionMutationV1 {
            action,
            outcome: DividendRuntimeOutcomeV1::Applied,
        })
    }

    /// 在一个已关闭月度周期登记自动月报域；同载荷完全重放，其他差异整批拒绝。
    ///
    /// 该调用只冻结原版 `MonthlyReport` 的唯一入账权，不写现金账本；只有返回 `Applied`
    /// 的调用者随后才可把同一投影写入月报。任何显式域占位或同周期载荷差异都不会修改 owner。
    #[allow(clippy::too_many_arguments)]
    pub fn claim_monthly_report_period(
        &mut self,
        account_id: &str,
        reporting_day: u64,
        month_boundary_observed: bool,
        policy_version: &str,
        lines: &[DividendMonthlyReportClaimLineV1],
    ) -> Result<DividendMonthlyReportDomainResultV1, DividendRuntimeError> {
        let resolution = resolve_monthly_report_period(reporting_day, month_boundary_observed)?;
        if !resolution.closes_month {
            return Err(invalid_day(
                "monthlyClaim.reportingDay",
                "monthly report claim requires a month-closing callback day",
            ));
        }
        let account_id = require_identifier(account_id.to_owned(), "monthlyClaim.accountId", 160)?;
        let policy_version =
            require_identifier(policy_version.to_owned(), "monthlyClaim.policyVersion", 128)?;
        let mut candidate_claims = BTreeMap::new();
        for line in lines {
            let claim = DividendIncomeDomainClaimV1::monthly_report(
                &account_id,
                reporting_day,
                month_boundary_observed,
                &policy_version,
                line,
            )?;
            let key = claim.key()?;
            if candidate_claims.insert(key, claim).is_some() {
                return Err(invalid_input(
                    "monthlyClaim.lines",
                    "monthly report claim contains a duplicate instrument",
                ));
            }
        }
        for key in candidate_claims.keys() {
            if let Some(existing) = self.domain_claims.get(key) {
                if existing.domain() != DividendIncomeDomainKindV1::MonthlyReport {
                    return Err(conflict(
                        "dividendIncomeDomain",
                        "explicit dividend already owns this account, instrument and period",
                    ));
                }
            }
        }
        let existing_auto = self
            .domain_claims
            .iter()
            .filter(|(_, claim)| {
                claim.domain() == DividendIncomeDomainKindV1::MonthlyReport
                    && claim.period() == resolution.period
                    && claim.account_id() == account_id.as_str()
            })
            .map(|(key, claim)| (key.clone(), claim.clone()))
            .collect::<BTreeMap<_, _>>();
        if !existing_auto.is_empty() {
            if existing_auto == candidate_claims {
                return Ok(DividendMonthlyReportDomainResultV1 {
                    period: resolution.period,
                    reporting_day,
                    outcome: DividendRuntimeOutcomeV1::Replayed,
                });
            }
            return Err(conflict(
                "dividendIncomeDomain",
                "monthly report claims differ from the frozen payload for this period",
            ));
        }
        if candidate_claims.is_empty() {
            return Ok(DividendMonthlyReportDomainResultV1 {
                period: resolution.period,
                reporting_day,
                outcome: DividendRuntimeOutcomeV1::Applied,
            });
        }
        let mut candidate = self.clone();
        candidate.domain_claims.extend(candidate_claims);
        *self = finalize(candidate)?;
        Ok(DividendMonthlyReportDomainResultV1 {
            period: resolution.period,
            reporting_day,
            outcome: DividendRuntimeOutcomeV1::Applied,
        })
    }

    /// 在记录日前取消公告。
    pub fn cancel_action(
        &mut self,
        action_id: &str,
        service_day: u64,
    ) -> Result<DividendActionMutationV1, DividendRuntimeError> {
        let current_service_day = self.require_service_day()?;
        if service_day != current_service_day {
            return Err(invalid_day(
                "serviceDay",
                "cancellation must use the current runtime service day",
            ));
        }
        let action = self
            .registry
            .action(action_id)
            .ok_or_else(|| not_found("actionId", "dividend action does not exist"))?
            .clone();
        if action.status() == DividendActionStatusV1::Cancelled {
            return Ok(DividendActionMutationV1 {
                action,
                outcome: DividendRuntimeOutcomeV1::Replayed,
            });
        }
        if self.record_receipts.contains_key(action_id) {
            return Err(invalid_state(
                "dividend action already froze record-day positions",
            ));
        }
        let mut candidate = self.clone();
        candidate
            .registry
            .action_mut(action_id)
            .ok_or_else(|| not_found("actionId", "dividend action does not exist"))?
            .cancel(service_day)
            .map_err(map_dividend_error)?;
        let action = candidate
            .registry
            .action(action_id)
            .ok_or_else(|| not_found("actionId", "dividend action does not exist"))?
            .clone();
        *self = finalize(candidate)?;
        Ok(DividendActionMutationV1 {
            action,
            outcome: DividendRuntimeOutcomeV1::Applied,
        })
    }

    /// 在精确记录日冻结持仓输入并生成 claim。
    pub fn freeze_record_day(
        &mut self,
        action_id: &str,
        record_day: u64,
        positions: &DividendPositionSnapshotV1,
    ) -> Result<DividendRecordDayResultV1, DividendRuntimeError> {
        let current_day = self.require_service_day()?;
        if current_day != record_day {
            return Err(invalid_day(
                "recordDay",
                "record-day input must be frozen on the exact runtime service day",
            ));
        }
        let action = self
            .registry
            .action(action_id)
            .ok_or_else(|| not_found("actionId", "dividend action does not exist"))?
            .clone();
        if action.record_day() != record_day {
            return Err(invalid_day(
                "recordDay",
                "requested day is not the action record day",
            ));
        }
        if action.status() == DividendActionStatusV1::Cancelled {
            return Err(invalid_state(
                "cancelled dividend action cannot freeze input",
            ));
        }
        validate_position_snapshot(&action, positions)?;
        let input_hash = compute_input_hash(action.instrument_id(), positions)?;
        if let Some(existing) = self.record_receipts.get(action_id) {
            if existing.record_day == record_day && existing.input_hash == input_hash {
                return record_day_result_from_receipt(
                    &self.registry,
                    existing,
                    DividendRuntimeOutcomeV1::Replayed,
                );
            }
            return Err(conflict(
                "recordDay",
                "record-day positions differ from the frozen input",
            ));
        }
        let mut candidate = self.clone();
        let instrument_id = action.instrument_id().to_owned();
        let action_state = candidate
            .registry
            .action_mut(action_id)
            .ok_or_else(|| not_found("actionId", "dividend action does not exist"))?;
        if action_state.status() == DividendActionStatusV1::Announced {
            action_state
                .mark_recorded(record_day)
                .map_err(map_dividend_error)?;
        } else if action_state.status() != DividendActionStatusV1::Recorded {
            return Err(invalid_state(
                "dividend action is not recordable in its current lifecycle",
            ));
        }
        let mut claims = Vec::new();
        let mut claim_statuses = Vec::new();
        if let Some(accounts) = positions.get(&instrument_id) {
            for (account_id, signed_units) in accounts {
                if let Some((claim, status)) = candidate
                    .registry
                    .record_claim(
                        action_id,
                        account_id,
                        &instrument_id,
                        *signed_units,
                        record_day,
                    )
                    .map_err(map_dividend_error)?
                {
                    claims.push(claim);
                    claim_statuses.push(status);
                }
            }
        }
        if candidate.registry.claims().len() > MAX_DIVIDEND_CLAIMS_V1 {
            return Err(limit_error("dividend claim limit is exhausted"));
        }
        for claim in &claims {
            let domain_claim = DividendIncomeDomainClaimV1::explicit_dividend(&action, claim)?;
            let key = domain_claim.key()?;
            if let Some(existing) = candidate.domain_claims.get(&key) {
                if existing != &domain_claim {
                    return Err(conflict(
                        "dividendIncomeDomain",
                        "account, instrument and payment period already have another income domain",
                    ));
                }
            } else {
                candidate.domain_claims.insert(key, domain_claim);
            }
        }
        let claim_ids = claims
            .iter()
            .map(|claim| claim.claim_id().to_owned())
            .collect::<Vec<_>>();
        let receipt = DividendRecordInputReceiptV1::new(
            action_id.to_owned(),
            record_day,
            input_hash,
            claim_ids,
        )?;
        candidate
            .record_receipts
            .insert(action_id.to_owned(), receipt.clone());
        candidate.last_record_day = Some(
            candidate
                .last_record_day
                .map_or(record_day, |day| day.max(record_day)),
        );
        *self = finalize(candidate)?;
        Ok(DividendRecordDayResultV1 {
            receipt,
            claims,
            claim_statuses,
            outcome: DividendRuntimeOutcomeV1::Applied,
        })
    }

    /// 推进服务日，并把到支付日的 RECORDED action 转为 PAYABLE。
    pub fn advance_to(
        &mut self,
        service_day: u64,
    ) -> Result<DividendServiceAdvanceV1, DividendRuntimeError> {
        if self.service_day.is_some_and(|day| service_day < day) {
            return Err(invalid_day(
                "serviceDay",
                "dividend runtime day cannot move backward",
            ));
        }
        let previous_day = self.service_day;
        let mut candidate = self.clone();
        candidate.service_day = Some(service_day);
        let mut newly_payable = Vec::new();
        let action_ids = candidate
            .registry
            .actions()
            .keys()
            .cloned()
            .collect::<Vec<_>>();
        for action_id in action_ids {
            let action = candidate
                .registry
                .action(&action_id)
                .ok_or_else(|| not_found("actionId", "dividend action is missing"))?
                .clone();
            match action.status() {
                DividendActionStatusV1::Announced => {
                    if service_day > action.record_day() {
                        return Err(invalid_state(
                            "service day passed an unfrozen dividend record day",
                        ));
                    }
                }
                DividendActionStatusV1::Recorded => {
                    if service_day >= action.pay_day() {
                        candidate
                            .registry
                            .action_mut(&action_id)
                            .ok_or_else(|| not_found("actionId", "dividend action is missing"))?
                            .mark_payable(action.pay_day())
                            .map_err(map_dividend_error)?;
                        newly_payable.push(action_id);
                    }
                }
                DividendActionStatusV1::Payable
                | DividendActionStatusV1::Paid
                | DividendActionStatusV1::Cancelled => {}
            }
        }
        *self = finalize(candidate)?;
        Ok(DividendServiceAdvanceV1 {
            previous_day,
            current_day: service_day,
            newly_payable_action_ids: newly_payable,
        })
    }

    /// 输出某 action 当前尚未完整支付的全部 claim。
    pub fn prepare_payment_batch(
        &self,
        action_id: &str,
    ) -> Result<DividendPaymentBatchV1, DividendRuntimeError> {
        let service_day = self.require_service_day()?;
        let action = self
            .registry
            .action(action_id)
            .ok_or_else(|| not_found("actionId", "dividend action does not exist"))?;
        if !matches!(
            action.status(),
            DividendActionStatusV1::Payable | DividendActionStatusV1::Paid
        ) {
            return Err(invalid_state(
                "payment batch requires a payable or paid dividend action",
            ));
        }
        if service_day < action.pay_day() {
            return Err(invalid_day(
                "serviceDay",
                "payment batch cannot be produced before pay day",
            ));
        }
        let items = self
            .registry
            .claims()
            .values()
            .filter(|claim| claim.action_id() == action_id)
            .filter_map(|claim| {
                let receipt = self.payment_receipts.get(claim.claim_id());
                if receipt.is_some_and(|value| value.status() == DividendPaymentStatusV1::Paid) {
                    None
                } else {
                    Some(DividendPaymentItemV1::new(claim, receipt))
                }
            })
            .collect::<Result<Vec<_>, _>>()?;
        DividendPaymentBatchV1::new(action_id.to_owned(), action.pay_day(), items)
    }

    /// 记录外部账本结果；部分支付和失败可在后续重试。
    #[allow(clippy::too_many_arguments)]
    pub fn record_payment_result(
        &mut self,
        claim_id: &str,
        ledger_transaction_id: Option<String>,
        status: DividendPaymentStatusV1,
        cumulative_paid_amount: Money,
        observed_day: u64,
    ) -> Result<DividendPaymentMutationV1, DividendRuntimeError> {
        let service_day = self.require_service_day()?;
        if observed_day > service_day {
            return Err(invalid_day(
                "observedDay",
                "payment receipt cannot be newer than the runtime day",
            ));
        }
        let claim = self
            .registry
            .claim(claim_id)
            .ok_or_else(|| not_found("claimId", "dividend claim does not exist"))?
            .clone();
        let action = self
            .registry
            .action(claim.action_id())
            .ok_or_else(|| not_found("actionId", "dividend action does not exist"))?
            .clone();
        if !matches!(
            action.status(),
            DividendActionStatusV1::Payable | DividendActionStatusV1::Paid
        ) {
            return Err(invalid_state(
                "payment receipt requires a PAYABLE or PAID dividend action",
            ));
        }
        if observed_day < action.pay_day() {
            return Err(invalid_day(
                "observedDay",
                "payment receipt cannot precede pay day",
            ));
        }
        if let Some(existing) = self.payment_receipts.get(claim_id) {
            if existing.ledger_transaction_id() == ledger_transaction_id.as_deref()
                && existing.status() == status
                && existing.cumulative_paid_amount() == cumulative_paid_amount
                && existing.observed_day() == observed_day
            {
                return Ok(DividendPaymentMutationV1 {
                    receipt: existing.clone(),
                    action_paid: action.status() == DividendActionStatusV1::Paid,
                    outcome: DividendRuntimeOutcomeV1::Replayed,
                });
            }
        }
        let previous_cumulative_paid_amount = self.payment_receipts.get(claim_id).map_or(
            Money::zero(),
            DividendPaymentReceiptV1::cumulative_paid_amount,
        );
        let receipt = DividendPaymentReceiptV1::new(
            claim_id.to_owned(),
            claim.action_id().to_owned(),
            ledger_transaction_id,
            status,
            previous_cumulative_paid_amount,
            cumulative_paid_amount,
            claim.amount(),
            observed_day,
        )?;
        if let Some(existing) = self.payment_receipts.get(claim_id) {
            if existing == &receipt {
                return Ok(DividendPaymentMutationV1 {
                    receipt: existing.clone(),
                    action_paid: action.status() == DividendActionStatusV1::Paid,
                    outcome: DividendRuntimeOutcomeV1::Replayed,
                });
            }
            if action.status() == DividendActionStatusV1::Paid {
                return Err(conflict(
                    "paymentReceipt",
                    "paid claim cannot accept a different settlement",
                ));
            }
            validate_receipt_progress(existing, &receipt)?;
        }
        if self.last_payment_day.is_some_and(|day| observed_day < day) {
            return Err(invalid_day(
                "observedDay",
                "payment receipt high water cannot move backward",
            ));
        }
        if action.status() == DividendActionStatusV1::Paid {
            return Err(conflict(
                "paymentReceipt",
                "paid action cannot accept a new claim settlement",
            ));
        }
        let mut candidate = self.clone();
        candidate
            .payment_receipts
            .insert(claim_id.to_owned(), receipt.clone());
        if candidate.payment_receipts.len() > MAX_DIVIDEND_PAYMENT_RECEIPTS_V1 {
            return Err(limit_error("dividend payment receipt limit is exhausted"));
        }
        candidate.last_payment_day = Some(
            candidate
                .last_payment_day
                .map_or(observed_day, |day| day.max(observed_day)),
        );
        let action_paid = candidate.all_claims_paid(claim.action_id())?;
        if action_paid {
            candidate
                .registry
                .action_mut(claim.action_id())
                .ok_or_else(|| not_found("actionId", "dividend action is missing"))?
                .mark_paid()
                .map_err(map_dividend_error)?;
        }
        *self = finalize(candidate)?;
        Ok(DividendPaymentMutationV1 {
            receipt,
            action_paid,
            outcome: DividendRuntimeOutcomeV1::Applied,
        })
    }

    /// 当 action 没有 claim 或全部 claim 已支付时，把 action 标记 PAID。
    pub fn mark_action_paid(
        &mut self,
        action_id: &str,
        observed_day: u64,
    ) -> Result<DividendActionMutationV1, DividendRuntimeError> {
        let service_day = self.require_service_day()?;
        if observed_day > service_day {
            return Err(invalid_day(
                "observedDay",
                "action payment cannot be newer than the runtime day",
            ));
        }
        let action = self
            .registry
            .action(action_id)
            .ok_or_else(|| not_found("actionId", "dividend action does not exist"))?
            .clone();
        if action.status() == DividendActionStatusV1::Paid {
            return Ok(DividendActionMutationV1 {
                action,
                outcome: DividendRuntimeOutcomeV1::Replayed,
            });
        }
        if action.status() != DividendActionStatusV1::Payable {
            return Err(invalid_state(
                "only a PAYABLE dividend action can be marked paid",
            ));
        }
        if observed_day < action.pay_day() {
            return Err(invalid_day(
                "observedDay",
                "action payment cannot precede pay day",
            ));
        }
        if self.last_payment_day.is_some_and(|day| observed_day < day) {
            return Err(invalid_day(
                "observedDay",
                "action payment high water cannot move backward",
            ));
        }
        if !self.all_claims_paid(action_id)? {
            return Err(invalid_state("dividend action still has unpaid claims"));
        }
        let mut candidate = self.clone();
        candidate
            .registry
            .action_mut(action_id)
            .ok_or_else(|| not_found("actionId", "dividend action is missing"))?
            .mark_paid()
            .map_err(map_dividend_error)?;
        candidate.last_payment_day = Some(
            candidate
                .last_payment_day
                .map_or(observed_day, |day| day.max(observed_day)),
        );
        *self = finalize(candidate)?;
        let action = self
            .registry
            .action(action_id)
            .ok_or_else(|| not_found("actionId", "dividend action is missing"))?
            .clone();
        Ok(DividendActionMutationV1 {
            action,
            outcome: DividendRuntimeOutcomeV1::Applied,
        })
    }

    pub(crate) fn validate(&self) -> Result<(), DividendRuntimeError> {
        if self.schema_version != DIVIDEND_RUNTIME_SCHEMA_VERSION {
            return Err(DividendRuntimeError::new(
                DividendRuntimeErrorCodeV1::UnsupportedVersion,
                "dividendRuntime.schemaVersion",
                "unsupported dividend runtime state schema",
            ));
        }
        self.validate_common()?;
        self.validate_domain_claims()?;
        if self.compute_state_hash()? != self.state_hash {
            return Err(corrupted("dividend runtime state hash mismatch"));
        }
        Ok(())
    }

    fn validate_common(&self) -> Result<(), DividendRuntimeError> {
        require_identifier(self.runtime_id.clone(), "runtimeId", 128)?;
        if self.registry.actions().len() > MAX_DIVIDEND_ACTIONS_V1
            || self.registry.claims().len() > MAX_DIVIDEND_CLAIMS_V1
            || self.payment_receipts.len() > MAX_DIVIDEND_PAYMENT_RECEIPTS_V1
            || self.record_receipts.len() > self.registry.actions().len()
        {
            return Err(limit_error("dividend runtime collection exceeds its limit"));
        }
        if let Some(day) = self.service_day {
            if self.last_record_day.is_some_and(|value| value > day)
                || self.last_payment_day.is_some_and(|value| value > day)
            {
                return Err(invalid_day(
                    "serviceDay",
                    "runtime high-water day exceeds the service day",
                ));
            }
        } else if self.last_record_day.is_some() || self.last_payment_day.is_some() {
            return Err(invalid_state(
                "high-water day exists without a runtime service day",
            ));
        }
        self.validate_actions()?;
        self.validate_claims()?;
        self.validate_record_receipts()?;
        self.validate_payment_receipts()?;
        Ok(())
    }

    fn validate_actions(&self) -> Result<(), DividendRuntimeError> {
        for (action_id, action) in self.registry.actions() {
            if action_id != action.action_id() {
                return Err(corrupted("dividend action map key mismatch"));
            }
            let has_record_receipt = self.record_receipts.contains_key(action_id);
            match action.status() {
                DividendActionStatusV1::Announced => {
                    if has_record_receipt {
                        return Err(corrupted(
                            "announced dividend action contains a record-day receipt",
                        ));
                    }
                }
                DividendActionStatusV1::Cancelled => {
                    if has_record_receipt {
                        return Err(corrupted(
                            "cancelled dividend action contains a record-day receipt",
                        ));
                    }
                }
                DividendActionStatusV1::Recorded
                | DividendActionStatusV1::Payable
                | DividendActionStatusV1::Paid => {
                    if !has_record_receipt {
                        return Err(corrupted(
                            "recorded dividend action is missing its frozen input receipt",
                        ));
                    }
                }
            }
            if matches!(
                action.status(),
                DividendActionStatusV1::Payable | DividendActionStatusV1::Paid
            ) {
                let service_day = self.service_day.ok_or_else(|| {
                    invalid_state("payable dividend action requires a runtime service day")
                })?;
                if service_day < action.pay_day() {
                    return Err(invalid_day(
                        "serviceDay",
                        "payable dividend action cannot precede its pay day",
                    ));
                }
            }
            if matches!(
                action.status(),
                DividendActionStatusV1::Announced | DividendActionStatusV1::Cancelled
            ) && self
                .registry
                .claims()
                .values()
                .any(|claim| claim.action_id() == action_id)
            {
                return Err(corrupted("unrecorded dividend action contains claims"));
            }
        }
        Ok(())
    }

    fn validate_domain_claims(&self) -> Result<(), DividendRuntimeError> {
        let mut expected_explicit = BTreeMap::new();
        for claim in self.registry.claims().values() {
            let action = self
                .registry
                .action(claim.action_id())
                .ok_or_else(|| corrupted("dividend domain claim references a missing action"))?;
            let domain_claim = DividendIncomeDomainClaimV1::explicit_dividend(action, claim)?;
            let key = domain_claim.key()?;
            if expected_explicit.insert(key, domain_claim).is_some() {
                return Err(corrupted(
                    "explicit dividend claims collide on account, instrument and payment period",
                ));
            }
        }
        for (key, claim) in &self.domain_claims {
            claim.validate()?;
            if claim.key()? != *key {
                return Err(corrupted(
                    "dividend domain claim map key differs from its payload",
                ));
            }
            match claim.domain() {
                DividendIncomeDomainKindV1::MonthlyReport => {
                    if claim.owner_id() != MONTHLY_REPORT_DIVIDEND_DOMAIN_OWNER_V1
                        || claim.record_day() != claim.pay_day()
                    {
                        return Err(corrupted(
                            "monthly report domain claim has an invalid owner or settlement day",
                        ));
                    }
                    let close_period = resolve_monthly_report_close_period(claim.record_day())?;
                    if close_period != claim.period() || claim.clean_mark_raw() <= 0 {
                        return Err(corrupted(
                            "monthly report domain claim does not close with its reporting day",
                        ));
                    }
                }
                DividendIncomeDomainKindV1::ExplicitDividend => {
                    let expected = expected_explicit.get(key).ok_or_else(|| {
                        corrupted("explicit dividend domain claim has no matching registry claim")
                    })?;
                    if claim != expected {
                        return Err(corrupted(
                            "explicit dividend domain claim differs from its registry claim",
                        ));
                    }
                }
            }
        }
        for (key, expected) in expected_explicit {
            if self.domain_claims.get(&key) != Some(&expected) {
                return Err(corrupted(
                    "explicit dividend registry claim is missing its income domain ownership",
                ));
            }
        }
        Ok(())
    }

    fn validate_claims(&self) -> Result<(), DividendRuntimeError> {
        let mut claim_ids = BTreeSet::new();
        for (claim_id, claim) in self.registry.claims() {
            if claim_id != claim.claim_id() || !claim_ids.insert(claim_id.clone()) {
                return Err(corrupted(
                    "dividend claim identity is duplicated or invalid",
                ));
            }
            let action = self
                .registry
                .action(claim.action_id())
                .ok_or_else(|| corrupted("dividend claim references a missing action"))?;
            if action.instrument_id() != claim.instrument_id()
                || action.record_day() != claim.record_day()
                || claim.quantity_units() <= 0
                || claim.amount().minor_units() <= 0
            {
                return Err(corrupted("dividend claim does not close with its action"));
            }
            match claim.direction() {
                DividendEntitlementDirectionV1::Receivable
                | DividendEntitlementDirectionV1::Payable => {}
            }
        }
        Ok(())
    }

    fn validate_record_receipts(&self) -> Result<(), DividendRuntimeError> {
        let mut latest = None;
        for (action_id, receipt) in &self.record_receipts {
            receipt.validate()?;
            if receipt.action_id() != action_id {
                return Err(corrupted("record receipt map key mismatch"));
            }
            let action = self
                .registry
                .action(action_id)
                .ok_or_else(|| corrupted("record receipt references a missing action"))?;
            if receipt.record_day() != action.record_day() {
                return Err(corrupted(
                    "record receipt day differs from the dividend action",
                ));
            }
            for claim_id in receipt.claim_ids() {
                let claim = self
                    .registry
                    .claim(claim_id)
                    .ok_or_else(|| corrupted("record receipt references a missing claim"))?;
                if claim.action_id() != action_id {
                    return Err(corrupted("record receipt contains a cross-action claim"));
                }
            }
            let expected = self
                .registry
                .claims()
                .values()
                .filter(|claim| claim.action_id() == action_id)
                .map(|claim| claim.claim_id())
                .collect::<Vec<_>>();
            if expected != receipt.claim_ids() {
                return Err(corrupted(
                    "record receipt claim set does not match registry claims",
                ));
            }
            latest = Some(latest.map_or(receipt.record_day(), |day: u64| {
                day.max(receipt.record_day())
            }));
        }
        if latest != self.last_record_day {
            return Err(corrupted(
                "record-day high water does not match record receipts",
            ));
        }
        Ok(())
    }

    fn validate_payment_receipts(&self) -> Result<(), DividendRuntimeError> {
        let mut latest = None;
        for (claim_id, receipt) in &self.payment_receipts {
            receipt.validate()?;
            if receipt.claim_id() != claim_id {
                return Err(corrupted("payment receipt map key mismatch"));
            }
            let claim = self
                .registry
                .claim(claim_id)
                .ok_or_else(|| corrupted("payment receipt references a missing claim"))?;
            if claim.action_id() != receipt.action_id()
                || claim.amount()
                    != receipt
                        .cumulative_paid_amount()
                        .checked_add(receipt.remaining_amount())?
            {
                return Err(corrupted("payment receipt does not close with its claim"));
            }
            let action = self
                .registry
                .action(receipt.action_id())
                .ok_or_else(|| corrupted("payment receipt references a missing action"))?;
            if !matches!(
                action.status(),
                DividendActionStatusV1::Payable | DividendActionStatusV1::Paid
            ) {
                return Err(corrupted(
                    "payment receipt requires a payable or paid dividend action",
                ));
            }
            if receipt.status() == DividendPaymentStatusV1::Failed
                && receipt.previous_cumulative_paid_amount().minor_units() != 0
            {
                return Err(corrupted(
                    "failed payment receipt cannot follow a partial payment",
                ));
            }
            if receipt.observed_day() < action.pay_day()
                || self
                    .service_day
                    .is_some_and(|day| receipt.observed_day() > day)
            {
                return Err(invalid_day(
                    "paymentReceipt.observedDay",
                    "payment receipt day is outside the runtime timeline",
                ));
            }
            latest = Some(latest.map_or(receipt.observed_day(), |day: u64| {
                day.max(receipt.observed_day())
            }));
        }

        for (action_id, action) in self.registry.actions() {
            let mut has_claims = false;
            let mut has_payment_receipt = false;
            for claim in self
                .registry
                .claims()
                .values()
                .filter(|claim| claim.action_id() == action_id)
            {
                has_claims = true;
                has_payment_receipt |= self.payment_receipts.contains_key(claim.claim_id());
            }
            match action.status() {
                DividendActionStatusV1::Recorded if has_payment_receipt => {
                    return Err(corrupted(
                        "recorded dividend action contains a payment receipt",
                    ));
                }
                DividendActionStatusV1::Paid if !self.all_claims_paid(action_id)? => {
                    return Err(corrupted("paid dividend action contains an unpaid claim"));
                }
                DividendActionStatusV1::Payable
                    if has_claims && self.all_claims_paid(action_id)? =>
                {
                    return Err(corrupted("payable dividend action has no unpaid claim"));
                }
                DividendActionStatusV1::Announced
                | DividendActionStatusV1::Cancelled
                | DividendActionStatusV1::Recorded
                | DividendActionStatusV1::Payable
                | DividendActionStatusV1::Paid => {}
            }
        }

        let paid_empty_pay_day = self
            .registry
            .actions()
            .iter()
            .filter(|(action_id, action)| {
                action.status() == DividendActionStatusV1::Paid
                    && !self
                        .registry
                        .claims()
                        .values()
                        .any(|claim| claim.action_id() == *action_id)
            })
            .map(|(_, action)| action.pay_day())
            .max();
        let high_water_matches = match (latest, self.last_payment_day, paid_empty_pay_day) {
            (Some(latest_day), Some(last_day), Some(empty_day)) => {
                last_day >= latest_day.max(empty_day)
            }
            (Some(latest_day), Some(last_day), None) => last_day == latest_day,
            (Some(_), None, _) => false,
            (None, Some(last_day), Some(empty_day)) => last_day >= empty_day,
            (None, Some(_), None) => false,
            (None, None, None) => true,
            (None, None, Some(_)) => false,
        };
        if !high_water_matches {
            return Err(corrupted(
                "payment-day high water does not match payment receipts or paid actions",
            ));
        }
        Ok(())
    }

    fn all_claims_paid(&self, action_id: &str) -> Result<bool, DividendRuntimeError> {
        for claim in self
            .registry
            .claims()
            .values()
            .filter(|claim| claim.action_id() == action_id)
        {
            if self
                .payment_receipts
                .get(claim.claim_id())
                .is_none_or(|receipt| receipt.status() != DividendPaymentStatusV1::Paid)
            {
                return Ok(false);
            }
        }
        Ok(true)
    }

    fn require_service_day(&self) -> Result<u64, DividendRuntimeError> {
        self.service_day
            .ok_or_else(|| invalid_state("dividend runtime service day must be initialized"))
    }

    fn compute_state_hash(&self) -> Result<String, DividendRuntimeError> {
        let mut writer = new_writer(RUNTIME_STATE_DOMAIN)?;
        self.hash_state_fields(&mut writer, self.schema_version)?;
        for (key, claim) in &self.domain_claims {
            hash_text(&mut writer, key.account_id())?;
            hash_text(&mut writer, key.instrument_id())?;
            hash_day(&mut writer, key.period(), "period")?;
            hash_text(&mut writer, claim.payload_hash())?;
        }
        Ok(writer.finish_hex())
    }

    fn compute_legacy_v1_state_hash(&self) -> Result<String, DividendRuntimeError> {
        let mut writer = new_writer(LEGACY_RUNTIME_STATE_DOMAIN)?;
        self.hash_state_fields(&mut writer, LEGACY_DIVIDEND_RUNTIME_SCHEMA_VERSION)?;
        Ok(writer.finish_hex())
    }

    fn hash_state_fields(
        &self,
        writer: &mut CanonicalWriter,
        schema_version: u32,
    ) -> Result<(), DividendRuntimeError> {
        hash_unsigned(writer, schema_version, "schemaVersion")?;
        hash_text(writer, &self.runtime_id)?;
        hash_optional_long(writer, self.service_day, "serviceDay")?;
        hash_optional_long(writer, self.last_record_day, "lastRecordDay")?;
        hash_optional_long(writer, self.last_payment_day, "lastPaymentDay")?;
        for (action_id, action) in self.registry.actions() {
            hash_text(writer, action_id)?;
            hash_text(writer, action.action_hash())?;
            hash_text(writer, action.status().persisted_name())?;
        }
        for (claim_id, claim) in self.registry.claims() {
            hash_text(writer, claim_id)?;
            hash_text(writer, claim.claim_hash())?;
        }
        for (action_id, receipt) in &self.record_receipts {
            hash_text(writer, action_id)?;
            hash_text(writer, receipt.receipt_hash())?;
        }
        for (claim_id, receipt) in &self.payment_receipts {
            hash_text(writer, claim_id)?;
            hash_text(writer, receipt.receipt_hash())?;
        }
        Ok(())
    }
}

fn finalize(
    mut candidate: DividendRuntimeOwnerV1,
) -> Result<DividendRuntimeOwnerV1, DividendRuntimeError> {
    candidate.state_hash = candidate.compute_state_hash()?;
    candidate.validate()?;
    Ok(candidate)
}

fn dividend_positions_for_action(
    registry: &DividendRegistryV1,
    action_id: &str,
    instrument_id: &str,
) -> Result<DividendPositionSnapshotV1, DividendRuntimeError> {
    let mut accounts = BTreeMap::new();
    for claim in registry
        .claims()
        .values()
        .filter(|claim| claim.action_id() == action_id)
    {
        if claim.instrument_id() != instrument_id {
            return Err(corrupted(
                "dividend claim instrument differs from its action",
            ));
        }
        let signed_units = match claim.direction() {
            DividendEntitlementDirectionV1::Receivable => claim.quantity_units(),
            DividendEntitlementDirectionV1::Payable => claim
                .quantity_units()
                .checked_neg()
                .ok_or_else(|| corrupted("dividend claim quantity cannot be negated"))?,
        };
        if accounts
            .insert(claim.account_id().to_owned(), signed_units)
            .is_some()
        {
            return Err(corrupted(
                "dividend action has duplicate account claims during migration",
            ));
        }
    }
    let mut positions = DividendPositionSnapshotV1::new();
    positions.insert(instrument_id.to_owned(), accounts);
    Ok(positions)
}

fn rekey_payment_receipt_ledger_transaction_id(
    legacy: Option<&str>,
    legacy_claim_id: &str,
    target_claim_id: &str,
    legacy_item_identity: &str,
    target_item_identity: &str,
) -> Result<Option<String>, DividendRuntimeError> {
    let Some(legacy) = legacy else {
        return Ok(None);
    };
    if legacy == format!("dividend-payment-item-{legacy_item_identity}") {
        return Ok(Some(format!(
            "dividend-payment-item-{target_item_identity}"
        )));
    }
    if legacy == format!("dividend-payment-{legacy_claim_id}") {
        return Ok(Some(format!("dividend-payment-{target_claim_id}")));
    }
    if legacy.starts_with("dividend-payment-item-")
        || legacy.starts_with("dividend-payment-")
        || legacy.starts_with("dividend-accrual-")
    {
        return Err(corrupted(
            "payment receipt derived ledger transaction identity does not match its claim",
        ));
    }
    Ok(Some(legacy.to_owned()))
}

fn record_day_result_from_receipt(
    registry: &DividendRegistryV1,
    receipt: &DividendRecordInputReceiptV1,
    outcome: DividendRuntimeOutcomeV1,
) -> Result<DividendRecordDayResultV1, DividendRuntimeError> {
    let claims = receipt
        .claim_ids()
        .iter()
        .map(|claim_id| {
            registry
                .claim(claim_id)
                .cloned()
                .ok_or_else(|| corrupted("record receipt references a missing claim"))
        })
        .collect::<Result<Vec<_>, _>>()?;
    Ok(DividendRecordDayResultV1 {
        receipt: receipt.clone(),
        claims,
        claim_statuses: vec![DividendClaimStatusV1::Replayed; receipt.claim_ids().len()],
        outcome,
    })
}

fn validate_position_snapshot(
    action: &DividendActionV1,
    positions: &DividendPositionSnapshotV1,
) -> Result<(), DividendRuntimeError> {
    for instrument_id in positions.keys() {
        if instrument_id != action.instrument_id() {
            return Err(invalid_input(
                "positions.instrumentId",
                "record-day input contains an instrument outside the action",
            ));
        }
    }
    Ok(())
}

fn compute_input_hash(
    instrument_id: &str,
    positions: &DividendPositionSnapshotV1,
) -> Result<String, DividendRuntimeError> {
    let mut writer = new_writer(RECORD_INPUT_DOMAIN)?;
    hash_text(&mut writer, instrument_id)?;
    let accounts = positions.get(instrument_id);
    hash_count(
        &mut writer,
        accounts.map_or(0, BTreeMap::len),
        "accountCount",
    )?;
    if let Some(accounts) = accounts {
        for (account_id, signed_units) in accounts {
            hash_text(&mut writer, account_id)?;
            hash_long(&mut writer, *signed_units, "signedUnits")?;
        }
    }
    Ok(writer.finish_hex())
}

fn compute_payment_batch_hash(
    action_id: &str,
    pay_day: u64,
    items: &[DividendPaymentItemV1],
) -> Result<String, DividendRuntimeError> {
    let mut writer = new_writer(PAYMENT_BATCH_DOMAIN)?;
    hash_text(&mut writer, action_id)?;
    hash_day(&mut writer, pay_day, "payDay")?;
    hash_count(&mut writer, items.len(), "itemCount")?;
    for item in items {
        hash_text(&mut writer, item.claim_id())?;
        hash_text(&mut writer, item.action_id())?;
        hash_text(&mut writer, item.account_id())?;
        hash_text(&mut writer, item.instrument_id())?;
        hash_text(&mut writer, item.direction().persisted_name())?;
        hash_long(
            &mut writer,
            item.claim_amount().minor_units(),
            "claimAmountMinorUnits",
        )?;
        hash_long(
            &mut writer,
            item.cumulative_paid_amount().minor_units(),
            "cumulativePaidAmountMinorUnits",
        )?;
        hash_long(
            &mut writer,
            item.remaining_amount().minor_units(),
            "remainingAmountMinorUnits",
        )?;
        hash_text(&mut writer, item.ledger_source())?;
        hash_text(&mut writer, item.claim_hash())?;
    }
    Ok(writer.finish_hex())
}

fn validate_receipt_progress(
    existing: &DividendPaymentReceiptV1,
    next: &DividendPaymentReceiptV1,
) -> Result<(), DividendRuntimeError> {
    if existing.status() == DividendPaymentStatusV1::Paid {
        return Err(conflict(
            "paymentReceipt",
            "paid claim cannot accept a second settlement",
        ));
    }
    if next.observed_day() < existing.observed_day()
        || next.cumulative_paid_amount().minor_units()
            < existing.cumulative_paid_amount().minor_units()
    {
        return Err(invalid_day(
            "paymentReceipt",
            "payment receipt progress moved backward",
        ));
    }
    if existing.ledger_transaction_id().is_some()
        && existing.ledger_transaction_id() == next.ledger_transaction_id()
    {
        return Err(conflict(
            "paymentReceipt.ledgerTransactionId",
            "the same ledger transaction cannot be reused with a different receipt",
        ));
    }
    if existing.status() == DividendPaymentStatusV1::PartiallyPaid
        && next.status() == DividendPaymentStatusV1::Failed
    {
        return Err(conflict(
            "paymentReceipt.status",
            "a partially paid claim cannot move back to failed",
        ));
    }
    Ok(())
}

pub(crate) fn map_dividend_error(error: DividendError) -> DividendRuntimeError {
    DividendRuntimeError::new(
        DividendRuntimeErrorCodeV1::RegistryRejected,
        "dividendRegistry",
        error.to_string(),
    )
}

fn new_writer(domain: &str) -> Result<CanonicalWriter, DividendRuntimeError> {
    CanonicalWriter::new(domain).map_err(|error| {
        DividendRuntimeError::new(
            DividendRuntimeErrorCodeV1::CanonicalEncoding,
            "canonical",
            error.to_string(),
        )
    })
}

fn hash_text(writer: &mut CanonicalWriter, value: &str) -> Result<(), DividendRuntimeError> {
    writer.text(value).map_err(|error| {
        DividendRuntimeError::new(
            DividendRuntimeErrorCodeV1::CanonicalEncoding,
            "canonical",
            error.to_string(),
        )
    })
}

fn hash_long(
    writer: &mut CanonicalWriter,
    value: i64,
    tag: &str,
) -> Result<(), DividendRuntimeError> {
    writer.signed_long(tag, value).map_err(|error| {
        DividendRuntimeError::new(
            DividendRuntimeErrorCodeV1::CanonicalEncoding,
            "canonical",
            error.to_string(),
        )
    })
}

fn hash_unsigned(
    writer: &mut CanonicalWriter,
    value: u32,
    tag: &str,
) -> Result<(), DividendRuntimeError> {
    writer.unsigned_int(tag, value).map_err(|error| {
        DividendRuntimeError::new(
            DividendRuntimeErrorCodeV1::CanonicalEncoding,
            "canonical",
            error.to_string(),
        )
    })
}

fn hash_count(
    writer: &mut CanonicalWriter,
    value: usize,
    tag: &str,
) -> Result<(), DividendRuntimeError> {
    let value = u32::try_from(value)
        .map_err(|_| limit_error("canonical collection count exceeds unsigned 32-bit range"))?;
    hash_unsigned(writer, value, tag)
}

fn hash_day(
    writer: &mut CanonicalWriter,
    value: u64,
    tag: &'static str,
) -> Result<(), DividendRuntimeError> {
    let value =
        i64::try_from(value).map_err(|_| invalid_day(tag, "day exceeds Java signed-long range"))?;
    hash_long(writer, value, tag)
}

fn hash_optional_long(
    writer: &mut CanonicalWriter,
    value: Option<u64>,
    tag: &str,
) -> Result<(), DividendRuntimeError> {
    let value = value
        .map(|current| {
            i64::try_from(current).map_err(|_| {
                DividendRuntimeError::new(
                    DividendRuntimeErrorCodeV1::InvalidDay,
                    "canonical",
                    format!("{tag} day exceeds Java signed-long range"),
                )
            })
        })
        .transpose()?;
    writer.optional_signed_long(tag, value).map_err(|error| {
        DividendRuntimeError::new(
            DividendRuntimeErrorCodeV1::CanonicalEncoding,
            "canonical",
            error.to_string(),
        )
    })?;
    Ok(())
}

fn hash_optional_text(
    writer: &mut CanonicalWriter,
    value: Option<&str>,
) -> Result<(), DividendRuntimeError> {
    writer
        .optional_text("ledgerTransactionId", value)
        .map_err(|error| {
            DividendRuntimeError::new(
                DividendRuntimeErrorCodeV1::CanonicalEncoding,
                "canonical",
                error.to_string(),
            )
        })
}

fn require_identifier(
    value: String,
    field: &'static str,
    maximum: usize,
) -> Result<String, DividendRuntimeError> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(DividendRuntimeError::new(
            DividendRuntimeErrorCodeV1::InvalidInput,
            field,
            "identifier must be bounded visible ASCII without spaces",
        ));
    }
    Ok(value)
}

fn require_hash(value: String, field: &'static str) -> Result<String, DividendRuntimeError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(DividendRuntimeError::new(
            DividendRuntimeErrorCodeV1::InvalidInput,
            field,
            "hash must be 64 lower-case hexadecimal characters",
        ));
    }
    Ok(value)
}

fn validate_period(period: u64) -> Result<u64, DividendRuntimeError> {
    if period > (i64::MAX as u64) / GAME_DAYS_PER_DIVIDEND_PERIOD_V1 {
        return Err(invalid_day(
            "domainClaim.period",
            "dividend period exceeds the Java-long game-day calendar",
        ));
    }
    Ok(period)
}

fn require_java_long(value: u64, field: &'static str) -> Result<(), DividendRuntimeError> {
    if i64::try_from(value).is_err() {
        return Err(invalid_day(field, "day exceeds Java signed-long range"));
    }
    Ok(())
}

fn invalid_input(field: &'static str, diagnostic: &'static str) -> DividendRuntimeError {
    DividendRuntimeError::new(DividendRuntimeErrorCodeV1::InvalidInput, field, diagnostic)
}

fn invalid_day(field: &'static str, diagnostic: &'static str) -> DividendRuntimeError {
    DividendRuntimeError::new(DividendRuntimeErrorCodeV1::InvalidDay, field, diagnostic)
}

fn invalid_state(diagnostic: &'static str) -> DividendRuntimeError {
    DividendRuntimeError::new(
        DividendRuntimeErrorCodeV1::InvalidState,
        "dividendRuntime",
        diagnostic,
    )
}

fn conflict(field: &'static str, diagnostic: &'static str) -> DividendRuntimeError {
    DividendRuntimeError::new(DividendRuntimeErrorCodeV1::Conflict, field, diagnostic)
}

fn not_found(field: &'static str, diagnostic: &'static str) -> DividendRuntimeError {
    DividendRuntimeError::new(DividendRuntimeErrorCodeV1::NotFound, field, diagnostic)
}

fn corrupted(diagnostic: &'static str) -> DividendRuntimeError {
    DividendRuntimeError::new(
        DividendRuntimeErrorCodeV1::CorruptedSnapshot,
        "dividendRuntime",
        diagnostic,
    )
}

fn limit_error(diagnostic: &'static str) -> DividendRuntimeError {
    DividendRuntimeError::new(
        DividendRuntimeErrorCodeV1::LimitExceeded,
        "dividendRuntime",
        diagnostic,
    )
}

/// 分红运行时稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DividendRuntimeErrorCodeV1 {
    /// 输入字段无效。
    InvalidInput,
    /// 服务日、记录日、支付日或高水位顺序无效。
    InvalidDay,
    /// 当前生命周期不允许请求。
    InvalidState,
    /// 相同身份对应不同载荷。
    Conflict,
    /// 引用的 action 或 claim 不存在。
    NotFound,
    /// 外部账本身份缺失。
    MissingLedgerTransaction,
    /// 集合或快照超过限制。
    LimitExceeded,
    /// 已持久化状态损坏。
    CorruptedSnapshot,
    /// 快照 version 不受支持。
    UnsupportedVersion,
    /// 底层 registry 拒绝。
    RegistryRejected,
    /// 规范编码失败。
    CanonicalEncoding,
    /// JSON 非规范或解码失败。
    NonCanonicalJson,
}

/// 分红运行时稳定错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendRuntimeError {
    code: DividendRuntimeErrorCodeV1,
    field: &'static str,
    diagnostic: String,
}

impl DividendRuntimeError {
    pub(crate) fn new(
        code: DividendRuntimeErrorCodeV1,
        field: &'static str,
        diagnostic: impl Into<String>,
    ) -> Self {
        Self {
            code,
            field,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> DividendRuntimeErrorCodeV1 {
        self.code
    }

    /// 返回失败字段。
    #[must_use]
    pub const fn field(&self) -> &'static str {
        self.field
    }

    /// 返回诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for DividendRuntimeError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(
            formatter,
            "{:?} failure at {}: {}",
            self.code, self.field, self.diagnostic
        )
    }
}

impl std::error::Error for DividendRuntimeError {}

impl From<sxb_types::DomainError> for DividendRuntimeError {
    fn from(error: sxb_types::DomainError) -> Self {
        Self::new(
            DividendRuntimeErrorCodeV1::InvalidInput,
            "domain",
            error.to_string(),
        )
    }
}

pub(crate) fn runtime_bounds() -> (usize, usize, usize) {
    (
        MAX_DIVIDEND_ACTIONS_V1,
        MAX_DIVIDEND_CLAIMS_V1,
        MAX_DIVIDEND_PAYMENT_RECEIPTS_V1,
    )
}

pub(crate) fn runtime_snapshot_limit() -> usize {
    MAX_DIVIDEND_RUNTIME_SNAPSHOT_BYTES_V1
}
