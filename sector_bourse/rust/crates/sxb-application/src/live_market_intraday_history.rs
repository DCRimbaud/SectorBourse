//! 市场日内逐笔细步轨迹历史。
//!
//! 职责：按标的和交易日保存价格路径的日内采样，提供排他游标分页、增量链式摘要、
//! 二进制差分编码与规范 JSON 兼容视图。
//! 边界：只处理已提交价格点，不推进市场、不读取游戏 API；历史不设业务总量上限，
//! 单次读取上限只约束分页返回量。
//! 失败语义：非法身份、乱序日、跳步、负价、溢出、损坏差分或规范编码漂移均 fail-closed。
//! 最近修改：2026-12-30。

use crate::live_market_price_history::empty_chain_hash;
use crate::{ApplicationError, ApplicationErrorCode, MAX_PRICE_HISTORY_READ_SAMPLES};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::fmt;
use std::sync::Arc;
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind, CanonicalWriter,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};
use sxb_types::{Price, MAX_PRICE_RAW};

const INTRADAY_HISTORY_CODEC_VERSION: u32 = 1;
const INTRADAY_STATE_HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_MARKET_INTRADAY_HISTORY_V1";
const INTRADAY_DAY_HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_MARKET_INTRADAY_DAY_V1";

fn codec_error(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::StateStore, message)
}

fn canonical_error(error: sxb_canonical::CanonicalError) -> ApplicationError {
    codec_error(error.to_string())
}

/// 一条已提交的日内路径价格样本。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct LiveMarketIntradaySampleV1 {
    day_id: u64,
    tick: u64,
    price_raw: i64,
}

impl LiveMarketIntradaySampleV1 {
    /// 创建并校验日内样本。
    pub fn new(day_id: u64, tick: u32, price: Price) -> Result<Self, ApplicationError> {
        if day_id > i64::MAX as u64 {
            return Err(codec_error("intraday sample dayId exceeds signed long"));
        }
        Ok(Self {
            day_id,
            tick: u64::from(tick),
            price_raw: price.raw(),
        })
    }

    /// 返回游戏日。
    #[must_use]
    pub const fn day_id(self) -> u64 {
        self.day_id
    }

    /// 返回日内路径步号。
    #[must_use]
    pub const fn tick(self) -> u64 {
        self.tick
    }

