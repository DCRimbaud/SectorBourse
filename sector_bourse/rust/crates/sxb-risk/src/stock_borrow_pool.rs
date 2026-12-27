//! 单标的借券池额度、预留、承诺、召回、强制买券和归还协调器。
//!
//! 池内恒等式固定为 `totalSupply = unencumbered + reserved + borrowed`。预留只改变未占用与预留
//! 数量，承诺把刚释放的预留转成已借出并创建借券合同；合同归还只有在首次 `APPLIED` 时才把数量
//! 放回未占用余额。所有请求身份和归还身份均可幂等重放，任何受检运算失败都不得发布半状态。
//!
//! 本模块不分配空头订单、不冻结现金、不生成 shortCollateral、不提交 payable 或账本，也不访问
//! 游戏 API、UI 或持久化。多 lender pool 的组合和参与者供给估计由上层市场组件负责。
//!
//! 最近修改：2026-12-08 09:38:00 +08:00

use std::collections::BTreeMap;
use std::error::Error;
use std::fmt::{Display, Formatter};

use serde::{Deserialize, Serialize};
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind, CanonicalWriter,
};
use sxb_math::mul_div_ceiling;
use sxb_types::{DomainError, Money, Price, Quantity, RateBps, RatePpm, RATE_PPM_UNIT_DENOMINATOR};

use crate::stock_borrow::{
    contract_from_snapshot_document, contract_snapshot_document, ContractSnapshotDto,
};
use crate::{
    StockBorrowAccrualResultV1, StockBorrowCloseResultV1, StockBorrowContractSnapshotV1,
    StockBorrowContractV1, StockBorrowRecallResultV1,
};

/// 当前借券池 schema 版本。
pub const STOCK_BORROW_POOL_SCHEMA_VERSION: u32 = 1;

const STOCK_BORROW_POOL_SNAPSHOT_HASH_DOMAIN: &str = "SXB_STOCK_BORROW_POOL_SNAPSHOT_V1";

/// 借券池操作的稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StockBorrowPoolErrorCode {
    /// 标识符为空、过长或包含不可见 ASCII。
    InvalidIdentifier,
    /// 数量、费率或 tick 无效。
    InvalidInput,
    /// 未占用借券数量不足。
    InsufficientSupply,
    /// 归还数量超过指定合同剩余借券量。
    InsufficientBorrowedQuantity,
    /// 指定预留不存在或已不处于可操作状态。
    ReservationNotFound,
    /// 同一请求身份出现不同载荷。
    IdempotencyConflict,
    /// 指定合同不存在。
    ContractNotFound,
    /// 受检整数运算溢出。
    Overflow,
    /// 内部供应恒等式没有闭合。
    ContractMismatch,
}

/// 借券池及其嵌套合同操作的稳定错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct StockBorrowPoolError {
    code: StockBorrowPoolErrorCode,
    field: &'static str,
}

impl StockBorrowPoolError {
    const fn new(code: StockBorrowPoolErrorCode, field: &'static str) -> Self {
        Self { code, field }
    }

    const fn overflow(field: &'static str) -> Self {
        Self::new(StockBorrowPoolErrorCode::Overflow, field)
    }

    /// 返回失败类别。
    #[must_use]
    pub const fn code(self) -> StockBorrowPoolErrorCode {
        self.code
    }

    /// 返回失败字段。
    #[must_use]
    pub const fn field(self) -> &'static str {
        self.field
    }
}

impl Display for StockBorrowPoolError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{:?} failure at {}", self.code, self.field)
    }
}

impl Error for StockBorrowPoolError {}

impl From<crate::StockBorrowError> for StockBorrowPoolError {
    fn from(failure: crate::StockBorrowError) -> Self {
        use crate::StockBorrowErrorCode;

        let code = match failure.code() {
            StockBorrowErrorCode::InvalidIdentifier => StockBorrowPoolErrorCode::InvalidIdentifier,
            StockBorrowErrorCode::InvalidInput => StockBorrowPoolErrorCode::InvalidInput,
            StockBorrowErrorCode::InvalidState => StockBorrowPoolErrorCode::InvalidInput,
            StockBorrowErrorCode::IdempotencyConflict => {
                StockBorrowPoolErrorCode::IdempotencyConflict
            }
            StockBorrowErrorCode::InsufficientBorrowedQuantity => {
                StockBorrowPoolErrorCode::InsufficientBorrowedQuantity
            }
            StockBorrowErrorCode::Overflow => StockBorrowPoolErrorCode::Overflow,
            StockBorrowErrorCode::ContractMismatch => StockBorrowPoolErrorCode::ContractMismatch,
        };
        Self::new(code, failure.field())
    }
}

impl From<DomainError> for StockBorrowPoolError {
    fn from(failure: DomainError) -> Self {
        match failure {
            DomainError::OutOfRange { field } => {
                Self::new(StockBorrowPoolErrorCode::InvalidInput, field)
            }
            DomainError::Overflow { operation } => Self::overflow(operation),
        }
    }
}

/// 借券池初始化策略：按市场开盘量生成供应并冻结日费率。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct StockBorrowPoolPolicyV1 {
    supply_ratio: RatePpm,
    daily_fee_rate: RateBps,
}

impl StockBorrowPoolPolicyV1 {
    /// 创建借券池策略。
    pub fn new(
        supply_ratio: RatePpm,
        daily_fee_rate: RateBps,
    ) -> Result<Self, StockBorrowPoolError> {
        if supply_ratio.ppm() <= 0
            || supply_ratio.ppm() > RATE_PPM_UNIT_DENOMINATOR
            || daily_fee_rate.minor_units() < 0
        {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::InvalidInput,
                "borrowPoolPolicy",
            ));
        }
        Ok(Self {
            supply_ratio,
            daily_fee_rate,
        })
    }

    /// 返回默认策略：开盘量的 10% 作为借券供应，日费率 5 bps。
    pub fn current_default() -> Result<Self, StockBorrowPoolError> {
        Self::new(
            RatePpm::from_unit_interval(100_000).map_err(|_| {
                StockBorrowPoolError::new(
                    StockBorrowPoolErrorCode::InvalidInput,
                    "defaultSupplyRatio",
                )
            })?,
            RateBps::from_bps(5).map_err(|_| {
                StockBorrowPoolError::new(StockBorrowPoolErrorCode::InvalidInput, "defaultDailyFee")
            })?,
        )
    }

    /// 返回供应比例。
    #[must_use]
    pub const fn supply_ratio(&self) -> RatePpm {
        self.supply_ratio
    }

    /// 返回日费率。
    #[must_use]
    pub const fn daily_fee_rate(&self) -> RateBps {
        self.daily_fee_rate
    }

    /// 从市场开盘量创建一份空借券池。
    pub fn pool_for(
        &self,
        pool_id: String,
        instrument_id: String,
        base_volume_at_open: Quantity,
    ) -> Result<StockBorrowPoolV1, StockBorrowPoolError> {
        if base_volume_at_open.units() <= 0 {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::InvalidInput,
                "borrowPool.baseVolume",
            ));
        }
        let supply_units = mul_div_ceiling(
            base_volume_at_open.units(),
            self.supply_ratio.ppm(),
            RATE_PPM_UNIT_DENOMINATOR,
        )
        .map_err(|_| StockBorrowPoolError::overflow("borrowPool.supply"))?;
        if supply_units <= 0 {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::InvalidInput,
                "borrowPool.supply",
            ));
        }
        StockBorrowPoolV1::new(
            pool_id,
            instrument_id,
            Quantity::from_units(supply_units)?,
            self.daily_fee_rate,
        )
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct StockBorrowReservationV1 {
    request_id: String,
    quantity: Quantity,
    reserved_tick: i64,
}

