//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-orders/src/snapshot.rs
//! Crate：sxb-orders
//!
//! 职责：
//!   保存已排序的完整现金订单 owner 快照，派生规范状态哈希，并在构造时校验计数、时钟高水位
//!   与提交杠杆一致性。
//!
//! 边界与不变量：
//!   订单、预占、事件桶、提交证据和成交证据只在内存中持有并按稳定键排序；保证金多头提交杠杆
//!   必须与预占一致，其余预占只允许默认提交杠杆；哈希输入覆盖完整规范载荷且不含自身摘要。
//!
//! 失败语义：
//!   任一构造或规范哈希步骤失败都返回 `OrderError`，不发布半成品快照，也不访问外部状态。
//!
//! 已知风险：
//!   本类型只建立快照级不变量；完整 owner 交叉引用、成交事件闭合与持久化恢复失败语义仍由
//!   `InMemoryOrderOwner::restore_snapshot` 验证，真实磁盘损坏不在本模块可见范围内。
//!
//! 最近修改：2026-12-20 16:39:26 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::error::error;
use crate::text::require_identifier;
use crate::{
    AdvancedOrderStateV1, AdvancedOrderTermsV1, AdvancedSchedulerStateV1,
    CashFillExecutionCommandV1, CashTradingTickCommandV1, FillProposalV1, OrderError,
    OrderErrorCode, OrderEventV1, OrderReasonCode, OrderStatus, OrderV2, PositionLotV1,
    RemainderInstructionV1, ReservationV1, RuntimeOrderFillEvidenceV1,
    RuntimeOrderSubmissionEvidenceV1,
};
use std::cmp::Ordering;
use std::collections::{BTreeMap, BTreeSet};
use sxb_canonical::{CanonicalError, CanonicalWriter};
use sxb_ledger::{LedgerPosting, LedgerTransaction};
use sxb_types::MarginLeverageV1;

const HASH_DOMAIN: &str = "SECTOR_BOURSE_RUNTIME_CASH_ORDER_SNAPSHOT_V1";

/// 不可变仅追加事件历史用于一个账户订单。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OrderEventBucketV1 {
    account_id: String,
    order_id: String,
    events: Vec<OrderEventV1>,
}

impl OrderEventBucketV1 {
    /// 创建一个不可变事件 bucket。
    pub fn new(
        account_id: String,
        order_id: String,
        events: Vec<OrderEventV1>,
    ) -> Result<Self, OrderError> {
        let account_id = require_identifier(account_id, "accountId", 64)?;
        let order_id = require_identifier(order_id, "orderId", 128)?;
        if events.iter().any(|event| event.order_id() != order_id) {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "event bucket order identity mismatch",
            ));
        }
        Ok(Self {
            account_id,
            order_id,
            events,
        })
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回订单身份。
    #[must_use]
    pub fn order_id(&self) -> &str {
        &self.order_id
    }

    /// 返回事件历史。
    #[must_use]
    pub fn events(&self) -> &[OrderEventV1] {
        &self.events
    }
}

/// 不可变完整已提交现金-订单 owner 快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RuntimeCashOrderSnapshotV1 {
    orders: Vec<OrderV2>,
    reservations: Vec<ReservationV1>,
    event_buckets: Vec<OrderEventBucketV1>,
    submissions: Vec<RuntimeOrderSubmissionEvidenceV1>,
    fills: Vec<RuntimeOrderFillEvidenceV1>,
    observation_keys: BTreeSet<String>,
    next_order_numbers: BTreeMap<String, u64>,
    next_sequences: BTreeMap<String, u64>,
    next_global_sequence: u64,
    advanced_clock_moment: u64,
    advanced_scheduler_state: Option<AdvancedSchedulerStateV1>,
    state_hash: String,
}

