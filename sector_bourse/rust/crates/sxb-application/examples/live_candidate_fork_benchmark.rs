//! 比较 live 命令候选的 canonical snapshot/restore 旧路径与直接内存克隆新路径。
//!
//! 本基准只覆盖候选创建，不包含订单撮合、序列化或 JNI；结果用于确认 ABI handle 是否仍有
//! 不必要的全状态恢复成本。

use std::hint::black_box;
use std::time::Instant;
use sxb_application::{decode_live_cash_stock_initialize_json, LiveCashStockRuntimeV1};

const LIVE_CONFIG_FIXTURE: &str =
    include_str!("../../../fixtures/live-runtime/live-cash-stock-config-v1.json");
const WARMUP_ITERATIONS: usize = 100;
const MEASURED_ITERATIONS: usize = 1_000;
const ROUNDS: usize = 7;

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let runtime = decode_live_cash_stock_initialize_json(LIVE_CONFIG_FIXTURE)?;
    for _ in 0..WARMUP_ITERATIONS {
        black_box(snapshot_restore_fork(&runtime)?);
        black_box(runtime.clone());
    }
    let snapshot_nanos = median_nanos(|| snapshot_restore_fork(&runtime))?;
    let clone_nanos = median_nanos(|| Ok(runtime.clone()))?;
    let iterations = u128::try_from(MEASURED_ITERATIONS)?;
    let snapshot_per_iteration = snapshot_nanos
        .checked_div(iterations)
        .ok_or("benchmark iteration divisor must be positive")?;
    let clone_per_iteration = clone_nanos
        .checked_div(iterations)
        .ok_or("benchmark iteration divisor must be positive")?;
    println!(
        "snapshotRestoreNsPerFork={} memoryCloneNsPerFork={} speedup={:.2}x",
        snapshot_per_iteration,
        clone_per_iteration,
        snapshot_nanos as f64 / clone_nanos.max(1) as f64
    );
    Ok(())
}

fn snapshot_restore_fork(
    runtime: &LiveCashStockRuntimeV1,
) -> Result<LiveCashStockRuntimeV1, Box<dyn std::error::Error>> {
    let snapshot = runtime.capture_snapshot()?;
    Ok(LiveCashStockRuntimeV1::restore(snapshot)?)
}

fn median_nanos(
    operation: impl Fn() -> Result<LiveCashStockRuntimeV1, Box<dyn std::error::Error>>,
) -> Result<u128, Box<dyn std::error::Error>> {
    let mut samples = Vec::with_capacity(ROUNDS);
    for _ in 0..ROUNDS {
        let started = Instant::now();
        for _ in 0..MEASURED_ITERATIONS {
            black_box(operation()?);
        }
        samples.push(started.elapsed().as_nanos());
    }
    samples.sort_unstable();
    Ok(samples[ROUNDS / 2])
}
