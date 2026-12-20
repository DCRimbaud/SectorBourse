//! 独立基金申赎订单、日额度占用与账本结算意图。
//!
//! `FundOrder` 不进入股票或指数的 `ExecutionOrder` 路径。确认前只保存窗口、接受额度、
//! 排队位置和待确认数量；确认后固化 NAV、费用和现金/份额换算。真正现金与份额变化由外部
//! 账本提交，本模块只发出可幂等的结算意图并在账本回报后记录交易身份。
//!
//! 最近修改：2026-12-20

use serde::{Deserialize, Serialize};
use sxb_types::{Money, Price, Quantity};

use crate::model::{
    arithmetic, canonical_writer, hash_long, hash_optional_long, hash_optional_text, hash_text,
    hash_unsigned, hash_unsigned_u64, require_hash, require_identifier, require_non_negative_tick,
    serialize_option_money, serialize_option_price, FundWindowScheduleV1, FUND_SCHEMA_VERSION,
};
use crate::{FundError, FundErrorCodeV1};

/// 基金订单方向。
#[derive(Clone, Copy, Debug, Deserialize, Eq, Hash, Ord, PartialEq, PartialOrd, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum FundOrderSideV1 {
    /// 以金额申购基金份额。
    Subscribe,
    /// 以份额赎回现金。
    Redeem,
}

impl FundOrderSideV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Subscribe => "SUBSCRIBE",
            Self::Redeem => "REDEEM",
        }
    }
}

/// 新基金订单的精确请求。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum FundOrderRequestV1 {
    /// 申购使用正金额，最终份额由确认 NAV 决定。
    Subscribe {
        /// 提交的申购总额，包含申购费。
        amount: Money,
    },
    /// 赎回使用正份额数量。
    Redeem {
        /// 请求赎回的份额。
        units: Quantity,
    },
}

impl FundOrderRequestV1 {
    /// 返回请求金额；赎回请求没有申购金额。
    #[must_use]
    pub const fn amount(self) -> Option<Money> {
        match self {
            Self::Subscribe { amount } => Some(amount),
            Self::Redeem { .. } => None,
        }
    }

    /// 返回请求份额；申购请求在确认 NAV 前没有份额。
    #[must_use]
    pub const fn units(self) -> Option<Quantity> {
        match self {
            Self::Subscribe { .. } => None,
            Self::Redeem { units } => Some(units),
        }
    }

    /// 返回请求对应的订单方向。
    #[must_use]
    pub const fn side(self) -> FundOrderSideV1 {
        match self {
            Self::Subscribe { .. } => FundOrderSideV1::Subscribe,
            Self::Redeem { .. } => FundOrderSideV1::Redeem,
        }
    }

    pub(crate) fn validate(self) -> Result<(), FundError> {
        match self {
            Self::Subscribe { amount } if amount.minor_units() <= 0 => Err(FundError::new(
                FundErrorCodeV1::InvalidPolicy,
                "fundOrder.requestedAmount",
                "subscription amount must be positive",
            )),
            Self::Redeem { units } if units.units() <= 0 => Err(FundError::new(
                FundErrorCodeV1::InvalidPolicy,
                "fundOrder.requestedUnits",
                "redemption units must be positive",
            )),
            _ => Ok(()),
        }
    }
}

/// 基金订单持久状态。
#[derive(Clone, Copy, Debug, Deserialize, Eq, Hash, Ord, PartialEq, PartialOrd, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum FundOrderStatusV1 {
    /// 刚由外层创建、尚未进入窗口的瞬态。
    Submitted,
    /// 已为当前窗口保留日额度。
    WindowAccepted,
    /// 等待截止 NAV 发布。
    NavPending,
    /// 当日额度不足，按提交顺序排队。
    Queued,
    /// 已按固定 NAV 确认，等待结算延迟。
    Confirmed,
    /// 已生成账本结算意图，等待外部账本提交。
    SettlementPending,
    /// 外部账本已提交并回报交易身份。
    Settled,
    /// 确认前取消。
    Cancelled,
    /// 确认时因经济结果无效而拒绝。
    Rejected,
}

impl FundOrderStatusV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Submitted => "SUBMITTED",
            Self::WindowAccepted => "WINDOW_ACCEPTED",
            Self::NavPending => "NAV_PENDING",
            Self::Queued => "QUEUED",
            Self::Confirmed => "CONFIRMED",
            Self::SettlementPending => "SETTLEMENT_PENDING",
            Self::Settled => "SETTLED",
            Self::Cancelled => "CANCELLED",
            Self::Rejected => "REJECTED",
        }
    }

    /// 判断订单是否还会在后续窗口产生资产变化。
    #[must_use]
    pub const fn is_in_flight(self) -> bool {
        matches!(
            self,
            Self::Submitted
                | Self::WindowAccepted
                | Self::NavPending
                | Self::Queued
                | Self::Confirmed
                | Self::SettlementPending
        )
    }
}

/// 一份可恢复基金订单。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FundOrderV1 {
    schema_version: u32,
    order_id: String,
    client_request_id: String,
    account_id: String,
    fund_id: String,
    side: FundOrderSideV1,
    #[serde(serialize_with = "serialize_option_money")]
    requested_amount: Option<Money>,
    requested_units: Option<i64>,
    #[serde(serialize_with = "serialize_option_money")]
    accepted_amount: Option<Money>,
    accepted_units: Option<i64>,
    #[serde(serialize_with = "serialize_option_money")]
    queued_amount: Option<Money>,
    queued_units: Option<i64>,
    submitted_tick: i64,
    submission_sequence: u64,
    nav_cutoff_tick: i64,
    confirmation_tick: i64,
    settlement_tick: i64,
    quota_day: u64,
    #[serde(serialize_with = "serialize_option_price")]
    confirmed_nav: Option<Price>,
    nav_snapshot_id: Option<String>,
    confirmation_processed_tick: Option<i64>,
    confirmed_units: Option<i64>,
    #[serde(serialize_with = "serialize_option_money")]
    gross_cashflow: Option<Money>,
    #[serde(serialize_with = "serialize_option_money")]
    net_cashflow: Option<Money>,
    #[serde(serialize_with = "serialize_option_money")]
    subscription_fee: Option<Money>,
    #[serde(serialize_with = "serialize_option_money")]
    redemption_fee: Option<Money>,
    queue_position: Option<u32>,
    settlement_prepared_tick: Option<i64>,
    settled_tick: Option<i64>,
    ledger_transaction_id: Option<String>,
    reason_code: Option<String>,
    status: FundOrderStatusV1,
    order_hash: String,
}