impl RuntimeCashOrderSnapshotV1 {
    /// 创建一个已排序完整订单-owner 快照。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        orders: Vec<OrderV2>,
        reservations: Vec<ReservationV1>,
        event_buckets: Vec<OrderEventBucketV1>,
        submissions: Vec<RuntimeOrderSubmissionEvidenceV1>,
        fills: Vec<RuntimeOrderFillEvidenceV1>,
        observation_keys: BTreeSet<String>,
        next_order_numbers: BTreeMap<String, u64>,
        next_sequences: BTreeMap<String, u64>,
        next_global_sequence: u64,
    ) -> Result<Self, OrderError> {
        let advanced_clock_moment = orders
            .iter()
            .filter_map(|order| {
                order
                    .advanced_terms()
                    .map(AdvancedOrderTermsV1::last_moment)
            })
            .max()
            .unwrap_or(0);
        Self::new_with_advanced_clock_moment(
            orders,
            reservations,
            event_buckets,
            submissions,
            fills,
            observation_keys,
            next_order_numbers,
            next_sequences,
            next_global_sequence,
            advanced_clock_moment,
        )
    }

    /// 创建带高级订单时钟高水位的快照。
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new_with_advanced_clock_moment(
        orders: Vec<OrderV2>,
        reservations: Vec<ReservationV1>,
        event_buckets: Vec<OrderEventBucketV1>,
        submissions: Vec<RuntimeOrderSubmissionEvidenceV1>,
        fills: Vec<RuntimeOrderFillEvidenceV1>,
        observation_keys: BTreeSet<String>,
        next_order_numbers: BTreeMap<String, u64>,
        next_sequences: BTreeMap<String, u64>,
        next_global_sequence: u64,
        advanced_clock_moment: u64,
    ) -> Result<Self, OrderError> {
        Self::new_with_advanced_state(
            orders,
            reservations,
            event_buckets,
            submissions,
            fills,
            observation_keys,
            next_order_numbers,
            next_sequences,
            next_global_sequence,
            advanced_clock_moment,
            None,
        )
    }

    /// 创建带高级订单调度游标的快照。
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new_with_advanced_state(
        mut orders: Vec<OrderV2>,
        mut reservations: Vec<ReservationV1>,
        mut event_buckets: Vec<OrderEventBucketV1>,
        mut submissions: Vec<RuntimeOrderSubmissionEvidenceV1>,
        mut fills: Vec<RuntimeOrderFillEvidenceV1>,
        observation_keys: BTreeSet<String>,
        next_order_numbers: BTreeMap<String, u64>,
        next_sequences: BTreeMap<String, u64>,
        next_global_sequence: u64,
        advanced_clock_moment: u64,
        advanced_scheduler_state: Option<AdvancedSchedulerStateV1>,
    ) -> Result<Self, OrderError> {
        orders.sort_by(order_order);
        reservations.sort_by(|left, right| left.reservation_id().cmp(right.reservation_id()));
        event_buckets.sort_by(|left, right| {
            left.account_id
                .cmp(&right.account_id)
                .then_with(|| left.order_id.cmp(&right.order_id))
        });
        submissions.sort_by(|left, right| {
            left.account_id().cmp(right.account_id()).then_with(|| {
                left.command()
                    .idempotency_key()
                    .cmp(right.command().idempotency_key())
            })
        });
        fills.sort_by(|left, right| {
            left.command()
                .account_id()
                .cmp(right.command().account_id())
                .then_with(|| {
                    left.command()
                        .transaction_idempotency_key()
                        .cmp(right.command().transaction_idempotency_key())
                })
        });
        let next_order_numbers = validate_counters(next_order_numbers)?;
        let next_sequences = validate_counters(next_sequences)?;
        validate_submission_leverage(&reservations, &submissions)?;
        let next_global_sequence =
            crate::text::require_non_negative_i64(next_global_sequence, "nextGlobalSequence")?;
        let advanced_clock_moment =
            crate::text::require_non_negative_i64(advanced_clock_moment, "advancedClockMoment")?;
        if orders.iter().any(|order| {
            order
                .advanced_terms()
                .is_some_and(|terms| terms.last_moment() > advanced_clock_moment)
        }) {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "高级订单状态时刻超过账户高水位",
            ));
        }
        if advanced_scheduler_state.as_ref().is_some_and(|state| {
            state.last_observation_moment() > advanced_clock_moment
                || state
                    .boundaries()
                    .iter()
                    .any(|boundary| boundary.last_moment() > advanced_clock_moment)
        }) {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "调度游标时刻超过高级订单时钟高水位",
            ));
        }
        let mut snapshot = Self {
            orders,
            reservations,
            event_buckets,
            submissions,
            fills,
            observation_keys,
            next_order_numbers,
            next_sequences,
            next_global_sequence,
            advanced_clock_moment,
            advanced_scheduler_state,
            state_hash: String::new(),
        };
        snapshot.state_hash = compute_hash(&snapshot)?;
        Ok(snapshot)
    }

    /// 返回订单在 账户/身份订单。
    #[must_use]
    pub fn orders(&self) -> &[OrderV2] {
        &self.orders
    }
    /// 按身份顺序返回预占。
    #[must_use]
    pub fn reservations(&self) -> &[ReservationV1] {
        &self.reservations
    }
    /// 返回事件 buckets 在账户/订单订单。
    #[must_use]
    pub fn event_buckets(&self) -> &[OrderEventBucketV1] {
        &self.event_buckets
    }
    /// 返回提交证据。
    #[must_use]
    pub fn submissions(&self) -> &[RuntimeOrderSubmissionEvidenceV1] {
        &self.submissions
    }
    /// 返回已提交成交证据。
    #[must_use]
    pub fn fills(&self) -> &[RuntimeOrderFillEvidenceV1] {
        &self.fills
    }
    /// 返回观察键。
    #[must_use]
    pub const fn observation_keys(&self) -> &BTreeSet<String> {
        &self.observation_keys
    }
    /// 返回下一个账户订单 numbers。
    #[must_use]
    pub const fn next_order_numbers(&self) -> &BTreeMap<String, u64> {
        &self.next_order_numbers
    }
    /// 返回下一个账户命令 sequences。
    #[must_use]
    pub const fn next_sequences(&self) -> &BTreeMap<String, u64> {
        &self.next_sequences
    }
    /// 返回下一个全局命令序列。
    #[must_use]
    pub const fn next_global_sequence(&self) -> u64 {
        self.next_global_sequence
    }
    /// 返回高级条件单最近已提交的游戏时刻。
    #[must_use]
    pub const fn advanced_clock_moment(&self) -> u64 {
        self.advanced_clock_moment
    }
    /// 返回可选高级订单调度游标。
    #[must_use]
    pub const fn advanced_scheduler_state(&self) -> Option<&AdvancedSchedulerStateV1> {
        self.advanced_scheduler_state.as_ref()
    }
    /// 返回规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 按公司目录股票主键与终止批次映射重建整份订单快照。
    ///
    /// 订单、预占、提交证据、成交证据和调度流游标同步重键；账本交易与结果持仓批次一起重建，
    /// 历史观测哈希等不可重算引用保持不变，最终规范状态哈希重新派生。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
        termination_batch_identity_hashes: &BTreeMap<String, String>,
    ) -> Result<Self, OrderError> {
        let mut orders = Vec::with_capacity(self.orders.len());
        for order in &self.orders {
            orders.push(order.rekey_company_catalog(instrument_ids)?);
        }
        let mut reservations = Vec::with_capacity(self.reservations.len());
        for reservation in &self.reservations {
            reservations.push(reservation.rekey_company_catalog(instrument_ids)?);
        }
        let mut submissions = Vec::with_capacity(self.submissions.len());
        for submission in &self.submissions {
            submissions.push(submission.rekey_company_catalog(instrument_ids)?);
        }
        let mut fills = Vec::with_capacity(self.fills.len());
        for fill in &self.fills {
            fills.push(
                fill.rekey_company_catalog(instrument_ids, termination_batch_identity_hashes)?,
            );
        }
        let advanced_scheduler_state = self
            .advanced_scheduler_state
            .as_ref()
            .map(|state| state.rekey_company_catalog(instrument_ids))
            .transpose()?;
        Self::new_with_advanced_state(
            orders,
            reservations,
            self.event_buckets.clone(),
            submissions,
            fills,
            self.observation_keys.clone(),
            self.next_order_numbers.clone(),
            self.next_sequences.clone(),
            self.next_global_sequence,
            self.advanced_clock_moment,
            advanced_scheduler_state,
        )
    }
}

