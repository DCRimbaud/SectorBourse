//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-orders/src/lib.rs
//! Crate：sxb-orders
//!
//! 职责：
//!   导出现金订单值、执行意图、预占、状态迁移、策略哈希、费用、排序键和内存订单 owner。
//!
//! 边界与不变量：
//!   crate 不依赖游戏、UI、文件、StateStore、JNI 或生命周期存储；只负责订单值及其 owner。
//!
//! 已知风险：
//!   当前覆盖现金、保证金多头和空头开仓委托预占；空头成交、商品、基金和高级订单执行不在本 crate。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END
#![deny(missing_docs)]

mod advanced;
mod codec;
mod commands;
mod contracts;
mod decode;
mod error;
mod event;
mod execution;
mod observation;
mod order;
mod policy;
mod quantity_rules;
mod reservation;
mod result;
mod scheduler;
mod snapshot;
mod sort;
mod store;
mod text;

pub use advanced::{
    AdvancedEvaluationV1, AdvancedOrderKindV1, AdvancedOrderSpecV1, AdvancedOrderStateV1,
    AdvancedOrderTermsV1, MarketObservationV1, TrailingStopParametersV1, TriggerLockV1,
};
pub use codec::encode_order_snapshot;
pub use commands::{
    AdvancedOrderExpiryCommandV1, AdvancedOrderMarketCommandV1, OrderCancelCommandV1,
    OrderObservationCommandV1, OrderSubmissionCommandV1,
};
pub use contracts::{
    OrderCommandStatus, OrderFillPolicy, OrderReasonCode, OrderRiskPriority, OrderStatus,
    OrderType, ReservationKind, ReservationState, TimeInForce,
};
pub use decode::{
    decode_order_snapshot, decode_order_snapshot_binary, encode_order_snapshot_binary,
};
pub use error::{OrderError, OrderErrorCode};
pub use event::OrderEventV1;
pub use execution::{
    CashFillExecutionCommandV1, CashTradingTickCommandV1, ExecutionDayTickFenceV1,
    ExecutionIntentV1, ExecutionProjectionReasonCode, FillProposalV1, PositionLotV1,
    RemainderAction, RemainderInstructionV1, RuntimeOrderFillEvidenceV1,
    RuntimeOrderSubmissionEvidenceV1,
};
pub use observation::ObservationKeyV1;
pub use order::OrderV2;
pub use policy::OrderReservationPolicyV1;
pub use quantity_rules::{
    bounded_maximum_buy_quantity, executable_quantity, is_valid_quantity, maximum_buy_quantity,
    minimum_quantity, normalize_requested_quantity, quantity_step,
};
pub use reservation::ReservationV1;
pub use result::{AdvancedExpirySweepResultV1, OcoPairResultV1, OrderResultV1};
pub use scheduler::{
    AdvancedOrderSchedulerV1, AdvancedSchedulerBoundaryCursorV1,
    AdvancedSchedulerCancellationResultV1, AdvancedSchedulerDayBoundaryCommandV1,
    AdvancedSchedulerDayBoundaryResultV1, AdvancedSchedulerObservationResultV1,
    AdvancedSchedulerOcoPairResultV1, AdvancedSchedulerStateV1, AdvancedSchedulerStreamCursorV1,
    AdvancedSchedulerTickCommandV1, AdvancedSchedulerTickReceiptV1, AdvancedSchedulerTickResultV1,
    ReservationReleaseEvidenceV1, ScheduledMarketObservationV1,
};
pub use snapshot::{OrderEventBucketV1, RuntimeCashOrderSnapshotV1};
pub use sort::OrderSortKeyV1;
pub use store::InMemoryOrderOwner;
pub use sxb_types::OrderSide;