    /// 返回价格原始定点值。
    #[must_use]
    pub const fn price_raw(self) -> i64 {
        self.price_raw
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct IntradayHistoryBinaryDocument {
    codec_version: u32,
    instruments: Vec<IntradayInstrumentBinaryDocument>,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
struct IntradayInstrumentBinaryDocument {
    instrument_id: String,
    days: Vec<IntradayDayBinaryDocument>,
}

#[derive(Serialize, Deserialize)]
struct IntradayDayBinaryDocument {
    day_id: u64,
    start_step: u32,
    first_price_raw: i64,
    encoded_deltas: Vec<u8>,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct IntradayHistoryJsonDocument {
    codec_version: u32,
    instruments: Vec<IntradayInstrumentJsonDocument>,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct IntradayInstrumentJsonDocument {
    instrument_id: String,
    days: Vec<IntradayDayJsonDocument>,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct IntradayDayJsonDocument {
    day_id: u64,
    start_step: u32,
    prices_raw: Vec<i64>,
}

fn compute_day_hash(
    instrument_id: &str,
    previous_hash: &str,
    day_id: u64,
    start_step: u32,
    prices_raw: &[i64],
) -> Result<String, ApplicationError> {
    let day_long =
        i64::try_from(day_id).map_err(|_| codec_error("intraday dayId exceeds signed long"))?;
    let count = u32::try_from(prices_raw.len())
        .map_err(|_| codec_error("intraday day point count exceeds u32"))?;
    let mut writer = CanonicalWriter::new(INTRADAY_DAY_HASH_DOMAIN).map_err(canonical_error)?;
    writer
        .unsigned_int("version", INTRADAY_HISTORY_CODEC_VERSION)
        .map_err(canonical_error)?;
    writer.text(instrument_id).map_err(canonical_error)?;
    writer
        .hash_reference("previous", previous_hash)
        .map_err(canonical_error)?;
    writer
        .signed_long("dayId", day_long)
        .map_err(canonical_error)?;
    writer
        .unsigned_int("startStep", start_step)
        .map_err(canonical_error)?;
    writer
        .unsigned_int("pointCount", count)
        .map_err(canonical_error)?;
    for &price_raw in prices_raw {
        writer
            .signed_long("priceRaw", price_raw)
            .map_err(canonical_error)?;
    }
    Ok(writer.finish_hex())
}

fn validate_instrument_id(value: &str) -> Result<(), ApplicationError> {
    if value.is_empty() || value.len() > 128 {
        return Err(codec_error("intraday instrumentId is invalid"));
    }
    Ok(())
}

fn validate_day_id(value: u64) -> Result<(), ApplicationError> {
    if value > i64::MAX as u64 {
        return Err(codec_error("intraday dayId exceeds signed long"));
    }
    Ok(())
}

fn validate_price(price_raw: i64) -> Result<(), ApplicationError> {
    if price_raw <= 0 || price_raw > MAX_PRICE_RAW {
        return Err(codec_error("intraday price is outside the canonical range"));
    }
    Ok(())
}

fn encode_delta_bytes(prices_raw: &[i64]) -> Result<Vec<u8>, ApplicationError> {
    let Some(&first) = prices_raw.first() else {
        return Err(codec_error("intraday day has no first price"));
    };
    validate_price(first)?;
    let mut bytes = Vec::new();
    let mut previous = first;
    for &current in prices_raw.iter().skip(1) {
        validate_price(current)?;
        let signed_delta = i128::from(current)
            .checked_sub(i128::from(previous))
            .ok_or_else(|| codec_error("intraday delta overflow"))?;
        let mut value = if signed_delta >= 0 {
            (signed_delta as u128) << 1
        } else {
            signed_delta
                .unsigned_abs()
                .checked_mul(2)
                .and_then(|magnitude| magnitude.checked_sub(1))
                .ok_or_else(|| codec_error("intraday delta magnitude overflow"))?
        };
        loop {
            let mut byte = (value & 0x7f) as u8;
            value >>= 7;
            if value != 0 {
                byte |= 0x80;
            }
            bytes.push(byte);
            if value == 0 {
                break;
            }
        }
        previous = current;
    }
    Ok(bytes)
}

fn decode_delta_bytes(first_price_raw: i64, encoded: &[u8]) -> Result<Vec<i64>, ApplicationError> {
    validate_price(first_price_raw)?;
    let mut prices = vec![first_price_raw];
    let mut current = first_price_raw;
    let mut index = 0usize;
    while index < encoded.len() {
        let mut value = 0u128;
        let mut shift = 0u32;
        let mut byte_count = 0u32;
        loop {
            let byte = *encoded
                .get(index)
                .ok_or_else(|| codec_error("truncated intraday delta"))?;
            index = index
                .checked_add(1)
                .ok_or_else(|| codec_error("intraday delta cursor overflow"))?;
            byte_count = byte_count
                .checked_add(1)
                .ok_or_else(|| codec_error("intraday delta byte count overflow"))?;
            if byte_count > 10 || (byte_count == 10 && byte > 1) {
                return Err(codec_error("intraday delta exceeds u64"));
            }
            let payload = byte & 0x7f;
            if shift == 63 && payload > 1 {
                return Err(codec_error("intraday delta shift overflows u64"));
            }
            let bits = u128::from(payload)
                .checked_shl(shift)
                .ok_or_else(|| codec_error("intraday delta shift overflow"))?;
            value = value
                .checked_add(bits)
                .ok_or_else(|| codec_error("intraday delta value overflow"))?;
            if byte & 0x80 == 0 {
                if byte_count > 1 && byte == 0 {
                    return Err(codec_error("non-canonical intraday delta"));
                }
                break;
            }
            shift = shift
                .checked_add(7)
                .ok_or_else(|| codec_error("intraday delta shift overflow"))?;
            if shift >= 64 {
                return Err(codec_error("intraday delta exceeds 64 bits"));
            }
        }
        let magnitude = value >> 1;
        let signed_delta = if value & 1 == 0 {
            i128::try_from(magnitude).map_err(|_| codec_error("intraday delta overflow"))?
        } else {
            0_i128
                .checked_sub(
                    i128::try_from(
                        magnitude
                            .checked_add(1)
                            .ok_or_else(|| codec_error("intraday delta magnitude overflow"))?,
                    )
                    .map_err(|_| codec_error("intraday delta overflow"))?,
                )
                .ok_or_else(|| codec_error("intraday delta overflow"))?
        };
        let next = i128::from(current)
            .checked_add(signed_delta)
            .ok_or_else(|| codec_error("intraday price overflow"))?;
        current = i64::try_from(next).map_err(|_| codec_error("intraday price overflow"))?;
        validate_price(current)?;
        prices.push(current);
    }
    Ok(prices)
}

#[cfg(test)]
mod tests {
    use super::{
        decode_delta_bytes, encode_delta_bytes, LiveMarketIntradayHistoryV1,
        LiveMarketIntradaySampleV1,
    };
    use std::sync::Arc;
    use sxb_types::{Price, MAX_PRICE_RAW};

    fn price(raw: i64) -> Result<Price, String> {
        Price::from_raw(raw).map_err(|error| error.to_string())
    }

    fn sample_history() -> Result<LiveMarketIntradayHistoryV1, String> {
        let mut history = LiveMarketIntradayHistoryV1::empty().map_err(|e| e.to_string())?;
        for (step, raw) in [(0_u32, 100_i64), (1, 110), (2, 105)] {
            history
                .record_price("equity:alpha", 10, step, price(raw)?)
                .map_err(|e| e.to_string())?;
        }
        for (step, raw) in [(0_u32, 106_i64), (1, 112)] {
            history
                .record_price("equity:alpha", 11, step, price(raw)?)
                .map_err(|e| e.to_string())?;
        }
        history.refresh_hash().map_err(|e| e.to_string())?;
        Ok(history)
    }

    fn multi_day_history(day_count: u64) -> Result<LiveMarketIntradayHistoryV1, String> {
        let mut history = LiveMarketIntradayHistoryV1::empty().map_err(|e| e.to_string())?;
        for day_id in 0..day_count {
            history
                .record_price(
                    "equity:alpha",
                    day_id,
                    0,
                    price(
                        100_i64
                            .checked_add(i64::try_from(day_id).map_err(|_| "day id exceeds i64")?)
                            .ok_or("day price overflow")?,
                    )?,
                )
                .map_err(|e| e.to_string())?;
        }
        history.refresh_hash().map_err(|e| e.to_string())?;
        Ok(history)
    }

    #[test]
    fn preserves_all_days_pages_and_binary_roundtrip() -> Result<(), String> {
        let history = sample_history()?;
        let all = history
            .read_samples_before("equity:alpha", None, 100)
            .map_err(|e| e.to_string())?;
        assert_eq!(all.len(), 5);
        assert_eq!(
            all.iter()
                .map(|sample| (sample.day_id(), sample.tick(), sample.price_raw()))
                .collect::<Vec<_>>(),
            vec![
                (10, 0, 100),
                (10, 1, 110),
                (10, 2, 105),
                (11, 0, 106),
                (11, 1, 112)
            ]
        );
        let older = history
            .read_samples_before("equity:alpha", Some((11, 1)), 100)
            .map_err(|e| e.to_string())?;
        assert_eq!(older.len(), 4);
        assert_eq!((older[3].day_id(), older[3].tick()), (11, 0));
        let latest = history
            .read_samples_before("equity:alpha", None, 2)
            .map_err(|e| e.to_string())?;
        assert_eq!(
            latest
                .iter()
                .map(|sample| (sample.day_id(), sample.tick()))
                .collect::<Vec<_>>(),
            vec![(11, 0), (11, 1)]
        );
        let binary = history.encode_binary().map_err(|e| e.to_string())?;
        assert_eq!(
            LiveMarketIntradayHistoryV1::decode_binary(&binary).map_err(|e| e.to_string())?,
            history
        );
        let canonical = history.encode_canonical().map_err(|e| e.to_string())?;
        assert_eq!(
            LiveMarketIntradayHistoryV1::decode_canonical(&canonical).map_err(|e| e.to_string())?,
            history
        );
        Ok(())
    }

    #[test]
    fn delta_codec_roundtrips_extremes_and_rejects_bad_varints() -> Result<(), String> {
        let prices = [100_i64, MAX_PRICE_RAW, 1, MAX_PRICE_RAW - 7, 42];
        let encoded = encode_delta_bytes(&prices).map_err(|e| e.to_string())?;
        assert_eq!(
            decode_delta_bytes(prices[0], &encoded).map_err(|e| e.to_string())?,
            prices
        );
        assert!(decode_delta_bytes(100, &[0x80]).is_err());
        assert!(decode_delta_bytes(100, &[0x80, 0x00]).is_err());
        assert!(decode_delta_bytes(100, &[0xff; 11]).is_err());
        Ok(())
    }

    #[test]
    fn rejects_gaps_backwards_days_and_tampered_snapshot() -> Result<(), String> {
        let mut history = LiveMarketIntradayHistoryV1::empty().map_err(|e| e.to_string())?;
        history
            .record_price("equity:alpha", 10, 0, price(100)?)
            .map_err(|e| e.to_string())?;
        assert!(history
            .record_price("equity:alpha", 10, 2, price(101)?)
            .is_err());
        assert!(history
            .record_price("equity:alpha", 9, 0, price(99)?)
            .is_err());
        history.refresh_hash().map_err(|e| e.to_string())?;
        let mut binary = history.encode_binary().map_err(|e| e.to_string())?;
        let middle = binary.len() / 2;
        binary[middle] ^= 0x01;
        assert!(LiveMarketIntradayHistoryV1::decode_binary(&binary).is_err());
        let sample =
            LiveMarketIntradaySampleV1::new(10, 1, price(101)?).map_err(|e| e.to_string())?;
        assert_eq!((sample.day_id(), sample.tick()), (10, 1));
        Ok(())
    }

    #[test]
    fn clone_shares_completed_days_and_mutations_stay_independent() -> Result<(), String> {
        let history = multi_day_history(512)?;
        assert!(
            format!("{history:?}").len() < 1024,
            "debug output must not recursively expand the completed-day chain"
        );
        let original_hash = history.state_hash().to_owned();
        let snapshot = history.clone();
        let original_instrument = history
            .instruments
            .get("equity:alpha")
            .ok_or("original instrument is missing")?;
        let snapshot_instrument = snapshot
            .instruments
            .get("equity:alpha")
            .ok_or("snapshot instrument is missing")?;
        let shared_head = original_instrument
            .completed
            .as_ref()
            .ok_or("completed chain is missing")?
            .clone();
        let snapshot_head = snapshot_instrument
            .completed
            .as_ref()
            .ok_or("snapshot completed chain is missing")?;

        assert_eq!(history.state_hash(), original_hash);
        assert_eq!(snapshot.state_hash(), original_hash);
        assert_eq!(history, snapshot);
        assert!(
            Arc::ptr_eq(&shared_head, snapshot_head),
            "clone must share the immutable completed-day chain"
        );
        assert!(Arc::strong_count(&shared_head) >= 2);

        let mut mutated = snapshot.clone();
        mutated
            .record_price("equity:alpha", 511, 1, price(900)?)
            .map_err(|e| e.to_string())?;
        mutated.refresh_hash().map_err(|e| e.to_string())?;
        assert_eq!(
            history.last_sample("equity:alpha").map(|value| (
                value.day_id(),
                value.tick(),
                value.price_raw()
            )),
            Some((511, 0, 611))
        );
        assert_eq!(
            mutated.last_sample("equity:alpha").map(|value| (
                value.day_id(),
                value.tick(),
                value.price_raw()
            )),
            Some((511, 1, 900))
        );
        assert_eq!(history.state_hash(), original_hash);
        assert_ne!(mutated.state_hash(), original_hash);

        mutated
            .record_price("equity:alpha", 512, 0, price(901)?)
            .map_err(|e| e.to_string())?;
        mutated.refresh_hash().map_err(|e| e.to_string())?;
        mutated.validate().map_err(|e| e.to_string())?;
        history.validate().map_err(|e| e.to_string())?;
        let mutated_head = mutated
            .instruments
            .get("equity:alpha")
            .and_then(|instrument| instrument.completed.as_ref())
            .ok_or("mutated completed chain is missing")?;
        let previous = mutated_head
            .previous
            .as_ref()
            .ok_or("mutated chain lost its shared predecessor")?;
        assert!(
            Arc::ptr_eq(&shared_head, previous),
            "new day must prepend one node while preserving the shared older chain"
        );
        assert_eq!(
            history
                .instruments
                .get("equity:alpha")
                .map(|instrument| instrument.day_count),
            Some(512)
        );
        assert_eq!(
            mutated
                .instruments
                .get("equity:alpha")
                .map(|instrument| instrument.day_count),
            Some(513)
        );
        Ok(())
    }

    #[test]
    fn day_count_overflow_fails_before_mutating_the_tail() -> Result<(), String> {
        let mut history = sample_history()?;
        let instrument = history
            .instruments
            .get_mut("equity:alpha")
            .ok_or("instrument is missing")?;
        instrument.day_count = usize::MAX;
        let tail_before = instrument.tail.clone();
        let error = history
            .record_price("equity:alpha", 12, 0, price(120)?)
            .err()
            .ok_or("day count overflow must fail")?;
        assert!(error.to_string().contains("day count overflow"));
        let instrument = history
            .instruments
            .get("equity:alpha")
            .ok_or("instrument disappeared")?;
        assert_eq!(instrument.day_count, usize::MAX);
        assert_eq!(instrument.tail, tail_before);
        Ok(())
    }

    #[test]
    fn deep_completed_chain_drops_iteratively() -> Result<(), String> {
        // 两万日足以暴露默认递归 `Arc` 链析构的栈风险；这里只构造并释放，不触发全量校验。
        let history = multi_day_history(20_000)?;
        assert_eq!(
            history
                .instruments
                .get("equity:alpha")
                .map(|instrument| instrument.day_count),
            Some(20_000)
        );
        drop(history);
        Ok(())
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct IntradayDayTraceV1 {
    day_id: u64,
    start_step: u32,
    prices_raw: Vec<i64>,
    chain_hash: String,
}

/// 已完成交易日的不可变链节点。
///
/// 市场每日推进前会克隆整个 `LiveMarketStateV1`，因此已完成日必须在克隆间共享。新日开始时只把
/// 上一天尾部冻结成一个节点，`previous` 指向更早的共享链；完整历史不会被复制。
#[derive(Clone)]
struct CompletedIntradayDayNodeV1 {
    day: IntradayDayTraceV1,
    previous: Option<Arc<CompletedIntradayDayNodeV1>>,
}

impl PartialEq for CompletedIntradayDayNodeV1 {
    fn eq(&self, other: &Self) -> bool {
        // 节点相等性同样使用迭代遍历，避免快照/恢复比对在数万日历史上递归压栈。
        let mut left = Some(self);
        let mut right = Some(other);
        while let (Some(left_node), Some(right_node)) = (left, right) {
            if left_node.day != right_node.day {
                return false;
            }
            left = left_node.previous.as_deref();
            right = right_node.previous.as_deref();
        }
        left.is_none() && right.is_none()
    }
}

impl Eq for CompletedIntradayDayNodeV1 {}

impl Drop for CompletedIntradayDayNodeV1 {
    fn drop(&mut self) {
        // `Arc` 链默认会沿 `previous` 递归析构；长期存档可能有数万日，必须显式改为迭代释放。
        // 若前驱仍被其他市场候选或历史克隆共享，`try_unwrap` 会保留该节点及其更早共享链。
        let mut cursor = self.previous.take();
        while let Some(previous) = cursor {
            match Arc::try_unwrap(previous) {
                Ok(mut node) => {
                    cursor = node.previous.take();
                }
                Err(_) => break,
            }
        }
    }
}

#[derive(Clone, Default)]
struct InstrumentIntradayHistoryV1 {
    completed: Option<Arc<CompletedIntradayDayNodeV1>>,
    tail: Option<IntradayDayTraceV1>,
    day_count: usize,
}

impl PartialEq for InstrumentIntradayHistoryV1 {
    fn eq(&self, other: &Self) -> bool {
        if self.day_count != other.day_count || self.tail != other.tail {
            return false;
        }
        match (&self.completed, &other.completed) {
            (None, None) => true,
            (Some(left), Some(right)) => Arc::ptr_eq(left, right) || left == right,
            _ => false,
        }
    }
}

impl Eq for InstrumentIntradayHistoryV1 {}

impl fmt::Debug for InstrumentIntradayHistoryV1 {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        // 调试输出禁止递归展开整条 completed 链，只保留可定位恢复问题的摘要。
        formatter
            .debug_struct("InstrumentIntradayHistoryV1")
            .field("day_count", &self.day_count)
            .field("current_day", &self.tail.as_ref().map(|day| day.day_id))
            .field("current_chain_hash", &self.current_chain_hash())
            .finish()
    }
}

impl InstrumentIntradayHistoryV1 {
    fn current_chain_hash(&self) -> &str {
        if let Some(tail) = self.tail.as_ref() {
            return tail.chain_hash.as_str();
        }
        if let Some(node) = self.completed.as_deref() {
            return node.day.chain_hash.as_str();
        }
        empty_chain_hash()
    }

    /// 从新到旧遍历交易日，不复制已完成历史。
    fn days_newest_first(&self) -> IntradayDayNewestFirstIterV1<'_> {
        IntradayDayNewestFirstIterV1 {
            tail: self.tail.as_ref(),
            completed: self.completed.as_deref(),
        }
    }

    /// 返回从旧到新的已记录交易日引用，供规范编码与完整校验保持既有顺序。
    fn days_oldest_first(&self) -> Vec<&IntradayDayTraceV1> {
        let mut days = Vec::with_capacity(self.day_count);
        days.extend(self.days_newest_first());
        days.reverse();
        days
    }

    /// 按已校验的升序顺序追加一个日节点，不重新计算链式摘要。
    fn append_ordered_day(&mut self, day: IntradayDayTraceV1) -> Result<(), ApplicationError> {
        let next_count = self
            .day_count
            .checked_add(1)
            .ok_or_else(|| codec_error("intraday day count overflow"))?;
        let previous_day_id = self
            .tail
            .as_ref()
            .map(|existing| existing.day_id)
            .or_else(|| self.completed.as_deref().map(|node| node.day.day_id));
        if previous_day_id.is_some_and(|existing| day.day_id <= existing) {
            return Err(codec_error("intraday days are not strictly increasing"));
        }
        // 先完成所有可能失败的计数与顺序检查，再移动尾部，避免失败时留下半迁移结构。
        if let Some(previous_tail) = self.tail.take() {
            self.completed = Some(Arc::new(CompletedIntradayDayNodeV1 {
                day: previous_tail,
                previous: self.completed.take(),
            }));
        } else if self.completed.is_some() {
            return Err(codec_error("intraday history tail is missing"));
        }
        self.tail = Some(day);
        self.day_count = next_count;
        Ok(())
    }
}

struct IntradayDayNewestFirstIterV1<'a> {
    tail: Option<&'a IntradayDayTraceV1>,
    completed: Option<&'a CompletedIntradayDayNodeV1>,
}

impl<'a> Iterator for IntradayDayNewestFirstIterV1<'a> {
    type Item = &'a IntradayDayTraceV1;

    fn next(&mut self) -> Option<Self::Item> {
        if let Some(tail) = self.tail.take() {
            return Some(tail);
        }
        let node = self.completed?;
        self.completed = node.previous.as_deref();
        Some(&node.day)
    }
}

/// 随市场所有者持久化的全部标的日内细步轨迹历史。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiveMarketIntradayHistoryV1 {
    instruments: BTreeMap<String, InstrumentIntradayHistoryV1>,
    state_hash: String,
}

impl LiveMarketIntradayHistoryV1 {
    /// 创建空日内历史并计算规范摘要。
    pub fn empty() -> Result<Self, ApplicationError> {
        let mut value = Self {
            instruments: BTreeMap::new(),
            state_hash: String::new(),
        };
        value.refresh_hash()?;
        Ok(value)
    }

    /// 返回是否尚未记录任何标的。
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.instruments.is_empty()
    }

    pub(crate) fn instrument_count(&self) -> usize {
        self.instruments.len()
    }

    pub(crate) fn contains_instrument(&self, instrument_id: &str) -> bool {
        self.instruments.contains_key(instrument_id)
    }

    pub(crate) fn last_sample(&self, instrument_id: &str) -> Option<LiveMarketIntradaySampleV1> {
        let history = self.instruments.get(instrument_id)?;
        let day = history.tail.as_ref()?;
        let last_index = day.prices_raw.len().checked_sub(1)?;
        let offset = u32::try_from(last_index).ok()?;
        let step = day.start_step.checked_add(offset)?;
        Some(LiveMarketIntradaySampleV1 {
            day_id: day.day_id,
            tick: u64::from(step),
            price_raw: *day.prices_raw.get(last_index)?,
        })
    }

    /// 返回规范状态摘要。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 记录单标的在指定路径步提交后的最新价。
    ///
    /// 同一路径步允许因成交冲击覆盖末点；日内步号只允许连续追加或覆盖既有位置。
    pub(crate) fn record_price(
        &mut self,
        instrument_id: &str,
        day_id: u64,
        step: u32,
        price: Price,
    ) -> Result<(), ApplicationError> {
        validate_instrument_id(instrument_id)?;
        validate_day_id(day_id)?;
        validate_price(price.raw())?;
        let history = self
            .instruments
            .entry(instrument_id.to_owned())
            .or_default();
        if let Some(last) = history.tail.as_ref() {
            if last.day_id > day_id {
                return Err(codec_error("intraday day moved backwards"));
            }
            if last.day_id == day_id {
                if step < last.start_step {
                    return Err(codec_error("intraday step precedes day start step"));
                }
                let step_offset = step
                    .checked_sub(last.start_step)
                    .ok_or_else(|| codec_error("intraday step offset underflow"))?;
                let offset = usize::try_from(step_offset)
                    .map_err(|_| codec_error("intraday step offset exceeds usize"))?;
                if offset > last.prices_raw.len() {
                    return Err(codec_error("intraday step skipped a path position"));
                }
                // 同日覆盖/追加只需读取上一天链摘要；所有更早日期都留在共享 completed 链中。
                let previous_hash = match history.completed.as_deref() {
                    Some(node) => node.day.chain_hash.as_str(),
                    None => empty_chain_hash(),
                }
                .to_owned();
                let last = history
                    .tail
                    .as_mut()
                    .ok_or_else(|| codec_error("intraday tail day disappeared"))?;
                if offset == last.prices_raw.len() {
                    last.prices_raw.push(price.raw());
                    match compute_day_hash(
                        instrument_id,
                        &previous_hash,
                        day_id,
                        last.start_step,
                        &last.prices_raw,
                    ) {
                        Ok(chain_hash) => last.chain_hash = chain_hash,
                        Err(error) => {
                            // 哈希失败时撤销尾部追加，保证候选市场不会留下已改价但旧摘要的状态。
                            last.prices_raw.pop();
                            return Err(error);
                        }
                    }
                    return Ok(());
                }
                let previous_price = last.prices_raw[offset];
                last.prices_raw[offset] = price.raw();
                match compute_day_hash(
                    instrument_id,
                    &previous_hash,
                    day_id,
                    last.start_step,
                    &last.prices_raw,
                ) {
                    Ok(chain_hash) => last.chain_hash = chain_hash,
                    Err(error) => {
                        // 覆盖既有步同样失败回滚，旧价格和旧链摘要一起保留。
                        last.prices_raw[offset] = previous_price;
                        return Err(error);
                    }
                }
                return Ok(());
            }
        }
        if history.tail.is_none() && history.completed.is_some() {
            return Err(codec_error("intraday history tail is missing"));
        }
        let previous_hash = history.current_chain_hash().to_owned();
        let prices_raw = vec![price.raw()];
        let chain_hash =
            compute_day_hash(instrument_id, &previous_hash, day_id, step, &prices_raw)?;
        history.append_ordered_day(IntradayDayTraceV1 {
            day_id,
            start_step: step,
            prices_raw,
            chain_hash,
        })?;
        Ok(())
    }

    pub(crate) fn refresh_hash(&mut self) -> Result<(), ApplicationError> {
        self.state_hash = self.compute_state_hash()?;
        Ok(())
    }

    /// 从可选排他游标向前分页读取至多 `maximum_samples` 条日内样本。
    pub fn read_samples_before(
        &self,
        instrument_id: &str,
        before: Option<(u64, u64)>,
        maximum_samples: usize,
    ) -> Result<Vec<LiveMarketIntradaySampleV1>, ApplicationError> {
        if maximum_samples == 0 || maximum_samples > MAX_PRICE_HISTORY_READ_SAMPLES {
            return Err(codec_error("maximumSamples 超出单次分页读取允许范围"));
        }
        let Some(history) = self.instruments.get(instrument_id) else {
            return Ok(Vec::new());
        };
        let mut values = Vec::with_capacity(maximum_samples.min(history.day_count));
        'days: for day in history.days_newest_first() {
            for (index, price_raw) in day.prices_raw.iter().enumerate().rev() {
                let offset = u32::try_from(index)
                    .map_err(|_| codec_error("intraday point index exceeds u32"))?;
                let step = day
                    .start_step
                    .checked_add(offset)
                    .ok_or_else(|| codec_error("intraday step overflow"))?;
                if before.is_some_and(|cursor| (day.day_id, u64::from(step)) >= cursor) {
                    continue;
                }
                values.push(LiveMarketIntradaySampleV1 {
                    day_id: day.day_id,
                    tick: u64::from(step),
                    price_raw: *price_raw,
                });
                if values.len() >= maximum_samples {
                    break 'days;
                }
            }
        }
        values.reverse();
        Ok(values)
    }

    /// 验证结构、链式摘要和状态摘要。
    pub fn validate(&self) -> Result<(), ApplicationError> {
        for (instrument_id, history) in &self.instruments {
            validate_instrument_id(instrument_id)?;
            if history.tail.is_none() {
                return Err(codec_error("intraday instrument has no recorded days"));
            }
            let days = history.days_oldest_first();
            if days.len() != history.day_count {
                return Err(codec_error(
                    "intraday history day count does not match its chain",
                ));
            }
            let mut previous_hash = empty_chain_hash().to_owned();
            let mut previous_day = None;
            for day in days {
                validate_day_id(day.day_id)?;
                if previous_day.is_some_and(|value| value >= day.day_id) {
                    return Err(codec_error("intraday days are not strictly increasing"));
                }
                if day.prices_raw.is_empty() {
                    return Err(codec_error("intraday day has no price points"));
                }
                let last_offset = u32::try_from(day.prices_raw.len().saturating_sub(1))
                    .map_err(|_| codec_error("intraday day point count exceeds u32"))?;
                day.start_step
                    .checked_add(last_offset)
                    .ok_or_else(|| codec_error("intraday step range overflow"))?;
                for &price_raw in &day.prices_raw {
                    validate_price(price_raw)?;
                }
                let expected = compute_day_hash(
                    instrument_id,
                    &previous_hash,
                    day.day_id,
                    day.start_step,
                    &day.prices_raw,
                )?;
                if expected != day.chain_hash {
                    return Err(codec_error("intraday day chain hash mismatch"));
                }
                previous_hash = day.chain_hash.clone();
                previous_day = Some(day.day_id);
            }
        }
        if self.compute_state_hash()? != self.state_hash {
            return Err(codec_error("intraday history state hash mismatch"));
        }
        Ok(())
    }

    fn compute_state_hash(&self) -> Result<String, ApplicationError> {
        let mut writer =
            CanonicalWriter::new(INTRADAY_STATE_HASH_DOMAIN).map_err(canonical_error)?;
        writer
            .unsigned_int("version", INTRADAY_HISTORY_CODEC_VERSION)
            .map_err(canonical_error)?;
        let count = u32::try_from(self.instruments.len())
            .map_err(|_| codec_error("intraday instrument count exceeds u32"))?;
        writer
            .unsigned_int("instrumentCount", count)
            .map_err(canonical_error)?;
        for (instrument_id, history) in &self.instruments {
            writer.text(instrument_id).map_err(canonical_error)?;
            writer
                .hash_reference("chainHash", history.current_chain_hash())
                .map_err(canonical_error)?;
        }
        Ok(writer.finish_hex())
    }

    /// 将完整日内历史编码为版本化二进制快照；日内价格差分使用严格 ULEB128 帧。
    pub fn encode_binary(&self) -> Result<Vec<u8>, ApplicationError> {
        self.validate()?;
        let mut instruments = Vec::with_capacity(self.instruments.len());
        for (instrument_id, history) in &self.instruments {
            let days_oldest_first = history.days_oldest_first();
            let mut days = Vec::with_capacity(days_oldest_first.len());
            for day in days_oldest_first {
                let first = *day
                    .prices_raw
                    .first()
                    .ok_or_else(|| codec_error("intraday day has no first price"))?;
                days.push(IntradayDayBinaryDocument {
                    day_id: day.day_id,
                    start_step: day.start_step,
                    first_price_raw: first,
                    encoded_deltas: encode_delta_bytes(&day.prices_raw)?,
                });
            }
            instruments.push(IntradayInstrumentBinaryDocument {
                instrument_id: instrument_id.clone(),
                days,
            });
        }
        let document = IntradayHistoryBinaryDocument {
            codec_version: INTRADAY_HISTORY_CODEC_VERSION,
            instruments,
            state_hash: self.state_hash.clone(),
        };
        encode_binary_snapshot(
            BinarySnapshotKind::MarketIntradayHistory,
            &document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(|error| codec_error(error.to_string()))
    }

    /// 从版本化二进制快照恢复并复核规范编码和全部摘要。
    pub fn decode_binary(source: &[u8]) -> Result<Self, ApplicationError> {
        let document: IntradayHistoryBinaryDocument = decode_binary_snapshot(
            BinarySnapshotKind::MarketIntradayHistory,
            source,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )
        .map_err(|error| codec_error(error.to_string()))?;
        if document.codec_version != INTRADAY_HISTORY_CODEC_VERSION {
            return Err(codec_error(
                "intraday history binary codec version mismatch",
            ));
        }
        let mut instruments = BTreeMap::new();
        for entry in document.instruments {
            validate_instrument_id(&entry.instrument_id)?;
            let mut history = InstrumentIntradayHistoryV1::default();
            let mut previous_hash = empty_chain_hash().to_owned();
            let mut previous_day = None;
            for day in entry.days {
                validate_day_id(day.day_id)?;
                if previous_day.is_some_and(|value| value >= day.day_id) {
                    return Err(codec_error("intraday days are not strictly increasing"));
                }
                let prices_raw = decode_delta_bytes(day.first_price_raw, &day.encoded_deltas)?;
                let chain_hash = compute_day_hash(
                    &entry.instrument_id,
                    &previous_hash,
                    day.day_id,
                    day.start_step,
                    &prices_raw,
                )?;
                previous_hash = chain_hash.clone();
                previous_day = Some(day.day_id);
                history.append_ordered_day(IntradayDayTraceV1 {
                    day_id: day.day_id,
                    start_step: day.start_step,
                    prices_raw,
                    chain_hash,
                })?;
            }
            if instruments.insert(entry.instrument_id, history).is_some() {
                return Err(codec_error(
                    "intraday history contains duplicate instruments",
                ));
            }
        }
        let value = Self {
            instruments,
            state_hash: document.state_hash,
        };
        value.validate()?;
        if value.encode_binary()? != source {
            return Err(codec_error("intraday history binary is not canonical"));
        }
        Ok(value)
    }

    /// 将历史编码为规范 JSON，仅供市场 JSON 兼容与测试路径使用。
    pub fn encode_canonical(&self) -> Result<String, ApplicationError> {
        self.validate()?;
        let document = IntradayHistoryJsonDocument {
            codec_version: INTRADAY_HISTORY_CODEC_VERSION,
            instruments: self
                .instruments
                .iter()
                .map(|(instrument_id, history)| IntradayInstrumentJsonDocument {
                    instrument_id: instrument_id.clone(),
                    days: history
                        .days_oldest_first()
                        .into_iter()
                        .map(|day| IntradayDayJsonDocument {
                            day_id: day.day_id,
                            start_step: day.start_step,
                            prices_raw: day.prices_raw.clone(),
                        })
                        .collect(),
                })
                .collect(),
            state_hash: self.state_hash.clone(),
        };
        serde_json::to_string(&document)
            .map_err(|error| codec_error(format!("intraday JSON encoding failed: {error}")))
    }

    /// 解码规范 JSON 并复核规范重编码。
    pub fn decode_canonical(source: &str) -> Result<Self, ApplicationError> {
        let document: IntradayHistoryJsonDocument = serde_json::from_str(source)
            .map_err(|error| codec_error(format!("intraday JSON decoding failed: {error}")))?;
        if document.codec_version != INTRADAY_HISTORY_CODEC_VERSION {
            return Err(codec_error("intraday JSON codec version mismatch"));
        }
        let mut instruments = BTreeMap::new();
        for entry in document.instruments {
            validate_instrument_id(&entry.instrument_id)?;
            let mut history = InstrumentIntradayHistoryV1::default();
            let mut previous_hash = empty_chain_hash().to_owned();
            for day in entry.days {
                validate_day_id(day.day_id)?;
                if day.prices_raw.is_empty() {
                    return Err(codec_error("intraday day has no price points"));
                }
                let chain_hash = compute_day_hash(
                    &entry.instrument_id,
                    &previous_hash,
                    day.day_id,
                    day.start_step,
                    &day.prices_raw,
                )?;
                previous_hash = chain_hash.clone();
                history.append_ordered_day(IntradayDayTraceV1 {
                    day_id: day.day_id,
                    start_step: day.start_step,
                    prices_raw: day.prices_raw,
                    chain_hash,
                })?;
            }
            if instruments.insert(entry.instrument_id, history).is_some() {
                return Err(codec_error("intraday JSON contains duplicate instruments"));
            }
        }
        let value = Self {
            instruments,
            state_hash: document.state_hash,
        };
        value.validate()?;
        if value.encode_canonical()? != source {
            return Err(codec_error("intraday JSON is not canonical"));
        }
        Ok(value)
    }
}