/// 新预留是否首次应用。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StockBorrowPoolReservationStatusV1 {
    /// 未占用数量已转成预留。
    Applied,
    /// 同一请求身份和载荷已经预留。
    Replayed,
    /// 同一请求曾经预留但已释放，不得重新占用供应。
    PreviouslyReleased,
}

/// 借券池预留结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockBorrowPoolReservationResultV1 {
    status: StockBorrowPoolReservationStatusV1,
    request_id: String,
    quantity: Quantity,
    unencumbered_quantity: Quantity,
    reserved_quantity: Quantity,
}

impl StockBorrowPoolReservationResultV1 {
    /// 返回应用状态。
    #[must_use]
    pub const fn status(&self) -> StockBorrowPoolReservationStatusV1 {
        self.status
    }

    /// 返回预留请求身份。
    #[must_use]
    pub fn request_id(&self) -> &str {
        &self.request_id
    }

    /// 返回预留数量。
    #[must_use]
    pub const fn quantity(&self) -> Quantity {
        self.quantity
    }

    /// 返回池内未占用数量。
    #[must_use]
    pub const fn unencumbered_quantity(&self) -> Quantity {
        self.unencumbered_quantity
    }

    /// 返回池内预留总量。
    #[must_use]
    pub const fn reserved_quantity(&self) -> Quantity {
        self.reserved_quantity
    }
}

/// 预留释放是否首次应用。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StockBorrowPoolReleaseStatusV1 {
    /// 预留数量已放回未占用余额。
    Applied,
    /// 同一释放身份和载荷已经应用。
    Replayed,
}

/// 借券池预留释放结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockBorrowPoolReleaseResultV1 {
    status: StockBorrowPoolReleaseStatusV1,
    request_id: String,
    released_quantity: Quantity,
    unencumbered_quantity: Quantity,
    reserved_quantity: Quantity,
}

impl StockBorrowPoolReleaseResultV1 {
    /// 返回应用状态。
    #[must_use]
    pub const fn status(&self) -> StockBorrowPoolReleaseStatusV1 {
        self.status
    }

    /// 返回原预留请求身份。
    #[must_use]
    pub fn request_id(&self) -> &str {
        &self.request_id
    }

    /// 返回释放数量。
    #[must_use]
    pub const fn released_quantity(&self) -> Quantity {
        self.released_quantity
    }

    /// 返回池内未占用数量。
    #[must_use]
    pub const fn unencumbered_quantity(&self) -> Quantity {
        self.unencumbered_quantity
    }

    /// 返回池内预留总量。
    #[must_use]
    pub const fn reserved_quantity(&self) -> Quantity {
        self.reserved_quantity
    }
}

/// 预留转合同是否首次应用。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StockBorrowPoolCommitStatusV1 {
    /// 已创建借券合同。
    Applied,
    /// 同一请求和合同身份已经提交。
    Replayed,
}

/// 借券池承诺结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockBorrowPoolCommitResultV1 {
    status: StockBorrowPoolCommitStatusV1,
    contract: StockBorrowContractV1,
    reserved_quantity: Quantity,
    borrowed_quantity: Quantity,
}

impl StockBorrowPoolCommitResultV1 {
    /// 返回应用状态。
    #[must_use]
    pub const fn status(&self) -> StockBorrowPoolCommitStatusV1 {
        self.status
    }

    /// 返回已提交合同。
    #[must_use]
    pub const fn contract(&self) -> &StockBorrowContractV1 {
        &self.contract
    }

    /// 返回池内预留总量。
    #[must_use]
    pub const fn reserved_quantity(&self) -> Quantity {
        self.reserved_quantity
    }

