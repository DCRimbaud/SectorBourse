//! 高级订单的统一调度适配层。
//!
//! 调度器本身不持有订单或预占；所有状态都写入现有 `InMemoryOrderOwner` 和 orders
//! v3 快照。唯一持久增量是按账户/标的保存的观测游标、日切回执和最后 tick 回执。

use crate::error::error;
use crate::text::{
    map_stock_instrument_id, require_identifier, require_non_negative_i64, require_positive_i64,
    require_sha256,
};
use crate::{
    AdvancedOrderExpiryCommandV1, AdvancedOrderMarketCommandV1, InMemoryOrderOwner,
    MarketObservationV1, OcoPairResultV1, OrderCancelCommandV1, OrderCommandStatus, OrderError,
    OrderErrorCode, OrderReasonCode, OrderResultV1, OrderStatus, OrderSubmissionCommandV1, OrderV2,
    ReservationState, ReservationV1,
};
use std::collections::BTreeMap;
use sxb_canonical::{CanonicalError, CanonicalWriter};
use sxb_types::GenerationId;

const OBSERVATION_HASH_DOMAIN: &str = "SXB_ADVANCED_SCHEDULED_OBSERVATION_V1";
const TICK_HASH_DOMAIN: &str = "SXB_ADVANCED_SCHEDULER_TICK_V1";
const BOUNDARY_HASH_DOMAIN: &str = "SXB_ADVANCED_SCHEDULER_BOUNDARY_V1";

/// 一个按全局观测序列提交的账户/标的观测。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ScheduledMarketObservationV1 {
    account_id: String,
    instrument_id: String,
    sequence: u64,
    day_id: u64,
    tick: u64,
    observation: MarketObservationV1,
    input_hash: String,
}

impl ScheduledMarketObservationV1 {
    /// 创建一条已校验观测。
    pub fn new(
        account_id: String,
        instrument_id: String,
        sequence: u64,
        day_id: u64,
        tick: u64,
        observation: MarketObservationV1,
    ) -> Result<Self, OrderError> {
        let account_id = require_identifier(account_id, "accountId", 64)?;
        let instrument_id = require_identifier(instrument_id, "instrumentId", 128)?;
        let sequence = require_positive_i64(sequence, "observationSequence")?;
        let day_id = require_non_negative_i64(day_id, "dayId")?;
        let tick = require_non_negative_i64(tick, "tick")?;
        let input_hash = observation_hash(
            &account_id,
            &instrument_id,
            sequence,
            day_id,
            tick,
            &observation,
        )?;
        Ok(Self {
            account_id,
            instrument_id,
            sequence,
            day_id,
            tick,
            observation,
            input_hash,
        })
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

    /// 返回全局观测序列。
    #[must_use]
    pub const fn sequence(&self) -> u64 {
        self.sequence
    }

    /// 返回游戏日身份。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回游戏日内的 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回不可变市场观测。
    #[must_use]
    pub const fn observation(&self) -> &MarketObservationV1 {
        &self.observation
    }

    /// 返回本条观测的规范输入哈希。
    #[must_use]
    pub fn input_hash(&self) -> &str {
        &self.input_hash
    }

    /// 返回观测游戏时刻。
    #[must_use]
    pub const fn moment(&self) -> u64 {
        self.observation.moment()
    }
}

/// 一个 tick 内的有序观测批次。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedSchedulerTickCommandV1 {
    generation_id: GenerationId,
    idempotency_key: String,
    observations: Vec<ScheduledMarketObservationV1>,
    input_hash: String,
}

impl AdvancedSchedulerTickCommandV1 {
    /// 创建有序观测批次。
    pub fn new(
        generation_id: GenerationId,
        idempotency_key: String,
        observations: Vec<ScheduledMarketObservationV1>,
    ) -> Result<Self, OrderError> {
        if observations.is_empty() {
            return Err(error(
                OrderErrorCode::InvalidCommand,
                "调度 tick 至少需要一条市场观测",
            ));
        }
        let mut previous_sequence = 0;
        let mut previous_moment = 0;
        let mut previous_calendar_moment = 0;
        for observation in &observations {
            if observation.sequence() <= previous_sequence {
                return Err(error(
                    OrderErrorCode::InvalidCommand,
                    "调度 tick 内观测序列必须严格递增",
                ));
            }
            if observation.moment() < previous_moment {
                return Err(error(
                    OrderErrorCode::TimeRegression,
                    "调度 tick 内游戏时间发生回退",
                ));
            }
            if observation.observation().calendar_moment() < previous_calendar_moment {
                return Err(error(
                    OrderErrorCode::TimeRegression,
                    "调度 tick 内外部日历时间发生回退",
                ));
            }
            previous_sequence = observation.sequence();
            previous_moment = observation.moment();
            previous_calendar_moment = observation.observation().calendar_moment();
        }
        let input_hash = tick_hash(generation_id, &observations)?;
        Ok(Self {
            generation_id,
            idempotency_key: require_identifier(idempotency_key, "idempotencyKey", 256)?,
            observations,
            input_hash,
        })
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回 tick 幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回有序观测。
    #[must_use]
    pub fn observations(&self) -> &[ScheduledMarketObservationV1] {
        &self.observations
    }

    /// 返回 tick 输入哈希。
    #[must_use]
    pub fn input_hash(&self) -> &str {
        &self.input_hash
    }
}

/// 一个交易日边界的 GTD 扫描命令。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedSchedulerDayBoundaryCommandV1 {
    account_id: String,
    generation_id: GenerationId,
    day_id: u64,
    moment: u64,
    idempotency_key: String,
    input_hash: String,
}

