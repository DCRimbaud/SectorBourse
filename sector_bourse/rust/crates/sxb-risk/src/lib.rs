//! Java 股票现金保证金风险计算器的纯 Rust parity 核心。
//!
//! 计算器从不可变强类型输入推导 cash buckets、多空/总额/净额敞口、保证金、比例、逐持仓估值和
//! 风险状态，不修改或读取运行时。标记证据先于金额运算校验；初始与维持保证金向上取整，保证金
//! 比例向下取整，阈值等号选择更严格的区间；不可用结果只带稳定原因，不伪造部分快照。
//!
//! 本 crate 提供保证金容量、借券池与合同、空头风险、熔断、两 tick 强平确认、计划状态机和
//! 严格快照编解码，但不提交订单或账本、不读取游戏对象，也不承担物理 Save。风险策略哈希冻结
//! 全部保证金阈值，供订单预占和持久化证据进行跨语言绑定；运行时组合和游戏时钟仍由上层负责。
//!
//! 最近修改：2026-12-22 01:40:00 +08:00

#![deny(missing_docs)]

mod circuit_breaker;
mod liquidation_confirmation;
mod liquidation_plan;
mod liquidation_price_estimator;
mod margin_capacity_book;
mod margin_reservation;
mod margin_reservation_codec;
mod stock_borrow;
mod stock_borrow_pool;

pub use circuit_breaker::{
    decode_circuit_breaker_state, decode_circuit_breaker_state_binary,
    encode_circuit_breaker_state, encode_circuit_breaker_state_binary, CircuitBreakerActionV1,
    CircuitBreakerError, CircuitBreakerErrorCode, CircuitBreakerInputV1, CircuitBreakerPolicyV1,
    CircuitBreakerStateV1, MoveBpsEvidenceV1,
};
pub use liquidation_confirmation::{
    decode_liquidation_confirmation_state, decode_liquidation_confirmation_state_binary,
    encode_liquidation_confirmation_state, encode_liquidation_confirmation_state_binary,
    LiquidationConfirmationError, LiquidationConfirmationErrorCode, LiquidationConfirmationInputV1,
    LiquidationConfirmationPolicyV1, LiquidationConfirmationResultV1,
    LiquidationConfirmationStateV1, LiquidationConfirmationStatusV1,
};
pub use liquidation_plan::{
    decode_liquidation_plan_snapshot, decode_liquidation_plan_snapshot_binary,
    encode_liquidation_plan_snapshot, encode_liquidation_plan_snapshot_binary,
    LiquidationBatchDecisionV1, LiquidationBatchV1, LiquidationBudgetSnapshotV1,
    LiquidationCandidateV1, LiquidationFillResultV1, LiquidationFillStatusV1,
    LiquidationInstrumentBudgetV1, LiquidationPlanCauseV1, LiquidationPlanError,
    LiquidationPlanErrorCode, LiquidationPlanPolicyV1, LiquidationPlanSnapshotV1,
    LiquidationPlanStatusV1, LiquidationPlanV1, LiquidationRemainderCloseReasonV1,
    LiquidationRemainderCloseResultV1, LiquidationRemainderCloseStatusV1,
    LiquidationRiskEvidenceV1, LiquidationRiskMetricsV1, LiquidationSideV1,
    LiquidationStallReasonV1, LiquidationStallV1, LIQUIDATION_PLAN_SNAPSHOT_SCHEMA_VERSION,
};
pub use liquidation_price_estimator::{
    estimate_stock_liquidation_price, StockRiskLiquidationPositionInputV1,
    StockRiskLiquidationPriceErrorV1, StockRiskLiquidationSnapshotInputV1,
};
pub use margin_capacity_book::MarginCapacityBookV1;
pub use margin_reservation::{
    MarginCapacityEntryStatusV1, MarginCapacityEntryV1, MarginCapacityJournalError,
    MarginCapacityJournalErrorCode, MarginCapacityJournalV1, MarginCapacityReserveResultV1,
    MarginCapacityReserveStatusV1, MarginCapacitySettleResultV1, MarginCapacitySettleStatusV1,
    MarginCapacitySnapshotV1, ReserveRequestV1, SettleCommandV1,
    MARGIN_CAPACITY_JOURNAL_CANONICAL_ENCODING_VERSION, MARGIN_CAPACITY_JOURNAL_SCHEMA_VERSION,
};
pub use margin_reservation_codec::{
    decode_margin_capacity_snapshot, decode_margin_capacity_snapshot_binary,
    encode_margin_capacity_snapshot, encode_margin_capacity_snapshot_binary,
};
pub use stock_borrow::{
    StockBorrowAccrualResultV1, StockBorrowAccrualStatusV1, StockBorrowCloseResultV1,
    StockBorrowCloseStatusV1, StockBorrowContractSnapshotV1, StockBorrowContractStatusV1,
    StockBorrowContractV1, StockBorrowError, StockBorrowErrorCode, StockBorrowFeeAccrualV1,
    StockBorrowRecallResultV1, StockBorrowRecallStatusV1,
};
pub use stock_borrow_pool::{
    StockBorrowPoolCommitResultV1, StockBorrowPoolCommitStatusV1, StockBorrowPoolError,
    StockBorrowPoolErrorCode, StockBorrowPoolPolicyV1, StockBorrowPoolReleaseResultV1,
    StockBorrowPoolReleaseStatusV1, StockBorrowPoolReservationResultV1,
    StockBorrowPoolReservationStatusV1, StockBorrowPoolSnapshotV1, StockBorrowPoolV1,
};

use std::collections::BTreeSet;
use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_canonical::CanonicalWriter;
use sxb_math::{exact_product, mul_div_ceiling, MathError};
use sxb_types::{
    DomainError, Money, Price, Quantity, RatePpm, MAX_QUANTITY_UNITS, RATE_PPM_UNIT_DENOMINATOR,
};

/// 当前股票风险策略的 schema 版本。
pub const STOCK_RISK_POLICY_SCHEMA_VERSION: u32 = 1;

const STOCK_RISK_POLICY_HASH_DOMAIN: &str = "SXB_STOCK_RISK_POLICY_V1";

/// 默认允许的最大标记时效，单位为市场 tick。
pub const DEFAULT_MAXIMUM_MARK_AGE_TICKS: i64 = 2;

/// 股票风险输入或内部契约的稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StockRiskErrorCode {
    /// 标识符为空、过长或超出可见 ASCII 范围。
    InvalidIdentifier,
    /// 策略阈值、利率或标记时效无效。
    InvalidPolicy,
    /// 标记状态、tick、价格或证据哈希无效。
    InvalidMark,
    /// 金额为负或超出文档声明的范围。
    InvalidAmount,
    /// tick 为负数。
    InvalidTick,
    /// 多个持仓重复使用同一标的身份。
    DuplicateInstrument,
    /// 受检整数或定点算术发生溢出。
    Overflow,
    /// 本应闭合的内部公式没有闭合。
    ContractMismatch,
}

