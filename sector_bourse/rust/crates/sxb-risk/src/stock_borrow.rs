//! 股票借券数量、日费、召回与归还状态机。
//!
//! 每份合同只属于一个账户、一个标的和一个 lender pool。合同按游戏日幂等计提借券费，支持召回、
//! BUY_IN_REQUIRED 证据和多次部分归还；数量、费用与状态均由强类型输入推导。异常报价不能进入
//! 日费计提，调用方必须提供已通过熔断门的风险标记价。
//!
//! 本模块不分配借券额度、不生成卖空订单、不冻结现金、不提交 payable、不修改账本、不持久化，
//! 也不访问游戏 API。空头担保释放和实际买券还券由账户与执行 owner 在同一事务中处理。
//!
//! 最近修改：2026-12-08 03:30:00 +08:00

use std::collections::BTreeMap;
use std::error::Error;
use std::fmt::{Display, Formatter};

use serde::{Deserialize, Serialize};
use sxb_canonical::CanonicalWriter;
use sxb_math::{exact_product, mul_div_ceiling, MathError};
use sxb_types::{DomainError, Money, Price, Quantity, RateBps, RATE_BPS_RATIO_DENOMINATOR};

/// 当前借券合同 schema 版本。
pub const STOCK_BORROW_SCHEMA_VERSION: u32 = 1;

const STOCK_BORROW_CONTRACT_SNAPSHOT_HASH_DOMAIN: &str = "SXB_STOCK_BORROW_CONTRACT_SNAPSHOT_V1";

/// 借券合同输入或状态转换的稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StockBorrowErrorCode {
    /// 标识符为空、过长或包含不可见 ASCII。
    InvalidIdentifier,
    /// tick、日、数量或费率无效。
    InvalidInput,
    /// 当前合同状态不允许该操作。
    InvalidState,
    /// 同一日费或归还身份出现不同载荷。
    IdempotencyConflict,
    /// 归还数量超过合同剩余数量。
    InsufficientBorrowedQuantity,
    /// 受检整数或定点运算溢出。
    Overflow,
    /// 内部公式没有闭合。
    ContractMismatch,
}

/// 借券合同的稳定错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct StockBorrowError {
    code: StockBorrowErrorCode,
    field: &'static str,
}

impl StockBorrowError {
    const fn new(code: StockBorrowErrorCode, field: &'static str) -> Self {
        Self { code, field }
    }

    const fn overflow(field: &'static str) -> Self {
        Self::new(StockBorrowErrorCode::Overflow, field)
    }

    /// 返回失败类别。
    #[must_use]
    pub const fn code(self) -> StockBorrowErrorCode {
        self.code
    }

    /// 返回失败字段。
    #[must_use]
    pub const fn field(self) -> &'static str {
        self.field
    }
}

impl Display for StockBorrowError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{:?} failure at {}", self.code, self.field)
    }
}

impl Error for StockBorrowError {}

impl From<DomainError> for StockBorrowError {
    fn from(failure: DomainError) -> Self {
        match failure {
            DomainError::OutOfRange { field } => {
                Self::new(StockBorrowErrorCode::InvalidInput, field)
            }
            DomainError::Overflow { operation } => {
                Self::new(StockBorrowErrorCode::Overflow, operation)
            }
        }
    }
}

impl From<MathError> for StockBorrowError {
    fn from(_: MathError) -> Self {
        Self::overflow("stockBorrowMath")
    }
}

/// 借券合同生命周期状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StockBorrowContractStatusV1 {
    /// 合同可以继续持有或被召回。
    Active,
    /// lender pool 已召回，等待买券或直接归还。
    Recalled,
    /// 买券失败或额度不足，已要求强制买券。
    BuyInRequired,
    /// 合同数量已全部归还。
    Closed,
}

impl StockBorrowContractStatusV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Active => "ACTIVE",
            Self::Recalled => "RECALLED",
            Self::BuyInRequired => "BUY_IN_REQUIRED",
            Self::Closed => "CLOSED",
        }
    }
}

/// 单个游戏日的借券费计提。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockBorrowFeeAccrualV1 {
    borrow_id: String,
    account_id: String,
    instrument_id: String,
    game_day: u64,
    quantity: Quantity,
    risk_mark: Price,
    daily_fee_rate: RateBps,
    fee: Money,
}

impl StockBorrowFeeAccrualV1 {
    /// 返回借券合同身份。
    #[must_use]
    pub fn borrow_id(&self) -> &str {
        &self.borrow_id
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回计提游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 返回计提数量。
    #[must_use]
    pub const fn quantity(&self) -> Quantity {
        self.quantity
    }

    /// 返回风险标记价。
    #[must_use]
    pub const fn risk_mark(&self) -> Price {
        self.risk_mark
    }

    /// 返回合同日费率。
    #[must_use]
    pub const fn daily_fee_rate(&self) -> RateBps {
        self.daily_fee_rate
    }

    /// 返回向上取整后的费用。
    #[must_use]
    pub const fn fee(&self) -> Money {
        self.fee
    }
}

/// 日费计提是否为首次应用。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StockBorrowAccrualStatusV1 {
    /// 新游戏日费用已计入合同。
    Applied,
    /// 同一游戏日相同载荷已经计入，本次返回原结果。
    Replayed,
}