impl AdvancedSchedulerDayBoundaryCommandV1 {
    /// 创建日切到期扫描命令。
    pub fn new(
        account_id: String,
        generation_id: GenerationId,
        day_id: u64,
        moment: u64,
        idempotency_key: String,
    ) -> Result<Self, OrderError> {
        let account_id = require_identifier(account_id, "accountId", 64)?;
        let day_id = require_non_negative_i64(day_id, "dayId")?;
        let moment = require_non_negative_i64(moment, "moment")?;
        let idempotency_key = require_identifier(idempotency_key, "idempotencyKey", 256)?;
        let input_hash = boundary_hash(generation_id, &account_id, day_id, moment)?;
        Ok(Self {
            account_id,
            generation_id,
            day_id,
            moment,
            idempotency_key,
            input_hash,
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

    /// 返回新交易日。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回边界游戏时刻。
    #[must_use]
    pub const fn moment(&self) -> u64 {
        self.moment
    }

    /// 返回边界幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回边界输入哈希。
    #[must_use]
    pub fn input_hash(&self) -> &str {
        &self.input_hash
    }
}

/// 单账户/标的调度游标。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedSchedulerStreamCursorV1 {
    account_id: String,
    instrument_id: String,
    last_sequence: u64,
    last_day_id: u64,
    last_tick: u64,
    last_moment: u64,
    last_observation_hash: String,
}

impl AdvancedSchedulerStreamCursorV1 {
    /// 创建一条已校验流游标。
    pub fn new(
        account_id: String,
        instrument_id: String,
        last_sequence: u64,
        last_day_id: u64,
        last_tick: u64,
        last_moment: u64,
        last_observation_hash: String,
    ) -> Result<Self, OrderError> {
        Ok(Self {
            account_id: require_identifier(account_id, "accountId", 64)?,
            instrument_id: require_identifier(instrument_id, "instrumentId", 128)?,
            last_sequence: require_positive_i64(last_sequence, "lastSequence")?,
            last_day_id: require_non_negative_i64(last_day_id, "lastDayId")?,
            last_tick: require_non_negative_i64(last_tick, "lastTick")?,
            last_moment: require_non_negative_i64(last_moment, "lastMoment")?,
            last_observation_hash: require_sha256(last_observation_hash, "lastObservationHash")?,
        })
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

    /// 返回最近观测序列。
    #[must_use]
    pub const fn last_sequence(&self) -> u64 {
        self.last_sequence
    }

    /// 返回最近游戏日。
    #[must_use]
    pub const fn last_day_id(&self) -> u64 {
        self.last_day_id
    }

    /// 返回最近 tick。
    #[must_use]
    pub const fn last_tick(&self) -> u64 {
        self.last_tick
    }

    /// 返回最近游戏时刻。
    #[must_use]
    pub const fn last_moment(&self) -> u64 {
        self.last_moment
    }

    /// 返回最近观测哈希。
    #[must_use]
    pub fn last_observation_hash(&self) -> &str {
        &self.last_observation_hash
    }

    /// 按公司目录股票主键映射重建调度流游标，保留历史观测哈希作为不可变证据。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, OrderError> {
        Self::new(
            self.account_id.clone(),
            map_stock_instrument_id(&self.instrument_id, instrument_ids)?,
            self.last_sequence,
            self.last_day_id,
            self.last_tick,
            self.last_moment,
            self.last_observation_hash.clone(),
        )
    }
}

/// 单账户最后处理的交易日边界。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedSchedulerBoundaryCursorV1 {
    account_id: String,
    last_day_id: u64,
    last_moment: u64,
    idempotency_key: String,
    input_hash: String,
}

impl AdvancedSchedulerBoundaryCursorV1 {
    /// 创建一条已校验日切游标。
    pub fn new(
        account_id: String,
        last_day_id: u64,
        last_moment: u64,
        idempotency_key: String,
        input_hash: String,
    ) -> Result<Self, OrderError> {
        Ok(Self {
            account_id: require_identifier(account_id, "accountId", 64)?,
            last_day_id: require_non_negative_i64(last_day_id, "lastDayId")?,
            last_moment: require_non_negative_i64(last_moment, "lastMoment")?,
            idempotency_key: require_identifier(idempotency_key, "idempotencyKey", 256)?,
            input_hash: require_sha256(input_hash, "inputHash")?,
        })
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回最近日切日。
    #[must_use]
    pub const fn last_day_id(&self) -> u64 {
        self.last_day_id
    }

    /// 返回最近日切时刻。
    #[must_use]
    pub const fn last_moment(&self) -> u64 {
        self.last_moment
    }

    /// 返回日切幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回日切输入哈希。
    #[must_use]
    pub fn input_hash(&self) -> &str {
        &self.input_hash
    }
}

/// 最近一次已处理 tick 的回执。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedSchedulerTickReceiptV1 {
    idempotency_key: String,
    input_hash: String,
    last_sequence: u64,
    last_moment: u64,
}

impl AdvancedSchedulerTickReceiptV1 {
    /// 创建 tick 回执。
    pub fn new(
        idempotency_key: String,
        input_hash: String,
        last_sequence: u64,
        last_moment: u64,
    ) -> Result<Self, OrderError> {
        Ok(Self {
            idempotency_key: require_identifier(idempotency_key, "idempotencyKey", 256)?,
            input_hash: require_sha256(input_hash, "inputHash")?,
            last_sequence: require_positive_i64(last_sequence, "lastSequence")?,
            last_moment: require_non_negative_i64(last_moment, "lastMoment")?,
        })
    }