impl FundOrderV1 {
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new(
        order_id: String,
        client_request_id: String,
        account_id: String,
        fund_id: String,
        request: FundOrderRequestV1,
        submitted_tick: i64,
        submission_sequence: u64,
        schedule: FundWindowScheduleV1,
        accepted: bool,
        queue_position: Option<u32>,
    ) -> Result<Self, FundError> {
        request.validate()?;
        require_non_negative_tick(submitted_tick, "submittedTick")?;
        if submission_sequence == 0 || submission_sequence > i64::MAX as u64 {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidPolicy,
                "submissionSequence",
                "submission sequence must be positive and fit a signed long",
            ));
        }
        if accepted == queue_position.is_some() {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundOrder.queuePosition",
                "accepted orders cannot be queued and queued orders require a position",
            ));
        }
        let (
            requested_amount,
            requested_units,
            accepted_amount,
            accepted_units,
            queued_amount,
            queued_units,
        ) = match request {
            FundOrderRequestV1::Subscribe { amount } if accepted => {
                (Some(amount), None, Some(amount), None, None, None)
            }
            FundOrderRequestV1::Subscribe { amount } => {
                (Some(amount), None, None, None, Some(amount), None)
            }
            FundOrderRequestV1::Redeem { units } if accepted => (
                None,
                Some(units.units()),
                None,
                Some(units.units()),
                None,
                None,
            ),
            FundOrderRequestV1::Redeem { units } => (
                None,
                Some(units.units()),
                None,
                None,
                None,
                Some(units.units()),
            ),
        };
        let mut order = Self {
            schema_version: FUND_SCHEMA_VERSION,
            order_id: require_identifier(order_id, "orderId", 160)?,
            client_request_id: require_identifier(client_request_id, "clientRequestId", 128)?,
            account_id: require_identifier(account_id, "accountId", 64)?,
            fund_id: require_identifier(fund_id, "fundId", 128)?,
            side: request.side(),
            requested_amount,
            requested_units,
            accepted_amount,
            accepted_units,
            queued_amount,
            queued_units,
            submitted_tick,
            submission_sequence,
            nav_cutoff_tick: schedule.cutoff_tick(),
            confirmation_tick: schedule.confirmation_tick(),
            settlement_tick: schedule.settlement_tick(),
            quota_day: schedule.quota_day(),
            confirmed_nav: None,
            nav_snapshot_id: None,
            confirmation_processed_tick: None,
            confirmed_units: None,
            gross_cashflow: None,
            net_cashflow: None,
            subscription_fee: None,
            redemption_fee: None,
            queue_position,
            settlement_prepared_tick: None,
            settled_tick: None,
            ledger_transaction_id: None,
            reason_code: None,
            status: if accepted {
                FundOrderStatusV1::WindowAccepted
            } else {
                FundOrderStatusV1::Queued
            },
            order_hash: String::new(),
        };
        order.order_hash = order.compute_hash()?;
        Ok(order)
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_parts(
        schema_version: u32,
        order_id: String,
        client_request_id: String,
        account_id: String,
        fund_id: String,
        side: FundOrderSideV1,
        requested_amount: Option<i64>,
        requested_units: Option<i64>,
        accepted_amount: Option<i64>,
        accepted_units: Option<i64>,
        queued_amount: Option<i64>,
        queued_units: Option<i64>,
        submitted_tick: i64,
        submission_sequence: u64,
        nav_cutoff_tick: i64,
        confirmation_tick: i64,
        settlement_tick: i64,
        quota_day: u64,
        confirmed_nav: Option<i64>,
        nav_snapshot_id: Option<String>,
        confirmation_processed_tick: Option<i64>,
        confirmed_units: Option<i64>,
        gross_cashflow: Option<i64>,
        net_cashflow: Option<i64>,
        subscription_fee: Option<i64>,
        redemption_fee: Option<i64>,
        queue_position: Option<u32>,
        settlement_prepared_tick: Option<i64>,
        settled_tick: Option<i64>,
        ledger_transaction_id: Option<String>,
        reason_code: Option<String>,
        status: FundOrderStatusV1,
        order_hash: String,
    ) -> Result<Self, FundError> {
        let value = Self {
            schema_version,
            order_id: require_identifier(order_id, "fundOrder.orderId", 160)?,
            client_request_id: require_identifier(
                client_request_id,
                "fundOrder.clientRequestId",
                128,
            )?,
            account_id: require_identifier(account_id, "fundOrder.accountId", 64)?,
            fund_id: require_identifier(fund_id, "fundOrder.fundId", 128)?,
            side,
            requested_amount: requested_amount.map(Money::from_minor_units),
            requested_units,
            accepted_amount: accepted_amount.map(Money::from_minor_units),
            accepted_units,
            queued_amount: queued_amount.map(Money::from_minor_units),
            queued_units,
            submitted_tick,
            submission_sequence,
            nav_cutoff_tick,
            confirmation_tick,
            settlement_tick,
            quota_day,
            confirmed_nav: confirmed_nav
                .map(Price::from_raw)
                .transpose()
                .map_err(FundError::from)?,
            nav_snapshot_id,
            confirmation_processed_tick,
            confirmed_units,
            gross_cashflow: gross_cashflow.map(Money::from_minor_units),
            net_cashflow: net_cashflow.map(Money::from_minor_units),
            subscription_fee: subscription_fee.map(Money::from_minor_units),
            redemption_fee: redemption_fee.map(Money::from_minor_units),
            queue_position,
            settlement_prepared_tick,
            settled_tick,
            ledger_transaction_id,
            reason_code,
            status,
            order_hash: require_hash(order_hash, "fundOrder.orderHash")?,
        };
        value.validate()?;
        Ok(value)
    }

    /// 返回订单身份。
    #[must_use]
    pub fn order_id(&self) -> &str {
        &self.order_id
    }

    /// 返回客户端幂等请求身份。
    #[must_use]
    pub fn client_request_id(&self) -> &str {
        &self.client_request_id
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回基金身份。
    #[must_use]
    pub fn fund_id(&self) -> &str {
        &self.fund_id
    }

    /// 返回订单方向。
    #[must_use]
    pub const fn side(&self) -> FundOrderSideV1 {
        self.side
    }

    /// 返回请求金额。
    #[must_use]
    pub const fn requested_amount(&self) -> Option<Money> {
        self.requested_amount
    }

    /// 返回请求份额。
    #[must_use]
    pub fn requested_units(&self) -> Option<Quantity> {
        self.requested_units
            .and_then(|units| Quantity::from_units(units).ok())
    }

    /// 返回已保留额度的申购金额。
    #[must_use]
    pub const fn accepted_amount(&self) -> Option<Money> {
        self.accepted_amount
    }

    /// 返回已保留额度的赎回份额。
    #[must_use]
    pub fn accepted_units(&self) -> Option<Quantity> {
        self.accepted_units
            .and_then(|units| Quantity::from_units(units).ok())
    }

    /// 返回排队申购金额。
    #[must_use]
    pub const fn queued_amount(&self) -> Option<Money> {
        self.queued_amount
    }

    /// 返回排队赎回份额。
    #[must_use]
    pub fn queued_units(&self) -> Option<Quantity> {
        self.queued_units
            .and_then(|units| Quantity::from_units(units).ok())
    }

    /// 返回提交 tick。
    #[must_use]
    pub const fn submitted_tick(&self) -> i64 {
        self.submitted_tick
    }

    /// 返回提交顺序。
    #[must_use]
    pub const fn submission_sequence(&self) -> u64 {
        self.submission_sequence
    }

    /// 返回当前 NAV 截止 tick。
    #[must_use]
    pub const fn nav_cutoff_tick(&self) -> i64 {
        self.nav_cutoff_tick
    }

    /// 返回最早确认 tick。
    #[must_use]
    pub const fn confirmation_tick(&self) -> i64 {
        self.confirmation_tick
    }

    /// 返回最早结算 tick。
    #[must_use]
    pub const fn settlement_tick(&self) -> i64 {
        self.settlement_tick
    }

    /// 返回额度所属游戏日。
    #[must_use]
    pub const fn quota_day(&self) -> u64 {
        self.quota_day
    }

    /// 返回已固化的确认 NAV。
    #[must_use]
    pub const fn confirmed_nav(&self) -> Option<Price> {
        self.confirmed_nav
    }

    /// 返回确认 NAV 快照身份。
    #[must_use]
    pub fn nav_snapshot_id(&self) -> Option<&str> {
        self.nav_snapshot_id.as_deref()
    }

    /// 返回确认处理 tick。
    #[must_use]
    pub const fn confirmation_processed_tick(&self) -> Option<i64> {
        self.confirmation_processed_tick
    }

    /// 返回确认后的实际基金份额。
    #[must_use]
    pub fn confirmed_units(&self) -> Option<Quantity> {
        self.confirmed_units
            .and_then(|units| Quantity::from_units(units).ok())
    }

    /// 返回确认毛现金流。
    #[must_use]
    pub const fn gross_cashflow(&self) -> Option<Money> {
        self.gross_cashflow
    }

    /// 返回确认净现金流。
    #[must_use]
    pub const fn net_cashflow(&self) -> Option<Money> {
        self.net_cashflow
    }

    /// 返回申购费。
    #[must_use]
    pub const fn subscription_fee(&self) -> Option<Money> {
        self.subscription_fee
    }

    /// 返回赎回费。
    #[must_use]
    pub const fn redemption_fee(&self) -> Option<Money> {
        self.redemption_fee
    }

    /// 返回排队位置。
    #[must_use]
    pub const fn queue_position(&self) -> Option<u32> {
        self.queue_position
    }

    /// 返回结算意图准备 tick。
    #[must_use]
    pub const fn settlement_prepared_tick(&self) -> Option<i64> {
        self.settlement_prepared_tick
    }

    /// 返回外部账本结算完成 tick。
    #[must_use]
    pub const fn settled_tick(&self) -> Option<i64> {
        self.settled_tick
    }

    /// 返回外部账本交易身份。
    #[must_use]
    pub fn ledger_transaction_id(&self) -> Option<&str> {
        self.ledger_transaction_id.as_deref()
    }

    /// 返回取消或拒绝原因。
    #[must_use]
    pub fn reason_code(&self) -> Option<&str> {
        self.reason_code.as_deref()
    }

    /// 返回订单状态。
    #[must_use]
    pub const fn status(&self) -> FundOrderStatusV1 {
        self.status
    }

    /// 返回订单规范哈希。
    #[must_use]
    pub fn order_hash(&self) -> &str {
        &self.order_hash
    }

    /// 判断同一客户端请求是否与当前订单载荷一致。
    pub(crate) fn matches_request(
        &self,
        account_id: &str,
        fund_id: &str,
        request: FundOrderRequestV1,
    ) -> bool {
        self.account_id == account_id
            && self.fund_id == fund_id
            && self.side == request.side()
            && self.requested_amount == request.amount()
            && self.requested_units == request.units().map(Quantity::units)
    }

    /// 重算订单规范哈希。
    pub fn recompute_hash(&self) -> Result<String, FundError> {
        self.compute_hash()
    }

    pub(crate) fn refresh_hash(&mut self) -> Result<(), FundError> {
        self.order_hash = self.compute_hash()?;
        self.validate()?;
        Ok(())
    }

    pub(crate) fn validate(&self) -> Result<(), FundError> {
        if self.schema_version != FUND_SCHEMA_VERSION {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundOrder.schemaVersion",
                "unsupported fund order schema",
            ));
        }
        require_identifier(self.order_id.clone(), "fundOrder.orderId", 160)?;
        require_identifier(
            self.client_request_id.clone(),
            "fundOrder.clientRequestId",
            128,
        )?;
        require_identifier(self.account_id.clone(), "fundOrder.accountId", 64)?;
        require_identifier(self.fund_id.clone(), "fundOrder.fundId", 128)?;
        require_non_negative_tick(self.submitted_tick, "fundOrder.submittedTick")?;
        require_non_negative_tick(self.nav_cutoff_tick, "fundOrder.navCutoffTick")?;
        require_non_negative_tick(self.confirmation_tick, "fundOrder.confirmationTick")?;
        require_non_negative_tick(self.settlement_tick, "fundOrder.settlementTick")?;
        if self.submitted_tick > self.nav_cutoff_tick {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidTime,
                "fundOrder.submittedTick",
                "fund order was submitted after its selected NAV cutoff",
            ));
        }
        if self.confirmation_tick < self.nav_cutoff_tick
            || self.settlement_tick < self.confirmation_tick
            || self.submission_sequence == 0
            || self.submission_sequence > i64::MAX as u64
        {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidTime,
                "fundOrder.time",
                "order time or sequence ordering is invalid",
            ));
        }
        validate_request_fields(self)?;
        validate_status_fields(self)?;
        let expected_hash = self.recompute_hash()?;
        if expected_hash != self.order_hash {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundOrder.orderHash",
                format!(
                    "fund order hash mismatch: expected {expected_hash}, stored {}",
                    self.order_hash
                ),
            ));
        }
        Ok(())
    }

    pub(crate) fn accept_from_queue(&mut self) {
        match self.side {
            FundOrderSideV1::Subscribe => {
                self.accepted_amount = self.queued_amount;
                self.queued_amount = None;
            }
            FundOrderSideV1::Redeem => {
                self.accepted_units = self.queued_units;
                self.queued_units = None;
            }
        }
        self.status = FundOrderStatusV1::WindowAccepted;
        self.queue_position = None;
    }

    pub(crate) fn carry_to(&mut self, schedule: FundWindowScheduleV1, queue_position: u32) {
        self.nav_cutoff_tick = schedule.cutoff_tick();
        self.confirmation_tick = schedule.confirmation_tick();
        self.settlement_tick = schedule.settlement_tick();
        self.quota_day = schedule.quota_day();
        self.queue_position = Some(queue_position);
        self.status = FundOrderStatusV1::Queued;
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn confirm(
        &mut self,
        nav_snapshot_id: String,
        confirmed_nav: Price,
        processed_tick: i64,
        confirmed_units: i64,
        gross_cashflow: Money,
        net_cashflow: Money,
        subscription_fee: Option<Money>,
        redemption_fee: Option<Money>,
    ) {
        self.nav_snapshot_id = Some(nav_snapshot_id);
        self.confirmed_nav = Some(confirmed_nav);
        self.confirmation_processed_tick = Some(processed_tick);
        self.confirmed_units = Some(confirmed_units);
        self.gross_cashflow = Some(gross_cashflow);
        self.net_cashflow = Some(net_cashflow);
        self.subscription_fee = subscription_fee;
        self.redemption_fee = redemption_fee;
        self.queue_position = None;
        self.status = FundOrderStatusV1::Confirmed;
    }

    pub(crate) fn reject(&mut self, reason_code: String) {
        self.accepted_amount = None;
        self.accepted_units = None;
        self.queued_amount = None;
        self.queued_units = None;
        self.queue_position = None;
        self.reason_code = Some(reason_code);
        self.status = FundOrderStatusV1::Rejected;
    }

    pub(crate) fn cancel(&mut self, reason_code: String) {
        self.accepted_amount = None;
        self.accepted_units = None;
        self.queued_amount = None;
        self.queued_units = None;
        self.queue_position = None;
        self.reason_code = Some(reason_code);
        self.status = FundOrderStatusV1::Cancelled;
    }

    pub(crate) fn prepare_settlement(&mut self, processed_tick: i64) {
        self.settlement_prepared_tick = Some(processed_tick);
        self.status = FundOrderStatusV1::SettlementPending;
    }

    pub(crate) fn mark_settled(&mut self, ledger_transaction_id: String, settled_tick: i64) {
        self.ledger_transaction_id = Some(ledger_transaction_id);
        self.settled_tick = Some(settled_tick);
        self.status = FundOrderStatusV1::Settled;
    }

    pub(crate) fn set_nav_pending(&mut self) {
        self.status = FundOrderStatusV1::NavPending;
    }

    pub(crate) fn set_queue_position(&mut self, queue_position: u32) {
        self.queue_position = Some(queue_position);
    }

    fn compute_hash(&self) -> Result<String, FundError> {
        let mut writer = canonical_writer("SXB_FUND_ORDER_V1")?;
        hash_unsigned(&mut writer, "schemaVersion", self.schema_version)?;
        hash_text(&mut writer, "orderId", &self.order_id)?;
        hash_text(&mut writer, "clientRequestId", &self.client_request_id)?;
        hash_text(&mut writer, "accountId", &self.account_id)?;
        hash_text(&mut writer, "fundId", &self.fund_id)?;
        hash_text(&mut writer, "side", self.side.persisted_name())?;
        hash_optional_long(
            &mut writer,
            "requestedAmountMinorUnits",
            self.requested_amount.map(Money::minor_units),
        )?;
        hash_optional_long(&mut writer, "requestedUnits", self.requested_units)?;
        hash_optional_long(
            &mut writer,
            "acceptedAmountMinorUnits",
            self.accepted_amount.map(Money::minor_units),
        )?;
        hash_optional_long(&mut writer, "acceptedUnits", self.accepted_units)?;
        hash_optional_long(
            &mut writer,
            "queuedAmountMinorUnits",
            self.queued_amount.map(Money::minor_units),
        )?;
        hash_optional_long(&mut writer, "queuedUnits", self.queued_units)?;
        hash_long(&mut writer, "submittedTick", self.submitted_tick)?;
        hash_unsigned_u64(&mut writer, "submissionSequence", self.submission_sequence)?;
        hash_long(&mut writer, "navCutoffTick", self.nav_cutoff_tick)?;
        hash_long(&mut writer, "confirmationTick", self.confirmation_tick)?;
        hash_long(&mut writer, "settlementTick", self.settlement_tick)?;
        hash_unsigned_u64(&mut writer, "quotaDay", self.quota_day)?;
        hash_optional_long(
            &mut writer,
            "confirmedNavRaw",
            self.confirmed_nav.map(Price::raw),
        )?;
        hash_optional_text(
            &mut writer,
            "navSnapshotId",
            self.nav_snapshot_id.as_deref(),
        )?;
        hash_optional_long(
            &mut writer,
            "confirmationProcessedTick",
            self.confirmation_processed_tick,
        )?;
        hash_optional_long(&mut writer, "confirmedUnits", self.confirmed_units)?;
        hash_optional_long(
            &mut writer,
            "grossCashflowMinorUnits",
            self.gross_cashflow.map(Money::minor_units),
        )?;
        hash_optional_long(
            &mut writer,
            "netCashflowMinorUnits",
            self.net_cashflow.map(Money::minor_units),
        )?;
        hash_optional_long(
            &mut writer,
            "subscriptionFeeMinorUnits",
            self.subscription_fee.map(Money::minor_units),
        )?;
        hash_optional_long(
            &mut writer,
            "redemptionFeeMinorUnits",
            self.redemption_fee.map(Money::minor_units),
        )?;
        writer
            .optional_signed_long("queuePosition", self.queue_position.map(i64::from))
            .map_err(FundError::from)?;
        hash_optional_long(
            &mut writer,
            "settlementPreparedTick",
            self.settlement_prepared_tick,
        )?;
        hash_optional_long(&mut writer, "settledTick", self.settled_tick)?;
        hash_optional_text(
            &mut writer,
            "ledgerTransactionId",
            self.ledger_transaction_id.as_deref(),
        )?;
        hash_optional_text(&mut writer, "reasonCode", self.reason_code.as_deref())?;
        hash_text(&mut writer, "status", self.status.persisted_name())?;
        Ok(writer.finish_hex())
    }
}