/// 日费计提结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockBorrowAccrualResultV1 {
    status: StockBorrowAccrualStatusV1,
    accrual: StockBorrowFeeAccrualV1,
    total_accrued_fee: Money,
}

impl StockBorrowAccrualResultV1 {
    /// 返回应用状态。
    #[must_use]
    pub const fn status(&self) -> StockBorrowAccrualStatusV1 {
        self.status
    }

    /// 返回本日计提。
    #[must_use]
    pub const fn accrual(&self) -> &StockBorrowFeeAccrualV1 {
        &self.accrual
    }

    /// 返回合同累计未结算借券费。
    #[must_use]
    pub const fn total_accrued_fee(&self) -> Money {
        self.total_accrued_fee
    }
}

/// 召回命令是否首次应用。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StockBorrowRecallStatusV1 {
    /// 合同已进入召回状态。
    Applied,
    /// 同一召回 tick 与截止 tick 已应用。
    Replayed,
}

/// 召回命令结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockBorrowRecallResultV1 {
    status: StockBorrowRecallStatusV1,
    recall_tick: i64,
    buy_in_deadline_tick: i64,
}

impl StockBorrowRecallResultV1 {
    /// 返回应用状态。
    #[must_use]
    pub const fn status(&self) -> StockBorrowRecallStatusV1 {
        self.status
    }

    /// 返回召回 tick。
    #[must_use]
    pub const fn recall_tick(&self) -> i64 {
        self.recall_tick
    }

    /// 返回买券截止 tick。
    #[must_use]
    pub const fn buy_in_deadline_tick(&self) -> i64 {
        self.buy_in_deadline_tick
    }
}

/// 归还命令是否首次应用。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StockBorrowCloseStatusV1 {
    /// 归还数量已从合同剩余量扣除。
    Applied,
    /// 同一归还身份和载荷已经应用。
    Replayed,
}

/// 归还命令结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockBorrowCloseResultV1 {
    status: StockBorrowCloseStatusV1,
    returned_quantity: Quantity,
    remaining_quantity: Quantity,
    contract_status: StockBorrowContractStatusV1,
}

impl StockBorrowCloseResultV1 {
    /// 返回应用状态。
    #[must_use]
    pub const fn status(&self) -> StockBorrowCloseStatusV1 {
        self.status
    }

    /// 返回本次归还数量。
    #[must_use]
    pub const fn returned_quantity(&self) -> Quantity {
        self.returned_quantity
    }

    /// 返回合同剩余借券数量。
    #[must_use]
    pub const fn remaining_quantity(&self) -> Quantity {
        self.remaining_quantity
    }

