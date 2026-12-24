//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-protocol/tests/allocation_sampling.rs
//! Crate：sxb-protocol
//!
//! 职责：
//!   在独立测试二进制中挂载累计分配字节计数器，验证采样接口能记录真实 FlatBuffers 编解码分配与
//!   延迟分位数。
//!
//! 边界与不变量：
//!   测试只证明 Rust 侧调用分配；不模拟 JVM GC、JNI 堆或生产内存预算。
//!
//! 已知风险：
//!   结果为当前开发机和测试构建下的一次对抗性下降证据，不用于发布性能门限。
//!
//! 最近修改：2026-12-19 21:42:00 +08:00
//! SXB-RUST-FILE-HEADER:END

#![allow(unsafe_code)] // 安全性：全局分配器只转发到 System 并累加请求字节数。

use std::alloc::{GlobalAlloc, Layout, System};
use std::sync::atomic::{AtomicU64, Ordering};
use sxb_protocol::{
    decode_small_frame, encode_small_frame, AllocationMeter, ProtocolOperation, ProtocolSampler,
    SmallFrame,
};

static TOTAL_ALLOCATED_BYTES: AtomicU64 = AtomicU64::new(0);

struct CountingAllocator;

unsafe impl GlobalAlloc for CountingAllocator {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        let bytes = u64::try_from(layout.size()).unwrap_or(u64::MAX);
        let _ = TOTAL_ALLOCATED_BYTES.fetch_add(bytes, Ordering::Relaxed);
        unsafe { System.alloc(layout) }
    }

    unsafe fn dealloc(&self, pointer: *mut u8, layout: Layout) {
        unsafe { System.dealloc(pointer, layout) }
    }
}

#[global_allocator]
static GLOBAL_ALLOCATOR: CountingAllocator = CountingAllocator;

struct ProcessAllocationMeter;

impl AllocationMeter for ProcessAllocationMeter {
    fn total_allocated_bytes(&self) -> u64 {
        TOTAL_ALLOCATED_BYTES.load(Ordering::Relaxed)
    }
}

#[test]
fn sampler_records_real_allocations_and_percentiles() {
    let meter = ProcessAllocationMeter;
    let mut sampler = ProtocolSampler::new();
    let mut request = sxb_protocol::RequestEnvelopeV1T::default();
    request.operation = sxb_protocol::LiveOperation::CLOSE;
    request.body = sxb_protocol::OperationRequestLowT::SxbOp008CloseRequestV1(Box::default());
    let frame = SmallFrame {
        message_id: 41,
        correlation_id: 42,
        kind: 7,
        flags: 0,
        operation: sxb_protocol::LiveOperation::CLOSE,
        direction: sxb_protocol::FrameDirection::Request,
        schema_version: u32::from(sxb_protocol::SCHEMA_VERSION),
        request: Some(Box::new(request)),
        response: None,
    };

    for _ in 0..32 {
        let encoded = sampler.measure(ProtocolOperation::EncodeSmallFrame, 37, &meter, || {
            encode_small_frame(&frame)
        });
        assert!(encoded.is_ok());
        let Ok(wire) = encoded else {
            return;
        };
        let decoded = sampler.measure(
            ProtocolOperation::DecodeSmallFrame,
            wire.len(),
            &meter,
            || decode_small_frame(&wire),
        );
        assert!(matches!(decoded, Ok(ref value) if value == &frame));
    }

    assert_eq!(sampler.samples().len(), 64);
    assert!(sampler.samples().iter().all(|sample| sample.succeeded));

    let encode_summary = sampler.summary(ProtocolOperation::EncodeSmallFrame);
    assert_eq!(encode_summary.count, 32);
    assert!(encode_summary.total_allocated_bytes > 0);
    assert!(encode_summary.min_nanos <= encode_summary.p50_nanos);
    assert!(encode_summary.p50_nanos <= encode_summary.p95_nanos);
    assert!(encode_summary.p95_nanos <= encode_summary.p99_nanos);
    assert!(encode_summary.p99_nanos <= encode_summary.max_nanos);
    assert!(encode_summary.max_nanos > 0);

    let decode_summary = sampler.summary(ProtocolOperation::DecodeSmallFrame);
    assert_eq!(decode_summary.count, 32);
    assert!(decode_summary.total_allocated_bytes > 0);
    assert!(decode_summary.max_nanos > 0);
}
