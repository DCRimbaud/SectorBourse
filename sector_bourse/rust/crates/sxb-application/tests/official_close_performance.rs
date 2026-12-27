//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/official_close_performance.rs
//! Crate：sxb-application
//!
//! 职责：
//!   以固定 seed、16 个标的、1,000 个游戏日和每 5 日一次历史克隆复现生产批量收盘路径，
//!   输出耗时、累计分配与最终状态哈希供优化前后逐项比较。
//!
//! 边界与不变量：
//!   输入报价在计时前构造完毕；测试只调用公开 `OfficialCloseHistoryV1` API，不写文件、游戏、
//!   存档或 JNI。分配器仅统计本测试进程向 `System` 请求的累计字节与次数。
//!
//! 已知风险：
//!   时间结果依赖当前开发机和构建配置，只作为同一环境下优化前后对照，不作为发布性能门限。
//!
//! 最近修改：2026-12-22 07:04:00 +08:00
//! SXB-RUST-FILE-HEADER:END

#![allow(unsafe_code)] // 安全性：全局分配器只转发到 System 并累加请求字节数与次数。

use std::alloc::{GlobalAlloc, Layout, System};
use std::error::Error;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Instant;
use sxb_application::OfficialCloseHistoryV1;
use sxb_market::LiquiditySnapshot;
use sxb_types::{GenerationId, Price, Quantity, RateBps};

const INSTRUMENTS: usize = 16;
const DAYS: u64 = 1_000;
const BATCH_DAYS: u64 = 5;
const PRICE_SEED: u64 = 0x5eed_2026_1222;
const EXPECTED_FINAL_STATE_HASH: &str =
    "efb0bfffed190f837923b48b4ec670d57d6fab9b908af727f62f294af7fcb92e";

static ALLOCATED_BYTES: AtomicU64 = AtomicU64::new(0);
static ALLOCATIONS: AtomicU64 = AtomicU64::new(0);

struct CountingAllocator;

unsafe impl GlobalAlloc for CountingAllocator {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        let bytes = u64::try_from(layout.size()).unwrap_or(u64::MAX);
        let _ = ALLOCATED_BYTES.fetch_add(bytes, Ordering::Relaxed);
        let _ = ALLOCATIONS.fetch_add(1, Ordering::Relaxed);
        unsafe { System.alloc(layout) }
    }

    unsafe fn dealloc(&self, pointer: *mut u8, layout: Layout) {
        unsafe { System.dealloc(pointer, layout) }
    }
}

#[global_allocator]
static GLOBAL_ALLOCATOR: CountingAllocator = CountingAllocator;

fn reset_allocation_counters() {
    ALLOCATED_BYTES.store(0, Ordering::Relaxed);
    ALLOCATIONS.store(0, Ordering::Relaxed);
}

#[ignore = "显式 16 标的 1,000 日官方收盘性能对照，按需使用 --ignored 运行"]
#[test]
fn fixed_seed_sixteen_instrument_thousand_day_batch_close_benchmark() -> Result<(), Box<dyn Error>>
{
    let days = usize::try_from(DAYS / BATCH_DAYS)?;
    let mut quotes_by_day = Vec::with_capacity(usize::try_from(DAYS)?);
    for day in 0..DAYS {
        let mut quotes = Vec::with_capacity(INSTRUMENTS);
        for instrument in 0..INSTRUMENTS {
            quotes.push(quote(day, instrument)?);
        }
        quotes_by_day.push(quotes);
    }

    reset_allocation_counters();
    let started = Instant::now();
    let mut history = OfficialCloseHistoryV1::empty()?;
    for batch in 0..days {
        let mut candidate = history.clone();
        let first_day = u64::try_from(batch)?
            .checked_mul(BATCH_DAYS)
            .ok_or("benchmark first day overflow")?;
        for offset in 0..BATCH_DAYS {
            let day = first_day
                .checked_add(offset)
                .ok_or("benchmark day overflow")?;
            let quotes = quotes_by_day
                .get(usize::try_from(day)?)
                .ok_or("benchmark quote day missing")?;
            candidate.observe_committed_quotes(quotes.iter())?;
            candidate.certify_day(day, 1)?;
        }
        history = candidate;
    }
    let elapsed = started.elapsed();
    let elapsed_nanos = u64::try_from(elapsed.as_nanos()).unwrap_or(u64::MAX);
    let allocated_bytes = ALLOCATED_BYTES.load(Ordering::Relaxed);
    let allocations = ALLOCATIONS.load(Ordering::Relaxed);

    assert_eq!(
        history.snapshot_count(),
        INSTRUMENTS * usize::try_from(DAYS)?
    );
    assert_eq!(history.state_hash(), EXPECTED_FINAL_STATE_HASH);
    history.validate()?;
    println!(
        "official-close-bench instruments={INSTRUMENTS} days={DAYS} batches={days} elapsed_ms={:.3} allocated_bytes={allocated_bytes} allocations={allocations} final_state_hash={}",
        elapsed_nanos as f64 / 1_000_000.0,
        history.state_hash()
    );
    Ok(())
}

fn quote(day: u64, instrument: usize) -> Result<LiquiditySnapshot, Box<dyn Error>> {
    let instrument_u64 = u64::try_from(instrument)?;
    let mixed = mix64(
        PRICE_SEED
            ^ day.wrapping_mul(0x9e37_79b9_7f4a_7c15)
            ^ instrument_u64.wrapping_mul(0xbf58_476d_1ce4_e5b9),
    );
    let price_raw = 100_000_i64
        .checked_add(i64::try_from(mixed.checked_rem(20_000).unwrap_or(0))?)
        .ok_or("benchmark price overflow")?;
    let snapshot_hash = hash64(mix64(mixed ^ 0x94d0_49bb_1331_11eb));
    Ok(LiquiditySnapshot::new(
        1,
        1,
        format!("equity:market-{instrument:02}"),
        0,
        day,
        GenerationId::parse("0000000001")?.to_string(),
        Price::from_raw(price_raw)?,
        Price::from_raw(price_raw.checked_sub(1).ok_or("ask underflow")?)?,
        Price::from_raw(price_raw.checked_add(1).ok_or("bid overflow")?)?,
        RateBps::from_minor_units(10)?,
        RateBps::from_minor_units(10)?,
        Quantity::from_units(1)?,
        Quantity::from_units(100)?,
        Quantity::from_units(100)?,
        Quantity::from_units(100)?,
        Quantity::from_units(0)?,
        RateBps::default(),
        RateBps::from_minor_units(100)?,
        RateBps::from_minor_units(100)?,
        RateBps::default(),
        RateBps::from_minor_units(100)?,
        1,
        "a".repeat(64),
        1,
        "b".repeat(64),
        snapshot_hash,
        "participant-open".to_owned(),
        "d".repeat(64),
        "participant-liquidity".to_owned(),
        "e".repeat(64),
        1,
    )?)
}

fn hash64(value: u64) -> String {
    let word = format!("{value:016x}");
    word.repeat(4)
}

fn mix64(mut value: u64) -> u64 {
    value = value.wrapping_add(0x9e37_79b9_7f4a_7c15);
    value = (value ^ (value >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
    value = (value ^ (value >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
    value ^ (value >> 31)
}