    /// 返回归还后的合同状态。
    #[must_use]
    pub const fn contract_status(&self) -> StockBorrowContractStatusV1 {
        self.contract_status
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct StockBorrowCloseRecordV1 {
    close_tick: i64,
    quantity: Quantity,
    result: StockBorrowCloseResultV1,
}

/// 单份股票借券合同。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockBorrowContractV1 {
    schema_version: u32,
    borrow_id: String,
    account_id: String,
    instrument_id: String,
    lender_pool_id: String,
    original_quantity: Quantity,
    remaining_quantity: Quantity,
    daily_fee_rate: RateBps,
    opened_tick: i64,
    recall_eligible_tick: i64,
    recall_tick: Option<i64>,
    buy_in_deadline_tick: Option<i64>,
    buy_in_tick: Option<i64>,
    buy_in_evidence_hash: Option<String>,
    status: StockBorrowContractStatusV1,
    closed_tick: Option<i64>,
    accruals: BTreeMap<u64, StockBorrowFeeAccrualV1>,
    total_accrued_fee: Money,
    last_accrual_day: Option<u64>,
    last_close_tick: Option<i64>,
    close_records: BTreeMap<String, StockBorrowCloseRecordV1>,
}

impl StockBorrowContractV1 {
    /// 创建一份已校验的股票借券合同。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        borrow_id: String,
        account_id: String,
        instrument_id: String,
        lender_pool_id: String,
        quantity: Quantity,
        daily_fee_rate: RateBps,
        opened_tick: i64,
        recall_eligible_tick: i64,
    ) -> Result<Self, StockBorrowError> {
        if quantity.units() <= 0 {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidInput,
                "quantity",
            ));
        }
        if daily_fee_rate.minor_units() < 0 {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidInput,
                "dailyFeeRate",
            ));
        }
        if opened_tick < 0 || recall_eligible_tick < opened_tick {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidInput,
                "recallEligibleTick",
            ));
        }
        Ok(Self {
            schema_version: STOCK_BORROW_SCHEMA_VERSION,
            borrow_id: require_identifier(borrow_id, "borrowId", 128)?,
            account_id: require_identifier(account_id, "accountId", 64)?,
            instrument_id: require_identifier(instrument_id, "instrumentId", 128)?,
            lender_pool_id: require_identifier(lender_pool_id, "lenderPoolId", 128)?,
            original_quantity: quantity,
            remaining_quantity: quantity,
            daily_fee_rate,
            opened_tick,
            recall_eligible_tick,
            recall_tick: None,
            buy_in_deadline_tick: None,
            buy_in_tick: None,
            buy_in_evidence_hash: None,
            status: StockBorrowContractStatusV1::Active,
            closed_tick: None,
            accruals: BTreeMap::new(),
            total_accrued_fee: Money::zero(),
            last_accrual_day: None,
            last_close_tick: None,
            close_records: BTreeMap::new(),
        })
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回借券合同身份。
    #[must_use]
    pub fn borrow_id(&self) -> &str {
        &self.borrow_id
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回 lender pool 身份。
    #[must_use]
    pub fn lender_pool_id(&self) -> &str {
        &self.lender_pool_id
    }

    /// 返回原始借券数量。
    #[must_use]
    pub const fn original_quantity(&self) -> Quantity {
        self.original_quantity
    }

    /// 返回当前剩余借券数量。
    #[must_use]
    pub const fn remaining_quantity(&self) -> Quantity {
        self.remaining_quantity
    }

    /// 返回合同日费率。
    #[must_use]
    pub const fn daily_fee_rate(&self) -> RateBps {
        self.daily_fee_rate
    }

    /// 返回合同开仓 tick。
    #[must_use]
    pub const fn opened_tick(&self) -> i64 {
        self.opened_tick
    }

    /// 返回合同可被召回的最早 tick。
    #[must_use]
    pub const fn recall_eligible_tick(&self) -> i64 {
        self.recall_eligible_tick
    }

    /// 返回当前状态。
    #[must_use]
    pub const fn status(&self) -> StockBorrowContractStatusV1 {
        self.status
    }

    /// 返回召回 tick。
    #[must_use]
    pub const fn recall_tick(&self) -> Option<i64> {
        self.recall_tick
    }

    /// 返回买券截止 tick。
    #[must_use]
    pub const fn buy_in_deadline_tick(&self) -> Option<i64> {
        self.buy_in_deadline_tick
    }

    /// 返回 BUY_IN_REQUIRED 首次应用 tick。
    #[must_use]
    pub const fn buy_in_tick(&self) -> Option<i64> {
        self.buy_in_tick
    }

    /// 返回 BUY_IN 证据哈希。
    #[must_use]
    pub fn buy_in_evidence_hash(&self) -> Option<&str> {
        self.buy_in_evidence_hash.as_deref()
    }

    /// 返回已记录的日费计提数量。
    #[must_use]
    pub fn accrual_count(&self) -> usize {
        self.accruals.len()
    }

    /// 返回已记录的归还操作数量。
    #[must_use]
    pub fn close_record_count(&self) -> usize {
        self.close_records.len()
    }

    /// 返回最近一次日费计提游戏日。
    #[must_use]
    pub const fn last_accrual_day(&self) -> Option<u64> {
        self.last_accrual_day
    }

    /// 返回最近一次归还操作 tick。
    #[must_use]
    pub const fn last_close_tick(&self) -> Option<i64> {
        self.last_close_tick
    }

    /// 返回累计未结算借券费。
    #[must_use]
    pub const fn total_accrued_fee(&self) -> Money {
        self.total_accrued_fee
    }

    pub(crate) fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
        borrow_pool_ids: &BTreeMap<String, String>,
    ) -> Result<Self, StockBorrowError> {
        let lender_pool_id = borrow_pool_ids
            .get(&self.lender_pool_id)
            .cloned()
            .ok_or_else(|| {
                StockBorrowError::new(StockBorrowErrorCode::InvalidIdentifier, "lenderPoolId")
            })?;
        let mapped_instrument_id = map_stock_instrument_id(&self.instrument_id, instrument_ids)?;
        let mut accruals = BTreeMap::new();
        for (game_day, accrual) in &self.accruals {
            let accrual_instrument_id =
                map_stock_instrument_id(&accrual.instrument_id, instrument_ids)?;
            if accrual.borrow_id != self.borrow_id
                || accrual.account_id != self.account_id
                || accrual.instrument_id != self.instrument_id
            {
                return Err(StockBorrowError::new(
                    StockBorrowErrorCode::ContractMismatch,
                    "accrual.contract",
                ));
            }
            accruals.insert(
                *game_day,
                StockBorrowFeeAccrualV1 {
                    borrow_id: accrual.borrow_id.clone(),
                    account_id: accrual.account_id.clone(),
                    instrument_id: accrual_instrument_id,
                    game_day: accrual.game_day,
                    quantity: accrual.quantity,
                    risk_mark: accrual.risk_mark,
                    daily_fee_rate: accrual.daily_fee_rate,
                    fee: accrual.fee,
                },
            );
        }
        Ok(Self {
            schema_version: self.schema_version,
            borrow_id: self.borrow_id.clone(),
            account_id: self.account_id.clone(),
            instrument_id: mapped_instrument_id,
            lender_pool_id,
            original_quantity: self.original_quantity,
            remaining_quantity: self.remaining_quantity,
            daily_fee_rate: self.daily_fee_rate,
            opened_tick: self.opened_tick,
            recall_eligible_tick: self.recall_eligible_tick,
            recall_tick: self.recall_tick,
            buy_in_deadline_tick: self.buy_in_deadline_tick,
            buy_in_tick: self.buy_in_tick,
            buy_in_evidence_hash: self.buy_in_evidence_hash.clone(),
            status: self.status,
            closed_tick: self.closed_tick,
            accruals,
            total_accrued_fee: self.total_accrued_fee,
            last_accrual_day: self.last_accrual_day,
            last_close_tick: self.last_close_tick,
            close_records: self.close_records.clone(),
        })
    }

    /// 按游戏日计提一次借券费。
    pub fn accrue_daily_fee(
        &mut self,
        game_day: u64,
        risk_mark: Price,
    ) -> Result<StockBorrowAccrualResultV1, StockBorrowError> {
        if self.last_accrual_day.is_some_and(|day| game_day < day) {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidInput,
                "accrual.gameDay",
            ));
        }
        if let Some(existing) = self.accruals.get(&game_day) {
            if existing.risk_mark == risk_mark && existing.daily_fee_rate == self.daily_fee_rate {
                return Ok(StockBorrowAccrualResultV1 {
                    status: StockBorrowAccrualStatusV1::Replayed,
                    accrual: existing.clone(),
                    total_accrued_fee: self.total_accrued_fee,
                });
            }
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::IdempotencyConflict,
                "accrual.gameDay",
            ));
        }
        if self.status == StockBorrowContractStatusV1::Closed {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidState,
                "contract.status",
            ));
        }
        let expected = self.build_accrual(game_day, risk_mark)?;
        let total = self
            .total_accrued_fee
            .checked_add(expected.fee)
            .map_err(|_| StockBorrowError::overflow("totalAccruedFee"))?;
        self.total_accrued_fee = total;
        self.accruals.insert(game_day, expected.clone());
        self.last_accrual_day = Some(game_day);
        Ok(StockBorrowAccrualResultV1 {
            status: StockBorrowAccrualStatusV1::Applied,
            accrual: expected,
            total_accrued_fee: total,
        })
    }

    /// 召回合同并冻结买券截止 tick。
    pub fn recall(
        &mut self,
        recall_tick: i64,
        buy_in_window_ticks: i64,
    ) -> Result<StockBorrowRecallResultV1, StockBorrowError> {
        if recall_tick < self.recall_eligible_tick || buy_in_window_ticks <= 0 {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidInput,
                "recall",
            ));
        }
        let deadline = recall_tick
            .checked_add(buy_in_window_ticks)
            .ok_or_else(|| StockBorrowError::overflow("buyInDeadlineTick"))?;
        if self.recall_tick == Some(recall_tick) && self.buy_in_deadline_tick == Some(deadline) {
            return Ok(StockBorrowRecallResultV1 {
                status: StockBorrowRecallStatusV1::Replayed,
                recall_tick,
                buy_in_deadline_tick: deadline,
            });
        }
        match self.status {
            StockBorrowContractStatusV1::Active => {
                self.status = StockBorrowContractStatusV1::Recalled;
                self.recall_tick = Some(recall_tick);
                self.buy_in_deadline_tick = Some(deadline);
                Ok(StockBorrowRecallResultV1 {
                    status: StockBorrowRecallStatusV1::Applied,
                    recall_tick,
                    buy_in_deadline_tick: deadline,
                })
            }
            StockBorrowContractStatusV1::Recalled | StockBorrowContractStatusV1::BuyInRequired => {
                Err(StockBorrowError::new(
                    StockBorrowErrorCode::IdempotencyConflict,
                    "recall.payload",
                ))
            }
            StockBorrowContractStatusV1::Closed => Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidState,
                "contract.status",
            )),
        }
    }

    /// 以外部证据把召回合同推进到强制买券状态。
    pub fn require_buy_in(
        &mut self,
        evidence_hash: String,
        tick: i64,
    ) -> Result<(), StockBorrowError> {
        let evidence_hash = require_sha256(evidence_hash, "buyInEvidenceHash")?;
        let deadline = self.buy_in_deadline_tick.ok_or_else(|| {
            StockBorrowError::new(StockBorrowErrorCode::InvalidState, "contract.recall")
        })?;
        if tick < deadline {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidState,
                "buyInDeadlineTick",
            ));
        }
        match self.status {
            StockBorrowContractStatusV1::Recalled => {
                self.status = StockBorrowContractStatusV1::BuyInRequired;
                self.buy_in_tick = Some(tick);
                self.buy_in_evidence_hash = Some(evidence_hash);
                Ok(())
            }
            StockBorrowContractStatusV1::BuyInRequired
                if self.buy_in_evidence_hash.as_deref() == Some(&evidence_hash)
                    && self
                        .buy_in_tick
                        .is_some_and(|applied_tick| tick >= applied_tick) =>
            {
                Ok(())
            }
            StockBorrowContractStatusV1::BuyInRequired
                if self.buy_in_evidence_hash.as_deref() == Some(&evidence_hash) =>
            {
                Err(StockBorrowError::new(
                    StockBorrowErrorCode::InvalidInput,
                    "buyInTick",
                ))
            }
            StockBorrowContractStatusV1::BuyInRequired => Err(StockBorrowError::new(
                StockBorrowErrorCode::IdempotencyConflict,
                "buyInEvidenceHash",
            )),
            _ => Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidState,
                "contract.status",
            )),
        }
    }

    /// 归还一部分或全部借券数量。
    pub fn close_quantity(
        &mut self,
        close_id: String,
        quantity: Quantity,
        close_tick: i64,
    ) -> Result<StockBorrowCloseResultV1, StockBorrowError> {
        let close_id = require_identifier(close_id, "closeId", 128)?;
        if quantity.units() <= 0 || close_tick < self.opened_tick {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidInput,
                "closeQuantity",
            ));
        }
        if let Some(previous) = self.close_records.get(&close_id) {
            if previous.quantity == quantity && previous.close_tick == close_tick {
                let mut result = previous.result.clone();
                result.status = StockBorrowCloseStatusV1::Replayed;
                return Ok(result);
            }
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::IdempotencyConflict,
                "closeId",
            ));
        }
        if self.status == StockBorrowContractStatusV1::Closed {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidState,
                "contract.status",
            ));
        }
        if self
            .last_close_tick
            .is_some_and(|last_tick| close_tick < last_tick)
        {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidInput,
                "closeTick",
            ));
        }
        if self.recall_tick.is_some_and(|recall| close_tick < recall)
            || self.buy_in_tick.is_some_and(|buy_in| close_tick < buy_in)
        {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidInput,
                "closeTick",
            ));
        }
        if quantity.units() > self.remaining_quantity.units() {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InsufficientBorrowedQuantity,
                "quantity",
            ));
        }
        let remaining_units = self
            .remaining_quantity
            .units()
            .checked_sub(quantity.units())
            .ok_or_else(|| StockBorrowError::overflow("remainingQuantity"))?;
        let remaining_quantity = Quantity::from_units(remaining_units)?;
        let contract_status = if remaining_units == 0 {
            StockBorrowContractStatusV1::Closed
        } else {
            self.status
        };
        self.remaining_quantity = remaining_quantity;
        self.last_close_tick = Some(close_tick);
        self.status = contract_status;
        if remaining_units == 0 {
            self.closed_tick = Some(close_tick);
        }
        let result = StockBorrowCloseResultV1 {
            status: StockBorrowCloseStatusV1::Applied,
            returned_quantity: quantity,
            remaining_quantity,
            contract_status,
        };
        self.close_records.insert(
            close_id,
            StockBorrowCloseRecordV1 {
                close_tick,
                quantity,
                result: result.clone(),
            },
        );
        Ok(result)
    }

    fn build_accrual(
        &self,
        game_day: u64,
        risk_mark: Price,
    ) -> Result<StockBorrowFeeAccrualV1, StockBorrowError> {
        if self.remaining_quantity.units() <= 0 {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidState,
                "contract.remainingQuantity",
            ));
        }
        let notional_minor_units = exact_product(risk_mark.raw(), self.remaining_quantity.units())
            .map_err(|_| StockBorrowError::overflow("borrowFee.notional"))?;
        let fee_minor_units = mul_div_ceiling(
            notional_minor_units,
            self.daily_fee_rate.minor_units(),
            RATE_BPS_RATIO_DENOMINATOR,
        )
        .map_err(|_| StockBorrowError::overflow("borrowFee.daily"))?;
        Ok(StockBorrowFeeAccrualV1 {
            borrow_id: self.borrow_id.clone(),
            account_id: self.account_id.clone(),
            instrument_id: self.instrument_id.clone(),
            game_day,
            quantity: self.remaining_quantity,
            risk_mark,
            daily_fee_rate: self.daily_fee_rate,
            fee: Money::from_minor_units(fee_minor_units),
        })
    }
}

