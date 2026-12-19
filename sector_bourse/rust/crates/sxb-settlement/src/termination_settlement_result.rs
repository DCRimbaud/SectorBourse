//! NPC 多头股票现金结算命令的稳定结果和失败/恢复语义。
//!
//! APPLIED、REPLAYED、DEFERRED、REJECTED、CONFLICT 与 RECOVERY_REQUIRED 绑定批次、现金流、
//! 队列和公司生命周期是否提交，并携带稳定原因与恢复证据。状态与载荷必须相互匹配：正常结果
//! 不得带恢复证据，CONFLICT 必须来自相同幂等身份但不同命令，恢复必需必须给出可审计证据。
//!
//! 本模块只保存结果值，不执行恢复、不修改 owner、不写存档。调用方必须以 fail-closed 方式解释
//! 未应用状态，不能把 DEFERRED/REJECTED/CONFLICT 当作成功结算。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00

use sxb_canonical::CanonicalWriter;

use super::SettlementError;

/// NPC 多头股票现金结算命令的稳定结果状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationSettlementStatusV1 {
    /// 批次、现金流、队列和生命周期迁移均已提交。
    Applied,
    /// 精确返回此前已提交批次，且没有引入另一变更。
    Replayed,
    /// 正现金预算不足，无法结算一个完整单位。
    Deferred,
    /// 在任何状态改变前校验失败。
    Rejected,
    /// 命令身份与不同的已提交载荷冲突。
    Conflict,
    /// 可能残留部分发布，必须提供恢复证据。
    RecoveryRequired,
}

impl TerminationSettlementStatusV1 {
    pub(crate) const fn persisted_name(self) -> &'static str {
        match self {
            Self::Applied => "APPLIED",
            Self::Replayed => "REPLAYED",
            Self::Deferred => "DEFERRED",
            Self::Rejected => "REJECTED",
            Self::Conflict => "CONFLICT",
            Self::RecoveryRequired => "RECOVERY_REQUIRED",
        }
    }
}

/// 终止结算命令结果的稳定原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationSettlementReasonCodeV1 {
    /// 命令、预算或 generation 栅栏无效。
    InvalidCommand,
    /// 预期保存 generation 已过期。
    StaleGeneration,
    /// NPC 公司生命周期状态不可用。
    CompanyUnavailable,
    /// 公司不处于退市复核要求的生命周期。
    IllegalLifecycle,
    /// 已观察公司状态哈希与命令栅栏不一致。
    CompanyStateMismatch,
    /// 终止事件不可用。
    TerminationEventUnavailable,
    /// 终止事件与命令和计划无法闭合。
    TerminationEventMismatch,
    /// 执行计划不可用。
    PlanUnavailable,
    /// 执行计划未签发，或已无法与其价格记录闭合。
    PlanNotIssued,
    /// 绑定价格记录不可用或尚未认证。
    PriceRecordMismatch,
    /// 公共已提交市场时钟已过期，或未绑定该标的。
    StaleMarketClock,
    /// 已提交流动性报价无法与其父对象闭合。
    TerminationQuoteMismatch,
    /// 已提交流动性报价是 deferred, 已过期, 或代-过期。
    StaleTerminationQuote,
    /// 命令结算日与已提交时钟或报价不匹配。
    SettlementDayMismatch,
    /// 仍至少存在一个活动订单。
    ActiveOrders,
    /// 没有保留已提交的正多头持仓。
    NoPosition,
    /// 持仓批次证据无法闭合。
    PositionEvidenceMismatch,
    /// 现金账户证据无法闭合。
    CashEvidenceMismatch,
    /// 执行队列无法与已提交批次和计划闭合。
    QueueMismatch,
    /// 当前正现金预算不足，无法结算一个完整单位。
    NoLiquidity,
    /// 受检计算发生溢出。
    Overflow,
    /// 相同幂等身份被不同命令复用。
    IdempotencyConflict,
    /// 原子账本 owner 已拒绝完整批次。
    LedgerRejected,
    /// 完整回滚尚无法证明。
    RecoveryRequired,
}

impl TerminationSettlementReasonCodeV1 {
    pub(crate) const fn persisted_name(self) -> &'static str {
        match self {
            Self::InvalidCommand => "INVALID_COMMAND",
            Self::StaleGeneration => "STALE_GENERATION",
            Self::CompanyUnavailable => "COMPANY_UNAVAILABLE",
            Self::IllegalLifecycle => "ILLEGAL_LIFECYCLE",
            Self::CompanyStateMismatch => "COMPANY_STATE_MISMATCH",
            Self::TerminationEventUnavailable => "TERMINATION_EVENT_UNAVAILABLE",
            Self::TerminationEventMismatch => "TERMINATION_EVENT_MISMATCH",
            Self::PlanUnavailable => "PLAN_UNAVAILABLE",
            Self::PlanNotIssued => "PLAN_NOT_ISSUED",
            Self::PriceRecordMismatch => "PRICE_RECORD_MISMATCH",
            Self::StaleMarketClock => "STALE_MARKET_CLOCK",
            Self::TerminationQuoteMismatch => "TERMINATION_QUOTE_MISMATCH",
            Self::StaleTerminationQuote => "STALE_TERMINATION_QUOTE",
            Self::SettlementDayMismatch => "SETTLEMENT_DAY_MISMATCH",
            Self::ActiveOrders => "ACTIVE_ORDERS",
            Self::NoPosition => "NO_POSITION",
            Self::PositionEvidenceMismatch => "POSITION_EVIDENCE_MISMATCH",
            Self::CashEvidenceMismatch => "CASH_EVIDENCE_MISMATCH",
            Self::QueueMismatch => "QUEUE_MISMATCH",
            Self::NoLiquidity => "NO_LIQUIDITY",
            Self::Overflow => "OVERFLOW",
            Self::IdempotencyConflict => "IDEMPOTENCY_CONFLICT",
            Self::LedgerRejected => "LEDGER_REJECTED",
            Self::RecoveryRequired => "RECOVERY_REQUIRED",
        }
    }
}

