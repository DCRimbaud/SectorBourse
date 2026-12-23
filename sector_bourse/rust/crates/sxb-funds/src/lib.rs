//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-funds/src/lib.rs
//! Crate：sxb-funds
//!
//! 职责：
//!   提供 Stage 5 指数基金与货币基金的纯 Rust 领域状态机、官方 NAV 记录、
//!   独立申赎订单、窗口确认、额度排队、结算意图、终止记录和严格规范化编解码。
//!
//! 边界与不变量：
//!   本 crate 不读取游戏、文件、存档、UI 或 JNI，不计算目标 NAV，不写现金、份额或账本；
//!   外部账本必须先提交，再以账本交易身份回报结算完成。所有状态变更均由确定性事件链审计。
//!
//! 已知风险：
//!   业务状态变更当前使用整本书快照克隆保证失败原子性，基金与订单数量增长后需要基准测试；
//!   认证来源只能由适配层提供，crate 自身无法验证外部认证机构或 06 终止记录的真实性。
//!
//! 最近修改：2026-12-08 23:55:00 +08:00
//! SXB-RUST-FILE-HEADER:END

#![deny(missing_docs)]

mod book;
mod codec;
mod error;
mod model;
mod order;
mod runtime;
mod runtime_codec;

pub use book::{
    FundBookV1, FundMutationOutcomeV1, FundMutationV1, FundOrderMutationV1, FundRecordPayloadV1,
    FundRecordV1, FundRuntimeMutationV1, FundSettlementPreparationV1, FundTerminationMutationV1,
    FundWindowConfirmationV1,
};
pub use codec::{
    decode_fund_book, decode_fund_book_binary, encode_fund_book, encode_fund_book_binary,
};
pub use error::{FundError, FundErrorCodeV1};
pub use model::{
    FundCalendarPolicyV1, FundDefinitionV1, FundFeePolicyV1, FundKindV1, FundNavSourceV1,
    FundQuotaPolicyV1, FundRuntimeStateV1, FundTerminationRecordV1, FundTerminationStatusV1,
    FundUnderlyingV1, FundWindowScheduleV1, OfficialNavSnapshotV1, COMPOSITE_INDEX_FUND_ID,
    FUND_SCHEMA_VERSION, MONEY_MARKET_FUND_ID,
};
pub use order::{
    FundDailyQuotaUsageV1, FundOrderRequestV1, FundOrderSideV1, FundOrderStatusV1, FundOrderV1,
    FundSettlementIntentV1,
};
pub use runtime::{
    FundNavCursorV1, FundRuntimeOwnerV1, FundServiceAdvanceV1, FUND_RUNTIME_SCHEMA_VERSION,
};
pub use runtime_codec::{
    decode_fund_runtime_snapshot, decode_fund_runtime_snapshot_binary,
    encode_fund_runtime_snapshot, encode_fund_runtime_snapshot_binary,
};
