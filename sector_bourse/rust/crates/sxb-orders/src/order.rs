//! 不可变阶段 3 现金订单及其合法状态迁移。
//! 边界：构造时闭合订单字段、数量、有效期与 fill-policy 组合；状态迁移不得改写这些条款。
//! 最近修改：2026-12-20

use crate::advanced::{AdvancedOrderSpecV1, AdvancedOrderTermsV1, TriggerLockV1};
use crate::contracts::{OrderFillPolicy, OrderReasonCode, OrderStatus, OrderType, TimeInForce};
use crate::error::error;
use crate::text::{
    map_stock_instrument_id, optional_identifier, require_identifier, require_non_negative_i64,
    require_positive_i64,
};
use crate::{OrderError, OrderErrorCode, OrderSide};
use std::collections::BTreeMap;
use sxb_types::{GenerationId, Price, Quantity, RateBps};

/// 不可变阶段 3 MVP 现金订单。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OrderV2 {
    account_id: String,
    generation_id: GenerationId,
    order_id: String,
    instrument_id: String,
    order_type: OrderType,
    side: OrderSide,
    requested_quantity: Quantity,
    remaining_quantity: Quantity,
    limit_price: Option<Price>,
    trigger_price: Option<Price>,
    protection_bps: Option<RateBps>,
    time_in_force: TimeInForce,
    status: OrderStatus,
    reservation_id: Option<String>,
    fill_policy: OrderFillPolicy,
    version: u64,
    idempotency_key: String,
    created_moment: u64,
    sequence_no: u64,
    global_sequence_no: u64,
    reason_code: Option<OrderReasonCode>,
    advanced_terms: Option<AdvancedOrderTermsV1>,
}

