/*
 * 职责：表示股票借券合同的稳定生命周期状态。
 * 边界：只映射 Rust persisted name，不包含状态迁移逻辑。
 * 最近修改：2026-12-08 03:30:00 +08:00
 */
package org.sectorbourse.contracts.risk;

/** 股票借券合同生命周期状态。 */
public enum StockBorrowContractStatusV1 {
  /** 合同可继续持有或被召回。 */
  ACTIVE,
  /** lender pool 已召回，等待归还或买券。 */
  RECALLED,
  /** 召回窗口结束，合同进入强制买券。 */
  BUY_IN_REQUIRED,
  /** 合同已全部归还。 */
  CLOSED
}