    /// 返回幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回输入哈希。
    #[must_use]
    pub fn input_hash(&self) -> &str {
        &self.input_hash
    }

    /// 返回最后序列。
    #[must_use]
    pub const fn last_sequence(&self) -> u64 {
        self.last_sequence
    }

    /// 返回最后时刻。
    #[must_use]
    pub const fn last_moment(&self) -> u64 {
        self.last_moment
    }
}

/// 可随订单快照恢复的调度游标。
#[derive(Clone, Debug, Eq, PartialEq, Default)]
pub struct AdvancedSchedulerStateV1 {
    last_observation_sequence: u64,
    last_observation_moment: u64,
    last_observation_hash: Option<String>,
    streams: Vec<AdvancedSchedulerStreamCursorV1>,
    boundaries: Vec<AdvancedSchedulerBoundaryCursorV1>,
    last_tick: Option<AdvancedSchedulerTickReceiptV1>,
}

impl AdvancedSchedulerStateV1 {
    /// 创建并校验完整调度游标。
    pub fn new(
        last_observation_sequence: u64,
        last_observation_moment: u64,
        last_observation_hash: Option<String>,
        mut streams: Vec<AdvancedSchedulerStreamCursorV1>,
        mut boundaries: Vec<AdvancedSchedulerBoundaryCursorV1>,
        last_tick: Option<AdvancedSchedulerTickReceiptV1>,
    ) -> Result<Self, OrderError> {
        let last_observation_sequence =
            require_non_negative_i64(last_observation_sequence, "lastObservationSequence")?;
        let last_observation_moment =
            require_non_negative_i64(last_observation_moment, "lastObservationMoment")?;
        let last_observation_hash = last_observation_hash
            .map(|value| require_sha256(value, "lastObservationHash"))
            .transpose()?;
        if (last_observation_sequence == 0) != last_observation_hash.is_none() {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "调度序列与最后观测哈希必须同时存在或同时为空",
            ));
        }
        streams.sort_by(|left, right| {
            left.account_id
                .cmp(&right.account_id)
                .then_with(|| left.instrument_id.cmp(&right.instrument_id))
        });
        boundaries.sort_by(|left, right| left.account_id.cmp(&right.account_id));
        validate_unique_streams(&streams)?;
        validate_unique_boundaries(&boundaries)?;
        if streams.iter().any(|stream| {
            stream.last_sequence > last_observation_sequence
                || stream.last_moment > last_observation_moment
        }) {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "流游标超过全局调度高水位",
            ));
        }
        if let Some(tick) = last_tick.as_ref() {
            if tick.last_sequence > last_observation_sequence
                || tick.last_moment > last_observation_moment
            {
                return Err(error(
                    OrderErrorCode::InvalidOrderShape,
                    "tick 回执超过全局调度高水位",
                ));
            }
        }
        Ok(Self {
            last_observation_sequence,
            last_observation_moment,
            last_observation_hash,
            streams,
            boundaries,
            last_tick,
        })
    }

    /// 返回最后处理的全局观测序列。
    #[must_use]
    pub const fn last_observation_sequence(&self) -> u64 {
        self.last_observation_sequence
    }

    /// 返回最后处理的游戏时刻。
    #[must_use]
    pub const fn last_observation_moment(&self) -> u64 {
        self.last_observation_moment
    }

    /// 返回最后处理的观测哈希。
    #[must_use]
    pub fn last_observation_hash(&self) -> Option<&str> {
        self.last_observation_hash.as_deref()
    }

    /// 返回按账户和标的排序的流游标。
    #[must_use]
    pub fn streams(&self) -> &[AdvancedSchedulerStreamCursorV1] {
        &self.streams
    }

    /// 返回按账户排序的日切游标。
    #[must_use]
    pub fn boundaries(&self) -> &[AdvancedSchedulerBoundaryCursorV1] {
        &self.boundaries
    }

    /// 返回最近 tick 回执。
    #[must_use]
    pub const fn last_tick(&self) -> Option<&AdvancedSchedulerTickReceiptV1> {
        self.last_tick.as_ref()
    }

    /// 按公司目录股票主键映射重建调度状态，保留不可变观测/回执哈希。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, OrderError> {
        let mut streams = Vec::with_capacity(self.streams.len());
        for stream in &self.streams {
            streams.push(stream.rekey_company_catalog(instrument_ids)?);
        }
        Self::new(
            self.last_observation_sequence,
            self.last_observation_moment,
            self.last_observation_hash.clone(),
            streams,
            self.boundaries.clone(),
            self.last_tick.clone(),
        )
    }

    fn stream(
        &self,
        account_id: &str,
        instrument_id: &str,
    ) -> Option<&AdvancedSchedulerStreamCursorV1> {
        self.streams
            .iter()
            .find(|stream| stream.account_id == account_id && stream.instrument_id == instrument_id)
    }

    fn boundary(&self, account_id: &str) -> Option<&AdvancedSchedulerBoundaryCursorV1> {
        self.boundaries
            .iter()
            .find(|boundary| boundary.account_id == account_id)
    }

    fn put_stream(&mut self, cursor: AdvancedSchedulerStreamCursorV1) -> Result<(), OrderError> {
        self.streams.retain(|stream| {
            stream.account_id != cursor.account_id || stream.instrument_id != cursor.instrument_id
        });
        self.streams.push(cursor);
        self.streams.sort_by(|left, right| {
            left.account_id
                .cmp(&right.account_id)
                .then_with(|| left.instrument_id.cmp(&right.instrument_id))
        });
        validate_unique_streams(&self.streams)
    }

    fn put_boundary(
        &mut self,
        cursor: AdvancedSchedulerBoundaryCursorV1,
    ) -> Result<(), OrderError> {
        self.boundaries
            .retain(|boundary| boundary.account_id != cursor.account_id);
        self.boundaries.push(cursor);
        self.boundaries
            .sort_by(|left, right| left.account_id.cmp(&right.account_id));
        validate_unique_boundaries(&self.boundaries)
    }
}

