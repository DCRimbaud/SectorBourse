//! 已提交市场状态持有的图表价格历史。
//!
//! 历史样本完整保存在市场所有者中并进入状态哈希；单次读取上限只约束分页返回量，
//! 不裁剪持久化数据。保存或恢复、关闭后重开以及跨年推进都必须保持同一历史视图。
//! 路径激活的新交易日样本携带真实 session open/high/low；旧日样本保持只读原区间。

use crate::market_activity_projection::project_market_activity_tick_units_v1;
use crate::market_wave_dynamics::{derive_session_range_v1, MAX_HISTORY_CLOSES};
use crate::{
    ApplicationError, ApplicationErrorCode, LiveMarketViewV1, LiveRuntimeError,
    LiveRuntimeErrorCode,
};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::sync::Arc;
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind, CanonicalWriter,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};
use sxb_types::Price;

/// 单次价格历史读取允许返回的最大样本数；不是持久化历史容量。
pub const MAX_PRICE_HISTORY_READ_SAMPLES: usize = 5_000;

const PRICE_HISTORY_HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_MARKET_PRICE_HISTORY_V1";
const PRICE_HISTORY_CHAIN_HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_MARKET_PRICE_HISTORY_CHAIN_V1";
const PRICE_HISTORY_CODEC_VERSION: u32 = 1;
const MAX_INSTRUMENT_IDENTIFIER_LENGTH: usize = 128;
const EMPTY_CHAIN_HASH: &str = "0000000000000000000000000000000000000000000000000000000000000000";
const PRICE_HISTORY_CHUNK_SAMPLES: usize = 64;

pub(crate) fn empty_chain_hash() -> &'static str {
    EMPTY_CHAIN_HASH
}

/// 一条用于图表与前序洁净价读取的已提交收盘前价格样本。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct LiveMarketPriceSampleV1 {
    day_id: u64,
    tick: u64,
    price_raw: i64,
    market_activity_volume_units: u64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    session_high_raw: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    session_low_raw: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    session_open_raw: Option<i64>,
}

impl LiveMarketPriceSampleV1 {
    /// 创建并校验一条图表价格样本。
    pub fn new(
        day_id: u64,
        tick: u64,
        price: Price,
        market_activity_volume_units: u64,
    ) -> Result<Self, ApplicationError> {
        if day_id > i64::MAX as u64
            || tick > i64::MAX as u64
            || market_activity_volume_units > i64::MAX as u64
        {
            return Err(codec_error(
                "price sample day, tick, or activity exceeds signed 64-bit range",
            ));
        }
        Ok(Self {
            day_id,
            tick,
            price_raw: price.raw(),
            market_activity_volume_units,
            session_high_raw: None,
            session_low_raw: None,
            session_open_raw: None,
        })
    }

    /// 创建带模型日线高/低点的图表价格样本。
    ///
    /// 高/低点只扩展现有样本的区间证据；必须覆盖样本价且位于规范价格范围内。
    pub fn new_with_session_range(
        day_id: u64,
        tick: u64,
        price: Price,
        market_activity_volume_units: u64,
        session_high_raw: i64,
        session_low_raw: i64,
    ) -> Result<Self, ApplicationError> {
        let mut sample = Self::new(day_id, tick, price, market_activity_volume_units)?;
        if session_high_raw < price.raw()
            || session_low_raw > price.raw()
            || session_low_raw < 1
            || session_high_raw > sxb_types::MAX_PRICE_RAW
        {
            return Err(codec_error(
                "price sample session range must contain the sample price",
            ));
        }
        sample.session_high_raw = Some(session_high_raw);
        sample.session_low_raw = Some(session_low_raw);
        Ok(sample)
    }

    /// 创建带真实 session open/high/low 的路径日样本。
    ///
    /// 三个区间字段必须同时提供，且 open 与样本价都必须落在同一高低区间内。
    pub fn new_with_session_ohlc(
        day_id: u64,
        tick: u64,
        price: Price,
        market_activity_volume_units: u64,
        session_open_raw: i64,
        session_high_raw: i64,
        session_low_raw: i64,
    ) -> Result<Self, ApplicationError> {
        let mut sample = Self::new(day_id, tick, price, market_activity_volume_units)?;
        if session_high_raw < price.raw()
            || session_low_raw > price.raw()
            || session_low_raw > session_open_raw
            || session_open_raw > session_high_raw
            || session_low_raw < 1
            || session_high_raw > sxb_types::MAX_PRICE_RAW
        {
            return Err(codec_error(
                "price sample session OHLC must contain the sample price",
            ));
        }
        sample.session_open_raw = Some(session_open_raw);
        sample.session_high_raw = Some(session_high_raw);
        sample.session_low_raw = Some(session_low_raw);
        Ok(sample)
    }

    /// 返回市场日。
    #[must_use]
    pub const fn day_id(self) -> u64 {
        self.day_id
    }

    /// 返回日内刻度。
    #[must_use]
    pub const fn tick(self) -> u64 {
        self.tick
    }

    /// 返回已提交洁净价原始值。
    #[must_use]
    pub const fn price_raw(self) -> i64 {
        self.price_raw
    }

    /// 返回模型图表活动量。
    #[must_use]
    pub const fn market_activity_volume_units(self) -> u64 {
        self.market_activity_volume_units
    }

    /// 返回模型日线高点 raw；`None` 表示旧样本或尚无区间证据。
    #[must_use]
    pub const fn session_high_raw(self) -> Option<i64> {
        self.session_high_raw
    }

    /// 返回模型日线低点 raw；`None` 表示旧样本或尚无区间证据。
    #[must_use]
    pub const fn session_low_raw(self) -> Option<i64> {
        self.session_low_raw
    }

    /// 返回真实 session open raw；旧样本或尚未接入路径时为 `None`。
    #[must_use]
    pub const fn session_open_raw(self) -> Option<i64> {
        self.session_open_raw
    }

    fn has_same_market_payload(self, other: Self) -> bool {
        self.day_id == other.day_id
            && self.tick == other.tick
            && self.price_raw == other.price_raw
            && self.market_activity_volume_units == other.market_activity_volume_units
    }

    fn key(self) -> (u64, u64) {
        (self.day_id, self.tick)
    }
}

/// 随市场所有者持久化的完整已提交价格历史。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveMarketPriceHistoryV1 {
    instruments: BTreeMap<String, Arc<InstrumentPriceHistory>>,
    state_hash: String,
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
struct PriceHistoryChunk {
    samples: Vec<LiveMarketPriceSampleV1>,
    chain_hashes: Vec<String>,
}

