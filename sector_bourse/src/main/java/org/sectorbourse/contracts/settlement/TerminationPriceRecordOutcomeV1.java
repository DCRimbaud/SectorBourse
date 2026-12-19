// 仅追加终止价格记录请求的稳定结果枚举。
// CREATED/EXISTING/DEFERRED 表示已产生记录，CONFLICT/REJECTED 表示未追加新记录。

package org.sectorbourse.contracts.settlement;

/** 一次仅追加终止价格记录请求的稳定结果。 */
public enum TerminationPriceRecordOutcomeV1 {
  /** 已追加一条新的已认证记录。 */
  CREATED,

  /** 返回了一条与先前已提交记录完全一致的记录。 */
  EXISTING,

  /** 已追加一条新的不可变延迟记录。 */
  DEFERRED,

  /** 候选记录与已提交证据发生冲突。 */
  CONFLICT,

  /** 请求在任何记录被追加之前失败。 */
  REJECTED
}