/// 股票风险输入或内部契约的稳定错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct StockRiskError {
    code: StockRiskErrorCode,
    field: &'static str,
}

impl StockRiskError {
    const fn new(code: StockRiskErrorCode, field: &'static str) -> Self {
        Self { code, field }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(self) -> StockRiskErrorCode {
        self.code
    }

    /// 返回失败的字段或公式名。
    #[must_use]
    pub const fn field(self) -> &'static str {
        self.field
    }

    const fn overflow(field: &'static str) -> Self {
        Self::new(StockRiskErrorCode::Overflow, field)
    }

    const fn contract(field: &'static str) -> Self {
        Self::new(StockRiskErrorCode::ContractMismatch, field)
    }
}

impl Display for StockRiskError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(
            formatter,
            "{:?} failure at field or formula {}",
            self.code, self.field
        )
    }
}

impl Error for StockRiskError {}

impl From<MathError> for StockRiskError {
    fn from(_: MathError) -> Self {
        Self::overflow("stock-risk arithmetic")
    }
}

impl From<DomainError> for StockRiskError {
    fn from(failure: DomainError) -> Self {
        match failure {
            DomainError::OutOfRange { field } => {
                Self::new(StockRiskErrorCode::InvalidAmount, field)
            }
            DomainError::Overflow { operation } => {
                Self::new(StockRiskErrorCode::Overflow, operation)
            }
        }
    }
}

/// 已校验股票风险阈值策略。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockRiskPolicyV1 {
    policy_id: String,
    initial_margin_rate: RatePpm,
    maintenance_margin_rate: RatePpm,
    warning_margin_rate: RatePpm,
    liquidation_margin_rate: RatePpm,
    liquidation_target_margin_rate: RatePpm,
    maximum_mark_age_ticks: i64,
    policy_hash: String,
}

impl StockRiskPolicyV1 {
    /// 创建一个已校验阈值策略。
    pub fn new(
        policy_id: String,
        initial_margin_rate: RatePpm,
        maintenance_margin_rate: RatePpm,
        warning_margin_rate: RatePpm,
        liquidation_margin_rate: RatePpm,
        liquidation_target_margin_rate: RatePpm,
        maximum_mark_age_ticks: i64,
    ) -> Result<Self, StockRiskError> {
        let policy_id = require_identifier(policy_id, "policyId", 96)?;
        for (label, rate) in [
            ("initialMarginRate", initial_margin_rate),
            ("maintenanceMarginRate", maintenance_margin_rate),
            ("warningMarginRate", warning_margin_rate),
            ("liquidationMarginRate", liquidation_margin_rate),
            (
                "liquidationTargetMarginRate",
                liquidation_target_margin_rate,
            ),
        ] {
            require_unit_interval(rate, label)?;
        }
        if liquidation_margin_rate >= maintenance_margin_rate
            || maintenance_margin_rate >= warning_margin_rate
            || warning_margin_rate >= initial_margin_rate
            || liquidation_target_margin_rate <= warning_margin_rate
            || liquidation_target_margin_rate > initial_margin_rate
        {
            return Err(StockRiskError::new(
                StockRiskErrorCode::InvalidPolicy,
                "stock-risk threshold ordering",
            ));
        }
        if maximum_mark_age_ticks < 0 {
            return Err(StockRiskError::new(
                StockRiskErrorCode::InvalidPolicy,
                "maximumMarkAgeTicks",
            ));
        }
        let policy_hash = compute_policy_hash(
            &policy_id,
            initial_margin_rate,
            maintenance_margin_rate,
            warning_margin_rate,
            liquidation_margin_rate,
            liquidation_target_margin_rate,
            maximum_mark_age_ticks,
        )?;
        Ok(Self {
            policy_id,
            initial_margin_rate,
            maintenance_margin_rate,
            warning_margin_rate,
            liquidation_margin_rate,
            liquidation_target_margin_rate,
            maximum_mark_age_ticks,
            policy_hash,
        })
    }

    /// 返回当前零售 2x 默认策略。
    pub fn current_retail_default() -> Result<Self, StockRiskError> {
        Self::new(
            "stock-risk-retail-2x-v1".to_owned(),
            RatePpm::from_unit_interval(500_000)?,
            RatePpm::from_unit_interval(300_000)?,
            RatePpm::from_unit_interval(350_000)?,
            RatePpm::from_unit_interval(230_000)?,
            RatePpm::from_unit_interval(400_000)?,
            DEFAULT_MAXIMUM_MARK_AGE_TICKS,
        )
    }

    /// 返回稳定策略身份。
    #[must_use]
    pub fn policy_id(&self) -> &str {
        &self.policy_id
    }

    /// 返回初始保证金利率。
    #[must_use]
    pub const fn initial_margin_rate(&self) -> RatePpm {
        self.initial_margin_rate
    }

    /// 返回维持保证金利率。
    #[must_use]
    pub const fn maintenance_margin_rate(&self) -> RatePpm {
        self.maintenance_margin_rate
    }

    /// 返回警告阈值。
    #[must_use]
    pub const fn warning_margin_rate(&self) -> RatePpm {
        self.warning_margin_rate
    }

    /// 返回硬强平阈值。
    #[must_use]
    pub const fn liquidation_margin_rate(&self) -> RatePpm {
        self.liquidation_margin_rate
    }

    /// 返回强平后目标阈值。
    #[must_use]
    pub const fn liquidation_target_margin_rate(&self) -> RatePpm {
        self.liquidation_target_margin_rate
    }

    /// 返回最大已接受标记时效。
    #[must_use]
    pub const fn maximum_mark_age_ticks(&self) -> i64 {
        self.maximum_mark_age_ticks
    }

    /// 返回冻结全部阈值字段的规范 SHA-256。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }
}