/// 单基金单日已占用额度。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FundDailyQuotaUsageV1 {
    pub(crate) quota_day: u64,
    pub(crate) used_subscription_amount: i64,
    pub(crate) used_redemption_units: i64,
    pub(crate) usage_hash: String,
}

impl FundDailyQuotaUsageV1 {
    pub(crate) fn empty(quota_day: u64) -> Result<Self, FundError> {
        let mut value = Self {
            quota_day,
            used_subscription_amount: 0,
            used_redemption_units: 0,
            usage_hash: String::new(),
        };
        value.refresh_hash()?;
        Ok(value)
    }

    pub(crate) fn from_parts(
        quota_day: u64,
        used_subscription_amount: i64,
        used_redemption_units: i64,
        usage_hash: String,
    ) -> Result<Self, FundError> {
        let value = Self {
            quota_day,
            used_subscription_amount,
            used_redemption_units,
            usage_hash: require_hash(usage_hash, "quotaUsage.usageHash")?,
        };
        value.validate()?;
        Ok(value)
    }

    /// 返回额度所属游戏日。
    #[must_use]
    pub fn quota_day(&self) -> u64 {
        self.quota_day
    }

    /// 返回已占用申购金额。
    #[must_use]
    pub fn used_subscription_amount(&self) -> Money {
        Money::from_minor_units(self.used_subscription_amount)
    }