/// 预占释放证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ReservationReleaseEvidenceV1 {
    reservation_id: String,
    account_id: String,
    order_id: String,
    previous_version: u64,
    released_version: u64,
    reason_code: Option<OrderReasonCode>,
}

impl ReservationReleaseEvidenceV1 {
    /// 返回预占身份。
    #[must_use]
    pub fn reservation_id(&self) -> &str {
        &self.reservation_id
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

    /// 返回释放前版本。
    #[must_use]
    pub const fn previous_version(&self) -> u64 {
        self.previous_version
    }

    /// 返回释放后版本。
    #[must_use]
    pub const fn released_version(&self) -> u64 {
        self.released_version
    }

    /// 返回关联原因。
    #[must_use]
    pub const fn reason_code(&self) -> Option<OrderReasonCode> {
        self.reason_code
    }
}

/// 单个观测的调度结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedSchedulerObservationResultV1 {
    sequence: u64,
    account_id: String,
    instrument_id: String,
    status: OrderCommandStatus,
    order_results: Vec<OrderResultV1>,
}

impl AdvancedSchedulerObservationResultV1 {
    /// 返回观测序列。
    #[must_use]
    pub const fn sequence(&self) -> u64 {
        self.sequence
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

    /// 返回观测级状态。
    #[must_use]
    pub const fn status(&self) -> OrderCommandStatus {
        self.status
    }

    /// 返回逐订单结果。
    #[must_use]
    pub fn order_results(&self) -> &[OrderResultV1] {
        &self.order_results
    }
}

/// 一个调度 tick 的原子输入结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedSchedulerTickResultV1 {
    status: OrderCommandStatus,
    observations: Vec<AdvancedSchedulerObservationResultV1>,
    expired_orders: Vec<OrderV2>,
    released_reservations: Vec<ReservationReleaseEvidenceV1>,
    reason_code: Option<OrderReasonCode>,
}

impl AdvancedSchedulerTickResultV1 {
    /// 返回 tick 状态。
    #[must_use]
    pub const fn status(&self) -> OrderCommandStatus {
        self.status
    }

    /// 返回逐观测结果。
    #[must_use]
    pub fn observations(&self) -> &[AdvancedSchedulerObservationResultV1] {
        &self.observations
    }

    /// 返回本 tick 过期的 GTD 订单。
    #[must_use]
    pub fn expired_orders(&self) -> &[OrderV2] {
        &self.expired_orders
    }

    /// 返回本 tick 释放的预占证据。
    #[must_use]
    pub fn released_reservations(&self) -> &[ReservationReleaseEvidenceV1] {
        &self.released_reservations
    }

    /// 返回拒绝原因。
    #[must_use]
    pub const fn reason_code(&self) -> Option<OrderReasonCode> {
        self.reason_code
    }
}

/// 日切扫描结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedSchedulerDayBoundaryResultV1 {
    status: OrderCommandStatus,
    day_id: u64,
    expired_orders: Vec<OrderV2>,
    released_reservations: Vec<ReservationReleaseEvidenceV1>,
    reason_code: Option<OrderReasonCode>,
}

impl AdvancedSchedulerDayBoundaryResultV1 {
    /// 返回日切状态。
    #[must_use]
    pub const fn status(&self) -> OrderCommandStatus {
        self.status
    }

    /// 返回处理后的游戏日。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回到期订单。
    #[must_use]
    pub fn expired_orders(&self) -> &[OrderV2] {
        &self.expired_orders
    }

    /// 返回预占释放证据。
    #[must_use]
    pub fn released_reservations(&self) -> &[ReservationReleaseEvidenceV1] {
        &self.released_reservations
    }

    /// 返回拒绝原因。
    #[must_use]
    pub const fn reason_code(&self) -> Option<OrderReasonCode> {
        self.reason_code
    }
}

/// OCO 原子提交调度结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedSchedulerOcoPairResultV1 {
    status: OrderCommandStatus,
    pair: OcoPairResultV1,
    released_reservations: Vec<ReservationReleaseEvidenceV1>,
}

/// 调度器撤单结果及本次预占释放证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedSchedulerCancellationResultV1 {
    result: OrderResultV1,
    released_reservations: Vec<ReservationReleaseEvidenceV1>,
}

impl AdvancedSchedulerCancellationResultV1 {
    /// 返回底层撤单结果。
    #[must_use]
    pub const fn result(&self) -> &OrderResultV1 {
        &self.result
    }

    /// 返回本次撤销释放的预占。
    #[must_use]
    pub fn released_reservations(&self) -> &[ReservationReleaseEvidenceV1] {
        &self.released_reservations
    }
}