fn compute_policy_hash(
    policy_id: &str,
    initial_margin_rate: RatePpm,
    maintenance_margin_rate: RatePpm,
    warning_margin_rate: RatePpm,
    liquidation_margin_rate: RatePpm,
    liquidation_target_margin_rate: RatePpm,
    maximum_mark_age_ticks: i64,
) -> Result<String, StockRiskError> {
    let invalid = || StockRiskError::new(StockRiskErrorCode::InvalidPolicy, "policyHash");
    let mut writer = CanonicalWriter::new(STOCK_RISK_POLICY_HASH_DOMAIN).map_err(|_| invalid())?;
    writer
        .unsigned_int("canonicalEncodingVersion", STOCK_RISK_POLICY_SCHEMA_VERSION)
        .map_err(|_| invalid())?;
    writer.text("policyId").map_err(|_| invalid())?;
    writer.text(policy_id).map_err(|_| invalid())?;
    writer
        .signed_long("initialMarginRatePpm", initial_margin_rate.ppm())
        .map_err(|_| invalid())?;
    writer
        .signed_long("maintenanceMarginRatePpm", maintenance_margin_rate.ppm())
        .map_err(|_| invalid())?;
    writer
        .signed_long("warningMarginRatePpm", warning_margin_rate.ppm())
        .map_err(|_| invalid())?;
    writer
        .signed_long("liquidationMarginRatePpm", liquidation_margin_rate.ppm())
        .map_err(|_| invalid())?;
    writer
        .signed_long(
            "liquidationTargetMarginRatePpm",
            liquidation_target_margin_rate.ppm(),
        )
        .map_err(|_| invalid())?;
    writer
        .signed_long("maximumMarkAgeTicks", maximum_mark_age_ticks)
        .map_err(|_| invalid())?;
    Ok(writer.finish_hex())
}

/// 单个风险标记的可用性分类。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StockRiskMarkStatusV1 {
    /// 标记价格、tick 和证据哈希完整可用。
    Available,
    /// 没有可用标记。
    Missing,
    /// 标记证据内部不一致。
    Inconsistent,
}

/// 用于保守估计股票退出价格的不变标记证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockRiskMarkV1 {
    status: StockRiskMarkStatusV1,
    risk_exit_price: Option<Price>,
    tick: Option<i64>,
    evidence_hash: Option<String>,
}

impl StockRiskMarkV1 {
    /// 创建带有价格、tick 和证据哈希的可用标记。
    pub fn available(
        risk_exit_price: Price,
        tick: i64,
        evidence_hash: String,
    ) -> Result<Self, StockRiskError> {
        if tick < 0 {
            return Err(StockRiskError::new(
                StockRiskErrorCode::InvalidMark,
                "mark.tick",
            ));
        }
        Ok(Self {
            status: StockRiskMarkStatusV1::Available,
            risk_exit_price: Some(risk_exit_price),
            tick: Some(tick),
            evidence_hash: Some(require_sha256(evidence_hash, "mark.evidenceHash")?),
        })
    }

    /// 创建缺失标记。
    #[must_use]
    pub const fn missing() -> Self {
        Self {
            status: StockRiskMarkStatusV1::Missing,
            risk_exit_price: None,
            tick: None,
            evidence_hash: None,
        }
    }

    /// 创建不一致标记。
    #[must_use]
    pub const fn inconsistent() -> Self {
        Self {
            status: StockRiskMarkStatusV1::Inconsistent,
            risk_exit_price: None,
            tick: None,
            evidence_hash: None,
        }
    }

    /// 返回标记分类。
    #[must_use]
    pub const fn status(&self) -> StockRiskMarkStatusV1 {
        self.status
    }

    /// 标记可用时返回保守风险退出价格。
    #[must_use]
    pub const fn risk_exit_price(&self) -> Option<Price> {
        self.risk_exit_price
    }

    /// 标记可用时返回来源 tick。
    #[must_use]
    pub const fn tick(&self) -> Option<i64> {
        self.tick
    }

    /// 标记可用时返回证据哈希。
    #[must_use]
    pub fn evidence_hash(&self) -> Option<&str> {
        self.evidence_hash.as_deref()
    }
}

/// 一个带风险退出标记的有符号股票持仓。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockRiskPositionV1 {
    instrument_id: String,
    signed_units: i64,
    mark: StockRiskMarkV1,
    margin_amounts: Option<StockRiskPositionMarginAmountsV1>,
}

/// 单个持仓在当前标价下由应用层派生的精确保证金金额。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct StockRiskPositionMarginAmountsV1 {
    initial: Money,
    maintenance: Money,
    warning: Money,
    liquidation: Money,
}

impl StockRiskPositionMarginAmountsV1 {
    /// 创建一组非负且按初始、预警、维持、强平顺序闭合的保证金金额。
    pub fn new(
        initial: Money,
        maintenance: Money,
        warning: Money,
        liquidation: Money,
    ) -> Result<Self, StockRiskError> {
        for (label, value) in [
            ("positionMargin.initial", initial),
            ("positionMargin.maintenance", maintenance),
            ("positionMargin.warning", warning),
            ("positionMargin.liquidation", liquidation),
        ] {
            require_non_negative(value, label)?;
        }
        if liquidation > maintenance || maintenance > warning || warning > initial {
            return Err(StockRiskError::new(
                StockRiskErrorCode::InvalidAmount,
                "positionMargin threshold ordering",
            ));
        }
        Ok(Self {
            initial,
            maintenance,
            warning,
            liquidation,
        })
    }

    /// 返回初始保证金。
    #[must_use]
    pub const fn initial(self) -> Money {
        self.initial
    }

    /// 返回维持保证金。
    #[must_use]
    pub const fn maintenance(self) -> Money {
        self.maintenance
    }

    /// 返回预警保证金。
    #[must_use]
    pub const fn warning(self) -> Money {
        self.warning
    }

    /// 返回强硬平保证金。
    #[must_use]
    pub const fn liquidation(self) -> Money {
        self.liquidation
    }
}

impl StockRiskPositionV1 {
    /// 创建有符号持仓；正数表示多头，负数表示空头。
    pub fn new(
        instrument_id: String,
        signed_units: i64,
        mark: StockRiskMarkV1,
    ) -> Result<Self, StockRiskError> {
        let instrument_id = require_identifier(instrument_id, "instrumentId", 128)?;
        if signed_units == 0 || !(-MAX_QUANTITY_UNITS..=MAX_QUANTITY_UNITS).contains(&signed_units)
        {
            return Err(StockRiskError::new(
                StockRiskErrorCode::InvalidAmount,
                "signedUnits",
            ));
        }
        Ok(Self {
            instrument_id,
            signed_units,
            mark,
            margin_amounts: None,
        })
    }