fn compute_hash(snapshot: &RuntimeCashOrderSnapshotV1) -> Result<String, OrderError> {
    let mut writer = CanonicalWriter::new(HASH_DOMAIN).map_err(canonical_error)?;
    let advanced = has_advanced_payload(snapshot);
    let leverage = has_custom_leverage(snapshot);
    number(&mut writer, snapshot.orders.len())?;
    for value in &snapshot.orders {
        append_order(&mut writer, value, advanced)?;
    }
    number(&mut writer, snapshot.reservations.len())?;
    for value in &snapshot.reservations {
        append_reservation(&mut writer, value, leverage)?;
    }
    number(&mut writer, snapshot.event_buckets.len())?;
    for bucket in &snapshot.event_buckets {
        text(&mut writer, bucket.account_id())?;
        text(&mut writer, bucket.order_id())?;
        number(&mut writer, bucket.events().len())?;
        for event in bucket.events() {
            append_event(&mut writer, event)?;
        }
    }
    number(&mut writer, snapshot.submissions.len())?;
    for evidence in &snapshot.submissions {
        text(&mut writer, evidence.account_id())?;
        text(&mut writer, evidence.order_id())?;
        append_submission_command(&mut writer, evidence.command(), advanced, leverage)?;
    }
    number(&mut writer, snapshot.fills.len())?;
    for evidence in &snapshot.fills {
        append_fill_command(&mut writer, evidence.command())?;
        match evidence.tick_command() {
            Some(command) => {
                text(&mut writer, "1")?;
                append_tick_command(&mut writer, command)?;
            }
            None => text(&mut writer, "0")?,
        }
        append_ledger_transaction(&mut writer, evidence.transaction())?;
        number(&mut writer, evidence.resulting_order_version())?;
        text(
            &mut writer,
            evidence.resulting_order_status().persisted_name(),
        )?;
        number(&mut writer, evidence.resulting_lot_version())?;
        number(&mut writer, evidence.resulting_lots().len())?;
        for lot in evidence.resulting_lots() {
            append_lot(&mut writer, lot)?;
        }
    }
    number(&mut writer, snapshot.observation_keys.len())?;
    for value in &snapshot.observation_keys {
        text(&mut writer, value)?;
    }
    append_counters(&mut writer, &snapshot.next_order_numbers)?;
    append_counters(&mut writer, &snapshot.next_sequences)?;
    number(&mut writer, snapshot.next_global_sequence)?;
    if advanced {
        number(&mut writer, snapshot.advanced_clock_moment)?;
        if let Some(scheduler) = snapshot.advanced_scheduler_state.as_ref() {
            text(&mut writer, "SCHEDULER_STATE_V1")?;
            append_scheduler_state(&mut writer, scheduler)?;
        }
    }
    Ok(writer.finish_hex())
}

