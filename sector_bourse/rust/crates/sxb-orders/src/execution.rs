//! 现金订单规划、暂存成交、持仓批次和跨语言共享的不可变执行值。
//!
//! 本模块校验 MVP 订单字段形状、成交价格与数量、持仓批次和确定性执行原因。MARKET 不接受价格
//! 字段，LIMIT 只能带限价，BASIC_STOP 只能带触发价和非负保护；金额与数量范围保持有符号 64 位整数
//! 兼容，即使 Rust 持仓数量使用非负 u64。
//!
//! 本模块只保存值，不持久化订单、不预占现金、不发布账本交易、不修改持仓 owner，也不访问文件、
//! 游戏、UI 或 JNI。跨 owner 发布与回滚仍由应用层负责。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use crate::error::error;
use crate::text::{
    map_stock_instrument_id, optional_identifier, require_identifier, require_non_negative_i64,
    require_positive_i64, require_sha256,
};
use crate::{
    OrderError, OrderErrorCode, OrderFillPolicy, OrderSide, OrderSortKeyV1, OrderStatus,
    OrderSubmissionCommandV1, OrderType,
};
use std::collections::BTreeMap;
use sxb_ledger::LedgerTransaction;
use sxb_types::{GenerationId, Money, Price, Quantity, RateBps};

/// 一个执行 tick 在其交易日中的强类型位置。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum ExecutionDayTickFenceV1 {
    /// 不最终 tick 的日。
    WithinDay,
    /// 最终可执行 tick 的日。
    FinalTickOfDay,
}

impl ExecutionDayTickFenceV1 {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::WithinDay => "WITHIN_DAY",
            Self::FinalTickOfDay => "FINAL_TICK_OF_DAY",
        }
    }
}

/// 稳定原因用于一个执行投影。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum ExecutionProjectionReasonCode {
    /// 已提出完整请求数量。
    Filled,
    /// 流动性预算或批次取整阻止执行。
    LiquidityStall,
    /// Stop 触发不达到。
    PendingTrigger,
    /// 报价违反保护边界。
    PendingProtection,
    /// 部分成交保持数量活动。
    RemainderActive,
    /// 部分成交后取消剩余数量。
    RemainderCancelled,
    /// 日-有效 remainder 已过期。
    DayExpired,
}

impl ExecutionProjectionReasonCode {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Filled => "FILLED",
            Self::LiquidityStall => "LIQUIDITY_STALL",
            Self::PendingTrigger => "PENDING_TRIGGER",
            Self::PendingProtection => "PENDING_PROTECTION",
            Self::RemainderActive => "REMAINDER_ACTIVE",
            Self::RemainderCancelled => "REMAINDER_CANCELLED",
            Self::DayExpired => "DAY_EXPIRED",
        }
    }
}

/// 显式 treatment 的 unfilled 订单 remainder。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum RemainderAction {
    /// 取消剩余数量。
    CancelRemainder,
    /// 保持剩余数量活动。
    RemainActive,
    /// Expire remainder.
    Expire,
    /// 等待且不创建成交。
    Wait,
}

impl RemainderAction {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::CancelRemainder => "CANCEL_REMAINDER",
            Self::RemainActive => "REMAIN_ACTIVE",
            Self::Expire => "EXPIRE",
            Self::Wait => "WAIT",
        }
    }
}

/// 不可变阶段 2 执行输入投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ExecutionIntentV1 {
    intent_id: String,
    client_request_id: String,
    generation_id: GenerationId,
    instrument_id: String,
    side: OrderSide,
    quantity: Quantity,
    order_type: OrderType,
    fill_policy: OrderFillPolicy,
    limit_price: Option<Price>,
    trigger_price: Option<Price>,
    protection_bps: Option<RateBps>,
    sort_key: OrderSortKeyV1,
}