    /// 返回池内已借出总量。
    #[must_use]
    pub const fn borrowed_quantity(&self) -> Quantity {
        self.borrowed_quantity
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct StockBorrowCommittedRequestV1 {
    borrow_id: String,
    quantity: Quantity,
    account_id: String,
    opened_tick: i64,
    recall_eligible_tick: i64,
}

/// 单标的借券池。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockBorrowPoolV1 {
    schema_version: u32,
    pool_id: String,
    instrument_id: String,
    daily_fee_rate: RateBps,
    total_supply_quantity: Quantity,
    unencumbered_quantity: Quantity,
    reserved_quantity: Quantity,
    borrowed_quantity: Quantity,
    reservations: BTreeMap<String, StockBorrowReservationV1>,
    released_requests: BTreeMap<String, StockBorrowReservationV1>,
    committed_requests: BTreeMap<String, StockBorrowCommittedRequestV1>,
    release_records: BTreeMap<String, StockBorrowReleaseRecordV1>,
    contracts: BTreeMap<String, StockBorrowContractV1>,
}

impl StockBorrowPoolV1 {
    /// 创建一份供应恒等式闭合的借券池。
    pub fn new(
        pool_id: String,
        instrument_id: String,
        total_supply_quantity: Quantity,
        daily_fee_rate: RateBps,
    ) -> Result<Self, StockBorrowPoolError> {
        if total_supply_quantity.units() <= 0 || daily_fee_rate.minor_units() < 0 {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::InvalidInput,
                "pool.supplyOrRate",
            ));
        }
        Ok(Self {
            schema_version: STOCK_BORROW_POOL_SCHEMA_VERSION,
            pool_id: require_identifier(pool_id, "poolId", 128)?,
            instrument_id: require_identifier(instrument_id, "instrumentId", 128)?,
            daily_fee_rate,
            total_supply_quantity,
            unencumbered_quantity: total_supply_quantity,
            reserved_quantity: Quantity::default(),
            borrowed_quantity: Quantity::default(),
            reservations: BTreeMap::new(),
            released_requests: BTreeMap::new(),
            committed_requests: BTreeMap::new(),
            release_records: BTreeMap::new(),
            contracts: BTreeMap::new(),
        })
    }

    /// 返回仅替换后续借券合同日费率的副本。
    ///
    /// 该操作保留池内预留、合同及合同已冻结的费率；调用方只应在旧错误默认费率快照迁移时使用。
    /// 旧档恢复阶段保留原费率以维持状态哈希，随后首次市场动作再由上层迁移到当前默认费率。
    pub fn with_daily_fee_rate(
        mut self,
        daily_fee_rate: RateBps,
    ) -> Result<Self, StockBorrowPoolError> {
        if daily_fee_rate.minor_units() < 0 {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::InvalidInput,
                "pool.dailyFeeRate",
            ));
        }
        self.daily_fee_rate = daily_fee_rate;
        Ok(self)
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回池身份。
    #[must_use]
    pub fn pool_id(&self) -> &str {
        &self.pool_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回池快照日费率。
    #[must_use]
    pub const fn daily_fee_rate(&self) -> RateBps {
        self.daily_fee_rate
    }

    /// 返回总可借供应。
    #[must_use]
    pub const fn total_supply_quantity(&self) -> Quantity {
        self.total_supply_quantity
    }

    /// 返回当前未占用供应。
    #[must_use]
    pub const fn unencumbered_quantity(&self) -> Quantity {
        self.unencumbered_quantity
    }

    /// 返回当前预留供应。
    #[must_use]
    pub const fn reserved_quantity(&self) -> Quantity {
        self.reserved_quantity
    }

    /// 返回当前已借出供应。
    #[must_use]
    pub const fn borrowed_quantity(&self) -> Quantity {
        self.borrowed_quantity
    }

    /// 返回借券合同。
    #[must_use]
    pub fn contract(&self, borrow_id: &str) -> Option<&StockBorrowContractV1> {
        self.contracts.get(borrow_id)
    }

    /// 按借券身份返回全部合同的只读迭代器。
    pub fn contracts(&self) -> impl Iterator<Item = &StockBorrowContractV1> {
        self.contracts.values()
    }

    /// 按公司目录股票主键和借券池映射重建池及全部合同，并复核供应恒等式。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
        borrow_pool_ids: &BTreeMap<String, String>,
    ) -> Result<Self, StockBorrowPoolError> {
        let pool_id = borrow_pool_ids.get(&self.pool_id).cloned().ok_or_else(|| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::InvalidIdentifier, "poolId")
        })?;
        let mut contracts = BTreeMap::new();
        for (borrow_id, contract) in &self.contracts {
            let mapped = contract
                .rekey_company_catalog(instrument_ids, borrow_pool_ids)
                .map_err(StockBorrowPoolError::from)?;
            if contracts.insert(borrow_id.clone(), mapped).is_some() {
                return Err(StockBorrowPoolError::new(
                    StockBorrowPoolErrorCode::ContractMismatch,
                    "rekey.contracts",
                ));
            }
        }
        let mapped = Self {
            schema_version: self.schema_version,
            pool_id,
            instrument_id: map_stock_instrument_id(&self.instrument_id, instrument_ids)?,
            daily_fee_rate: self.daily_fee_rate,
            total_supply_quantity: self.total_supply_quantity,
            unencumbered_quantity: self.unencumbered_quantity,
            reserved_quantity: self.reserved_quantity,
            borrowed_quantity: self.borrowed_quantity,
            reservations: self.reservations.clone(),
            released_requests: self.released_requests.clone(),
            committed_requests: self.committed_requests.clone(),
            release_records: self.release_records.clone(),
            contracts,
        };
        validate_pool_snapshot(&mapped)?;
        Ok(mapped)
    }

    /// 返回当前活动预留数量。
    #[must_use]
    pub fn reservation_count(&self) -> usize {
        self.reservations.len()
    }

    /// 返回已释放请求数量。
    #[must_use]
    pub fn released_request_count(&self) -> usize {
        self.released_requests.len()
    }

    /// 返回已承诺请求数量。
    #[must_use]
    pub fn committed_request_count(&self) -> usize {
        self.committed_requests.len()
    }

    /// 返回借券合同数量。
    #[must_use]
    pub fn contract_count(&self) -> usize {
        self.contracts.len()
    }

    /// 返回释放操作记录数量。
    #[must_use]
    pub fn release_record_count(&self) -> usize {
        self.release_records.len()
    }

    /// 判断请求是否已经进入已释放集合。
    #[must_use]
    pub fn has_released_request(&self, request_id: &str) -> bool {
        self.released_requests.contains_key(request_id)
    }

    /// 判断请求是否仍持有活动预留。
    #[must_use]
    pub fn has_active_reservation(&self, request_id: &str) -> bool {
        self.reservations.contains_key(request_id)
    }

    /// 返回活动预留数量。
    #[must_use]
    pub fn active_reservation_quantity(&self, request_id: &str) -> Option<Quantity> {
        self.reservations
            .get(request_id)
            .map(|value| value.quantity)
    }

    /// 返回活动预留身份。
    pub fn active_reservation_ids(&self) -> impl Iterator<Item = &String> {
        self.reservations.keys()
    }

    /// 为后续空头订单预留借券额度。
    pub fn reserve(
        &mut self,
        request_id: String,
        quantity: Quantity,
        reserved_tick: i64,
    ) -> Result<StockBorrowPoolReservationResultV1, StockBorrowPoolError> {
        let request_id = require_identifier(request_id, "requestId", 128)?;
        if quantity.units() <= 0 || reserved_tick < 0 {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::InvalidInput,
                "reserve",
            ));
        }
        if let Some(existing) = self.reservations.get(&request_id) {
            if existing.quantity == quantity && existing.reserved_tick == reserved_tick {
                return Ok(
                    self.reservation_result(StockBorrowPoolReservationStatusV1::Replayed, existing)
                );
            }
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::IdempotencyConflict,
                "requestId",
            ));
        }
        if self.committed_requests.contains_key(&request_id) {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::IdempotencyConflict,
                "requestId",
            ));
        }
        if let Some(released) = self.released_requests.get(&request_id) {
            if released.quantity == quantity && released.reserved_tick == reserved_tick {
                return Ok(self.reservation_result(
                    StockBorrowPoolReservationStatusV1::PreviouslyReleased,
                    released,
                ));
            }
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::IdempotencyConflict,
                "requestId",
            ));
        }
        if quantity.units() > self.unencumbered_quantity.units() {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::InsufficientSupply,
                "quantity",
            ));
        }
        let unencumbered =
            checked_quantity_sub(self.unencumbered_quantity, quantity, "pool.unencumbered")?;
        let reserved = checked_quantity_add(self.reserved_quantity, quantity, "pool.reserved")?;
        verify_supply_values(
            unencumbered,
            reserved,
            self.borrowed_quantity,
            self.total_supply_quantity,
        )?;
        let reservation = StockBorrowReservationV1 {
            request_id: request_id.clone(),
            quantity,
            reserved_tick,
        };
        self.unencumbered_quantity = unencumbered;
        self.reserved_quantity = reserved;
        self.reservations.insert(request_id, reservation.clone());
        Ok(self.reservation_result(StockBorrowPoolReservationStatusV1::Applied, &reservation))
    }

    /// 释放尚未承诺的预留；同一请求重复释放返回原结果。
    pub fn release(
        &mut self,
        release_id: String,
        request_id: String,
    ) -> Result<StockBorrowPoolReleaseResultV1, StockBorrowPoolError> {
        let release_id = require_identifier(release_id, "releaseId", 128)?;
        let request_id = require_identifier(request_id, "requestId", 128)?;
        if let Some(previous) = self.release_records.get(&release_id) {
            if previous.request_id != request_id {
                return Err(StockBorrowPoolError::new(
                    StockBorrowPoolErrorCode::IdempotencyConflict,
                    "releaseId",
                ));
            }
            let mut result = previous.result.clone();
            result.status = StockBorrowPoolReleaseStatusV1::Replayed;
            return Ok(result);
        }
        let reservation = self.reservations.get(&request_id).cloned().ok_or_else(|| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::ReservationNotFound, "requestId")
        })?;
        let unencumbered = checked_quantity_add(
            self.unencumbered_quantity,
            reservation.quantity,
            "pool.unencumbered",
        )?;
        let reserved = checked_quantity_sub(
            self.reserved_quantity,
            reservation.quantity,
            "pool.reserved",
        )?;
        verify_supply_values(
            unencumbered,
            reserved,
            self.borrowed_quantity,
            self.total_supply_quantity,
        )?;
        self.unencumbered_quantity = unencumbered;
        self.reserved_quantity = reserved;
        if let Some(reservation) = self.reservations.remove(&request_id) {
            self.released_requests
                .insert(request_id.clone(), reservation);
        }
        let result = StockBorrowPoolReleaseResultV1 {
            status: StockBorrowPoolReleaseStatusV1::Applied,
            request_id: request_id.clone(),
            released_quantity: reservation.quantity,
            unencumbered_quantity: unencumbered,
            reserved_quantity: reserved,
        };
        self.release_records.insert(
            release_id,
            StockBorrowReleaseRecordV1 {
                request_id,
                result: result.clone(),
            },
        );
        Ok(result)
    }

    /// 把预留额度提交为一份借券合同。
    #[allow(clippy::too_many_arguments)]
    pub fn commit(
        &mut self,
        request_id: String,
        borrow_id: String,
        account_id: String,
        opened_tick: i64,
        recall_eligible_tick: i64,
    ) -> Result<StockBorrowPoolCommitResultV1, StockBorrowPoolError> {
        let request_id = require_identifier(request_id, "requestId", 128)?;
        let borrow_id = require_identifier(borrow_id, "borrowId", 128)?;
        if let Some(committed) = self.committed_requests.get(&request_id) {
            if committed.borrow_id != borrow_id
                || committed.account_id != account_id
                || committed.opened_tick != opened_tick
                || committed.recall_eligible_tick != recall_eligible_tick
            {
                return Err(StockBorrowPoolError::new(
                    StockBorrowPoolErrorCode::IdempotencyConflict,
                    "requestId",
                ));
            }
            let contract = self.contracts.get(&borrow_id).cloned().ok_or_else(|| {
                StockBorrowPoolError::new(
                    StockBorrowPoolErrorCode::ContractMismatch,
                    "committedRequest.contract",
                )
            })?;
            if contract.original_quantity() != committed.quantity {
                return Err(StockBorrowPoolError::new(
                    StockBorrowPoolErrorCode::ContractMismatch,
                    "committedRequest.quantity",
                ));
            }
            return Ok(StockBorrowPoolCommitResultV1 {
                status: StockBorrowPoolCommitStatusV1::Replayed,
                contract,
                reserved_quantity: self.reserved_quantity,
                borrowed_quantity: self.borrowed_quantity,
            });
        }
        if self.contracts.contains_key(&borrow_id) {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::IdempotencyConflict,
                "borrowId",
            ));
        }
        let reservation = self.reservations.get(&request_id).cloned().ok_or_else(|| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::ReservationNotFound, "requestId")
        })?;
        if opened_tick < reservation.reserved_tick {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::InvalidInput,
                "openedTick",
            ));
        }
        let reserved = checked_quantity_sub(
            self.reserved_quantity,
            reservation.quantity,
            "pool.reserved",
        )?;
        let borrowed = checked_quantity_add(
            self.borrowed_quantity,
            reservation.quantity,
            "pool.borrowed",
        )?;
        verify_supply_values(
            self.unencumbered_quantity,
            reserved,
            borrowed,
            self.total_supply_quantity,
        )?;
        let contract = StockBorrowContractV1::new(
            borrow_id.clone(),
            account_id,
            self.instrument_id.clone(),
            self.pool_id.clone(),
            reservation.quantity,
            self.daily_fee_rate,
            opened_tick,
            recall_eligible_tick,
        )?;
        self.reserved_quantity = reserved;
        self.borrowed_quantity = borrowed;
        self.reservations.remove(&request_id);
        self.committed_requests.insert(
            request_id,
            StockBorrowCommittedRequestV1 {
                borrow_id: borrow_id.clone(),
                quantity: reservation.quantity,
                account_id: contract.account_id().to_owned(),
                opened_tick,
                recall_eligible_tick,
            },
        );
        self.contracts.insert(borrow_id, contract.clone());
        Ok(StockBorrowPoolCommitResultV1 {
            status: StockBorrowPoolCommitStatusV1::Applied,
            contract,
            reserved_quantity: reserved,
            borrowed_quantity: borrowed,
        })
    }

    /// 从既有预留中扣减一个切片并提交为独立借券合同。
    ///
    /// 同一 `borrowId` 重放返回原合同；剩余预留继续保留给后续切片。最后一片耗尽预留时，
    /// 原预留进入已释放集合，防止同一请求身份被重新预留。
    #[allow(clippy::too_many_arguments)]
    pub fn commit_reserved_slice(
        &mut self,
        source_request_id: String,
        borrow_id: String,
        account_id: String,
        quantity: Quantity,
        opened_tick: i64,
        recall_eligible_tick: i64,
    ) -> Result<StockBorrowPoolCommitResultV1, StockBorrowPoolError> {
        let source_request_id = require_identifier(source_request_id, "sourceRequestId", 128)?;
        let borrow_id = require_identifier(borrow_id, "borrowId", 128)?;
        if quantity.units() <= 0 || opened_tick < 0 || recall_eligible_tick < opened_tick {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::InvalidInput,
                "commitReservedSlice",
            ));
        }
        if let Some(committed) = self.committed_requests.get(&borrow_id) {
            let contract = self.contracts.get(&borrow_id).ok_or_else(|| {
                StockBorrowPoolError::new(
                    StockBorrowPoolErrorCode::ContractMismatch,
                    "committedSlice.contract",
                )
            })?;
            if committed.borrow_id != borrow_id
                || committed.quantity != quantity
                || committed.account_id != account_id
                || committed.opened_tick != opened_tick
                || committed.recall_eligible_tick != recall_eligible_tick
                || contract.original_quantity() != quantity
            {
                return Err(StockBorrowPoolError::new(
                    StockBorrowPoolErrorCode::IdempotencyConflict,
                    "borrowId",
                ));
            }
            return Ok(StockBorrowPoolCommitResultV1 {
                status: StockBorrowPoolCommitStatusV1::Replayed,
                contract: contract.clone(),
                reserved_quantity: self.reserved_quantity,
                borrowed_quantity: self.borrowed_quantity,
            });
        }
        if self.contracts.contains_key(&borrow_id) {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::IdempotencyConflict,
                "borrowId",
            ));
        }
        let original_reservation = self
            .reservations
            .get(&source_request_id)
            .cloned()
            .ok_or_else(|| {
                StockBorrowPoolError::new(
                    StockBorrowPoolErrorCode::ReservationNotFound,
                    "sourceRequestId",
                )
            })?;
        if opened_tick < original_reservation.reserved_tick
            || quantity.units() > original_reservation.quantity.units()
        {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::InvalidInput,
                "commitReservedSlice.quantityOrTick",
            ));
        }
        let remaining_reserved = checked_quantity_sub(
            original_reservation.quantity,
            quantity,
            "reservation.remaining",
        )?;
        let reserved = checked_quantity_sub(self.reserved_quantity, quantity, "pool.reserved")?;
        let borrowed = checked_quantity_add(self.borrowed_quantity, quantity, "pool.borrowed")?;
        verify_supply_values(
            self.unencumbered_quantity,
            reserved,
            borrowed,
            self.total_supply_quantity,
        )?;
        let contract = StockBorrowContractV1::new(
            borrow_id.clone(),
            account_id.clone(),
            self.instrument_id.clone(),
            self.pool_id.clone(),
            quantity,
            self.daily_fee_rate,
            opened_tick,
            recall_eligible_tick,
        )?;
        self.reserved_quantity = reserved;
        self.borrowed_quantity = borrowed;
        if remaining_reserved.units() == 0 {
            self.reservations.remove(&source_request_id);
            self.released_requests
                .entry(source_request_id.clone())
                .or_insert(original_reservation);
        } else {
            self.reservations.insert(
                source_request_id.clone(),
                StockBorrowReservationV1 {
                    request_id: source_request_id,
                    quantity: remaining_reserved,
                    reserved_tick: original_reservation.reserved_tick,
                },
            );
        }
        self.committed_requests.insert(
            borrow_id,
            StockBorrowCommittedRequestV1 {
                borrow_id: contract.borrow_id().to_owned(),
                quantity,
                account_id: contract.account_id().to_owned(),
                opened_tick,
                recall_eligible_tick,
            },
        );
        self.contracts
            .insert(contract.borrow_id().to_owned(), contract.clone());
        Ok(StockBorrowPoolCommitResultV1 {
            status: StockBorrowPoolCommitStatusV1::Applied,
            contract,
            reserved_quantity: reserved,
            borrowed_quantity: borrowed,
        })
    }

    /// 归还借出的数量并把实际新归还量放回未占用供应。
    pub fn close_borrowed(
        &mut self,
        borrow_id: String,
        close_id: String,
        quantity: Quantity,
        close_tick: i64,
    ) -> Result<StockBorrowCloseResultV1, StockBorrowPoolError> {
        let borrow_id = require_identifier(borrow_id, "borrowId", 128)?;
        let mut contract = self.contracts.get(&borrow_id).cloned().ok_or_else(|| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::ContractNotFound, "borrowId")
        })?;
        let result = contract.close_quantity(close_id, quantity, close_tick)?;
        if result.status() == crate::StockBorrowCloseStatusV1::Applied {
            let borrowed = checked_quantity_sub(
                self.borrowed_quantity,
                result.returned_quantity(),
                "pool.borrowed",
            )?;
            let unencumbered = checked_quantity_add(
                self.unencumbered_quantity,
                result.returned_quantity(),
                "pool.unencumbered",
            )?;
            verify_supply_values(
                unencumbered,
                self.reserved_quantity,
                borrowed,
                self.total_supply_quantity,
            )?;
            self.borrowed_quantity = borrowed;
            self.unencumbered_quantity = unencumbered;
        }
        self.contracts.insert(borrow_id, contract);
        Ok(result)
    }

    /// 代理合同日费计提。
    pub fn accrue_borrow_fee(
        &mut self,
        borrow_id: &str,
        game_day: u64,
        risk_mark: Price,
    ) -> Result<StockBorrowAccrualResultV1, StockBorrowPoolError> {
        let contract = self.contracts.get_mut(borrow_id).ok_or_else(|| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::ContractNotFound, "borrowId")
        })?;
        Ok(contract.accrue_daily_fee(game_day, risk_mark)?)
    }

    /// 代理合同召回。
    pub fn recall_borrow(
        &mut self,
        borrow_id: &str,
        recall_tick: i64,
        buy_in_window_ticks: i64,
    ) -> Result<StockBorrowRecallResultV1, StockBorrowPoolError> {
        let contract = self.contracts.get_mut(borrow_id).ok_or_else(|| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::ContractNotFound, "borrowId")
        })?;
        Ok(contract.recall(recall_tick, buy_in_window_ticks)?)
    }

    /// 以外部证据把召回合同推进到强制买券状态。
    pub fn require_buy_in(
        &mut self,
        borrow_id: &str,
        evidence_hash: String,
        tick: i64,
    ) -> Result<(), StockBorrowPoolError> {
        let contract = self.contracts.get_mut(borrow_id).ok_or_else(|| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::ContractNotFound, "borrowId")
        })?;
        Ok(contract.require_buy_in(evidence_hash, tick)?)
    }

    /// 返回指定合同的累计未结算借券费。
    pub fn accrued_borrow_fee(&self, borrow_id: &str) -> Option<Money> {
        self.contracts
            .get(borrow_id)
            .map(StockBorrowContractV1::total_accrued_fee)
    }

    /// 返回指定合同剩余借券数量。
    pub fn borrowed_quantity_for_contract(&self, borrow_id: &str) -> Option<Quantity> {
        self.contracts
            .get(borrow_id)
            .map(StockBorrowContractV1::remaining_quantity)
    }

    fn reservation_result(
        &self,
        status: StockBorrowPoolReservationStatusV1,
        reservation: &StockBorrowReservationV1,
    ) -> StockBorrowPoolReservationResultV1 {
        StockBorrowPoolReservationResultV1 {
            status,
            request_id: reservation.request_id.clone(),
            quantity: reservation.quantity,
            unencumbered_quantity: self.unencumbered_quantity,
            reserved_quantity: self.reserved_quantity,
        }
    }
}