fn append_order(
    writer: &mut CanonicalWriter,
    order: &OrderV2,
    advanced: bool,
) -> Result<(), OrderError> {
    text(writer, order.account_id())?;
    text(writer, &order.generation_id().to_string())?;
    text(writer, order.order_id())?;
    text(writer, order.instrument_id())?;
    text(writer, order.order_type().persisted_name())?;
    text(writer, order.side().persisted_name())?;
    number(writer, order.requested_quantity().units())?;
    number(writer, order.remaining_quantity().units())?;
    optional_number(writer, order.limit_price().map(|value| value.raw()))?;
    optional_number(writer, order.trigger_price().map(|value| value.raw()))?;
    optional_number(
        writer,
        order.protection_bps().map(|value| value.minor_units()),
    )?;
    text(writer, order.time_in_force().persisted_name())?;
    text(writer, order.status().persisted_name())?;
    optional_text(writer, order.reservation_id())?;
    text(writer, order.fill_policy().persisted_name())?;
    number(writer, order.version())?;
    text(writer, order.idempotency_key())?;
    number(writer, order.created_moment())?;
    number(writer, order.sequence_no())?;
    number(writer, order.global_sequence_no())?;
    optional_text(
        writer,
        order.reason_code().map(OrderReasonCode::persisted_name),
    )?;
    if advanced {
        match order.advanced_terms() {
            Some(terms) => {
                text(writer, "1")?;
                append_advanced_terms(writer, terms)?;
            }
            None => text(writer, "0")?,
        }
    }
    Ok(())
}