/// 终止结算命令的不可变结构化结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationSettlementResultV1 {
    status: TerminationSettlementStatusV1,
    batch_id: Option<String>,
    cashflow_id: Option<String>,
    queue_id: Option<String>,
    reason_code: Option<TerminationSettlementReasonCodeV1>,
    recovery_evidence: Option<String>,
}

impl TerminationSettlementResultV1 {
    /// 创建一个已应用结果。
    #[must_use]
    pub fn applied(batch_id: String, cashflow_id: String, queue_id: String) -> Self {
        Self::success(
            TerminationSettlementStatusV1::Applied,
            batch_id,
            cashflow_id,
            queue_id,
        )
    }

    /// 创建一个精确重放结果。
    #[must_use]
    pub fn replayed(batch_id: String, cashflow_id: String, queue_id: String) -> Self {
        Self::success(
            TerminationSettlementStatusV1::Replayed,
            batch_id,
            cashflow_id,
            queue_id,
        )
    }

    /// 创建一个 budget-deferred 结果。
    #[must_use]
    pub fn deferred(reason_code: TerminationSettlementReasonCodeV1) -> Self {
        Self::failure(TerminationSettlementStatusV1::Deferred, reason_code)
    }

    /// 创建一个已拒绝结果。
    #[must_use]
    pub fn rejected(reason_code: TerminationSettlementReasonCodeV1) -> Self {
        Self::failure(TerminationSettlementStatusV1::Rejected, reason_code)
    }

    /// 创建一个 identity-conflict 结果。
    #[must_use]
    pub fn conflict() -> Self {
        Self::failure(
            TerminationSettlementStatusV1::Conflict,
            TerminationSettlementReasonCodeV1::IdempotencyConflict,
        )
    }

    /// 创建一个恢复-必需结果。
    ///
    /// # 错误
    ///
    /// 出错时返回错误当证据是 blank。
    pub fn recovery_required(evidence: String) -> Result<Self, SettlementError> {
        if evidence.trim().is_empty() {
            return Err(SettlementError::new("recovery evidence must not be blank"));
        }
        Ok(Self {
            status: TerminationSettlementStatusV1::RecoveryRequired,
            batch_id: None,
            cashflow_id: None,
            queue_id: None,
            reason_code: Some(TerminationSettlementReasonCodeV1::RecoveryRequired),
            recovery_evidence: Some(evidence),
        })
    }

    /// 返回结算结果。
    #[must_use]
    pub const fn status(&self) -> TerminationSettlementStatusV1 {
        self.status
    }

    /// 返回已提交批次身份用于成功 outcomes。
    #[must_use]
    pub fn batch_id(&self) -> Option<&str> {
        self.batch_id.as_deref()
    }

    /// 返回已提交现金流身份用于成功 outcomes。
    #[must_use]
    pub fn cashflow_id(&self) -> Option<&str> {
        self.cashflow_id.as_deref()
    }

    /// 返回结果队列身份用于成功 outcomes。
    #[must_use]
    pub fn queue_id(&self) -> Option<&str> {
        self.queue_id.as_deref()
    }

    /// 返回失败原因代码。
    #[must_use]
    pub const fn reason_code(&self) -> Option<TerminationSettlementReasonCodeV1> {
        self.reason_code
    }

    /// 返回恢复证据当 存在。
    #[must_use]
    pub fn recovery_evidence(&self) -> Option<&str> {
        self.recovery_evidence.as_deref()
    }

    /// 重新计算规范完整结果-载荷哈希。
    pub fn recompute_hash(&self) -> Result<String, SettlementError> {
        let mut writer = CanonicalWriter::new("TERMINATION_SETTLEMENT_RESULT_V1")
            .map_err(|failure| SettlementError::new(failure.to_string()))?;
        text(&mut writer, self.status.persisted_name())?;
        text(&mut writer, self.batch_id.as_deref().unwrap_or("none"))?;
        text(&mut writer, self.cashflow_id.as_deref().unwrap_or("none"))?;
        text(&mut writer, self.queue_id.as_deref().unwrap_or("none"))?;
        text(
            &mut writer,
            self.reason_code
                .map(TerminationSettlementReasonCodeV1::persisted_name)
                .unwrap_or("none"),
        )?;
        text(
            &mut writer,
            self.recovery_evidence.as_deref().unwrap_or("none"),
        )?;
        Ok(writer.finish_hex())
    }

    fn success(
        status: TerminationSettlementStatusV1,
        batch_id: String,
        cashflow_id: String,
        queue_id: String,
    ) -> Self {
        Self {
            status,
            batch_id: Some(batch_id),
            cashflow_id: Some(cashflow_id),
            queue_id: Some(queue_id),
            reason_code: None,
            recovery_evidence: None,
        }
    }

    fn failure(
        status: TerminationSettlementStatusV1,
        reason_code: TerminationSettlementReasonCodeV1,
    ) -> Self {
        Self {
            status,
            batch_id: None,
            cashflow_id: None,
            queue_id: None,
            reason_code: Some(reason_code),
            recovery_evidence: None,
        }
    }
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), SettlementError> {
    writer
        .text(value)
        .map_err(|failure| SettlementError::new(failure.to_string()))
}