    /// 返回已占用赎回份额。
    #[must_use]
    pub fn used_redemption_units(&self) -> i64 {
        self.used_redemption_units
    }

    /// 返回额度记录规范哈希。
    #[must_use]
    pub fn usage_hash(&self) -> &str {
        &self.usage_hash
    }

    pub(crate) fn refresh_hash(&mut self) -> Result<(), FundError> {
        if self.used_subscription_amount < 0 || self.used_redemption_units < 0 {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "quotaUsage",
                "quota usage cannot be negative",
            ));
        }
        self.usage_hash = self.compute_hash()?;
        Ok(())
    }

    pub(crate) fn validate(&self) -> Result<(), FundError> {
        if self.used_subscription_amount < 0 || self.used_redemption_units < 0 {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "quotaUsage",
                "quota usage cannot be negative",
            ));
        }
        if self.compute_hash()? != self.usage_hash {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "quotaUsage.usageHash",
                "quota usage hash mismatch",
            ));
        }
        Ok(())
    }

    fn compute_hash(&self) -> Result<String, FundError> {
        let mut writer = canonical_writer("SXB_FUND_DAILY_QUOTA_USAGE_V1")?;
        hash_unsigned_u64(&mut writer, "quotaDay", self.quota_day)?;
        hash_long(
            &mut writer,
            "usedSubscriptionAmountMinorUnits",
            self.used_subscription_amount,
        )?;
        hash_long(
            &mut writer,
            "usedRedemptionUnits",
            self.used_redemption_units,
        )?;
        Ok(writer.finish_hex())
    }
}