impl ExecutionIntentV1 {
    /// 创建一个完整地已校验 MVP 执行意图。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        intent_id: String,
        client_request_id: String,
        generation_id: GenerationId,
        instrument_id: String,
        side: OrderSide,
        quantity: Quantity,
        order_type: OrderType,
        fill_policy: OrderFillPolicy,
        limit_price: Option<Price>,
        trigger_price: Option<Price>,
        protection_bps: Option<RateBps>,
        sort_key: OrderSortKeyV1,
    ) -> Result<Self, OrderError> {
        let intent_id = require_identifier(intent_id, "intentId", 128)?;
        let client_request_id = require_identifier(client_request_id, "clientRequestId", 128)?;
        let instrument_id = require_identifier(instrument_id, "instrumentId", 128)?;
        if quantity.units() <= 0 {
            return Err(error(
                OrderErrorCode::InvalidQuantity,
                "execution quantity must be strictly positive",
            ));
        }
        let expected_fields = match order_type {
            OrderType::Market => (false, false, false),
            OrderType::Limit => (true, false, false),
            OrderType::BasicStop => (false, true, true),
        };
        if (
            limit_price.is_some(),
            trigger_price.is_some(),
            protection_bps.is_some(),
        ) != expected_fields
        {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "order fields do not match the MVP order type",
            ));
        }
        if protection_bps.is_some_and(|value| value.minor_units() < 0) {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "basic-stop protection must be non-negative",
            ));
        }
        Ok(Self {
            intent_id,
            client_request_id,
            generation_id,
            instrument_id,
            side,
            quantity,
            order_type,
            fill_policy,
            limit_price,
            trigger_price,
            protection_bps,
            sort_key,
        })
    }

    /// 返回意图身份。
    #[must_use]
    pub fn intent_id(&self) -> &str {
        &self.intent_id
    }
    /// 返回 client 请求身份。
    #[must_use]
    pub fn client_request_id(&self) -> &str {
        &self.client_request_id
    }
    /// 返回代 栅栏。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }
    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }
    /// 返回方向。
    #[must_use]
    pub const fn side(&self) -> OrderSide {
        self.side
    }
    /// 返回数量。
    #[must_use]
    pub const fn quantity(&self) -> Quantity {
        self.quantity
    }
    /// 返回订单类型。
    #[must_use]
    pub const fn order_type(&self) -> OrderType {
        self.order_type
    }
    /// 返回成交策略。
    #[must_use]
    pub const fn fill_policy(&self) -> OrderFillPolicy {
        self.fill_policy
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
    /// 返回确定性 sort 键。
    #[must_use]
    pub const fn sort_key(&self) -> &OrderSortKeyV1 {
        &self.sort_key
    }
}

/// 不可变的子成交提案。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FillProposalV1 {
    proposal_id: String,
    intent_id: String,
    generation_id: GenerationId,
    tick: u64,
    executable_quantity: Quantity,
    reference_price: Price,
    fill_price: Price,
    temporary_impact_bps: RateBps,
    requested_permanent_impact_bps: RateBps,
    realized_permanent_impact_bps: RateBps,
    remainder_instruction_id: Option<String>,
    participant_liquidity_input_hash: String,
    market_base_snapshot_hash: String,
}

