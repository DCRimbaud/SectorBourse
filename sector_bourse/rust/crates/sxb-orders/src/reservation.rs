//! 不可变现金或 owned-quantity 预占值。

use crate::contracts::{ReservationKind, ReservationState};
use crate::error::error;
use crate::text::{
    map_stock_instrument_id, require_identifier, require_non_negative_i64, require_positive_i64,
    require_sha256,
};
use crate::{OrderError, OrderErrorCode};
use std::collections::BTreeMap;
use sxb_types::{GenerationId, MarginLeverageV1, Money, Price, Quantity};

/// 不可变保守订单预占。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ReservationV1 {
    reservation_id: String,
    account_id: String,
    generation_id: GenerationId,
    order_id: String,
    instrument_id: String,
    kind: ReservationKind,
    reserved_quantity: Quantity,
    reference_price: Price,
    margin_amount: Money,
    fee_buffer: Money,
    impact_buffer: Money,
    cash_buffer: Money,
    margin_leverage: MarginLeverageV1,
    risk_policy_id: String,
    risk_policy_hash: String,
    reservation_version: u64,
    created_moment: u64,
    state: ReservationState,
}

impl ReservationV1 {
    /// 创建一个完整地已校验预占。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        reservation_id: String,
        account_id: String,
        generation_id: GenerationId,
        order_id: String,
        instrument_id: String,
        kind: ReservationKind,
        reserved_quantity: Quantity,
        reference_price: Price,
        margin_amount: Money,
        fee_buffer: Money,
        impact_buffer: Money,
        cash_buffer: Money,
        risk_policy_id: String,
        risk_policy_hash: String,
        reservation_version: u64,
        created_moment: u64,
        state: ReservationState,
    ) -> Result<Self, OrderError> {
        Self::new_with_leverage(
            reservation_id,
            account_id,
            generation_id,
            order_id,
            instrument_id,
            kind,
            reserved_quantity,
            reference_price,
            margin_amount,
            fee_buffer,
            impact_buffer,
            cash_buffer,
            default_leverage_for(kind),
            risk_policy_id,
            risk_policy_hash,
            reservation_version,
            created_moment,
            state,
        )
    }

    /// 创建带逐单保证金杠杆的预占。
    #[allow(clippy::too_many_arguments)]
    pub fn new_with_leverage(
        reservation_id: String,
        account_id: String,
        generation_id: GenerationId,
        order_id: String,
        instrument_id: String,
        kind: ReservationKind,
        reserved_quantity: Quantity,
        reference_price: Price,
        margin_amount: Money,
        fee_buffer: Money,
        impact_buffer: Money,
        cash_buffer: Money,
        margin_leverage: MarginLeverageV1,
        risk_policy_id: String,
        risk_policy_hash: String,
        reservation_version: u64,
        created_moment: u64,
        state: ReservationState,
    ) -> Result<Self, OrderError> {
        if reserved_quantity.units() <= 0 {
            return Err(error(
                OrderErrorCode::InvalidQuantity,
                "reserved quantity must be strictly positive",
            ));
        }
        if margin_amount.is_negative()
            || fee_buffer.is_negative()
            || impact_buffer.is_negative()
            || cash_buffer.is_negative()
        {
            return Err(error(
                OrderErrorCode::NegativeValue,
                "reservation cash buffers must be non-negative",
            ));
        }
        if kind == ReservationKind::CloseLong
            && (margin_amount.minor_units() > 0
                || fee_buffer.minor_units() > 0
                || impact_buffer.minor_units() > 0
                || cash_buffer.minor_units() > 0)
        {
            return Err(error(
                OrderErrorCode::NegativeValue,
                "close-long reservation must not reserve cash buffers",
            ));
        }
        if matches!(
            kind,
            ReservationKind::OpenCashBuy
                | ReservationKind::OpenMarginLong
                | ReservationKind::OpenShort
                | ReservationKind::CloseShort
        ) && margin_amount.minor_units() <= 0
        {
            return Err(error(
                OrderErrorCode::NegativeValue,
                "open reservation requires positive principal or margin amount",
            ));
        }
        if kind != ReservationKind::OpenMarginLong && margin_leverage != default_leverage_for(kind)
        {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "reservation kind does not support custom leverage",
            ));
        }
        Ok(Self {
            reservation_id: require_identifier(reservation_id, "reservationId", 128)?,
            account_id: require_identifier(account_id, "accountId", 64)?,
            generation_id,
            order_id: require_identifier(order_id, "orderId", 128)?,
            instrument_id: require_identifier(instrument_id, "instrumentId", 128)?,
            kind,
            reserved_quantity,
            reference_price,
            margin_amount,
            fee_buffer,
            impact_buffer,
            cash_buffer,
            margin_leverage,
            risk_policy_id: require_identifier(risk_policy_id, "riskPolicyId", 128)?,
            risk_policy_hash: require_sha256(risk_policy_hash, "riskPolicyHash")?,
            reservation_version: require_positive_i64(reservation_version, "reservationVersion")?,
            created_moment: require_non_negative_i64(created_moment, "createdMoment")?,
            state,
        })
    }

    /// 返回预占身份。
    #[must_use]
    pub fn reservation_id(&self) -> &str {
        &self.reservation_id
    }

    /// 返回所属账户。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回所属订单身份。
    #[must_use]
    pub fn order_id(&self) -> &str {
        &self.order_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回预占种类。
    #[must_use]
    pub const fn kind(&self) -> ReservationKind {
        self.kind
    }

    /// 返回预占数量。
    #[must_use]
    pub const fn reserved_quantity(&self) -> Quantity {
        self.reserved_quantity
    }

    /// 返回保守引用价格。
    #[must_use]
    pub const fn reference_price(&self) -> Price {
        self.reference_price
    }

    /// 返回现金 principal。
    #[must_use]
    pub const fn margin_amount(&self) -> Money {
        self.margin_amount
    }

    /// 返回占用影子保证金 journal 的金额；现金买入和卖出预占为零。
    #[must_use]
    pub const fn margin_capacity_amount(&self) -> Money {
        if self.kind.is_margin_open() {
            self.margin_amount
        } else {
            Money::zero()
        }
    }

    /// 返回费用缓冲区。
    #[must_use]
    pub const fn fee_buffer(&self) -> Money {
        self.fee_buffer
    }

    /// 返回冲击缓冲区。
    #[must_use]
    pub const fn impact_buffer(&self) -> Money {
        self.impact_buffer
    }

    /// 返回 additional 现金缓冲区。
    #[must_use]
    pub const fn cash_buffer(&self) -> Money {
        self.cash_buffer
    }

    /// 返回逐单保证金杠杆。
    #[must_use]
    pub const fn margin_leverage(&self) -> MarginLeverageV1 {
        self.margin_leverage
    }

    /// 判断当前预占是否使用该用途在引入逐单杠杆前的默认值。
    #[must_use]
    pub fn uses_legacy_default_leverage(&self) -> bool {
        self.margin_leverage == default_leverage_for(self.kind)
    }

    /// 返回总计预占现金用于买入, 或零 用于卖出。
    pub fn total_cash_reservation(&self) -> Result<Money, OrderError> {
        let cash_principal = if matches!(
            self.kind,
            ReservationKind::OpenCashBuy | ReservationKind::CloseShort
        ) {
            self.margin_amount
        } else {
            Money::zero()
        };
        cash_principal
            .checked_add(self.fee_buffer)
            .and_then(|value| value.checked_add(self.impact_buffer))
            .and_then(|value| value.checked_add(self.cash_buffer))
            .map_err(|_| error(OrderErrorCode::Overflow, "cash reservation overflowed"))
    }

    /// 返回风险策略身份。
    #[must_use]
    pub fn risk_policy_id(&self) -> &str {
        &self.risk_policy_id
    }

    /// 返回风险策略哈希。
    #[must_use]
    pub fn risk_policy_hash(&self) -> &str {
        &self.risk_policy_hash
    }

    /// 返回预占版本。
    #[must_use]
    pub const fn reservation_version(&self) -> u64 {
        self.reservation_version
    }

    /// 返回创建 tick。
    #[must_use]
    pub const fn created_moment(&self) -> u64 {
        self.created_moment
    }

    /// 返回预占状态。
    #[must_use]
    pub const fn state(&self) -> ReservationState {
        self.state
    }

    /// 返回版本递增 copy 在另一生命周期状态。
    pub fn with_state(&self, next_state: ReservationState) -> Result<Self, OrderError> {
        if !self.state.can_transition_to(next_state) {
            return Err(error(
                OrderErrorCode::IllegalReservationTransition,
                "illegal reservation transition",
            ));
        }
        let version = self
            .reservation_version
            .checked_add(1)
            .ok_or_else(|| error(OrderErrorCode::Overflow, "reservation version overflow"))?;
        Self::new_with_leverage(
            self.reservation_id.clone(),
            self.account_id.clone(),
            self.generation_id,
            self.order_id.clone(),
            self.instrument_id.clone(),
            self.kind,
            self.reserved_quantity,
            self.reference_price,
            self.margin_amount,
            self.fee_buffer,
            self.impact_buffer,
            self.cash_buffer,
            self.margin_leverage,
            self.risk_policy_id.clone(),
            self.risk_policy_hash.clone(),
            version,
            self.created_moment,
            next_state,
        )
    }

    /// 按公司目录股票主键映射重建预占，并保持金额、杠杆、版本与状态不变。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, OrderError> {
        Self::new_with_leverage(
            self.reservation_id.clone(),
            self.account_id.clone(),
            self.generation_id,
            self.order_id.clone(),
            map_stock_instrument_id(&self.instrument_id, instrument_ids)?,
            self.kind,
            self.reserved_quantity,
            self.reference_price,
            self.margin_amount,
            self.fee_buffer,
            self.impact_buffer,
            self.cash_buffer,
            self.margin_leverage,
            self.risk_policy_id.clone(),
            self.risk_policy_hash.clone(),
            self.reservation_version,
            self.created_moment,
            self.state,
        )
    }
}

fn default_leverage_for(kind: ReservationKind) -> MarginLeverageV1 {
    if matches!(
        kind,
        ReservationKind::OpenMarginLong | ReservationKind::OpenShort
    ) {
        MarginLeverageV1::defaults()
    } else {
        MarginLeverageV1::cash()
    }
}