/// 单标的借券池的严格 canonical snapshot。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StockBorrowPoolSnapshotV1 {
    canonical_json: String,
    state_hash: String,
    pool: StockBorrowPoolV1,
}

impl StockBorrowPoolSnapshotV1 {
    /// 从借券池创建快照并计算稳定状态哈希。
    pub fn new(pool: StockBorrowPoolV1) -> Result<Self, StockBorrowPoolError> {
        validate_pool_snapshot(&pool)?;
        let payload = pool_to_dto(&pool)?;
        let payload_json = serde_json::to_string(&payload).map_err(|_| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::InvalidInput, "snapshot")
        })?;
        let state_hash = pool_snapshot_hash(&payload_json)?;
        let document = PoolSnapshotDto {
            schema_version: STOCK_BORROW_POOL_SCHEMA_VERSION,
            pool: payload,
            state_hash: state_hash.clone(),
        };
        let canonical_json = serde_json::to_string(&document).map_err(|_| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::InvalidInput, "snapshot")
        })?;
        Ok(Self {
            canonical_json,
            state_hash,
            pool,
        })
    }

    /// 从严格 canonical JSON 恢复借券池。
    pub fn decode(source: &str) -> Result<Self, StockBorrowPoolError> {
        let document: PoolSnapshotDto = serde_json::from_str(source).map_err(|_| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::InvalidInput, "snapshot")
        })?;
        if document.schema_version != STOCK_BORROW_POOL_SCHEMA_VERSION {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::InvalidInput,
                "snapshot.schemaVersion",
            ));
        }
        let canonical_json = serde_json::to_string(&document).map_err(|_| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::InvalidInput, "snapshot")
        })?;
        if canonical_json != source {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::InvalidInput,
                "snapshot.canonicalJson",
            ));
        }
        let payload_json = serde_json::to_string(&document.pool).map_err(|_| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::InvalidInput, "snapshot")
        })?;
        let state_hash = pool_snapshot_hash(&payload_json)?;
        if state_hash != document.state_hash {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::ContractMismatch,
                "snapshot.stateHash",
            ));
        }
        let pool = pool_from_dto(document.pool)?;
        validate_pool_snapshot(&pool)?;
        Ok(Self {
            canonical_json,
            state_hash,
            pool,
        })
    }

    /// 返回恢复后的借券池。
    #[must_use]
    pub const fn pool(&self) -> &StockBorrowPoolV1 {
        &self.pool
    }

    /// 返回精确 canonical JSON。
    #[must_use]
    pub fn canonical_json(&self) -> &str {
        &self.canonical_json
    }

    /// 返回池状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 将借券池快照编码为版本化强类型二进制载荷。
    pub fn encode_binary(&self) -> Result<Vec<u8>, StockBorrowPoolError> {
        let document = StockBorrowPoolBinarySnapshotDto {
            schema_version: STOCK_BORROW_POOL_SCHEMA_VERSION,
            pool: pool_to_binary_dto(&self.pool)?,
            state_hash: self.state_hash.clone(),
        };
        encode_binary_snapshot(
            BinarySnapshotKind::StockBorrowPool,
            &document,
            64 * 1024 * 1024,
        )
        .map_err(|_| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::InvalidInput, "snapshot.binary")
        })
    }

    /// 从版本化强类型二进制载荷恢复借券池快照并复核供应恒等式与哈希。
    pub fn decode_binary(source: &[u8]) -> Result<Self, StockBorrowPoolError> {
        let document: StockBorrowPoolBinarySnapshotDto = decode_binary_snapshot(
            BinarySnapshotKind::StockBorrowPool,
            source,
            64 * 1024 * 1024,
        )
        .map_err(|_| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::InvalidInput, "snapshot.binary")
        })?;
        if document.schema_version != STOCK_BORROW_POOL_SCHEMA_VERSION {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::InvalidInput,
                "snapshot.schemaVersion",
            ));
        }
        let pool = pool_from_binary_dto(document.pool)?;
        let snapshot = Self::new(pool)?;
        if snapshot.state_hash != document.state_hash {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::ContractMismatch,
                "snapshot.stateHash",
            ));
        }
        Ok(snapshot)
    }
}

