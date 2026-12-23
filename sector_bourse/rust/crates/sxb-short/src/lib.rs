//! 股票空头开仓、部分回补和受限现金账本组合。
//!
//! 本 crate 把有效借券合同、成交价格、数量、费用和账户现金约束组合成不可变账本交易与空头批次。
//! 开空把卖出所得放入 `CASH_RESTRICTED_SHORT`，以毛卖出名义贷记 `SHORT_POSITION`；回补释放等额
//! 受限担保，将价差计入 `REALIZED_PNL`，费用计入 `FEE_EXPENSE`，最终差额调整 `CASH_FREE`。
//!
//! 本 crate 不执行订单、不修改借券池、不提交账本、不持久化，也不访问游戏。调用方必须在同一
//! 事务协调器中提交账本、空头批次和借券合同归还，并处理失败回滚。
//!
//! 最近修改：2026-12-07 17:58:57 +08:00

#![deny(missing_docs)]

mod short_book;
mod short_book_codec;
mod short_trade;

pub use short_book::{
    ShortBookApplyResultV1, ShortBookApplyStatusV1, ShortBookError, ShortBookErrorCode,
    ShortPositionBookV1, SHORT_BOOK_SCHEMA_VERSION,
};
pub use short_book_codec::{
    decode_short_position_book_snapshot, decode_short_position_book_snapshot_binary,
    encode_short_position_book_snapshot, encode_short_position_book_snapshot_binary,
};
pub use short_trade::{
    ShortCoverFillInputV1, ShortCoverFillPlanV1, ShortOpenFeeSourceV1, ShortOpenFillInputV1,
    ShortOpenFillPlanV1, ShortPositionLotV1, ShortTradeError, ShortTradeErrorCode,
};