impl FillProposalV1 {
    /// 创建一个已校验成交提案。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        proposal_id: String,
        intent_id: String,
        generation_id: GenerationId,
        tick: u64,
        executable_quantity: Quantity,
        reference_price: Price,
        fill_price: Price,
        temporary_impact_bps: RateBps,
        requested_permanent_impact_bps: RateBps,
        realized_permanent_impact_bps: RateBps,
        remainder_instruction_id: Option<String>,
        participant_liquidity_input_hash: String,
        market_base_snapshot_hash: String,
    ) -> Result<Self, OrderError> {
        if executable_quantity.units() <= 0
            || temporary_impact_bps.minor_units() < 0
            || requested_permanent_impact_bps.minor_units() < 0
            || realized_permanent_impact_bps.minor_units() < 0
        {
            return Err(error(
                OrderErrorCode::InvalidQuantity,
                "fill quantity must be positive and impacts non-negative",
            ));
        }
        Ok(Self {
            proposal_id: require_identifier(proposal_id, "proposalId", 128)?,
            intent_id: require_identifier(intent_id, "intentId", 128)?,
            generation_id,
            tick: require_non_negative_i64(tick, "tick")?,
            executable_quantity,
            reference_price,
            fill_price,
            temporary_impact_bps,
            requested_permanent_impact_bps,
            realized_permanent_impact_bps,
            remainder_instruction_id: optional_identifier(
                remainder_instruction_id,
                "remainderInstructionId",
                128,
            )?,
            participant_liquidity_input_hash: require_sha256(
                participant_liquidity_input_hash,
                "participantLiquidityInputHash",
            )?,
            market_base_snapshot_hash: require_sha256(
                market_base_snapshot_hash,
                "marketBaseSnapshotHash",
            )?,
        })
    }

    /// 返回提案身份。
    #[must_use]
    pub fn proposal_id(&self) -> &str {
        &self.proposal_id
    }
    /// 返回意图身份。
    #[must_use]
    pub fn intent_id(&self) -> &str {
        &self.intent_id
    }
    /// 返回代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }
    /// 返回 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }
    /// 返回可执行数量。
    #[must_use]
    pub const fn executable_quantity(&self) -> Quantity {
        self.executable_quantity
    }
    /// 返回引用价格。
    #[must_use]
    pub const fn reference_price(&self) -> Price {
        self.reference_price
    }
    /// 返回成交价格。
    #[must_use]
    pub const fn fill_price(&self) -> Price {
        self.fill_price
    }
    /// 返回 temporary 冲击。
    #[must_use]
    pub const fn temporary_impact_bps(&self) -> RateBps {
        self.temporary_impact_bps
    }
    /// 返回请求的永久冲击。
    #[must_use]
    pub const fn requested_permanent_impact_bps(&self) -> RateBps {
        self.requested_permanent_impact_bps
    }
    /// 返回已实现永久冲击。
    #[must_use]
    pub const fn realized_permanent_impact_bps(&self) -> RateBps {
        self.realized_permanent_impact_bps
    }
    /// 返回可选 remainder 身份。
    #[must_use]
    pub fn remainder_instruction_id(&self) -> Option<&str> {
        self.remainder_instruction_id.as_deref()
    }
    /// 返回参与者输入哈希。
    #[must_use]
    pub fn participant_liquidity_input_hash(&self) -> &str {
        &self.participant_liquidity_input_hash
    }
    /// 返回市场基准哈希。
    #[must_use]
    pub fn market_base_snapshot_hash(&self) -> &str {
        &self.market_base_snapshot_hash
    }
}

/// 不可变指令用于 unfilled 数量。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RemainderInstructionV1 {
    remainder_instruction_id: String,
    intent_id: String,
    remaining_quantity: Quantity,
    action: RemainderAction,
    reason_code: ExecutionProjectionReasonCode,
}

impl RemainderInstructionV1 {
    /// 创建一个已校验 remainder 指令。
    pub fn new(
        remainder_instruction_id: String,
        intent_id: String,
        remaining_quantity: Quantity,
        action: RemainderAction,
        reason_code: ExecutionProjectionReasonCode,
    ) -> Result<Self, OrderError> {
        if remaining_quantity.units() <= 0 {
            return Err(error(
                OrderErrorCode::InvalidQuantity,
                "remaining quantity must be strictly positive",
            ));
        }
        let valid = match action {
            RemainderAction::CancelRemainder => {
                reason_code == ExecutionProjectionReasonCode::RemainderCancelled
            }
            RemainderAction::RemainActive => {
                reason_code == ExecutionProjectionReasonCode::RemainderActive
            }
            RemainderAction::Expire => reason_code == ExecutionProjectionReasonCode::DayExpired,
            RemainderAction::Wait => matches!(
                reason_code,
                ExecutionProjectionReasonCode::LiquidityStall
                    | ExecutionProjectionReasonCode::PendingTrigger
                    | ExecutionProjectionReasonCode::PendingProtection
            ),
        };
        if !valid {
            return Err(error(
                OrderErrorCode::InvalidStatus,
                "remainder action does not match reason",
            ));
        }
        Ok(Self {
            remainder_instruction_id: require_identifier(
                remainder_instruction_id,
                "remainderInstructionId",
                128,
            )?,
            intent_id: require_identifier(intent_id, "intentId", 128)?,
            remaining_quantity,
            action,
            reason_code,
        })
    }
    /// 返回指令身份。
    #[must_use]
    pub fn remainder_instruction_id(&self) -> &str {
        &self.remainder_instruction_id
    }
    /// 返回意图身份。
    #[must_use]
    pub fn intent_id(&self) -> &str {
        &self.intent_id
    }
    /// 返回剩余数量。
    #[must_use]
    pub const fn remaining_quantity(&self) -> Quantity {
        self.remaining_quantity
    }
    /// 返回 action。
    #[must_use]
    pub const fn action(&self) -> RemainderAction {
        self.action
    }
    /// 返回原因。
    #[must_use]
    pub const fn reason_code(&self) -> ExecutionProjectionReasonCode {
        self.reason_code
    }
}

