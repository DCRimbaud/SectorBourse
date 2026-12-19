/*
 * 职责：定义 UI 读取股票空头开仓经济预览的只读端口。
 * 边界：只读取报价、借券、费用和风险容量，不创建订单、借券合同或账本状态。
 * 线程/生命周期：实现必须遵循所属交易会话的 owner-thread 和关闭语义。
 * 最近修改：2026-12-08 03:55:00 +08:00
 */
package org.sectorbourse.contracts.runtime;

import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;

/** 股票空头开仓只读预览端口。 */
public interface CashTradingShortPreviewReadPortV1 {
  /**
   * 预览一笔 SELL 空头开仓，不改变运行时。
   *
   * @param command 已验证订单意图
   * @return 空头经济预览
   */
  default StockShortPreviewV1 previewOpenShort(OrderSubmissionCommandV1 command) {
    throw new UnsupportedOperationException("short preview is not available");
  }
}