/// 单份股票借券合同的严格 canonical snapshot。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockBorrowContractSnapshotV1 {
    canonical_json: String,
    state_hash: String,
    contract: StockBorrowContractV1,
}

impl StockBorrowContractSnapshotV1 {
    /// 从合同状态创建快照并计算稳定状态哈希。
    pub fn new(contract: StockBorrowContractV1) -> Result<Self, StockBorrowError> {
        validate_contract_snapshot(&contract)?;
        let payload = contract_to_dto(&contract);
        let payload_json = serde_json::to_string(&payload)
            .map_err(|_| StockBorrowError::new(StockBorrowErrorCode::InvalidInput, "snapshot"))?;
        let state_hash = contract_snapshot_hash(&payload_json)?;
        let document = ContractSnapshotDto {
            schema_version: STOCK_BORROW_SCHEMA_VERSION,
            contract: payload,
            state_hash: state_hash.clone(),
        };
        let canonical_json = serde_json::to_string(&document)
            .map_err(|_| StockBorrowError::new(StockBorrowErrorCode::InvalidInput, "snapshot"))?;
        Ok(Self {
            canonical_json,
            state_hash,
            contract,
        })
    }

    /// 从严格 canonical JSON 恢复合同快照。
    pub fn decode(source: &str) -> Result<Self, StockBorrowError> {
        let document: ContractSnapshotDto = serde_json::from_str(source)
            .map_err(|_| StockBorrowError::new(StockBorrowErrorCode::InvalidInput, "snapshot"))?;
        if document.schema_version != STOCK_BORROW_SCHEMA_VERSION {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidInput,
                "snapshot.schemaVersion",
            ));
        }
        let canonical_json = serde_json::to_string(&document)
            .map_err(|_| StockBorrowError::new(StockBorrowErrorCode::InvalidInput, "snapshot"))?;
        if canonical_json != source {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidInput,
                "snapshot.canonicalJson",
            ));
        }
        let payload_json = serde_json::to_string(&document.contract)
            .map_err(|_| StockBorrowError::new(StockBorrowErrorCode::InvalidInput, "snapshot"))?;
        let state_hash = contract_snapshot_hash(&payload_json)?;
        if state_hash != document.state_hash {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::ContractMismatch,
                "snapshot.stateHash",
            ));
        }
        let contract = contract_from_dto(document.contract)?;
        validate_contract_snapshot(&contract)?;
        Ok(Self {
            canonical_json,
            state_hash,
            contract,
        })
    }

    /// 返回恢复后的合同。
    #[must_use]
    pub const fn contract(&self) -> &StockBorrowContractV1 {
        &self.contract
    }

    /// 返回精确 canonical JSON。
    #[must_use]
    pub fn canonical_json(&self) -> &str {
        &self.canonical_json
    }

    /// 返回合同状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