impl AdvancedSchedulerOcoPairResultV1 {
    /// 返回提交状态。
    #[must_use]
    pub const fn status(&self) -> OrderCommandStatus {
        self.status
    }

    /// 返回底层原子双订单结果。
    #[must_use]
    pub const fn pair(&self) -> &OcoPairResultV1 {
        &self.pair
    }

    /// 返回释放证据；普通首次提交应为空，拒绝也不得产生部分释放。
    #[must_use]
    pub fn released_reservations(&self) -> &[ReservationReleaseEvidenceV1] {
        &self.released_reservations
    }

    /// 返回原子拒绝原因。
    #[must_use]
    pub const fn reason_code(&self) -> Option<OrderReasonCode> {
        self.pair.reason_code()
    }
}

/// 无状态高级订单调度 facade。
#[derive(Clone, Copy, Debug, Default)]
pub struct AdvancedOrderSchedulerV1;

impl AdvancedOrderSchedulerV1 {
    /// 创建调度 facade。
    #[must_use]
    pub const fn new() -> Self {
        Self
    }

    /// 通过唯一原子双腿入口提交 OCO。
    pub fn submit_oco_pair(
        &self,
        owner: &mut InMemoryOrderOwner,
        left: (&OrderSubmissionCommandV1, &ReservationV1),
        right: (&OrderSubmissionCommandV1, &ReservationV1),
        current_generation: GenerationId,
        maximum_active_orders: u64,
    ) -> Result<AdvancedSchedulerOcoPairResultV1, OrderError> {
        let before = owner.capture_snapshot();
        let mut candidate = owner.clone();
        let pair =
            candidate.submit_oco_pair(left, right, current_generation, maximum_active_orders)?;
        let released = released_reservations(&before, &candidate);
        let result = AdvancedSchedulerOcoPairResultV1 {
            status: pair.status(),
            pair,
            released_reservations: released,
        };
        if result.status() != OrderCommandStatus::Rejected {
            *owner = candidate;
        }
        Ok(result)
    }

    /// 通过现有 owner 撤销入口执行订单撤销，并返回预占释放证据。
    pub fn cancel_order(
        &self,
        owner: &mut InMemoryOrderOwner,
        command: &OrderCancelCommandV1,
    ) -> Result<AdvancedSchedulerCancellationResultV1, OrderError> {
        let before = owner.capture_snapshot();
        let mut candidate = owner.clone();
        let order_result = candidate.cancel(command)?;
        let released = released_reservations(&before, &candidate);
        let result = AdvancedSchedulerCancellationResultV1 {
            result: order_result,
            released_reservations: released,
        };
        if !matches!(
            result.result().status(),
            OrderCommandStatus::Rejected | OrderCommandStatus::Replayed
        ) {
            *owner = candidate;
        }
        Ok(result)
    }

    /// 按全局序列处理一个 tick 的市场观测。
    pub fn process_tick(
        &self,
        owner: &mut InMemoryOrderOwner,
        command: &AdvancedSchedulerTickCommandV1,
    ) -> Result<AdvancedSchedulerTickResultV1, OrderError> {
        let mut candidate = owner.clone();
        let result = self.process_tick_candidate(&mut candidate, command)?;
        if result.status() == OrderCommandStatus::Accepted {
            *owner = candidate;
        }
        Ok(result)
    }

