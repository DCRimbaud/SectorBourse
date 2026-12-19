// 终止流动性报价的窄只读端口，仅暴露按稳定 quoteId 加载已提交报价的能力。
// 返回 Optional，报价不存在或不可用时为空；调用方不得据此推断报价状态。
// 继承 MutationBarrierAwareV1，读取前须确认变更围栏，避免读到过期代次数据。

package org.sectorbourse.contracts.settlement;

import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/** 已提交的 03 拥有的终止流动性报价的窄只读数据源。 */
public interface TerminationLiquidityQuotePort extends MutationBarrierAwareV1 {
  /**
   * 按其稳定标识加载一条已提交的报价。
   *
   * @param quoteId 稳定报价标识
   * @return 已提交的报价，不可用时为空
   */
  java.util.Optional<TerminationLiquidityQuoteV1> quote(String quoteId);
}