pub(crate) fn contract_snapshot_document(
    contract: &StockBorrowContractV1,
) -> Result<ContractSnapshotDto, StockBorrowError> {
    validate_contract_snapshot(contract)?;
    let payload = contract_to_dto(contract);
    let payload_json = serde_json::to_string(&payload)
        .map_err(|_| StockBorrowError::new(StockBorrowErrorCode::InvalidInput, "snapshot"))?;
    Ok(ContractSnapshotDto {
        schema_version: STOCK_BORROW_SCHEMA_VERSION,
        contract: payload,
        state_hash: contract_snapshot_hash(&payload_json)?,
    })
}

pub(crate) fn contract_from_snapshot_document(
    document: ContractSnapshotDto,
) -> Result<StockBorrowContractV1, StockBorrowError> {
    if document.schema_version != STOCK_BORROW_SCHEMA_VERSION {
        return Err(StockBorrowError::new(
            StockBorrowErrorCode::InvalidInput,
            "snapshot.schemaVersion",
        ));
    }
    let payload_json = serde_json::to_string(&document.contract)
        .map_err(|_| StockBorrowError::new(StockBorrowErrorCode::InvalidInput, "snapshot"))?;
    if contract_snapshot_hash(&payload_json)? != document.state_hash {
        return Err(StockBorrowError::new(
            StockBorrowErrorCode::ContractMismatch,
            "snapshot.stateHash",
        ));
    }
    let contract = contract_from_dto(document.contract)?;
    validate_contract_snapshot(&contract)?;
    Ok(contract)
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
pub(crate) struct ContractSnapshotDto {
    schema_version: u32,
    contract: ContractDto,
    state_hash: String,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct ContractDto {
    schema_version: u32,
    borrow_id: String,
    account_id: String,
    instrument_id: String,
    lender_pool_id: String,
    original_quantity_units: i64,
    remaining_quantity_units: i64,
    daily_fee_rate_bps: i64,
    opened_tick: i64,
    recall_eligible_tick: i64,
    recall_tick: Option<i64>,
    buy_in_deadline_tick: Option<i64>,
    buy_in_tick: Option<i64>,
    buy_in_evidence_hash: Option<String>,
    status: String,
    closed_tick: Option<i64>,
    accruals: Vec<AccrualDto>,
    total_accrued_fee_minor_units: i64,
    last_accrual_day: Option<u64>,
    last_close_tick: Option<i64>,
    close_records: Vec<CloseRecordDto>,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct AccrualDto {
    game_day: u64,
    quantity_units: i64,
    risk_mark_raw: i64,
    daily_fee_rate_bps: i64,
    fee_minor_units: i64,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct CloseRecordDto {
    close_id: String,
    close_tick: i64,
    quantity_units: i64,
    status: String,
    remaining_quantity_units: i64,
    contract_status: String,
}

fn contract_to_dto(contract: &StockBorrowContractV1) -> ContractDto {
    ContractDto {
        schema_version: contract.schema_version,
        borrow_id: contract.borrow_id.clone(),
        account_id: contract.account_id.clone(),
        instrument_id: contract.instrument_id.clone(),
        lender_pool_id: contract.lender_pool_id.clone(),
        original_quantity_units: contract.original_quantity.units(),
        remaining_quantity_units: contract.remaining_quantity.units(),
        daily_fee_rate_bps: contract.daily_fee_rate.minor_units(),
        opened_tick: contract.opened_tick,
        recall_eligible_tick: contract.recall_eligible_tick,
        recall_tick: contract.recall_tick,
        buy_in_deadline_tick: contract.buy_in_deadline_tick,
        buy_in_tick: contract.buy_in_tick,
        buy_in_evidence_hash: contract.buy_in_evidence_hash.clone(),
        status: contract.status.persisted_name().to_owned(),
        closed_tick: contract.closed_tick,
        accruals: contract
            .accruals
            .iter()
            .map(|(game_day, accrual)| AccrualDto {
                game_day: *game_day,
                quantity_units: accrual.quantity.units(),
                risk_mark_raw: accrual.risk_mark.raw(),
                daily_fee_rate_bps: accrual.daily_fee_rate.minor_units(),
                fee_minor_units: accrual.fee.minor_units(),
            })
            .collect(),
        total_accrued_fee_minor_units: contract.total_accrued_fee.minor_units(),
        last_accrual_day: contract.last_accrual_day,
        last_close_tick: contract.last_close_tick,
        close_records: contract
            .close_records
            .iter()
            .map(|(close_id, record)| CloseRecordDto {
                close_id: close_id.clone(),
                close_tick: record.close_tick,
                quantity_units: record.quantity.units(),
                status: match record.result.status {
                    StockBorrowCloseStatusV1::Applied => "APPLIED",
                    StockBorrowCloseStatusV1::Replayed => "REPLAYED",
                }
                .to_owned(),
                remaining_quantity_units: record.result.remaining_quantity.units(),
                contract_status: record.result.contract_status.persisted_name().to_owned(),
            })
            .collect(),
    }
}

fn contract_from_dto(dto: ContractDto) -> Result<StockBorrowContractV1, StockBorrowError> {
    let original_quantity = Quantity::from_units(dto.original_quantity_units)?;
    let remaining_quantity = Quantity::from_units(dto.remaining_quantity_units)?;
    if original_quantity.units() <= 0 || remaining_quantity.units() > original_quantity.units() {
        return Err(StockBorrowError::new(
            StockBorrowErrorCode::InvalidInput,
            "snapshot.quantity",
        ));
    }
    let daily_fee_rate = RateBps::from_minor_units(dto.daily_fee_rate_bps)?;
    if daily_fee_rate.minor_units() < 0 {
        return Err(StockBorrowError::new(
            StockBorrowErrorCode::InvalidInput,
            "snapshot.dailyFeeRate",
        ));
    }
    let status = contract_status(&dto.status)?;
    let mut accruals = BTreeMap::new();
    let mut total_accrued_fee = Money::zero();
    for accrual in dto.accruals {
        if accrual.game_day == 0
            || accrual.quantity_units <= 0
            || accrual.risk_mark_raw <= 0
            || accrual.daily_fee_rate_bps < 0
            || accrual.fee_minor_units < 0
        {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidInput,
                "snapshot.accrual",
            ));
        }
        let fee = Money::from_minor_units(accrual.fee_minor_units);
        total_accrued_fee = total_accrued_fee
            .checked_add(fee)
            .map_err(|_| StockBorrowError::overflow("snapshot.accrualFee"))?;
        let previous = accruals.insert(
            accrual.game_day,
            StockBorrowFeeAccrualV1 {
                borrow_id: dto.borrow_id.clone(),
                account_id: dto.account_id.clone(),
                instrument_id: dto.instrument_id.clone(),
                game_day: accrual.game_day,
                quantity: Quantity::from_units(accrual.quantity_units)?,
                risk_mark: Price::from_raw(accrual.risk_mark_raw)?,
                daily_fee_rate: RateBps::from_minor_units(accrual.daily_fee_rate_bps)?,
                fee,
            },
        );
        if previous.is_some() {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::ContractMismatch,
                "snapshot.accrualDay",
            ));
        }
    }
    if total_accrued_fee.minor_units() != dto.total_accrued_fee_minor_units {
        return Err(StockBorrowError::new(
            StockBorrowErrorCode::ContractMismatch,
            "snapshot.totalAccruedFee",
        ));
    }
    let mut close_records = BTreeMap::new();
    for record in dto.close_records {
        let quantity = Quantity::from_units(record.quantity_units)?;
        let remaining_quantity = Quantity::from_units(record.remaining_quantity_units)?;
        if quantity.units() <= 0
            || remaining_quantity.units() > original_quantity.units()
            || record.close_tick < dto.opened_tick
        {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::InvalidInput,
                "snapshot.closeRecord",
            ));
        }
        let status = close_status(&record.status)?;
        let contract_status = contract_status(&record.contract_status)?;
        if close_records
            .insert(
                record.close_id,
                StockBorrowCloseRecordV1 {
                    close_tick: record.close_tick,
                    quantity,
                    result: StockBorrowCloseResultV1 {
                        status,
                        returned_quantity: quantity,
                        remaining_quantity,
                        contract_status,
                    },
                },
            )
            .is_some()
        {
            return Err(StockBorrowError::new(
                StockBorrowErrorCode::ContractMismatch,
                "snapshot.closeId",
            ));
        }
    }
    let contract = StockBorrowContractV1 {
        schema_version: dto.schema_version,
        borrow_id: require_identifier(dto.borrow_id, "borrowId", 128)?,
        account_id: require_identifier(dto.account_id, "accountId", 64)?,
        instrument_id: require_identifier(dto.instrument_id, "instrumentId", 128)?,
        lender_pool_id: require_identifier(dto.lender_pool_id, "lenderPoolId", 128)?,
        original_quantity,
        remaining_quantity,
        daily_fee_rate,
        opened_tick: dto.opened_tick,
        recall_eligible_tick: dto.recall_eligible_tick,
        recall_tick: dto.recall_tick,
        buy_in_deadline_tick: dto.buy_in_deadline_tick,
        buy_in_tick: dto.buy_in_tick,
        buy_in_evidence_hash: dto
            .buy_in_evidence_hash
            .map(|value| require_sha256(value, "buyInEvidenceHash"))
            .transpose()?,
        status,
        closed_tick: dto.closed_tick,
        accruals,
        total_accrued_fee,
        last_accrual_day: dto.last_accrual_day,
        last_close_tick: dto.last_close_tick,
        close_records,
    };
    validate_contract_snapshot(&contract)?;
    Ok(contract)
}