impl OrderV2 {
    /// 创建一个完整地已校验阶段 3 订单。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        account_id: String,
        generation_id: GenerationId,
        order_id: String,
        instrument_id: String,
        order_type: OrderType,
        side: OrderSide,
        requested_quantity: Quantity,
        remaining_quantity: Quantity,
        limit_price: Option<Price>,
        trigger_price: Option<Price>,
        protection_bps: Option<RateBps>,
        time_in_force: TimeInForce,
        status: OrderStatus,
        reservation_id: Option<String>,
        fill_policy: OrderFillPolicy,
        version: u64,
        idempotency_key: String,
        created_moment: u64,
        sequence_no: u64,
        global_sequence_no: u64,
        reason_code: Option<OrderReasonCode>,
    ) -> Result<Self, OrderError> {
        Self::new_with_advanced_terms(
            account_id,
            generation_id,
            order_id,
            instrument_id,
            order_type,
            side,
            requested_quantity,
            remaining_quantity,
            limit_price,
            trigger_price,
            protection_bps,
            time_in_force,
            status,
            reservation_id,
            fill_policy,
            version,
            idempotency_key,
            created_moment,
            sequence_no,
            global_sequence_no,
            reason_code,
            None,
        )
    }

    /// 创建带高级条件参数的订单。
    #[allow(clippy::too_many_arguments)]
    pub fn new_with_advanced_spec(
        account_id: String,
        generation_id: GenerationId,
        order_id: String,
        instrument_id: String,
        order_type: OrderType,
        side: OrderSide,
        requested_quantity: Quantity,
        remaining_quantity: Quantity,
        limit_price: Option<Price>,
        trigger_price: Option<Price>,
        protection_bps: Option<RateBps>,
        time_in_force: TimeInForce,
        status: OrderStatus,
        reservation_id: Option<String>,
        fill_policy: OrderFillPolicy,
        version: u64,
        idempotency_key: String,
        created_moment: u64,
        sequence_no: u64,
        global_sequence_no: u64,
        reason_code: Option<OrderReasonCode>,
        advanced_spec: Option<AdvancedOrderSpecV1>,
    ) -> Result<Self, OrderError> {
        let advanced_terms = advanced_spec
            .map(|spec| AdvancedOrderTermsV1::new(spec, created_moment))
            .transpose()?;
        Self::new_with_advanced_terms(
            account_id,
            generation_id,
            order_id,
            instrument_id,
            order_type,
            side,
            requested_quantity,
            remaining_quantity,
            limit_price,
            trigger_price,
            protection_bps,
            time_in_force,
            status,
            reservation_id,
            fill_policy,
            version,
            idempotency_key,
            created_moment,
            sequence_no,
            global_sequence_no,
            reason_code,
            advanced_terms,
        )
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new_with_advanced_terms(
        account_id: String,
        generation_id: GenerationId,
        order_id: String,
        instrument_id: String,
        order_type: OrderType,
        side: OrderSide,
        requested_quantity: Quantity,
        remaining_quantity: Quantity,
        limit_price: Option<Price>,
        trigger_price: Option<Price>,
        protection_bps: Option<RateBps>,
        time_in_force: TimeInForce,
        status: OrderStatus,
        reservation_id: Option<String>,
        fill_policy: OrderFillPolicy,
        version: u64,
        idempotency_key: String,
        created_moment: u64,
        sequence_no: u64,
        global_sequence_no: u64,
        reason_code: Option<OrderReasonCode>,
        advanced_terms: Option<AdvancedOrderTermsV1>,
    ) -> Result<Self, OrderError> {
        let account_id = require_identifier(account_id, "accountId", 64)?;
        let order_id = require_identifier(order_id, "orderId", 128)?;
        let instrument_id = require_identifier(instrument_id, "instrumentId", 128)?;
        if requested_quantity.units() <= 0
            || remaining_quantity.units() > requested_quantity.units()
        {
            return Err(error(
                OrderErrorCode::InvalidQuantity,
                "order quantity range is invalid",
            ));
        }
        validate_order_fields(order_type, limit_price, trigger_price, protection_bps)?;
        validate_fill_policy(
            order_type,
            time_in_force,
            advanced_terms.is_some(),
            fill_policy,
        )?;
        let version = require_positive_i64(version, "version")?;
        let idempotency_key = require_identifier(idempotency_key, "idempotencyKey", 256)?;
        let created_moment = require_non_negative_i64(created_moment, "createdMoment")?;
        let sequence_no = require_non_negative_i64(sequence_no, "sequenceNo")?;
        let global_sequence_no = require_non_negative_i64(global_sequence_no, "globalSequenceNo")?;
        if status == OrderStatus::Completed && remaining_quantity.units() != 0 {
            return Err(error(
                OrderErrorCode::InvalidQuantity,
                "completed order must have zero remaining quantity",
            ));
        }
        if let Some(terms) = advanced_terms.as_ref() {
            terms.spec().validate_for_order(
                order_type,
                side,
                trigger_price,
                time_in_force,
                created_moment,
                protection_bps,
            )?;
            terms.validate_state(side, status)?;
            if terms.last_moment() < created_moment {
                return Err(error(
                    OrderErrorCode::InvalidOrderShape,
                    "高级订单状态时刻早于创建时刻",
                ));
            }
        }
        Ok(Self {
            account_id,
            generation_id,
            order_id,
            instrument_id,
            order_type,
            side,
            requested_quantity,
            remaining_quantity,
            limit_price,
            trigger_price,
            protection_bps,
            time_in_force,
            status,
            reservation_id: optional_identifier(reservation_id, "reservationId", 128)?,
            fill_policy,
            version,
            idempotency_key,
            created_moment,
            sequence_no,
            global_sequence_no,
            reason_code,
            advanced_terms,
        })
    }

    /// 返回所属账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回订单身份。
    #[must_use]
    pub fn order_id(&self) -> &str {
        &self.order_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回订单类型。
    #[must_use]
    pub const fn order_type(&self) -> OrderType {
        self.order_type
    }

    /// 返回方向。
    #[must_use]
    pub const fn side(&self) -> OrderSide {
        self.side
    }

    /// 返回请求的数量。
    #[must_use]
    pub const fn requested_quantity(&self) -> Quantity {
        self.requested_quantity
    }

    /// 返回剩余数量。
    #[must_use]
    pub const fn remaining_quantity(&self) -> Quantity {
        self.remaining_quantity
    }

    /// 返回可选上限价格。
    #[must_use]
    pub const fn limit_price(&self) -> Option<Price> {
        self.limit_price
    }

    /// 返回可选触发价格。
    #[must_use]
    pub const fn trigger_price(&self) -> Option<Price> {
        self.trigger_price
    }

    /// 返回可选保护利率。
    #[must_use]
    pub const fn protection_bps(&self) -> Option<RateBps> {
        self.protection_bps
    }

    /// 返回有效期限策略。
    #[must_use]
    pub const fn time_in_force(&self) -> TimeInForce {
        self.time_in_force
    }

    /// 返回生命周期状态。
    #[must_use]
    pub const fn status(&self) -> OrderStatus {
        self.status
    }

    /// 返回可选预占身份。
    #[must_use]
    pub fn reservation_id(&self) -> Option<&str> {
        self.reservation_id.as_deref()
    }

    /// 返回成交策略。
    #[must_use]
    pub const fn fill_policy(&self) -> OrderFillPolicy {
        self.fill_policy
    }

    /// 返回 optimistic 订单版本。
    #[must_use]
    pub const fn version(&self) -> u64 {
        self.version
    }

    /// 返回幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回创建 tick。
    #[must_use]
    pub const fn created_moment(&self) -> u64 {
        self.created_moment
    }

    /// 返回账户序列。
    #[must_use]
    pub const fn sequence_no(&self) -> u64 {
        self.sequence_no
    }

    /// 返回全局命令序列。
    #[must_use]
    pub const fn global_sequence_no(&self) -> u64 {
        self.global_sequence_no
    }

    /// 返回可选最新原因。
    #[must_use]
    pub const fn reason_code(&self) -> Option<OrderReasonCode> {
        self.reason_code
    }

    /// 返回高级条件条款。
    #[must_use]
    pub const fn advanced_terms(&self) -> Option<&AdvancedOrderTermsV1> {
        self.advanced_terms.as_ref()
    }

    /// 返回高级条件参数。
    #[must_use]
    pub fn advanced_spec(&self) -> Option<&AdvancedOrderSpecV1> {
        self.advanced_terms.as_ref().map(AdvancedOrderTermsV1::spec)
    }

    /// 判断订单是否使用明确 GTD 到期时刻。
    #[must_use]
    pub fn is_gtd(&self) -> bool {
        self.advanced_spec()
            .is_some_and(AdvancedOrderSpecV1::is_gtd)
    }

    /// 返回明确的游戏时间到期点。
    #[must_use]
    pub fn expires_at_moment(&self) -> Option<u64> {
        self.advanced_spec()
            .and_then(AdvancedOrderSpecV1::expires_at_moment)
    }

    /// 返回对外展示的有效期名称；GTD 由明确到期参数覆盖基础 GTC 字段。
    #[must_use]
    pub fn effective_time_in_force_name(&self) -> &'static str {
        if self.is_gtd() {
            "GTD"
        } else {
            self.time_in_force.persisted_name()
        }
    }

    /// 返回 OCO 组身份。
    #[must_use]
    pub fn oco_group_id(&self) -> Option<&str> {
        self.advanced_terms
            .as_ref()
            .and_then(AdvancedOrderTermsV1::oco_group_id)
    }

    /// 返回已锁存触发证据。
    #[must_use]
    pub fn trigger_lock(&self) -> Option<&TriggerLockV1> {
        self.advanced_terms
            .as_ref()
            .and_then(AdvancedOrderTermsV1::trigger_lock)
    }

    /// 返回移动止损当前单调极值。
    #[must_use]
    pub fn trailing_extreme_price(&self) -> Option<Price> {
        self.advanced_terms
            .as_ref()
            .and_then(AdvancedOrderTermsV1::trailing_extreme_price)
    }

    /// 返回版本递增 copy 在下一个生命周期状态。
    pub fn transition(
        &self,
        next_remaining: Quantity,
        next_status: OrderStatus,
        next_reservation_id: Option<String>,
        next_reason: Option<OrderReasonCode>,
    ) -> Result<Self, OrderError> {
        self.transition_with_advanced_terms(
            next_remaining,
            next_status,
            next_reservation_id,
            next_reason,
            self.advanced_terms.clone(),
        )
    }

    /// 返回同时更新高级条款的版本递增副本。
    pub fn transition_with_advanced_terms(
        &self,
        next_remaining: Quantity,
        next_status: OrderStatus,
        next_reservation_id: Option<String>,
        next_reason: Option<OrderReasonCode>,
        next_advanced_terms: Option<AdvancedOrderTermsV1>,
    ) -> Result<Self, OrderError> {
        if self.status.is_terminal() {
            return Err(error(
                OrderErrorCode::TerminalOrder,
                "terminal orders cannot transition",
            ));
        }
        if !self.status.can_transition_to(next_status) {
            return Err(error(
                OrderErrorCode::IllegalStatusTransition,
                "illegal order status transition",
            ));
        }
        let version = self
            .version
            .checked_add(1)
            .ok_or_else(|| error(OrderErrorCode::Overflow, "order version overflow"))?;
        Self::new_with_advanced_terms(
            self.account_id.clone(),
            self.generation_id,
            self.order_id.clone(),
            self.instrument_id.clone(),
            self.order_type,
            self.side,
            self.requested_quantity,
            next_remaining,
            self.limit_price,
            self.trigger_price,
            self.protection_bps,
            self.time_in_force,
            next_status,
            next_reservation_id,
            self.fill_policy,
            version,
            self.idempotency_key.clone(),
            self.created_moment,
            self.sequence_no,
            self.global_sequence_no,
            next_reason,
            next_advanced_terms,
        )
    }

    /// 返回版本递增观察的 相同状态。
    pub fn observe(&self, reason: OrderReasonCode) -> Result<Self, OrderError> {
        self.observe_with_advanced_terms(reason, self.advanced_terms.clone())
    }

    /// 返回同时更新高级条款的版本递增观察。
    pub fn observe_with_advanced_terms(
        &self,
        reason: OrderReasonCode,
        next_advanced_terms: Option<AdvancedOrderTermsV1>,
    ) -> Result<Self, OrderError> {
        if self.status.is_terminal() {
            return Err(error(
                OrderErrorCode::TerminalOrder,
                "terminal order cannot receive observations",
            ));
        }
        let version = self
            .version
            .checked_add(1)
            .ok_or_else(|| error(OrderErrorCode::Overflow, "order version overflow"))?;
        Self::new_with_advanced_terms(
            self.account_id.clone(),
            self.generation_id,
            self.order_id.clone(),
            self.instrument_id.clone(),
            self.order_type,
            self.side,
            self.requested_quantity,
            self.remaining_quantity,
            self.limit_price,
            self.trigger_price,
            self.protection_bps,
            self.time_in_force,
            self.status,
            self.reservation_id.clone(),
            self.fill_policy,
            version,
            self.idempotency_key.clone(),
            self.created_moment,
            self.sequence_no,
            self.global_sequence_no,
            Some(reason),
            next_advanced_terms,
        )
    }

    /// 按公司目录股票主键映射重建订单，并保持全部条款、版本和序号不变。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, OrderError> {
        Self::new_with_advanced_terms(
            self.account_id.clone(),
            self.generation_id,
            self.order_id.clone(),
            map_stock_instrument_id(&self.instrument_id, instrument_ids)?,
            self.order_type,
            self.side,
            self.requested_quantity,
            self.remaining_quantity,
            self.limit_price,
            self.trigger_price,
            self.protection_bps,
            self.time_in_force,
            self.status,
            self.reservation_id.clone(),
            self.fill_policy,
            self.version,
            self.idempotency_key.clone(),
            self.created_moment,
            self.sequence_no,
            self.global_sequence_no,
            self.reason_code,
            self.advanced_terms.clone(),
        )
    }
}