impl StockBorrowPoolV1 {
    /// 直接派生借券池快照载荷哈希，不构造完整持久化 JSON 或复制池对象。
    pub fn snapshot_state_hash(&self) -> Result<String, StockBorrowPoolError> {
        validate_pool_snapshot(self)?;
        let payload = pool_to_dto(self)?;
        let payload_json = serde_json::to_string(&payload).map_err(|_| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::InvalidInput, "snapshot")
        })?;
        pool_snapshot_hash(&payload_json)
    }
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct StockBorrowPoolBinarySnapshotDto {
    schema_version: u32,
    pool: StockBorrowPoolBinaryDto,
    state_hash: String,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct StockBorrowPoolBinaryDto {
    schema_version: u32,
    pool_id: String,
    instrument_id: String,
    daily_fee_rate_bps: i64,
    total_supply_units: i64,
    unencumbered_quantity_units: i64,
    reserved_quantity_units: i64,
    borrowed_quantity_units: i64,
    reservations: Vec<ReservationDto>,
    released_requests: Vec<ReservationDto>,
    committed_requests: Vec<CommittedRequestDto>,
    release_records: Vec<ReleaseRecordDto>,
    contract_snapshots: Vec<ContractSnapshotDto>,
}

fn pool_to_binary_dto(
    pool: &StockBorrowPoolV1,
) -> Result<StockBorrowPoolBinaryDto, StockBorrowPoolError> {
    Ok(StockBorrowPoolBinaryDto {
        schema_version: pool.schema_version,
        pool_id: pool.pool_id.clone(),
        instrument_id: pool.instrument_id.clone(),
        daily_fee_rate_bps: pool.daily_fee_rate.minor_units(),
        total_supply_units: pool.total_supply_quantity.units(),
        unencumbered_quantity_units: pool.unencumbered_quantity.units(),
        reserved_quantity_units: pool.reserved_quantity.units(),
        borrowed_quantity_units: pool.borrowed_quantity.units(),
        reservations: pool
            .reservations
            .values()
            .map(|reservation| ReservationDto {
                request_id: reservation.request_id.clone(),
                quantity_units: reservation.quantity.units(),
                reserved_tick: reservation.reserved_tick,
            })
            .collect(),
        released_requests: pool
            .released_requests
            .values()
            .map(|reservation| ReservationDto {
                request_id: reservation.request_id.clone(),
                quantity_units: reservation.quantity.units(),
                reserved_tick: reservation.reserved_tick,
            })
            .collect(),
        committed_requests: pool
            .committed_requests
            .iter()
            .map(|(request_id, request)| CommittedRequestDto {
                request_id: request_id.clone(),
                borrow_id: request.borrow_id.clone(),
                quantity_units: request.quantity.units(),
                account_id: request.account_id.clone(),
                opened_tick: request.opened_tick,
                recall_eligible_tick: request.recall_eligible_tick,
            })
            .collect(),
        release_records: pool
            .release_records
            .iter()
            .map(|(release_id, record)| ReleaseRecordDto {
                release_id: release_id.clone(),
                request_id: record.request_id.clone(),
                status: match record.result.status {
                    StockBorrowPoolReleaseStatusV1::Applied => "APPLIED",
                    StockBorrowPoolReleaseStatusV1::Replayed => "REPLAYED",
                }
                .to_owned(),
                released_quantity_units: record.result.released_quantity.units(),
                unencumbered_quantity_units: record.result.unencumbered_quantity.units(),
                reserved_quantity_units: record.result.reserved_quantity.units(),
            })
            .collect(),
        contract_snapshots: pool
            .contracts
            .values()
            .map(contract_snapshot_document)
            .collect::<Result<Vec<_>, _>>()?,
    })
}

fn pool_from_binary_dto(
    dto: StockBorrowPoolBinaryDto,
) -> Result<StockBorrowPoolV1, StockBorrowPoolError> {
    if dto.schema_version != STOCK_BORROW_POOL_SCHEMA_VERSION {
        return Err(StockBorrowPoolError::new(
            StockBorrowPoolErrorCode::InvalidInput,
            "snapshot.schemaVersion",
        ));
    }
    let total_supply_quantity = Quantity::from_units(dto.total_supply_units)?;
    let unencumbered_quantity = Quantity::from_units(dto.unencumbered_quantity_units)?;
    let reserved_quantity = Quantity::from_units(dto.reserved_quantity_units)?;
    let borrowed_quantity = Quantity::from_units(dto.borrowed_quantity_units)?;
    if total_supply_quantity.units() <= 0 || dto.daily_fee_rate_bps < 0 {
        return Err(StockBorrowPoolError::new(
            StockBorrowPoolErrorCode::InvalidInput,
            "snapshot.pool",
        ));
    }
    let mut reservations = BTreeMap::new();
    for value in dto.reservations {
        let reservation = reservation_from_dto(value)?;
        if reservations
            .insert(reservation.request_id.clone(), reservation)
            .is_some()
        {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::ContractMismatch,
                "snapshot.reservationId",
            ));
        }
    }
    let mut released_requests = BTreeMap::new();
    for value in dto.released_requests {
        let reservation = reservation_from_dto(value)?;
        if reservations.contains_key(&reservation.request_id)
            || released_requests
                .insert(reservation.request_id.clone(), reservation)
                .is_some()
        {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::ContractMismatch,
                "snapshot.releasedRequest",
            ));
        }
    }
    let mut committed_requests = BTreeMap::new();
    for value in dto.committed_requests {
        let request = StockBorrowCommittedRequestV1 {
            borrow_id: require_identifier(value.borrow_id, "borrowId", 128)?,
            quantity: Quantity::from_units(value.quantity_units)?,
            account_id: require_identifier(value.account_id, "accountId", 64)?,
            opened_tick: value.opened_tick,
            recall_eligible_tick: value.recall_eligible_tick,
        };
        if request.quantity.units() <= 0
            || request.opened_tick < 0
            || request.recall_eligible_tick < request.opened_tick
            || committed_requests
                .insert(value.request_id, request)
                .is_some()
        {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::ContractMismatch,
                "snapshot.committedRequest",
            ));
        }
    }
    let mut release_records = BTreeMap::new();
    for value in dto.release_records {
        let status = release_status(&value.status)?;
        let result = StockBorrowPoolReleaseResultV1 {
            status,
            request_id: value.request_id.clone(),
            released_quantity: Quantity::from_units(value.released_quantity_units)?,
            unencumbered_quantity: Quantity::from_units(value.unencumbered_quantity_units)?,
            reserved_quantity: Quantity::from_units(value.reserved_quantity_units)?,
        };
        if !released_requests.contains_key(&value.request_id)
            || release_records
                .insert(
                    value.release_id,
                    StockBorrowReleaseRecordV1 {
                        request_id: value.request_id,
                        result,
                    },
                )
                .is_some()
        {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::ContractMismatch,
                "snapshot.releaseRecord",
            ));
        }
    }
    let mut contracts = BTreeMap::new();
    for source in dto.contract_snapshots {
        let contract = contract_from_snapshot_document(source)?;
        if contract.lender_pool_id() != dto.pool_id
            || contract.instrument_id() != dto.instrument_id
            || contracts
                .insert(contract.borrow_id().to_owned(), contract)
                .is_some()
        {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::ContractMismatch,
                "snapshot.contract",
            ));
        }
    }
    let pool = StockBorrowPoolV1 {
        schema_version: dto.schema_version,
        pool_id: require_identifier(dto.pool_id, "poolId", 128)?,
        instrument_id: require_identifier(dto.instrument_id, "instrumentId", 128)?,
        daily_fee_rate: RateBps::from_minor_units(dto.daily_fee_rate_bps)?,
        total_supply_quantity,
        unencumbered_quantity,
        reserved_quantity,
        borrowed_quantity,
        reservations,
        released_requests,
        committed_requests,
        release_records,
        contracts,
    };
    validate_pool_snapshot(&pool)?;
    Ok(pool)
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct PoolSnapshotDto {
    schema_version: u32,
    pool: PoolDto,
    state_hash: String,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct PoolDto {
    schema_version: u32,
    pool_id: String,
    instrument_id: String,
    daily_fee_rate_bps: i64,
    total_supply_units: i64,
    unencumbered_quantity_units: i64,
    reserved_quantity_units: i64,
    borrowed_quantity_units: i64,
    reservations: Vec<ReservationDto>,
    released_requests: Vec<ReservationDto>,
    committed_requests: Vec<CommittedRequestDto>,
    release_records: Vec<ReleaseRecordDto>,
    contract_snapshots: Vec<String>,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct ReservationDto {
    request_id: String,
    quantity_units: i64,
    reserved_tick: i64,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct CommittedRequestDto {
    request_id: String,
    borrow_id: String,
    quantity_units: i64,
    account_id: String,
    opened_tick: i64,
    recall_eligible_tick: i64,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct ReleaseRecordDto {
    release_id: String,
    request_id: String,
    status: String,
    released_quantity_units: i64,
    unencumbered_quantity_units: i64,
    reserved_quantity_units: i64,
}

fn pool_to_dto(pool: &StockBorrowPoolV1) -> Result<PoolDto, StockBorrowPoolError> {
    let mut contract_snapshots = Vec::with_capacity(pool.contracts.len());
    for contract in pool.contracts.values() {
        contract_snapshots.push(
            StockBorrowContractSnapshotV1::new(contract.clone())?
                .canonical_json()
                .to_owned(),
        );
    }
    Ok(PoolDto {
        schema_version: pool.schema_version,
        pool_id: pool.pool_id.clone(),
        instrument_id: pool.instrument_id.clone(),
        daily_fee_rate_bps: pool.daily_fee_rate.minor_units(),
        total_supply_units: pool.total_supply_quantity.units(),
        unencumbered_quantity_units: pool.unencumbered_quantity.units(),
        reserved_quantity_units: pool.reserved_quantity.units(),
        borrowed_quantity_units: pool.borrowed_quantity.units(),
        reservations: pool
            .reservations
            .values()
            .map(|reservation| ReservationDto {
                request_id: reservation.request_id.clone(),
                quantity_units: reservation.quantity.units(),
                reserved_tick: reservation.reserved_tick,
            })
            .collect(),
        released_requests: pool
            .released_requests
            .values()
            .map(|reservation| ReservationDto {
                request_id: reservation.request_id.clone(),
                quantity_units: reservation.quantity.units(),
                reserved_tick: reservation.reserved_tick,
            })
            .collect(),
        committed_requests: pool
            .committed_requests
            .iter()
            .map(|(request_id, request)| CommittedRequestDto {
                request_id: request_id.clone(),
                borrow_id: request.borrow_id.clone(),
                quantity_units: request.quantity.units(),
                account_id: request.account_id.clone(),
                opened_tick: request.opened_tick,
                recall_eligible_tick: request.recall_eligible_tick,
            })
            .collect(),
        release_records: pool
            .release_records
            .iter()
            .map(|(release_id, record)| ReleaseRecordDto {
                release_id: release_id.clone(),
                request_id: record.request_id.clone(),
                status: match record.result.status {
                    StockBorrowPoolReleaseStatusV1::Applied => "APPLIED",
                    StockBorrowPoolReleaseStatusV1::Replayed => "REPLAYED",
                }
                .to_owned(),
                released_quantity_units: record.result.released_quantity.units(),
                unencumbered_quantity_units: record.result.unencumbered_quantity.units(),
                reserved_quantity_units: record.result.reserved_quantity.units(),
            })
            .collect(),
        contract_snapshots,
    })
}

fn pool_from_dto(dto: PoolDto) -> Result<StockBorrowPoolV1, StockBorrowPoolError> {
    if dto.schema_version != STOCK_BORROW_POOL_SCHEMA_VERSION {
        return Err(StockBorrowPoolError::new(
            StockBorrowPoolErrorCode::InvalidInput,
            "snapshot.schemaVersion",
        ));
    }
    let total_supply_quantity = Quantity::from_units(dto.total_supply_units)?;
    let unencumbered_quantity = Quantity::from_units(dto.unencumbered_quantity_units)?;
    let reserved_quantity = Quantity::from_units(dto.reserved_quantity_units)?;
    let borrowed_quantity = Quantity::from_units(dto.borrowed_quantity_units)?;
    if total_supply_quantity.units() <= 0 || dto.daily_fee_rate_bps < 0 {
        return Err(StockBorrowPoolError::new(
            StockBorrowPoolErrorCode::InvalidInput,
            "snapshot.pool",
        ));
    }
    let mut reservations = BTreeMap::new();
    for value in dto.reservations {
        let reservation = reservation_from_dto(value)?;
        if reservations
            .insert(reservation.request_id.clone(), reservation)
            .is_some()
        {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::ContractMismatch,
                "snapshot.reservationId",
            ));
        }
    }
    let mut released_requests = BTreeMap::new();
    for value in dto.released_requests {
        let reservation = reservation_from_dto(value)?;
        if reservations.contains_key(&reservation.request_id)
            || released_requests
                .insert(reservation.request_id.clone(), reservation)
                .is_some()
        {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::ContractMismatch,
                "snapshot.releasedRequest",
            ));
        }
    }
    let mut committed_requests = BTreeMap::new();
    for value in dto.committed_requests {
        let request = StockBorrowCommittedRequestV1 {
            borrow_id: require_identifier(value.borrow_id, "borrowId", 128)?,
            quantity: Quantity::from_units(value.quantity_units)?,
            account_id: require_identifier(value.account_id, "accountId", 64)?,
            opened_tick: value.opened_tick,
            recall_eligible_tick: value.recall_eligible_tick,
        };
        if request.quantity.units() <= 0
            || request.opened_tick < 0
            || request.recall_eligible_tick < request.opened_tick
            || committed_requests
                .insert(value.request_id, request)
                .is_some()
        {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::ContractMismatch,
                "snapshot.committedRequest",
            ));
        }
    }
    let mut release_records = BTreeMap::new();
    for value in dto.release_records {
        let status = release_status(&value.status)?;
        let result = StockBorrowPoolReleaseResultV1 {
            status,
            request_id: value.request_id.clone(),
            released_quantity: Quantity::from_units(value.released_quantity_units)?,
            unencumbered_quantity: Quantity::from_units(value.unencumbered_quantity_units)?,
            reserved_quantity: Quantity::from_units(value.reserved_quantity_units)?,
        };
        if !released_requests.contains_key(&value.request_id)
            || release_records
                .insert(
                    value.release_id,
                    StockBorrowReleaseRecordV1 {
                        request_id: value.request_id,
                        result,
                    },
                )
                .is_some()
        {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::ContractMismatch,
                "snapshot.releaseRecord",
            ));
        }
    }
    let mut contracts = BTreeMap::new();
    for source in dto.contract_snapshots {
        let snapshot = StockBorrowContractSnapshotV1::decode(&source)?;
        let contract = snapshot.contract().clone();
        if contract.lender_pool_id() != dto.pool_id
            || contract.instrument_id() != dto.instrument_id
            || contracts
                .insert(contract.borrow_id().to_owned(), contract)
                .is_some()
        {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::ContractMismatch,
                "snapshot.contract",
            ));
        }
    }
    let pool = StockBorrowPoolV1 {
        schema_version: dto.schema_version,
        pool_id: require_identifier(dto.pool_id, "poolId", 128)?,
        instrument_id: require_identifier(dto.instrument_id, "instrumentId", 128)?,
        daily_fee_rate: RateBps::from_minor_units(dto.daily_fee_rate_bps)?,
        total_supply_quantity,
        unencumbered_quantity,
        reserved_quantity,
        borrowed_quantity,
        reservations,
        released_requests,
        committed_requests,
        release_records,
        contracts,
    };
    validate_pool_snapshot(&pool)?;
    Ok(pool)
}