/// 账本侧基金结算意图。
///
/// 该值只描述已经确认的现金与份额方向，不执行账本提交。外部账本以
/// `ledgerBusinessKey` 作为幂等来源键，成功提交后再调用 `mark_order_settled`。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FundSettlementIntentV1 {
    intent_id: String,
    ledger_business_key: String,
    order_id: String,
    account_id: String,
    fund_id: String,
    side: FundOrderSideV1,
    units: Quantity,
    nav_snapshot_id: String,
    confirmed_nav: Price,
    gross_cashflow: Money,
    fee: Money,
    net_cashflow: Money,
    settlement_tick: i64,
    intent_hash: String,
}

impl FundSettlementIntentV1 {
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_order(
        order: &FundOrderV1,
        confirmed_units: i64,
        nav_snapshot_id: String,
        confirmed_nav: Price,
        gross_cashflow: Money,
        fee: Money,
        net_cashflow: Money,
    ) -> Result<Self, FundError> {
        let units = Quantity::from_units(confirmed_units)?;
        if units.units() <= 0
            || gross_cashflow.minor_units() <= 0
            || fee.minor_units() < 0
            || net_cashflow.minor_units() < 0
        {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundSettlementIntent",
                "confirmed settlement amounts must be non-negative and positive in aggregate",
            ));
        }
        let nav_snapshot_id =
            require_identifier(nav_snapshot_id, "fundSettlementIntent.navSnapshotId", 160)?;
        let intent_hash = settlement_intent_hash(
            order,
            confirmed_units,
            &nav_snapshot_id,
            confirmed_nav,
            gross_cashflow,
            fee,
            net_cashflow,
        )?;
        Ok(Self {
            intent_id: format!("fund-settlement-{}", &intent_hash[..32]),
            ledger_business_key: format!(
                "sector_bourse.fund/{}/{}/{}",
                order.fund_id(),
                order.order_id(),
                order.nav_cutoff_tick()
            ),
            order_id: order.order_id().to_owned(),
            account_id: order.account_id().to_owned(),
            fund_id: order.fund_id().to_owned(),
            side: order.side(),
            units,
            nav_snapshot_id,
            confirmed_nav,
            gross_cashflow,
            fee,
            net_cashflow,
            settlement_tick: order.settlement_tick(),
            intent_hash,
        })
    }

    /// 返回结算意图身份。
    #[must_use]
    pub fn intent_id(&self) -> &str {
        &self.intent_id
    }

    /// 返回外部账本幂等业务键。
    #[must_use]
    pub fn ledger_business_key(&self) -> &str {
        &self.ledger_business_key
    }

    /// 返回订单身份。
    #[must_use]
    pub fn order_id(&self) -> &str {
        &self.order_id
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回基金身份。
    #[must_use]
    pub fn fund_id(&self) -> &str {
        &self.fund_id
    }

    /// 返回申赎方向。
    #[must_use]
    pub const fn side(&self) -> FundOrderSideV1 {
        self.side
    }

    /// 返回确认份额绝对值。
    #[must_use]
    pub const fn units(&self) -> Quantity {
        self.units
    }

    /// 返回确认 NAV 快照身份。
    #[must_use]
    pub fn nav_snapshot_id(&self) -> &str {
        &self.nav_snapshot_id
    }

    /// 返回固定确认 NAV。
    #[must_use]
    pub const fn confirmed_nav(&self) -> Price {
        self.confirmed_nav
    }

    /// 返回毛现金金额。
    #[must_use]
    pub const fn gross_cashflow(&self) -> Money {
        self.gross_cashflow
    }

    /// 返回申赎费用。
    #[must_use]
    pub const fn fee(&self) -> Money {
        self.fee
    }

    /// 返回净现金金额。
    #[must_use]
    pub const fn net_cashflow(&self) -> Money {
        self.net_cashflow
    }

    /// 返回结算延迟结束 tick。
    #[must_use]
    pub const fn settlement_tick(&self) -> i64 {
        self.settlement_tick
    }

    /// 返回账本侧现金变化：申购为负，赎回为正。
    pub fn cash_delta(&self) -> Result<Money, FundError> {
        match self.side {
            FundOrderSideV1::Subscribe => {
                let value = self
                    .gross_cashflow
                    .minor_units()
                    .checked_neg()
                    .ok_or_else(|| arithmetic("fundSettlementIntent.cashDelta"))?;
                Ok(Money::from_minor_units(value))
            }
            FundOrderSideV1::Redeem => Ok(self.net_cashflow),
        }
    }

    /// 返回账本侧基金份额变化：申购为正，赎回为负。
    pub fn unit_delta(&self) -> Result<i64, FundError> {
        match self.side {
            FundOrderSideV1::Subscribe => Ok(self.units.units()),
            FundOrderSideV1::Redeem => self
                .units
                .units()
                .checked_neg()
                .ok_or_else(|| arithmetic("fundSettlementIntent.unitDelta")),
        }
    }

    /// 返回结算意图规范哈希。
    #[must_use]
    pub fn intent_hash(&self) -> &str {
        &self.intent_hash
    }

    pub(crate) fn validate(&self) -> Result<(), FundError> {
        require_identifier(self.intent_id.clone(), "fundSettlementIntent.intentId", 160)?;
        require_identifier(
            self.ledger_business_key.clone(),
            "fundSettlementIntent.ledgerBusinessKey",
            256,
        )?;
        require_identifier(self.order_id.clone(), "fundSettlementIntent.orderId", 160)?;
        require_identifier(
            self.account_id.clone(),
            "fundSettlementIntent.accountId",
            64,
        )?;
        require_identifier(self.fund_id.clone(), "fundSettlementIntent.fundId", 128)?;
        require_identifier(
            self.nav_snapshot_id.clone(),
            "fundSettlementIntent.navSnapshotId",
            160,
        )?;
        require_non_negative_tick(self.settlement_tick, "fundSettlementIntent.settlementTick")?;
        if self.units.units() <= 0
            || self.gross_cashflow.minor_units() <= 0
            || self.fee.minor_units() < 0
            || self.net_cashflow.minor_units() < 0
        {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundSettlementIntent.amounts",
                "settlement amounts are outside their valid range",
            ));
        }
        let expected = settlement_intent_hash_from_fields(self)?;
        if expected != self.intent_hash
            || self.intent_id != format!("fund-settlement-{}", &expected[..32])
        {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundSettlementIntent.intentHash",
                "settlement intent hash or identity mismatch",
            ));
        }
        Ok(())
    }
}