    fn process_tick_candidate(
        &self,
        owner: &mut InMemoryOrderOwner,
        command: &AdvancedSchedulerTickCommandV1,
    ) -> Result<AdvancedSchedulerTickResultV1, OrderError> {
        let current_state = owner
            .snapshot()
            .advanced_scheduler_state()
            .cloned()
            .unwrap_or_default();
        if let Some(receipt) = current_state.last_tick() {
            if receipt.idempotency_key() == command.idempotency_key() {
                if receipt.input_hash() == command.input_hash() {
                    return Ok(replayed_tick_result(
                        command
                            .observations()
                            .last()
                            .map_or(0, |value| value.sequence()),
                    ));
                }
                return Ok(rejected_tick_result(
                    OrderReasonCode::IdempotencyConflict,
                    command
                        .observations()
                        .last()
                        .map_or(0, |value| value.sequence()),
                ));
            }
        }
        if let Some(reason) = validate_tick_against_owner(owner, command, &current_state) {
            return Ok(rejected_tick_result(
                reason,
                command
                    .observations()
                    .last()
                    .map_or(0, |value| value.sequence()),
            ));
        }

        let mut state = current_state;
        let mut observations = Vec::with_capacity(command.observations().len());
        let mut expired_orders = Vec::new();
        let mut released = Vec::new();
        for scheduled in command.observations() {
            let duplicate_last = scheduled.sequence() == state.last_observation_sequence()
                && state.last_observation_hash() == Some(scheduled.input_hash());
            if duplicate_last {
                observations.push(AdvancedSchedulerObservationResultV1 {
                    sequence: scheduled.sequence(),
                    account_id: scheduled.account_id().to_owned(),
                    instrument_id: scheduled.instrument_id().to_owned(),
                    status: OrderCommandStatus::Replayed,
                    order_results: Vec::new(),
                });
                continue;
            }

            let before = owner.capture_snapshot();
            let expiry = owner.expire_due_advanced_orders(&AdvancedOrderExpiryCommandV1::new(
                scheduled.account_id().to_owned(),
                command.generation_id(),
                scheduled.observation().calendar_moment(),
                format!("scheduler-expiry-{}", scheduled.sequence()),
                0,
            )?)?;
            if expiry.status() == OrderCommandStatus::Rejected {
                return Ok(rejected_tick_result(
                    expiry
                        .reason_code()
                        .unwrap_or(OrderReasonCode::InvalidCommand),
                    scheduled.sequence(),
                ));
            }
            expired_orders.extend_from_slice(expiry.expired_orders());
            released.extend(released_reservations(&before, owner));

            let mut order_results = Vec::new();
            let mut targets = owner
                .snapshot()
                .orders()
                .iter()
                .filter(|order| {
                    order.account_id() == scheduled.account_id()
                        && order.instrument_id() == scheduled.instrument_id()
                        && order.status() == OrderStatus::PendingTrigger
                        && (order.advanced_terms().is_some()
                            || order.order_type() == crate::OrderType::BasicStop)
                })
                .cloned()
                .collect::<Vec<_>>();
            targets.sort_by(|left, right| {
                left.created_moment()
                    .cmp(&right.created_moment())
                    .then_with(|| left.sequence_no().cmp(&right.sequence_no()))
                    .then_with(|| left.order_id().cmp(right.order_id()))
            });
            for order in targets {
                let before = owner.capture_snapshot();
                let result = owner.observe_advanced_market(&AdvancedOrderMarketCommandV1::new(
                    scheduled.account_id().to_owned(),
                    order.order_id().to_owned(),
                    order.version(),
                    command.generation_id(),
                    scheduled.observation().clone(),
                    format!("scheduler-{}", scheduled.sequence()),
                    0,
                )?)?;
                if result.status() == OrderCommandStatus::Rejected {
                    return Ok(rejected_tick_result(
                        result
                            .reason_code()
                            .unwrap_or(OrderReasonCode::InvalidCommand),
                        scheduled.sequence(),
                    ));
                }
                released.extend(released_reservations(&before, owner));
                order_results.push(result);
            }
            observations.push(AdvancedSchedulerObservationResultV1 {
                sequence: scheduled.sequence(),
                account_id: scheduled.account_id().to_owned(),
                instrument_id: scheduled.instrument_id().to_owned(),
                status: if order_results.is_empty() {
                    OrderCommandStatus::Replayed
                } else {
                    OrderCommandStatus::Updated
                },
                order_results,
            });
            state.put_stream(AdvancedSchedulerStreamCursorV1::new(
                scheduled.account_id().to_owned(),
                scheduled.instrument_id().to_owned(),
                scheduled.sequence(),
                scheduled.day_id(),
                scheduled.tick(),
                scheduled.moment(),
                scheduled.input_hash().to_owned(),
            )?)?;
            state.last_observation_sequence = scheduled.sequence();
            state.last_observation_moment = scheduled.moment();
            state.last_observation_hash = Some(scheduled.input_hash().to_owned());
        }
        let last = command
            .observations()
            .last()
            .ok_or_else(|| error(OrderErrorCode::InvalidCommand, "调度 tick 观测为空"))?;
        state.last_tick = Some(AdvancedSchedulerTickReceiptV1::new(
            command.idempotency_key().to_owned(),
            command.input_hash().to_owned(),
            last.sequence(),
            last.moment(),
        )?);
        owner.replace_advanced_scheduler_state(Some(state))?;
        Ok(AdvancedSchedulerTickResultV1 {
            status: OrderCommandStatus::Accepted,
            observations,
            expired_orders,
            released_reservations: released,
            reason_code: None,
        })
    }

    /// 在交易日边界执行一次可幂等重放的 GTD 扫描。
    pub fn process_day_boundary(
        &self,
        owner: &mut InMemoryOrderOwner,
        command: &AdvancedSchedulerDayBoundaryCommandV1,
    ) -> Result<AdvancedSchedulerDayBoundaryResultV1, OrderError> {
        let mut candidate = owner.clone();
        let result = self.process_day_boundary_candidate(&mut candidate, command)?;
        if matches!(
            result.status(),
            OrderCommandStatus::Accepted | OrderCommandStatus::Expired
        ) {
            *owner = candidate;
        }
        Ok(result)
    }

