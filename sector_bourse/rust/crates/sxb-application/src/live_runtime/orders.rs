//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/live_runtime/orders.rs
//! Crate：sxb-application
//!
//! 职责：
//!   订单预览、提交、撤单、成交与高级调度执行。
//!
//! 边界与不变量：
//!   仅通过 LiveCashStockRuntimeV1 的单一事务 facade 调用；方法在同一候选状态上校验并提交，
//!   失败不得留下半状态，公开类型与序列化格式由父模块统一维护。
//!
//! 最近修改：2026-12-24
//! SXB-RUST-FILE-HEADER:END

use super::*;

impl LiveCashStockRuntimeV1 {
    /// 预览一个最多 2 倍杠杆的保证金多头 MARKET 或 LIMIT 订单。
    pub fn preview_margin_long(
        &self,
        command: &OrderSubmissionCommandV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(LiveOrderPreviewV1, ReservationV1), LiveRuntimeError> {
        if command.side() != OrderSide::Buy {
            return Err(failure(
                LiveRuntimeErrorCode::UnsupportedOrderType,
                "margin-long preview requires BUY",
            ));
        }
        let plan =
            self.plan_submission(command, true, ReservationIntentV1::MarginLong, true, market)?;
        Ok((plan.preview, plan.reservation))
    }
    /// 预览一笔股票空头开仓，不预留借券额度、不冻结现金、不创建订单。
    ///
    /// 结果把当前 bid、借券池未占用供应、订单费用、受限担保、估算初始/维持保证金和当前风险
    /// 容量组合成同一张票据。`canOpen=false` 时，`reasonCode` 说明最小阻断原因；限价未穿越
    /// 只通过 `limitSatisfied=false` 表达，不阻断挂单。
    pub fn preview_open_short(
        &self,
        command: &OrderSubmissionCommandV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<LiveShortPreviewV1, LiveRuntimeError> {
        if command.side() != OrderSide::Sell {
            return Err(failure(
                LiveRuntimeErrorCode::UnsupportedOrderType,
                "short preview requires SELL",
            ));
        }
        if !matches!(command.order_type(), OrderType::Market | OrderType::Limit) {
            return Err(failure(
                LiveRuntimeErrorCode::UnsupportedOrderType,
                "short preview accepts MARKET and LIMIT only",
            ));
        }
        if command.generation_id() != self.generation_id {
            return Err(failure(
                LiveRuntimeErrorCode::GenerationMismatch,
                "short preview generation differs from runtime",
            ));
        }
        self.require_account(command.account_id())?;
        let quote = market.quote(command.instrument_id()).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::UnknownInstrument,
                command.instrument_id(),
            )
        })?;
        let circuit_access =
            self.current_circuit_breaker_access(command.instrument_id(), market)?;
        let allowed = match command.order_type() {
            OrderType::Market => circuit_access.allow_market_open,
            OrderType::Limit => circuit_access.allow_limit_open,
            OrderType::BasicStop => false,
        };
        if !allowed {
            return Err(failure(
                LiveRuntimeErrorCode::CircuitBreakerBlocked,
                format!(
                    "circuit breaker does not allow {} short risk on {}",
                    command.order_type().persisted_name(),
                    command.instrument_id()
                ),
            ));
        }
        let reference_price = match command.order_type() {
            OrderType::Market => quote.bid(),
            OrderType::Limit => command.limit_price().ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "LIMIT short preview is missing its limit price",
                )
            })?,
            OrderType::BasicStop => {
                return Err(failure(
                    LiveRuntimeErrorCode::UnsupportedOrderType,
                    "BASIC_STOP is outside short preview",
                ));
            }
        };
        let expected_fill_price = quote.bid();
        let limit_satisfied = match command.order_type() {
            OrderType::Market => true,
            OrderType::Limit => quote.bid() >= reference_price,
            OrderType::BasicStop => false,
        };
        let gross_proceeds = checked_notional(expected_fill_price, command.requested_quantity())?;
        let estimated_order_fee = self
            .reservation_policy
            .fee_for(gross_proceeds)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let cash_free = self.cash_balance(command.account_id())?;
        let pool = self
            .stock_borrow_pools()
            .values()
            .find(|pool| pool.instrument_id() == command.instrument_id());
        let available_borrow_units = pool
            .map(|value| value.unencumbered_quantity().units())
            .unwrap_or(0);
        let borrow_pool_id = pool.map(|value| value.pool_id().to_owned());
        let borrow_pool_state_hash = match pool {
            Some(value) => Some(
                StockBorrowPoolSnapshotV1::new(value.clone())
                    .map_err(|error| {
                        child(LiveRuntimeErrorCode::SnapshotMismatch, error.to_string())
                    })?
                    .state_hash()
                    .to_owned(),
            ),
            None => None,
        };
        let borrow_daily_fee_rate_bps = pool.map(|value| value.daily_fee_rate().minor_units());
        let estimated_daily_borrow_fee = match borrow_daily_fee_rate_bps {
            Some(rate) => rate_amount_bps(gross_proceeds, rate)?,
            None => Money::zero(),
        };
        let risk_policy = StockRiskPolicyV1::current_retail_default().map_err(|error| {
            child(
                LiveRuntimeErrorCode::InvalidConfig,
                format!("short risk policy is invalid: {error}"),
            )
        })?;
        let estimated_initial_margin =
            rate_amount_ppm(gross_proceeds, risk_policy.initial_margin_rate().ppm())?;
        let estimated_maintenance_margin =
            rate_amount_ppm(gross_proceeds, risk_policy.maintenance_margin_rate().ppm())?;
        let (risk_status, risk_reason_code, risk_capacity_ok) = match self
            .stock_risk_result(command.account_id(), market)?
        {
            StockRiskResultV1::Available(snapshot) => (
                Some(snapshot.status().as_str()),
                None,
                snapshot.can_open_risk() && snapshot.available_margin() >= estimated_initial_margin,
            ),
            StockRiskResultV1::Unavailable(reason) => (None, Some(reason.as_str()), false),
        };
        // 欠款门禁同样属于可解释的预览结果；不能在 ABI 入口抛异常，否则玩家只能看到通用不可用。
        let account_indebted = self.has_outstanding_debt(command.account_id())?;
        let reason_code = if account_indebted {
            Some("ACCOUNT_INDEBTED")
        } else if pool.is_none() {
            Some("NO_BORROW_POOL")
        } else if available_borrow_units < command.requested_quantity().units() {
            Some("INSUFFICIENT_BORROW")
        } else if estimated_order_fee > cash_free {
            Some("INSUFFICIENT_CASH")
        } else if !risk_capacity_ok {
            Some(risk_reason_code.unwrap_or("INSUFFICIENT_RISK_CAPACITY"))
        } else {
            None
        };
        let order_number = self
            .accounts
            .orders()
            .snapshot()
            .next_order_numbers()
            .get(command.account_id())
            .copied()
            .unwrap_or(1);
        Ok(LiveShortPreviewV1 {
            order_id: format!("ord-{}-{order_number}", command.account_id()),
            account_id: command.account_id().to_owned(),
            instrument_id: command.instrument_id().to_owned(),
            generation_id: self.generation_id,
            day_id: market.day_id(),
            tick: market.ledger_tick(),
            order_type: command.order_type(),
            requested_quantity: command.requested_quantity(),
            limit_price: command.limit_price(),
            reference_price,
            expected_fill_price,
            limit_satisfied,
            gross_proceeds,
            estimated_order_fee,
            borrow_pool_id,
            borrow_pool_state_hash,
            borrow_daily_fee_rate_bps,
            estimated_daily_borrow_fee,
            available_borrow_units,
            cash_free,
            estimated_initial_margin,
            estimated_maintenance_margin,
            risk_policy_id: risk_policy.policy_id().to_owned(),
            risk_policy_hash: risk_policy.policy_hash().to_owned(),
            risk_status,
            risk_reason_code,
            can_open: reason_code.is_none(),
            reason_code,
        })
    }
    /// 返回预览以及提交时将采用的精确预占计划。
    pub fn preview_with_reservation(
        &self,
        command: &OrderSubmissionCommandV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(LiveOrderPreviewV1, ReservationV1), LiveRuntimeError> {
        let plan = self.plan_submission(command, true, ReservationIntentV1::Cash, true, market)?;
        Ok((plan.preview, plan.reservation))
    }
    /// 返回股票空头买入回补的预览与精确预占计划。
    pub fn preview_close_short(
        &self,
        command: &OrderSubmissionCommandV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(LiveOrderPreviewV1, ReservationV1), LiveRuntimeError> {
        let plan =
            self.plan_submission(command, true, ReservationIntentV1::CloseShort, true, market)?;
        Ok((plan.preview, plan.reservation))
    }
    /// 提交基础 MARKET 或 LIMIT 现金买卖订单。
    pub fn submit(
        &mut self,
        command: &OrderSubmissionCommandV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<OrderResultV1, LiveRuntimeError> {
        self.submit_inner(command, ReservationIntentV1::Cash, market)
    }
    /// 提交一个保证金多头订单；失败不会发布订单、账本或 margin registry 半状态。
    pub fn submit_margin_long(
        &mut self,
        command: &OrderSubmissionCommandV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<OrderResultV1, LiveRuntimeError> {
        let mut candidate = self.clone();
        let result = candidate.submit_inner(command, ReservationIntentV1::MarginLong, market)?;
        *self = candidate;
        Ok(result)
    }
    /// 提交一笔股票空头开仓委托，只预占借券额度和订单；成交与空头批次由后续 tick 路径处理。
    ///
    /// 失败不会发布订单、借券池、风险容量或账本半状态。该入口在成交路径完成前不会把订单视为
    /// 已成交，玩家 UI 必须保持明确等待状态。
    pub fn submit_open_short(
        &mut self,
        command: &OrderSubmissionCommandV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<OrderResultV1, LiveRuntimeError> {
        let mut candidate = self.clone();
        let result = candidate.submit_inner(command, ReservationIntentV1::Short, market)?;
        *self = candidate;
        Ok(result)
    }
    /// 提交一笔买入回补空头委托，现金和空头数量同时预占。
    pub fn submit_close_short(
        &mut self,
        command: &OrderSubmissionCommandV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<OrderResultV1, LiveRuntimeError> {
        let mut candidate = self.clone();
        let result = candidate.submit_inner(command, ReservationIntentV1::CloseShort, market)?;
        *self = candidate;
        Ok(result)
    }
    pub(super) fn submit_inner(
        &mut self,
        command: &OrderSubmissionCommandV1,
        intent: ReservationIntentV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<OrderResultV1, LiveRuntimeError> {
        if intent == ReservationIntentV1::MarginLong && command.side() != OrderSide::Buy {
            return Err(failure(
                LiveRuntimeErrorCode::UnsupportedOrderType,
                "margin-long submission requires BUY",
            ));
        }
        if intent == ReservationIntentV1::Short && command.side() != OrderSide::Sell {
            return Err(failure(
                LiveRuntimeErrorCode::UnsupportedOrderType,
                "short submission requires SELL",
            ));
        }
        if intent == ReservationIntentV1::CloseShort && command.side() != OrderSide::Buy {
            return Err(failure(
                LiveRuntimeErrorCode::UnsupportedOrderType,
                "short-cover submission requires BUY",
            ));
        }
        if command.generation_id() != self.generation_id {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        let existing = self
            .accounts
            .orders()
            .submission(command.account_id(), command.idempotency_key())
            .cloned();
        if let Some(ref existing) = existing {
            if existing.command() != command {
                return Ok(OrderResultV1::rejected(
                    OrderReasonCode::IdempotencyConflict,
                ));
            }
            let order = self
                .accounts
                .orders()
                .order(existing.account_id(), existing.order_id())
                .cloned()
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "submission evidence exists without its order",
                    )
                })?;
            let reservation = self.reservation_for_order(&order).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "submission replay is missing its reservation",
                )
            })?;
            if reservation.kind() != intent.expected_kind(command.side()) {
                return Ok(OrderResultV1::rejected(
                    OrderReasonCode::IdempotencyConflict,
                ));
            }
            self.verify_submission_replay(command, &order, &reservation)?;
            return OrderResultV1::new(OrderCommandStatus::Replayed, Some(order), None, None)
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error));
        } else if command.created_moment() != market.ledger_tick() {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        let plan = match self.plan_submission(command, true, intent, true, market) {
            Ok(plan) => plan,
            Err(error)
                if matches!(
                    error.code(),
                    LiveRuntimeErrorCode::InsufficientCash
                        | LiveRuntimeErrorCode::InsufficientBorrow
                        | LiveRuntimeErrorCode::InsufficientPosition
                        | LiveRuntimeErrorCode::CircuitBreakerBlocked
                ) =>
            {
                let reason = match error.code() {
                    LiveRuntimeErrorCode::InsufficientCash => OrderReasonCode::InsufficientCash,
                    LiveRuntimeErrorCode::InsufficientBorrow => {
                        OrderReasonCode::ReservationRejected
                    }
                    LiveRuntimeErrorCode::InsufficientPosition => {
                        OrderReasonCode::InsufficientPosition
                    }
                    LiveRuntimeErrorCode::CircuitBreakerBlocked => {
                        OrderReasonCode::InstrumentSuspended
                    }
                    _ => unreachable!("guarded insufficient order error"),
                };
                return Ok(OrderResultV1::rejected(reason));
            }
            Err(error) => return Err(error),
        };
        let mut candidate = self.accounts.orders().clone();
        let result = match intent {
            ReservationIntentV1::Cash => candidate.submit(
                command,
                &plan.reservation,
                self.generation_id,
                self.max_active_orders,
            ),
            ReservationIntentV1::MarginLong => candidate.submit_margin_long(
                command,
                &plan.reservation,
                self.generation_id,
                self.max_active_orders,
            ),
            ReservationIntentV1::Short => candidate.submit_open_short(
                command,
                &plan.reservation,
                self.generation_id,
                self.max_active_orders,
            ),
            ReservationIntentV1::CloseShort => candidate.submit_close_short(
                command,
                &plan.reservation,
                self.generation_id,
                self.max_active_orders,
            ),
        }
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        if result.status() == OrderCommandStatus::Rejected {
            return Ok(result);
        }
        if result.status() != OrderCommandStatus::Accepted
            || result
                .order()
                .is_none_or(|order| order.order_id() != plan.order_id)
        {
            return Err(failure(
                LiveRuntimeErrorCode::OrderRejected,
                "order owner allocated an unexpected order identity",
            ));
        }
        if command.side() == OrderSide::Buy {
            let mut margin_candidate = self.margin_capacity.clone();
            if intent == ReservationIntentV1::MarginLong {
                let risk = self.stock_risk_result(command.account_id(), market)?;
                let StockRiskResultV1::Available(snapshot) = risk else {
                    return Err(failure(
                        LiveRuntimeErrorCode::RiskUnavailable,
                        "margin-long submission requires available risk",
                    ));
                };
                let reserve = ReserveRequestV1::new(
                    plan.reservation.reservation_id().to_owned(),
                    plan.order_id.clone(),
                    command.instrument_id().to_owned(),
                    plan.reservation.margin_capacity_amount(),
                    i64::try_from(
                        self.accounts
                            .ledger()
                            .current_version(command.account_id())
                            .value(),
                    )
                    .map_err(|_| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "ledger version exceeds Java long",
                        )
                    })?,
                    i64::try_from(market.ledger_tick()).map_err(|_| {
                        failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long")
                    })?,
                    stable_id(
                        "margin-reserve",
                        &[command.account_id(), command.idempotency_key()],
                    ),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
                margin_candidate
                    .reserve(command.account_id(), &reserve, snapshot.as_ref())
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            }
            let reserved_cash = plan
                .reservation
                .total_cash_reservation()
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            if reserved_cash.minor_units() == 0 {
                *self.accounts.orders_mut() = candidate;
                self.margin_capacity = margin_candidate;
            } else {
                let transaction = reservation_transaction(command, &plan.reservation)?;
                let request = AtomicTransactionRequest::new(
                    transaction,
                    self.generation_id,
                    self.accounts.ledger().current_version(command.account_id()),
                );
                let publication = self.accounts.publish_order_owner_atomically(
                    request,
                    self.generation_id,
                    candidate,
                );
                match publication.status() {
                    AtomicPublicationStatus::Committed => {
                        self.margin_capacity = margin_candidate;
                    }
                    AtomicPublicationStatus::Rejected => {
                        return Err(failure(
                            LiveRuntimeErrorCode::LedgerRejected,
                            publication.error().map_or_else(
                                || "ledger rejected reservation".to_owned(),
                                ToString::to_string,
                            ),
                        ));
                    }
                    AtomicPublicationStatus::RecoveryRequired => {
                        return Err(failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            publication
                                .recovery_evidence()
                                .unwrap_or("atomic order publication rollback failed"),
                        ));
                    }
                    AtomicPublicationStatus::Replayed => {
                        return Err(failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "ledger reservation replayed before the order owner was published",
                        ));
                    }
                }
            }
        } else if intent == ReservationIntentV1::Short {
            let risk = self.stock_risk_result(command.account_id(), market)?;
            let StockRiskResultV1::Available(snapshot) = risk else {
                return Err(failure(
                    LiveRuntimeErrorCode::RiskUnavailable,
                    "short submission requires available risk",
                ));
            };
            let mut margin_candidate = self.margin_capacity.clone();
            let reserve = ReserveRequestV1::new(
                plan.reservation.reservation_id().to_owned(),
                plan.order_id.clone(),
                command.instrument_id().to_owned(),
                plan.reservation.margin_capacity_amount(),
                i64::try_from(
                    self.accounts
                        .ledger()
                        .current_version(command.account_id())
                        .value(),
                )
                .map_err(|_| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "ledger version exceeds Java long",
                    )
                })?,
                i64::try_from(market.ledger_tick()).map_err(|_| {
                    failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long")
                })?,
                stable_id(
                    "short-margin-reserve",
                    &[command.account_id(), command.idempotency_key()],
                ),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            margin_candidate
                .reserve(command.account_id(), &reserve, snapshot.as_ref())
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let mut borrow_candidate = self.stock_borrow_pools.clone();
            let pool_id = borrow_candidate
                .values()
                .find(|pool| pool.instrument_id() == command.instrument_id())
                .map(|pool| pool.pool_id().to_owned())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::InsufficientBorrow,
                        "short submission borrow pool disappeared",
                    )
                })?;
            borrow_candidate
                .get_mut(&pool_id)
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::InsufficientBorrow,
                        "short submission borrow pool is unavailable",
                    )
                })?
                .reserve(
                    plan.reservation.reservation_id().to_owned(),
                    plan.reservation.reserved_quantity(),
                    i64::try_from(market.ledger_tick()).map_err(|_| {
                        failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long")
                    })?,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let reserved_cash = plan
                .reservation
                .total_cash_reservation()
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            if reserved_cash.minor_units() == 0 {
                *self.accounts.orders_mut() = candidate;
                self.margin_capacity = margin_candidate;
                self.stock_borrow_pools = borrow_candidate;
            } else {
                let transaction = reservation_transaction(command, &plan.reservation)?;
                let request = AtomicTransactionRequest::new(
                    transaction,
                    self.generation_id,
                    self.accounts.ledger().current_version(command.account_id()),
                );
                let publication = self.accounts.publish_order_owner_atomically(
                    request,
                    self.generation_id,
                    candidate,
                );
                match publication.status() {
                    AtomicPublicationStatus::Committed => {
                        self.margin_capacity = margin_candidate;
                        self.stock_borrow_pools = borrow_candidate;
                    }
                    AtomicPublicationStatus::Rejected => {
                        return Err(failure(
                            LiveRuntimeErrorCode::LedgerRejected,
                            publication.error().map_or_else(
                                || "ledger rejected short reservation".to_owned(),
                                ToString::to_string,
                            ),
                        ));
                    }
                    AtomicPublicationStatus::RecoveryRequired => {
                        return Err(failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            publication
                                .recovery_evidence()
                                .unwrap_or("atomic short publication rollback failed"),
                        ));
                    }
                    AtomicPublicationStatus::Replayed => {
                        return Err(failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "short fee reservation replayed before order publication",
                        ));
                    }
                }
            }
        } else {
            *self.accounts.orders_mut() = candidate;
        }
        Ok(result)
    }
    /// 撤销或过期现金订单，并原子释放对应的买入现金预占。
    pub fn cancel(
        &mut self,
        command: &OrderCancelCommandV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<OrderResultV1, LiveRuntimeError> {
        let mut candidate = self.clone();
        let result = candidate.cancel_inner(command, market)?;
        *self = candidate;
        Ok(result)
    }
    pub(super) fn cancel_inner(
        &mut self,
        command: &OrderCancelCommandV1,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<OrderResultV1, LiveRuntimeError> {
        if command.generation_id() != self.generation_id {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        let Some(order) = self
            .accounts
            .orders()
            .order(command.account_id(), command.order_id())
            .cloned()
        else {
            return Ok(OrderResultV1::rejected(OrderReasonCode::OrderNotFound));
        };
        let matching_event = self
            .accounts
            .orders()
            .events(command.account_id(), command.order_id())
            .iter()
            .find(|event| {
                event.correlation_id() == command.idempotency_key()
                    && event.to_status() == command.target_status()
            })
            .is_some();
        if matching_event {
            let reservation = self.reservation_for_order(&order);
            if let Some(reservation) = reservation.as_ref().filter(|value| {
                matches!(
                    value.kind(),
                    ReservationKind::OpenCashBuy
                        | ReservationKind::OpenMarginLong
                        | ReservationKind::OpenShort
                        | ReservationKind::CloseShort
                )
            }) {
                if reservation
                    .total_cash_reservation()
                    .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?
                    .minor_units()
                    > 0
                    && !(fill_policy_uses_shared_remainder_reservation(order.fill_policy())
                        && self
                            .accounts
                            .orders()
                            .snapshot()
                            .fills()
                            .iter()
                            .any(|fill| fill.command().order_id() == order.order_id()))
                {
                    let transaction = release_transaction(command, reservation)?;
                    let existing = self.accounts.ledger().find_committed_transaction(
                        command.account_id(),
                        transaction.transaction_id(),
                    );
                    if existing != Some(&transaction) {
                        return Err(failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "cancel replay is missing its ledger release transaction",
                        ));
                    }
                }
            }
            if let Some(reservation) = reservation
                .as_ref()
                .filter(|value| value.kind().is_margin_open())
            {
                let terminal = self
                    .margin_capacity
                    .journal(command.account_id())
                    .and_then(|journal| journal.entry(reservation.reservation_id()))
                    .is_some_and(|entry| !entry.is_held());
                if !terminal {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "cancel replay is missing its terminal margin-capacity entry",
                    ));
                }
            }
            if let Some(reservation) = reservation
                .as_ref()
                .filter(|value| value.kind().is_short_open())
            {
                let released = self
                    .stock_borrow_pools()
                    .values()
                    .find(|pool| pool.instrument_id() == reservation.instrument_id())
                    .is_some_and(|pool| pool.has_released_request(reservation.reservation_id()));
                if !released {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "cancel replay is missing its borrow reservation release",
                    ));
                }
            }
            return OrderResultV1::new(OrderCommandStatus::Replayed, Some(order), None, None)
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error));
        }
        if order.status().is_terminal() {
            return OrderResultV1::new(OrderCommandStatus::Replayed, Some(order), None, None)
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error));
        }
        if command.tick() != market.ledger_tick() {
            return Ok(OrderResultV1::rejected(OrderReasonCode::StaleVersion));
        }
        let reservation = self.reservation_for_order(&order);
        let mut candidate = self.accounts.orders().clone();
        let result = candidate
            .cancel(command)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        if result.status() == OrderCommandStatus::Rejected {
            return Ok(result);
        }
        if !matches!(
            result.status(),
            OrderCommandStatus::Cancelled | OrderCommandStatus::Expired
        ) {
            return Ok(result);
        }
        let release = reservation.as_ref().filter(|value| {
            matches!(
                value.kind(),
                ReservationKind::OpenCashBuy
                    | ReservationKind::OpenMarginLong
                    | ReservationKind::OpenShort
                    | ReservationKind::CloseShort
            ) && value.state() == ReservationState::Held
        });
        if let Some(reservation) = release {
            let mut margin_candidate = self.margin_capacity.clone();
            if reservation.kind().is_margin_open() {
                let settle = SettleCommandV1::new(
                    reservation.reservation_id().to_owned(),
                    Money::zero(),
                    i64::try_from(command.tick()).map_err(|_| {
                        failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long")
                    })?,
                    command.idempotency_key().to_owned(),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
                margin_candidate
                    .settle(command.account_id(), &settle)
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            }
            let mut borrow_candidate = self.stock_borrow_pools.clone();
            if reservation.kind().is_short_open() {
                let pool_id = borrow_candidate
                    .values()
                    .find(|pool| pool.instrument_id() == reservation.instrument_id())
                    .map(|pool| pool.pool_id().to_owned())
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "short cancel borrow pool is missing",
                        )
                    })?;
                borrow_candidate
                    .get_mut(&pool_id)
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::RecoveryRequired,
                            "short cancel borrow pool is unavailable",
                        )
                    })?
                    .release(
                        command.idempotency_key().to_owned(),
                        reservation.reservation_id().to_owned(),
                    )
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            }
            let release_amount = reservation
                .total_cash_reservation()
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            let reservation_already_released =
                fill_policy_uses_shared_remainder_reservation(order.fill_policy())
                    && self
                        .accounts
                        .orders()
                        .snapshot()
                        .fills()
                        .iter()
                        .any(|fill| fill.command().order_id() == order.order_id());
            if release_amount.minor_units() == 0 || reservation_already_released {
                *self.accounts.orders_mut() = candidate;
                self.margin_capacity = margin_candidate;
                self.stock_borrow_pools = borrow_candidate;
                return Ok(result);
            }
            let transaction = release_transaction(command, reservation)?;
            let request = AtomicTransactionRequest::new(
                transaction,
                self.generation_id,
                self.accounts.ledger().current_version(command.account_id()),
            );
            let publication = self.accounts.publish_order_owner_atomically(
                request,
                self.generation_id,
                candidate,
            );
            match publication.status() {
                AtomicPublicationStatus::Committed => {
                    self.margin_capacity = margin_candidate;
                    self.stock_borrow_pools = borrow_candidate;
                }
                AtomicPublicationStatus::Rejected => {
                    return Err(failure(
                        LiveRuntimeErrorCode::LedgerRejected,
                        publication.error().map_or_else(
                            || "ledger rejected release".to_owned(),
                            ToString::to_string,
                        ),
                    ));
                }
                AtomicPublicationStatus::RecoveryRequired => {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        publication
                            .recovery_evidence()
                            .unwrap_or("atomic cancel publication rollback failed"),
                    ));
                }
                AtomicPublicationStatus::Replayed => {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "ledger release replayed before the order owner was published",
                    ));
                }
            }
        } else {
            *self.accounts.orders_mut() = candidate;
        }
        Ok(result)
    }
    /// 在当前 committed 市场位置执行一个执行 tick 的全部账户动作，并返回成交和过期身份。
    pub(crate) fn execute_market_tick(
        &mut self,
        market: &mut crate::LiveMarketStateV1,
    ) -> Result<(Vec<String>, Vec<String>), LiveRuntimeError> {
        self.normalize_legacy_borrow_pool_rates()?;
        self.reconcile_liquidation_lifecycle(market.view())?;
        let mut expired_order_ids = self.process_advanced_scheduler_tick(market.view())?;
        let fill_ids = sorted_evidence_ids(self.execute_eligible_orders(market)?);
        self.record_liquidation_plan_fills(market.view())?;
        self.settle_insolvent_margin_loans(market.view())?;
        self.observe_risk_confirmations(market.view())?;
        expired_order_ids.extend(self.submit_confirmed_liquidation_batches(market.view())?);
        self.validate_state_with_market(market.view())?;
        Ok((fill_ids, sorted_unique_evidence_ids(expired_order_ids)))
    }
    /// 执行日终订单过期、借券和债务日终。
    pub(crate) fn execute_day_end(
        &mut self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<Vec<String>, LiveRuntimeError> {
        self.normalize_legacy_borrow_pool_rates()?;
        let mut expired = self.expire_day_orders(market)?;
        self.settle_borrow_day_end(market)?;
        self.settle_insolvent_margin_loans(market)?;
        expired.extend(self.process_advanced_scheduler_day_boundary(market)?);
        Ok(sorted_unique_evidence_ids(expired))
    }
    /// 进入新 tick 后，把唯一市场报价观测到派生熔断风险状态。
    pub(crate) fn observe_committed_market_quotes(
        &mut self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let tick = i64::try_from(market.ledger_tick())
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        // 新上市公司在下一交易日才出现市场 lane；熔断器和借券池必须与报价集合同步补齐，
        // 否则后续订单预览会因缺少风险所有者而拒绝。已有状态保持原样，不重置历史。
        let quotes: BTreeMap<String, sxb_market::LiquiditySnapshot> = market
            .clock()
            .lanes()
            .markets()
            .iter()
            .map(|(instrument_id, state)| (instrument_id.clone(), state.snapshot().clone()))
            .collect();
        let existing_states = std::mem::take(&mut self.circuit_breaker_states);
        self.circuit_breaker_states = restore_circuit_breaker_states(
            &quotes,
            existing_states,
            market.ledger_tick(),
            market.day_id(),
        )?;
        let borrow_policy = StockBorrowPoolPolicyV1::current_default().map_err(|error| {
            child(
                LiveRuntimeErrorCode::InvalidConfig,
                format!("stock borrow policy is invalid: {error}"),
            )
        })?;
        for (instrument_id, quote) in &quotes {
            if !is_equity_instrument(instrument_id)
                || self
                    .stock_borrow_pools
                    .values()
                    .any(|pool| pool.instrument_id() == instrument_id)
            {
                continue;
            }
            let pool_id = stock_borrow_pool_id(instrument_id);
            let pool = borrow_policy
                .pool_for(
                    pool_id.clone(),
                    instrument_id.clone(),
                    quote.base_volume_at_open(),
                )
                .map_err(|error| {
                    child(
                        LiveRuntimeErrorCode::InvalidMarketState,
                        format!("new instrument stock borrow pool is invalid: {error}"),
                    )
                })?;
            self.stock_borrow_pools.insert(pool_id, pool);
        }
        for (instrument_id, lane) in market.clock().lanes().markets() {
            let quote = lane.snapshot();
            let state = self
                .circuit_breaker_states
                .get_mut(instrument_id)
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::InvalidMarketState,
                        format!("circuit breaker state for {instrument_id} is missing"),
                    )
                })?;
            if state.last_tick().is_none_or(|last| last < tick) {
                state
                    .observe_market_quote(
                        tick,
                        market.day_id(),
                        quote.clean_mark(),
                        quote.bid(),
                        quote.ask(),
                    )
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
            }
        }
        Ok(())
    }
    pub(super) fn process_advanced_scheduler_tick(
        &mut self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<Vec<String>, LiveRuntimeError> {
        let active_streams = self.advanced_order_streams();
        if active_streams.is_empty() {
            return Ok(Vec::new());
        }
        let all_streams = self.all_market_streams(market);
        let total_streams = u64::try_from(all_streams.len()).map_err(|_| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "advanced scheduler stream count exceeds u64",
            )
        })?;
        if total_streams == 0 {
            return Err(failure(
                LiveRuntimeErrorCode::SnapshotMismatch,
                "advanced scheduler has an order but no market stream",
            ));
        }
        let stream_ordinals = all_streams
            .iter()
            .enumerate()
            .map(|(index, (account_id, instrument_id))| {
                let ordinal_index = index.checked_add(1).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "advanced scheduler stream ordinal overflow",
                    )
                })?;
                let ordinal = u64::try_from(ordinal_index).map_err(|_| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "advanced scheduler stream ordinal exceeds u64",
                    )
                })?;
                Ok(((account_id.clone(), instrument_id.clone()), ordinal))
            })
            .collect::<Result<BTreeMap<_, _>, _>>()?;
        let mut observations = Vec::with_capacity(active_streams.len());
        let execution_tick = market.execution_tick()?;
        for (account_id, instrument_id) in active_streams {
            let ordinal = stream_ordinals
                .get(&(account_id.clone(), instrument_id.clone()))
                .copied()
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::SnapshotMismatch,
                        "advanced order stream is outside the runtime registry",
                    )
                })?;
            let sequence = execution_tick
                .checked_mul(total_streams)
                .and_then(|base| base.checked_add(ordinal))
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "advanced scheduler observation sequence overflow",
                    )
                })?;
            let quote = market
                .quote(&instrument_id)
                .ok_or_else(|| failure(LiveRuntimeErrorCode::UnknownInstrument, &instrument_id))?;
            let (observation_high, observation_low) =
                match market.price_path_instrument(&instrument_id) {
                    Some(entry) => (
                        entry.state().high().max(quote.ask()),
                        entry.state().low().min(quote.bid()),
                    ),
                    None => (
                        quote.clean_mark().max(quote.ask()),
                        quote.clean_mark().min(quote.bid()),
                    ),
                };
            let observation = MarketObservationV1::new_with_calendar_moment(
                execution_tick,
                market.ledger_tick(),
                quote.bid(),
                quote.ask(),
                observation_high,
                observation_low,
                quote.snapshot_hash().to_owned(),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?;
            observations.push(
                ScheduledMarketObservationV1::new(
                    account_id,
                    instrument_id,
                    sequence,
                    market.day_id(),
                    market.ledger_tick(),
                    observation,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?,
            );
        }
        let idempotency_key = stable_token(
            "live-advanced-tick",
            &[
                &self.generation_id.to_string(),
                &market.day_id().to_string(),
                &execution_tick.to_string(),
            ],
        );
        let command =
            AdvancedSchedulerTickCommandV1::new(self.generation_id, idempotency_key, observations)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let result = AdvancedOrderSchedulerV1::new()
            .process_tick(self.accounts.orders_mut(), &command)
            .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
        match result.status() {
            OrderCommandStatus::Accepted | OrderCommandStatus::Replayed => {}
            OrderCommandStatus::Rejected => {
                return Err(failure(
                    LiveRuntimeErrorCode::OrderRejected,
                    format!(
                        "advanced scheduler tick rejected: {:?}",
                        result.reason_code()
                    ),
                ));
            }
            status => {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    format!("unexpected advanced scheduler tick status: {status:?}"),
                ));
            }
        }
        Ok(result
            .expired_orders()
            .iter()
            .map(|order| order.order_id().to_owned())
            .collect())
    }
    pub(super) fn process_advanced_scheduler_day_boundary(
        &mut self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<Vec<String>, LiveRuntimeError> {
        let accounts = self
            .advanced_order_streams()
            .into_iter()
            .map(|(account_id, _)| account_id)
            .collect::<BTreeSet<_>>();
        let mut expired_order_ids = Vec::new();
        for account_id in accounts {
            let idempotency_key = stable_token(
                "live-advanced-boundary",
                &[
                    &self.generation_id.to_string(),
                    &account_id,
                    &market.day_id().to_string(),
                    &market.ledger_tick().to_string(),
                ],
            );
            let command = AdvancedSchedulerDayBoundaryCommandV1::new(
                account_id,
                self.generation_id,
                market.day_id(),
                market.ledger_tick(),
                idempotency_key,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let result = AdvancedOrderSchedulerV1::new()
                .process_day_boundary(self.accounts.orders_mut(), &command)
                .map_err(|error| child(LiveRuntimeErrorCode::RecoveryRequired, error))?;
            match result.status() {
                OrderCommandStatus::Accepted
                | OrderCommandStatus::Expired
                | OrderCommandStatus::Replayed => {}
                OrderCommandStatus::Rejected => {
                    return Err(failure(
                        LiveRuntimeErrorCode::OrderRejected,
                        format!(
                            "advanced scheduler day boundary rejected: {:?}",
                            result.reason_code()
                        ),
                    ));
                }
                status => {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        format!("unexpected advanced day-boundary status: {status:?}"),
                    ));
                }
            }
            expired_order_ids.extend(
                result
                    .expired_orders()
                    .iter()
                    .map(|order| order.order_id().to_owned()),
            );
        }
        Ok(expired_order_ids)
    }
    pub(super) fn all_market_streams(
        &self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Vec<(String, String)> {
        let mut streams = Vec::with_capacity(
            self.account_ids
                .len()
                .saturating_mul(market.clock().lanes().markets().len()),
        );
        for account_id in &self.account_ids {
            for instrument_id in market.clock().lanes().markets().keys() {
                streams.push((account_id.clone(), instrument_id.clone()));
            }
        }
        streams
    }
    pub(super) fn advanced_order_streams(&self) -> Vec<(String, String)> {
        self.accounts
            .orders()
            .snapshot()
            .orders()
            .iter()
            .filter(|order| {
                order.advanced_terms().is_some()
                    || (order.order_type() == OrderType::BasicStop
                        && order.status() == OrderStatus::PendingTrigger)
            })
            .map(|order| {
                (
                    order.account_id().to_owned(),
                    order.instrument_id().to_owned(),
                )
            })
            .collect::<BTreeSet<_>>()
            .into_iter()
            .collect()
    }
    pub(super) fn plan_submission(
        &self,
        command: &OrderSubmissionCommandV1,
        enforce_capacity: bool,
        intent: ReservationIntentV1,
        enforce_circuit_breaker: bool,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<SubmissionPlanV1, LiveRuntimeError> {
        if command.generation_id() != self.generation_id {
            return Err(failure(
                LiveRuntimeErrorCode::GenerationMismatch,
                "submission generation differs from the live runtime",
            ));
        }
        if intent != ReservationIntentV1::MarginLong
            && command.margin_leverage() != MarginLeverageV1::defaults()
        {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "non-margin orders must use the default leverage marker",
            ));
        }
        if !matches!(
            command.order_type(),
            OrderType::Market | OrderType::Limit | OrderType::BasicStop
        ) {
            return Err(failure(
                LiveRuntimeErrorCode::UnsupportedOrderType,
                "live runtime accepts MARKET, LIMIT and advanced BASIC_STOP only",
            ));
        }
        self.require_account(command.account_id())?;
        let quote = market.quote(command.instrument_id()).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::UnknownInstrument,
                command.instrument_id(),
            )
        })?;
        let circuit_access =
            self.current_circuit_breaker_access(command.instrument_id(), market)?;
        let opens_new_risk = match intent {
            ReservationIntentV1::Cash => command.side() == OrderSide::Buy,
            ReservationIntentV1::MarginLong | ReservationIntentV1::Short => true,
            ReservationIntentV1::CloseShort => false,
        };
        if enforce_circuit_breaker && opens_new_risk {
            let allowed = match command.order_type() {
                OrderType::Market | OrderType::BasicStop => circuit_access.allow_market_open,
                OrderType::Limit => circuit_access.allow_limit_open,
            };
            if !allowed {
                return Err(failure(
                    LiveRuntimeErrorCode::CircuitBreakerBlocked,
                    format!(
                        "circuit breaker does not allow {} new risk on {}",
                        command.order_type().persisted_name(),
                        command.instrument_id()
                    ),
                ));
            }
            let risk = self.stock_risk_result(command.account_id(), market)?;
            match risk {
                StockRiskResultV1::Available(snapshot) if !snapshot.can_open_risk() => {
                    return Err(failure(
                        LiveRuntimeErrorCode::CircuitBreakerBlocked,
                        "stock risk state blocks new risk",
                    ));
                }
                StockRiskResultV1::Available(_) => {}
                StockRiskResultV1::Unavailable(reason) => {
                    return Err(failure(
                        LiveRuntimeErrorCode::RiskUnavailable,
                        reason.as_str(),
                    ));
                }
            }
        } else if enforce_circuit_breaker && !circuit_access.allow_risk_reduction {
            return Err(failure(
                LiveRuntimeErrorCode::CircuitBreakerBlocked,
                "circuit breaker does not allow risk reduction",
            ));
        }
        let reference_price = match command.order_type() {
            OrderType::Market => quote_side_price(quote, command.side()),
            OrderType::Limit => command.limit_price().ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "LIMIT order is missing its limit price",
                )
            })?,
            OrderType::BasicStop => command.trigger_price().ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InvalidCommand,
                    "BASIC_STOP is missing its trigger price",
                )
            })?,
        };
        let fill_preview = market.preview_order_fill(
            command.instrument_id(),
            command.side(),
            command.requested_quantity(),
        )?;
        let estimated_impact_bps = fill_preview.execution_impact_bps();
        let expected_fill_price = fill_preview.expected_fill_price();
        let limit_satisfied = match command.order_type() {
            OrderType::Market => true,
            OrderType::Limit => match (command.side(), command.limit_price()) {
                (OrderSide::Buy, Some(limit)) => expected_fill_price <= limit,
                (OrderSide::Sell, Some(limit)) => expected_fill_price >= limit,
                _ => false,
            },
            OrderType::BasicStop => false,
        };
        let estimated_fill_notional =
            checked_notional(expected_fill_price, command.requested_quantity())?;
        let estimated_fee = self
            .reservation_policy
            .fee_for(estimated_fill_notional)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let existing = self
            .accounts
            .orders()
            .submission(command.account_id(), command.idempotency_key())
            .cloned();
        // live runtime 的订单、预占和账本统一使用全局单调 tick；ABI 在入口完成 local→global 转换。
        if existing.is_none() && command.created_moment() != market.ledger_tick() {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "new submission is not fenced to the current live tick",
            ));
        }
        let enforce_new_capacity = enforce_capacity && existing.is_none();
        let new_submission = existing.is_none();
        let (order_id, reservation, reserved_cash) = if let Some(evidence) = existing {
            if evidence.command() != command {
                return Err(failure(
                    LiveRuntimeErrorCode::IdempotencyConflict,
                    "submission idempotency key was reused with another command",
                ));
            }
            let order = self
                .accounts
                .orders()
                .order(evidence.account_id(), evidence.order_id())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "submission evidence exists without its order",
                    )
                })?;
            let reservation = self.reservation_for_order(order).ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "submitted order exists without its reservation",
                )
            })?;
            let reserved_cash = if matches!(
                reservation.kind(),
                ReservationKind::OpenCashBuy | ReservationKind::CloseShort
            ) {
                reservation
                    .total_cash_reservation()
                    .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?
            } else {
                Money::zero()
            };
            (order.order_id().to_owned(), reservation, reserved_cash)
        } else {
            let order_number = self
                .accounts
                .orders()
                .snapshot()
                .next_order_numbers()
                .get(command.account_id())
                .copied()
                .unwrap_or(1);
            let order_id = format!("ord-{}-{order_number}", command.account_id());
            let reservation_id = format!("res-{order_id}");
            let (reservation, reserved_cash) = match command.side() {
                OrderSide::Buy => {
                    let reserve_price = buffered_buy_price(
                        reference_price,
                        self.reservation_policy.price_buffer_bps(),
                    )?;
                    let principal = checked_notional(reserve_price, command.requested_quantity())?;
                    let fee_buffer = self
                        .reservation_policy
                        .fee_for(principal)
                        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
                    let impact_bps = market.project_execution_impact(
                        command.instrument_id(),
                        command.side(),
                        command.requested_quantity(),
                    )?;
                    let impact_buffer = match command.side() {
                        OrderSide::Buy => buy_impact_buffer(
                            reserve_price,
                            command.requested_quantity(),
                            impact_bps,
                        )?,
                        OrderSide::Sell => {
                            apply_bps_ceiling(principal, impact_bps, "impact reservation")?
                        }
                    };
                    let (kind, margin_amount, total, leverage) = match intent {
                        ReservationIntentV1::Cash => (
                            ReservationKind::OpenCashBuy,
                            principal,
                            money_add(money_add(principal, fee_buffer)?, impact_buffer)?,
                            MarginLeverageV1::cash(),
                        ),
                        ReservationIntentV1::MarginLong => {
                            let leverage = command.margin_leverage();
                            (
                                ReservationKind::OpenMarginLong,
                                self.margin_long_initial_margin(
                                    money_add(principal, impact_buffer)?,
                                    leverage,
                                )?,
                                money_add(fee_buffer, impact_buffer)?,
                                leverage,
                            )
                        }
                        ReservationIntentV1::Short => {
                            return Err(failure(
                                LiveRuntimeErrorCode::UnsupportedOrderType,
                                "short intent cannot submit BUY",
                            ));
                        }
                        ReservationIntentV1::CloseShort => {
                            let available = self.available_short_quantity(
                                command.account_id(),
                                command.instrument_id(),
                                None,
                                command.fill_policy() != OrderFillPolicy::RemainingActive,
                            )?;
                            if enforce_new_capacity
                                && command.requested_quantity().units() > available
                            {
                                return Err(failure(
                                    LiveRuntimeErrorCode::InsufficientPosition,
                                    format!(
                                        "requested {} exceeds available short quantity {}",
                                        command.requested_quantity().units(),
                                        available
                                    ),
                                ));
                            }
                            let total =
                                money_add(money_add(principal, fee_buffer)?, impact_buffer)?;
                            let free_cash = self.cash_balance(command.account_id())?;
                            if enforce_new_capacity && total > free_cash {
                                return Err(failure(
                                    LiveRuntimeErrorCode::InsufficientCash,
                                    format!(
                                        "short-cover reservation {} exceeds free cash {}",
                                        total.minor_units(),
                                        free_cash.minor_units()
                                    ),
                                ));
                            }
                            (
                                ReservationKind::CloseShort,
                                principal,
                                total,
                                MarginLeverageV1::cash(),
                            )
                        }
                    };
                    let free_cash = self.cash_balance(command.account_id())?;
                    if enforce_new_capacity && total > free_cash {
                        return Err(failure(
                            LiveRuntimeErrorCode::InsufficientCash,
                            format!(
                                "reservation {} exceeds free cash {}",
                                total.minor_units(),
                                free_cash.minor_units()
                            ),
                        ));
                    }
                    if enforce_new_capacity && kind == ReservationKind::OpenCashBuy {
                        // 保证金仓位存在时，cashFree 中的质押现金不能被现金买单再次使用。
                        // 可用保证金已扣除持仓初始保证金、在途保证金容量和订单现金预占；
                        // 现金买单会等额消耗现金并增加同额初始保证金，因此必须同时满足可用保证金上限。
                        let risk = self.stock_risk_result(command.account_id(), market)?;
                        let StockRiskResultV1::Available(snapshot) = risk else {
                            return Err(failure(
                                LiveRuntimeErrorCode::RiskUnavailable,
                                "cash buy requires available risk capacity",
                            ));
                        };
                        if !snapshot.can_open_risk() || snapshot.available_margin() < total {
                            return Err(failure(
                                LiveRuntimeErrorCode::InsufficientCash,
                                format!(
                                    "cash buy reservation {} exceeds spendable margin {}",
                                    total.minor_units(),
                                    snapshot.available_margin().minor_units()
                                ),
                            ));
                        }
                    }
                    (
                        ReservationV1::new_with_leverage(
                            reservation_id,
                            command.account_id().to_owned(),
                            self.generation_id,
                            order_id.clone(),
                            command.instrument_id().to_owned(),
                            kind,
                            command.requested_quantity(),
                            reserve_price,
                            margin_amount,
                            fee_buffer,
                            impact_buffer,
                            Money::zero(),
                            leverage,
                            self.reservation_policy.policy_id().to_owned(),
                            self.reservation_policy.policy_hash().to_owned(),
                            1,
                            command.created_moment(),
                            ReservationState::Held,
                        )
                        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?,
                        total,
                    )
                }
                OrderSide::Sell => match intent {
                    ReservationIntentV1::Short => {
                        let pool = self
                            .stock_borrow_pools()
                            .values()
                            .find(|pool| pool.instrument_id() == command.instrument_id())
                            .ok_or_else(|| {
                                failure(
                                    LiveRuntimeErrorCode::InsufficientBorrow,
                                    "short submission requires a borrow pool",
                                )
                            })?;
                        if enforce_new_capacity
                            && command.requested_quantity().units()
                                > pool.unencumbered_quantity().units()
                        {
                            return Err(failure(
                                LiveRuntimeErrorCode::InsufficientBorrow,
                                format!(
                                    "requested {} exceeds unencumbered borrow {}",
                                    command.requested_quantity().units(),
                                    pool.unencumbered_quantity().units()
                                ),
                            ));
                        }
                        let gross =
                            checked_notional(expected_fill_price, command.requested_quantity())?;
                        let margin_amount =
                            self.margin_long_initial_margin(gross, MarginLeverageV1::defaults())?;
                        let fee_buffer = self
                            .reservation_policy
                            .fee_for(gross)
                            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
                        let impact_buffer = apply_bps_ceiling(
                            gross,
                            market.project_execution_impact(
                                command.instrument_id(),
                                command.side(),
                                command.requested_quantity(),
                            )?,
                            "short impact reservation",
                        )?;
                        let total_cash = money_add(fee_buffer, impact_buffer)?;
                        let free_cash = self.cash_balance(command.account_id())?;
                        if enforce_new_capacity && total_cash > free_cash {
                            return Err(failure(
                                LiveRuntimeErrorCode::InsufficientCash,
                                format!(
                                    "short fee reservation {} exceeds free cash {}",
                                    total_cash.minor_units(),
                                    free_cash.minor_units()
                                ),
                            ));
                        }
                        let risk = self.stock_risk_result(command.account_id(), market)?;
                        let StockRiskResultV1::Available(risk_snapshot) = risk else {
                            return Err(failure(
                                LiveRuntimeErrorCode::RiskUnavailable,
                                "short submission requires available risk",
                            ));
                        };
                        if enforce_new_capacity
                            && (!risk_snapshot.can_open_risk()
                                || risk_snapshot.available_margin() < margin_amount)
                        {
                            return Err(failure(
                                LiveRuntimeErrorCode::RiskUnavailable,
                                "short submission exceeds available risk capacity",
                            ));
                        }
                        let risk_policy = StockRiskPolicyV1::current_retail_default()
                            .map_err(|error| child(LiveRuntimeErrorCode::InvalidConfig, error))?;
                        (
                            ReservationV1::new(
                                reservation_id,
                                command.account_id().to_owned(),
                                self.generation_id,
                                order_id.clone(),
                                command.instrument_id().to_owned(),
                                ReservationKind::OpenShort,
                                command.requested_quantity(),
                                reference_price,
                                margin_amount,
                                fee_buffer,
                                impact_buffer,
                                Money::zero(),
                                risk_policy.policy_id().to_owned(),
                                risk_policy.policy_hash().to_owned(),
                                1,
                                command.created_moment(),
                                ReservationState::Held,
                            )
                            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?,
                            total_cash,
                        )
                    }
                    ReservationIntentV1::Cash => {
                        let available = self.available_position(
                            command.account_id(),
                            command.instrument_id(),
                            None,
                        )?;
                        if enforce_new_capacity && command.requested_quantity().units() > available
                        {
                            return Err(failure(
                                LiveRuntimeErrorCode::InsufficientPosition,
                                format!(
                                    "requested {} exceeds available {}",
                                    command.requested_quantity().units(),
                                    available
                                ),
                            ));
                        }
                        (
                            ReservationV1::new(
                                reservation_id,
                                command.account_id().to_owned(),
                                self.generation_id,
                                order_id.clone(),
                                command.instrument_id().to_owned(),
                                ReservationKind::CloseLong,
                                command.requested_quantity(),
                                reference_price,
                                Money::zero(),
                                Money::zero(),
                                Money::zero(),
                                Money::zero(),
                                self.reservation_policy.policy_id().to_owned(),
                                self.reservation_policy.policy_hash().to_owned(),
                                1,
                                command.created_moment(),
                                ReservationState::Held,
                            )
                            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?,
                            Money::zero(),
                        )
                    }
                    ReservationIntentV1::MarginLong => {
                        return Err(failure(
                            LiveRuntimeErrorCode::UnsupportedOrderType,
                            "margin-long intent cannot submit SELL",
                        ));
                    }
                    ReservationIntentV1::CloseShort => {
                        return Err(failure(
                            LiveRuntimeErrorCode::UnsupportedOrderType,
                            "short-cover intent cannot submit SELL",
                        ));
                    }
                },
            };
            (order_id, reservation, reserved_cash)
        };
        if enforce_new_capacity
            && new_submission
            && reservation.kind() == ReservationKind::OpenMarginLong
        {
            let StockRiskResultV1::Available(snapshot) =
                self.stock_risk_result(command.account_id(), market)?
            else {
                return Err(failure(
                    LiveRuntimeErrorCode::RiskUnavailable,
                    "margin preview requires available risk",
                ));
            };
            let ledger_version = i64::try_from(
                self.accounts
                    .ledger()
                    .current_version(command.account_id())
                    .value(),
            )
            .map_err(|_| {
                failure(
                    LiveRuntimeErrorCode::Overflow,
                    "ledger version exceeds Java long",
                )
            })?;
            let tick = i64::try_from(market.ledger_tick())
                .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
            let cash_required = reservation
                .total_cash_reservation()
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            let combined_required = money_add(reservation.margin_capacity_amount(), cash_required)?;
            if combined_required > snapshot.available_margin() {
                return Err(failure(
                    LiveRuntimeErrorCode::InsufficientMargin,
                    format!(
                        "margin reservation {} plus cash buffer {} exceeds available margin {}",
                        reservation.margin_capacity_amount().minor_units(),
                        cash_required.minor_units(),
                        snapshot.available_margin().minor_units()
                    ),
                ));
            }
            let reserve = ReserveRequestV1::new(
                reservation.reservation_id().to_owned(),
                order_id.clone(),
                command.instrument_id().to_owned(),
                reservation.margin_capacity_amount(),
                ledger_version,
                tick,
                stable_id(
                    "margin-reserve",
                    &[command.account_id(), command.idempotency_key()],
                ),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let mut journal = self.margin_capacity.clone();
            journal
                .reserve(command.account_id(), &reserve, snapshot.as_ref())
                .map_err(|error| {
                    let code = if error.code()
                        == MarginCapacityJournalErrorCode::InsufficientAvailableMargin
                    {
                        LiveRuntimeErrorCode::InsufficientMargin
                    } else {
                        LiveRuntimeErrorCode::InvalidCommand
                    };
                    failure(code, format!("margin capacity reserve failed: {error}"))
                })?;
        }
        let margin_long = if intent == ReservationIntentV1::MarginLong {
            let StockRiskResultV1::Available(risk) =
                self.stock_risk_result(command.account_id(), market)?
            else {
                return Err(failure(
                    LiveRuntimeErrorCode::RiskUnavailable,
                    "margin-long preview requires available risk",
                ));
            };
            let leverage = command.margin_leverage();
            let max_buy_quantity = self.maximum_margin_long_buy_quantity(
                quote,
                reference_price,
                leverage,
                risk.available_margin(),
                self.cash_balance(command.account_id())?,
                market,
            )?;
            Some(MarginLongPreviewEconomicsV1 {
                leverage,
                estimated_initial_margin: reservation.margin_capacity_amount(),
                estimated_maintenance_margin: rate_amount_ppm(
                    estimated_fill_notional,
                    leverage.maintenance_margin_ppm(),
                )?,
                max_buy_quantity,
                estimated_liquidation_price: self
                    .estimated_margin_long_liquidation_price(expected_fill_price, leverage)?,
            })
        } else {
            None
        };
        Ok(SubmissionPlanV1 {
            order_id: order_id.clone(),
            reservation,
            preview: LiveOrderPreviewV1 {
                order_id,
                account_id: command.account_id().to_owned(),
                instrument_id: command.instrument_id().to_owned(),
                generation_id: self.generation_id,
                day_id: market.day_id(),
                tick: market.ledger_tick(),
                side: command.side(),
                order_type: command.order_type(),
                requested_quantity: command.requested_quantity(),
                limit_price: command.limit_price(),
                reference_price,
                expected_fill_price,
                estimated_notional: estimated_fill_notional,
                estimated_fee,
                reserved_cash,
                limit_satisfied,
                bid_price: fill_preview.bid_price(),
                ask_price: fill_preview.ask_price(),
                estimated_impact_bps,
                worst_fill_price: fill_preview.worst_fill_price(),
                margin_long,
            },
        })
    }
    pub(super) fn verify_submission_replay(
        &self,
        command: &OrderSubmissionCommandV1,
        order: &OrderV2,
        reservation: &ReservationV1,
    ) -> Result<(), LiveRuntimeError> {
        if order.reservation_id() != Some(reservation.reservation_id()) {
            return Err(failure(
                LiveRuntimeErrorCode::RecoveryRequired,
                "submission replay reservation identity differs",
            ));
        }
        if command.side() == OrderSide::Buy {
            let reserved_cash = reservation
                .total_cash_reservation()
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            if reserved_cash.minor_units() != 0 {
                let transaction = reservation_transaction(command, reservation)?;
                let existing = self
                    .accounts
                    .ledger()
                    .find_committed_transaction(command.account_id(), transaction.transaction_id());
                if existing != Some(&transaction) {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "submission replay is missing its ledger reservation",
                    ));
                }
            }
            if reservation.kind() == ReservationKind::OpenMarginLong {
                let entry = self
                    .margin_capacity
                    .journal(command.account_id())
                    .and_then(|journal| journal.entry(reservation.reservation_id()));
                if !entry.is_some_and(|entry| {
                    entry.is_held()
                        && entry.amount() == reservation.margin_capacity_amount()
                        && entry.order_id() == order.order_id()
                }) {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "submission replay is missing its margin capacity reservation",
                    ));
                }
            }
            if reserved_cash.minor_units() == 0
                && reservation.kind() != ReservationKind::OpenMarginLong
            {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "cash-buy reservation replay has zero reserved cash",
                ));
            }
        } else if reservation.kind().is_short_open() {
            let reserved_cash = reservation
                .total_cash_reservation()
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            if reserved_cash.minor_units() > 0 {
                let transaction = reservation_transaction(command, reservation)?;
                let existing = self
                    .accounts
                    .ledger()
                    .find_committed_transaction(command.account_id(), transaction.transaction_id());
                if existing != Some(&transaction) {
                    return Err(failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "short submission replay is missing its fee reservation",
                    ));
                }
            }
            let entry = self
                .margin_capacity
                .journal(command.account_id())
                .and_then(|journal| journal.entry(reservation.reservation_id()));
            let margin_ok = if reservation.state() == ReservationState::Held {
                entry.is_some_and(|entry| {
                    entry.is_held()
                        && entry.amount() == reservation.margin_capacity_amount()
                        && entry.order_id() == order.order_id()
                })
            } else {
                entry.is_some_and(|entry| !entry.is_held() && entry.order_id() == order.order_id())
            };
            if !margin_ok {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "short submission replay is missing its margin reservation",
                ));
            }
            let pool = self
                .stock_borrow_pools()
                .values()
                .find(|pool| pool.instrument_id() == command.instrument_id())
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::RecoveryRequired,
                        "short submission replay is missing its borrow pool",
                    )
                })?;
            let borrow_ok = if reservation.state() == ReservationState::Held {
                pool.active_reservation_quantity(reservation.reservation_id())
                    == Some(order.remaining_quantity())
            } else {
                true
            };
            if !borrow_ok {
                return Err(failure(
                    LiveRuntimeErrorCode::RecoveryRequired,
                    "short submission replay is missing its borrow reservation",
                ));
            }
        }
        Ok(())
    }
    pub(super) fn execute_eligible_orders(
        &mut self,
        market: &mut crate::LiveMarketStateV1,
    ) -> Result<Vec<String>, LiveRuntimeError> {
        let mut orders: Vec<(String, String)> = self
            .accounts
            .orders()
            .snapshot()
            .orders()
            .iter()
            .filter(|order| {
                matches!(
                    order.status(),
                    OrderStatus::Active | OrderStatus::PartiallyFilled
                )
            })
            .filter(|order| {
                matches!(
                    order.order_type(),
                    OrderType::Market | OrderType::Limit | OrderType::BasicStop
                )
            })
            .map(|order| (order.account_id().to_owned(), order.order_id().to_owned()))
            .collect();
        orders.sort();
        let mut fill_ids = Vec::new();
        for (account_id, order_id) in orders {
            let Some(order) = self
                .accounts
                .orders()
                .order(&account_id, &order_id)
                .cloned()
            else {
                continue;
            };
            if !matches!(
                order.status(),
                OrderStatus::Active | OrderStatus::PartiallyFilled
            ) {
                continue;
            }
            if let Some(fill_id) = self.try_fill_order(&order, market)? {
                fill_ids.push(fill_id);
            }
        }
        Ok(fill_ids)
    }
    /// 成交现金流不足时取消剩余订单，避免把单笔订单的资金问题升级成市场时钟失败关闭。
    ///
    /// 幂等键只由账户和订单身份生成，重放同一订单不会追加第二个撤单事件。
    /// 首笔成交前取消会通过 `cancel_inner` 退回账本现金预占；共享余量预占在首笔成交时
    /// 已经结算并释放，此时取消只关闭剩余订单并释放其保证金/借券，不会重复退款。
    fn cancel_order_for_insufficient_cash(
        &mut self,
        order: &OrderV2,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let idempotency_key = stable_token(
            "live-fill-cash-shortfall",
            &[order.account_id(), order.order_id()],
        );
        let command = OrderCancelCommandV1::new(
            order.account_id().to_owned(),
            order.order_id().to_owned(),
            order.version(),
            OrderStatus::Cancelled,
            OrderReasonCode::InsufficientCash,
            market.ledger_tick(),
            self.generation_id,
            idempotency_key,
            0,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let result = self.cancel_inner(&command, market)?;
        if result.status() != OrderCommandStatus::Cancelled {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "cash-shortfall cancellation was not accepted",
            ));
        }
        Ok(())
    }

    /// 成交时实际保证金需求超过该订单冻结容量，且缩减后连一手都无法覆盖时明确撤单。
    ///
    /// <p>撤单沿用现有 `cancel_inner` 事务路径，同时释放活动预占、剩余保证金容量和空头借券
    /// 预占；幂等键只依赖订单身份，重放不会产生第二条撤单事件或重复释放。
    fn cancel_order_for_insufficient_margin(
        &mut self,
        order: &OrderV2,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<(), LiveRuntimeError> {
        let idempotency_key = stable_token(
            "live-fill-margin-shortfall",
            &[order.account_id(), order.order_id()],
        );
        let command = OrderCancelCommandV1::new(
            order.account_id().to_owned(),
            order.order_id().to_owned(),
            order.version(),
            OrderStatus::Cancelled,
            OrderReasonCode::InsufficientMargin,
            market.ledger_tick(),
            self.generation_id,
            idempotency_key,
            0,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let result = self.cancel_inner(&command, market)?;
        if result.status() != OrderCommandStatus::Cancelled {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidCommand,
                "margin-shortfall cancellation was not accepted",
            ));
        }
        Ok(())
    }

    pub(super) fn try_fill_order(
        &mut self,
        order: &OrderV2,
        market: &mut crate::LiveMarketStateV1,
    ) -> Result<Option<String>, LiveRuntimeError> {
        let auto_batch = order.fill_policy() == OrderFillPolicy::RemainingActive;
        let quote = market
            .view()
            .quote(order.instrument_id())
            .cloned()
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::UnknownInstrument,
                    order.instrument_id(),
                )
            })?;
        let reservation = self.reservation_for_order(order);
        let opens_new_risk = reservation.as_ref().is_some_and(|reservation| {
            matches!(
                reservation.kind(),
                ReservationKind::OpenCashBuy
                    | ReservationKind::OpenMarginLong
                    | ReservationKind::OpenShort
            )
        });
        if opens_new_risk
            && self
                .risk_confirmation_states
                .get(order.account_id())
                .is_some_and(LiquidationConfirmationStateV1::is_confirmed)
        {
            return Ok(None);
        }
        let mut opening_available_margin = None;
        if opens_new_risk {
            let risk = self.stock_risk_result(order.account_id(), market.view())?;
            match risk {
                StockRiskResultV1::Available(snapshot) if snapshot.can_open_risk() => {
                    opening_available_margin = Some(snapshot.available_margin());
                }
                StockRiskResultV1::Available(_) | StockRiskResultV1::Unavailable(_) => {
                    return Ok(None);
                }
            }
        }
        if self.is_liquidation_order(order)
            && !self.risk_price_valid_for_account(order.account_id(), market.view())?
        {
            return Ok(None);
        }
        if opens_new_risk {
            let access =
                self.current_circuit_breaker_access(order.instrument_id(), market.view())?;
            let allowed = match order.order_type() {
                OrderType::Market | OrderType::BasicStop => access.allow_market_open,
                OrderType::Limit => access.allow_limit_open,
            };
            if !allowed {
                return Ok(None);
            }
        }
        if self
            .reservation_for_order(order)
            .is_some_and(|reservation| reservation.kind().is_short_open())
        {
            let mut candidate = self.clone();
            let result = candidate.try_fill_short_open(order, market)?;
            *self = candidate;
            return Ok(result);
        }
        if self
            .reservation_for_order(order)
            .is_some_and(|reservation| reservation.kind().is_short_close())
        {
            let mut candidate = self.clone();
            let result = candidate.try_fill_short_cover(order, market)?;
            *self = candidate;
            return Ok(result);
        }
        if !matches!(
            order.order_type(),
            OrderType::Market | OrderType::Limit | OrderType::BasicStop
        ) {
            return Ok(None);
        }
        if order.order_type() == OrderType::Limit {
            match (order.side(), order.limit_price()) {
                (OrderSide::Buy, Some(limit)) if quote.ask() <= limit => {}
                (OrderSide::Sell, Some(limit)) if quote.bid() >= limit => {}
                _ => return Ok(None),
            }
        }
        let tick_consumed = market.view().tick_consumed(order.instrument_id())?;
        let day_consumed = market.view().day_consumed(order.instrument_id())?;
        let tick_remaining = quantity_remaining(
            quote.tick_budget().units(),
            tick_consumed,
            "tick liquidity budget",
        )?;
        let day_remaining = quantity_remaining(
            quote.daily_player_budget().units(),
            day_consumed,
            "day liquidity budget",
        )?;
        let mut requested_quantity = order.remaining_quantity().units();
        if order.side() == OrderSide::Sell {
            requested_quantity = requested_quantity.min(self.available_position(
                order.account_id(),
                order.instrument_id(),
                Some(order.order_id()),
            )?);
        }
        let mut quantity = if auto_batch {
            market.view().auto_batch_quantity(
                order.instrument_id(),
                order.side(),
                requested_quantity,
                tick_remaining,
                day_remaining,
                quote.lot_size_units().units(),
                (order.order_type() == OrderType::Limit)
                    .then(|| order.limit_price())
                    .flatten(),
            )?
        } else {
            requested_quantity.min(tick_remaining).min(day_remaining)
        };
        quantity = align_down(quantity, quote.lot_size_units().units())?;
        if quantity <= 0 {
            return Ok(None);
        }
        let global_sequence = self.accounts.orders().snapshot().next_global_sequence();
        let fill_id = format!("fill-{global_sequence}");
        let reservation = self.reservation_for_order(order).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::OrderRejected,
                "active order is missing its reservation",
            )
        })?;
        let has_prior_fill = self
            .accounts
            .orders()
            .snapshot()
            .fills()
            .iter()
            .any(|fill| fill.command().order_id() == order.order_id());
        let release_cash_reservation = !has_prior_fill;
        let mut quantity_value = Quantity::from_units(quantity)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let mut impact_projection =
            market.project_fill_impact(order.instrument_id(), order.side(), quantity_value)?;
        let mut fill_price = impact_projection.fill_price();
        match reservation.kind() {
            ReservationKind::OpenMarginLong => {
                // 保证金多头的本金由融资借款支付，成交只从现金账户扣手续费：
                // 首笔手续费由订单现金缓冲承担；已有成交后缓冲已经释放，只能使用当前自由现金。
                // 价格上涨导致手续费用超过现金时，先缩减本切片数量，连一手都付不起再取消余单，
                // 不能继续生成会把 CashFree 扣成负数的账本交易。
                let fee_budget = if has_prior_fill {
                    self.cash_balance(order.account_id())?
                } else {
                    reservation
                        .total_cash_reservation()
                        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?
                };
                let margin_budget = if order.fill_policy() == OrderFillPolicy::RemainingActive {
                    None
                } else {
                    Some(reservation.margin_capacity_amount())
                };
                let mut shrink_attempts = 0_u8;
                loop {
                    let fee_affordable = fee_affordable_units(
                        quantity,
                        fill_price,
                        fee_budget,
                        &self.reservation_policy,
                    )?;
                    let affordable = self.open_risk_affordable_units(
                        quantity,
                        fill_price,
                        fee_budget,
                        margin_budget,
                        reservation.margin_leverage(),
                        &self.reservation_policy,
                    )?;
                    if affordable >= quantity {
                        break;
                    }
                    // 价格上行会让名义本金、手续费和保证金需求同时变化；每次缩减后都按
                    // 新数量重新计算成交冲击价，再复核一次，避免用旧价格算出仍会超额的切片。
                    let next = align_down(affordable, quote.lot_size_units().units())?;
                    if next <= 0 || shrink_attempts >= 4 {
                        if fee_affordable < quote.lot_size_units().units() {
                            self.cancel_order_for_insufficient_cash(order, market.view())?;
                        } else {
                            self.cancel_order_for_insufficient_margin(order, market.view())?;
                        }
                        return Ok(None);
                    }
                    quantity = next;
                    shrink_attempts = shrink_attempts.saturating_add(1);
                    quantity_value = Quantity::from_units(quantity)
                        .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
                    impact_projection = market.project_fill_impact(
                        order.instrument_id(),
                        order.side(),
                        quantity_value,
                    )?;
                    fill_price = impact_projection.fill_price();
                }
            }
            ReservationKind::OpenCashBuy => {
                let spendable_budget = if has_prior_fill {
                    // 共享余量预占在首笔成交时已按实际花费结算并把剩余额度退回 CashFree；
                    // 后续自动切片必须同时受当前自由现金与可用保证金约束（与票据购买力同口径），
                    // 不能反复使用已失效的原始预占总额：否则价格上行或连续切片会把 CashFree
                    // 扣成负数，触发市场时钟失败关闭，或悄悄动用已经质押的保证金现金。
                    let cash_free = self.cash_balance(order.account_id())?;
                    let margin_cap = opening_available_margin
                        .map(|margin| margin.minor_units().max(0))
                        .unwrap_or(0);
                    Money::from_minor_units(cash_free.minor_units().max(0).min(margin_cap))
                } else {
                    reservation
                        .total_cash_reservation()
                        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?
                };
                let affordable = affordable_units(
                    quantity,
                    fill_price,
                    spendable_budget,
                    &self.reservation_policy,
                )?;
                if affordable < quantity {
                    quantity = align_down(affordable, quote.lot_size_units().units())?;
                    if quantity <= 0 {
                        self.cancel_order_for_insufficient_cash(order, market.view())?;
                        return Ok(None);
                    }
                    quantity_value = Quantity::from_units(quantity)
                        .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
                    impact_projection = market.project_fill_impact(
                        order.instrument_id(),
                        order.side(),
                        quantity_value,
                    )?;
                    fill_price = impact_projection.fill_price();
                }
            }
            _ => {}
        }
        if order.order_type() == OrderType::Limit {
            match (order.side(), order.limit_price()) {
                (OrderSide::Buy, Some(limit)) if fill_price > limit => return Ok(None),
                (OrderSide::Sell, Some(limit)) if fill_price < limit => return Ok(None),
                _ => {}
            }
        }
        let notional = checked_notional(fill_price, quantity_value)?;
        let fee = self
            .reservation_policy
            .fee_for(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        if order.side() == OrderSide::Sell && fee > notional {
            return Ok(None);
        }
        let final_tick = u64::from(market.view().ticks_per_day())
            .checked_sub(1)
            .zip(Some(market.view().local_tick()))
            .is_some_and(|(last, current)| last == current);
        let partial = quantity < order.remaining_quantity().units();
        let expire_remainder = partial
            && order.fill_policy() != OrderFillPolicy::RemainingActive
            && final_tick
            && order.time_in_force() == TimeInForce::Day;
        let remain_active =
            partial && fill_policy_keeps_remainder_active(order.fill_policy(), expire_remainder);
        let transaction_id = format!("tx-{fill_id}");
        let transaction_idempotency_key = stable_token(
            "live-fill-transaction",
            &[order.account_id(), order.order_id(), &fill_id],
        );
        let proposal_id = format!("proposal-{global_sequence}");
        let remainder_id = partial.then(|| format!("remainder-{global_sequence}"));
        let sell_allocations = if order.side() == OrderSide::Sell {
            Some(fifo_lot_allocations(
                self.accounts.positions().lots(order.account_id()),
                order.instrument_id(),
                quantity,
            )?)
        } else {
            None
        };
        let margin_long_repayment = sell_allocations.as_ref().map_or_else(
            || Ok(Money::zero()),
            |allocations| {
                self.margin_long_repayment_for_allocations(
                    order.account_id(),
                    order.instrument_id(),
                    allocations,
                )
            },
        )?;
        let proposal = FillProposalV1::new(
            proposal_id,
            order.order_id().to_owned(),
            self.generation_id,
            market.ledger_tick(),
            quantity_value,
            impact_projection.reference_price(),
            fill_price,
            impact_projection.execution_impact(),
            RateBps::default(),
            impact_projection.realized_permanent_impact(),
            remainder_id.clone(),
            quote.participant_liquidity_input_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let remainder = if let Some(remainder_id) = remainder_id.as_ref() {
            let remaining = Quantity::from_units(
                order
                    .remaining_quantity()
                    .units()
                    .checked_sub(quantity)
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "remaining fill quantity underflow",
                        )
                    })?,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let (action, reason) = if remain_active {
                (
                    RemainderAction::RemainActive,
                    ExecutionProjectionReasonCode::RemainderActive,
                )
            } else if expire_remainder {
                (
                    RemainderAction::Expire,
                    ExecutionProjectionReasonCode::DayExpired,
                )
            } else {
                (
                    RemainderAction::CancelRemainder,
                    ExecutionProjectionReasonCode::RemainderCancelled,
                )
            };
            Some(
                RemainderInstructionV1::new(
                    remainder_id.clone(),
                    order.order_id().to_owned(),
                    remaining,
                    action,
                    reason,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?,
            )
        } else {
            None
        };
        let expected_ledger_version = self
            .accounts
            .ledger()
            .current_version(order.account_id())
            .value();
        let transaction = fill_transaction(
            order,
            &reservation,
            release_cash_reservation,
            quantity_value,
            notional,
            fee,
            market.ledger_tick(),
            &transaction_id,
            &transaction_idempotency_key,
            &fill_id,
            self.accounts.positions().lots(order.account_id()),
            margin_long_repayment,
        )?;
        let resulting_lot_version = self
            .accounts
            .positions()
            .committed_version(order.account_id())
            .checked_add(1)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "position version overflow"))?;
        let resulting_lots = resulting_lots(
            self.accounts.positions().lots(order.account_id()),
            order,
            fill_price,
            quantity_value.units(),
            market.ledger_tick(),
            &fill_id,
        )?;
        let command = CashFillExecutionCommandV1::new(
            order.account_id().to_owned(),
            order.order_id().to_owned(),
            order.version(),
            self.generation_id,
            expected_ledger_version,
            proposal,
            market.ledger_tick(),
            transaction_id.clone(),
            transaction_idempotency_key,
            fill_id.clone(),
            reservation.risk_policy_id().to_owned(),
            reservation.risk_policy_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
            expire_remainder,
            remainder,
            global_sequence,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let tick_command = CashTradingTickCommandV1::new(
            order.account_id().to_owned(),
            order.order_id().to_owned(),
            order.version(),
            self.generation_id,
            expected_ledger_version,
            market.view().day_id(),
            market.ledger_tick(),
            if final_tick {
                ExecutionDayTickFenceV1::FinalTickOfDay
            } else {
                ExecutionDayTickFenceV1::WithinDay
            },
            Quantity::from_units(tick_remaining)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
            Quantity::from_units(day_remaining)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
            quote.lot_size_units(),
            quote.participant_liquidity_input_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
            transaction_id,
            command.transaction_idempotency_key().to_owned(),
            fill_id.clone(),
            global_sequence,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let mut margin_candidate = self.margin_capacity.clone();
        if reservation.kind() == ReservationKind::OpenMarginLong {
            if remain_active {
                let requested = order.requested_quantity().units();
                let remaining_after = order
                    .remaining_quantity()
                    .units()
                    .checked_sub(quantity)
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "auto-batch remaining quantity underflow",
                        )
                    })?;
                let held_after_minor = mul_div_ceiling(
                    reservation.margin_capacity_amount().minor_units(),
                    remaining_after,
                    requested,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                let held_after = Money::from_minor_units(held_after_minor);
                let cumulative_released = reservation
                    .margin_capacity_amount()
                    .checked_sub(held_after)
                    .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                margin_candidate
                    .release_held_capacity(
                        order.account_id(),
                        reservation.reservation_id(),
                        cumulative_released,
                    )
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            } else {
                // 自动分批终态或普通订单成交只结算一次；此前部分切片已释放的容量
                // 由总预占额减去 releasedAmount 后的剩余 Held 部分承担。
                let consumed_margin = if order.fill_policy() == OrderFillPolicy::RemainingActive {
                    reservation.margin_capacity_amount()
                } else {
                    self.margin_long_initial_margin(notional, reservation.margin_leverage())?
                };
                let settle = SettleCommandV1::new(
                    reservation.reservation_id().to_owned(),
                    consumed_margin,
                    i64::try_from(market.ledger_tick()).map_err(|_| {
                        failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long")
                    })?,
                    format!("margin-fill-settle-{fill_id}"),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
                margin_candidate
                    .settle(order.account_id(), &settle)
                    .map_err(|error| {
                        child(
                            LiveRuntimeErrorCode::InvalidCommand,
                            format!(
                                "margin fill settle failed: order={} reservation={} reserved={} consumed={} policy={:?}: {error}",
                                order.order_id(),
                                reservation.reservation_id(),
                                reservation.margin_capacity_amount().minor_units(),
                                consumed_margin.minor_units(),
                                order.fill_policy(),
                            ),
                        )
                    })?;
            }
        }
        let cash_before_sell = if order.side() == OrderSide::Sell {
            Some(self.cash_balance(order.account_id())?)
        } else {
            None
        };
        let mut accounts_candidate = self.accounts.clone();
        accounts_candidate
            .apply_fill(
                &command,
                Some(tick_command),
                transaction,
                resulting_lot_version,
                resulting_lots,
            )
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::OrderRejected,
                    format!("cross-owner fill failed: {error}"),
                )
            })?;
        if let Some(cash_before) = cash_before_sell {
            // 卖出成交先完成融资借款偿还；剩余进入 CashFree 的部分只用于本笔新增现金，
            // 自动清偿欠款和应付，不把成交前已有现金一并扫走。
            let cash_after = Self::accounts_cash_balance(&accounts_candidate, order.account_id())?;
            let generated_cash = if cash_after > cash_before {
                cash_after
                    .checked_sub(cash_before)
                    .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?
            } else {
                Money::zero()
            };
            Self::settle_trade_proceeds_against_outstanding_debt(
                &mut accounts_candidate,
                order.account_id(),
                generated_cash,
                &fill_id,
                market.ledger_tick(),
            )?;
        }
        self.accounts = accounts_candidate;
        self.margin_capacity = margin_candidate;
        market.apply_fill_impact(&impact_projection)?;
        Ok(Some(fill_id))
    }
    pub(super) fn try_fill_short_open(
        &mut self,
        order: &OrderV2,
        market: &mut crate::LiveMarketStateV1,
    ) -> Result<Option<String>, LiveRuntimeError> {
        if order.side() != OrderSide::Sell
            || !matches!(
                order.order_type(),
                OrderType::Market | OrderType::Limit | OrderType::BasicStop
            )
            || !matches!(
                order.status(),
                OrderStatus::Active | OrderStatus::PartiallyFilled
            )
        {
            return Ok(None);
        }
        let quote = market
            .view()
            .quote(order.instrument_id())
            .cloned()
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::UnknownInstrument,
                    order.instrument_id(),
                )
            })?;
        if order.order_type() == OrderType::Limit
            && order.limit_price().is_some_and(|limit| quote.bid() < limit)
        {
            return Ok(None);
        }
        let reservation = self.reservation_for_order(order).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::OrderRejected,
                "active short order is missing its reservation",
            )
        })?;
        if !reservation.kind().is_short_open() || reservation.state() != ReservationState::Held {
            return Ok(None);
        }
        let pool_id = self
            .stock_borrow_pools
            .values()
            .find(|pool| pool.instrument_id() == order.instrument_id())
            .map(|pool| pool.pool_id().to_owned())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InsufficientBorrow,
                    "short fill borrow pool disappeared",
                )
            })?;
        let borrow_remaining = self
            .stock_borrow_pools
            .get(&pool_id)
            .and_then(|pool| pool.active_reservation_quantity(reservation.reservation_id()))
            .map(|quantity| quantity.units())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InsufficientBorrow,
                    "short fill borrow reservation is missing",
                )
            })?;
        let tick_consumed = market.view().tick_consumed(order.instrument_id())?;
        let day_consumed = market.view().day_consumed(order.instrument_id())?;
        let tick_remaining = quantity_remaining(
            quote.tick_budget().units(),
            tick_consumed,
            "tick liquidity budget",
        )?;
        let day_remaining = quantity_remaining(
            quote.daily_player_budget().units(),
            day_consumed,
            "day liquidity budget",
        )?;
        let requested = order.remaining_quantity().units().min(borrow_remaining);
        if requested <= 0 {
            return Ok(None);
        }
        let limit_price = (order.order_type() == OrderType::Limit)
            .then(|| order.limit_price())
            .flatten();
        let mut quantity = if order.fill_policy() == OrderFillPolicy::RemainingActive {
            market.view().auto_batch_quantity(
                order.instrument_id(),
                order.side(),
                requested,
                tick_remaining,
                day_remaining,
                quote.lot_size_units().units(),
                limit_price,
            )?
        } else {
            requested.min(tick_remaining).min(day_remaining)
        };
        quantity = align_down(quantity, quote.lot_size_units().units())?;
        if quantity <= 0 {
            return Ok(None);
        }
        let mut quantity_value = Quantity::from_units(quantity)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let global_sequence = self.accounts.orders().snapshot().next_global_sequence();
        let fill_id = format!("fill-{global_sequence}");
        let mut impact_projection =
            market.project_fill_impact(order.instrument_id(), order.side(), quantity_value)?;
        let mut fill_price = impact_projection.fill_price();
        if order.order_type() == OrderType::Limit
            && order.limit_price().is_some_and(|limit| fill_price < limit)
        {
            return Ok(None);
        }
        let reserved_cash = reservation
            .total_cash_reservation()
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let available_cash_free = self.cash_balance(order.account_id())?;
        let release_cash_reservation = !self
            .accounts
            .orders()
            .snapshot()
            .fills()
            .iter()
            .any(|fill| fill.command().order_id() == order.order_id());
        // 空头开仓只支付手续费，不消耗证券本金。首笔成交可以用“本单现金预占 + 剩余自由现金”
        // 共同承担费用；共享余量预占释放后的后续切片只能用当前自由现金。费用不足时同样缩减
        // 切片或取消余单，避免短期开仓计划在市场时钟推进中失败关闭。
        let fee_budget = if release_cash_reservation {
            money_add(reserved_cash, available_cash_free)?
        } else {
            available_cash_free
        };
        let margin_budget = if order.fill_policy() == OrderFillPolicy::RemainingActive {
            None
        } else {
            Some(reservation.margin_capacity_amount())
        };
        let mut shrink_attempts = 0_u8;
        loop {
            let fee_affordable =
                fee_affordable_units(quantity, fill_price, fee_budget, &self.reservation_policy)?;
            let affordable = self.open_risk_affordable_units(
                quantity,
                fill_price,
                fee_budget,
                margin_budget,
                reservation.margin_leverage(),
                &self.reservation_policy,
            )?;
            if affordable >= quantity {
                break;
            }
            // 空头卖出时缩小数量会减轻价格冲击、抬高实际成交价，因此手续费和保证金需求
            // 可能反向上升；用有限次重算收敛，无法覆盖一手时明确撤单并释放借券与容量。
            let next = align_down(affordable, quote.lot_size_units().units())?;
            if next <= 0 || shrink_attempts >= 4 {
                if fee_affordable < quote.lot_size_units().units() {
                    self.cancel_order_for_insufficient_cash(order, market.view())?;
                } else {
                    self.cancel_order_for_insufficient_margin(order, market.view())?;
                }
                return Ok(None);
            }
            quantity = next;
            shrink_attempts = shrink_attempts.saturating_add(1);
            quantity_value = Quantity::from_units(quantity)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            impact_projection =
                market.project_fill_impact(order.instrument_id(), order.side(), quantity_value)?;
            fill_price = impact_projection.fill_price();
        }
        if order.order_type() == OrderType::Limit
            && order.limit_price().is_some_and(|limit| fill_price < limit)
        {
            return Ok(None);
        }
        let notional = checked_notional(fill_price, quantity_value)?;
        let fee = self
            .reservation_policy
            .fee_for(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let final_tick = u64::from(market.view().ticks_per_day())
            .checked_sub(1)
            .zip(Some(market.view().local_tick()))
            .is_some_and(|(last, current)| last == current);
        let partial = quantity < order.remaining_quantity().units();
        let expire_remainder = partial
            && order.fill_policy() != OrderFillPolicy::RemainingActive
            && final_tick
            && order.time_in_force() == TimeInForce::Day;
        let remain_active =
            partial && fill_policy_keeps_remainder_active(order.fill_policy(), expire_remainder);
        let transaction_id = format!("tx-{fill_id}");
        let transaction_idempotency_key = stable_token(
            "live-short-open-fill-transaction",
            &[order.account_id(), order.order_id(), &fill_id],
        );
        let borrow_id = stable_id("borrow-slice", &[reservation.reservation_id(), &fill_id]);
        let lot_id = stable_id("short-lot", &[&fill_id]);
        let tick = i64::try_from(market.ledger_tick())
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        let mut borrow_candidate = self.stock_borrow_pools.clone();
        let pool = borrow_candidate.get_mut(&pool_id).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::InsufficientBorrow,
                "short fill borrow pool is unavailable",
            )
        })?;
        // 每个自动切片结成独立借券合同；当前模型把最早召回 tick 冻结为成交 tick，
        // 合同从当次日终起可被召回并进入固定宽限期。切片进度与借券合同数量必须一一守恒。
        let contract = pool
            .commit_reserved_slice(
                reservation.reservation_id().to_owned(),
                borrow_id,
                order.account_id().to_owned(),
                quantity_value,
                tick,
                tick,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?
            .contract()
            .clone();
        if partial && !remain_active {
            pool.release(
                format!("short-open-remainder-{fill_id}"),
                reservation.reservation_id().to_owned(),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        }
        let mut input = ShortOpenFillInputV1::new(
            transaction_id.clone(),
            transaction_idempotency_key.clone(),
            order.account_id().to_owned(),
            order.instrument_id().to_owned(),
            contract.borrow_id().to_owned(),
            fill_id.clone(),
            lot_id,
            market.ledger_tick(),
            quantity_value,
            fill_price,
            fee,
            available_cash_free,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        if release_cash_reservation {
            input = input.with_order_reservation(reserved_cash);
        }
        let plan = ShortOpenFillPlanV1::create(input, &contract).map_err(|error| {
            if error.code() == ShortTradeErrorCode::InsufficientCash {
                failure(
                    LiveRuntimeErrorCode::InsufficientCash,
                    "short open slice cannot fund its fee",
                )
            } else {
                child(LiveRuntimeErrorCode::InvalidCommand, error)
            }
        })?;
        let mut short_book = if let Some(book) = self.short_position_books.get(order.account_id()) {
            book.clone()
        } else {
            ShortPositionBookV1::new(order.account_id().to_owned())
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?
        };
        short_book
            .apply_open(plan.clone())
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let mut margin_candidate = self.margin_capacity.clone();
        if remain_active {
            let requested_original = order.requested_quantity().units();
            let remaining_after = order
                .remaining_quantity()
                .units()
                .checked_sub(quantity)
                .ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "short auto-batch remaining quantity underflow",
                    )
                })?;
            let held_after_minor = mul_div_ceiling(
                reservation.margin_capacity_amount().minor_units(),
                remaining_after,
                requested_original,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
            let held_after = Money::from_minor_units(held_after_minor);
            let cumulative_released = reservation
                .margin_capacity_amount()
                .checked_sub(held_after)
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
            margin_candidate
                .release_held_capacity(
                    order.account_id(),
                    reservation.reservation_id(),
                    cumulative_released,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        } else {
            let consumed_margin = if order.fill_policy() == OrderFillPolicy::RemainingActive {
                reservation.margin_capacity_amount()
            } else {
                self.margin_long_initial_margin(notional, reservation.margin_leverage())?
            };
            margin_candidate
                .settle(
                    order.account_id(),
                    &SettleCommandV1::new(
                        reservation.reservation_id().to_owned(),
                        consumed_margin,
                        tick,
                        format!("short-margin-settle-{fill_id}"),
                    )
                    .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?,
                )
                .map_err(|error| {
                    child(
                        LiveRuntimeErrorCode::InvalidCommand,
                        format!(
                            "short margin settle failed: order={} reservation={} reserved={} consumed={} policy={:?}: {error}",
                            order.order_id(),
                            reservation.reservation_id(),
                            reservation.margin_capacity_amount().minor_units(),
                            consumed_margin.minor_units(),
                            order.fill_policy(),
                        ),
                    )
                })?;
        }
        let expected_ledger_version = self
            .accounts
            .ledger()
            .current_version(order.account_id())
            .value();
        let resulting_lot_version = self
            .accounts
            .positions()
            .committed_version(order.account_id())
            .checked_add(1)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "position version overflow"))?;
        let resulting_lots = self.accounts.positions().lots(order.account_id()).to_vec();
        let remainder_id = partial.then(|| format!("remainder-{global_sequence}"));
        let remainder = if let Some(remainder_id) = remainder_id.as_ref() {
            let remaining = Quantity::from_units(
                order
                    .remaining_quantity()
                    .units()
                    .checked_sub(quantity)
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "remaining fill quantity underflow",
                        )
                    })?,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let (action, reason) = if remain_active {
                (
                    RemainderAction::RemainActive,
                    ExecutionProjectionReasonCode::RemainderActive,
                )
            } else if expire_remainder {
                (
                    RemainderAction::Expire,
                    ExecutionProjectionReasonCode::DayExpired,
                )
            } else {
                (
                    RemainderAction::CancelRemainder,
                    ExecutionProjectionReasonCode::RemainderCancelled,
                )
            };
            Some(
                RemainderInstructionV1::new(
                    remainder_id.clone(),
                    order.order_id().to_owned(),
                    remaining,
                    action,
                    reason,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?,
            )
        } else {
            None
        };
        let proposal = FillProposalV1::new(
            format!("proposal-{global_sequence}"),
            order.order_id().to_owned(),
            self.generation_id,
            market.ledger_tick(),
            quantity_value,
            impact_projection.reference_price(),
            fill_price,
            impact_projection.execution_impact(),
            RateBps::default(),
            impact_projection.realized_permanent_impact(),
            remainder_id,
            quote.participant_liquidity_input_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let command = CashFillExecutionCommandV1::new(
            order.account_id().to_owned(),
            order.order_id().to_owned(),
            order.version(),
            self.generation_id,
            expected_ledger_version,
            proposal,
            market.ledger_tick(),
            transaction_id,
            transaction_idempotency_key,
            fill_id.clone(),
            reservation.risk_policy_id().to_owned(),
            reservation.risk_policy_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
            expire_remainder,
            remainder,
            global_sequence,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let tick_command = CashTradingTickCommandV1::new(
            order.account_id().to_owned(),
            order.order_id().to_owned(),
            order.version(),
            self.generation_id,
            expected_ledger_version,
            market.view().day_id(),
            market.ledger_tick(),
            if final_tick {
                ExecutionDayTickFenceV1::FinalTickOfDay
            } else {
                ExecutionDayTickFenceV1::WithinDay
            },
            Quantity::from_units(tick_remaining)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
            Quantity::from_units(day_remaining)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
            quote.lot_size_units(),
            quote.participant_liquidity_input_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
            command.transaction_id().to_owned(),
            command.transaction_idempotency_key().to_owned(),
            fill_id.clone(),
            global_sequence,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let mut accounts_candidate = self.accounts.clone();
        accounts_candidate
            .apply_fill(
                &command,
                Some(tick_command),
                plan.transaction().clone(),
                resulting_lot_version,
                resulting_lots,
            )
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::OrderRejected,
                    format!("short fill cross-owner publication failed: {error}"),
                )
            })?;
        self.accounts = accounts_candidate;
        self.margin_capacity = margin_candidate;
        self.stock_borrow_pools = borrow_candidate;
        self.short_position_books
            .insert(order.account_id().to_owned(), short_book);
        market.apply_fill_impact(&impact_projection)?;
        Ok(Some(fill_id))
    }
    pub(super) fn try_fill_short_cover(
        &mut self,
        order: &OrderV2,
        market: &mut crate::LiveMarketStateV1,
    ) -> Result<Option<String>, LiveRuntimeError> {
        if order.side() != OrderSide::Buy
            || !matches!(
                order.order_type(),
                OrderType::Market | OrderType::Limit | OrderType::BasicStop
            )
            || !matches!(
                order.status(),
                OrderStatus::Active | OrderStatus::PartiallyFilled
            )
        {
            return Ok(None);
        }
        let quote = market
            .view()
            .quote(order.instrument_id())
            .cloned()
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::UnknownInstrument,
                    order.instrument_id(),
                )
            })?;
        if order.order_type() == OrderType::Limit
            && order.limit_price().is_some_and(|limit| quote.ask() > limit)
        {
            return Ok(None);
        }
        let reservation = self.reservation_for_order(order).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::OrderRejected,
                "active short-cover order is missing its reservation",
            )
        })?;
        if reservation.kind() != ReservationKind::CloseShort
            || reservation.state() != ReservationState::Held
        {
            return Ok(None);
        }
        let tick_consumed = market.view().tick_consumed(order.instrument_id())?;
        let day_consumed = market.view().day_consumed(order.instrument_id())?;
        let tick_remaining = quantity_remaining(
            quote.tick_budget().units(),
            tick_consumed,
            "tick liquidity budget",
        )?;
        let day_remaining = quantity_remaining(
            quote.daily_player_budget().units(),
            day_consumed,
            "day liquidity budget",
        )?;
        let lot = self
            .short_position_books
            .get(order.account_id())
            .and_then(|book| {
                book.lots()
                    .values()
                    .filter(|lot| lot.instrument_id() == order.instrument_id())
                    .min_by(|left, right| {
                        left.opened_tick()
                            .cmp(&right.opened_tick())
                            .then_with(|| left.lot_id().cmp(right.lot_id()))
                    })
            })
            .cloned()
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InsufficientPosition,
                    "short-cover order has no coverable lot",
                )
            })?;
        let requested = order
            .remaining_quantity()
            .units()
            .min(lot.quantity().units());
        if requested <= 0 {
            return Ok(None);
        }
        let limit_price = (order.order_type() == OrderType::Limit)
            .then(|| order.limit_price())
            .flatten();
        let quantity = if order.fill_policy() == OrderFillPolicy::RemainingActive {
            market.view().auto_batch_quantity(
                order.instrument_id(),
                order.side(),
                requested,
                tick_remaining,
                day_remaining,
                quote.lot_size_units().units(),
                limit_price,
            )?
        } else {
            requested.min(tick_remaining).min(day_remaining)
        };
        let quantity = align_down(quantity, quote.lot_size_units().units())?;
        if quantity <= 0 {
            return Ok(None);
        }
        let quantity_value = Quantity::from_units(quantity)
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let global_sequence = self.accounts.orders().snapshot().next_global_sequence();
        let fill_id = format!("fill-{global_sequence}");
        let impact_projection =
            market.project_fill_impact(order.instrument_id(), order.side(), quantity_value)?;
        let fill_price = impact_projection.fill_price();
        if order.order_type() == OrderType::Limit
            && order.limit_price().is_some_and(|limit| fill_price > limit)
        {
            return Ok(None);
        }
        let notional = checked_notional(fill_price, quantity_value)?;
        let fee = self
            .reservation_policy
            .fee_for(notional)
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let reserved_cash = reservation
            .total_cash_reservation()
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let release_cash_reservation = !self
            .accounts
            .orders()
            .snapshot()
            .fills()
            .iter()
            .any(|fill| fill.command().order_id() == order.order_id());
        let final_tick = u64::from(market.view().ticks_per_day())
            .checked_sub(1)
            .zip(Some(market.view().local_tick()))
            .is_some_and(|(last, current)| last == current);
        let partial = quantity < order.remaining_quantity().units();
        let expire_remainder = partial
            && order.fill_policy() != OrderFillPolicy::RemainingActive
            && final_tick
            && order.time_in_force() == TimeInForce::Day;
        let remain_active =
            partial && fill_policy_keeps_remainder_active(order.fill_policy(), expire_remainder);
        let tick = i64::try_from(market.ledger_tick())
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "tick exceeds Java long"))?;
        let transaction_id = format!("tx-{fill_id}");
        let transaction_idempotency_key = stable_token(
            "live-short-cover-fill-transaction",
            &[order.account_id(), order.order_id(), &fill_id],
        );
        let mut input = ShortCoverFillInputV1::new(
            transaction_id.clone(),
            transaction_idempotency_key.clone(),
            fill_id.clone(),
            market.ledger_tick(),
            quantity_value,
            fill_price,
            fee,
            self.cash_balance(order.account_id())?,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        if release_cash_reservation {
            input = input.with_order_reservation(reserved_cash);
        }
        let plan = match ShortCoverFillPlanV1::create(input, &lot) {
            Ok(plan) => plan,
            Err(error) if error.code() == ShortTradeErrorCode::InsufficientCash => {
                return Ok(None);
            }
            Err(error) => return Err(child(LiveRuntimeErrorCode::InvalidCommand, error)),
        };
        let mut short_book = self
            .short_position_books
            .get(order.account_id())
            .cloned()
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::SnapshotMismatch,
                    "short-cover order has no short position book",
                )
            })?;
        short_book
            .apply_cover(plan.clone())
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let mut borrow_candidate = self.stock_borrow_pools.clone();
        let pool_id = borrow_candidate
            .values()
            .find(|pool| pool.instrument_id() == order.instrument_id())
            .map(|pool| pool.pool_id().to_owned())
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InsufficientBorrow,
                    "short-cover borrow pool disappeared",
                )
            })?;
        borrow_candidate
            .get_mut(&pool_id)
            .ok_or_else(|| {
                failure(
                    LiveRuntimeErrorCode::InsufficientBorrow,
                    "short-cover borrow pool is unavailable",
                )
            })?
            .close_borrowed(
                lot.borrow_id().to_owned(),
                format!("short-cover-close-{fill_id}"),
                quantity_value,
                tick,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
        let expected_ledger_version = self
            .accounts
            .ledger()
            .current_version(order.account_id())
            .value();
        let resulting_lot_version = self
            .accounts
            .positions()
            .committed_version(order.account_id())
            .checked_add(1)
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "position version overflow"))?;
        let resulting_lots = self.accounts.positions().lots(order.account_id()).to_vec();
        let remainder_id = partial.then(|| format!("remainder-{global_sequence}"));
        let remainder = if let Some(remainder_id) = remainder_id.as_ref() {
            let remaining = Quantity::from_units(
                order
                    .remaining_quantity()
                    .units()
                    .checked_sub(quantity)
                    .ok_or_else(|| {
                        failure(
                            LiveRuntimeErrorCode::Overflow,
                            "remaining fill quantity underflow",
                        )
                    })?,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::InvalidCommand, error))?;
            let (action, reason) = if remain_active {
                (
                    RemainderAction::RemainActive,
                    ExecutionProjectionReasonCode::RemainderActive,
                )
            } else if expire_remainder {
                (
                    RemainderAction::Expire,
                    ExecutionProjectionReasonCode::DayExpired,
                )
            } else {
                (
                    RemainderAction::CancelRemainder,
                    ExecutionProjectionReasonCode::RemainderCancelled,
                )
            };
            Some(
                RemainderInstructionV1::new(
                    remainder_id.clone(),
                    order.order_id().to_owned(),
                    remaining,
                    action,
                    reason,
                )
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?,
            )
        } else {
            None
        };
        let proposal = FillProposalV1::new(
            format!("proposal-{global_sequence}"),
            order.order_id().to_owned(),
            self.generation_id,
            market.ledger_tick(),
            quantity_value,
            impact_projection.reference_price(),
            fill_price,
            impact_projection.execution_impact(),
            RateBps::default(),
            impact_projection.realized_permanent_impact(),
            remainder_id,
            quote.participant_liquidity_input_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let command = CashFillExecutionCommandV1::new(
            order.account_id().to_owned(),
            order.order_id().to_owned(),
            order.version(),
            self.generation_id,
            expected_ledger_version,
            proposal,
            market.ledger_tick(),
            transaction_id,
            transaction_idempotency_key,
            fill_id.clone(),
            reservation.risk_policy_id().to_owned(),
            reservation.risk_policy_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
            expire_remainder,
            remainder,
            global_sequence,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let tick_command = CashTradingTickCommandV1::new(
            order.account_id().to_owned(),
            order.order_id().to_owned(),
            order.version(),
            self.generation_id,
            expected_ledger_version,
            market.view().day_id(),
            market.ledger_tick(),
            if final_tick {
                ExecutionDayTickFenceV1::FinalTickOfDay
            } else {
                ExecutionDayTickFenceV1::WithinDay
            },
            Quantity::from_units(tick_remaining)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
            Quantity::from_units(day_remaining)
                .map_err(|error| child(LiveRuntimeErrorCode::InvalidMarketState, error))?,
            quote.lot_size_units(),
            quote.participant_liquidity_input_hash().to_owned(),
            quote.market_base_snapshot_hash().to_owned(),
            command.transaction_id().to_owned(),
            command.transaction_idempotency_key().to_owned(),
            fill_id.clone(),
            global_sequence,
        )
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
        let cash_before = self.cash_balance(order.account_id())?;
        let mut accounts_candidate = self.accounts.clone();
        accounts_candidate
            .apply_fill(
                &command,
                Some(tick_command),
                plan.transaction().clone(),
                resulting_lot_version,
                resulting_lots,
            )
            .map_err(|error| {
                failure(
                    LiveRuntimeErrorCode::OrderRejected,
                    format!("short-cover cross-owner fill failed: {error}"),
                )
            })?;
        // 回补释放担保、实现盈亏并扣除费用后，只把本笔实际增加的 CashFree
        // 用于自动清偿；亏损回补或需要融资时不凭空触发还款。
        let cash_after = Self::accounts_cash_balance(&accounts_candidate, order.account_id())?;
        let generated_cash = if cash_after > cash_before {
            cash_after
                .checked_sub(cash_before)
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?
        } else {
            Money::zero()
        };
        Self::settle_trade_proceeds_against_outstanding_debt(
            &mut accounts_candidate,
            order.account_id(),
            generated_cash,
            &fill_id,
            market.ledger_tick(),
        )?;
        self.accounts = accounts_candidate;
        self.stock_borrow_pools = borrow_candidate;
        self.short_position_books
            .insert(order.account_id().to_owned(), short_book);
        market.apply_fill_impact(&impact_projection)?;
        Ok(Some(fill_id))
    }
    pub(super) fn expire_day_orders(
        &mut self,
        market: crate::LiveMarketViewV1<'_>,
    ) -> Result<Vec<String>, LiveRuntimeError> {
        let mut orders: Vec<(String, String, u64)> = self
            .accounts
            .orders()
            .snapshot()
            .orders()
            .iter()
            .filter(|order| {
                order.time_in_force() == TimeInForce::Day && !order.status().is_terminal()
            })
            .map(|order| {
                (
                    order.account_id().to_owned(),
                    order.order_id().to_owned(),
                    order.version(),
                )
            })
            .collect();
        orders.sort();
        let mut expired = Vec::new();
        for (account_id, order_id, version) in orders {
            let idempotency = stable_token(
                "live-day-expiry",
                &[&account_id, &order_id, &market.day_id().to_string()],
            );
            let command = OrderCancelCommandV1::new(
                account_id,
                order_id.clone(),
                version,
                OrderStatus::Expired,
                OrderReasonCode::DayExpired,
                market.ledger_tick(),
                self.generation_id,
                idempotency,
                0,
            )
            .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            let result = self.cancel(&command, market)?;
            if result.status() == OrderCommandStatus::Expired {
                expired.push(order_id);
            }
        }
        expired.sort();
        Ok(expired)
    }
}

