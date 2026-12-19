/*
 * 职责：定义 UI 读取股票借券池容量的只读端口。
 * 边界：只读已提交池和合同，不创建订单、预占、合同或账本状态。
 * 线程/生命周期：实现必须遵循所属交易会话的 owner-thread 和关闭语义。
 * 最近修改：2026-12-08 03:30:00 +08:00
 */
package org.sectorbourse.contracts.runtime;

import java.util.List;
import org.sectorbourse.contracts.risk.StockBorrowPoolViewV1;

/** 股票借券池只读端口。 */
public interface CashTradingBorrowReadPortV1 {
  /**
   * 读取借券池和可见合同。
   *
   * @param accountId 可选账户过滤；空值表示全部账户
   * @param instrumentId 可选标的过滤；空值表示全部标的
   * @return 已提交借券池视图
   */
  List<StockBorrowPoolViewV1> readBorrowPools(String accountId, String instrumentId);
}
