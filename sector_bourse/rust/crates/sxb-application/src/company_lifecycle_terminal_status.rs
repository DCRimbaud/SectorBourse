//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/company_lifecycle_terminal_status.rs
//! Crate：sxb-application
//!
//! 职责：
//!   把已提交生命周期、执行可用性、账户持仓和生产订单事实投影为终端终止就绪摘要。
//!
//! 边界与不变量：
//!   只读且不执行退市、结算、撤单或账本变更；数量和工作单汇总全部 checked，溢出显式不可用。
//!
//! 已知风险：
//!   输入生命周期与可用性仍由宿主适配器从已提交市场/公司视图复制，本模块不负责取得市场状态。
//!
//! 最近修改：2026-12-18
//! SXB-RUST-FILE-HEADER:END

use sxb_market::{InstrumentAvailability, InstrumentStatus};

/// 生命周期终止就绪投影的稳定输入失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyLifecycleTerminalStatusErrorV1 {
    /// 品种身份为空或只有空白。
    InvalidInstrumentId,
    /// 无法把活动订单数量表示为稳定 ABI 的有符号 64 位整数。
    ActiveOrderCountOverflow,
}

/// 单个品种面向玩家的不可变生命周期与终止就绪摘要。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyLifecycleTerminalStatusV1 {
    instrument_id: String,
    instrument_status: InstrumentStatus,
    availability: InstrumentAvailability,
    position_units: Option<i64>,
    active_order_count: i64,
    normally_tradable: bool,
    termination_pending: bool,
    has_residual_position: Option<bool>,
    blocked_by_active_orders: Option<bool>,
    cash_settlement_ready: Option<bool>,
    no_residual_position: Option<bool>,
    settled: bool,
}

impl CompanyLifecycleTerminalStatusV1 {
    /// 返回已规范化的品种身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回有效公司/市场生命周期。
    #[must_use]
    pub const fn instrument_status(&self) -> InstrumentStatus {
        self.instrument_status
    }

    /// 返回当前执行可用性。
    #[must_use]
    pub const fn availability(&self) -> InstrumentAvailability {
        self.availability
    }

    /// 返回可卖多头数量；负数量或算术溢出时为空。
    #[must_use]
    pub const fn position_units(&self) -> Option<i64> {
        self.position_units
    }

    /// 返回当前账户在品种上的活动订单数。
    #[must_use]
    pub const fn active_order_count(&self) -> i64 {
        self.active_order_count
    }

    /// 判断当前快照是否允许接受普通新订单。
    #[must_use]
    pub const fn normally_tradable(&self) -> bool {
        self.normally_tradable
    }

    /// 判断品种是否处于退市或终止流程。
    #[must_use]
    pub const fn termination_pending(&self) -> bool {
        self.termination_pending
    }

    /// 判断正常交易停止后是否仍保留正持仓；持仓不可用时为空。
    #[must_use]
    pub const fn has_residual_position(&self) -> Option<bool> {
        self.has_residual_position
    }

    /// 判断残余持仓是否仍被活动订单阻塞；持仓不可用时为空。
    #[must_use]
    pub const fn blocked_by_active_orders(&self) -> Option<bool> {
        self.blocked_by_active_orders
    }

    /// 判断残余持仓是否已无活动订单并可由现金终止流程处理。
    #[must_use]
    pub const fn cash_settlement_ready(&self) -> Option<bool> {
        self.cash_settlement_ready
    }

    /// 判断终止流程中是否已无剩余持仓需要结算。
    #[must_use]
    pub const fn no_residual_position(&self) -> Option<bool> {
        self.no_residual_position
    }

    /// 判断品种是否已到达最终结算状态。
    #[must_use]
    pub const fn settled(&self) -> bool {
        self.settled
    }
}