// 已完成块用不可变链从新到旧连接，尾部块最多 64 条；克隆历史时只复制链指针和尾部常量大小，
// 避免市场每日提交为全部历史分配新 Vec。
#[derive(Clone, Debug, Eq, PartialEq)]
struct PriceHistoryChunkNode {
    chunk: PriceHistoryChunk,
    previous: Option<Arc<PriceHistoryChunkNode>>,
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
struct InstrumentPriceHistory {
    completed: Option<Arc<PriceHistoryChunkNode>>,
    tail: PriceHistoryChunk,
    len: usize,
}

impl InstrumentPriceHistory {
    fn current_chain_hash(&self) -> &str {
        self.tail
            .chain_hashes
            .last()
            .or_else(|| {
                self.completed
                    .as_deref()
                    .and_then(|node| node.chunk.chain_hashes.last())
            })
            .map(String::as_str)
            .unwrap_or(EMPTY_CHAIN_HASH)
    }

    fn len(&self) -> usize {
        self.len
    }

    fn is_empty(&self) -> bool {
        self.len == 0
    }

    fn last(&self) -> Option<&LiveMarketPriceSampleV1> {
        self.tail
            .samples
            .last()
            .or_else(|| self.completed.as_deref()?.chunk.samples.last())
    }

    /// 返回保留历史中最早写入的样本；只沿已完成块链走到最旧块，不复制样本列表。
    ///
    /// 该入口服务于“开局至今”周期。历史按块从新到旧连接，因此只要走到最旧的已完成块并取
    /// 第一条样本即可；若尚未形成完整块，则直接读取尾部块的第一条样本。
    fn earliest(&self) -> Option<&LiveMarketPriceSampleV1> {
        let mut cursor = self.completed.as_deref();
        if cursor.is_none() {
            return self.tail.samples.first();
        }
        while let Some(node) = cursor {
            match node.previous.as_deref() {
                Some(previous) => cursor = Some(previous),
                None => return node.chunk.samples.first(),
            }
        }
        None
    }

    /// 在 `[earliest_day, latest_day]` 内寻找键最大的样本，即目标日当天或之前最近的一条。
    ///
    /// 从尾部块到旧块逆序扫描，避免为了一个参考价把完整历史复制成 `Vec`；多 tick 日会命中
    /// 当日最后一个 tick，和纯函数 `market_period_reference_price_raw` 的参考价选择一致。
    fn latest_sample_in_day_range(
        &self,
        earliest_day: i128,
        latest_day: i128,
    ) -> Option<&LiveMarketPriceSampleV1> {
        if let Some(sample) =
            Self::chunk_latest_sample_in_day_range(&self.tail, earliest_day, latest_day)
        {
            return Some(sample);
        }
        let mut cursor = self.completed.as_deref();
        while let Some(node) = cursor {
            if let Some(sample) =
                Self::chunk_latest_sample_in_day_range(&node.chunk, earliest_day, latest_day)
            {
                return Some(sample);
            }
            cursor = node.previous.as_deref();
        }
        None
    }

    fn chunk_latest_sample_in_day_range(
        chunk: &PriceHistoryChunk,
        earliest_day: i128,
        latest_day: i128,
    ) -> Option<&LiveMarketPriceSampleV1> {
        for sample in chunk.samples.iter().rev() {
            let day = i128::from(sample.day_id);
            if day > latest_day {
                continue;
            }
            if day < earliest_day {
                break;
            }
            return Some(sample);
        }
        None
    }

    fn newest_chunks(&self) -> Vec<&PriceHistoryChunk> {
        let mut chunks = Vec::new();
        if !self.tail.samples.is_empty() {
            chunks.push(&self.tail);
        }
        let mut cursor = self.completed.as_deref();
        while let Some(node) = cursor {
            chunks.push(&node.chunk);
            cursor = node.previous.as_deref();
        }
        chunks
    }

    fn samples_iter(&self) -> impl Iterator<Item = LiveMarketPriceSampleV1> + '_ {
        let mut chunks = self.newest_chunks();
        chunks.reverse();
        chunks
            .into_iter()
            .flat_map(|chunk| chunk.samples.iter().copied())
    }

    fn recent_daily_closes(&self, maximum: usize) -> Vec<i64> {
        if maximum == 0 {
            return Vec::new();
        }
        let mut newest = Vec::with_capacity(maximum);
        let mut newest_day = None;
        'chunks: for chunk in self.newest_chunks() {
            for sample in chunk.samples.iter().rev() {
                if newest_day != Some(sample.day_id) {
                    newest_day = Some(sample.day_id);
                    newest.push(sample.price_raw);
                    if newest.len() >= maximum {
                        break 'chunks;
                    }
                }
            }
        }
        newest.reverse();
        newest
    }

    fn pop_last(&mut self) -> Option<LiveMarketPriceSampleV1> {
        let removed = self.tail.samples.pop();
        if removed.is_some() {
            self.tail.chain_hashes.pop();
            self.len = self.len.saturating_sub(1);
        }
        if self.tail.samples.is_empty() {
            if let Some(node) = self.completed.take() {
                self.tail = node.chunk.clone();
                self.completed = node.previous.clone();
            }
        }
        removed
    }
}

impl LiveMarketPriceHistoryV1 {
    /// 创建空历史所有者。
    pub fn empty() -> Result<Self, ApplicationError> {
        let mut value = Self {
            instruments: BTreeMap::new(),
            state_hash: String::new(),
        };
        value.refresh_hash()?;
        Ok(value)
    }

    /// 从严格按时间升序的单标的样本构造完整历史所有者。
    ///
    /// 该入口只接受已校验样本并重建链式摘要，不裁剪样本数量。
    pub fn from_ordered_samples(
        instrument_id: &str,
        samples: &[LiveMarketPriceSampleV1],
    ) -> Result<Self, ApplicationError> {
        validate_instrument_id(instrument_id)?;
        if samples.is_empty() {
            return Err(codec_error("price history samples must not be empty"));
        }
        let mut history = InstrumentPriceHistory::default();
        let mut previous = None;
        for sample in samples.iter().copied() {
            if previous.is_some_and(|value: LiveMarketPriceSampleV1| value.key() >= sample.key()) {
                return Err(codec_error(
                    "price history samples are not strictly ordered by day and tick",
                ));
            }
            append_sample(instrument_id, &mut history, sample)?;
            previous = Some(sample);
        }
        let mut instruments = BTreeMap::new();
        instruments.insert(instrument_id.to_owned(), Arc::new(history));
        let mut value = Self {
            instruments,
            state_hash: String::new(),
        };
        value.refresh_hash()?;
        Ok(value)
    }