fn validate_request_fields(order: &FundOrderV1) -> Result<(), FundError> {
    match order.side {
        FundOrderSideV1::Subscribe => {
            if order.requested_amount.is_none()
                || order.requested_units.is_some()
                || order
                    .requested_amount
                    .is_some_and(|value| value.minor_units() <= 0)
            {
                return Err(FundError::new(
                    FundErrorCodeV1::InvalidState,
                    "fundOrder.requestedAmount",
                    "subscription order requires one positive amount and no requested units",
                ));
            }
        }
        FundOrderSideV1::Redeem => {
            if order.requested_units.is_none()
                || order.requested_amount.is_some()
                || order
                    .requested_units
                    .is_some_and(|value| !valid_positive_quantity(value))
            {
                return Err(FundError::new(
                    FundErrorCodeV1::InvalidState,
                    "fundOrder.requestedUnits",
                    "redemption order requires one positive unit quantity and no requested amount",
                ));
            }
        }
    }
    Ok(())
}

fn validate_status_fields(order: &FundOrderV1) -> Result<(), FundError> {
    let no_confirmation = order.confirmed_nav.is_none()
        && order.nav_snapshot_id.is_none()
        && order.confirmation_processed_tick.is_none()
        && order.confirmed_units.is_none()
        && order.gross_cashflow.is_none()
        && order.net_cashflow.is_none()
        && order.subscription_fee.is_none()
        && order.redemption_fee.is_none();
    let has_confirmation = order.confirmed_nav.is_some()
        && order.nav_snapshot_id.is_some()
        && order.confirmation_processed_tick.is_some()
        && order.confirmed_units.is_some()
        && order.gross_cashflow.is_some()
        && order.net_cashflow.is_some()
        && (order.side != FundOrderSideV1::Subscribe || order.subscription_fee.is_some())
        && (order.side != FundOrderSideV1::Redeem || order.redemption_fee.is_some());
    let no_ledger = order.settlement_prepared_tick.is_none()
        && order.settled_tick.is_none()
        && order.ledger_transaction_id.is_none();
    let accepted_full = match order.side {
        FundOrderSideV1::Subscribe => {
            order.accepted_amount == order.requested_amount
                && order.accepted_units.is_none()
                && order.queued_amount.is_none()
                && order.queued_units.is_none()
        }
        FundOrderSideV1::Redeem => {
            order.accepted_units == order.requested_units
                && order.accepted_amount.is_none()
                && order.queued_amount.is_none()
                && order.queued_units.is_none()
        }
    };
    let queued_full = match order.side {
        FundOrderSideV1::Subscribe => {
            order.queued_amount == order.requested_amount
                && order.accepted_amount.is_none()
                && order.accepted_units.is_none()
                && order.queued_units.is_none()
                && order.queue_position.is_some()
        }
        FundOrderSideV1::Redeem => {
            order.queued_units == order.requested_units
                && order.accepted_amount.is_none()
                && order.accepted_units.is_none()
                && order.queued_amount.is_none()
                && order.queue_position.is_some()
        }
    };
    let valid = match order.status {
        FundOrderStatusV1::Submitted => {
            no_confirmation
                && no_ledger
                && order.queue_position.is_none()
                && order.accepted_amount.is_none()
                && order.accepted_units.is_none()
                && order.queued_amount.is_none()
                && order.queued_units.is_none()
        }
        FundOrderStatusV1::WindowAccepted | FundOrderStatusV1::NavPending => {
            no_confirmation && no_ledger && accepted_full && order.queue_position.is_none()
        }
        FundOrderStatusV1::Queued => no_confirmation && no_ledger && queued_full,
        FundOrderStatusV1::Confirmed => {
            has_confirmation && no_ledger && accepted_full && order.queue_position.is_none()
        }
        FundOrderStatusV1::SettlementPending => {
            has_confirmation
                && accepted_full
                && order.settlement_prepared_tick.is_some()
                && order.settled_tick.is_none()
                && order.ledger_transaction_id.is_none()
                && order.queue_position.is_none()
        }
        FundOrderStatusV1::Settled => {
            has_confirmation
                && accepted_full
                && order.settlement_prepared_tick.is_some()
                && order.settled_tick.is_some()
                && order.ledger_transaction_id.is_some()
                && order.queue_position.is_none()
        }
        FundOrderStatusV1::Cancelled | FundOrderStatusV1::Rejected => {
            no_confirmation
                && no_ledger
                && order.queue_position.is_none()
                && order.reason_code.is_some()
                && order.accepted_amount.is_none()
                && order.accepted_units.is_none()
                && order.queued_amount.is_none()
                && order.queued_units.is_none()
        }
    };
    if !valid {
        return Err(FundError::new(
            FundErrorCodeV1::InvalidState,
            "fundOrder.status",
            "fund order fields do not close for the current status",
        ));
    }
    if order.queue_position == Some(0) {
        return Err(FundError::new(
            FundErrorCodeV1::InvalidState,
            "fundOrder.queuePosition",
            "queue position starts at one",
        ));
    }
    if order.reason_code.is_some()
        && !matches!(
            order.status,
            FundOrderStatusV1::Cancelled | FundOrderStatusV1::Rejected
        )
    {
        return Err(FundError::new(
            FundErrorCodeV1::InvalidState,
            "fundOrder.reasonCode",
            "reason code is only valid on a cancelled or rejected order",
        ));
    }
    if has_confirmation {
        let units = order.confirmed_units.ok_or_else(|| {
            FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundOrder.confirmedUnits",
                "confirmed units are missing",
            )
        })?;
        let gross = order.gross_cashflow.ok_or_else(|| {
            FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundOrder.grossCashflow",
                "confirmed gross cashflow is missing",
            )
        })?;
        let net = order.net_cashflow.ok_or_else(|| {
            FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundOrder.netCashflow",
                "confirmed net cashflow is missing",
            )
        })?;
        let fee = order
            .subscription_fee
            .or(order.redemption_fee)
            .ok_or_else(|| {
                FundError::new(
                    FundErrorCodeV1::InvalidState,
                    "fundOrder.fee",
                    "confirmed fee is missing",
                )
            })?;
        if !valid_positive_quantity(units) {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundOrder.confirmedUnits",
                "confirmed units must be positive and within the quantity limit",
            ));
        }
        if gross.minor_units() <= 0
            || fee.minor_units() < 0
            || net.minor_units() < 0
            || gross.checked_sub(fee)? != net
            || order.confirmation_processed_tick < Some(order.confirmation_tick)
        {
            return Err(FundError::new(
                FundErrorCodeV1::InvalidState,
                "fundOrder.confirmedValues",
                "confirmed units, fees, cashflows or timing are inconsistent",
            ));
        }
        match order.side {
            FundOrderSideV1::Subscribe if order.redemption_fee.is_some() => {
                return Err(FundError::new(
                    FundErrorCodeV1::InvalidState,
                    "fundOrder.redemptionFee",
                    "subscription order cannot carry a redemption fee",
                ));
            }
            FundOrderSideV1::Redeem if order.subscription_fee.is_some() => {
                return Err(FundError::new(
                    FundErrorCodeV1::InvalidState,
                    "fundOrder.subscriptionFee",
                    "redemption order cannot carry a subscription fee",
                ));
            }
            _ => {}
        }
    }
    if order
        .settlement_prepared_tick
        .is_some_and(|tick| tick < order.settlement_tick)
        || order
            .settled_tick
            .zip(order.settlement_prepared_tick)
            .is_some_and(|(settled, prepared)| settled < prepared)
    {
        return Err(FundError::new(
            FundErrorCodeV1::InvalidTime,
            "fundOrder.settlementTiming",
            "settlement preparation or completion precedes its delay",
        ));
    }
    if let Some(value) = &order.nav_snapshot_id {
        require_identifier(value.clone(), "fundOrder.navSnapshotId", 160)?;
    }
    if let Some(value) = &order.ledger_transaction_id {
        require_identifier(value.clone(), "fundOrder.ledgerTransactionId", 160)?;
    }
    if let Some(value) = &order.reason_code {
        require_identifier(value.clone(), "fundOrder.reasonCode", 96)?;
    }
    Ok(())
}