fn reservation_from_dto(
    value: ReservationDto,
) -> Result<StockBorrowReservationV1, StockBorrowPoolError> {
    let quantity = Quantity::from_units(value.quantity_units)?;
    if quantity.units() <= 0 || value.reserved_tick < 0 {
        return Err(StockBorrowPoolError::new(
            StockBorrowPoolErrorCode::InvalidInput,
            "snapshot.reservation",
        ));
    }
    Ok(StockBorrowReservationV1 {
        request_id: require_identifier(value.request_id, "requestId", 128)?,
        quantity,
        reserved_tick: value.reserved_tick,
    })
}

fn release_status(value: &str) -> Result<StockBorrowPoolReleaseStatusV1, StockBorrowPoolError> {
    match value {
        "APPLIED" => Ok(StockBorrowPoolReleaseStatusV1::Applied),
        "REPLAYED" => Ok(StockBorrowPoolReleaseStatusV1::Replayed),
        _ => Err(StockBorrowPoolError::new(
            StockBorrowPoolErrorCode::InvalidInput,
            "snapshot.releaseStatus",
        )),
    }
}

fn validate_pool_snapshot(pool: &StockBorrowPoolV1) -> Result<(), StockBorrowPoolError> {
    if pool.schema_version != STOCK_BORROW_POOL_SCHEMA_VERSION
        || pool.daily_fee_rate.minor_units() < 0
        || pool.total_supply_quantity.units() <= 0
    {
        return Err(StockBorrowPoolError::new(
            StockBorrowPoolErrorCode::ContractMismatch,
            "snapshot.pool",
        ));
    }
    verify_supply_values(
        pool.unencumbered_quantity,
        pool.reserved_quantity,
        pool.borrowed_quantity,
        pool.total_supply_quantity,
    )?;
    let reserved = pool
        .reservations
        .values()
        .try_fold(Quantity::default(), |sum, reservation| {
            checked_quantity_add(sum, reservation.quantity, "snapshot.reserved")
        })?;
    let borrowed = pool
        .contracts
        .values()
        .try_fold(Quantity::default(), |sum, contract| {
            checked_quantity_add(sum, contract.remaining_quantity(), "snapshot.borrowed")
        })?;
    if reserved != pool.reserved_quantity || borrowed != pool.borrowed_quantity {
        return Err(StockBorrowPoolError::new(
            StockBorrowPoolErrorCode::ContractMismatch,
            "snapshot.supplyClosure",
        ));
    }
    for (request_id, request) in &pool.committed_requests {
        let contract = pool.contracts.get(&request.borrow_id).ok_or_else(|| {
            StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::ContractMismatch,
                "snapshot.committedContract",
            )
        })?;
        if request.quantity != contract.original_quantity()
            || request.account_id != contract.account_id()
            || request.opened_tick != contract.opened_tick()
            || request.recall_eligible_tick != contract.recall_eligible_tick()
            || request_id.is_empty()
        {
            return Err(StockBorrowPoolError::new(
                StockBorrowPoolErrorCode::ContractMismatch,
                "snapshot.committedRequest",
            ));
        }
    }
    Ok(())
}