    /// 记录当前已提交市场通道快照。
    ///
    /// 返回历史是否变化；同一市场日、日内刻度、价格和活动量的重复观测保持幂等且不改写哈希。
    pub fn record_market(
        &mut self,
        market: LiveMarketViewV1<'_>,
    ) -> Result<bool, LiveRuntimeError> {
        let ticks_per_day = market.ticks_per_day();
        let mut next_samples = Vec::with_capacity(market.instrument_count());
        for (instrument_id, snapshot) in market.quotes() {
            let activity = project_market_activity_tick_units_v1(snapshot, ticks_per_day)
                .ok_or_else(|| {
                    LiveRuntimeError::new(
                        LiveRuntimeErrorCode::Overflow,
                        "market activity projection overflowed for committed price history",
                    )
                })?;
            let (sample, path_backed) = match market.price_path_instrument(instrument_id) {
                Some(entry) => {
                    let state = entry.state();
                    if snapshot.clean_mark() != state.last() {
                        return Err(LiveRuntimeError::new(
                            LiveRuntimeErrorCode::InvalidMarketState,
                            "committed lane clean mark differs from path latest price",
                        ));
                    }
                    (
                        LiveMarketPriceSampleV1::new_with_session_ohlc(
                            snapshot.day_id(),
                            snapshot.tick(),
                            state.last(),
                            activity,
                            state.open().raw(),
                            state.high().raw(),
                            state.low().raw(),
                        )
                        .map_err(|error| {
                            LiveRuntimeError::new(LiveRuntimeErrorCode::Overflow, error.to_string())
                        })?,
                        true,
                    )
                }
                None => (
                    LiveMarketPriceSampleV1::new(
                        snapshot.day_id(),
                        snapshot.tick(),
                        snapshot.clean_mark(),
                        activity,
                    )
                    .map_err(|error| {
                        LiveRuntimeError::new(LiveRuntimeErrorCode::Overflow, error.to_string())
                    })?,
                    false,
                ),
            };
            next_samples.push((instrument_id.to_owned(), sample, path_backed));
        }
        for (instrument_id, sample, _) in &next_samples {
            if self
                .instruments
                .get(instrument_id)
                .and_then(|history| history.last())
                .is_some_and(|last| last.key() > sample.key())
            {
                return Err(LiveRuntimeError::new(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "price history sample is older than the latest committed sample",
                ));
            }
        }
        let generation_id = market.clock().generation_id().to_string();
        let mut changed = false;
        for (instrument_id, sample, path_backed) in next_samples {
            let history = Arc::make_mut(self.instruments.entry(instrument_id.clone()).or_default());
            let sample = if path_backed {
                sample
            } else {
                with_session_range(&instrument_id, &generation_id, history, sample)?
            };
            changed |= append_sample(&instrument_id, history, sample).map_err(|error| {
                LiveRuntimeError::new(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
            })?;
        }
        if changed {
            self.refresh_hash().map_err(|error| {
                LiveRuntimeError::new(LiveRuntimeErrorCode::InvalidMarketState, error.to_string())
            })?;
        }
        Ok(changed)
    }

    /// 校验每个已提交市场通道的最后一个样本与当前市场快照完全一致。
    pub fn validate_against_market(
        &self,
        market: LiveMarketViewV1<'_>,
    ) -> Result<(), ApplicationError> {
        let ticks_per_day = market.ticks_per_day();
        for (instrument_id, snapshot) in market.quotes() {
            let activity = project_market_activity_tick_units_v1(snapshot, ticks_per_day)
                .ok_or_else(|| codec_error("market activity projection overflowed"))?;
            let history = self
                .instruments
                .get(instrument_id)
                .ok_or_else(|| codec_error("price history is missing a committed market lane"))?;
            let actual = history
                .last()
                .copied()
                .ok_or_else(|| codec_error("price history lane is empty"))?;
            if let Some(entry) = market.price_path_instrument(instrument_id) {
                let state = entry.state();
                if actual.day_id != snapshot.day_id()
                    || actual.tick != snapshot.tick()
                    || actual.price_raw != state.last().raw()
                    || actual.market_activity_volume_units != activity
                    || actual.session_open_raw != Some(state.open().raw())
                    || actual.session_high_raw != Some(state.high().raw())
                    || actual.session_low_raw != Some(state.low().raw())
                {
                    return Err(codec_error(
                        "price history tail differs from the committed price path",
                    ));
                }
            } else {
                let expected = LiveMarketPriceSampleV1 {
                    day_id: snapshot.day_id(),
                    tick: snapshot.tick(),
                    price_raw: snapshot.clean_mark().raw(),
                    market_activity_volume_units: activity,
                    session_high_raw: None,
                    session_low_raw: None,
                    session_open_raw: None,
                };
                if !actual.has_same_market_payload(expected) {
                    return Err(codec_error(
                        "price history tail differs from the committed market lane",
                    ));
                }
            }
        }
        Ok(())
    }

    /// 返回单个标的当前保留的最新样本数量。
    #[must_use]
    pub fn sample_count(&self, instrument_id: &str) -> usize {
        self.instruments
            .get(instrument_id)
            .map_or(0, |history| history.len())
    }

    /// 返回单个标的的最后一个样本，不复制完整历史。
    #[must_use]
    pub fn latest_sample(&self, instrument_id: &str) -> Option<LiveMarketPriceSampleV1> {
        self.instruments
            .get(instrument_id)
            .and_then(|history| history.last())
            .copied()
    }

    /// 返回单个标的保留历史最早样本的价格原始值，供“开局至今”周期使用。
    ///
    /// 未知标的或空历史返回 `None`；该查询不按日期裁剪，也不受单次分页 5,000 条上限影响。
    #[must_use]
    pub fn earliest_price_raw(&self, instrument_id: &str) -> Option<i64> {
        self.instruments
            .get(instrument_id)
            .and_then(|history| history.earliest())
            .map(|sample| sample.price_raw)
    }

    /// 直接从完整块历史计算固定回看周期的参考价，不截断多 tick 日或三年以上历史。
    ///
    /// 规则与 `market_period_reference_price_raw` 一致：当前日不足回看窗口时取最早样本；
    /// 否则先找目标日前后 7 天内最晚的样本，缺失再退回最早样本。这里按块反向定位目标日，
    /// 只读取命中的一条样本，避免每个公司每次刷新都复制 366 条甚至更多历史。
    pub fn period_reference_price_raw(
        &self,
        instrument_id: &str,
        current_day_id: i64,
        lookback_days: i64,
    ) -> Result<Option<i64>, crate::market_period_return::MarketPeriodReturnErrorV1> {
        if current_day_id < 0 {
            return Err(crate::market_period_return::MarketPeriodReturnErrorV1::InvalidCurrentDay);
        }
        if lookback_days < 1 {
            return Err(
                crate::market_period_return::MarketPeriodReturnErrorV1::InvalidLookbackDays,
            );
        }
        let Some(history) = self.instruments.get(instrument_id) else {
            return Ok(None);
        };
        let Some(earliest) = history.earliest() else {
            return Ok(None);
        };
        let current = i128::from(current_day_id);
        if i128::from(earliest.day_id) > current {
            return Ok(None);
        }
        let lookback = i128::from(lookback_days);
        if current < lookback {
            return Ok(Some(earliest.price_raw));
        }
        let Some(target_day) = current.checked_sub(lookback) else {
            return Err(crate::market_period_return::MarketPeriodReturnErrorV1::InvalidCurrentDay);
        };
        let earliest_day = target_day
            .checked_sub(i128::from(
                crate::market_period_return::MARKET_PERIOD_MAX_REFERENCE_STALENESS_DAYS,
            ))
            .unwrap_or(i128::MIN);
        let target = history.latest_sample_in_day_range(earliest_day, target_day);
        Ok(Some(
            target.map_or(earliest.price_raw, |sample| sample.price_raw),
        ))
    }

    /// 返回单个标的最近的日收盘窗口，仅从分块末尾向前读取所需天数。
    #[must_use]
    pub fn recent_daily_closes(&self, instrument_id: &str, maximum: usize) -> Vec<i64> {
        self.instruments
            .get(instrument_id)
            .map_or_else(Vec::new, |history| history.recent_daily_closes(maximum))
    }

    /// 按时间升序返回单个标的保留的全部样本。
    #[must_use]
    pub fn samples(&self, instrument_id: &str) -> Vec<LiveMarketPriceSampleV1> {
        self.instruments
            .get(instrument_id)
            .map(|history| history.samples_iter().collect())
            .unwrap_or_default()
    }

    /// 从可选排他游标向前分页读取至多 `maximum_samples` 条样本。
    pub fn read_samples_before(
        &self,
        instrument_id: &str,
        before: Option<(u64, u64)>,
        maximum_samples: usize,
    ) -> Result<Vec<LiveMarketPriceSampleV1>, ApplicationError> {
        if maximum_samples == 0 || maximum_samples > MAX_PRICE_HISTORY_READ_SAMPLES {
            return Err(codec_error("maximumSamples 超出单次分页读取允许范围"));
        }
        let Some(history) = self.instruments.get(instrument_id) else {
            return Ok(Vec::new());
        };
        let mut values = Vec::with_capacity(maximum_samples.min(history.len()));
        'chunks: for chunk in history.newest_chunks() {
            for sample in chunk.samples.iter().rev() {
                if before.is_some_and(|cursor| sample.key() >= cursor) {
                    continue;
                }
                values.push(*sample);
                if values.len() >= maximum_samples {
                    break 'chunks;
                }
            }
        }
        values.reverse();
        Ok(values)
    }