    /// 创建带逐笔融资保证金金额的有符号持仓。
    pub fn new_with_margin_amounts(
        instrument_id: String,
        signed_units: i64,
        mark: StockRiskMarkV1,
        margin_amounts: StockRiskPositionMarginAmountsV1,
    ) -> Result<Self, StockRiskError> {
        let mut value = Self::new(instrument_id, signed_units, mark)?;
        value.margin_amounts = Some(margin_amounts);
        Ok(value)
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回有符号数量。
    #[must_use]
    pub const fn signed_units(&self) -> i64 {
        self.signed_units
    }

    /// 返回标记证据。
    #[must_use]
    pub const fn mark(&self) -> &StockRiskMarkV1 {
        &self.mark
    }

    /// 返回应用层显式提供的保证金金额；空值表示沿用全局固定策略。
    #[must_use]
    pub const fn margin_amounts(&self) -> Option<StockRiskPositionMarginAmountsV1> {
        self.margin_amounts
    }
}

/// 单次风险评估消费的不可变账户证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockRiskInputV1 {
    account_id: String,
    policy: StockRiskPolicyV1,
    as_of_tick: i64,
    cash_free: Money,
    cash_reserved_order: Money,
    cash_restricted_short: Money,
    cash_settlement_holdback: Money,
    cash_payable_reserve: Money,
    loan: Money,
    debt: Money,
    payable: Money,
    reserved_margin_capacity: Money,
    cost_basis_equity: Option<Money>,
    positions: Vec<StockRiskPositionV1>,
}

impl StockRiskInputV1 {
    /// 创建已校验风险输入，并按标的身份排序持仓。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        account_id: String,
        policy: StockRiskPolicyV1,
        as_of_tick: i64,
        cash_free: Money,
        cash_reserved_order: Money,
        cash_restricted_short: Money,
        cash_settlement_holdback: Money,
        cash_payable_reserve: Money,
        loan: Money,
        debt: Money,
        payable: Money,
        reserved_margin_capacity: Money,
        mut positions: Vec<StockRiskPositionV1>,
    ) -> Result<Self, StockRiskError> {
        let account_id = require_identifier(account_id, "accountId", 64)?;
        if as_of_tick < 0 {
            return Err(StockRiskError::new(
                StockRiskErrorCode::InvalidTick,
                "asOfTick",
            ));
        }
        for (label, amount) in [
            ("cashFree", cash_free),
            ("cashReservedOrder", cash_reserved_order),
            ("cashRestrictedShort", cash_restricted_short),
            ("cashSettlementHoldback", cash_settlement_holdback),
            ("cashPayableReserve", cash_payable_reserve),
            ("loan", loan),
            ("debt", debt),
            ("payable", payable),
            ("reservedMarginCapacity", reserved_margin_capacity),
        ] {
            require_non_negative(amount, label)?;
        }
        positions.sort_by(|left, right| left.instrument_id.cmp(&right.instrument_id));
        let mut instruments = BTreeSet::new();
        for position in &positions {
            if !instruments.insert(position.instrument_id.as_str()) {
                return Err(StockRiskError::new(
                    StockRiskErrorCode::DuplicateInstrument,
                    "positions.instrumentId",
                ));
            }
        }
        Ok(Self {
            account_id,
            policy,
            as_of_tick,
            cash_free,
            cash_reserved_order,
            cash_restricted_short,
            cash_settlement_holdback,
            cash_payable_reserve,
            loan,
            debt,
            payable,
            reserved_margin_capacity,
            cost_basis_equity: None,
            positions,
        })
    }

    /// 设置不包含未实现浮盈的新开仓权益下限。
    ///
    /// 风险健康与强平仍按市值权益计算；新开仓可用保证金取市值权益与该值的较小者，
    /// 因此浮亏会削减额度，浮盈不会凭空增加额度。
    #[must_use]
    pub const fn with_cost_basis_equity(mut self, equity: Money) -> Self {
        self.cost_basis_equity = Some(equity);
        self
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回策略。
    #[must_use]
    pub const fn policy(&self) -> &StockRiskPolicyV1 {
        &self.policy
    }

    /// 返回评估 tick。
    #[must_use]
    pub const fn as_of_tick(&self) -> i64 {
        self.as_of_tick
    }

    /// 返回可用现金。
    #[must_use]
    pub const fn cash_free(&self) -> Money {
        self.cash_free
    }

    /// 返回订单预占现金。
    #[must_use]
    pub const fn cash_reserved_order(&self) -> Money {
        self.cash_reserved_order
    }

    /// 返回受限空头所得现金。
    #[must_use]
    pub const fn cash_restricted_short(&self) -> Money {
        self.cash_restricted_short
    }

    /// 返回结算留存。
    #[must_use]
    pub const fn cash_settlement_holdback(&self) -> Money {
        self.cash_settlement_holdback
    }

    /// 返回应付预留现金。
    #[must_use]
    pub const fn cash_payable_reserve(&self) -> Money {
        self.cash_payable_reserve
    }

    /// 返回保证金借款。
    #[must_use]
    pub const fn loan(&self) -> Money {
        self.loan
    }

    /// 返回无担保债务。
    #[must_use]
    pub const fn debt(&self) -> Money {
        self.debt
    }

    /// 返回已确认应付。
    #[must_use]
    pub const fn payable(&self) -> Money {
        self.payable
    }

    /// 返回未结订单预占保证金容量。
    #[must_use]
    pub const fn reserved_margin_capacity(&self) -> Money {
        self.reserved_margin_capacity
    }

    /// 返回按标的身份排序的持仓。
    #[must_use]
    pub fn positions(&self) -> &[StockRiskPositionV1] {
        &self.positions
    }
}

/// 单个持仓的精确风险值。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockRiskPositionValuationV1 {
    instrument_id: String,
    signed_units: i64,
    mark: StockRiskMarkV1,
    risk_notional: Money,
    initial_margin: Money,
    maintenance_margin: Money,
    warning_margin: Money,
    liquidation_margin: Money,
}