fn validate_contract_snapshot(contract: &StockBorrowContractV1) -> Result<(), StockBorrowError> {
    if contract.schema_version != STOCK_BORROW_SCHEMA_VERSION
        || contract.opened_tick < 0
        || contract.recall_eligible_tick < contract.opened_tick
        || contract.original_quantity.units() <= 0
        || contract.remaining_quantity.units() > contract.original_quantity.units()
        || (contract.status == StockBorrowContractStatusV1::Closed)
            != (contract.remaining_quantity.units() == 0)
    {
        return Err(StockBorrowError::new(
            StockBorrowErrorCode::ContractMismatch,
            "snapshot.contract",
        ));
    }
    Ok(())
}

fn contract_snapshot_hash(payload_json: &str) -> Result<String, StockBorrowError> {
    let mut writer = CanonicalWriter::new(STOCK_BORROW_CONTRACT_SNAPSHOT_HASH_DOMAIN)
        .map_err(|_| StockBorrowError::new(StockBorrowErrorCode::ContractMismatch, "snapshot"))?;
    writer
        .text("contract")
        .and_then(|()| writer.text(payload_json))
        .map_err(|_| StockBorrowError::new(StockBorrowErrorCode::ContractMismatch, "snapshot"))?;
    Ok(writer.finish_hex())
}

