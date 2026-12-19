/*
 * 职责：为成交提交协调器提供裁剪旧前缀的只读身份探测与完整记录封条比对端口。
 * 边界：只读取不可变归档；不返回旧完整记录、不发布新归档，也不修改市场或账本。
 * 失败语义：身份查询或候选分类异常时必须向上抛出并阻止提交，不得以未命中放行。
 */
package org.sectorbourse.contracts.execution.fill;

import org.sectorbourse.contracts.runtime.MutationBarrierAwareV1;

/** 已裁剪 fill 旧前缀的精确幂等查询端口。 */
public interface FillStagedCommitArchivePortV1 extends MutationBarrierAwareV1 {
  /**
   * 检测任一候选身份是否已出现在归档中。
   *
   * <p>该方法是正常新提交的快速路径，只做索引探测，不构造完整候选或声称精确匹配。
   *
   * @param journalIdempotencyKey 候选 journal 幂等键
   * @param fillId 候选成交身份
   * @param ledgerTransactionId 候选账本交易身份
   * @return 任一身份命中时为 {@code true}
   */
  boolean hasAnyIdentity(String journalIdempotencyKey, String fillId, String ledgerTransactionId);

  /**
   * 用完整候选记录核对归档中的身份绑定和摘要。
   *
   * @param candidate 由同一精确请求重建的完整已提交候选记录
   * @return 稳定匹配结论
   */
  FillStagedCommitArchiveMatchV1 classify(FillStagedCommitRecordV1 candidate);
}
