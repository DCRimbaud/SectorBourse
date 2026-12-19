//! 不可变订单提交、撤单和观察命令。

use crate::error::error;
use crate::order::validate_order_fields;
use crate::text::{
    map_stock_instrument_id, require_identifier, require_non_negative_i64, require_positive_i64,
    require_sha256,
};
use crate::{AdvancedOrderSpecV1, MarketObservationV1};
use crate::{
    OrderError, OrderErrorCode, OrderFillPolicy, OrderReasonCode, OrderSide, OrderStatus,
    OrderType, TimeInForce,
};
use std::collections::BTreeMap;
use sxb_types::{GenerationId, MarginLeverageV1, Price, Quantity, RateBps};

/// 不可变 client 订单-提交意图。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OrderSubmissionCommandV1 {
    account_id: String,
    instrument_id: String,
    order_type: OrderType,
    side: OrderSide,
    requested_quantity: Quantity,
    limit_price: Option<Price>,
    trigger_price: Option<Price>,
    protection_bps: Option<RateBps>,
    time_in_force: TimeInForce,
    generation_id: GenerationId,
    idempotency_key: String,
    created_moment: u64,
    global_sequence_no: u64,
    advanced_spec: Option<AdvancedOrderSpecV1>,
    margin_leverage: MarginLeverageV1,
    fill_policy: OrderFillPolicy,
}