fn append_reservation(
    writer: &mut CanonicalWriter,
    value: &ReservationV1,
    leverage: bool,
) -> Result<(), OrderError> {
    text(writer, value.reservation_id())?;
    text(writer, value.account_id())?;
    text(writer, &value.generation_id().to_string())?;
    text(writer, value.order_id())?;
    text(writer, value.instrument_id())?;
    text(writer, value.kind().persisted_name())?;
    number(writer, value.reserved_quantity().units())?;
    number(writer, value.reference_price().raw())?;
    number(writer, value.margin_amount().minor_units())?;
    number(writer, value.fee_buffer().minor_units())?;
    number(writer, value.impact_buffer().minor_units())?;
    number(writer, value.cash_buffer().minor_units())?;
    if leverage {
        number(writer, value.margin_leverage().half_units())?;
    }
    text(writer, value.risk_policy_id())?;
    text(writer, value.risk_policy_hash())?;
    number(writer, value.reservation_version())?;
    number(writer, value.created_moment())?;
    text(writer, value.state().persisted_name())
}

fn append_event(writer: &mut CanonicalWriter, event: &OrderEventV1) -> Result<(), OrderError> {
    text(writer, event.event_id())?;
    text(writer, event.order_id())?;
    number(writer, event.event_sequence())?;
    optional_text(writer, event.from_status().map(OrderStatus::persisted_name))?;
    text(writer, event.to_status().persisted_name())?;
    number(writer, event.tick())?;
    optional_text(writer, event.attempt_id())?;
    number(writer, event.reservation_delta().minor_units())?;
    optional_text(writer, event.trade_id())?;
    optional_text(
        writer,
        event.reason_code().map(OrderReasonCode::persisted_name),
    )?;
    text(writer, event.correlation_id())?;
    optional_text(writer, event.snapshot_hash())
}

fn append_submission_command(
    writer: &mut CanonicalWriter,
    command: &crate::OrderSubmissionCommandV1,
    advanced: bool,
    leverage: bool,
) -> Result<(), OrderError> {
    text(writer, command.account_id())?;
    text(writer, command.instrument_id())?;
    text(writer, command.order_type().persisted_name())?;
    text(writer, command.side().persisted_name())?;
    number(writer, command.requested_quantity().units())?;
    optional_number(writer, command.limit_price().map(|value| value.raw()))?;
    optional_number(writer, command.trigger_price().map(|value| value.raw()))?;
    optional_number(
        writer,
        command.protection_bps().map(|value| value.minor_units()),
    )?;
    text(writer, command.time_in_force().persisted_name())?;
    text(writer, &command.generation_id().to_string())?;
    text(writer, command.idempotency_key())?;
    number(writer, command.created_moment())?;
    number(writer, command.global_sequence_no())?;
    if leverage {
        number(writer, command.margin_leverage().half_units())?;
    }
    if advanced {
        match command.advanced_spec() {
            Some(spec) => {
                text(writer, "1")?;
                append_advanced_spec(writer, spec)?;
            }
            None => text(writer, "0")?,
        }
    }
    Ok(())
}