/// 不可变 cash-fill 命令。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CashFillExecutionCommandV1 {
    account_id: String,
    order_id: String,
    expected_order_version: u64,
    generation_id: GenerationId,
    expected_ledger_version: u64,
    proposal: FillProposalV1,
    transaction_tick: u64,
    transaction_id: String,
    transaction_idempotency_key: String,
    fill_id: String,
    risk_policy_id: String,
    risk_policy_hash: String,
    execution_snapshot_hash: String,
    expire_remainder: bool,
    remainder_instruction: Option<RemainderInstructionV1>,
    global_sequence_no: u64,
}

impl CashFillExecutionCommandV1 {
    /// 创建一个已校验成交命令。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        account_id: String,
        order_id: String,
        expected_order_version: u64,
        generation_id: GenerationId,
        expected_ledger_version: u64,
        proposal: FillProposalV1,
        transaction_tick: u64,
        transaction_id: String,
        transaction_idempotency_key: String,
        fill_id: String,
        risk_policy_id: String,
        risk_policy_hash: String,
        execution_snapshot_hash: String,
        expire_remainder: bool,
        remainder_instruction: Option<RemainderInstructionV1>,
        global_sequence_no: u64,
    ) -> Result<Self, OrderError> {
        Ok(Self {
            account_id: require_identifier(account_id, "accountId", 64)?,
            order_id: require_identifier(order_id, "orderId", 128)?,
            expected_order_version: require_positive_i64(
                expected_order_version,
                "expectedOrderVersion",
            )?,
            generation_id,
            expected_ledger_version: require_non_negative_i64(
                expected_ledger_version,
                "expectedLedgerVersion",
            )?,
            proposal,
            transaction_tick: require_non_negative_i64(transaction_tick, "transactionTick")?,
            transaction_id: require_identifier(transaction_id, "transactionId", 128)?,
            transaction_idempotency_key: require_identifier(
                transaction_idempotency_key,
                "transactionIdempotencyKey",
                256,
            )?,
            fill_id: require_identifier(fill_id, "fillId", 128)?,
            risk_policy_id: require_identifier(risk_policy_id, "riskPolicyId", 128)?,
            risk_policy_hash: require_sha256(risk_policy_hash, "riskPolicyHash")?,
            execution_snapshot_hash: require_sha256(
                execution_snapshot_hash,
                "executionSnapshotHash",
            )?,
            expire_remainder,
            remainder_instruction,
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
    pub const fn expected_order_version(&self) -> u64 {
        self.expected_order_version
    }
    /// 返回代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }
    /// 返回预期账本版本。
    #[must_use]
    pub const fn expected_ledger_version(&self) -> u64 {
        self.expected_ledger_version
    }
    /// 返回提案。
    #[must_use]
    pub const fn proposal(&self) -> &FillProposalV1 {
        &self.proposal
    }
    /// 返回交易 tick。
    #[must_use]
    pub const fn transaction_tick(&self) -> u64 {
        self.transaction_tick
    }
    /// 返回交易身份。
    #[must_use]
    pub fn transaction_id(&self) -> &str {
        &self.transaction_id
    }
    /// 返回交易幂等键。
    #[must_use]
    pub fn transaction_idempotency_key(&self) -> &str {
        &self.transaction_idempotency_key
    }
    /// 返回成交身份。
    #[must_use]
    pub fn fill_id(&self) -> &str {
        &self.fill_id
    }
    /// 返回策略身份。
    #[must_use]
    pub fn risk_policy_id(&self) -> &str {
        &self.risk_policy_id
    }
    /// 返回策略哈希。
    #[must_use]
    pub fn risk_policy_hash(&self) -> &str {
        &self.risk_policy_hash
    }
    /// 返回执行快照哈希。
    #[must_use]
    pub fn execution_snapshot_hash(&self) -> &str {
        &self.execution_snapshot_hash
    }
    /// 判断 remainder 过期。
    #[must_use]
    pub const fn expire_remainder(&self) -> bool {
        self.expire_remainder
    }
    /// 返回可选 remainder 指令。
    #[must_use]
    pub const fn remainder_instruction(&self) -> Option<&RemainderInstructionV1> {
        self.remainder_instruction.as_ref()
    }
    /// 返回全局序列。
    #[must_use]
    pub const fn global_sequence_no(&self) -> u64 {
        self.global_sequence_no
    }
}

/// 不可变应用命令用于一个订单 tick。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CashTradingTickCommandV1 {
    account_id: String,
    order_id: String,
    expected_order_version: u64,
    generation_id: GenerationId,
    expected_ledger_version: u64,
    day_id: u64,
    tick: u64,
    day_tick_fence: ExecutionDayTickFenceV1,
    tick_budget_remaining: Quantity,
    day_budget_remaining: Quantity,
    lot_size: Quantity,
    participant_liquidity_input_hash: String,
    market_base_snapshot_hash: String,
    transaction_id: String,
    transaction_idempotency_key: String,
    fill_id: String,
    global_sequence_no: u64,
}

impl CashTradingTickCommandV1 {
    /// 创建一个已校验交易 tick 命令。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        account_id: String,
        order_id: String,
        expected_order_version: u64,
        generation_id: GenerationId,
        expected_ledger_version: u64,
        day_id: u64,
        tick: u64,
        day_tick_fence: ExecutionDayTickFenceV1,
        tick_budget_remaining: Quantity,
        day_budget_remaining: Quantity,
        lot_size: Quantity,
        participant_liquidity_input_hash: String,
        market_base_snapshot_hash: String,
        transaction_id: String,
        transaction_idempotency_key: String,
        fill_id: String,
        global_sequence_no: u64,
    ) -> Result<Self, OrderError> {
        if lot_size.units() <= 0 {
            return Err(error(
                OrderErrorCode::InvalidQuantity,
                "lot size must be strictly positive",
            ));
        }
        Ok(Self {
            account_id: require_identifier(account_id, "accountId", 64)?,
            order_id: require_identifier(order_id, "orderId", 128)?,
            expected_order_version: require_positive_i64(
                expected_order_version,
                "expectedOrderVersion",
            )?,
            generation_id,
            expected_ledger_version: require_non_negative_i64(
                expected_ledger_version,
                "expectedLedgerVersion",
            )?,
            day_id: require_non_negative_i64(day_id, "dayId")?,
            tick: require_non_negative_i64(tick, "tick")?,
            day_tick_fence,
            tick_budget_remaining,
            day_budget_remaining,
            lot_size,
            participant_liquidity_input_hash: require_sha256(
                participant_liquidity_input_hash,
                "participantLiquidityInputHash",
            )?,
            market_base_snapshot_hash: require_sha256(
                market_base_snapshot_hash,
                "marketBaseSnapshotHash",
            )?,
            transaction_id: require_identifier(transaction_id, "transactionId", 128)?,
            transaction_idempotency_key: require_identifier(
                transaction_idempotency_key,
                "transactionIdempotencyKey",
                256,
            )?,
            fill_id: require_identifier(fill_id, "fillId", 128)?,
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
    pub const fn expected_order_version(&self) -> u64 {
        self.expected_order_version
    }
    /// 返回代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }
    /// 返回预期账本版本。
    #[must_use]
    pub const fn expected_ledger_version(&self) -> u64 {
        self.expected_ledger_version
    }
    /// 返回日 id。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }
    /// 返回 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }
    /// 返回 tick 栅栏。
    #[must_use]
    pub const fn day_tick_fence(&self) -> ExecutionDayTickFenceV1 {
        self.day_tick_fence
    }
    /// 返回 tick 预算。
    #[must_use]
    pub const fn tick_budget_remaining(&self) -> Quantity {
        self.tick_budget_remaining
    }
    /// 返回日 预算。
    #[must_use]
    pub const fn day_budget_remaining(&self) -> Quantity {
        self.day_budget_remaining
    }
    /// 返回批次 size。
    #[must_use]
    pub const fn lot_size(&self) -> Quantity {
        self.lot_size
    }
    /// 返回参与者哈希。
    #[must_use]
    pub fn participant_liquidity_input_hash(&self) -> &str {
        &self.participant_liquidity_input_hash
    }
    /// 返回市场基准哈希。
    #[must_use]
    pub fn market_base_snapshot_hash(&self) -> &str {
        &self.market_base_snapshot_hash
    }
    /// 返回交易身份。
    #[must_use]
    pub fn transaction_id(&self) -> &str {
        &self.transaction_id
    }
    /// 返回交易幂等键。
    #[must_use]
    pub fn transaction_idempotency_key(&self) -> &str {
        &self.transaction_idempotency_key
    }
    /// 返回成交身份。
    #[must_use]
    pub fn fill_id(&self) -> &str {
        &self.fill_id
    }
    /// 返回全局序列。
    #[must_use]
    pub const fn global_sequence_no(&self) -> u64 {
        self.global_sequence_no
    }
}

/// 不可变 MVP 多头-持仓批次。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PositionLotV1 {
    lot_id: String,
    instrument_id: String,
    signed_quantity: u64,
    opened_tick: u64,
    cost_per_unit: Money,
    source_fill_id: String,
}

impl PositionLotV1 {
    /// 创建一个已校验多头-持仓批次。
    pub fn new(
        lot_id: String,
        instrument_id: String,
        signed_quantity: u64,
        opened_tick: u64,
        cost_per_unit: Money,
        source_fill_id: String,
    ) -> Result<Self, OrderError> {
        if signed_quantity == 0 || cost_per_unit.minor_units() <= 0 {
            return Err(error(
                OrderErrorCode::InvalidQuantity,
                "position lot quantity and cost must be strictly positive",
            ));
        }
        Ok(Self {
            lot_id: require_identifier(lot_id, "lotId", 128)?,
            instrument_id: require_identifier(instrument_id, "instrumentId", 128)?,
            signed_quantity: require_positive_i64(signed_quantity, "signedQuantity")?,
            opened_tick: require_non_negative_i64(opened_tick, "openedTick")?,
            cost_per_unit,
            source_fill_id: require_identifier(source_fill_id, "sourceFillId", 128)?,
        })
    }
    /// 返回批次身份。
    #[must_use]
    pub fn lot_id(&self) -> &str {
        &self.lot_id
    }
    /// 返回标的。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }
    /// 返回有符号数量。
    #[must_use]
    pub const fn signed_quantity(&self) -> u64 {
        self.signed_quantity
    }
    /// 返回期初 tick。
    #[must_use]
    pub const fn opened_tick(&self) -> u64 {
        self.opened_tick
    }
    /// 返回 cost 每单位。
    #[must_use]
    pub const fn cost_per_unit(&self) -> Money {
        self.cost_per_unit
    }
    /// 返回来源成交身份。
    #[must_use]
    pub fn source_fill_id(&self) -> &str {
        &self.source_fill_id
    }

    /// 按公司目录股票主键映射重建持仓批次。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, OrderError> {
        Self::new(
            self.lot_id.clone(),
            map_stock_instrument_id(&self.instrument_id, instrument_ids)?,
            self.signed_quantity,
            self.opened_tick,
            self.cost_per_unit,
            self.source_fill_id.clone(),
        )
    }
}

/// 不可变提交幂等证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RuntimeOrderSubmissionEvidenceV1 {
    command: OrderSubmissionCommandV1,
    account_id: String,
    order_id: String,
}