impl OrderSubmissionCommandV1 {
    /// 创建一个已校验提交意图。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        account_id: String,
        instrument_id: String,
        order_type: OrderType,
        side: OrderSide,
        requested_quantity: Quantity,
        limit_price: Option<Price>,
        trigger_price: Option<Price>,
        protection_bps: Option<RateBps>,
        time_in_force: TimeInForce,
        generation_id: GenerationId,
        idempotency_key: String,
        created_moment: u64,
        global_sequence_no: u64,
    ) -> Result<Self, OrderError> {
        Self::new_with_advanced_spec(
            account_id,
            instrument_id,
            order_type,
            side,
            requested_quantity,
            limit_price,
            trigger_price,
            protection_bps,
            time_in_force,
            generation_id,
            idempotency_key,
            created_moment,
            global_sequence_no,
            None,
        )
    }

    /// 创建带高级条件参数的提交意图。
    #[allow(clippy::too_many_arguments)]
    pub fn new_with_advanced_spec(
        account_id: String,
        instrument_id: String,
        order_type: OrderType,
        side: OrderSide,
        requested_quantity: Quantity,
        limit_price: Option<Price>,
        trigger_price: Option<Price>,
        protection_bps: Option<RateBps>,
        time_in_force: TimeInForce,
        generation_id: GenerationId,
        idempotency_key: String,
        created_moment: u64,
        global_sequence_no: u64,
        advanced_spec: Option<AdvancedOrderSpecV1>,
    ) -> Result<Self, OrderError> {
        Self::new_with_advanced_spec_and_leverage(
            account_id,
            instrument_id,
            order_type,
            side,
            requested_quantity,
            limit_price,
            trigger_price,
            protection_bps,
            time_in_force,
            generation_id,
            idempotency_key,
            created_moment,
            global_sequence_no,
            advanced_spec,
            MarginLeverageV1::defaults(),
        )
    }

    /// 创建带高级条件参数和逐单保证金杠杆的提交意图。
    #[allow(clippy::too_many_arguments)]
    pub fn new_with_advanced_spec_and_leverage(
        account_id: String,
        instrument_id: String,
        order_type: OrderType,
        side: OrderSide,
        requested_quantity: Quantity,
        limit_price: Option<Price>,
        trigger_price: Option<Price>,
        protection_bps: Option<RateBps>,
        time_in_force: TimeInForce,
        generation_id: GenerationId,
        idempotency_key: String,
        created_moment: u64,
        global_sequence_no: u64,
        advanced_spec: Option<AdvancedOrderSpecV1>,
        margin_leverage: MarginLeverageV1,
    ) -> Result<Self, OrderError> {
        Self::new_with_advanced_spec_leverage_and_fill_policy(
            account_id,
            instrument_id,
            order_type,
            side,
            requested_quantity,
            limit_price,
            trigger_price,
            protection_bps,
            time_in_force,
            generation_id,
            idempotency_key,
            created_moment,
            global_sequence_no,
            advanced_spec,
            margin_leverage,
            OrderFillPolicy::PartialCancel,
        )
    }

    /// 创建带高级条款、杠杆和显式剩余量策略的提交意图。
    #[allow(clippy::too_many_arguments)]
    pub fn new_with_advanced_spec_leverage_and_fill_policy(
        account_id: String,
        instrument_id: String,
        order_type: OrderType,
        side: OrderSide,
        requested_quantity: Quantity,
        limit_price: Option<Price>,
        trigger_price: Option<Price>,
        protection_bps: Option<RateBps>,
        time_in_force: TimeInForce,
        generation_id: GenerationId,
        idempotency_key: String,
        created_moment: u64,
        global_sequence_no: u64,
        advanced_spec: Option<AdvancedOrderSpecV1>,
        margin_leverage: MarginLeverageV1,
        fill_policy: OrderFillPolicy,
    ) -> Result<Self, OrderError> {
        if requested_quantity.units() <= 0 {
            return Err(error(
                OrderErrorCode::InvalidQuantity,
                "requested quantity must be strictly positive",
            ));
        }
        validate_order_fields(order_type, limit_price, trigger_price, protection_bps)?;
        let created_moment = require_non_negative_i64(created_moment, "createdMoment")?;
        if let Some(spec) = advanced_spec.as_ref() {
            spec.validate_for_order(
                order_type,
                side,
                trigger_price,
                time_in_force,
                created_moment,
                protection_bps,
            )?;
        }
        if fill_policy == OrderFillPolicy::RemainingActive
            && (time_in_force != TimeInForce::Gtc
                || advanced_spec.is_some()
                || order_type == OrderType::BasicStop)
        {
            return Err(error(
                OrderErrorCode::UnsupportedFillPolicy,
                "REMAINING_ACTIVE requires a GTC market or limit order without advanced terms",
            ));
        }
        if fill_policy == OrderFillPolicy::Day {
            return Err(error(
                OrderErrorCode::UnsupportedFillPolicy,
                "DAY fill policy is not supported by order submission",
            ));
        }
        Ok(Self {
            account_id: require_identifier(account_id, "accountId", 64)?,
            instrument_id: require_identifier(instrument_id, "instrumentId", 128)?,
            order_type,
            side,
            requested_quantity,
            limit_price,
            trigger_price,
            protection_bps,
            time_in_force,
            generation_id,
            idempotency_key: require_identifier(idempotency_key, "idempotencyKey", 256)?,
            created_moment,
            global_sequence_no: require_non_negative_i64(global_sequence_no, "globalSequenceNo")?,
            advanced_spec,
            margin_leverage,
            fill_policy,
        })
    }

    /// 返回所属账户。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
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

    /// 返回可选上限。
    #[must_use]
    pub const fn limit_price(&self) -> Option<Price> {
        self.limit_price
    }

    /// 返回可选触发。
    #[must_use]
    pub const fn trigger_price(&self) -> Option<Price> {
        self.trigger_price
    }

    /// 返回可选保护。
    #[must_use]
    pub const fn protection_bps(&self) -> Option<RateBps> {
        self.protection_bps
    }

    /// 返回有效期限策略。
    #[must_use]
    pub const fn time_in_force(&self) -> TimeInForce {
        self.time_in_force
    }

    /// 返回部分成交后的剩余量策略。
    #[must_use]
    pub const fn fill_policy(&self) -> OrderFillPolicy {
        self.fill_policy
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回 client 幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回创建 tick。
    #[must_use]
    pub const fn created_moment(&self) -> u64 {
        self.created_moment
    }

    /// 返回显式或 有序全局序列。
    #[must_use]
    pub const fn global_sequence_no(&self) -> u64 {
        self.global_sequence_no
    }

    /// 返回高级条件参数。
    #[must_use]
    pub const fn advanced_spec(&self) -> Option<&AdvancedOrderSpecV1> {
        self.advanced_spec.as_ref()
    }

    /// 返回逐单保证金杠杆。
    #[must_use]
    pub const fn margin_leverage(&self) -> MarginLeverageV1 {
        self.margin_leverage
    }

    /// 返回 OCO 组身份。
    #[must_use]
    pub fn oco_group_id(&self) -> Option<&str> {
        self.advanced_spec
            .as_ref()
            .and_then(AdvancedOrderSpecV1::oco_group_id)
    }

    /// 按公司目录股票主键映射重建提交命令，并保持数量、条款、杠杆和序列不变。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, OrderError> {
        Self::new_with_advanced_spec_leverage_and_fill_policy(
            self.account_id.clone(),
            map_stock_instrument_id(&self.instrument_id, instrument_ids)?,
            self.order_type,
            self.side,
            self.requested_quantity,
            self.limit_price,
            self.trigger_price,
            self.protection_bps,
            self.time_in_force,
            self.generation_id,
            self.idempotency_key.clone(),
            self.created_moment,
            self.global_sequence_no,
            self.advanced_spec.clone(),
            self.margin_leverage,
            self.fill_policy,
        )
    }
}