    /// 返回规范哈希后的状态摘要。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 返回是否尚未保留任何样本。
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.instruments.values().all(|history| history.is_empty())
    }

    /// 将完整历史编码为规范 JSON。
    pub fn encode_canonical(&self) -> Result<String, ApplicationError> {
        let document = PriceHistoryDocument {
            codec_version: PRICE_HISTORY_CODEC_VERSION,
            instruments: self
                .instruments
                .iter()
                .map(|(instrument_id, history)| PriceHistoryInstrumentDocument {
                    instrument_id: instrument_id.clone(),
                    samples: history.samples_iter().map(SampleDocument::from).collect(),
                })
                .collect(),
            state_hash: self.state_hash.clone(),
        };
        serde_json::to_string(&document)
            .map_err(|error| codec_error(format!("price history encoding failed: {error}")))
    }

    /// 解码并校验规范历史 JSON 文档。
    pub fn decode_canonical(source: &str) -> Result<Self, ApplicationError> {
        let document: PriceHistoryDocument = serde_json::from_str(source)
            .map_err(|error| codec_error(format!("price history decoding failed: {error}")))?;
        let decoded = Self::decode_document(document)?;
        if decoded.encode_canonical()? != source {
            return Err(codec_error("price history JSON is not canonical"));
        }
        Ok(decoded)
    }

    /// 将价格历史编码为版本化强类型二进制快照。
    pub fn encode_binary(&self) -> Result<Vec<u8>, ApplicationError> {
        let document = PriceHistoryBinaryDocument {
            codec_version: PRICE_HISTORY_CODEC_VERSION,
            instruments: self
                .instruments
                .iter()
                .map(
                    |(instrument_id, history)| PriceHistoryBinaryInstrumentDocument {
                        instrument_id: instrument_id.clone(),
                        samples: history
                            .samples_iter()
                            .map(SampleBinaryDocument::from)
                            .collect(),
                    },
                )
                .collect(),
            state_hash: self.state_hash.clone(),
        };
        encode_binary_snapshot(
            BinarySnapshotKind::MarketPriceHistory,
            &document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(|error| codec_error(format!("price history binary encoding failed: {error}")))
    }

    /// 按旧样本二进制布局编码，仅供旧版市场二进制快照的规范字节复核。
    pub(crate) fn encode_binary_legacy_v1(&self) -> Result<Vec<u8>, ApplicationError> {
        let mut instruments = Vec::with_capacity(self.instruments.len());
        for (instrument_id, history) in &self.instruments {
            if history
                .samples_iter()
                .any(|sample| sample.session_open_raw.is_some())
            {
                return Err(codec_error(
                    "legacy price history binary cannot encode session open",
                ));
            }
            instruments.push(LegacyPriceHistoryBinaryInstrumentDocument {
                instrument_id: instrument_id.clone(),
                samples: history
                    .samples_iter()
                    .map(LegacySampleBinaryDocument::from)
                    .collect(),
            });
        }
        let document = LegacyPriceHistoryBinaryDocument {
            codec_version: PRICE_HISTORY_CODEC_VERSION,
            instruments,
            state_hash: self.state_hash.clone(),
        };
        encode_binary_snapshot(
            BinarySnapshotKind::MarketPriceHistory,
            &document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(|error| {
            codec_error(format!(
                "legacy price history binary encoding failed: {error}"
            ))
        })
    }

    /// 从版本化强类型二进制快照恢复价格历史。
    pub fn decode_binary(source: &[u8]) -> Result<Self, ApplicationError> {
        match decode_binary_snapshot::<PriceHistoryBinaryDocument>(
            BinarySnapshotKind::MarketPriceHistory,
            source,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        ) {
            Ok(document) => Self::decode_document(document.into_json_document()),
            Err(modern_error) => {
                let legacy: LegacyPriceHistoryBinaryDocument = decode_binary_snapshot(
                    BinarySnapshotKind::MarketPriceHistory,
                    source,
                    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
                )
                .map_err(|_| {
                    codec_error(format!(
                        "price history binary decoding failed: {modern_error}"
                    ))
                })?;
                Self::decode_document(legacy.into_json_document())
            }
        }
    }

    fn decode_document(document: PriceHistoryDocument) -> Result<Self, ApplicationError> {
        if document.codec_version != PRICE_HISTORY_CODEC_VERSION {
            return Err(codec_error("price history codec version is unsupported"));
        }
        let mut instruments = BTreeMap::new();
        for entry in document.instruments {
            validate_instrument_id(&entry.instrument_id)?;
            if entry.samples.is_empty() {
                return Err(codec_error("price history instrument must contain samples"));
            }
            let mut history = InstrumentPriceHistory::default();
            for sample in entry.samples {
                let sample = sample.into_domain()?;
                if history
                    .last()
                    .is_some_and(|previous| previous.key() >= sample.key())
                {
                    return Err(codec_error(
                        "price history samples are not strictly ordered by day and tick",
                    ));
                }
                append_sample(&entry.instrument_id, &mut history, sample)?;
            }
            if instruments
                .insert(entry.instrument_id, Arc::new(history))
                .is_some()
            {
                return Err(codec_error("price history contains a duplicate instrument"));
            }
        }
        let mut decoded = Self {
            instruments,
            state_hash: document.state_hash,
        };
        if decoded.compute_state_hash()? != decoded.state_hash {
            return Err(codec_error("price history state hash mismatch"));
        }
        decoded.refresh_hash()?;
        Ok(decoded)
    }

    fn refresh_hash(&mut self) -> Result<(), ApplicationError> {
        self.state_hash = self.compute_state_hash()?;
        Ok(())
    }

    fn compute_state_hash(&self) -> Result<String, ApplicationError> {
        let mut writer = CanonicalWriter::new(PRICE_HISTORY_HASH_DOMAIN)
            .map_err(|error| codec_error(error.to_string()))?;
        writer
            .unsigned_int("version", PRICE_HISTORY_CODEC_VERSION)
            .map_err(|error| codec_error(error.to_string()))?;
        let instrument_count = u32::try_from(self.instruments.len())
            .map_err(|_| codec_error("price history instrument count exceeds u32"))?;
        writer
            .unsigned_int("instrumentCount", instrument_count)
            .map_err(|error| codec_error(error.to_string()))?;
        for (instrument_id, history) in &self.instruments {
            writer
                .text("instrumentId")
                .and_then(|()| writer.text(instrument_id))
                .map_err(|error| codec_error(error.to_string()))?;
            writer
                .hash_reference("chainHash", history.current_chain_hash())
                .map_err(|error| codec_error(error.to_string()))?;
        }
        Ok(writer.finish_hex())
    }
}

fn append_sample(
    instrument_id: &str,
    history: &mut InstrumentPriceHistory,
    sample: LiveMarketPriceSampleV1,
) -> Result<bool, ApplicationError> {
    if let Some(last) = history.last().copied() {
        if last.key() > sample.key() {
            return Err(codec_error(
                "price history sample is older than the latest committed sample",
            ));
        }
        if last.key() == sample.key() {
            if last == sample {
                return Ok(false);
            }
            if last.has_same_market_payload(sample) {
                if sample.session_high_raw.is_none() {
                    return Ok(false);
                }
                let same_range = last.session_high_raw == sample.session_high_raw
                    && last.session_low_raw == sample.session_low_raw;
                let open_compatible = sample.session_open_raw.is_none()
                    || last.session_open_raw == sample.session_open_raw;
                if same_range && open_compatible {
                    return Ok(false);
                }
            }
            history.pop_last();
        }
    }
    let previous_hash = history.current_chain_hash().to_owned();
    let next_hash = next_chain_hash(instrument_id, &previous_hash, sample)?;
    if history.tail.samples.len() >= PRICE_HISTORY_CHUNK_SAMPLES {
        let chunk = std::mem::take(&mut history.tail);
        history.completed = Some(Arc::new(PriceHistoryChunkNode {
            chunk,
            previous: history.completed.take(),
        }));
    }
    history.tail.samples.push(sample);
    history.tail.chain_hashes.push(next_hash);
    history.len = history
        .len
        .checked_add(1)
        .ok_or_else(|| codec_error("price history sample count overflow"))?;
    Ok(true)
}

fn next_chain_hash(
    instrument_id: &str,
    previous_hash: &str,
    sample: LiveMarketPriceSampleV1,
) -> Result<String, ApplicationError> {
    let day_id = saturated_checked_long(sample.day_id, "dayId")?;
    let tick = saturated_checked_long(sample.tick, "tick")?;
    let activity = saturated_checked_long(
        sample.market_activity_volume_units,
        "marketActivityVolumeUnits",
    )?;
    let mut writer = CanonicalWriter::new(PRICE_HISTORY_CHAIN_HASH_DOMAIN)
        .map_err(|error| codec_error(error.to_string()))?;
    writer
        .unsigned_int("version", PRICE_HISTORY_CODEC_VERSION)
        .map_err(|error| codec_error(error.to_string()))?;
    writer
        .text("instrumentId")
        .and_then(|()| writer.text(instrument_id))
        .and_then(|()| writer.hash_reference("previous", previous_hash))
        .and_then(|()| writer.signed_long("dayId", day_id))
        .and_then(|()| writer.signed_long("tick", tick))
        .and_then(|()| writer.signed_long("priceRaw", sample.price_raw))
        .and_then(|()| writer.signed_long("marketActivityVolumeUnits", activity))
        .map_err(|error| codec_error(error.to_string()))?;
    if let (Some(high), Some(low)) = (sample.session_high_raw, sample.session_low_raw) {
        writer
            .signed_long("sessionHighRaw", high)
            .and_then(|()| writer.signed_long("sessionLowRaw", low))
            .map_err(|error| codec_error(error.to_string()))?;
        if let Some(open) = sample.session_open_raw {
            writer
                .signed_long("sessionOpenRaw", open)
                .map_err(|error| codec_error(error.to_string()))?;
        }
    }
    Ok(writer.finish_hex())
}

fn with_session_range(
    instrument_id: &str,
    generation_id: &str,
    history: &InstrumentPriceHistory,
    mut sample: LiveMarketPriceSampleV1,
) -> Result<LiveMarketPriceSampleV1, LiveRuntimeError> {
    let Some(last) = history.last().copied() else {
        if sample.tick == 0 {
            let (high, low) = derive_session_range_v1(
                instrument_id,
                generation_id,
                sample.day_id,
                sample.price_raw,
                sample.price_raw,
                &[],
            );
            sample.session_high_raw = Some(high);
            sample.session_low_raw = Some(low);
        }
        return Ok(sample);
    };
    if last.key() == sample.key() {
        return extend_same_day_session_range(last, sample);
    }
    if sample.day_id == last.day_id {
        return extend_same_day_session_range(last, sample);
    }
    if sample.day_id > last.day_id && sample.tick == 0 {
        let closes = history.recent_daily_closes(MAX_HISTORY_CLOSES);
        let (high, low) = derive_session_range_v1(
            instrument_id,
            generation_id,
            sample.day_id,
            last.price_raw,
            sample.price_raw,
            &closes,
        );
        sample.session_high_raw = Some(high);
        sample.session_low_raw = Some(low);
    }
    Ok(sample)
}

fn extend_same_day_session_range(
    last: LiveMarketPriceSampleV1,
    mut sample: LiveMarketPriceSampleV1,
) -> Result<LiveMarketPriceSampleV1, LiveRuntimeError> {
    let (Some(last_high), Some(last_low)) = (last.session_high_raw, last.session_low_raw) else {
        return Ok(sample);
    };
    let high = last_high
        .max(sample.price_raw)
        .max(sample.session_high_raw.unwrap_or(last_high));
    let low = last_low
        .min(sample.price_raw)
        .min(sample.session_low_raw.unwrap_or(last_low));
    if low < 1 || high > sxb_types::MAX_PRICE_RAW {
        return Err(LiveRuntimeError::new(
            LiveRuntimeErrorCode::InvalidMarketState,
            "price history session range exceeded price domain",
        ));
    }
    sample.session_high_raw = Some(high);
    sample.session_low_raw = Some(low);
    Ok(sample)
}

fn validate_instrument_id(instrument_id: &str) -> Result<(), ApplicationError> {
    if instrument_id.is_empty()
        || instrument_id.len() > MAX_INSTRUMENT_IDENTIFIER_LENGTH
        || instrument_id
            .bytes()
            .any(|byte| !(0x21..=0x7e).contains(&byte))
    {
        return Err(codec_error(
            "price history instrumentId must be bounded visible ASCII without spaces",
        ));
    }
    Ok(())
}

fn saturated_checked_long(value: u64, label: &str) -> Result<i64, ApplicationError> {
    i64::try_from(value).map_err(|_| codec_error(format!("{label} exceeds signed 64-bit range")))
}

fn codec_error(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::StateStore, message)
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PriceHistoryDocument {
    codec_version: u32,
    instruments: Vec<PriceHistoryInstrumentDocument>,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
struct PriceHistoryBinaryDocument {
    codec_version: u32,
    instruments: Vec<PriceHistoryBinaryInstrumentDocument>,
    state_hash: String,
}

impl PriceHistoryBinaryDocument {
    fn into_json_document(self) -> PriceHistoryDocument {
        PriceHistoryDocument {
            codec_version: self.codec_version,
            instruments: self
                .instruments
                .into_iter()
                .map(|entry| PriceHistoryInstrumentDocument {
                    instrument_id: entry.instrument_id,
                    samples: entry.samples.into_iter().map(Into::into).collect(),
                })
                .collect(),
            state_hash: self.state_hash,
        }
    }
}

#[derive(Serialize, Deserialize)]
struct PriceHistoryBinaryInstrumentDocument {
    instrument_id: String,
    samples: Vec<SampleBinaryDocument>,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PriceHistoryInstrumentDocument {
    instrument_id: String,
    samples: Vec<SampleDocument>,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SampleDocument {
    day_id: u64,
    tick: u64,
    price_raw: i64,
    market_activity_volume_units: u64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    session_high_raw: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    session_low_raw: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    session_open_raw: Option<i64>,
}

#[derive(Serialize, Deserialize)]
struct SampleBinaryDocument {
    day_id: u64,
    tick: u64,
    price_raw: i64,
    market_activity_volume_units: u64,
    session_high_raw: Option<i64>,
    session_low_raw: Option<i64>,
    session_open_raw: Option<i64>,
}

#[derive(Serialize, Deserialize)]
struct LegacyPriceHistoryBinaryDocument {
    codec_version: u32,
    instruments: Vec<LegacyPriceHistoryBinaryInstrumentDocument>,
    state_hash: String,
}

impl LegacyPriceHistoryBinaryDocument {
    fn into_json_document(self) -> PriceHistoryDocument {
        PriceHistoryDocument {
            codec_version: self.codec_version,
            instruments: self
                .instruments
                .into_iter()
                .map(|entry| PriceHistoryInstrumentDocument {
                    instrument_id: entry.instrument_id,
                    samples: entry
                        .samples
                        .into_iter()
                        .map(LegacySampleBinaryDocument::into_document)
                        .collect(),
                })
                .collect(),
            state_hash: self.state_hash,
        }
    }
}

#[derive(Serialize, Deserialize)]
struct LegacyPriceHistoryBinaryInstrumentDocument {
    instrument_id: String,
    samples: Vec<LegacySampleBinaryDocument>,
}

#[derive(Serialize, Deserialize)]
struct LegacySampleBinaryDocument {
    day_id: u64,
    tick: u64,
    price_raw: i64,
    market_activity_volume_units: u64,
    session_high_raw: Option<i64>,
    session_low_raw: Option<i64>,
}

impl LegacySampleBinaryDocument {
    fn into_document(self) -> SampleDocument {
        SampleDocument {
            day_id: self.day_id,
            tick: self.tick,
            price_raw: self.price_raw,
            market_activity_volume_units: self.market_activity_volume_units,
            session_high_raw: self.session_high_raw,
            session_low_raw: self.session_low_raw,
            session_open_raw: None,
        }
    }
}

impl From<LiveMarketPriceSampleV1> for LegacySampleBinaryDocument {
    fn from(value: LiveMarketPriceSampleV1) -> Self {
        Self {
            day_id: value.day_id,
            tick: value.tick,
            price_raw: value.price_raw,
            market_activity_volume_units: value.market_activity_volume_units,
            session_high_raw: value.session_high_raw,
            session_low_raw: value.session_low_raw,
        }
    }
}

impl From<LiveMarketPriceSampleV1> for SampleDocument {
    fn from(value: LiveMarketPriceSampleV1) -> Self {
        Self {
            day_id: value.day_id,
            tick: value.tick,
            price_raw: value.price_raw,
            market_activity_volume_units: value.market_activity_volume_units,
            session_high_raw: value.session_high_raw,
            session_low_raw: value.session_low_raw,
            session_open_raw: value.session_open_raw,
        }
    }
}

impl SampleDocument {
    fn into_domain(self) -> Result<LiveMarketPriceSampleV1, ApplicationError> {
        let price = Price::from_raw(self.price_raw)
            .map_err(|error| codec_error(format!("price history price is invalid: {error}")))?;
        match (
            self.session_open_raw,
            self.session_high_raw,
            self.session_low_raw,
        ) {
            (Some(open), Some(high), Some(low)) => LiveMarketPriceSampleV1::new_with_session_ohlc(
                self.day_id,
                self.tick,
                price,
                self.market_activity_volume_units,
                open,
                high,
                low,
            ),
            (None, Some(high), Some(low)) => LiveMarketPriceSampleV1::new_with_session_range(
                self.day_id,
                self.tick,
                price,
                self.market_activity_volume_units,
                high,
                low,
            ),
            (None, None, None) => LiveMarketPriceSampleV1::new(
                self.day_id,
                self.tick,
                price,
                self.market_activity_volume_units,
            ),
            _ => Err(codec_error(
                "price history session open, high, and low must be provided together",
            )),
        }
    }
}

impl From<LiveMarketPriceSampleV1> for SampleBinaryDocument {
    fn from(value: LiveMarketPriceSampleV1) -> Self {
        Self {
            day_id: value.day_id,
            tick: value.tick,
            price_raw: value.price_raw,
            market_activity_volume_units: value.market_activity_volume_units,
            session_high_raw: value.session_high_raw,
            session_low_raw: value.session_low_raw,
            session_open_raw: value.session_open_raw,
        }
    }
}

impl From<SampleBinaryDocument> for SampleDocument {
    fn from(value: SampleBinaryDocument) -> Self {
        Self {
            day_id: value.day_id,
            tick: value.tick,
            price_raw: value.price_raw,
            market_activity_volume_units: value.market_activity_volume_units,
            session_high_raw: value.session_high_raw,
            session_low_raw: value.session_low_raw,
            session_open_raw: value.session_open_raw,
        }
    }
}

#[cfg(test)]
pub(crate) fn append_sample_for_test(
    history: &mut LiveMarketPriceHistoryV1,
    instrument_id: &str,
    sample: LiveMarketPriceSampleV1,
) -> Result<(), ApplicationError> {
    validate_instrument_id(instrument_id)?;
    let history = Arc::make_mut(
        history
            .instruments
            .entry(instrument_id.to_owned())
            .or_default(),
    );
    append_sample(instrument_id, history, sample)?;
    Ok(())
}

#[cfg(test)]
pub(crate) fn refresh_hash_for_test(
    history: &mut LiveMarketPriceHistoryV1,
) -> Result<(), ApplicationError> {
    history.refresh_hash()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::error::Error;

    #[test]
    fn more_than_one_read_page_round_trips_and_pages_to_the_oldest_sample(
    ) -> Result<(), Box<dyn Error>> {
        let mut history = LiveMarketPriceHistoryV1::empty()?;
        for tick in 0..5_205_u64 {
            let price = Price::from_raw(100_000 + i64::try_from(tick)?)?;
            let sample = LiveMarketPriceSampleV1::new(7, tick, price, tick + 1)?;
            append_sample_for_test(&mut history, "equity:alpha", sample)?;
        }
        refresh_hash_for_test(&mut history)?;

        let encoded = history.encode_canonical()?;
        let decoded = LiveMarketPriceHistoryV1::decode_canonical(&encoded)?;
        assert_eq!(decoded.samples("equity:alpha").len(), 5_205);

        let latest = decoded.read_samples_before("equity:alpha", None, 5_000)?;
        assert_eq!(latest.len(), 5_000);
        assert_eq!(latest[0].tick(), 205);
        assert_eq!(latest[4_999].tick(), 5_204);

        let cursor = (latest[0].day_id(), latest[0].tick());
        let older = decoded.read_samples_before("equity:alpha", Some(cursor), 5_000)?;
        assert_eq!(older.len(), 205);
        assert_eq!(older[0].tick(), 0);
        assert_eq!(older[204].tick(), 204);
        Ok(())
    }

    #[test]
    fn period_queries_cover_multitick_three_year_and_earliest_history() -> Result<(), Box<dyn Error>>
    {
        let mut history = LiveMarketPriceHistoryV1::empty()?;
        let mut expected = Vec::new();
        for day in 0..1_100_u64 {
            for tick in 0..2_u64 {
                let price_raw = 100_000 + i64::try_from(day * 10 + tick)?;
                let sample = LiveMarketPriceSampleV1::new(
                    day,
                    tick,
                    Price::from_raw(price_raw)?,
                    day * 2 + tick + 1,
                )?;
                append_sample_for_test(&mut history, "equity:alpha", sample)?;
                expected.push(
                    super::super::market_period_return::MarketPeriodPriceSampleV1::new(
                        i64::try_from(day)?,
                        i64::try_from(tick)?,
                        price_raw,
                    )
                    .expect("valid period sample"),
                );
            }
        }
        refresh_hash_for_test(&mut history)?;

        assert_eq!(history.earliest_price_raw("equity:alpha"), Some(100_000));
        assert_eq!(history.earliest_price_raw("equity:missing"), None);
        for (current_day, lookback) in [(1_099_i64, 7_i64), (1_099, 365), (1_099, 1_095)] {
            let expected_reference =
                super::super::market_period_return::market_period_reference_price_raw(
                    &expected,
                    current_day,
                    lookback,
                )
                .expect("valid pure period lookup");
            assert_eq!(
                history
                    .period_reference_price_raw("equity:alpha", current_day, lookback)
                    .expect("valid stored period lookup"),
                expected_reference
            );
        }
        assert_eq!(
            history
                .period_reference_price_raw("equity:missing", 10, 30)
                .expect("unknown instrument lookup"),
            None
        );
        assert!(history
            .period_reference_price_raw("equity:alpha", 10, 0)
            .is_err());
        Ok(())
    }

    #[test]
    fn older_sample_is_rejected_without_truncating_committed_history() -> Result<(), Box<dyn Error>>
    {
        let mut history = LiveMarketPriceHistoryV1::empty()?;
        for tick in 0..3_u64 {
            let sample = LiveMarketPriceSampleV1::new(
                7,
                tick,
                Price::from_raw(100_000 + i64::try_from(tick)?)?,
                tick + 1,
            )?;
            append_sample_for_test(&mut history, "equity:alpha", sample)?;
        }
        refresh_hash_for_test(&mut history)?;
        let before = history.encode_canonical()?;

        let older = LiveMarketPriceSampleV1::new(7, 1, Price::from_raw(123_456)?, 1)?;
        assert!(append_sample_for_test(&mut history, "equity:alpha", older).is_err());
        assert_eq!(history.encode_canonical()?, before);
        assert_eq!(history.samples("equity:alpha").len(), 3);
        Ok(())
    }

    #[test]
    fn session_range_round_trips_and_changes_chain_hash() -> Result<(), Box<dyn Error>> {
        let price = Price::from_raw(100_000)?;
        let base = LiveMarketPriceSampleV1::new(7, 0, price, 50)?;
        let ranged =
            LiveMarketPriceSampleV1::new_with_session_range(7, 0, price, 50, 104_000, 97_000)?;
        let plain_history =
            LiveMarketPriceHistoryV1::from_ordered_samples("equity:alpha", &[base])?;
        let ranged_history =
            LiveMarketPriceHistoryV1::from_ordered_samples("equity:alpha", &[ranged])?;
        assert_ne!(plain_history.state_hash(), ranged_history.state_hash());
        let ranged_json = ranged_history.encode_canonical()?;
        assert!(ranged_json.contains("\"sessionHighRaw\":104000"));
        assert!(ranged_json.contains("\"sessionLowRaw\":97000"));
        let decoded = LiveMarketPriceHistoryV1::decode_canonical(&ranged_json)?;
        assert_eq!(decoded.samples("equity:alpha"), &[ranged]);
        let plain_json = plain_history.encode_canonical()?;
        assert!(!plain_json.contains("sessionHighRaw"));
        assert_eq!(
            LiveMarketPriceHistoryV1::decode_canonical(&plain_json)?.samples("equity:alpha"),
            &[base]
        );
        Ok(())
    }

    #[test]
    fn repeated_same_day_record_keeps_existing_session_range() -> Result<(), Box<dyn Error>> {
        let price = Price::from_raw(100_000)?;
        let ranged =
            LiveMarketPriceSampleV1::new_with_session_range(7, 0, price, 50, 104_000, 97_000)?;
        let mut history =
            LiveMarketPriceHistoryV1::from_ordered_samples("equity:alpha", &[ranged])?;
        let before = history.encode_canonical()?;
        let plain = LiveMarketPriceSampleV1::new(7, 0, price, 50)?;
        let instrument = Arc::make_mut(
            history
                .instruments
                .get_mut("equity:alpha")
                .ok_or("history instrument missing")?,
        );
        let changed = append_sample("equity:alpha", instrument, plain)?;
        assert!(!changed);
        assert_eq!(history.encode_canonical()?, before);
        Ok(())
    }

    #[test]
    fn intraday_price_moves_expand_session_range_and_round_trip_snapshot(
    ) -> Result<(), Box<dyn Error>> {
        let instrument_id = "equity:alpha";
        let generation_id = "0000000001";
        let first_input = LiveMarketPriceSampleV1::new(7, 0, Price::from_raw(100_000)?, 50)?;
        let first = with_session_range(
            instrument_id,
            generation_id,
            &InstrumentPriceHistory::default(),
            first_input,
        )?;
        let mut instrument = InstrumentPriceHistory::default();
        append_sample(instrument_id, &mut instrument, first)?;

        let up_input = LiveMarketPriceSampleV1::new(7, 1, Price::from_raw(300_000)?, 51)?;
        let up = with_session_range(instrument_id, generation_id, &instrument, up_input)?;
        assert!(up.session_high_raw() >= Some(300_000));
        assert_eq!(up.session_low_raw(), first.session_low_raw());
        append_sample(instrument_id, &mut instrument, up)?;

        let down_input = LiveMarketPriceSampleV1::new(7, 2, Price::from_raw(20_000)?, 52)?;
        let down = with_session_range(instrument_id, generation_id, &instrument, down_input)?;
        assert!(down.session_low_raw() <= Some(20_000));
        assert_eq!(down.session_high_raw(), up.session_high_raw());
        append_sample(instrument_id, &mut instrument, down)?;

        let mut instruments = BTreeMap::new();
        instruments.insert(instrument_id.to_owned(), Arc::new(instrument));
        let mut history = LiveMarketPriceHistoryV1 {
            instruments,
            state_hash: String::new(),
        };
        history.refresh_hash()?;
        let encoded = history.encode_canonical()?;
        let decoded = LiveMarketPriceHistoryV1::decode_canonical(&encoded)?;
        assert_eq!(
            decoded
                .samples(instrument_id)
                .last()
                .ok_or("decoded history tail missing")?
                .session_low_raw(),
            Some(20_000)
        );
        Ok(())
    }

    #[test]
    fn chunked_history_preserves_order_and_recent_daily_closes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let instrument_id = "equity:chunked";
        let mut history = LiveMarketPriceHistoryV1::empty()?;
        let mut expected = Vec::new();
        for day in 1..=12u64 {
            for tick in 0..6u64 {
                let price = Price::from_raw(100_000 + day as i64 * 1_000 + tick as i64)?;
                let sample = LiveMarketPriceSampleV1::new(day, tick, price, 10 + tick)?;
                append_sample_for_test(&mut history, instrument_id, sample)?;
                expected.push(sample);
            }
        }
        assert_eq!(history.samples(instrument_id), expected);
        assert_eq!(
            history.recent_daily_closes(instrument_id, 11),
            (2..=12)
                .map(|day| 100_000 + day * 1_000 + 5)
                .collect::<Vec<_>>()
        );
        refresh_hash_for_test(&mut history)?;
        let encoded = history.encode_binary()?;
        let decoded = LiveMarketPriceHistoryV1::decode_binary(&encoded)?;
        assert_eq!(decoded, history);
        Ok(())
    }
}