pub(crate) fn validate_order_fields(
    order_type: OrderType,
    limit_price: Option<Price>,
    trigger_price: Option<Price>,
    protection_bps: Option<RateBps>,
) -> Result<(), OrderError> {
    let valid = match order_type {
        OrderType::Market => {
            limit_price.is_none() && trigger_price.is_none() && protection_bps.is_none()
        }
        OrderType::Limit => {
            limit_price.is_some() && trigger_price.is_none() && protection_bps.is_none()
        }
        OrderType::BasicStop => {
            limit_price.is_none()
                && trigger_price.is_some()
                && protection_bps.is_some_and(|value| value.minor_units() >= 0)
        }
    };
    if !valid {
        return Err(error(
            OrderErrorCode::InvalidOrderShape,
            "order fields do not match the MVP order type",
        ));
    }
    Ok(())
}

pub(crate) fn validate_fill_policy(
    order_type: OrderType,
    time_in_force: TimeInForce,
    has_advanced_terms: bool,
    fill_policy: OrderFillPolicy,
) -> Result<(), OrderError> {
    match fill_policy {
        OrderFillPolicy::PartialCancel => Ok(()),
        OrderFillPolicy::RemainingActive
            if time_in_force != TimeInForce::Gtc
                || has_advanced_terms
                || order_type == OrderType::BasicStop =>
        {
            Err(error(
                OrderErrorCode::UnsupportedFillPolicy,
                "REMAINING_ACTIVE requires a GTC market or limit order without advanced terms",
            ))
        }
        OrderFillPolicy::RemainingActive => Ok(()),
        OrderFillPolicy::Day if time_in_force != TimeInForce::Day => Err(error(
            OrderErrorCode::UnsupportedFillPolicy,
            "DAY fill policy requires DAY time in force",
        )),
        OrderFillPolicy::Day => Ok(()),
    }
}