fn append_fill_command(
    writer: &mut CanonicalWriter,
    command: &CashFillExecutionCommandV1,
) -> Result<(), OrderError> {
    text(writer, command.account_id())?;
    text(writer, command.order_id())?;
    number(writer, command.expected_order_version())?;
    text(writer, &command.generation_id().to_string())?;
    number(writer, command.expected_ledger_version())?;
    append_proposal(writer, command.proposal())?;
    number(writer, command.transaction_tick())?;
    text(writer, command.transaction_id())?;
    text(writer, command.transaction_idempotency_key())?;
    text(writer, command.fill_id())?;
    text(writer, command.risk_policy_id())?;
    text(writer, command.risk_policy_hash())?;
    text(writer, command.execution_snapshot_hash())?;
    text(writer, if command.expire_remainder() { "1" } else { "0" })?;
    match command.remainder_instruction() {
        Some(value) => {
            text(writer, "1")?;
            append_remainder(writer, value)?;
        }
        None => text(writer, "0")?,
    }
    number(writer, command.global_sequence_no())
}

fn append_proposal(writer: &mut CanonicalWriter, value: &FillProposalV1) -> Result<(), OrderError> {
    text(writer, value.proposal_id())?;
    text(writer, value.intent_id())?;
    text(writer, &value.generation_id().to_string())?;
    number(writer, value.tick())?;
    number(writer, value.executable_quantity().units())?;
    number(writer, value.reference_price().raw())?;
    number(writer, value.fill_price().raw())?;
    number(writer, value.temporary_impact_bps().minor_units())?;
    number(writer, value.requested_permanent_impact_bps().minor_units())?;
    number(writer, value.realized_permanent_impact_bps().minor_units())?;
    optional_text(writer, value.remainder_instruction_id())?;
    text(writer, value.participant_liquidity_input_hash())?;
    text(writer, value.market_base_snapshot_hash())
}

fn append_remainder(
    writer: &mut CanonicalWriter,
    value: &RemainderInstructionV1,
) -> Result<(), OrderError> {
    text(writer, value.remainder_instruction_id())?;
    text(writer, value.intent_id())?;
    number(writer, value.remaining_quantity().units())?;
    text(writer, value.action().persisted_name())?;
    text(writer, value.reason_code().persisted_name())
}

fn append_tick_command(
    writer: &mut CanonicalWriter,
    command: &CashTradingTickCommandV1,
) -> Result<(), OrderError> {
    text(writer, command.account_id())?;
    text(writer, command.order_id())?;
    number(writer, command.expected_order_version())?;
    text(writer, &command.generation_id().to_string())?;
    number(writer, command.expected_ledger_version())?;
    number(writer, command.day_id())?;
    number(writer, command.tick())?;
    text(writer, command.day_tick_fence().persisted_name())?;
    number(writer, command.tick_budget_remaining().units())?;
    number(writer, command.day_budget_remaining().units())?;
    number(writer, command.lot_size().units())?;
    text(writer, command.participant_liquidity_input_hash())?;
    text(writer, command.market_base_snapshot_hash())?;
    text(writer, command.transaction_id())?;
    text(writer, command.transaction_idempotency_key())?;
    text(writer, command.fill_id())?;
    number(writer, command.global_sequence_no())
}

fn append_ledger_transaction(
    writer: &mut CanonicalWriter,
    transaction: &LedgerTransaction,
) -> Result<(), OrderError> {
    text(writer, transaction.transaction_id())?;
    text(writer, transaction.account_id())?;
    text(writer, transaction.idempotency_key())?;
    number(writer, transaction.tick())?;
    text(writer, transaction.kind().persisted_name())?;
    text(writer, transaction.status().persisted_name())?;
    optional_text(writer, transaction.source_event_id())?;
    optional_text(writer, transaction.source_business_key())?;
    optional_text(writer, transaction.termination_batch_identity_hash())?;
    optional_number(
        writer,
        transaction.settlement_cashflow_version().map(i64::from),
    )?;
    number(writer, transaction.postings().len())?;
    for posting in transaction.postings() {
        append_posting(writer, posting)?;
    }
    Ok(())
}