impl StockRiskPositionValuationV1 {
    /// 创建一个闭合的持仓估值。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        instrument_id: String,
        signed_units: i64,
        mark: StockRiskMarkV1,
        risk_notional: Money,
        initial_margin: Money,
        maintenance_margin: Money,
        warning_margin: Money,
        liquidation_margin: Money,
    ) -> Result<Self, StockRiskError> {
        let instrument_id = require_identifier(instrument_id, "instrumentId", 128)?;
        if signed_units == 0 || !(-MAX_QUANTITY_UNITS..=MAX_QUANTITY_UNITS).contains(&signed_units)
        {
            return Err(StockRiskError::new(
                StockRiskErrorCode::InvalidAmount,
                "valuation.signedUnits",
            ));
        }
        let price = mark.risk_exit_price().ok_or_else(|| {
            StockRiskError::new(StockRiskErrorCode::InvalidMark, "valuation.mark")
        })?;
        require_non_negative(risk_notional, "valuation.riskNotional")?;
        require_non_negative(initial_margin, "valuation.initialMargin")?;
        require_non_negative(maintenance_margin, "valuation.maintenanceMargin")?;
        require_non_negative(warning_margin, "valuation.warningMargin")?;
        require_non_negative(liquidation_margin, "valuation.liquidationMargin")?;
        if liquidation_margin > maintenance_margin
            || maintenance_margin > warning_margin
            || warning_margin > initial_margin
        {
            return Err(StockRiskError::new(
                StockRiskErrorCode::InvalidAmount,
                "valuation.marginThresholdOrdering",
            ));
        }
        let units = signed_units.checked_abs().ok_or_else(|| {
            StockRiskError::new(StockRiskErrorCode::InvalidAmount, "valuation.signedUnits")
        })?;
        let quantity = Quantity::from_units(units)?;
        let expected = Money::from_minor_units(
            exact_product(price.raw(), quantity.units())
                .map_err(|_| StockRiskError::overflow("valuation.riskNotional"))?,
        );
        if expected != risk_notional {
            return Err(StockRiskError::contract("valuation price times quantity"));
        }
        Ok(Self {
            instrument_id,
            signed_units,
            mark,
            risk_notional,
            initial_margin,
            maintenance_margin,
            warning_margin,
            liquidation_margin,
        })
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回有符号数量。
    #[must_use]
    pub const fn signed_units(&self) -> i64 {
        self.signed_units
    }

    /// 返回标记。
    #[must_use]
    pub const fn mark(&self) -> &StockRiskMarkV1 {
        &self.mark
    }

    /// 返回绝对风险名义金额。
    #[must_use]
    pub const fn risk_notional(&self) -> Money {
        self.risk_notional
    }

    /// 返回初始保证金。
    #[must_use]
    pub const fn initial_margin(&self) -> Money {
        self.initial_margin
    }

    /// 返回维持保证金。
    #[must_use]
    pub const fn maintenance_margin(&self) -> Money {
        self.maintenance_margin
    }

    /// 返回预警保证金。
    #[must_use]
    pub const fn warning_margin(&self) -> Money {
        self.warning_margin
    }

    /// 返回强硬平保证金。
    #[must_use]
    pub const fn liquidation_margin(&self) -> Money {
        self.liquidation_margin
    }

    /// 判断持仓是否为多头。
    #[must_use]
    pub const fn is_long(&self) -> bool {
        self.signed_units > 0
    }
}

/// 由闭合风险数据派生的稳定状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StockRiskStatusV1 {
    /// 不存在股票敞口。
    NoExposure,
    /// 保证金比例高于警告阈值。
    Healthy,
    /// 保证金比例等于或低于警告阈值，且高于维持保证金阈值。
    Warning,
    /// 保证金比例等于或低于维持保证金阈值，且高于强硬平阈值。
    MarginCall,
    /// 权益非正，或保证金比例等于或低于强硬平阈值。
    LiquidationRequired,
}

impl StockRiskStatusV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::NoExposure => "NO_EXPOSURE",
            Self::Healthy => "HEALTHY",
            Self::Warning => "WARNING",
            Self::MarginCall => "MARGIN_CALL",
            Self::LiquidationRequired => "LIQUIDATION_REQUIRED",
        }
    }
}

/// 风险不可用评估的稳定原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StockRiskReasonCodeV1 {
    /// 至少一个持仓没有标记。
    MissingMark,
    /// 至少一个标记的年龄超过策略允许值。
    StaleMark,
    /// 标记证据不一致，或来自未来。
    InconsistentMark,
    /// 精确算术溢出。
    Overflow,
}

impl StockRiskReasonCodeV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::MissingMark => "MISSING_MARK",
            Self::StaleMark => "STALE_MARK",
            Self::InconsistentMark => "INCONSISTENT_MARK",
            Self::Overflow => "OVERFLOW",
        }
    }
}

/// 闭合且不可变的股票风险快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockRiskSnapshotV1 {
    account_id: String,
    policy: StockRiskPolicyV1,
    as_of_tick: i64,
    cash: Money,
    cash_free: Money,
    cash_reserved_order: Money,
    cash_restricted_short: Money,
    cash_settlement_holdback: Money,
    cash_payable_reserve: Money,
    loan: Money,
    debt: Money,
    payable: Money,
    long_risk_value: Money,
    short_risk_value: Money,
    gross_exposure: Money,
    net_exposure: Money,
    margin_equity: Money,
    initial_margin: Money,
    maintenance_margin: Money,
    warning_margin: Money,
    liquidation_margin: Money,
    explicit_margin_amounts: bool,
    reserved_margin_capacity: Money,
    available_margin: Money,
    risk_buffer: Money,
    margin_ratio_ppm: Option<i64>,
    status: StockRiskStatusV1,
    positions: Vec<StockRiskPositionValuationV1>,
}

impl StockRiskSnapshotV1 {
    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回策略。
    #[must_use]
    pub const fn policy(&self) -> &StockRiskPolicyV1 {
        &self.policy
    }

    /// 返回评估 tick。
    #[must_use]
    pub const fn as_of_tick(&self) -> i64 {
        self.as_of_tick
    }

    /// 返回现金总额。
    #[must_use]
    pub const fn cash(&self) -> Money {
        self.cash
    }

    /// 返回可用现金。
    #[must_use]
    pub const fn cash_free(&self) -> Money {
        self.cash_free
    }

    /// 返回订单预占现金。
    #[must_use]
    pub const fn cash_reserved_order(&self) -> Money {
        self.cash_reserved_order
    }

    /// 返回受限空头所得现金。
    #[must_use]
    pub const fn cash_restricted_short(&self) -> Money {
        self.cash_restricted_short
    }

    /// 返回结算留存。
    #[must_use]
    pub const fn cash_settlement_holdback(&self) -> Money {
        self.cash_settlement_holdback
    }

    /// 返回应付预留现金。
    #[must_use]
    pub const fn cash_payable_reserve(&self) -> Money {
        self.cash_payable_reserve
    }

    /// 返回保证金借款。
    #[must_use]
    pub const fn loan(&self) -> Money {
        self.loan
    }

    /// 返回无担保债务。
    #[must_use]
    pub const fn debt(&self) -> Money {
        self.debt
    }

    /// 返回已确认应付。
    #[must_use]
    pub const fn payable(&self) -> Money {
        self.payable
    }

    /// 返回聚合多头风险价值。
    #[must_use]
    pub const fn long_risk_value(&self) -> Money {
        self.long_risk_value
    }

    /// 返回聚合空头风险价值。
    #[must_use]
    pub const fn short_risk_value(&self) -> Money {
        self.short_risk_value
    }

    /// 返回多头与空头风险价值之和。
    #[must_use]
    pub const fn gross_exposure(&self) -> Money {
        self.gross_exposure
    }

    /// 返回多头风险价值减去空头风险价值。
    #[must_use]
    pub const fn net_exposure(&self) -> Money {
        self.net_exposure
    }