impl RuntimeOrderSubmissionEvidenceV1 {
    /// 创建一个已校验提交证据条目。
    pub fn new(
        command: OrderSubmissionCommandV1,
        account_id: String,
        order_id: String,
    ) -> Result<Self, OrderError> {
        let account_id = require_identifier(account_id, "accountId", 64)?;
        if account_id != command.account_id() {
            return Err(error(
                OrderErrorCode::InvalidIdentifier,
                "submission evidence account does not match command",
            ));
        }
        Ok(Self {
            command,
            account_id,
            order_id: require_identifier(order_id, "orderId", 128)?,
        })
    }
    /// 返回命令。
    #[must_use]
    pub const fn command(&self) -> &OrderSubmissionCommandV1 {
        &self.command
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

    /// 按公司目录股票主键映射重建提交证据。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, OrderError> {
        Self::new(
            self.command.rekey_company_catalog(instrument_ids)?,
            self.account_id.clone(),
            self.order_id.clone(),
        )
    }
}

/// 不可变已提交成交 proof。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RuntimeOrderFillEvidenceV1 {
    command: CashFillExecutionCommandV1,
    tick_command: Option<CashTradingTickCommandV1>,
    transaction: LedgerTransaction,
    resulting_order_version: u64,
    resulting_order_status: OrderStatus,
    resulting_lot_version: u64,
    resulting_lots: Vec<PositionLotV1>,
}