    fn process_day_boundary_candidate(
        &self,
        owner: &mut InMemoryOrderOwner,
        command: &AdvancedSchedulerDayBoundaryCommandV1,
    ) -> Result<AdvancedSchedulerDayBoundaryResultV1, OrderError> {
        let mut state = owner
            .snapshot()
            .advanced_scheduler_state()
            .cloned()
            .unwrap_or_default();
        if let Some(previous) = state.boundary(command.account_id()) {
            if previous.last_day_id() == command.day_id()
                && previous.idempotency_key() == command.idempotency_key()
            {
                if previous.input_hash() == command.input_hash() {
                    return Ok(replayed_boundary_result(command.day_id()));
                }
                return Ok(rejected_boundary_result(
                    command.day_id(),
                    OrderReasonCode::IdempotencyConflict,
                ));
            }
            if command.day_id() < previous.last_day_id() {
                return Ok(rejected_boundary_result(
                    command.day_id(),
                    OrderReasonCode::TimeRegression,
                ));
            }
            if command.day_id() == previous.last_day_id() {
                return Ok(rejected_boundary_result(
                    command.day_id(),
                    OrderReasonCode::DayBoundaryConflict,
                ));
            }
        }
        if !owner.has_account(command.account_id()) {
            return Ok(rejected_boundary_result(
                command.day_id(),
                OrderReasonCode::OrderNotFound,
            ));
        }
        if owner
            .snapshot()
            .orders()
            .iter()
            .filter(|order| order.account_id() == command.account_id())
            .any(|order| order.generation_id() != command.generation_id())
        {
            return Ok(rejected_boundary_result(
                command.day_id(),
                OrderReasonCode::StaleVersion,
            ));
        }
        let before = owner.capture_snapshot();
        let expiry = owner.expire_due_advanced_orders(&AdvancedOrderExpiryCommandV1::new(
            command.account_id().to_owned(),
            command.generation_id(),
            command.moment(),
            command.idempotency_key().to_owned(),
            0,
        )?)?;
        if expiry.status() == OrderCommandStatus::Rejected {
            return Ok(rejected_boundary_result(
                command.day_id(),
                expiry
                    .reason_code()
                    .unwrap_or(OrderReasonCode::InvalidCommand),
            ));
        }
        state.put_boundary(AdvancedSchedulerBoundaryCursorV1::new(
            command.account_id().to_owned(),
            command.day_id(),
            command.moment(),
            command.idempotency_key().to_owned(),
            command.input_hash().to_owned(),
        )?)?;
        owner.replace_advanced_scheduler_state(Some(state))?;
        Ok(AdvancedSchedulerDayBoundaryResultV1 {
            status: if expiry.expired_orders().is_empty() {
                OrderCommandStatus::Accepted
            } else {
                OrderCommandStatus::Expired
            },
            day_id: command.day_id(),
            expired_orders: expiry.expired_orders().to_vec(),
            released_reservations: released_reservations(&before, owner),
            reason_code: None,
        })
    }
}

fn validate_tick_against_owner(
    owner: &InMemoryOrderOwner,
    command: &AdvancedSchedulerTickCommandV1,
    state: &AdvancedSchedulerStateV1,
) -> Option<OrderReasonCode> {
    let mut previous_sequence = state.last_observation_sequence();
    let mut previous_moment = state.last_observation_moment();
    let mut projected_streams = std::collections::BTreeMap::new();
    let calendar_high_water = owner.snapshot().advanced_clock_moment();
    for observation in command.observations() {
        if observation.sequence() < previous_sequence {
            return Some(OrderReasonCode::ObservationRegression);
        }
        if observation.sequence() == previous_sequence
            && state.last_observation_hash() != Some(observation.input_hash())
        {
            return Some(OrderReasonCode::ObservationConflict);
        }
        if observation.sequence() > previous_sequence {
            previous_sequence = observation.sequence();
        }
        if observation.moment() < previous_moment {
            return Some(OrderReasonCode::TimeRegression);
        }
        if observation.observation().calendar_moment() < calendar_high_water {
            return Some(OrderReasonCode::TimeRegression);
        }
        previous_moment = observation.moment();
        let stream_key = format!(
            "{}\0{}",
            observation.account_id(),
            observation.instrument_id()
        );
        let projected = projected_streams.get(&stream_key).copied();
        let stream = state.stream(observation.account_id(), observation.instrument_id());
        let has_orders = owner.snapshot().orders().iter().any(|order| {
            order.account_id() == observation.account_id()
                && order.instrument_id() == observation.instrument_id()
                && (order.advanced_terms().is_some()
                    || (order.order_type() == crate::OrderType::BasicStop
                        && order.status() == OrderStatus::PendingTrigger))
        });
        if stream.is_none() && !has_orders {
            return Some(OrderReasonCode::SchedulerStreamMismatch);
        }
        if let Some((last_day_id, last_tick, last_moment, last_sequence, last_hash)) = projected {
            if observation.sequence() < last_sequence {
                return Some(OrderReasonCode::ObservationRegression);
            }
            if observation.sequence() == last_sequence && last_hash != observation.input_hash() {
                return Some(OrderReasonCode::ObservationConflict);
            }
            if observation.day_id() < last_day_id {
                return Some(OrderReasonCode::TimeRegression);
            }
            if observation.day_id() == last_day_id && observation.tick() < last_tick {
                return Some(OrderReasonCode::TimeRegression);
            }
            let duplicate =
                observation.sequence() == last_sequence && last_hash == observation.input_hash();
            if !duplicate && observation.moment() <= last_moment {
                return Some(OrderReasonCode::ObservationRegression);
            }
        } else if let Some(stream) = stream {
            if observation.day_id() < stream.last_day_id() {
                return Some(OrderReasonCode::TimeRegression);
            }
            if observation.day_id() == stream.last_day_id()
                && observation.tick() < stream.last_tick()
            {
                return Some(OrderReasonCode::TimeRegression);
            }
            let duplicate_last = observation.sequence() == state.last_observation_sequence()
                && state.last_observation_hash() == Some(observation.input_hash());
            if !duplicate_last && observation.moment() <= stream.last_moment() {
                return Some(OrderReasonCode::ObservationRegression);
            }
        }
        projected_streams.insert(
            stream_key,
            (
                observation.day_id(),
                observation.tick(),
                observation.moment(),
                observation.sequence(),
                observation.input_hash(),
            ),
        );
        if owner
            .snapshot()
            .orders()
            .iter()
            .filter(|order| order.account_id() == observation.account_id())
            .any(|order| order.generation_id() != command.generation_id())
        {
            return Some(OrderReasonCode::StaleVersion);
        }
    }
    None
}

