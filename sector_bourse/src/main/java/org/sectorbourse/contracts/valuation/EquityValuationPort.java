// 股权估值端口：从已提交公司、市场与财务证据生成估值批次。
// 实现必须使用共享聚合屏障，并保持确定性排序、质量门禁和失败原因。
package org.sectorbourse.contracts.valuation;

import java.util.List;

/** 面向内部的窄端口，用于确定性的基本面估值。 */
public interface EquityValuationPort {
  /**
   * 在该端口组合的策略下评估一家公司。
   *
   * @param input 完整的估值输入
   * @return 可审计的候选对象
   */
  EquityValuationCandidateV1 evaluate(EquityValuationInputV1 input);

  /**
   * 在同一策略下评估多家公司。
   *
   * @param inputs 完整的估值输入
   * @return 确定性的候选批次
   */
  EquityValuationBatchV1 evaluateBatch(List<EquityValuationInputV1> inputs);
}