impl RuntimeOrderFillEvidenceV1 {
    /// 创建一个已校验成交 proof。
    pub fn new(
        command: CashFillExecutionCommandV1,
        tick_command: Option<CashTradingTickCommandV1>,
        transaction: LedgerTransaction,
        resulting_order_version: u64,
        resulting_order_status: OrderStatus,
        resulting_lot_version: u64,
        resulting_lots: Vec<PositionLotV1>,
    ) -> Result<Self, OrderError> {
        Ok(Self {
            command,
            tick_command,
            transaction,
            resulting_order_version: require_positive_i64(
                resulting_order_version,
                "resultingOrderVersion",
            )?,
            resulting_order_status,
            resulting_lot_version: require_non_negative_i64(
                resulting_lot_version,
                "resultingLotVersion",
            )?,
            resulting_lots,
        })
    }
    /// 返回成交命令。
    #[must_use]
    pub const fn command(&self) -> &CashFillExecutionCommandV1 {
        &self.command
    }
    /// 返回可选 tick 命令。
    #[must_use]
    pub const fn tick_command(&self) -> Option<&CashTradingTickCommandV1> {
        self.tick_command.as_ref()
    }
    /// 返回账本交易。
    #[must_use]
    pub const fn transaction(&self) -> &LedgerTransaction {
        &self.transaction
    }
    /// 返回结果订单版本。
    #[must_use]
    pub const fn resulting_order_version(&self) -> u64 {
        self.resulting_order_version
    }
    /// 返回结果订单状态。
    #[must_use]
    pub const fn resulting_order_status(&self) -> OrderStatus {
        self.resulting_order_status
    }
    /// 返回结果批次版本。
    #[must_use]
    pub const fn resulting_lot_version(&self) -> u64 {
        self.resulting_lot_version
    }
    /// 返回结果批次。
    #[must_use]
    pub fn resulting_lots(&self) -> &[PositionLotV1] {
        &self.resulting_lots
    }