fn append_posting(writer: &mut CanonicalWriter, posting: &LedgerPosting) -> Result<(), OrderError> {
    text(writer, posting.account_code().persisted_name())?;
    number(writer, posting.debit_amount().minor_units())?;
    number(writer, posting.credit_amount().minor_units())?;
    optional_text(writer, posting.instrument_id())?;
    optional_number(writer, posting.quantity())?;
    optional_text(writer, posting.termination_batch_identity_hash())?;
    optional_number(writer, posting.settlement_cashflow_version().map(i64::from))?;
    optional_text(writer, posting.memo_key())
}

fn append_lot(writer: &mut CanonicalWriter, lot: &PositionLotV1) -> Result<(), OrderError> {
    text(writer, lot.lot_id())?;
    text(writer, lot.instrument_id())?;
    number(writer, lot.signed_quantity())?;
    number(writer, lot.opened_tick())?;
    number(writer, lot.cost_per_unit().minor_units())?;
    text(writer, lot.source_fill_id())
}

fn append_counters(
    writer: &mut CanonicalWriter,
    values: &BTreeMap<String, u64>,
) -> Result<(), OrderError> {
    number(writer, values.len())?;
    for (account, value) in values {
        text(writer, account)?;
        number(writer, *value)?;
    }
    Ok(())
}

fn has_advanced_payload(snapshot: &RuntimeCashOrderSnapshotV1) -> bool {
    snapshot.advanced_clock_moment > 0
        || snapshot.advanced_scheduler_state.is_some()
        || snapshot
            .orders()
            .iter()
            .any(|order| order.advanced_terms().is_some())
        || snapshot
            .submissions()
            .iter()
            .any(|evidence| evidence.command().advanced_spec().is_some())
}

fn has_custom_leverage(snapshot: &RuntimeCashOrderSnapshotV1) -> bool {
    snapshot
        .reservations()
        .iter()
        .any(|reservation| !reservation.uses_legacy_default_leverage())
}

fn append_scheduler_state(
    writer: &mut CanonicalWriter,
    state: &AdvancedSchedulerStateV1,
) -> Result<(), OrderError> {
    number(writer, state.last_observation_sequence())?;
    number(writer, state.last_observation_moment())?;
    optional_text(writer, state.last_observation_hash())?;
    number(writer, state.streams().len())?;
    for stream in state.streams() {
        text(writer, stream.account_id())?;
        text(writer, stream.instrument_id())?;
        number(writer, stream.last_sequence())?;
        number(writer, stream.last_day_id())?;
        number(writer, stream.last_tick())?;
        number(writer, stream.last_moment())?;
        text(writer, stream.last_observation_hash())?;
    }
    number(writer, state.boundaries().len())?;
    for boundary in state.boundaries() {
        text(writer, boundary.account_id())?;
        number(writer, boundary.last_day_id())?;
        number(writer, boundary.last_moment())?;
        text(writer, boundary.idempotency_key())?;
        text(writer, boundary.input_hash())?;
    }
    match state.last_tick() {
        Some(tick) => {
            text(writer, "1")?;
            text(writer, tick.idempotency_key())?;
            text(writer, tick.input_hash())?;
            number(writer, tick.last_sequence())?;
            number(writer, tick.last_moment())?;
        }
        None => text(writer, "0")?,
    }
    Ok(())
}

fn append_advanced_terms(
    writer: &mut CanonicalWriter,
    value: &AdvancedOrderTermsV1,
) -> Result<(), OrderError> {
    append_advanced_spec(writer, value.spec())?;
    append_advanced_state(writer, value.state())
}