fn released_reservations(
    before: &crate::RuntimeCashOrderSnapshotV1,
    owner: &InMemoryOrderOwner,
) -> Vec<ReservationReleaseEvidenceV1> {
    let previous = before
        .reservations()
        .iter()
        .map(|reservation| (reservation.reservation_id(), reservation))
        .collect::<std::collections::BTreeMap<_, _>>();
    owner
        .snapshot()
        .reservations()
        .iter()
        .filter_map(|current| {
            if current.state() != ReservationState::Released {
                return None;
            }
            let old = previous.get(current.reservation_id())?;
            if old.state() == ReservationState::Released {
                return None;
            }
            let order = owner.order(current.account_id(), current.order_id())?;
            Some(ReservationReleaseEvidenceV1 {
                reservation_id: current.reservation_id().to_owned(),
                account_id: current.account_id().to_owned(),
                order_id: current.order_id().to_owned(),
                previous_version: old.reservation_version(),
                released_version: current.reservation_version(),
                reason_code: order.reason_code(),
            })
        })
        .collect()
}

fn replayed_tick_result(_last_sequence: u64) -> AdvancedSchedulerTickResultV1 {
    AdvancedSchedulerTickResultV1 {
        status: OrderCommandStatus::Replayed,
        observations: Vec::new(),
        expired_orders: Vec::new(),
        released_reservations: Vec::new(),
        reason_code: None,
    }
}

fn rejected_tick_result(
    reason: OrderReasonCode,
    _last_sequence: u64,
) -> AdvancedSchedulerTickResultV1 {
    AdvancedSchedulerTickResultV1 {
        status: OrderCommandStatus::Rejected,
        observations: Vec::new(),
        expired_orders: Vec::new(),
        released_reservations: Vec::new(),
        reason_code: Some(reason),
    }
}

fn replayed_boundary_result(day_id: u64) -> AdvancedSchedulerDayBoundaryResultV1 {
    AdvancedSchedulerDayBoundaryResultV1 {
        status: OrderCommandStatus::Replayed,
        day_id,
        expired_orders: Vec::new(),
        released_reservations: Vec::new(),
        reason_code: None,
    }
}

fn rejected_boundary_result(
    day_id: u64,
    reason: OrderReasonCode,
) -> AdvancedSchedulerDayBoundaryResultV1 {
    AdvancedSchedulerDayBoundaryResultV1 {
        status: OrderCommandStatus::Rejected,
        day_id,
        expired_orders: Vec::new(),
        released_reservations: Vec::new(),
        reason_code: Some(reason),
    }
}

fn validate_unique_streams(streams: &[AdvancedSchedulerStreamCursorV1]) -> Result<(), OrderError> {
    for pair in streams.windows(2) {
        if pair[0].account_id == pair[1].account_id
            && pair[0].instrument_id == pair[1].instrument_id
        {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "调度器存在重复账户/标的游标",
            ));
        }
    }
    Ok(())
}

fn validate_unique_boundaries(
    boundaries: &[AdvancedSchedulerBoundaryCursorV1],
) -> Result<(), OrderError> {
    for pair in boundaries.windows(2) {
        if pair[0].account_id == pair[1].account_id {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "调度器存在重复账户日切游标",
            ));
        }
    }
    Ok(())
}

fn observation_hash(
    account_id: &str,
    instrument_id: &str,
    sequence: u64,
    day_id: u64,
    tick: u64,
    observation: &MarketObservationV1,
) -> Result<String, OrderError> {
    let mut writer = writer(OBSERVATION_HASH_DOMAIN)?;
    text(&mut writer, account_id)?;
    text(&mut writer, instrument_id)?;
    number(&mut writer, sequence)?;
    number(&mut writer, day_id)?;
    number(&mut writer, tick)?;
    number(&mut writer, observation.moment())?;
    number(&mut writer, observation.calendar_moment())?;
    number(&mut writer, observation.bid().raw())?;
    number(&mut writer, observation.ask().raw())?;
    number(&mut writer, observation.high().raw())?;
    number(&mut writer, observation.low().raw())?;
    text(&mut writer, observation.snapshot_hash())?;
    Ok(writer.finish_hex())
}

fn tick_hash(
    generation_id: GenerationId,
    observations: &[ScheduledMarketObservationV1],
) -> Result<String, OrderError> {
    let mut writer = writer(TICK_HASH_DOMAIN)?;
    text(&mut writer, &generation_id.to_string())?;
    number(&mut writer, observations.len())?;
    for observation in observations {
        text(&mut writer, observation.input_hash())?;
    }
    Ok(writer.finish_hex())
}

fn boundary_hash(
    generation_id: GenerationId,
    account_id: &str,
    day_id: u64,
    moment: u64,
) -> Result<String, OrderError> {
    let mut writer = writer(BOUNDARY_HASH_DOMAIN)?;
    text(&mut writer, &generation_id.to_string())?;
    text(&mut writer, account_id)?;
    number(&mut writer, day_id)?;
    number(&mut writer, moment)?;
    Ok(writer.finish_hex())
}

fn writer(domain: &str) -> Result<CanonicalWriter, OrderError> {
    CanonicalWriter::new(domain).map_err(canonical_error)
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), OrderError> {
    writer.text(value).map_err(canonical_error)
}

fn number<T: ToString>(writer: &mut CanonicalWriter, value: T) -> Result<(), OrderError> {
    text(writer, &value.to_string())
}

fn canonical_error(value: CanonicalError) -> OrderError {
    error(
        OrderErrorCode::InvalidOrderShape,
        &format!("scheduler canonical encoding failed: {value}"),
    )
}