    /// 返回保证金权益。
    #[must_use]
    pub const fn margin_equity(&self) -> Money {
        self.margin_equity
    }

    /// 返回聚合初始保证金。
    #[must_use]
    pub const fn initial_margin(&self) -> Money {
        self.initial_margin
    }

    /// 返回聚合维持保证金。
    #[must_use]
    pub const fn maintenance_margin(&self) -> Money {
        self.maintenance_margin
    }

    /// 返回预警保证金合计。
    #[must_use]
    pub const fn warning_margin(&self) -> Money {
        self.warning_margin
    }

    /// 返回强平保证金合计。
    #[must_use]
    pub const fn liquidation_margin(&self) -> Money {
        self.liquidation_margin
    }

    /// 返回是否按持仓逐笔显式保证金金额判定状态。
    #[must_use]
    pub const fn explicit_margin_amounts(&self) -> bool {
        self.explicit_margin_amounts
    }

    /// 返回未结订单预占保证金。
    #[must_use]
    pub const fn reserved_margin_capacity(&self) -> Money {
        self.reserved_margin_capacity
    }

    /// 返回可用保证金。
    #[must_use]
    pub const fn available_margin(&self) -> Money {
        self.available_margin
    }

    /// 返回权益减去维持保证金。
    #[must_use]
    pub const fn risk_buffer(&self) -> Money {
        self.risk_buffer
    }

    /// 返回向下取整的 ppm 保证金比例。
    #[must_use]
    pub const fn margin_ratio_ppm(&self) -> Option<i64> {
        self.margin_ratio_ppm
    }

    /// 返回派生风险状态。
    #[must_use]
    pub const fn status(&self) -> StockRiskStatusV1 {
        self.status
    }

    /// 判断当前状态是否允许开新风险。
    #[must_use]
    pub fn can_open_risk(&self) -> bool {
        matches!(
            self.status,
            StockRiskStatusV1::NoExposure | StockRiskStatusV1::Healthy
        ) && !is_negative(self.available_margin)
    }

    /// 判断是否必须执行强硬平。
    #[must_use]
    pub const fn requires_liquidation(&self) -> bool {
        matches!(self.status, StockRiskStatusV1::LiquidationRequired)
    }

    /// 返回按标的身份排序的持仓估值。
    #[must_use]
    pub fn positions(&self) -> &[StockRiskPositionValuationV1] {
        &self.positions
    }

    #[allow(clippy::too_many_arguments)]
    fn from_calculated(
        input: &StockRiskInputV1,
        cash: Money,
        long_risk_value: Money,
        short_risk_value: Money,
        gross_exposure: Money,
        net_exposure: Money,
        margin_equity: Money,
        initial_margin: Money,
        maintenance_margin: Money,
        available_margin: Money,
        risk_buffer: Money,
        margin_ratio_ppm: Option<i64>,
        status: StockRiskStatusV1,
        explicit_margin_amounts: bool,
        warning_margin: Money,
        liquidation_margin: Money,
        mut positions: Vec<StockRiskPositionValuationV1>,
    ) -> Result<Self, StockRiskError> {
        positions.sort_by(|left, right| left.instrument_id.cmp(&right.instrument_id));
        let mut instruments = BTreeSet::new();
        for position in &positions {
            if !instruments.insert(position.instrument_id.as_str()) {
                return Err(StockRiskError::new(
                    StockRiskErrorCode::DuplicateInstrument,
                    "snapshot.positions.instrumentId",
                ));
            }
        }
        let expected_cash = [
            input.cash_free,
            input.cash_reserved_order,
            input.cash_restricted_short,
            input.cash_settlement_holdback,
            input.cash_payable_reserve,
        ]
        .into_iter()
        .try_fold(Money::zero(), money_add)?;
        if cash != expected_cash {
            return Err(StockRiskError::contract("snapshot.cash"));
        }
        if gross_exposure != money_add(long_risk_value, short_risk_value)? {
            return Err(StockRiskError::contract("snapshot.grossExposure"));
        }
        if net_exposure != money_sub(long_risk_value, short_risk_value)? {
            return Err(StockRiskError::contract("snapshot.netExposure"));
        }
        let expected_margin_equity = money_sub(
            money_sub(
                money_sub(
                    money_sub(money_add(cash, long_risk_value)?, short_risk_value)?,
                    input.loan,
                )?,
                input.debt,
            )?,
            input.payable,
        )?;
        if margin_equity != expected_margin_equity {
            return Err(StockRiskError::contract("snapshot.marginEquity"));
        }
        if risk_buffer != money_sub(margin_equity, maintenance_margin)? {
            return Err(StockRiskError::contract("snapshot.riskBuffer"));
        }
        if liquidation_margin > maintenance_margin || maintenance_margin > warning_margin {
            return Err(StockRiskError::contract("snapshot.marginThresholds"));
        }
        if available_margin != available_margin_for_new_risk(input, margin_equity, initial_margin)?
        {
            return Err(StockRiskError::contract("snapshot.availableMargin"));
        }
        let mut long_sum = Money::zero();
        let mut short_sum = Money::zero();
        let mut initial_sum = Money::zero();
        let mut maintenance_sum = Money::zero();
        let mut warning_sum = Money::zero();
        let mut liquidation_sum = Money::zero();
        for position in &positions {
            if position.is_long() {
                long_sum = money_add(long_sum, position.risk_notional)?;
            } else {
                short_sum = money_add(short_sum, position.risk_notional)?;
            }
            initial_sum = money_add(initial_sum, position.initial_margin)?;
            maintenance_sum = money_add(maintenance_sum, position.maintenance_margin)?;
            warning_sum = money_add(warning_sum, position.warning_margin)?;
            liquidation_sum = money_add(liquidation_sum, position.liquidation_margin)?;
        }
        if long_sum != long_risk_value
            || short_sum != short_risk_value
            || initial_sum != initial_margin
            || maintenance_sum != maintenance_margin
            || warning_sum != warning_margin
            || liquidation_sum != liquidation_margin
        {
            return Err(StockRiskError::contract("snapshot.positionTotals"));
        }
        let thresholds = StatusThresholdsV1 {
            explicit_margin_amounts,
            maintenance_margin,
            warning_margin,
            liquidation_margin,
        };
        let expected_status = status_for(
            gross_exposure,
            margin_equity,
            margin_ratio_ppm,
            &input.policy,
            &thresholds,
        )?;
        if status != expected_status {
            return Err(StockRiskError::contract("snapshot.status"));
        }
        if is_zero(gross_exposure) != margin_ratio_ppm.is_none() {
            return Err(StockRiskError::contract("snapshot.marginRatioPpm"));
        }
        Ok(Self {
            account_id: input.account_id.clone(),
            policy: input.policy.clone(),
            as_of_tick: input.as_of_tick,
            cash,
            cash_free: input.cash_free,
            cash_reserved_order: input.cash_reserved_order,
            cash_restricted_short: input.cash_restricted_short,
            cash_settlement_holdback: input.cash_settlement_holdback,
            cash_payable_reserve: input.cash_payable_reserve,
            loan: input.loan,
            debt: input.debt,
            payable: input.payable,
            long_risk_value,
            short_risk_value,
            gross_exposure,
            net_exposure,
            margin_equity,
            initial_margin,
            maintenance_margin,
            warning_margin,
            liquidation_margin,
            explicit_margin_amounts,
            reserved_margin_capacity: input.reserved_margin_capacity,
            available_margin,
            risk_buffer,
            margin_ratio_ppm,
            status,
            positions,
        })
    }
}