fn pool_snapshot_hash(payload_json: &str) -> Result<String, StockBorrowPoolError> {
    let mut writer =
        CanonicalWriter::new(STOCK_BORROW_POOL_SNAPSHOT_HASH_DOMAIN).map_err(|_| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::ContractMismatch, "snapshot")
        })?;
    writer
        .text("pool")
        .and_then(|()| writer.text(payload_json))
        .map_err(|_| {
            StockBorrowPoolError::new(StockBorrowPoolErrorCode::ContractMismatch, "snapshot")
        })?;
    Ok(writer.finish_hex())
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct StockBorrowReleaseRecordV1 {
    request_id: String,
    result: StockBorrowPoolReleaseResultV1,
}

fn verify_supply_values(
    unencumbered: Quantity,
    reserved: Quantity,
    borrowed: Quantity,
    total: Quantity,
) -> Result<(), StockBorrowPoolError> {
    let allocated = [unencumbered, reserved, borrowed]
        .into_iter()
        .try_fold(Quantity::default(), |sum, value| {
            checked_quantity_add(sum, value, "pool.supply")
        })?;
    if allocated != total {
        return Err(StockBorrowPoolError::new(
            StockBorrowPoolErrorCode::ContractMismatch,
            "pool.supplyInvariant",
        ));
    }
    Ok(())
}