    /// 按公司目录映射重建成交证据中的账本交易与结果持仓批次。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
        termination_batch_identity_hashes: &BTreeMap<String, String>,
    ) -> Result<Self, OrderError> {
        let transaction = self
            .transaction
            .rekey_company_catalog(instrument_ids, termination_batch_identity_hashes)
            .map_err(|failure| {
                error(
                    OrderErrorCode::InvalidOrderShape,
                    &format!("order fill ledger transaction rekey failed: {failure}"),
                )
            })?;
        let mut lots = Vec::with_capacity(self.resulting_lots.len());
        for lot in &self.resulting_lots {
            lots.push(lot.rekey_company_catalog(instrument_ids)?);
        }
        Self::new(
            self.command.clone(),
            self.tick_command.clone(),
            transaction,
            self.resulting_order_version,
            self.resulting_order_status,
            self.resulting_lot_version,
            lots,
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{OrderRiskPriority, OrderSortKeyV1};

    fn generation() -> Result<GenerationId, OrderError> {
        GenerationId::parse("0000000001")
            .map_err(|failure| error(OrderErrorCode::InvalidIdentifier, &failure.to_string()))
    }

    fn sort() -> Result<OrderSortKeyV1, OrderError> {
        OrderSortKeyV1::new(
            OrderRiskPriority::Normal,
            Price::from_raw(100_000).map_err(|failure| {
                error(OrderErrorCode::InvalidOrderShape, &failure.to_string())
            })?,
            0,
            1,
            "order-fixture".to_owned(),
        )
    }

    fn intent(
        order_type: OrderType,
        limit: Option<Price>,
        trigger: Option<Price>,
        protection: Option<RateBps>,
    ) -> Result<ExecutionIntentV1, OrderError> {
        ExecutionIntentV1::new(
            "intent-fixture".to_owned(),
            "request-fixture".to_owned(),
            generation()?,
            "equity.aaa".to_owned(),
            OrderSide::Buy,
            Quantity::from_units(10)
                .map_err(|failure| error(OrderErrorCode::InvalidQuantity, &failure.to_string()))?,
            order_type,
            OrderFillPolicy::PartialCancel,
            limit,
            trigger,
            protection,
            sort()?,
        )
    }

    #[test]
    fn execution_intent_accepts_exact_mvp_field_combinations(
    ) -> Result<(), Box<dyn std::error::Error>> {
        assert_eq!(
            intent(OrderType::Market, None, None, None)?.order_type(),
            OrderType::Market
        );
        assert_eq!(
            intent(
                OrderType::Limit,
                Some(Price::from_raw(100_000)?),
                None,
                None,
            )?
            .limit_price()
            .map(Price::raw),
            Some(100_000)
        );
        assert_eq!(
            intent(
                OrderType::BasicStop,
                None,
                Some(Price::from_raw(95_000)?),
                Some(RateBps::from_minor_units(500)?),
            )?
            .protection_bps()
            .map(RateBps::minor_units),
            Some(500)
        );
        Ok(())
    }

    #[test]
    fn execution_intent_rejects_invalid_field_combinations(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let malformed = intent(
            OrderType::Limit,
            Some(Price::from_raw(100_000)?),
            Some(Price::from_raw(95_000)?),
            None,
        );
        assert_eq!(
            malformed.map_err(|failure| failure.code()),
            Err(OrderErrorCode::InvalidOrderShape)
        );
        let negative_protection = intent(
            OrderType::BasicStop,
            None,
            Some(Price::from_raw(95_000)?),
            Some(RateBps::from_minor_units(-1)?),
        );
        assert_eq!(
            negative_protection.map_err(|failure| failure.code()),
            Err(OrderErrorCode::InvalidOrderShape)
        );
        let invalid_identifier_with_invalid_quantity = ExecutionIntentV1::new(
            String::new(),
            "request-fixture".to_owned(),
            generation()?,
            "equity.aaa".to_owned(),
            OrderSide::Buy,
            Quantity::from_units(0)?,
            OrderType::Market,
            OrderFillPolicy::PartialCancel,
            None,
            None,
            None,
            sort()?,
        )
        .map_err(|failure| failure.code());
        assert_eq!(
            invalid_identifier_with_invalid_quantity,
            Err(OrderErrorCode::InvalidIdentifier)
        );
        Ok(())
    }
}