/// 不可变的乐观撤单或 DAY 过期命令。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OrderCancelCommandV1 {
    account_id: String,
    order_id: String,
    expected_version: u64,
    target_status: OrderStatus,
    reason_code: OrderReasonCode,
    tick: u64,
    generation_id: GenerationId,
    idempotency_key: String,
    global_sequence_no: u64,
}

impl OrderCancelCommandV1 {
    /// 创建一个已校验的终态撤单命令。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        account_id: String,
        order_id: String,
        expected_version: u64,
        target_status: OrderStatus,
        reason_code: OrderReasonCode,
        tick: u64,
        generation_id: GenerationId,
        idempotency_key: String,
        global_sequence_no: u64,
    ) -> Result<Self, OrderError> {
        if target_status != OrderStatus::Cancelled && target_status != OrderStatus::Expired {
            return Err(error(
                OrderErrorCode::InvalidStatus,
                "cancel target must be CANCELLED or EXPIRED",
            ));
        }
        Ok(Self {
            account_id: require_identifier(account_id, "accountId", 64)?,
            order_id: require_identifier(order_id, "orderId", 128)?,
            expected_version: require_positive_i64(expected_version, "expectedVersion")?,
            target_status,
            reason_code,
            tick: require_non_negative_i64(tick, "tick")?,
            generation_id,
            idempotency_key: require_identifier(idempotency_key, "idempotencyKey", 256)?,
            global_sequence_no: require_non_negative_i64(global_sequence_no, "globalSequenceNo")?,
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

    /// 返回预期订单版本。
    #[must_use]
    pub const fn expected_version(&self) -> u64 {
        self.expected_version
    }

    /// 返回终态目标。
    #[must_use]
    pub const fn target_status(&self) -> OrderStatus {
        self.target_status
    }

    /// 返回原因。
    #[must_use]
    pub const fn reason_code(&self) -> OrderReasonCode {
        self.reason_code
    }

    /// 返回命令 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回全局序列。
    #[must_use]
    pub const fn global_sequence_no(&self) -> u64 {
        self.global_sequence_no
    }
}

/// 不可变非终态订单-状态观察命令。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OrderObservationCommandV1 {
    account_id: String,
    order_id: String,
    expected_version: u64,
    generation_id: GenerationId,
    target_status: OrderStatus,
    reason_code: OrderReasonCode,
    tick: u64,
    attempt_id: String,
    snapshot_hash: String,
    global_sequence_no: u64,
}

impl OrderObservationCommandV1 {
    /// 创建一个已校验观察命令。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        account_id: String,
        order_id: String,
        expected_version: u64,
        generation_id: GenerationId,
        target_status: OrderStatus,
        reason_code: OrderReasonCode,
        tick: u64,
        attempt_id: String,
        snapshot_hash: String,
        global_sequence_no: u64,
    ) -> Result<Self, OrderError> {
        if target_status.is_terminal() || target_status == OrderStatus::PartiallyFilled {
            return Err(error(
                OrderErrorCode::InvalidStatus,
                "observation target must be non-terminal and not PARTIALLY_FILLED",
            ));
        }
        Ok(Self {
            account_id: require_identifier(account_id, "accountId", 64)?,
            order_id: require_identifier(order_id, "orderId", 128)?,
            expected_version: require_positive_i64(expected_version, "expectedVersion")?,
            generation_id,
            target_status,
            reason_code,
            tick: require_non_negative_i64(tick, "tick")?,
            attempt_id: require_identifier(attempt_id, "attemptId", 128)?,
            snapshot_hash: require_sha256(snapshot_hash, "snapshotHash")?,
            global_sequence_no: require_non_negative_i64(global_sequence_no, "globalSequenceNo")?,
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

    /// 返回预期订单版本。
    #[must_use]
    pub const fn expected_version(&self) -> u64 {
        self.expected_version
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回目标状态。
    #[must_use]
    pub const fn target_status(&self) -> OrderStatus {
        self.target_status
    }

    /// 返回原因。
    #[must_use]
    pub const fn reason_code(&self) -> OrderReasonCode {
        self.reason_code
    }

    /// 返回观察 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回尝试身份。
    #[must_use]
    pub fn attempt_id(&self) -> &str {
        &self.attempt_id
    }

    /// 返回已提交快照哈希。
    #[must_use]
    pub fn snapshot_hash(&self) -> &str {
        &self.snapshot_hash
    }

    /// 返回全局序列。
    #[must_use]
    pub const fn global_sequence_no(&self) -> u64 {
        self.global_sequence_no
    }
}

/// 不可变高级条件单市场观测命令。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedOrderMarketCommandV1 {
    account_id: String,
    order_id: String,
    expected_version: u64,
    generation_id: GenerationId,
    observation: MarketObservationV1,
    attempt_id: String,
    global_sequence_no: u64,
}

impl AdvancedOrderMarketCommandV1 {
    /// 创建一个已校验市场观测命令。
    pub fn new(
        account_id: String,
        order_id: String,
        expected_version: u64,
        generation_id: GenerationId,
        observation: MarketObservationV1,
        attempt_id: String,
        global_sequence_no: u64,
    ) -> Result<Self, OrderError> {
        Ok(Self {
            account_id: require_identifier(account_id, "accountId", 64)?,
            order_id: require_identifier(order_id, "orderId", 128)?,
            expected_version: require_positive_i64(expected_version, "expectedVersion")?,
            generation_id,
            observation,
            attempt_id: require_identifier(attempt_id, "attemptId", 128)?,
            global_sequence_no: require_non_negative_i64(global_sequence_no, "globalSequenceNo")?,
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

    /// 返回预期订单版本。
    #[must_use]
    pub const fn expected_version(&self) -> u64 {
        self.expected_version
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回不可变市场观测。
    #[must_use]
    pub const fn observation(&self) -> &MarketObservationV1 {
        &self.observation
    }

    /// 返回 observation 幂等尝试身份。
    #[must_use]
    pub fn attempt_id(&self) -> &str {
        &self.attempt_id
    }

    /// 返回统一命令序列。
    #[must_use]
    pub const fn global_sequence_no(&self) -> u64 {
        self.global_sequence_no
    }
}

/// 不可变 GTD 到期扫描命令。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedOrderExpiryCommandV1 {
    account_id: String,
    generation_id: GenerationId,
    current_moment: u64,
    idempotency_key: String,
    global_sequence_no: u64,
}

impl AdvancedOrderExpiryCommandV1 {
    /// 创建一个已校验到期扫描命令。
    pub fn new(
        account_id: String,
        generation_id: GenerationId,
        current_moment: u64,
        idempotency_key: String,
        global_sequence_no: u64,
    ) -> Result<Self, OrderError> {
        Ok(Self {
            account_id: require_identifier(account_id, "accountId", 64)?,
            generation_id,
            current_moment: require_non_negative_i64(current_moment, "currentMoment")?,
            idempotency_key: require_identifier(idempotency_key, "idempotencyKey", 256)?,
            global_sequence_no: require_non_negative_i64(global_sequence_no, "globalSequenceNo")?,
        })
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回当前游戏时刻。
    #[must_use]
    pub const fn current_moment(&self) -> u64 {
        self.current_moment
    }

    /// 返回事件关联使用的幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回统一命令序列。
    #[must_use]
    pub const fn global_sequence_no(&self) -> u64 {
        self.global_sequence_no
    }
}