/// 从已提交生命周期事实、带品种的持仓批次和带活动标志的订单投影终端状态。
///
/// 持仓数量按指定品种汇总；同一品种或其它品种的订单只有 `active=true` 才计数。
#[allow(clippy::too_many_arguments)]
pub fn company_lifecycle_terminal_status<'position, 'order, P, O>(
    instrument_id: &str,
    instrument_status: InstrumentStatus,
    availability: InstrumentAvailability,
    positions: P,
    orders: O,
) -> Result<CompanyLifecycleTerminalStatusV1, CompanyLifecycleTerminalStatusErrorV1>
where
    P: IntoIterator<Item = (&'position str, u64)>,
    O: IntoIterator<Item = (&'order str, bool)>,
{
    let normalized_instrument_id = instrument_id.trim();
    if normalized_instrument_id.is_empty() {
        return Err(CompanyLifecycleTerminalStatusErrorV1::InvalidInstrumentId);
    }

    let position_total = positions
        .into_iter()
        .filter(|(candidate, _)| *candidate == normalized_instrument_id)
        .try_fold(0_u64, |total, (_, quantity)| total.checked_add(quantity))
        .and_then(|total| i64::try_from(total).ok())
        .filter(|total| *total >= 0);

    let active_order_total = orders
        .into_iter()
        .filter(|(candidate, active)| *candidate == normalized_instrument_id && *active)
        .count();
    let active_order_count = i64::try_from(active_order_total)
        .map_err(|_| CompanyLifecycleTerminalStatusErrorV1::ActiveOrderCountOverflow)?;

    let normally_tradable = instrument_status == InstrumentStatus::Active
        && availability == InstrumentAvailability::Tradable;
    let termination_pending = matches!(
        instrument_status,
        InstrumentStatus::DelistPending | InstrumentStatus::TerminationPending
    );
    let settled = instrument_status == InstrumentStatus::Settled;
    let has_residual_position = position_total.map(|quantity| termination_pending && quantity > 0);
    let blocked_by_active_orders =
        has_residual_position.map(|residual| residual && active_order_count > 0);
    let cash_settlement_ready =
        has_residual_position.map(|residual| residual && active_order_count == 0);
    let no_residual_position = position_total.map(|quantity| termination_pending && quantity == 0);

    Ok(CompanyLifecycleTerminalStatusV1 {
        instrument_id: normalized_instrument_id.to_owned(),
        instrument_status,
        availability,
        position_units: position_total,
        active_order_count,
        normally_tradable,
        termination_pending,
        has_residual_position,
        blocked_by_active_orders,
        cash_settlement_ready,
        no_residual_position,
        settled,
    })
}

#[cfg(test)]
mod tests {
    use super::{company_lifecycle_terminal_status, CompanyLifecycleTerminalStatusErrorV1};
    use sxb_market::{InstrumentAvailability, InstrumentStatus};

    #[test]
    fn active_tradable_instrument_uses_normal_trading_state() {
        let status = company_lifecycle_terminal_status(
            "equity:test",
            InstrumentStatus::Active,
            InstrumentAvailability::Tradable,
            [("equity:test", 10_u64)],
            std::iter::empty::<(&str, bool)>(),
        )
        .expect("active status projection");

        assert!(status.normally_tradable());
        assert!(!status.termination_pending());
        assert_eq!(status.position_units(), Some(10));
        assert_eq!(status.has_residual_position(), Some(false));
        assert_eq!(status.cash_settlement_ready(), Some(false));
        assert!(!status.settled());
    }

    #[test]
    fn pending_delisting_blocks_on_active_orders_for_the_instrument() {
        let status = company_lifecycle_terminal_status(
            "equity:test",
            InstrumentStatus::DelistPending,
            InstrumentAvailability::Halted,
            [("equity:test", 100_u64), ("equity:other", 999_u64)],
            [
                ("equity:test", true),
                ("equity:test", true),
                ("equity:test", false),
                ("equity:other", true),
            ],
        )
        .expect("delisting status projection");

        assert!(status.termination_pending());
        assert_eq!(status.position_units(), Some(100));
        assert_eq!(status.active_order_count(), 2);
        assert_eq!(status.has_residual_position(), Some(true));
        assert_eq!(status.blocked_by_active_orders(), Some(true));
        assert_eq!(status.cash_settlement_ready(), Some(false));
    }

    #[test]
    fn pending_termination_without_orders_is_settlement_ready() {
        let status = company_lifecycle_terminal_status(
            "equity:test",
            InstrumentStatus::TerminationPending,
            InstrumentAvailability::Halted,
            [("equity:test", 50_u64)],
            std::iter::empty::<(&str, bool)>(),
        )
        .expect("termination status projection");

        assert_eq!(status.cash_settlement_ready(), Some(true));
        assert_eq!(status.blocked_by_active_orders(), Some(false));
        assert_eq!(status.no_residual_position(), Some(false));
    }

    #[test]
    fn pending_termination_without_position_has_nothing_left_to_settle() {
        let status = company_lifecycle_terminal_status(
            "equity:test",
            InstrumentStatus::DelistPending,
            InstrumentAvailability::Halted,
            std::iter::empty::<(&str, u64)>(),
            std::iter::empty::<(&str, bool)>(),
        )
        .expect("empty position status projection");

        assert_eq!(status.position_units(), Some(0));
        assert_eq!(status.no_residual_position(), Some(true));
        assert_eq!(status.cash_settlement_ready(), Some(false));
    }

    #[test]
    fn settled_state_is_explicit_and_invalid_facts_fail_closed() {
        let status = company_lifecycle_terminal_status(
            "equity:test",
            InstrumentStatus::Settled,
            InstrumentAvailability::Halted,
            std::iter::empty::<(&str, u64)>(),
            std::iter::empty::<(&str, bool)>(),
        )
        .expect("settled status projection");
        assert!(status.settled());

        assert_eq!(
            company_lifecycle_terminal_status(
                " ",
                InstrumentStatus::Active,
                InstrumentAvailability::Tradable,
                std::iter::empty::<(&str, u64)>(),
                std::iter::empty::<(&str, bool)>(),
            ),
            Err(CompanyLifecycleTerminalStatusErrorV1::InvalidInstrumentId)
        );
    }

    #[test]
    fn overflowing_position_total_is_explicitly_unavailable() {
        let status = company_lifecycle_terminal_status(
            "equity:test",
            InstrumentStatus::DelistPending,
            InstrumentAvailability::Halted,
            [("equity:test", u64::MAX), ("equity:test", 1_u64)],
            [("equity:test", true)],
        )
        .expect("overflow is represented in the projection");

        assert_eq!(status.position_units(), None);
        assert_eq!(status.active_order_count(), 1);
        assert_eq!(status.has_residual_position(), None);
        assert_eq!(status.blocked_by_active_orders(), None);
        assert_eq!(status.cash_settlement_ready(), None);
        assert_eq!(status.no_residual_position(), None);
    }
}