fn append_advanced_spec(
    writer: &mut CanonicalWriter,
    value: &crate::AdvancedOrderSpecV1,
) -> Result<(), OrderError> {
    optional_text(
        writer,
        value.kind().map(crate::AdvancedOrderKindV1::persisted_name),
    )?;
    let expires_at_moment = value
        .expires_at_moment()
        .map(|moment| {
            i64::try_from(moment).map_err(|_| {
                error(
                    OrderErrorCode::Overflow,
                    "高级订单到期时刻超出有符号整数范围",
                )
            })
        })
        .transpose()?;
    optional_number(writer, expires_at_moment)?;
    optional_text(writer, value.oco_group_id())?;
    match value.trailing() {
        Some(trailing) => {
            text(writer, "1")?;
            number(writer, trailing.activation_price().raw())?;
            number(writer, trailing.trailing_distance_bps().minor_units())?;
            number(writer, trailing.minimum_step_bps().minor_units())?;
        }
        None => text(writer, "0")?,
    }
    Ok(())
}

fn append_advanced_state(
    writer: &mut CanonicalWriter,
    value: &AdvancedOrderStateV1,
) -> Result<(), OrderError> {
    optional_number(
        writer,
        value.trailing_extreme_price().map(|price| price.raw()),
    )?;
    match value.trigger_lock() {
        Some(lock) => {
            text(writer, "1")?;
            number(writer, lock.trigger_moment())?;
            number(writer, lock.trigger_price().raw())?;
            text(writer, lock.snapshot_hash())?;
        }
        None => text(writer, "0")?,
    }
    number(writer, value.last_moment())
}

fn optional_text(writer: &mut CanonicalWriter, value: Option<&str>) -> Result<(), OrderError> {
    match value {
        Some(current) => {
            text(writer, "1")?;
            text(writer, current)
        }
        None => text(writer, "0"),
    }
}

fn optional_number(writer: &mut CanonicalWriter, value: Option<i64>) -> Result<(), OrderError> {
    match value {
        Some(current) => {
            text(writer, "1")?;
            number(writer, current)
        }
        None => text(writer, "0"),
    }
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), OrderError> {
    writer.text(value).map_err(canonical_error)
}

fn number<T: ToString>(writer: &mut CanonicalWriter, value: T) -> Result<(), OrderError> {
    text(writer, &value.to_string())
}

fn canonical_error(value: CanonicalError) -> OrderError {
    error(
        OrderErrorCode::InvalidOrderShape,
        &format!("order snapshot hash encoding failed: {value}"),
    )
}

fn validate_counters(values: BTreeMap<String, u64>) -> Result<BTreeMap<String, u64>, OrderError> {
    let mut result = BTreeMap::new();
    for (account, value) in values {
        let account = require_identifier(account, "accountId", 64)?;
        if value == 0 {
            return Err(error(
                OrderErrorCode::Overflow,
                "snapshot counters must be positive",
            ));
        }
        result.insert(
            account,
            crate::text::require_non_negative_i64(value, "counter")?,
        );
    }
    Ok(result)
}

fn validate_submission_leverage(
    reservations: &[ReservationV1],
    submissions: &[RuntimeOrderSubmissionEvidenceV1],
) -> Result<(), OrderError> {
    for submission in submissions {
        let margin_long = reservations.iter().find(|reservation| {
            reservation.account_id() == submission.account_id()
                && reservation.order_id() == submission.order_id()
                && reservation.kind() == crate::ReservationKind::OpenMarginLong
        });
        let valid = if let Some(reservation) = margin_long {
            submission.command().margin_leverage() == reservation.margin_leverage()
        } else {
            submission.command().margin_leverage() == MarginLeverageV1::defaults()
        };
        if !valid {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "订单提交杠杆与预占种类或杠杆不一致",
            ));
        }
    }
    Ok(())
}

fn order_order(left: &OrderV2, right: &OrderV2) -> Ordering {
    left.account_id()
        .cmp(right.account_id())
        .then_with(|| left.order_id().cmp(right.order_id()))
}