pub(super) fn opening_balance_transaction(
    account: &LiveAccountBootstrapV1,
    tick: u64,
) -> Result<Option<LedgerTransaction>, LiveRuntimeError> {
    let mut carrying_by_instrument = BTreeMap::<String, (i64, Money)>::new();
    for lot in &account.positions {
        let quantity = i64::try_from(lot.signed_quantity()).map_err(|_| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "bootstrap lot quantity exceeds i64",
            )
        })?;
        let carrying = checked_money_product(lot.cost_per_unit(), quantity)?;
        let entry = carrying_by_instrument
            .entry(lot.instrument_id().to_owned())
            .or_insert((0, Money::zero()));
        entry.0 = entry.0.checked_add(quantity).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "bootstrap instrument quantity overflow",
            )
        })?;
        entry.1 = money_add(entry.1, carrying)?;
    }
    let mut postings = Vec::new();
    let mut total = account.cash;
    if account.cash.minor_units() > 0 {
        postings.push(
            LedgerPosting::debit_posting(AccountCode::CashFree, account.cash)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
        );
    }
    for (instrument_id, (quantity, carrying)) in carrying_by_instrument {
        if quantity <= 0 || carrying.minor_units() <= 0 {
            return Err(failure(
                LiveRuntimeErrorCode::InvalidConfig,
                "bootstrap position carrying amount must be positive",
            ));
        }
        total = money_add(total, carrying)?;
        postings.push(
            LedgerPosting::new(
                AccountCode::LongPosition,
                carrying,
                Money::zero(),
                Some(instrument_id),
                Some(quantity),
                None,
                None,
                Some("opening-position".to_owned()),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
        );
    }
    if total.minor_units() == 0 {
        return Ok(None);
    }
    postings.push(
        LedgerPosting::credit_posting(AccountCode::ExternalFleet, total)
            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
    );
    LedgerTransaction::new(
        format!("open-{}", account.account_id),
        account.account_id.clone(),
        format!("open/{}", account.account_id),
        tick,
        LedgerTransactionKind::OpeningBalance,
        LedgerStatus::Committed,
        None,
        None,
        None,
        None,
        postings,
    )
    .map(Some)
    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))
}
pub(super) fn reservation_transaction(
    command: &OrderSubmissionCommandV1,
    reservation: &ReservationV1,
) -> Result<LedgerTransaction, LiveRuntimeError> {
    let amount = reservation
        .total_cash_reservation()
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
    if amount.minor_units() <= 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "order reservation cash must be positive",
        ));
    }
    let transaction_id = stable_id(
        "reserve",
        &[command.account_id(), command.idempotency_key()],
    );
    let idempotency_key = stable_token(
        "live-order-reservation",
        &[command.account_id(), command.idempotency_key()],
    );
    LedgerTransaction::new(
        transaction_id,
        command.account_id().to_owned(),
        idempotency_key,
        command.created_moment(),
        LedgerTransactionKind::OrderReservation,
        LedgerStatus::Committed,
        Some(command.idempotency_key().to_owned()),
        Some(stable_token(
            "live-order-reservation-source",
            &[command.account_id(), command.idempotency_key()],
        )),
        None,
        None,
        vec![
            LedgerPosting::debit_posting(AccountCode::CashReservedOrder, amount)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            LedgerPosting::credit_posting(AccountCode::CashFree, amount)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
        ],
    )
    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))
}
pub(super) fn release_transaction(
    command: &OrderCancelCommandV1,
    reservation: &ReservationV1,
) -> Result<LedgerTransaction, LiveRuntimeError> {
    let amount = reservation
        .total_cash_reservation()
        .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
    if amount.minor_units() <= 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "order reservation release cash must be positive",
        ));
    }
    let transaction_id = stable_id(
        "release",
        &[
            command.account_id(),
            command.order_id(),
            command.idempotency_key(),
        ],
    );
    let idempotency_key = stable_token(
        "live-order-release",
        &[
            command.account_id(),
            command.order_id(),
            command.idempotency_key(),
        ],
    );
    LedgerTransaction::new(
        transaction_id,
        command.account_id().to_owned(),
        idempotency_key,
        command.tick(),
        LedgerTransactionKind::OrderReservation,
        LedgerStatus::Committed,
        Some(command.idempotency_key().to_owned()),
        Some(stable_token(
            "live-order-release-source",
            &[
                command.account_id(),
                command.order_id(),
                command.idempotency_key(),
            ],
        )),
        None,
        None,
        vec![
            LedgerPosting::debit_posting(AccountCode::CashFree, amount)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            LedgerPosting::credit_posting(AccountCode::CashReservedOrder, amount)
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
        ],
    )
    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))
}
pub(super) fn fill_policy_keeps_remainder_active(
    fill_policy: OrderFillPolicy,
    expire_remainder: bool,
) -> bool {
    match fill_policy {
        OrderFillPolicy::PartialCancel => false,
        OrderFillPolicy::RemainingActive => true,
        OrderFillPolicy::Day => !expire_remainder,
    }
}
pub(super) fn fill_policy_uses_shared_remainder_reservation(fill_policy: OrderFillPolicy) -> bool {
    matches!(
        fill_policy,
        OrderFillPolicy::RemainingActive | OrderFillPolicy::Day
    )
}
#[allow(clippy::too_many_arguments)]
pub(super) fn fill_transaction(
    order: &OrderV2,
    reservation: &ReservationV1,
    release_cash_reservation: bool,
    quantity: Quantity,
    notional: Money,
    fee: Money,
    tick: u64,
    transaction_id: &str,
    idempotency_key: &str,
    fill_id: &str,
    current_lots: &[PositionLotV1],
    margin_long_repayment: Money,
) -> Result<LedgerTransaction, LiveRuntimeError> {
    let mut postings = Vec::new();
    match order.side() {
        OrderSide::Buy => {
            let reserved = reservation
                .total_cash_reservation()
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?;
            let actual = money_add(notional, fee)?;
            postings.push(
                LedgerPosting::new(
                    AccountCode::LongPosition,
                    notional,
                    Money::zero(),
                    Some(order.instrument_id().to_owned()),
                    Some(quantity.units()),
                    None,
                    None,
                    Some("cash-buy".to_owned()),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
            if reservation.kind() == ReservationKind::OpenMarginLong {
                postings.push(
                    LedgerPosting::credit_posting(AccountCode::MarginLoan, notional)
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                );
                if release_cash_reservation {
                    if fee > reserved {
                        return Err(failure(
                            LiveRuntimeErrorCode::InsufficientCash,
                            "margin-long fee exceeds reserved cash",
                        ));
                    }
                    let returned = reserved
                        .checked_sub(fee)
                        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                    if returned.minor_units() > 0 {
                        postings.push(
                            LedgerPosting::debit_posting(AccountCode::CashFree, returned).map_err(
                                |error| child(LiveRuntimeErrorCode::LedgerRejected, error),
                            )?,
                        );
                    }
                    if reserved.minor_units() > 0 {
                        postings.push(
                            LedgerPosting::credit_posting(AccountCode::CashReservedOrder, reserved)
                                .map_err(|error| {
                                    child(LiveRuntimeErrorCode::LedgerRejected, error)
                                })?,
                        );
                    }
                } else if fee.minor_units() > 0 {
                    postings.push(
                        LedgerPosting::credit_posting(AccountCode::CashFree, fee)
                            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                    );
                }
            } else {
                if release_cash_reservation {
                    if actual > reserved {
                        return Err(failure(
                            LiveRuntimeErrorCode::InsufficientCash,
                            "fill cost exceeds the order cash reservation",
                        ));
                    }
                    let returned = reserved
                        .checked_sub(actual)
                        .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                    if returned.minor_units() > 0 {
                        postings.push(
                            LedgerPosting::debit_posting(AccountCode::CashFree, returned).map_err(
                                |error| child(LiveRuntimeErrorCode::LedgerRejected, error),
                            )?,
                        );
                    }
                    postings.push(
                        LedgerPosting::credit_posting(AccountCode::CashReservedOrder, reserved)
                            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                    );
                } else {
                    postings.push(
                        LedgerPosting::credit_posting(AccountCode::CashFree, actual)
                            .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                    );
                }
            }
            if fee.minor_units() > 0 {
                postings.push(
                    LedgerPosting::debit_posting(AccountCode::FeeExpense, fee)
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                );
            }
        }
        OrderSide::Sell => {
            if fee > notional {
                return Err(failure(
                    LiveRuntimeErrorCode::OrderRejected,
                    "sell fee exceeds notional",
                ));
            }
            let proceeds = notional
                .checked_sub(fee)
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
            let loan_repayment = if margin_long_repayment < proceeds {
                margin_long_repayment
            } else {
                proceeds
            };
            let cash_increase = proceeds
                .checked_sub(loan_repayment)
                .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
            if loan_repayment.minor_units() > 0 {
                postings.push(
                    LedgerPosting::debit_posting(AccountCode::MarginLoan, loan_repayment)
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                );
            }
            if cash_increase.minor_units() > 0 {
                postings.push(
                    LedgerPosting::debit_posting(AccountCode::CashFree, cash_increase)
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                );
            }
            if fee.minor_units() > 0 {
                postings.push(
                    LedgerPosting::debit_posting(AccountCode::FeeExpense, fee)
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                );
            }
            let carrying =
                carrying_of_consumed_lots(current_lots, order.instrument_id(), quantity.units())?;
            postings.push(
                LedgerPosting::new(
                    AccountCode::LongPosition,
                    Money::zero(),
                    carrying,
                    Some(order.instrument_id().to_owned()),
                    Some(quantity.units()),
                    None,
                    None,
                    Some("cash-sell".to_owned()),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
            );
            if notional > carrying {
                let gain = notional
                    .checked_sub(carrying)
                    .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                postings.push(
                    LedgerPosting::credit_posting(AccountCode::RealizedPnl, gain)
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                );
            } else if carrying > notional {
                let loss = carrying
                    .checked_sub(notional)
                    .map_err(|error| child(LiveRuntimeErrorCode::Overflow, error))?;
                postings.push(
                    LedgerPosting::debit_posting(AccountCode::RealizedPnl, loss)
                        .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))?,
                );
            }
        }
    }
    LedgerTransaction::new(
        transaction_id.to_owned(),
        order.account_id().to_owned(),
        idempotency_key.to_owned(),
        tick,
        LedgerTransactionKind::TradeSettlement,
        LedgerStatus::Committed,
        Some(fill_id.to_owned()),
        Some(format!("sector_bourse.fill/{fill_id}")),
        None,
        None,
        postings,
    )
    .map_err(|error| child(LiveRuntimeErrorCode::LedgerRejected, error))
}
pub(super) fn resulting_lots(
    current: &[PositionLotV1],
    order: &OrderV2,
    fill_price: Price,
    quantity: i64,
    tick: u64,
    fill_id: &str,
) -> Result<Vec<PositionLotV1>, LiveRuntimeError> {
    let mut lots = current.to_vec();
    match order.side() {
        OrderSide::Buy => {
            lots.push(
                PositionLotV1::new(
                    stable_id("lot", &[fill_id]),
                    order.instrument_id().to_owned(),
                    u64::try_from(quantity).map_err(|_| {
                        failure(LiveRuntimeErrorCode::Overflow, "buy quantity exceeds u64")
                    })?,
                    tick,
                    Money::from_minor_units(fill_price.raw()),
                    fill_id.to_owned(),
                )
                .map_err(|error| child(LiveRuntimeErrorCode::OrderRejected, error))?,
            );
        }
        OrderSide::Sell => {
            lots = consume_fifo_lots(&lots, order.instrument_id(), quantity)?;
        }
    }
    lots.sort_by(|left, right| {
        left.opened_tick()
            .cmp(&right.opened_tick())
            .then_with(|| left.lot_id().cmp(right.lot_id()))
    });
    Ok(lots)
}
pub(super) fn consume_fifo_lots(
    current: &[PositionLotV1],
    instrument_id: &str,
    quantity: i64,
) -> Result<Vec<PositionLotV1>, LiveRuntimeError> {
    let allocations = fifo_lot_allocations(current, instrument_id, quantity)?;
    let allocation_by_id = allocations
        .iter()
        .map(|allocation| (allocation.lot_id.as_str(), allocation.taken))
        .collect::<BTreeMap<_, _>>();
    let mut result = Vec::with_capacity(current.len());
    for lot in current {
        let Some(taken) = allocation_by_id.get(lot.lot_id()).copied() else {
            result.push(lot.clone());
            continue;
        };
        let lot_quantity = i64::try_from(lot.signed_quantity())
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "lot quantity exceeds i64"))?;
        if taken == lot_quantity {
            continue;
        }
        result.push(
            PositionLotV1::new(
                lot.lot_id().to_owned(),
                lot.instrument_id().to_owned(),
                u64::try_from(lot_quantity.checked_sub(taken).ok_or_else(|| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "remaining lot quantity underflow",
                    )
                })?)
                .map_err(|_| {
                    failure(
                        LiveRuntimeErrorCode::Overflow,
                        "remaining lot quantity exceeds u64",
                    )
                })?,
                lot.opened_tick(),
                lot.cost_per_unit(),
                lot.source_fill_id().to_owned(),
            )
            .map_err(|error| child(LiveRuntimeErrorCode::PositionRejected, error))?,
        );
    }
    Ok(result)
}
pub(super) fn fifo_lot_allocations(
    current: &[PositionLotV1],
    instrument_id: &str,
    quantity: i64,
) -> Result<Vec<LotAllocationV1>, LiveRuntimeError> {
    if quantity <= 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InvalidCommand,
            "sell quantity must be positive",
        ));
    }
    let mut ordered = current
        .iter()
        .filter(|lot| lot.instrument_id() == instrument_id)
        .cloned()
        .collect::<Vec<_>>();
    ordered.sort_by(|left, right| {
        left.opened_tick()
            .cmp(&right.opened_tick())
            .then_with(|| left.lot_id().cmp(right.lot_id()))
    });
    let available = ordered.iter().try_fold(0_u64, |total, lot| {
        total
            .checked_add(lot.signed_quantity())
            .ok_or_else(|| failure(LiveRuntimeErrorCode::Overflow, "position quantity overflow"))
    })?;
    if available < u64::try_from(quantity).unwrap_or(u64::MAX) {
        return Err(failure(
            LiveRuntimeErrorCode::InsufficientPosition,
            "sell quantity exceeds committed lots",
        ));
    }
    let mut remaining = quantity;
    let mut allocations = Vec::new();
    for lot in &ordered {
        if remaining == 0 {
            break;
        }
        let lot_quantity = i64::try_from(lot.signed_quantity())
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "lot quantity exceeds i64"))?;
        let taken = remaining.min(lot_quantity);
        remaining = remaining.checked_sub(taken).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "consumed lot quantity underflow",
            )
        })?;
        allocations.push(LotAllocationV1 {
            lot_id: lot.lot_id().to_owned(),
            taken,
        });
    }
    if remaining != 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InsufficientPosition,
            "sell quantity was not fully allocated",
        ));
    }
    Ok(allocations)
}
pub(super) fn carrying_of_consumed_lots(
    current: &[PositionLotV1],
    instrument_id: &str,
    quantity: i64,
) -> Result<Money, LiveRuntimeError> {
    let mut ordered = current
        .iter()
        .filter(|lot| lot.instrument_id() == instrument_id)
        .cloned()
        .collect::<Vec<_>>();
    ordered.sort_by(|left, right| {
        left.opened_tick()
            .cmp(&right.opened_tick())
            .then_with(|| left.lot_id().cmp(right.lot_id()))
    });
    let mut remaining = quantity;
    let mut carrying = Money::zero();
    for lot in ordered {
        if remaining <= 0 {
            break;
        }
        let lot_quantity = i64::try_from(lot.signed_quantity())
            .map_err(|_| failure(LiveRuntimeErrorCode::Overflow, "lot quantity exceeds i64"))?;
        let taken = remaining.min(lot_quantity);
        carrying = money_add(carrying, checked_money_product(lot.cost_per_unit(), taken)?)?;
        remaining = remaining.checked_sub(taken).ok_or_else(|| {
            failure(
                LiveRuntimeErrorCode::Overflow,
                "carrying quantity underflow",
            )
        })?;
    }
    if remaining != 0 {
        return Err(failure(
            LiveRuntimeErrorCode::InsufficientPosition,
            "carrying quantity exceeds committed lots",
        ));
    }
    Ok(carrying)
}
pub(super) struct SubmissionPlanV1 {
    pub(super) order_id: String,
    pub(super) reservation: ReservationV1,
    pub(super) preview: LiveOrderPreviewV1,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(super) enum ReservationIntentV1 {
    Cash,
    MarginLong,
    Short,
    CloseShort,
}

impl ReservationIntentV1 {
    const fn expected_kind(self, side: OrderSide) -> ReservationKind {
        match self {
            Self::Cash if matches!(side, OrderSide::Buy) => ReservationKind::OpenCashBuy,
            Self::Cash => ReservationKind::CloseLong,
            Self::MarginLong => ReservationKind::OpenMarginLong,
            Self::Short => ReservationKind::OpenShort,
            Self::CloseShort => ReservationKind::CloseShort,
        }
    }
}
pub(super) struct LotAllocationV1 {
    pub(super) lot_id: String,
    pub(super) taken: i64,
}
