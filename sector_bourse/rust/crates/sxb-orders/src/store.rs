//! 内存现金订单 owner 的已提交索引、事务命令和快照恢复。
//!
//! owner 按稳定键索引订单、预占、事件桶、提交和成交证据；发布候选前校验跨 owner 引用、事件链、
//! 预占状态、计数器、观察键和全局序列。提交、撤单、观察与成交命令必须带幂等和 version 栅栏，
//! 失败候选不得暴露部分索引。
//!
//! 本模块不读取游戏日、UI、账本余额或持久化 generation，也不访问 Starsector、JNI、文件或存档
//! 回调。现金/持仓容量、账本预占与释放、跨 owner 回滚仍由应用层完成；观察键必须使用共享
//! `ObservationKeyV1` 规范编码，旧 NUL 分隔键会被拒绝。
//!
//! 最近修改：2026-12-30

use crate::error::error;
use crate::{
    AdvancedExpirySweepResultV1, AdvancedOrderExpiryCommandV1, AdvancedOrderKindV1,
    AdvancedOrderMarketCommandV1, AdvancedOrderTermsV1, CashFillExecutionCommandV1,
    CashTradingTickCommandV1, ObservationKeyV1, OcoPairResultV1, OrderCancelCommandV1,
    OrderCommandStatus, OrderError, OrderErrorCode, OrderEventBucketV1, OrderEventV1,
    OrderFillPolicy, OrderObservationCommandV1, OrderReasonCode, OrderResultV1, OrderStatus,
    OrderSubmissionCommandV1, OrderType, OrderV2, PositionLotV1, ReservationState, ReservationV1,
    RuntimeCashOrderSnapshotV1, RuntimeOrderFillEvidenceV1, RuntimeOrderSubmissionEvidenceV1,
};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::Arc;
use sxb_ledger::{LedgerStatus, LedgerTransaction, LedgerTransactionKind};
use sxb_types::{GenerationId, Money, Quantity};

/// 内存中现金-订单 owner 带有已校验已提交 indexes。
#[derive(Clone, Debug)]
pub struct InMemoryOrderOwner {
    // 订单历史只会在真实的提交/成交/撤单命令中重建；跨日候选克隆共享这些不可变索引。
    snapshot: Arc<RuntimeCashOrderSnapshotV1>,
    orders: Arc<BTreeMap<String, OrderV2>>,
    reservations: Arc<BTreeMap<String, ReservationV1>>,
    events: Arc<BTreeMap<String, Vec<OrderEventV1>>>,
    submissions: Arc<BTreeMap<String, RuntimeOrderSubmissionEvidenceV1>>,
    fills: Arc<BTreeMap<String, RuntimeOrderFillEvidenceV1>>,
    fills_by_id: Arc<BTreeMap<String, RuntimeOrderFillEvidenceV1>>,
    allow_incomplete_oco_groups: bool,
}

impl InMemoryOrderOwner {
    /// 创建一个空已提交 owner。
    pub fn empty() -> Result<Self, OrderError> {
        Self::restore_snapshot(RuntimeCashOrderSnapshotV1::new(
            Vec::new(),
            Vec::new(),
            Vec::new(),
            Vec::new(),
            Vec::new(),
            Default::default(),
            BTreeMap::new(),
            BTreeMap::new(),
            1,
        )?)
    }

    /// 校验完整快照，并安装到全新的 owner。
    pub fn restore_snapshot(snapshot: RuntimeCashOrderSnapshotV1) -> Result<Self, OrderError> {
        Self::restore_snapshot_with_oco_mode(snapshot, false)
    }

    fn restore_snapshot_with_oco_mode(
        snapshot: RuntimeCashOrderSnapshotV1,
        allow_incomplete_oco_groups: bool,
    ) -> Result<Self, OrderError> {
        let mut orders = BTreeMap::new();
        for order in snapshot.orders() {
            put_unique(
                &mut orders,
                order_key(order.account_id(), order.order_id()),
                order.clone(),
                "duplicate order",
            )?;
        }
        let mut reservations = BTreeMap::new();
        for reservation in snapshot.reservations() {
            put_unique(
                &mut reservations,
                reservation.reservation_id().to_owned(),
                reservation.clone(),
                "duplicate reservation",
            )?;
        }
        let mut events = BTreeMap::new();
        for bucket in snapshot.event_buckets() {
            put_unique(
                &mut events,
                order_key(bucket.account_id(), bucket.order_id()),
                bucket.events().to_vec(),
                "duplicate event bucket",
            )?;
        }
        let mut submissions = BTreeMap::new();
        for evidence in snapshot.submissions() {
            put_unique(
                &mut submissions,
                account_identity_key(evidence.account_id(), evidence.command().idempotency_key()),
                evidence.clone(),
                "duplicate submission evidence",
            )?;
        }
        let mut fills = BTreeMap::new();
        let mut fills_by_id = BTreeMap::new();
        for evidence in snapshot.fills() {
            put_unique(
                &mut fills,
                account_identity_key(
                    evidence.command().account_id(),
                    evidence.command().transaction_idempotency_key(),
                ),
                evidence.clone(),
                "duplicate fill evidence",
            )?;
            put_unique(
                &mut fills_by_id,
                evidence.command().fill_id().to_owned(),
                evidence.clone(),
                "duplicate fill identity",
            )?;
        }
        let owner = Self {
            snapshot: Arc::new(snapshot),
            orders: Arc::new(orders),
            reservations: Arc::new(reservations),
            events: Arc::new(events),
            submissions: Arc::new(submissions),
            fills: Arc::new(fills),
            fills_by_id: Arc::new(fills_by_id),
            allow_incomplete_oco_groups,
        };
        owner.validate()?;
        Ok(owner)
    }

    /// 返回不可变已提交快照。
    #[must_use]
    pub fn snapshot(&self) -> &RuntimeCashOrderSnapshotV1 {
        self.snapshot.as_ref()
    }

    /// 返回独立 copy 的已提交快照。
    #[must_use]
    pub fn capture_snapshot(&self) -> RuntimeCashOrderSnapshotV1 {
        self.snapshot.as_ref().clone()
    }

    /// 返回一个订单。
    #[must_use]
    pub fn order(&self, account_id: &str, order_id: &str) -> Option<&OrderV2> {
        self.orders.get(&order_key(account_id, order_id))
    }

    /// 返回一个预占。
    #[must_use]
    pub fn reservation(&self, reservation_id: &str) -> Option<&ReservationV1> {
        self.reservations.get(reservation_id)
    }

    /// 返回一个订单' 不可变事件历史。
    #[must_use]
    pub fn events(&self, account_id: &str, order_id: &str) -> &[OrderEventV1] {
        self.events
            .get(&order_key(account_id, order_id))
            .map_or(&[], Vec::as_slice)
    }

    /// 返回一个提交幂等条目。
    #[must_use]
    pub fn submission(
        &self,
        account_id: &str,
        idempotency_key: &str,
    ) -> Option<&RuntimeOrderSubmissionEvidenceV1> {
        self.submissions
            .get(&account_identity_key(account_id, idempotency_key))
    }

    /// 返回一个已提交成交条目。
    #[must_use]
    pub fn fill(
        &self,
        account_id: &str,
        transaction_idempotency_key: &str,
    ) -> Option<&RuntimeOrderFillEvidenceV1> {
        self.fills.get(&account_identity_key(
            account_id,
            transaction_idempotency_key,
        ))
    }

    /// 按成交身份返回已提交成交证据。
    #[must_use]
    pub fn fill_by_id(&self, fill_id: &str) -> Option<&RuntimeOrderFillEvidenceV1> {
        self.fills_by_id.get(fill_id)
    }

    /// 判断指定账户和标的是否仍有非终态订单。
    ///
    /// 终止结算和强平必须先调用该窄查询，确保没有仍可改变持仓或现金的订单。
    #[must_use]
    pub fn has_active_order(&self, account_id: &str, instrument_id: &str) -> bool {
        self.orders.values().any(|order| {
            order.account_id() == account_id
                && order.instrument_id() == instrument_id
                && !order.status().is_terminal()
        })
    }

    /// 使用已校验的预占候选应用一个 owner 侧提交。
    ///
    /// 调用方必须基于可信报价、现金与持仓预检和预占策略构造 `reservation`。本方法只负责订单身份
    /// 分配、幂等证据、预占和索引插入、事件创建及计数器发布，不创建对应账本预占交易。
    #[allow(clippy::too_many_arguments)]
    pub fn submit(
        &mut self,
        command: &OrderSubmissionCommandV1,
        reservation: &ReservationV1,
        current_generation: GenerationId,
        maximum_active_orders: u64,
    ) -> Result<OrderResultV1, OrderError> {
        let expected_kind = if command.side() == crate::OrderSide::Buy {
            crate::ReservationKind::OpenCashBuy
        } else {
            crate::ReservationKind::CloseLong
        };
        self.submit_with_expected_kind(
            command,
            reservation,
            current_generation,
            maximum_active_orders,
            expected_kind,
            false,
        )
    }

    /// 使用精确 `OPEN_MARGIN_LONG` 预占提交买入订单。
    pub fn submit_margin_long(
        &mut self,
        command: &OrderSubmissionCommandV1,
        reservation: &ReservationV1,
        current_generation: GenerationId,
        maximum_active_orders: u64,
    ) -> Result<OrderResultV1, OrderError> {
        self.submit_with_expected_kind(
            command,
            reservation,
            current_generation,
            maximum_active_orders,
            crate::ReservationKind::OpenMarginLong,
            false,
        )
    }

    /// 使用精确 `OPEN_SHORT` 预占提交卖出订单。
    pub fn submit_open_short(
        &mut self,
        command: &OrderSubmissionCommandV1,
        reservation: &ReservationV1,
        current_generation: GenerationId,
        maximum_active_orders: u64,
    ) -> Result<OrderResultV1, OrderError> {
        self.submit_with_expected_kind(
            command,
            reservation,
            current_generation,
            maximum_active_orders,
            crate::ReservationKind::OpenShort,
            false,
        )
    }

    /// 使用精确 `CLOSE_SHORT` 预占提交买入回补订单。
    pub fn submit_close_short(
        &mut self,
        command: &OrderSubmissionCommandV1,
        reservation: &ReservationV1,
        current_generation: GenerationId,
        maximum_active_orders: u64,
    ) -> Result<OrderResultV1, OrderError> {
        self.submit_with_expected_kind(
            command,
            reservation,
            current_generation,
            maximum_active_orders,
            crate::ReservationKind::CloseShort,
            false,
        )
    }