/// 单个股票风险结果的可用性。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StockRiskResultStatusV1 {
    /// 存在完整快照。
    Available,
    /// 没有完整快照，并带有稳定不可用原因。
    Unavailable,
}

/// 带互斥载荷的闭合股票风险结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum StockRiskResultV1 {
    /// 完整快照。
    Available(Box<StockRiskSnapshotV1>),
    /// 稳定不可用原因。
    Unavailable(StockRiskReasonCodeV1),
}

impl StockRiskResultV1 {
    /// 返回结果可用性。
    #[must_use]
    pub const fn status(&self) -> StockRiskResultStatusV1 {
        match self {
            Self::Available(_) => StockRiskResultStatusV1::Available,
            Self::Unavailable(_) => StockRiskResultStatusV1::Unavailable,
        }
    }

    /// 可用时返回完整快照。
    #[must_use]
    pub fn snapshot(&self) -> Option<&StockRiskSnapshotV1> {
        match self {
            Self::Available(snapshot) => Some(snapshot.as_ref()),
            Self::Unavailable(_) => None,
        }
    }

    /// 不可用时返回稳定原因。
    #[must_use]
    pub const fn reason_code(&self) -> Option<StockRiskReasonCodeV1> {
        match self {
            Self::Available(_) => None,
            Self::Unavailable(reason) => Some(*reason),
        }
    }
}

/// 纯确定性的股票风险计算器。
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct StockRiskCalculator;

impl StockRiskCalculator {
    /// 评估一份完整的不可变风险输入。
    #[must_use]
    pub fn evaluate(&self, input: &StockRiskInputV1) -> StockRiskResultV1 {
        if let Some(reason) = validate_marks(input) {
            return StockRiskResultV1::Unavailable(reason);
        }
        match evaluate_arithmetic(input) {
            Ok(snapshot) => StockRiskResultV1::Available(Box::new(snapshot)),
            Err(_) => StockRiskResultV1::Unavailable(StockRiskReasonCodeV1::Overflow),
        }
    }
}

fn validate_marks(input: &StockRiskInputV1) -> Option<StockRiskReasonCodeV1> {
    for position in input.positions() {
        match position.mark.status() {
            StockRiskMarkStatusV1::Available => {}
            StockRiskMarkStatusV1::Missing => {
                return Some(StockRiskReasonCodeV1::MissingMark);
            }
            StockRiskMarkStatusV1::Inconsistent => {
                return Some(StockRiskReasonCodeV1::InconsistentMark);
            }
        }
        let Some(mark_tick) = position.mark.tick() else {
            return Some(StockRiskReasonCodeV1::InconsistentMark);
        };
        if mark_tick > input.as_of_tick {
            return Some(StockRiskReasonCodeV1::InconsistentMark);
        }
        let Some(mark_age) = input.as_of_tick.checked_sub(mark_tick) else {
            return Some(StockRiskReasonCodeV1::InconsistentMark);
        };
        if mark_age > input.policy.maximum_mark_age_ticks {
            return Some(StockRiskReasonCodeV1::StaleMark);
        }
    }
    None
}

fn evaluate_arithmetic(input: &StockRiskInputV1) -> Result<StockRiskSnapshotV1, StockRiskError> {
    let cash = [
        input.cash_free,
        input.cash_reserved_order,
        input.cash_restricted_short,
        input.cash_settlement_holdback,
        input.cash_payable_reserve,
    ]
    .into_iter()
    .try_fold(Money::zero(), money_add)?;
    let mut long_value = Money::zero();
    let mut short_value = Money::zero();
    let mut initial_margin = Money::zero();
    let mut maintenance_margin = Money::zero();
    let mut warning_margin = Money::zero();
    let mut liquidation_margin = Money::zero();
    let explicit_margin_amounts = input
        .positions
        .iter()
        .any(|position| position.margin_amounts.is_some());
    let mut valuations = Vec::with_capacity(input.positions.len());
    for position in &input.positions {
        let price = position.mark.risk_exit_price().ok_or_else(|| {
            StockRiskError::new(StockRiskErrorCode::InvalidMark, "availableMark.price")
        })?;
        let units = position
            .signed_units
            .checked_abs()
            .ok_or_else(|| StockRiskError::overflow("signedUnits.abs"))?;
        let quantity = Quantity::from_units(units)?;
        let notional = Money::from_minor_units(
            exact_product(price.raw(), quantity.units())
                .map_err(|_| StockRiskError::overflow("priceTimesQuantity"))?,
        );
        let amounts = match position.margin_amounts {
            Some(value) => value,
            None => {
                let initial = apply_rate(notional, input.policy.initial_margin_rate)?;
                let maintenance = apply_rate(notional, input.policy.maintenance_margin_rate)?;
                let warning = apply_rate(notional, input.policy.warning_margin_rate)?;
                let liquidation = apply_rate(notional, input.policy.liquidation_margin_rate)?;
                StockRiskPositionMarginAmountsV1::new(initial, maintenance, warning, liquidation)?
            }
        };
        if amounts.initial > notional
            || amounts.maintenance > notional
            || amounts.warning > notional
            || amounts.liquidation > notional
        {
            return Err(StockRiskError::contract(
                "positionMargin exceeds risk notional",
            ));
        }
        valuations.push(StockRiskPositionValuationV1::new(
            position.instrument_id.clone(),
            position.signed_units,
            position.mark.clone(),
            notional,
            amounts.initial,
            amounts.maintenance,
            amounts.warning,
            amounts.liquidation,
        )?);
        if position.signed_units > 0 {
            long_value = money_add(long_value, notional)?;
        } else {
            short_value = money_add(short_value, notional)?;
        }
        initial_margin = money_add(initial_margin, amounts.initial)?;
        maintenance_margin = money_add(maintenance_margin, amounts.maintenance)?;
        warning_margin = money_add(warning_margin, amounts.warning)?;
        liquidation_margin = money_add(liquidation_margin, amounts.liquidation)?;
    }
    let gross_exposure = money_add(long_value, short_value)?;
    let net_exposure = money_sub(long_value, short_value)?;
    let margin_equity = money_sub(
        money_sub(
            money_sub(
                money_sub(money_add(cash, long_value)?, short_value)?,
                input.loan,
            )?,
            input.debt,
        )?,
        input.payable,
    )?;
    let available_margin = available_margin_for_new_risk(input, margin_equity, initial_margin)?;
    let risk_buffer = money_sub(margin_equity, maintenance_margin)?;
    let margin_ratio_ppm = margin_ratio_ppm(margin_equity, gross_exposure)?;
    let thresholds = StatusThresholdsV1 {
        explicit_margin_amounts,
        maintenance_margin,
        warning_margin,
        liquidation_margin,
    };
    let status = status_for(
        gross_exposure,
        margin_equity,
        margin_ratio_ppm,
        &input.policy,
        &thresholds,
    )?;
    StockRiskSnapshotV1::from_calculated(
        input,
        cash,
        long_value,
        short_value,
        gross_exposure,
        net_exposure,
        margin_equity,
        initial_margin,
        maintenance_margin,
        available_margin,
        risk_buffer,
        margin_ratio_ppm,
        status,
        explicit_margin_amounts,
        warning_margin,
        liquidation_margin,
        valuations,
    )
}