fn contract_status(value: &str) -> Result<StockBorrowContractStatusV1, StockBorrowError> {
    match value {
        "ACTIVE" => Ok(StockBorrowContractStatusV1::Active),
        "RECALLED" => Ok(StockBorrowContractStatusV1::Recalled),
        "BUY_IN_REQUIRED" => Ok(StockBorrowContractStatusV1::BuyInRequired),
        "CLOSED" => Ok(StockBorrowContractStatusV1::Closed),
        _ => Err(StockBorrowError::new(
            StockBorrowErrorCode::InvalidInput,
            "snapshot.status",
        )),
    }
}

fn close_status(value: &str) -> Result<StockBorrowCloseStatusV1, StockBorrowError> {
    match value {
        "APPLIED" => Ok(StockBorrowCloseStatusV1::Applied),
        "REPLAYED" => Ok(StockBorrowCloseStatusV1::Replayed),
        _ => Err(StockBorrowError::new(
            StockBorrowErrorCode::InvalidInput,
            "snapshot.closeStatus",
        )),
    }
}

fn require_identifier(
    value: String,
    field: &'static str,
    maximum_length: usize,
) -> Result<String, StockBorrowError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(StockBorrowError::new(
            StockBorrowErrorCode::InvalidIdentifier,
            field,
        ));
    }
    Ok(value)
}