fn valid_positive_quantity(units: i64) -> bool {
    units > 0 && Quantity::from_units(units).is_ok()
}

fn settlement_intent_hash(
    order: &FundOrderV1,
    confirmed_units: i64,
    nav_snapshot_id: &str,
    confirmed_nav: Price,
    gross_cashflow: Money,
    fee: Money,
    net_cashflow: Money,
) -> Result<String, FundError> {
    let mut writer = canonical_writer("SXB_FUND_SETTLEMENT_INTENT_V1")?;
    hash_text(&mut writer, "orderId", order.order_id())?;
    hash_text(&mut writer, "accountId", order.account_id())?;
    hash_text(&mut writer, "fundId", order.fund_id())?;
    hash_text(&mut writer, "side", order.side().persisted_name())?;
    hash_long(&mut writer, "units", confirmed_units)?;
    hash_text(&mut writer, "navSnapshotId", nav_snapshot_id)?;
    hash_long(&mut writer, "confirmedNavRaw", confirmed_nav.raw())?;
    hash_long(
        &mut writer,
        "grossCashflowMinorUnits",
        gross_cashflow.minor_units(),
    )?;
    hash_long(&mut writer, "feeMinorUnits", fee.minor_units())?;
    hash_long(
        &mut writer,
        "netCashflowMinorUnits",
        net_cashflow.minor_units(),
    )?;
    hash_long(&mut writer, "settlementTick", order.settlement_tick())?;
    Ok(writer.finish_hex())
}

fn settlement_intent_hash_from_fields(
    intent: &FundSettlementIntentV1,
) -> Result<String, FundError> {
    let mut writer = canonical_writer("SXB_FUND_SETTLEMENT_INTENT_V1")?;
    hash_text(&mut writer, "orderId", &intent.order_id)?;
    hash_text(&mut writer, "accountId", &intent.account_id)?;
    hash_text(&mut writer, "fundId", &intent.fund_id)?;
    hash_text(&mut writer, "side", intent.side.persisted_name())?;
    hash_long(&mut writer, "units", intent.units.units())?;
    hash_text(&mut writer, "navSnapshotId", &intent.nav_snapshot_id)?;
    hash_long(&mut writer, "confirmedNavRaw", intent.confirmed_nav.raw())?;
    hash_long(
        &mut writer,
        "grossCashflowMinorUnits",
        intent.gross_cashflow.minor_units(),
    )?;
    hash_long(&mut writer, "feeMinorUnits", intent.fee.minor_units())?;
    hash_long(
        &mut writer,
        "netCashflowMinorUnits",
        intent.net_cashflow.minor_units(),
    )?;
    hash_long(&mut writer, "settlementTick", intent.settlement_tick)?;
    Ok(writer.finish_hex())
}