fn checked_quantity_add(
    left: Quantity,
    right: Quantity,
    field: &'static str,
) -> Result<Quantity, StockBorrowPoolError> {
    let units = left
        .units()
        .checked_add(right.units())
        .ok_or_else(|| StockBorrowPoolError::overflow(field))?;
    Quantity::from_units(units).map_err(|_| StockBorrowPoolError::overflow(field))
}

fn checked_quantity_sub(
    left: Quantity,
    right: Quantity,
    field: &'static str,
) -> Result<Quantity, StockBorrowPoolError> {
    let units = left
        .units()
        .checked_sub(right.units())
        .ok_or_else(|| StockBorrowPoolError::overflow(field))?;
    Quantity::from_units(units).map_err(|_| StockBorrowPoolError::overflow(field))
}

fn require_identifier(
    value: String,
    field: &'static str,
    maximum_length: usize,
) -> Result<String, StockBorrowPoolError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(StockBorrowPoolError::new(
            StockBorrowPoolErrorCode::InvalidIdentifier,
            field,
        ));
    }
    Ok(value)
}

fn map_stock_instrument_id(
    legacy: &str,
    instrument_ids: &BTreeMap<String, String>,
) -> Result<String, StockBorrowPoolError> {
    if !legacy.starts_with("equity:") && !legacy.starts_with("eq.") {
        return Ok(legacy.to_owned());
    }
    instrument_ids.get(legacy).cloned().ok_or_else(|| {
        StockBorrowPoolError::new(StockBorrowPoolErrorCode::InvalidIdentifier, "instrumentId")
    })
}
