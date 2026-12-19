//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-protocol/src/sampling.rs
//! Crate：sxb-protocol
//!
//! 职责：
//!   提供单 owner 的协议操作采样接口，把外部分配计数器与单调时钟结合，记录每次编码/解码/分片
//!   操作的分配字节、耗时和成功状态，并按操作汇总 P50/P95/P99。
//!
//! 边界与不变量：
//!   AllocationMeter 返回累计分配字节而非当前堆占用；采样器不拥有分配器，不把推测值冒充 JNI、
//!   GC 或堆峰值。采样记录仅在调用方持有 &mut self 时追加。
//!
//! 已知风险：
//!   Java GC、JVM 堆峰值和真实 JNI DirectByteBuffer 分配仍需 Java 侧仪表接入；当前只定义可注入
//!   接口和纯 Rust 分配/耗时聚合。
//!
//! 最近修改：2026-12-19 21:37:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::ProtocolError;
use std::time::Instant;

/// 累计分配字节计数器。
///
/// 实现可以从全局分配器、JNI 适配层或 Java `ThreadMXBean` 读取值；返回值的单调增量由采样器计算。
pub trait AllocationMeter {
    /// 返回进程或作用域从启动至今累计请求的分配字节数。
    fn total_allocated_bytes(&self) -> u64;
}

/// 需要测量分配与耗时的协议操作。
#[derive(Clone, Copy, Debug, Eq, Hash, PartialEq)]
pub enum ProtocolOperation {
    /// 编码握手。
    EncodeHandshake,
    /// 解码握手。
    DecodeHandshake,
    /// 编码小帧。
    EncodeSmallFrame,
    /// 解码小帧。
    DecodeSmallFrame,
    /// 编码单个分片。
    EncodePayloadFragment,
    /// 解码单个分片。
    DecodePayloadFragment,
    /// 把大载荷拆成分片。
    FragmentPayload,
    /// 重组分片。
    ReassemblePayload,
}

/// 一次协议操作的样本。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ProtocolSample {
    /// 被测量的操作。
    pub operation: ProtocolOperation,
    /// 操作期间累计分配器增加的字节数。
    pub allocated_bytes: u64,
    /// 操作耗时纳秒数。
    pub elapsed_nanos: u64,
    /// 调用方提供的输入字节数。
    pub input_bytes: usize,
    /// 操作是否成功返回。
    pub succeeded: bool,
}

/// 某一协议操作的延迟与分配汇总。
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct LatencySummary {
    /// 样本数量。
    pub count: usize,
    /// 最小耗时纳秒数。
    pub min_nanos: u64,
    /// 最近秩 P50 耗时纳秒数。
    pub p50_nanos: u64,
    /// 最近秩 P95 耗时纳秒数。
    pub p95_nanos: u64,
    /// 最近秩 P99 耗时纳秒数。
    pub p99_nanos: u64,
    /// 最大耗时纳秒数。
    pub max_nanos: u64,
    /// 所有样本累计分配字节数。
    pub total_allocated_bytes: u64,
}

/// 协议分配与耗时采样器。
#[derive(Debug, Default)]
pub struct ProtocolSampler {
    samples: Vec<ProtocolSample>,
}

impl ProtocolSampler {
    /// 创建空采样器。
    #[must_use]
    pub fn new() -> Self {
        Self::default()
    }

    /// 测量一次协议操作，并在返回结果前记录样本。
    pub fn measure<T, F>(
        &mut self,
        operation: ProtocolOperation,
        input_bytes: usize,
        meter: &dyn AllocationMeter,
        action: F,
    ) -> Result<T, ProtocolError>
    where
        F: FnOnce() -> Result<T, ProtocolError>,
    {
        let allocated_before = meter.total_allocated_bytes();
        let started = Instant::now();
        let result = action();
        let elapsed = started.elapsed();
        let allocated_after = meter.total_allocated_bytes();

        let elapsed_nanos = u64::try_from(elapsed.as_nanos()).unwrap_or(u64::MAX);
        self.samples.push(ProtocolSample {
            operation,
            allocated_bytes: allocated_after.saturating_sub(allocated_before),
            elapsed_nanos,
            input_bytes,
            succeeded: result.is_ok(),
        });
        result
    }

    /// 返回全部已记录样本。
    #[must_use]
    pub fn samples(&self) -> &[ProtocolSample] {
        &self.samples
    }

    /// 清空样本但保留采样器。
    pub fn clear(&mut self) {
        self.samples.clear();
    }

    /// 汇总指定操作的样本。
    #[must_use]
    pub fn summary(&self, operation: ProtocolOperation) -> LatencySummary {
        let mut latencies = self
            .samples
            .iter()
            .filter(|sample| sample.operation == operation)
            .map(|sample| sample.elapsed_nanos)
            .collect::<Vec<_>>();
        if latencies.is_empty() {
            return LatencySummary::default();
        }
        latencies.sort_unstable();

        let total_allocated_bytes = self
            .samples
            .iter()
            .filter(|sample| sample.operation == operation)
            .fold(0u64, |total, sample| {
                total.saturating_add(sample.allocated_bytes)
            });

        LatencySummary {
            count: latencies.len(),
            min_nanos: latencies.first().copied().unwrap_or(0),
            p50_nanos: percentile(&latencies, 50),
            p95_nanos: percentile(&latencies, 95),
            p99_nanos: percentile(&latencies, 99),
            max_nanos: latencies.last().copied().unwrap_or(0),
            total_allocated_bytes,
        }
    }
}

fn percentile(sorted: &[u64], percentile_value: u128) -> u64 {
    if sorted.is_empty() {
        return 0;
    }
    let length = u128::try_from(sorted.len()).unwrap_or(u128::MAX);
    let rank = length.saturating_mul(percentile_value).saturating_add(99) / 100;
    let zero_based = rank.saturating_sub(1);
    let index = usize::try_from(zero_based).unwrap_or(usize::MAX);
    sorted.get(index).copied().unwrap_or(0)
}