fn apply_rate(amount: Money, rate: RatePpm) -> Result<Money, StockRiskError> {
    let minor_units = mul_div_ceiling(amount.minor_units(), rate.ppm(), RATE_PPM_UNIT_DENOMINATOR)
        .map_err(|_| StockRiskError::overflow("marginRate"))?;
    Ok(Money::from_minor_units(minor_units))
}

fn margin_ratio_ppm(
    margin_equity: Money,
    gross_exposure: Money,
) -> Result<Option<i64>, StockRiskError> {
    if gross_exposure.minor_units() == 0 {
        return Ok(None);
    }
    let numerator = i128::from(margin_equity.minor_units())
        .checked_mul(i128::from(RATE_PPM_UNIT_DENOMINATOR))
        .ok_or_else(|| StockRiskError::overflow("marginRatioPpm.numerator"))?;
    let ratio = numerator.div_euclid(i128::from(gross_exposure.minor_units()));
    i64::try_from(ratio)
        .map(Some)
        .map_err(|_| StockRiskError::overflow("marginRatioPpm"))
}

struct StatusThresholdsV1 {
    explicit_margin_amounts: bool,
    maintenance_margin: Money,
    warning_margin: Money,
    liquidation_margin: Money,
}

fn status_for(
    gross_exposure: Money,
    margin_equity: Money,
    margin_ratio_ppm: Option<i64>,
    policy: &StockRiskPolicyV1,
    thresholds: &StatusThresholdsV1,
) -> Result<StockRiskStatusV1, StockRiskError> {
    if is_zero(gross_exposure) {
        return Ok(StockRiskStatusV1::NoExposure);
    }
    if !is_positive(margin_equity) {
        return Ok(StockRiskStatusV1::LiquidationRequired);
    }
    let ratio =
        margin_ratio_ppm.ok_or_else(|| StockRiskError::contract("status.marginRatioPpm"))?;
    Ok(if thresholds.explicit_margin_amounts {
        if margin_equity > thresholds.warning_margin {
            StockRiskStatusV1::Healthy
        } else if margin_equity > thresholds.maintenance_margin {
            StockRiskStatusV1::Warning
        } else if margin_equity > thresholds.liquidation_margin {
            StockRiskStatusV1::MarginCall
        } else {
            StockRiskStatusV1::LiquidationRequired
        }
    } else if ratio > policy.warning_margin_rate.ppm() {
        StockRiskStatusV1::Healthy
    } else if ratio > policy.maintenance_margin_rate.ppm() {
        StockRiskStatusV1::Warning
    } else if ratio > policy.liquidation_margin_rate.ppm() {
        StockRiskStatusV1::MarginCall
    } else {
        StockRiskStatusV1::LiquidationRequired
    })
}

fn money_add(left: Money, right: Money) -> Result<Money, StockRiskError> {
    left.checked_add(right)
        .map_err(|_| StockRiskError::overflow("money.add"))
}

fn money_sub(left: Money, right: Money) -> Result<Money, StockRiskError> {
    left.checked_sub(right)
        .map_err(|_| StockRiskError::overflow("money.subtract"))
}

fn available_margin_for_new_risk(
    input: &StockRiskInputV1,
    margin_equity: Money,
    initial_margin: Money,
) -> Result<Money, StockRiskError> {
    let market_available = money_sub(
        money_sub(
            money_sub(margin_equity, initial_margin)?,
            input.reserved_margin_capacity,
        )?,
        input.cash_reserved_order,
    )?;
    if market_available.minor_units() <= 0 {
        return Ok(market_available);
    }
    let unrealized_gain = match input.cost_basis_equity {
        Some(cost_equity) if cost_equity < margin_equity => money_sub(margin_equity, cost_equity)?,
        _ => Money::zero(),
    };
    let adjusted = money_sub(market_available, unrealized_gain)?;
    Ok(Money::from_minor_units(adjusted.minor_units().max(0)))
}

fn require_identifier(
    value: String,
    field: &'static str,
    maximum_length: usize,
) -> Result<String, StockRiskError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(StockRiskError::new(
            StockRiskErrorCode::InvalidIdentifier,
            field,
        ));
    }
    Ok(value)
}

fn require_sha256(value: String, field: &'static str) -> Result<String, StockRiskError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(StockRiskError::new(StockRiskErrorCode::InvalidMark, field));
    }
    Ok(value)
}

fn require_unit_interval(rate: RatePpm, field: &'static str) -> Result<(), StockRiskError> {
    if !(0..=RATE_PPM_UNIT_DENOMINATOR).contains(&rate.ppm()) {
        return Err(StockRiskError::new(
            StockRiskErrorCode::InvalidPolicy,
            field,
        ));
    }
    Ok(())
}

fn require_non_negative(amount: Money, field: &'static str) -> Result<(), StockRiskError> {
    if is_negative(amount) {
        return Err(StockRiskError::new(
            StockRiskErrorCode::InvalidAmount,
            field,
        ));
    }
    Ok(())
}

const fn is_negative(amount: Money) -> bool {
    amount.minor_units() < 0
}

const fn is_zero(amount: Money) -> bool {
    amount.minor_units() == 0
}

const fn is_positive(amount: Money) -> bool {
    amount.minor_units() > 0
}