fn map_stock_instrument_id(
    legacy: &str,
    instrument_ids: &BTreeMap<String, String>,
) -> Result<String, StockBorrowError> {
    if !legacy.starts_with("equity:") && !legacy.starts_with("eq.") {
        return Ok(legacy.to_owned());
    }
    instrument_ids.get(legacy).cloned().ok_or_else(|| {
        StockBorrowError::new(StockBorrowErrorCode::InvalidIdentifier, "instrumentId")
    })
}

fn require_sha256(value: String, field: &'static str) -> Result<String, StockBorrowError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(StockBorrowError::new(
            StockBorrowErrorCode::InvalidInput,
            field,
        ));
    }
    Ok(value)
}

#[cfg(test)]
mod tests {
    use super::{StockBorrowContractSnapshotV1, StockBorrowContractV1, StockBorrowErrorCode};
    use std::collections::BTreeMap;
    use sxb_types::{Price, Quantity, RateBps};

    #[test]
    fn rekey_company_catalog_rebuilds_accrual_instrument_identity_and_decodes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut contract = StockBorrowContractV1::new(
            "borrow.legacy".to_owned(),
            "acct-player".to_owned(),
            "equity:legacy".to_owned(),
            "pool.legacy".to_owned(),
            Quantity::from_units(10)?,
            RateBps::from_minor_units(50)?,
            1,
            2,
        )?;
        contract.accrue_daily_fee(1, Price::from_raw(10_000)?)?;
        let original_fee = contract
            .accruals
            .get(&1)
            .ok_or("source accrual is missing")?
            .fee();
        let migrated = contract.rekey_company_catalog(
            &BTreeMap::from([("equity:legacy".to_owned(), "eq.portable.target".to_owned())]),
            &BTreeMap::from([("pool.legacy".to_owned(), "pool.target".to_owned())]),
        )?;
        let accrual = migrated
            .accruals
            .get(&1)
            .ok_or("migrated accrual is missing")?;
        assert_eq!(accrual.instrument_id(), "eq.portable.target");
        assert_eq!(accrual.fee(), original_fee);
        let encoded = StockBorrowContractSnapshotV1::new(migrated.clone())?
            .canonical_json()
            .to_owned();
        let decoded = StockBorrowContractSnapshotV1::decode(&encoded)?;
        assert_eq!(decoded.contract(), &migrated);

        let missing = contract.rekey_company_catalog(
            &BTreeMap::new(),
            &BTreeMap::from([("pool.legacy".to_owned(), "pool.target".to_owned())]),
        );
        assert_eq!(
            missing.as_ref().err().map(|error| error.code()),
            Some(StockBorrowErrorCode::InvalidIdentifier)
        );
        Ok(())
    }
}