    /// 原子提交两条共享预占规则的 OCO 互斥退出腿。
    ///
    /// 当前 owner 中不会先发布第一条腿再尝试第二条；任一腿校验、幂等或预占失败时，
    /// 整个调用保持原状态。两条腿必须是同账户、同标的、同方向和同数量的
    /// `CLOSE_LONG` 或 `CLOSE_SHORT` 订单，并共享同一个 OCO 组身份。
    pub fn submit_oco_pair(
        &mut self,
        left: (&OrderSubmissionCommandV1, &ReservationV1),
        right: (&OrderSubmissionCommandV1, &ReservationV1),
        current_generation: GenerationId,
        maximum_active_orders: u64,
    ) -> Result<OcoPairResultV1, OrderError> {
        validate_oco_pair_input(left, right, current_generation)?;
        let existing_left = self.submission(left.0.account_id(), left.0.idempotency_key());
        let existing_right = self.submission(right.0.account_id(), right.0.idempotency_key());
        match (existing_left, existing_right) {
            (Some(left_evidence), Some(right_evidence)) => {
                if left_evidence.command() != left.0 || right_evidence.command() != right.0 {
                    return OcoPairResultV1::new(
                        OrderCommandStatus::Rejected,
                        Vec::new(),
                        Some(OrderReasonCode::IdempotencyConflict),
                    );
                }
                let left_order = self
                    .order(left_evidence.account_id(), left_evidence.order_id())
                    .cloned()
                    .ok_or_else(|| invalid("OCO 左腿幂等证据缺少订单"))?;
                let right_order = self
                    .order(right_evidence.account_id(), right_evidence.order_id())
                    .cloned()
                    .ok_or_else(|| invalid("OCO 右腿幂等证据缺少订单"))?;
                if left_order.oco_group_id() != right_order.oco_group_id() {
                    return OcoPairResultV1::new(
                        OrderCommandStatus::Rejected,
                        Vec::new(),
                        Some(OrderReasonCode::IdempotencyConflict),
                    );
                }
                return OcoPairResultV1::new(
                    OrderCommandStatus::Replayed,
                    vec![left_order, right_order],
                    None,
                );
            }
            (Some(_), None) | (None, Some(_)) => {
                return OcoPairResultV1::new(
                    OrderCommandStatus::Rejected,
                    Vec::new(),
                    Some(OrderReasonCode::IdempotencyConflict),
                );
            }
            (None, None) => {}
        }
        if self
            .active_order_count(left.0.account_id())
            .saturating_add(2)
            > maximum_active_orders
        {
            return OcoPairResultV1::new(
                OrderCommandStatus::Rejected,
                Vec::new(),
                Some(OrderReasonCode::ActiveOrderLimit),
            );
        }
        let group_id = left
            .0
            .oco_group_id()
            .ok_or_else(|| invalid("OCO 左腿缺少组身份"))?;
        if self
            .orders
            .values()
            .any(|order| order.oco_group_id() == Some(group_id))
        {
            return OcoPairResultV1::new(
                OrderCommandStatus::Rejected,
                Vec::new(),
                Some(OrderReasonCode::IdempotencyConflict),
            );
        }
        let mut candidate = self.clone();
        let left_result = candidate.submit_with_expected_kind(
            left.0,
            left.1,
            current_generation,
            maximum_active_orders,
            left.1.kind(),
            true,
        )?;
        let right_result = candidate.submit_with_expected_kind(
            right.0,
            right.1,
            current_generation,
            maximum_active_orders,
            right.1.kind(),
            true,
        )?;
        if left_result.status() == OrderCommandStatus::Rejected {
            return OcoPairResultV1::new(
                OrderCommandStatus::Rejected,
                Vec::new(),
                left_result.reason_code(),
            );
        }
        if right_result.status() == OrderCommandStatus::Rejected {
            return OcoPairResultV1::new(
                OrderCommandStatus::Rejected,
                Vec::new(),
                right_result.reason_code(),
            );
        }
        let left_order = left_result
            .order()
            .cloned()
            .ok_or_else(|| invalid("OCO 左腿结果缺少订单"))?;
        let right_order = right_result
            .order()
            .cloned()
            .ok_or_else(|| invalid("OCO 右腿结果缺少订单"))?;
        let status = if left_result.status() == OrderCommandStatus::Replayed
            && right_result.status() == OrderCommandStatus::Replayed
        {
            OrderCommandStatus::Replayed
        } else {
            OrderCommandStatus::Accepted
        };
        candidate.allow_incomplete_oco_groups = false;
        candidate.validate_advanced_groups()?;
        *self = candidate;
        OcoPairResultV1::new(status, vec![left_order, right_order], None)
    }

