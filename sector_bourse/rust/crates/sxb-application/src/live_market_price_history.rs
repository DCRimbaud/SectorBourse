//! 已提交市场状态持有的图表价格历史。
//!
//! 历史样本完整保存在市场所有者中并进入状态哈希；单次读取上限只约束分页返回量，
//! 不裁剪持久化数据。保存或恢复、关闭后重开以及跨年推进都必须保持同一历史视图。

use crate::market_activity_projection::project_market_activity_tick_units_v1;
use crate::{
    ApplicationError, ApplicationErrorCode, LiveMarketViewV1, LiveRuntimeError,
    LiveRuntimeErrorCode,
};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use sxb_canonical::CanonicalWriter;
use sxb_types::Price;

/// 单次价格历史读取允许返回的最大样本数；不是持久化历史容量。
pub const MAX_PRICE_HISTORY_READ_SAMPLES: usize = 5_000;

const PRICE_HISTORY_HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_MARKET_PRICE_HISTORY_V1";
const PRICE_HISTORY_CHAIN_HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_MARKET_PRICE_HISTORY_CHAIN_V1";
const PRICE_HISTORY_CODEC_VERSION: u32 = 1;
const MAX_INSTRUMENT_IDENTIFIER_LENGTH: usize = 128;
const EMPTY_CHAIN_HASH: &str = "0000000000000000000000000000000000000000000000000000000000000000";

/// 一条用于图表与前序洁净价读取的已提交收盘前价格样本。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct LiveMarketPriceSampleV1 {
    day_id: u64,
    tick: u64,
    price_raw: i64,
    market_activity_volume_units: u64,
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
        })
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

    fn key(self) -> (u64, u64) {
        (self.day_id, self.tick)
    }
}

/// 随市场所有者持久化的完整已提交价格历史。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveMarketPriceHistoryV1 {
    instruments: BTreeMap<String, InstrumentPriceHistory>,
    state_hash: String,
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
struct InstrumentPriceHistory {
    samples: Vec<LiveMarketPriceSampleV1>,
    chain_hashes: Vec<String>,
}

impl InstrumentPriceHistory {
    fn current_chain_hash(&self) -> &str {
        self.chain_hashes
            .last()
            .map(String::as_str)
            .unwrap_or(EMPTY_CHAIN_HASH)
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
        instruments.insert(instrument_id.to_owned(), history);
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
            let sample = LiveMarketPriceSampleV1::new(
                snapshot.day_id(),
                snapshot.tick(),
                snapshot.clean_mark(),
                activity,
            )
            .map_err(|error| {
                LiveRuntimeError::new(LiveRuntimeErrorCode::Overflow, error.to_string())
            })?;
            next_samples.push((instrument_id.to_owned(), sample));
        }
        for (instrument_id, sample) in &next_samples {
            if self
                .instruments
                .get(instrument_id)
                .and_then(|history| history.samples.last())
                .is_some_and(|last| last.key() > sample.key())
            {
                return Err(LiveRuntimeError::new(
                    LiveRuntimeErrorCode::InvalidMarketState,
                    "price history sample is older than the latest committed sample",
                ));
            }
        }
        let mut changed = false;
        for (instrument_id, sample) in next_samples {
            let history = self.instruments.entry(instrument_id.clone()).or_default();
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
            let expected = LiveMarketPriceSampleV1 {
                day_id: snapshot.day_id(),
                tick: snapshot.tick(),
                price_raw: snapshot.clean_mark().raw(),
                market_activity_volume_units: activity,
            };
            let history = self
                .instruments
                .get(instrument_id)
                .ok_or_else(|| codec_error("price history is missing a committed market lane"))?;
            let actual = history
                .samples
                .last()
                .copied()
                .ok_or_else(|| codec_error("price history lane is empty"))?;
            if actual != expected {
                return Err(codec_error(
                    "price history tail differs from the committed market lane",
                ));
            }
        }
        Ok(())
    }

    /// 按时间升序返回单个标的保留的全部样本。
    #[must_use]
    pub fn samples(&self, instrument_id: &str) -> &[LiveMarketPriceSampleV1] {
        self.instruments
            .get(instrument_id)
            .map(|history| history.samples.as_slice())
            .unwrap_or(&[])
    }

    /// 从可选排他游标向前分页读取至多 `maximum_samples` 条样本。
    pub fn read_samples_before(
        &self,
        instrument_id: &str,
        before: Option<(u64, u64)>,
        maximum_samples: usize,
    ) -> Result<&[LiveMarketPriceSampleV1], ApplicationError> {
        if maximum_samples == 0 || maximum_samples > MAX_PRICE_HISTORY_READ_SAMPLES {
            return Err(codec_error("maximumSamples 超出单次分页读取允许范围"));
        }
        let values = self.samples(instrument_id);
        let end = match before {
            Some(cursor) => values.partition_point(|sample| sample.key() < cursor),
            None => values.len(),
        };
        let from = end.saturating_sub(maximum_samples);
        Ok(&values[from..end])
    }

    /// 返回规范哈希后的状态摘要。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 返回是否尚未保留任何样本。
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.instruments
            .values()
            .all(|history| history.samples.is_empty())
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
                    samples: history
                        .samples
                        .iter()
                        .copied()
                        .map(SampleDocument::from)
                        .collect(),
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
                    .samples
                    .last()
                    .is_some_and(|previous: &LiveMarketPriceSampleV1| {
                        previous.key() >= sample.key()
                    })
                {
                    return Err(codec_error(
                        "price history samples are not strictly ordered by day and tick",
                    ));
                }
                append_sample(&entry.instrument_id, &mut history, sample)?;
            }
            if instruments.insert(entry.instrument_id, history).is_some() {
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
        if decoded.encode_canonical()? != source {
            return Err(codec_error("price history JSON is not canonical"));
        }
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
    if let Some(last) = history.samples.last() {
        if last.key() > sample.key() {
            return Err(codec_error(
                "price history sample is older than the latest committed sample",
            ));
        }
        if last.key() == sample.key() {
            if *last == sample {
                return Ok(false);
            }
            history.samples.pop();
            history.chain_hashes.pop();
        }
    }
    let previous_hash = history.current_chain_hash().to_owned();
    let next_hash = next_chain_hash(instrument_id, &previous_hash, sample)?;
    history.samples.push(sample);
    history.chain_hashes.push(next_hash);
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
    Ok(writer.finish_hex())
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
}

impl From<LiveMarketPriceSampleV1> for SampleDocument {
    fn from(value: LiveMarketPriceSampleV1) -> Self {
        Self {
            day_id: value.day_id,
            tick: value.tick,
            price_raw: value.price_raw,
            market_activity_volume_units: value.market_activity_volume_units,
        }
    }
}

impl SampleDocument {
    fn into_domain(self) -> Result<LiveMarketPriceSampleV1, ApplicationError> {
        let price = Price::from_raw(self.price_raw)
            .map_err(|error| codec_error(format!("price history price is invalid: {error}")))?;
        LiveMarketPriceSampleV1::new(
            self.day_id,
            self.tick,
            price,
            self.market_activity_volume_units,
        )
    }
}

#[cfg(test)]
pub(crate) fn append_sample_for_test(
    history: &mut LiveMarketPriceHistoryV1,
    instrument_id: &str,
    sample: LiveMarketPriceSampleV1,
) -> Result<(), ApplicationError> {
    validate_instrument_id(instrument_id)?;
    append_sample(
        instrument_id,
        history
            .instruments
            .entry(instrument_id.to_owned())
            .or_default(),
        sample,
    )?;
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
}