    fn submit_with_expected_kind(
        &mut self,
        command: &OrderSubmissionCommandV1,
        reservation: &ReservationV1,
        current_generation: GenerationId,
        maximum_active_orders: u64,
        expected_kind: crate::ReservationKind,
        allow_oco_leg: bool,
    ) -> Result<OrderResultV1, OrderError> {
        if command.generation_id() != current_generation {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        if command.oco_group_id().is_some() && !allow_oco_leg {
            return Ok(OrderResultV1::rejected(OrderReasonCode::InvalidCommand));
        }
        if let Some(evidence) = self.submission(command.account_id(), command.idempotency_key()) {
            if evidence.command() != command {
                return Ok(OrderResultV1::rejected(
                    OrderReasonCode::IdempotencyConflict,
                ));
            }
            let Some(order) = self.order(evidence.account_id(), evidence.order_id()) else {
                return Ok(OrderResultV1::rejected(OrderReasonCode::OrderNotFound));
            };
            if !reservation_matches_submission(
                command,
                reservation,
                current_generation,
                order.order_id(),
                expected_kind,
            ) {
                return Ok(OrderResultV1::rejected(
                    OrderReasonCode::ReservationRejected,
                ));
            }
            return OrderResultV1::new(
                OrderCommandStatus::Replayed,
                Some(order.clone()),
                None,
                None,
            );
        }
        if self.snapshot.advanced_clock_moment() > 0
            && command.created_moment() < self.snapshot.advanced_clock_moment()
        {
            return Ok(OrderResultV1::rejected(OrderReasonCode::TimeRegression));
        }
        if self.active_order_count(command.account_id()) >= maximum_active_orders {
            return Ok(OrderResultV1::rejected(OrderReasonCode::ActiveOrderLimit));
        }
        let order_number = self.next_order_number(command.account_id());
        let sequence_no = self.next_sequence(command.account_id());
        let global_sequence_no = match command.global_sequence_no() {
            0 => self.snapshot.next_global_sequence(),
            requested if requested == self.snapshot.next_global_sequence() => requested,
            _ => return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion)),
        };
        let order_id = format!("ord-{}-{}", command.account_id(), order_number);
        if !reservation_matches_submission(
            command,
            reservation,
            current_generation,
            &order_id,
            expected_kind,
        ) {
            return Ok(OrderResultV1::rejected(
                OrderReasonCode::ReservationRejected,
            ));
        }
        let initial_status = if command.order_type() == OrderType::BasicStop {
            OrderStatus::PendingTrigger
        } else {
            OrderStatus::Active
        };
        let initial_reason = if initial_status == OrderStatus::PendingTrigger {
            OrderReasonCode::PendingTrigger
        } else {
            OrderReasonCode::Accepted
        };
        let order = OrderV2::new_with_advanced_spec(
            command.account_id().to_owned(),
            current_generation,
            order_id.clone(),
            command.instrument_id().to_owned(),
            command.order_type(),
            command.side(),
            command.requested_quantity(),
            command.requested_quantity(),
            command.limit_price(),
            command.trigger_price(),
            command.protection_bps(),
            command.time_in_force(),
            initial_status,
            Some(reservation.reservation_id().to_owned()),
            command.fill_policy(),
            1,
            command.idempotency_key().to_owned(),
            command.created_moment(),
            sequence_no,
            global_sequence_no,
            Some(initial_reason),
            command.advanced_spec().cloned(),
        )?;
        let event = lifecycle_event(
            &order,
            1,
            None,
            initial_status,
            command.created_moment(),
            None,
            reservation.total_cash_reservation()?,
            None,
            Some(initial_reason),
            &format!("create-{order_id}"),
            None,
        )?;
        let evidence = RuntimeOrderSubmissionEvidenceV1::new(
            command.clone(),
            command.account_id().to_owned(),
            order_id.clone(),
        )?;
        let mut orders = self.orders.as_ref().clone();
        orders.insert(
            order_key(order.account_id(), order.order_id()),
            order.clone(),
        );
        let mut reservations = self.reservations.as_ref().clone();
        reservations.insert(reservation.reservation_id().to_owned(), reservation.clone());
        let mut events = self.events.as_ref().clone();
        append_event(&mut events, order.account_id(), order.order_id(), event);
        let mut submissions = self.submissions.as_ref().clone();
        submissions.insert(
            account_identity_key(command.account_id(), command.idempotency_key()),
            evidence,
        );
        let mut next_order_numbers = self.snapshot.next_order_numbers().clone();
        next_order_numbers.insert(
            command.account_id().to_owned(),
            order_number
                .checked_add(1)
                .ok_or_else(|| error(OrderErrorCode::Overflow, "order counter overflow"))?,
        );
        let mut next_sequences = self.snapshot.next_sequences().clone();
        next_sequences.insert(
            command.account_id().to_owned(),
            sequence_no
                .checked_add(1)
                .ok_or_else(|| error(OrderErrorCode::Overflow, "sequence counter overflow"))?,
        );
        let advanced_clock_moment = if command.advanced_spec().is_some()
            || command.order_type() == OrderType::BasicStop
            || self.snapshot.advanced_clock_moment() > 0
        {
            self.snapshot
                .advanced_clock_moment()
                .max(command.created_moment())
        } else {
            self.snapshot.advanced_clock_moment()
        };
        let snapshot = self.rebuild_snapshot_with_counters_and_clock(
            &orders,
            &reservations,
            &events,
            &submissions,
            &self.fills,
            self.snapshot.observation_keys(),
            next_order_numbers,
            next_sequences,
            global_sequence_no
                .checked_add(1)
                .ok_or_else(|| error(OrderErrorCode::Overflow, "global sequence overflow"))?,
            advanced_clock_moment,
        )?;
        *self = Self::restore_snapshot_with_oco_mode(snapshot, allow_oco_leg)?;
        OrderResultV1::new(OrderCommandStatus::Accepted, Some(order), None, None)
    }

    /// 使用外部已校验结算证据应用一个 owner 侧成交。
    ///
    /// 调用方提供已提交账本交易、当前账本版本、结果持仓批次和可选公开 tick 命令。本方法校验
    /// 跨 owner 栅栏，修改订单、预占和成交索引并追加事件，然后重建完整快照。账本暂存与持仓
    /// 发布仍由应用层负责。
    #[allow(clippy::too_many_arguments)]
    pub fn apply_fill(
        &mut self,
        command: &CashFillExecutionCommandV1,
        tick_command: Option<CashTradingTickCommandV1>,
        transaction: LedgerTransaction,
        current_ledger_version: u64,
        resulting_lot_version: u64,
        resulting_lots: Vec<PositionLotV1>,
    ) -> Result<OrderResultV1, OrderError> {
        if let Some(existing) =
            self.fill(command.account_id(), command.transaction_idempotency_key())
        {
            if existing.command() != command {
                return Ok(OrderResultV1::rejected(
                    OrderReasonCode::IdempotencyConflict,
                ));
            }
            let Some(order) = self.order(command.account_id(), command.order_id()) else {
                return Ok(OrderResultV1::rejected(OrderReasonCode::OrderNotFound));
            };
            return OrderResultV1::new(
                OrderCommandStatus::Replayed,
                Some(order.clone()),
                None,
                None,
            );
        }
        let Some(order) = self
            .order(command.account_id(), command.order_id())
            .cloned()
        else {
            return Ok(OrderResultV1::rejected(OrderReasonCode::OrderNotFound));
        };
        if order.generation_id() != command.generation_id() {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        if self.snapshot.advanced_clock_moment() > 0
            && command.transaction_tick() < self.snapshot.advanced_clock_moment()
        {
            return Ok(OrderResultV1::rejected(OrderReasonCode::TimeRegression));
        }
        if command.global_sequence_no() != 0
            && command.global_sequence_no() != self.snapshot.next_global_sequence()
        {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        if order.status().is_terminal() {
            return Ok(OrderResultV1::rejected(OrderReasonCode::TerminalOrder));
        }
        if order.advanced_terms().is_some()
            && (order.status() != OrderStatus::Active || order.trigger_lock().is_none())
        {
            return Ok(OrderResultV1::rejected(OrderReasonCode::PendingTrigger));
        }
        if order.version() != command.expected_order_version()
            || current_ledger_version != command.expected_ledger_version()
        {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        let Some(reservation) = self.reservation_for_order(&order) else {
            return Ok(OrderResultV1::rejected(OrderReasonCode::FillRejected));
        };
        if reservation.state() != ReservationState::Held
            || reservation.generation_id() != command.generation_id()
            || reservation.risk_policy_id() != command.risk_policy_id()
            || reservation.risk_policy_hash() != command.risk_policy_hash()
        {
            return Ok(OrderResultV1::rejected(OrderReasonCode::FillRejected));
        }
        let proposal = command.proposal();
        if proposal.intent_id() != order.order_id()
            || proposal.generation_id() != order.generation_id()
            || proposal.tick() != command.transaction_tick()
            || command.execution_snapshot_hash() != proposal.market_base_snapshot_hash()
            || proposal.executable_quantity().units() <= 0
            || proposal.executable_quantity().units() > order.remaining_quantity().units()
        {
            return Ok(OrderResultV1::rejected(OrderReasonCode::FillRejected));
        }
        validate_fill_transaction(command, &transaction, reservation.kind())?;
        if let Some(value) = tick_command.as_ref() {
            validate_fill_tick_command(command, value)?;
        }
        let next_remaining_units = order
            .remaining_quantity()
            .units()
            .checked_sub(proposal.executable_quantity().units())
            .ok_or_else(|| {
                error(
                    OrderErrorCode::Overflow,
                    "fill remaining quantity underflow",
                )
            })?;
        let next_remaining = Quantity::from_units(next_remaining_units)?;
        let full = next_remaining_units == 0;
        validate_fill_policy_semantics(&order, command, tick_command.as_ref(), full)?;
        let remain_active = !full
            && fill_policy_keeps_remainder_active(order.fill_policy(), command.expire_remainder());
        let final_status = if full {
            OrderStatus::Completed
        } else if remain_active {
            OrderStatus::PartiallyFilled
        } else if command.expire_remainder() {
            OrderStatus::Expired
        } else {
            OrderStatus::PartiallyFilledCancelled
        };
        let final_reason = if full {
            OrderReasonCode::Completed
        } else if remain_active {
            OrderReasonCode::Accepted
        } else if command.expire_remainder() {
            OrderReasonCode::DayExpired
        } else {
            OrderReasonCode::PartialCancel
        };

        let mut transition_base = order.clone();
        let mut intermediates = Vec::new();
        if transition_base.status() == OrderStatus::Suspended {
            let resume = self.resume_status(&transition_base);
            let reason = match resume {
                OrderStatus::PendingTrigger => OrderReasonCode::PendingTrigger,
                OrderStatus::PendingProtection => OrderReasonCode::PendingProtection,
                _ => OrderReasonCode::Accepted,
            };
            transition_base = transition_base.transition(
                transition_base.remaining_quantity(),
                resume,
                order.reservation_id().map(str::to_owned),
                Some(reason),
            )?;
            intermediates.push(transition_base.clone());
        }
        if matches!(
            transition_base.status(),
            OrderStatus::PendingTrigger | OrderStatus::PendingProtection
        ) {
            let reason = if transition_base.status() == OrderStatus::PendingTrigger {
                OrderReasonCode::PendingTrigger
            } else {
                OrderReasonCode::PendingProtection
            };
            transition_base = transition_base.transition(
                transition_base.remaining_quantity(),
                OrderStatus::Active,
                order.reservation_id().map(str::to_owned),
                Some(reason),
            )?;
            intermediates.push(transition_base.clone());
        }
        let final_order = transition_base.transition(
            next_remaining,
            final_status,
            order.reservation_id().map(str::to_owned),
            Some(final_reason),
        )?;
        let next_reservation = if remain_active {
            reservation.clone()
        } else {
            reservation.with_state(if full {
                ReservationState::Consumed
            } else {
                ReservationState::Released
            })?
        };
        let mut events = self.events.as_ref().clone();
        let mut previous_status = order.status();
        for intermediate in &intermediates {
            let event = lifecycle_event(
                intermediate,
                intermediate.version(),
                Some(previous_status),
                intermediate.status(),
                command.transaction_tick(),
                Some(command.fill_id().to_owned()),
                Money::zero(),
                None,
                intermediate.reason_code(),
                command.fill_id(),
                Some(command.execution_snapshot_hash().to_owned()),
            )?;
            append_event(
                &mut events,
                intermediate.account_id(),
                intermediate.order_id(),
                event,
            );
            previous_status = intermediate.status();
        }
        let final_event = lifecycle_event(
            &final_order,
            final_order.version(),
            Some(previous_status),
            final_order.status(),
            command.transaction_tick(),
            Some(command.fill_id().to_owned()),
            if remain_active {
                Money::zero()
            } else {
                reservation_delta(Some(&reservation))?
            },
            Some(command.fill_id().to_owned()),
            Some(final_reason),
            command.fill_id(),
            Some(command.execution_snapshot_hash().to_owned()),
        )?;
        append_event(
            &mut events,
            final_order.account_id(),
            final_order.order_id(),
            final_event,
        );
        let fill_evidence = RuntimeOrderFillEvidenceV1::new(
            command.clone(),
            tick_command,
            transaction,
            final_order.version(),
            final_order.status(),
            resulting_lot_version,
            resulting_lots,
        )?;
        let mut orders = self.orders.as_ref().clone();
        orders.insert(
            order_key(final_order.account_id(), final_order.order_id()),
            final_order.clone(),
        );
        let mut reservations = self.reservations.as_ref().clone();
        reservations.insert(
            next_reservation.reservation_id().to_owned(),
            next_reservation,
        );
        let mut fills = self.fills.as_ref().clone();
        fills.insert(
            account_identity_key(command.account_id(), command.transaction_idempotency_key()),
            fill_evidence,
        );
        let next_global = self.snapshot.next_global_sequence();
        terminate_oco_sibling(
            &self.orders,
            &order,
            OrderStatus::Cancelled,
            OrderReasonCode::OcoSiblingFilled,
            command.transaction_tick(),
            command.fill_id(),
            Some(command.execution_snapshot_hash()),
            next_global,
            &mut orders,
            &mut reservations,
            &mut events,
        )?;
        let advanced_clock_moment = if self.snapshot.advanced_clock_moment() > 0 {
            self.snapshot
                .advanced_clock_moment()
                .max(command.transaction_tick())
        } else {
            self.snapshot.advanced_clock_moment()
        };
        let snapshot = self.rebuild_snapshot_with_counters_and_clock(
            &orders,
            &reservations,
            &events,
            &self.submissions,
            &fills,
            self.snapshot.observation_keys(),
            self.snapshot.next_order_numbers().clone(),
            self.snapshot.next_sequences().clone(),
            next_global
                .checked_add(1)
                .ok_or_else(|| error(OrderErrorCode::Overflow, "global sequence overflow"))?,
            advanced_clock_moment,
        )?;
        *self = Self::restore_snapshot(snapshot)?;
        OrderResultV1::new(
            OrderCommandStatus::Updated,
            Some(final_order),
            Some(final_reason),
            None,
        )
    }

    /// 以事务方式应用一个乐观撤单或 DAY 过期命令。
    ///
    /// 已拒绝命令返回结果，不修改 owner。成功命令释放 owner 索引中的 held 预占，追加生命周期
    /// 事件，推进全局序列，并发布重新校验过的快照。对应账本释放交易仍由应用层负责。
    pub fn cancel(&mut self, command: &OrderCancelCommandV1) -> Result<OrderResultV1, OrderError> {
        let Some(order) = self
            .order(command.account_id(), command.order_id())
            .cloned()
        else {
            return Ok(OrderResultV1::rejected(OrderReasonCode::OrderNotFound));
        };
        if order.generation_id() != command.generation_id() {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        if self.snapshot.advanced_clock_moment() > 0
            && command.tick() < self.snapshot.advanced_clock_moment()
        {
            return Ok(OrderResultV1::rejected(OrderReasonCode::TimeRegression));
        }
        let next_global = self.snapshot.next_global_sequence();
        if command.global_sequence_no() != 0 && command.global_sequence_no() != next_global {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        if order.status().is_terminal() {
            return OrderResultV1::new(terminal_status(order.status()), Some(order), None, None);
        }
        if order.version() != command.expected_version() {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        let reservation = self.reservation_for_order(&order);
        if reservation
            .as_ref()
            .is_some_and(|value| value.generation_id() != command.generation_id())
        {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        let released = reservation
            .as_ref()
            .filter(|value| value.state() == ReservationState::Held)
            .map(|value| value.with_state(ReservationState::Released))
            .transpose()?;
        let terminal = order.transition(
            order.remaining_quantity(),
            command.target_status(),
            order.reservation_id().map(str::to_owned),
            Some(command.reason_code()),
        )?;
        let delta = reservation_delta(reservation.as_ref())?;
        let event = lifecycle_event(
            &terminal,
            terminal.version(),
            Some(order.status()),
            terminal.status(),
            command.tick(),
            Some(format!("cancel-{}", command.idempotency_key())),
            delta,
            None,
            Some(command.reason_code()),
            command.idempotency_key(),
            None,
        )?;
        let mut orders = self.orders.as_ref().clone();
        orders.insert(
            order_key(terminal.account_id(), terminal.order_id()),
            terminal.clone(),
        );
        let mut reservations = self.reservations.as_ref().clone();
        if let Some(value) = released {
            reservations.insert(value.reservation_id().to_owned(), value);
        }
        let mut events = self.events.as_ref().clone();
        append_event(
            &mut events,
            terminal.account_id(),
            terminal.order_id(),
            event,
        );
        let sibling_reason = if command.target_status() == OrderStatus::Expired {
            OrderReasonCode::OcoSiblingExpired
        } else {
            OrderReasonCode::OcoSiblingCancelled
        };
        terminate_oco_sibling(
            &self.orders,
            &order,
            command.target_status(),
            sibling_reason,
            command.tick(),
            command.idempotency_key(),
            None,
            next_global,
            &mut orders,
            &mut reservations,
            &mut events,
        )?;
        let advanced_clock_moment = if self.snapshot.advanced_clock_moment() > 0 {
            self.snapshot.advanced_clock_moment().max(command.tick())
        } else {
            self.snapshot.advanced_clock_moment()
        };
        let snapshot = self.rebuild_snapshot_with_counters_and_clock(
            &orders,
            &reservations,
            &events,
            &self.submissions,
            &self.fills,
            self.snapshot.observation_keys(),
            self.snapshot.next_order_numbers().clone(),
            self.snapshot.next_sequences().clone(),
            next_global.checked_add(1).ok_or_else(|| {
                error(
                    OrderErrorCode::Overflow,
                    "global sequence overflow while cancelling order",
                )
            })?,
            advanced_clock_moment,
        )?;
        *self = Self::restore_snapshot(snapshot)?;
        OrderResultV1::new(
            if command.target_status() == OrderStatus::Expired {
                OrderCommandStatus::Expired
            } else {
                OrderCommandStatus::Cancelled
            },
            Some(terminal),
            Some(command.reason_code()),
            None,
        )
    }

    /// 应用一个 optimistic 非终态观察 transactionally。
    ///
    /// 观察键在版本校验前检查，符合冻结重放栅栏。重放命令返回当前订单，不追加另一事件。
    /// 暂停后恢复仍要求调用方执行外部预占容量预检。
    pub fn observe(
        &mut self,
        command: &OrderObservationCommandV1,
    ) -> Result<OrderResultV1, OrderError> {
        let Some(order) = self
            .order(command.account_id(), command.order_id())
            .cloned()
        else {
            return Ok(OrderResultV1::rejected(OrderReasonCode::OrderNotFound));
        };
        if order.generation_id() != command.generation_id() {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        if order.advanced_terms().is_some() {
            return Ok(OrderResultV1::rejected(OrderReasonCode::InvalidCommand));
        }
        if self.snapshot.advanced_clock_moment() > 0
            && command.tick() < self.snapshot.advanced_clock_moment()
        {
            return Ok(OrderResultV1::rejected(OrderReasonCode::TimeRegression));
        }
        if order.status().is_terminal() {
            return Ok(OrderResultV1::rejected(OrderReasonCode::TerminalOrder));
        }
        let reservation = self.reservation_for_order(&order);
        if reservation
            .as_ref()
            .is_some_and(|value| value.generation_id() != command.generation_id())
        {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        let observation_key = ObservationKeyV1::encode(
            command.account_id().to_owned(),
            command.order_id().to_owned(),
            command.attempt_id().to_owned(),
        )?;
        if self.snapshot.observation_keys().contains(&observation_key) {
            return OrderResultV1::new(
                OrderCommandStatus::Replayed,
                Some(order),
                Some(command.reason_code()),
                None,
            );
        }
        if order.version() != command.expected_version()
            || (command.global_sequence_no() != 0
                && command.global_sequence_no() != self.snapshot.next_global_sequence())
        {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        let target = if order.status() == OrderStatus::Suspended
            && command.target_status() == OrderStatus::Active
        {
            self.resume_status(&order)
        } else {
            command.target_status()
        };
        if !observation_target_allowed(order.order_type(), target) {
            return Ok(OrderResultV1::rejected(OrderReasonCode::InvalidCommand));
        }
        let updated = if order.status() == target {
            order.observe(command.reason_code())?
        } else {
            order.transition(
                order.remaining_quantity(),
                target,
                order.reservation_id().map(str::to_owned),
                Some(command.reason_code()),
            )?
        };
        let event = lifecycle_event(
            &updated,
            updated.version(),
            Some(order.status()),
            updated.status(),
            command.tick(),
            Some(command.attempt_id().to_owned()),
            Money::zero(),
            None,
            Some(command.reason_code()),
            command.attempt_id(),
            Some(command.snapshot_hash().to_owned()),
        )?;
        let mut orders = self.orders.as_ref().clone();
        orders.insert(
            order_key(updated.account_id(), updated.order_id()),
            updated.clone(),
        );
        let mut events = self.events.as_ref().clone();
        append_event(&mut events, updated.account_id(), updated.order_id(), event);
        let mut observation_keys = self.snapshot.observation_keys().clone();
        observation_keys.insert(observation_key);
        let snapshot = self.rebuild_snapshot(
            &orders,
            &self.reservations,
            &events,
            &observation_keys,
            self.snapshot
                .next_global_sequence()
                .checked_add(1)
                .ok_or_else(|| {
                    error(
                        OrderErrorCode::Overflow,
                        "global sequence overflow while observing order",
                    )
                })?,
        )?;
        *self = Self::restore_snapshot(snapshot)?;
        OrderResultV1::new(
            OrderCommandStatus::Updated,
            Some(updated),
            Some(command.reason_code()),
            None,
        )
    }

    /// 使用一次不可变市场观测推进止盈、基础止损或移动止损。
    ///
    /// 触发锁存、OCO 同组撤销和 observation 幂等键在同一个 owner 快照内发布。
    /// 重复尝试返回当前订单；不同尝试看到已经触发或终态时不会再次触发。
    pub fn observe_advanced_market(
        &mut self,
        command: &AdvancedOrderMarketCommandV1,
    ) -> Result<OrderResultV1, OrderError> {
        let Some(order) = self
            .order(command.account_id(), command.order_id())
            .cloned()
        else {
            return Ok(OrderResultV1::rejected(OrderReasonCode::OrderNotFound));
        };
        if order.generation_id() != command.generation_id() {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        if order.status().is_terminal() {
            return OrderResultV1::new(terminal_status(order.status()), Some(order), None, None);
        }
        let moment = command.observation().moment();
        let calendar_moment = command.observation().calendar_moment();
        let terms = order.advanced_terms().cloned();
        if calendar_moment < self.snapshot.advanced_clock_moment()
            || terms
                .as_ref()
                .is_some_and(|value| moment < value.last_moment())
        {
            return Ok(OrderResultV1::rejected(OrderReasonCode::TimeRegression));
        }
        if terms.is_none()
            && (order.order_type() != OrderType::BasicStop
                || order.status() != OrderStatus::PendingTrigger)
        {
            return Ok(OrderResultV1::rejected(OrderReasonCode::InvalidCommand));
        }
        let observation_key = ObservationKeyV1::encode(
            command.account_id().to_owned(),
            command.order_id().to_owned(),
            command.attempt_id().to_owned(),
        )?;
        if self.snapshot.observation_keys().contains(&observation_key) {
            return OrderResultV1::new(OrderCommandStatus::Replayed, Some(order), None, None);
        }
        let next_global = self.snapshot.next_global_sequence();
        if order.version() != command.expected_version()
            || (command.global_sequence_no() != 0 && command.global_sequence_no() != next_global)
        {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        if order.status() != OrderStatus::PendingTrigger
            || terms
                .as_ref()
                .is_some_and(|value| value.trigger_lock().is_some())
        {
            return OrderResultV1::new(OrderCommandStatus::Replayed, Some(order), None, None);
        }
        let (triggered, trigger_reason, updated) = if let Some(terms) = terms.as_ref() {
            let evaluation =
                terms.evaluate(order.side(), order.trigger_price(), command.observation())?;
            let triggered = evaluation.triggered();
            let trigger_reason = if triggered {
                Some(match terms.kind() {
                    Some(AdvancedOrderKindV1::TakeProfit) => OrderReasonCode::TakeProfitTriggered,
                    Some(AdvancedOrderKindV1::TrailingStop) => {
                        OrderReasonCode::TrailingStopTriggered
                    }
                    None => OrderReasonCode::BasicStopTriggered,
                })
            } else {
                None
            };
            let updated = if let Some(reason) = trigger_reason {
                order.transition_with_advanced_terms(
                    order.remaining_quantity(),
                    OrderStatus::Active,
                    order.reservation_id().map(str::to_owned),
                    Some(reason),
                    Some(evaluation.terms().clone()),
                )?
            } else {
                let reason = if terms.kind() == Some(AdvancedOrderKindV1::TrailingStop) {
                    OrderReasonCode::TrailingReferenceUpdated
                } else {
                    OrderReasonCode::PendingTrigger
                };
                order.observe_with_advanced_terms(reason, Some(evaluation.terms().clone()))?
            };
            (triggered, trigger_reason, updated)
        } else {
            let trigger_price = order
                .trigger_price()
                .ok_or_else(|| invalid("普通 BASIC_STOP 缺少触发价"))?;
            let triggered = crate::advanced::basic_stop_trigger_price(
                order.side(),
                trigger_price,
                command.observation(),
            )
            .is_some();
            if triggered {
                (
                    true,
                    Some(OrderReasonCode::BasicStopTriggered),
                    order.transition(
                        order.remaining_quantity(),
                        OrderStatus::Active,
                        order.reservation_id().map(str::to_owned),
                        Some(OrderReasonCode::BasicStopTriggered),
                    )?,
                )
            } else {
                (false, None, order.observe(OrderReasonCode::PendingTrigger)?)
            }
        };
        let event = lifecycle_event(
            &updated,
            updated.version(),
            Some(order.status()),
            updated.status(),
            calendar_moment,
            Some(command.attempt_id().to_owned()),
            Money::zero(),
            None,
            updated.reason_code(),
            command.attempt_id(),
            Some(command.observation().snapshot_hash().to_owned()),
        )?;
        let mut orders = self.orders.as_ref().clone();
        orders.insert(
            order_key(updated.account_id(), updated.order_id()),
            updated.clone(),
        );
        let mut events = self.events.as_ref().clone();
        append_event(&mut events, updated.account_id(), updated.order_id(), event);
        let mut reservations = self.reservations.as_ref().clone();
        if triggered && terms.is_some() {
            terminate_oco_sibling(
                &self.orders,
                &order,
                OrderStatus::Cancelled,
                OrderReasonCode::OcoSiblingTriggered,
                calendar_moment,
                command.attempt_id(),
                Some(command.observation().snapshot_hash()),
                next_global,
                &mut orders,
                &mut reservations,
                &mut events,
            )?;
        }
        let mut observation_keys = self.snapshot.observation_keys().clone();
        observation_keys.insert(observation_key);
        let snapshot = self.rebuild_snapshot_with_counters_and_clock(
            &orders,
            &reservations,
            &events,
            &self.submissions,
            &self.fills,
            &observation_keys,
            self.snapshot.next_order_numbers().clone(),
            self.snapshot.next_sequences().clone(),
            next_global
                .checked_add(1)
                .ok_or_else(|| error(OrderErrorCode::Overflow, "全局序列溢出"))?,
            self.snapshot.advanced_clock_moment().max(calendar_moment),
        )?;
        *self = Self::restore_snapshot(snapshot)?;
        OrderResultV1::new(
            OrderCommandStatus::Updated,
            Some(updated),
            trigger_reason,
            None,
        )
    }

    /// 扫描并原子过期账户内全部已到期 GTD 订单。
    ///
    /// OCO 任一条腿到期时同组其余非终态腿也必须在同一快照中过期。重复扫描
    /// 不再产生事件或释放第二次预占。
    pub fn expire_due_advanced_orders(
        &mut self,
        command: &AdvancedOrderExpiryCommandV1,
    ) -> Result<AdvancedExpirySweepResultV1, OrderError> {
        if self
            .orders
            .values()
            .filter(|order| order.account_id() == command.account_id())
            .any(|order| order.generation_id() != command.generation_id())
        {
            return AdvancedExpirySweepResultV1::new(
                OrderCommandStatus::Rejected,
                Vec::new(),
                Some(OrderReasonCode::StaleVersion),
            );
        }
        if command.current_moment() < self.snapshot.advanced_clock_moment() {
            return AdvancedExpirySweepResultV1::new(
                OrderCommandStatus::Rejected,
                Vec::new(),
                Some(OrderReasonCode::TimeRegression),
            );
        }
        let next_global = self.snapshot.next_global_sequence();
        if command.global_sequence_no() != 0 && command.global_sequence_no() != next_global {
            return AdvancedExpirySweepResultV1::new(
                OrderCommandStatus::Rejected,
                Vec::new(),
                Some(OrderReasonCode::StaleVersion),
            );
        }
        let mut changing = self
            .orders
            .values()
            .filter(|order| {
                !order.status().is_terminal()
                    && order
                        .advanced_terms()
                        .and_then(AdvancedOrderTermsV1::expires_at_moment)
                        .is_some_and(|expiry| expiry <= command.current_moment())
            })
            .cloned()
            .collect::<Vec<_>>();
        let due_ids = changing
            .iter()
            .map(|order| order.order_id().to_owned())
            .collect::<BTreeSet<_>>();
        let mut group_ids = changing
            .iter()
            .filter_map(|order| order.oco_group_id().map(str::to_owned))
            .collect::<BTreeSet<_>>();
        for order in self.orders.values() {
            if order.status().is_terminal() {
                continue;
            }
            if order
                .oco_group_id()
                .is_some_and(|group| group_ids.contains(group))
                && !due_ids.contains(order.order_id())
            {
                changing.push(order.clone());
                if let Some(group) = order.oco_group_id() {
                    group_ids.insert(group.to_owned());
                }
            }
        }
        changing.sort_by(|left, right| {
            left.created_moment()
                .cmp(&right.created_moment())
                .then_with(|| left.sequence_no().cmp(&right.sequence_no()))
                .then_with(|| left.order_id().cmp(right.order_id()))
        });
        if changing.is_empty() {
            let snapshot = self.rebuild_snapshot_with_counters_and_clock(
                &self.orders,
                &self.reservations,
                &self.events,
                &self.submissions,
                &self.fills,
                self.snapshot.observation_keys(),
                self.snapshot.next_order_numbers().clone(),
                self.snapshot.next_sequences().clone(),
                next_global,
                self.snapshot
                    .advanced_clock_moment()
                    .max(command.current_moment()),
            )?;
            *self = Self::restore_snapshot(snapshot)?;
            return AdvancedExpirySweepResultV1::new(
                OrderCommandStatus::Replayed,
                Vec::new(),
                None,
            );
        }
        let mut orders = self.orders.as_ref().clone();
        let mut reservations = self.reservations.as_ref().clone();
        let mut events = self.events.as_ref().clone();
        let mut expired = Vec::with_capacity(changing.len());
        for order in changing {
            let reason = if due_ids.contains(order.order_id()) {
                OrderReasonCode::GtdExpired
            } else {
                OrderReasonCode::OcoSiblingExpired
            };
            let advanced = order
                .advanced_terms()
                .cloned()
                .map(|terms| {
                    terms.with_last_moment(terms.last_moment().max(command.current_moment()))
                })
                .transpose()?;
            let terminal = order.transition_with_advanced_terms(
                order.remaining_quantity(),
                OrderStatus::Expired,
                order.reservation_id().map(str::to_owned),
                Some(reason),
                advanced,
            )?;
            if let Some(value) = order
                .reservation_id()
                .and_then(|reservation_id| self.reservations.get(reservation_id))
            {
                if value.state() == ReservationState::Held {
                    let released = value.with_state(ReservationState::Released)?;
                    reservations.insert(released.reservation_id().to_owned(), released);
                }
            }
            let event = lifecycle_event(
                &terminal,
                terminal.version(),
                Some(order.status()),
                terminal.status(),
                command.current_moment(),
                Some(format!("expire-{}", command.idempotency_key())),
                reservation_delta(
                    order
                        .reservation_id()
                        .and_then(|reservation_id| self.reservations.get(reservation_id)),
                )?,
                None,
                Some(reason),
                command.idempotency_key(),
                None,
            )?;
            append_event(
                &mut events,
                terminal.account_id(),
                terminal.order_id(),
                event,
            );
            orders.insert(
                order_key(terminal.account_id(), terminal.order_id()),
                terminal.clone(),
            );
            expired.push(terminal);
        }
        let snapshot = self.rebuild_snapshot_with_counters_and_clock(
            &orders,
            &reservations,
            &events,
            &self.submissions,
            &self.fills,
            self.snapshot.observation_keys(),
            self.snapshot.next_order_numbers().clone(),
            self.snapshot.next_sequences().clone(),
            next_global
                .checked_add(1)
                .ok_or_else(|| error(OrderErrorCode::Overflow, "全局序列溢出"))?,
            self.snapshot
                .advanced_clock_moment()
                .max(command.current_moment()),
        )?;
        *self = Self::restore_snapshot(snapshot)?;
        AdvancedExpirySweepResultV1::new(OrderCommandStatus::Expired, expired, None)
    }

    /// 返回同一 OCO 组中另一条腿。
    #[must_use]
    pub fn oco_sibling(&self, account_id: &str, order_id: &str) -> Option<&OrderV2> {
        let order = self.order(account_id, order_id)?;
        let group_id = order.oco_group_id()?;
        self.orders.values().find(|candidate| {
            candidate.account_id() == account_id
                && candidate.order_id() != order_id
                && candidate.oco_group_id() == Some(group_id)
        })
    }

    /// 判断账户是否已存在任何订单。
    #[must_use]
    pub fn has_account(&self, account_id: &str) -> bool {
        self.orders
            .values()
            .any(|order| order.account_id() == account_id)
    }

    /// 用同一 owner 快照原子替换高级调度游标。
    pub(crate) fn replace_advanced_scheduler_state(
        &mut self,
        state: Option<crate::AdvancedSchedulerStateV1>,
    ) -> Result<(), OrderError> {
        let snapshot = self.rebuild_snapshot_with_counters_clock_and_scheduler(
            &self.orders,
            &self.reservations,
            &self.events,
            &self.submissions,
            &self.fills,
            self.snapshot.observation_keys(),
            self.snapshot.next_order_numbers().clone(),
            self.snapshot.next_sequences().clone(),
            self.snapshot.next_global_sequence(),
            self.snapshot.advanced_clock_moment(),
            state,
        )?;
        *self = Self::restore_snapshot(snapshot)?;
        Ok(())
    }

    fn validate(&self) -> Result<(), OrderError> {
        self.validate_orders()?;
        self.validate_fills()?;
        self.validate_counters()?;
        self.validate_observation_keys()?;
        self.validate_advanced_groups()?;
        if self.snapshot.orders().len() != self.orders.len()
            || self.snapshot.reservations().len() != self.reservations.len()
            || self.snapshot.event_buckets().len() != self.events.len()
            || self.snapshot.submissions().len() != self.submissions.len()
            || self.snapshot.fills().len() != self.fills.len()
        {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "order owner index cardinality mismatch",
            ));
        }
        Ok(())
    }

    fn validate_advanced_groups(&self) -> Result<(), OrderError> {
        let mut groups: BTreeMap<&str, Vec<&OrderV2>> = BTreeMap::new();
        for order in self.orders.values() {
            if let Some(group_id) = order.oco_group_id() {
                groups.entry(group_id).or_default().push(order);
            }
        }
        for (group_id, orders) in groups {
            if orders.len() > 2 || (!self.allow_incomplete_oco_groups && orders.len() != 2) {
                return Err(invalid("OCO 组必须恰好包含两条腿"));
            }
            if orders.len() == 2 {
                validate_oco_group_members(group_id, orders[0], orders[1])?;
            }
        }
        Ok(())
    }

    fn validate_orders(&self) -> Result<(), OrderError> {
        let mut reservation_by_order = BTreeMap::new();
        for reservation in self.reservations.values() {
            if reservation_by_order
                .insert(reservation.order_id(), reservation)
                .is_some()
            {
                return Err(invalid("multiple reservations reference one order"));
            }
        }
        let mut submission_by_order = BTreeMap::new();
        for submission in self.submissions.values() {
            if submission_by_order
                .insert(submission.order_id(), submission)
                .is_some()
            {
                return Err(invalid("multiple submissions reference one order"));
            }
        }
        if reservation_by_order.len() != self.orders.len()
            || submission_by_order.len() != self.orders.len()
            || self.events.len() != self.orders.len()
        {
            return Err(invalid("order owner index cardinality mismatch"));
        }
        let mut generation: Option<GenerationId> = None;
        for order in self.orders.values() {
            if let Some(expected) = generation {
                if expected != order.generation_id() {
                    return Err(invalid("order generations differ"));
                }
            } else {
                generation = Some(order.generation_id());
            }
            if order.sequence_no() < 1 || order.global_sequence_no() < 1 {
                return Err(invalid("order high-water identity is invalid"));
            }
            let reservation = reservation_by_order
                .get(order.order_id())
                .copied()
                .ok_or_else(|| invalid("order reservation reference is missing"))?;
            validate_order_reservation(order, reservation)?;
            let submission = submission_by_order
                .get(order.order_id())
                .copied()
                .ok_or_else(|| invalid("order submission evidence is missing"))?;
            validate_submission(order, submission)?;
            validate_order_events(
                order,
                reservation,
                self.events(order.account_id(), order.order_id()),
            )?;
        }
        Ok(())
    }

    fn validate_fills(&self) -> Result<(), OrderError> {
        let mut fill_ids = BTreeSet::new();
        let mut transaction_ids = BTreeSet::new();
        let mut fills_by_order = BTreeMap::new();
        for fill in self.fills.values() {
            let command = fill.command();
            if !fill_ids.insert(command.fill_id())
                || !transaction_ids.insert(command.transaction_id())
            {
                return Err(invalid("fill or transaction identity is duplicated"));
            }
            fills_by_order
                .entry(command.order_id().to_owned())
                .or_insert_with(Vec::new)
                .push(fill);
            let order = self
                .order(command.account_id(), command.order_id())
                .ok_or_else(|| invalid("fill order is missing"))?;
            validate_fill_policy_semantics(
                order,
                command,
                fill.tick_command(),
                fill.resulting_order_status() == OrderStatus::Completed,
            )?;
            if order.generation_id() != command.generation_id()
                || fill.resulting_order_version() > order.version()
                || (fill.resulting_order_version() == order.version()
                    && order.status() != fill.resulting_order_status())
                || (!fill.resulting_order_status().is_terminal()
                    && !(fill_policy_keeps_remainder_active(
                        order.fill_policy(),
                        command.expire_remainder(),
                    ) && fill.resulting_order_status() == OrderStatus::PartiallyFilled))
                || (fill.resulting_order_version() < order.version()
                    && !matches!(
                        order.fill_policy(),
                        OrderFillPolicy::RemainingActive | OrderFillPolicy::Day
                    ))
                || fill.resulting_lot_version() == 0
                || command.expected_order_version() >= fill.resulting_order_version()
            {
                return Err(invalid("fill order evidence is inconsistent"));
            }
            let proposal = command.proposal();
            if proposal.intent_id() != order.order_id()
                || proposal.generation_id() != order.generation_id()
                || proposal.tick() != command.transaction_tick()
                || command.execution_snapshot_hash() != proposal.market_base_snapshot_hash()
            {
                return Err(invalid("fill proposal identity is inconsistent"));
            }
            let reservation_id = order
                .reservation_id()
                .ok_or_else(|| invalid("fill reservation is missing"))?;
            let reservation = self
                .reservation(reservation_id)
                .ok_or_else(|| invalid("fill reservation is missing"))?;
            if command.risk_policy_id() != reservation.risk_policy_id()
                || command.risk_policy_hash() != reservation.risk_policy_hash()
            {
                return Err(invalid("fill policy evidence differs from reservation"));
            }
            if fill.resulting_order_version() == order.version() {
                validate_fill_remainder(order, command)?;
            }
            validate_fill_transaction(command, fill.transaction(), reservation.kind())?;
            validate_fill_event(self, order, reservation, fill)?;
            validate_fill_lots(order, reservation.kind(), command, fill.resulting_lots())?;
            if let Some(tick_command) = fill.tick_command() {
                validate_fill_tick_command(command, tick_command)?;
            }
        }
        for (order_id, fills) in fills_by_order {
            let order = self
                .orders
                .values()
                .find(|order| order.order_id() == order_id)
                .ok_or_else(|| invalid("fill order is missing"))?;
            let final_fill = fills
                .iter()
                .max_by_key(|fill| fill.resulting_order_version())
                .ok_or_else(|| invalid("fill order has no evidence"))?;
            if matches!(
                order.status(),
                OrderStatus::PartiallyFilled | OrderStatus::Completed
            ) && final_fill.resulting_order_version() != order.version()
            {
                return Err(invalid(
                    "final fill does not reach the current order version",
                ));
            }
        }
        self.validate_fill_event_coverage()
    }

    fn validate_fill_event_coverage(&self) -> Result<(), OrderError> {
        let mut referenced = BTreeSet::new();
        for order in self.orders.values() {
            let mut saw_fill_event = false;
            for event in self.events(order.account_id(), order.order_id()) {
                let Some(fill_id) = event.trade_id() else {
                    continue;
                };
                saw_fill_event = true;
                let fill = self
                    .fills
                    .values()
                    .find(|value| value.command().fill_id() == fill_id)
                    .ok_or_else(|| invalid("fill event has no evidence"))?;
                if fill.command().account_id() != order.account_id()
                    || fill.command().order_id() != order.order_id()
                    || !referenced.insert(fill_id.to_owned())
                {
                    return Err(invalid("fill event coverage is inconsistent"));
                }
            }
            let fill_required = matches!(
                order.status(),
                OrderStatus::Completed | OrderStatus::PartiallyFilledCancelled
            ) || order.remaining_quantity().units()
                < order.requested_quantity().units();
            if fill_required && !saw_fill_event {
                return Err(invalid("terminal fill has no fill event or evidence"));
            }
        }
        let fill_keys = self
            .fills
            .values()
            .map(|value| value.command().fill_id().to_owned())
            .collect::<BTreeSet<_>>();
        if referenced != fill_keys {
            return Err(invalid("fill evidence is missing or orphaned"));
        }
        Ok(())
    }

    fn validate_counters(&self) -> Result<(), OrderError> {
        let mut order_numbers = BTreeMap::new();
        let mut sequences = BTreeMap::new();
        let mut max_global = 0;
        for order in self.orders.values() {
            let number = canonical_order_number(order)?;
            order_numbers
                .entry(order.account_id().to_owned())
                .and_modify(|current: &mut u64| *current = (*current).max(number))
                .or_insert(number);
            sequences
                .entry(order.account_id().to_owned())
                .and_modify(|current: &mut u64| *current = (*current).max(order.sequence_no()))
                .or_insert(order.sequence_no());
            max_global = max_global.max(order.global_sequence_no());
        }
        if self
            .snapshot
            .next_order_numbers()
            .keys()
            .ne(order_numbers.keys())
            || self.snapshot.next_sequences().keys().ne(sequences.keys())
        {
            return Err(invalid("counter account set differs from committed orders"));
        }
        for (account, max_order) in order_numbers {
            let expected_order = max_order
                .checked_add(1)
                .ok_or_else(|| invalid("order counter overflow"))?;
            let expected_sequence = sequences
                .get(&account)
                .copied()
                .and_then(|value| value.checked_add(1))
                .ok_or_else(|| invalid("sequence counter overflow"))?;
            if self.snapshot.next_order_numbers().get(&account) != Some(&expected_order)
                || self.snapshot.next_sequences().get(&account) != Some(&expected_sequence)
            {
                return Err(invalid("per-account counter high-water mismatch"));
            }
        }
        if self.snapshot.next_global_sequence()
            < max_global
                .checked_add(1)
                .ok_or_else(|| invalid("global sequence overflow"))?
        {
            return Err(invalid("global sequence high-water mismatch"));
        }
        for fill in self.fills.values() {
            if fill.command().global_sequence_no() != 0
                && fill.command().global_sequence_no() >= self.snapshot.next_global_sequence()
            {
                return Err(invalid("fill sequence exceeds committed high-water"));
            }
            if let Some(tick) = fill.tick_command() {
                if tick.global_sequence_no() != 0
                    && tick.global_sequence_no() >= self.snapshot.next_global_sequence()
                {
                    return Err(invalid("tick sequence exceeds committed high-water"));
                }
            }
        }
        Ok(())
    }

    fn validate_observation_keys(&self) -> Result<(), OrderError> {
        for key in self.snapshot.observation_keys() {
            let parsed = ObservationKeyV1::parse(key)?;
            if self.order(parsed.account_id(), parsed.order_id()).is_none() {
                return Err(invalid(
                    "observation key is not canonical or order is missing",
                ));
            }
        }
        Ok(())
    }

    fn reservation_for_order(&self, order: &OrderV2) -> Option<ReservationV1> {
        order
            .reservation_id()
            .and_then(|reservation_id| self.reservations.get(reservation_id))
            .cloned()
    }

    fn active_order_count(&self, account_id: &str) -> u64 {
        self.orders
            .values()
            .filter(|order| order.account_id() == account_id && !order.status().is_terminal())
            .count() as u64
    }

    fn next_order_number(&self, account_id: &str) -> u64 {
        self.snapshot
            .next_order_numbers()
            .get(account_id)
            .copied()
            .unwrap_or(1)
    }

    fn next_sequence(&self, account_id: &str) -> u64 {
        self.snapshot
            .next_sequences()
            .get(account_id)
            .copied()
            .unwrap_or(1)
    }

    fn resume_status(&self, order: &OrderV2) -> OrderStatus {
        self.events(order.account_id(), order.order_id())
            .iter()
            .rev()
            .find_map(|event| {
                if event.to_status() == OrderStatus::Suspended {
                    event.from_status().filter(|value| {
                        matches!(
                            value,
                            OrderStatus::PendingTrigger
                                | OrderStatus::PendingProtection
                                | OrderStatus::Active
                        )
                    })
                } else {
                    None
                }
            })
            .unwrap_or(OrderStatus::Active)
    }

    fn rebuild_snapshot(
        &self,
        orders: &BTreeMap<String, OrderV2>,
        reservations: &BTreeMap<String, ReservationV1>,
        events: &BTreeMap<String, Vec<OrderEventV1>>,
        observation_keys: &BTreeSet<String>,
        next_global_sequence: u64,
    ) -> Result<RuntimeCashOrderSnapshotV1, OrderError> {
        self.rebuild_snapshot_with_counters(
            orders,
            reservations,
            events,
            &self.submissions,
            &self.fills,
            observation_keys,
            self.snapshot.next_order_numbers().clone(),
            self.snapshot.next_sequences().clone(),
            next_global_sequence,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn rebuild_snapshot_with_counters(
        &self,
        orders: &BTreeMap<String, OrderV2>,
        reservations: &BTreeMap<String, ReservationV1>,
        events: &BTreeMap<String, Vec<OrderEventV1>>,
        submissions: &BTreeMap<String, RuntimeOrderSubmissionEvidenceV1>,
        fills: &BTreeMap<String, RuntimeOrderFillEvidenceV1>,
        observation_keys: &BTreeSet<String>,
        next_order_numbers: BTreeMap<String, u64>,
        next_sequences: BTreeMap<String, u64>,
        next_global_sequence: u64,
    ) -> Result<RuntimeCashOrderSnapshotV1, OrderError> {
        self.rebuild_snapshot_with_counters_and_clock(
            orders,
            reservations,
            events,
            submissions,
            fills,
            observation_keys,
            next_order_numbers,
            next_sequences,
            next_global_sequence,
            self.snapshot.advanced_clock_moment(),
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn rebuild_snapshot_with_counters_and_clock(
        &self,
        orders: &BTreeMap<String, OrderV2>,
        reservations: &BTreeMap<String, ReservationV1>,
        events: &BTreeMap<String, Vec<OrderEventV1>>,
        submissions: &BTreeMap<String, RuntimeOrderSubmissionEvidenceV1>,
        fills: &BTreeMap<String, RuntimeOrderFillEvidenceV1>,
        observation_keys: &BTreeSet<String>,
        next_order_numbers: BTreeMap<String, u64>,
        next_sequences: BTreeMap<String, u64>,
        next_global_sequence: u64,
        advanced_clock_moment: u64,
    ) -> Result<RuntimeCashOrderSnapshotV1, OrderError> {
        self.rebuild_snapshot_with_counters_clock_and_scheduler(
            orders,
            reservations,
            events,
            submissions,
            fills,
            observation_keys,
            next_order_numbers,
            next_sequences,
            next_global_sequence,
            advanced_clock_moment,
            self.snapshot.advanced_scheduler_state().cloned(),
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn rebuild_snapshot_with_counters_clock_and_scheduler(
        &self,
        orders: &BTreeMap<String, OrderV2>,
        reservations: &BTreeMap<String, ReservationV1>,
        events: &BTreeMap<String, Vec<OrderEventV1>>,
        submissions: &BTreeMap<String, RuntimeOrderSubmissionEvidenceV1>,
        fills: &BTreeMap<String, RuntimeOrderFillEvidenceV1>,
        observation_keys: &BTreeSet<String>,
        next_order_numbers: BTreeMap<String, u64>,
        next_sequences: BTreeMap<String, u64>,
        next_global_sequence: u64,
        advanced_clock_moment: u64,
        advanced_scheduler_state: Option<crate::AdvancedSchedulerStateV1>,
    ) -> Result<RuntimeCashOrderSnapshotV1, OrderError> {
        // 订单写命令仍必须按冻结格式重排完整历史并重新派生规范哈希；跨日只读候选不进入本路径。
        // 不能用局部状态哈希冒充这里的完整哈希，否则会破坏旧快照、重放与跨语言校验合同。
        let event_buckets = events
            .iter()
            .map(|(key, history)| {
                let (account, order) = split_order_key(key)?;
                OrderEventBucketV1::new(account.to_owned(), order.to_owned(), history.clone())
            })
            .collect::<Result<Vec<_>, _>>()?;
        RuntimeCashOrderSnapshotV1::new_with_advanced_state(
            orders.values().cloned().collect(),
            reservations.values().cloned().collect(),
            event_buckets,
            submissions.values().cloned().collect(),
            fills.values().cloned().collect(),
            observation_keys.clone(),
            next_order_numbers,
            next_sequences,
            next_global_sequence,
            advanced_clock_moment,
            advanced_scheduler_state,
        )
    }
}

fn validate_fill_remainder(
    order: &OrderV2,
    command: &crate::CashFillExecutionCommandV1,
) -> Result<(), OrderError> {
    let executable = command.proposal().executable_quantity().units();
    let requested = order.requested_quantity().units();
    if executable > requested {
        return Err(invalid("fill exceeds requested quantity"));
    }
    if order.fill_policy() == OrderFillPolicy::RemainingActive && command.expire_remainder() {
        return Err(invalid("REMAINING_ACTIVE cannot expire the remainder"));
    }
    if order.fill_policy() == OrderFillPolicy::Day && command.expire_remainder() {
        if order.status() != OrderStatus::Expired
            || order.reason_code() != Some(OrderReasonCode::DayExpired)
            || order.remaining_quantity().units() == 0
            || order.remaining_quantity().units() >= requested
        {
            return Err(invalid("DAY partial expiry matrix is inconsistent"));
        }
        let remainder = command
            .remainder_instruction()
            .ok_or_else(|| invalid("DAY partial expiry remainder evidence is missing"))?;
        if remainder.intent_id() != order.order_id()
            || remainder.remaining_quantity() != order.remaining_quantity()
            || remainder.action() != crate::RemainderAction::Expire
            || command.proposal().remainder_instruction_id()
                != Some(remainder.remainder_instruction_id())
        {
            return Err(invalid(
                "DAY partial expiry remainder evidence is inconsistent",
            ));
        }
        return Ok(());
    }
    if matches!(
        order.fill_policy(),
        OrderFillPolicy::RemainingActive | OrderFillPolicy::Day
    ) {
        if order.status() == OrderStatus::Completed {
            if order.reason_code() != Some(OrderReasonCode::Completed)
                || order.remaining_quantity().units() != 0
                || command.remainder_instruction().is_some()
                || command.proposal().remainder_instruction_id().is_some()
            {
                return Err(invalid(
                    "remainder-active final fill matrix is inconsistent",
                ));
            }
            return Ok(());
        }
        if order.status() != OrderStatus::PartiallyFilled
            || order.reason_code() != Some(OrderReasonCode::Accepted)
            || order.remaining_quantity().units() == 0
            || order.remaining_quantity().units() >= requested
        {
            return Err(invalid(
                "remainder-active partial fill matrix is inconsistent",
            ));
        }
        let remainder = command
            .remainder_instruction()
            .ok_or_else(|| invalid("remainder-active evidence is missing"))?;
        if remainder.intent_id() != order.order_id()
            || remainder.remaining_quantity() != order.remaining_quantity()
            || remainder.action() != crate::RemainderAction::RemainActive
            || command.proposal().remainder_instruction_id()
                != Some(remainder.remainder_instruction_id())
        {
            return Err(invalid("remainder-active evidence is inconsistent"));
        }
        return Ok(());
    }
    let expected_remaining = requested
        .checked_sub(executable)
        .ok_or_else(|| invalid("fill quantity underflow"))?;
    if order.remaining_quantity().units() != expected_remaining {
        return Err(invalid("fill remaining quantity is inconsistent"));
    }
    let full = executable == requested;
    if full {
        if order.status() != OrderStatus::Completed
            || order.reason_code() != Some(OrderReasonCode::Completed)
            || command.remainder_instruction().is_some()
            || command.proposal().remainder_instruction_id().is_some()
            || order.remaining_quantity().units() != 0
        {
            return Err(invalid("full fill completion matrix is inconsistent"));
        }
        return Ok(());
    }
    let expected_status = if command.expire_remainder() {
        OrderStatus::Expired
    } else {
        OrderStatus::PartiallyFilledCancelled
    };
    let expected_reason = if command.expire_remainder() {
        OrderReasonCode::DayExpired
    } else {
        OrderReasonCode::PartialCancel
    };
    if order.status() != expected_status || order.reason_code() != Some(expected_reason) {
        return Err(invalid("partial fill terminal matrix is inconsistent"));
    }
    let remainder = command
        .remainder_instruction()
        .ok_or_else(|| invalid("partial fill remainder evidence is missing"))?;
    if remainder.intent_id() != order.order_id()
        || remainder.remaining_quantity().units() != expected_remaining
        || command.proposal().remainder_instruction_id()
            != Some(remainder.remainder_instruction_id())
    {
        return Err(invalid("partial fill remainder evidence is inconsistent"));
    }
    let expected_action = if command.expire_remainder() {
        crate::RemainderAction::Expire
    } else {
        crate::RemainderAction::CancelRemainder
    };
    if remainder.action() != expected_action {
        return Err(invalid("partial fill remainder action is inconsistent"));
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn terminate_oco_sibling(
    owner_orders: &BTreeMap<String, OrderV2>,
    order: &OrderV2,
    target_status: OrderStatus,
    reason: OrderReasonCode,
    tick: u64,
    correlation_id: &str,
    snapshot_hash: Option<&str>,
    _global_sequence_no: u64,
    orders: &mut BTreeMap<String, OrderV2>,
    reservations: &mut BTreeMap<String, ReservationV1>,
    events: &mut BTreeMap<String, Vec<OrderEventV1>>,
) -> Result<(), OrderError> {
    if !matches!(target_status, OrderStatus::Cancelled | OrderStatus::Expired) {
        return Err(invalid("OCO 同组腿只能进入撤销或到期终态"));
    }
    let Some(group_id) = order.oco_group_id() else {
        return Ok(());
    };
    let Some(sibling) = owner_orders.values().find(|candidate| {
        candidate.account_id() == order.account_id()
            && candidate.order_id() != order.order_id()
            && candidate.oco_group_id() == Some(group_id)
    }) else {
        return Ok(());
    };
    if sibling.status().is_terminal() {
        return Ok(());
    }
    let terminal = sibling.transition(
        sibling.remaining_quantity(),
        target_status,
        sibling.reservation_id().map(str::to_owned),
        Some(reason),
    )?;
    let reservation = sibling
        .reservation_id()
        .and_then(|reservation_id| reservations.get(reservation_id).cloned());
    let delta = reservation_delta(reservation.as_ref())?;
    if let Some(value) = reservation.as_ref() {
        if value.state() == ReservationState::Held {
            let released = value.with_state(ReservationState::Released)?;
            reservations.insert(released.reservation_id().to_owned(), released);
        }
    }
    let event = lifecycle_event(
        &terminal,
        terminal.version(),
        Some(sibling.status()),
        terminal.status(),
        tick,
        None,
        delta,
        None,
        Some(reason),
        correlation_id,
        snapshot_hash.map(str::to_owned),
    )?;
    append_event(events, terminal.account_id(), terminal.order_id(), event);
    orders.insert(
        order_key(terminal.account_id(), terminal.order_id()),
        terminal,
    );
    Ok(())
}

fn validate_oco_pair_input(
    left: (&OrderSubmissionCommandV1, &ReservationV1),
    right: (&OrderSubmissionCommandV1, &ReservationV1),
    generation_id: GenerationId,
) -> Result<(), OrderError> {
    let (left_command, left_reservation) = left;
    let (right_command, right_reservation) = right;
    if left_command.account_id() != right_command.account_id()
        || left_command.instrument_id() != right_command.instrument_id()
        || left_command.side() != right_command.side()
        || left_command.requested_quantity() != right_command.requested_quantity()
        || left_command.order_type() != OrderType::BasicStop
        || right_command.order_type() != OrderType::BasicStop
        || left_command.idempotency_key() == right_command.idempotency_key()
        || left_command.generation_id() != generation_id
        || right_command.generation_id() != generation_id
        || left_reservation.kind() != right_reservation.kind()
        || !matches!(
            left_reservation.kind(),
            crate::ReservationKind::CloseLong | crate::ReservationKind::CloseShort
        )
        || left_reservation.generation_id() != generation_id
        || right_reservation.generation_id() != generation_id
    {
        return Err(error(
            OrderErrorCode::InvalidCommand,
            "OCO 两条腿的身份、方向、数量或预占类型不一致",
        ));
    }
    let Some(left_spec) = left_command.advanced_spec() else {
        return Err(error(
            OrderErrorCode::InvalidOrderShape,
            "OCO 左腿缺少高级参数",
        ));
    };
    let Some(right_spec) = right_command.advanced_spec() else {
        return Err(error(
            OrderErrorCode::InvalidOrderShape,
            "OCO 右腿缺少高级参数",
        ));
    };
    let Some(left_group) = left_spec.oco_group_id() else {
        return Err(error(
            OrderErrorCode::InvalidOrderShape,
            "OCO 左腿缺少组身份",
        ));
    };
    if right_spec.oco_group_id() != Some(left_group)
        || left_spec.expires_at_moment() != right_spec.expires_at_moment()
    {
        return Err(error(
            OrderErrorCode::InvalidOrderShape,
            "OCO 两条腿的组或到期参数不一致",
        ));
    }
    if left_spec.kind().is_none() && right_spec.kind().is_none() {
        return Err(error(
            OrderErrorCode::InvalidOrderShape,
            "OCO 至少要有一条止盈或移动止损腿",
        ));
    }
    if left_spec.kind().is_some() && left_spec.kind() == right_spec.kind() {
        return Err(error(
            OrderErrorCode::InvalidOrderShape,
            "OCO 两条腿不能使用相同高级触发类型",
        ));
    }
    if left_command.global_sequence_no() != 0
        && right_command.global_sequence_no()
            != left_command
                .global_sequence_no()
                .checked_add(1)
                .ok_or_else(|| error(OrderErrorCode::Overflow, "OCO 序列溢出"))?
    {
        return Err(error(
            OrderErrorCode::InvalidCommand,
            "OCO 两条腿没有连续的统一命令序列",
        ));
    }
    Ok(())
}

fn validate_oco_group_members(
    group_id: &str,
    left: &OrderV2,
    right: &OrderV2,
) -> Result<(), OrderError> {
    let left_spec = left
        .advanced_spec()
        .ok_or_else(|| invalid("OCO 左腿缺少高级参数"))?;
    let right_spec = right
        .advanced_spec()
        .ok_or_else(|| invalid("OCO 右腿缺少高级参数"))?;
    if left.oco_group_id() != Some(group_id)
        || right.oco_group_id() != Some(group_id)
        || left.account_id() != right.account_id()
        || left.instrument_id() != right.instrument_id()
        || left.side() != right.side()
        || left.requested_quantity() != right.requested_quantity()
        || left.order_type() != OrderType::BasicStop
        || right.order_type() != OrderType::BasicStop
        || left_spec.expires_at_moment() != right_spec.expires_at_moment()
        || (left_spec.kind().is_none() && right_spec.kind().is_none())
        || (left_spec.kind().is_some() && left_spec.kind() == right_spec.kind())
    {
        return Err(invalid("OCO 组内两条腿的身份或语义不一致"));
    }
    Ok(())
}

fn validate_fill_transaction(
    command: &crate::CashFillExecutionCommandV1,
    transaction: &sxb_ledger::LedgerTransaction,
    reservation_kind: crate::ReservationKind,
) -> Result<(), OrderError> {
    let standard_business_key = format!("sector_bourse.fill/{}", command.fill_id());
    let short_business_key = format!("sector_bourse.short-open/{}", command.fill_id());
    let cover_business_key = format!("sector_bourse.short-cover/{}", command.fill_id());
    let business_key_matches = transaction.source_business_key()
        == Some(standard_business_key.as_str())
        || (reservation_kind.is_short_open()
            && transaction.source_business_key() == Some(short_business_key.as_str()))
        || (reservation_kind.is_short_close()
            && transaction.source_business_key() == Some(cover_business_key.as_str()));
    if command.account_id() != transaction.account_id()
        || command.transaction_id() != transaction.transaction_id()
        || command.transaction_idempotency_key() != transaction.idempotency_key()
        || command.transaction_tick() != transaction.tick()
        || transaction.kind() != LedgerTransactionKind::TradeSettlement
        || transaction.status() != LedgerStatus::Committed
        || transaction.source_event_id() != Some(command.fill_id())
        || !business_key_matches
    {
        return Err(invalid("fill settlement transaction fence is inconsistent"));
    }
    Ok(())
}

fn validate_fill_event(
    owner: &InMemoryOrderOwner,
    order: &OrderV2,
    reservation: &ReservationV1,
    fill: &RuntimeOrderFillEvidenceV1,
) -> Result<(), OrderError> {
    let event_index = usize::try_from(
        fill.resulting_order_version()
            .checked_sub(1)
            .ok_or_else(|| invalid("fill resulting version is invalid"))?,
    )
    .map_err(|_| invalid("fill event index is outside order history"))?;
    let event = owner
        .events(order.account_id(), order.order_id())
        .get(event_index)
        .ok_or_else(|| invalid("fill event index is outside order history"))?;
    let expected_delta = if fill_policy_keeps_remainder_active(
        order.fill_policy(),
        fill.command().expire_remainder(),
    ) && fill.resulting_order_status() == OrderStatus::PartiallyFilled
    {
        0
    } else if order.side() == crate::OrderSide::Buy || reservation.kind().is_short_open() {
        let total = reservation.total_cash_reservation()?;
        total
            .minor_units()
            .checked_neg()
            .ok_or_else(|| invalid("fill reservation delta overflow"))?
    } else {
        0
    };
    if event.to_status() != fill.resulting_order_status()
        || event.trade_id() != Some(fill.command().fill_id())
        || event.attempt_id() != Some(fill.command().fill_id())
        || event.correlation_id() != fill.command().fill_id()
        || event.tick() != fill.command().transaction_tick()
        || event.snapshot_hash() != Some(fill.command().execution_snapshot_hash())
        || event.reservation_delta().minor_units() != expected_delta
    {
        return Err(invalid("fill terminal event evidence is inconsistent"));
    }
    Ok(())
}

fn fill_policy_keeps_remainder_active(
    fill_policy: OrderFillPolicy,
    expire_remainder: bool,
) -> bool {
    match fill_policy {
        OrderFillPolicy::PartialCancel => false,
        OrderFillPolicy::RemainingActive => true,
        OrderFillPolicy::Day => !expire_remainder,
    }
}

fn validate_fill_policy_semantics(
    order: &OrderV2,
    command: &crate::CashFillExecutionCommandV1,
    tick_command: Option<&CashTradingTickCommandV1>,
    full: bool,
) -> Result<(), OrderError> {
    if order.fill_policy() == OrderFillPolicy::RemainingActive && command.expire_remainder() {
        return Err(invalid("REMAINING_ACTIVE cannot expire the remainder"));
    }
    if order.fill_policy() != OrderFillPolicy::Day {
        return Ok(());
    }
    if order.time_in_force() != crate::TimeInForce::Day {
        return Err(invalid("DAY fill policy requires DAY time in force"));
    }
    if full {
        if command.expire_remainder() {
            return Err(invalid("completed DAY fill cannot expire a remainder"));
        }
        return Ok(());
    }
    if let Some(tick) = tick_command {
        let expires_at_final_tick =
            tick.day_tick_fence() == crate::ExecutionDayTickFenceV1::FinalTickOfDay;
        if command.expire_remainder() != expires_at_final_tick {
            return Err(invalid("DAY fill expiry differs from day tick fence"));
        }
    }
    Ok(())
}

fn validate_fill_lots(
    order: &OrderV2,
    reservation_kind: crate::ReservationKind,
    command: &crate::CashFillExecutionCommandV1,
    lots: &[crate::PositionLotV1],
) -> Result<(), OrderError> {
    let mut appended = None;
    for lot in lots {
        if lot.source_fill_id() == command.fill_id() && appended.replace(lot).is_some() {
            return Err(invalid("fill produced duplicate source lots"));
        }
    }
    if reservation_kind.is_short_close() {
        if appended.is_some() {
            return Err(invalid("short cover unexpectedly created a long lot"));
        }
    } else if order.side() == crate::OrderSide::Buy {
        let lot = appended.ok_or_else(|| invalid("buy fill lot evidence is missing"))?;
        let executable_quantity = u64::try_from(command.proposal().executable_quantity().units())
            .map_err(|_| invalid("fill quantity is invalid"))?;
        if lot.instrument_id() != order.instrument_id()
            || lot.signed_quantity() != executable_quantity
            || lot.cost_per_unit().minor_units() != command.proposal().fill_price().raw()
        {
            return Err(invalid("buy fill lot evidence is inconsistent"));
        }
    } else if appended.is_some() {
        return Err(invalid("sell fill unexpectedly created a lot"));
    }
    Ok(())
}

fn validate_fill_tick_command(
    command: &crate::CashFillExecutionCommandV1,
    tick: &crate::CashTradingTickCommandV1,
) -> Result<(), OrderError> {
    if command.account_id() != tick.account_id()
        || command.order_id() != tick.order_id()
        || command.expected_order_version() != tick.expected_order_version()
        || command.generation_id() != tick.generation_id()
        || command.expected_ledger_version() != tick.expected_ledger_version()
        || command.transaction_tick() != tick.tick()
        || command.transaction_id() != tick.transaction_id()
        || command.transaction_idempotency_key() != tick.transaction_idempotency_key()
        || command.fill_id() != tick.fill_id()
        || command.global_sequence_no() != tick.global_sequence_no()
        || command.execution_snapshot_hash() != tick.market_base_snapshot_hash()
        || command.proposal().participant_liquidity_input_hash()
            != tick.participant_liquidity_input_hash()
    {
        return Err(invalid("public tick evidence differs from fill command"));
    }
    Ok(())
}

fn reservation_delta(reservation: Option<&ReservationV1>) -> Result<Money, OrderError> {
    let Some(value) = reservation else {
        return Ok(Money::zero());
    };
    let total = value.total_cash_reservation()?;
    let negative = total.minor_units().checked_neg().ok_or_else(|| {
        error(
            OrderErrorCode::Overflow,
            "reservation release delta overflow",
        )
    })?;
    Ok(Money::from_minor_units(negative))
}

fn reservation_matches_submission(
    command: &OrderSubmissionCommandV1,
    reservation: &ReservationV1,
    generation_id: GenerationId,
    order_id: &str,
    expected_kind: crate::ReservationKind,
) -> bool {
    let side_kind_matches = match command.side() {
        crate::OrderSide::Buy => reservation.kind().is_buy_side(),
        crate::OrderSide::Sell => reservation.kind().is_sell_side(),
    };
    reservation.reservation_id() == format!("res-{order_id}")
        && reservation.account_id() == command.account_id()
        && reservation.generation_id() == generation_id
        && reservation.order_id() == order_id
        && reservation.instrument_id() == command.instrument_id()
        && side_kind_matches
        && reservation.kind() == expected_kind
        && reservation.reserved_quantity() == command.requested_quantity()
        && reservation.created_moment() == command.created_moment()
        && reservation.reservation_version() == 1
        && reservation.state() == ReservationState::Held
}

#[allow(clippy::too_many_arguments)]
fn lifecycle_event(
    order: &OrderV2,
    event_sequence: u64,
    from_status: Option<OrderStatus>,
    to_status: OrderStatus,
    tick: u64,
    attempt_id: Option<String>,
    reservation_delta: Money,
    trade_id: Option<String>,
    reason_code: Option<OrderReasonCode>,
    correlation_id: &str,
    snapshot_hash: Option<String>,
) -> Result<OrderEventV1, OrderError> {
    OrderEventV1::new(
        format!("{}-event-{event_sequence}", order.order_id()),
        order.order_id().to_owned(),
        event_sequence,
        from_status,
        to_status,
        tick,
        attempt_id,
        reservation_delta,
        trade_id,
        reason_code,
        correlation_id.to_owned(),
        snapshot_hash,
    )
}

fn append_event(
    events: &mut BTreeMap<String, Vec<OrderEventV1>>,
    account_id: &str,
    order_id: &str,
    event: OrderEventV1,
) {
    events
        .entry(order_key(account_id, order_id))
        .or_default()
        .push(event);
}

fn observation_target_allowed(order_type: OrderType, target: OrderStatus) -> bool {
    match order_type {
        OrderType::Market => matches!(target, OrderStatus::Active | OrderStatus::Suspended),
        OrderType::Limit => matches!(
            target,
            OrderStatus::Active | OrderStatus::PendingProtection | OrderStatus::Suspended
        ),
        OrderType::BasicStop => matches!(
            target,
            OrderStatus::Active
                | OrderStatus::PendingTrigger
                | OrderStatus::PendingProtection
                | OrderStatus::Suspended
        ),
    }
}

fn terminal_status(status: OrderStatus) -> OrderCommandStatus {
    if status == OrderStatus::Expired {
        OrderCommandStatus::Expired
    } else if matches!(
        status,
        OrderStatus::Cancelled | OrderStatus::PartiallyFilledCancelled
    ) {
        OrderCommandStatus::Cancelled
    } else {
        OrderCommandStatus::Replayed
    }
}

fn split_order_key(key: &str) -> Result<(&str, &str), OrderError> {
    let (account, order) = key
        .split_once('\0')
        .ok_or_else(|| invalid("order event key is not canonical"))?;
    if account.is_empty() || order.is_empty() {
        return Err(invalid("order event key is not canonical"));
    }
    Ok((account, order))
}

fn validate_order_reservation(
    order: &OrderV2,
    reservation: &ReservationV1,
) -> Result<(), OrderError> {
    if order.reservation_id() != Some(reservation.reservation_id())
        || order.account_id() != reservation.account_id()
        || order.order_id() != reservation.order_id()
        || order.instrument_id() != reservation.instrument_id()
        || order.generation_id() != reservation.generation_id()
        || order.created_moment() != reservation.created_moment()
        || order.requested_quantity() != reservation.reserved_quantity()
    {
        return Err(invalid("order reservation identity mismatch"));
    }
    let side_kind_matches = match order.side() {
        crate::OrderSide::Buy => reservation.kind().is_buy_side(),
        crate::OrderSide::Sell => reservation.kind().is_sell_side(),
    };
    if !side_kind_matches {
        return Err(invalid("order reservation kind mismatch"));
    }
    let expected_state = if order.status().is_terminal() {
        if order.status() == OrderStatus::Completed {
            ReservationState::Consumed
        } else {
            ReservationState::Released
        }
    } else {
        ReservationState::Held
    };
    let expected_version = if order.status().is_terminal() { 2 } else { 1 };
    if reservation.state() != expected_state
        || reservation.reservation_version() != expected_version
    {
        return Err(invalid("order reservation state matrix mismatch"));
    }
    Ok(())
}

fn validate_submission(
    order: &OrderV2,
    submission: &RuntimeOrderSubmissionEvidenceV1,
) -> Result<(), OrderError> {
    let command: &OrderSubmissionCommandV1 = submission.command();
    if submission.account_id() != order.account_id() || submission.order_id() != order.order_id() {
        return Err(invalid("submission evidence identity mismatch"));
    }
    if order.account_id() != command.account_id()
        || order.instrument_id() != command.instrument_id()
        || order.order_type() != command.order_type()
        || order.side() != command.side()
        || order.requested_quantity() != command.requested_quantity()
        || order.limit_price() != command.limit_price()
        || order.trigger_price() != command.trigger_price()
        || order.protection_bps() != command.protection_bps()
        || order.time_in_force() != command.time_in_force()
        || order.fill_policy() != command.fill_policy()
        || order.advanced_spec() != command.advanced_spec()
        || order.generation_id() != command.generation_id()
        || order.idempotency_key() != command.idempotency_key()
        || order.created_moment() != command.created_moment()
        || (command.global_sequence_no() != 0
            && order.global_sequence_no() != command.global_sequence_no())
    {
        return Err(invalid("submission command differs from its order"));
    }
    Ok(())
}

fn validate_order_events(
    order: &OrderV2,
    reservation: &ReservationV1,
    events: &[OrderEventV1],
) -> Result<(), OrderError> {
    if events.len() as u64 != order.version() {
        return Err(invalid("order event count differs from order version"));
    }
    let mut previous: Option<OrderStatus> = None;
    let mut previous_tick = 0;
    let mut delta = sxb_types::Money::zero();
    for (index, event) in events.iter().enumerate() {
        let expected_sequence = u64::try_from(index)
            .ok()
            .and_then(|value| value.checked_add(1))
            .ok_or_else(|| invalid("event sequence overflow"))?;
        if event.order_id() != order.order_id()
            || event.event_sequence() != expected_sequence
            || event.event_id() != format!("{}-event-{expected_sequence}", order.order_id())
        {
            return Err(invalid("order event identity or sequence mismatch"));
        }
        if index == 0 {
            let expected_initial = if order.order_type() == crate::OrderType::BasicStop {
                OrderStatus::PendingTrigger
            } else {
                OrderStatus::Active
            };
            if event.from_status().is_some()
                || event.to_status() != expected_initial
                || event.tick() != order.created_moment()
            {
                return Err(invalid("order initial event mismatch"));
            }
        } else if event.from_status() != previous
            || !allowed_event_transition(previous, event.to_status())
        {
            return Err(invalid("order event status chain mismatch"));
        }
        if index > 0 && event.tick() < previous_tick {
            return Err(invalid("order event ticks are not monotonic"));
        }
        previous_tick = event.tick();
        delta = delta.checked_add(event.reservation_delta()).map_err(|_| {
            error(
                OrderErrorCode::Overflow,
                "order event reservation delta overflow",
            )
        })?;
        previous = Some(event.to_status());
    }
    let last = events
        .last()
        .ok_or_else(|| invalid("order event history is empty"))?;
    if previous != Some(order.status()) || last.reason_code() != order.reason_code() {
        return Err(invalid("order terminal event does not reach current state"));
    }
    let expected_delta = if order.status().is_terminal() {
        sxb_types::Money::zero()
    } else {
        reservation.total_cash_reservation()?
    };
    if delta != expected_delta {
        return Err(invalid("order event reservation delta does not balance"));
    }
    Ok(())
}

fn allowed_event_transition(from: Option<OrderStatus>, to: OrderStatus) -> bool {
    let Some(from) = from else {
        return false;
    };
    from == to || from.can_transition_to(to)
}

fn canonical_order_number(order: &OrderV2) -> Result<u64, OrderError> {
    let prefix = format!("ord-{}-", order.account_id());
    let suffix = order
        .order_id()
        .strip_prefix(&prefix)
        .ok_or_else(|| invalid("order identity is not canonical"))?;
    let number = suffix
        .parse::<u64>()
        .map_err(|_| invalid("order number is invalid"))?;
    if number == 0 || number.to_string() != suffix {
        return Err(invalid("order number is not canonical"));
    }
    Ok(number)
}

fn invalid(message: &str) -> OrderError {
    error(OrderErrorCode::InvalidOrderShape, message)
}

fn put_unique<T>(
    values: &mut BTreeMap<String, T>,
    key: String,
    value: T,
    failure: &str,
) -> Result<(), OrderError> {
    if values.insert(key, value).is_some() {
        return Err(invalid(failure));
    }
    Ok(())
}

fn order_key(account_id: &str, order_id: &str) -> String {
    format!("{account_id}\0{order_id}")
}

fn account_identity_key(account_id: &str, identity: &str) -> String {
    format!("{account_id}\0{identity}")
}
