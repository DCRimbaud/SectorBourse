// 公司市场存在性状态机的五个维度，独立于观测质量与所有权评审跟踪。
// 不变量：MISSING_CANDIDATE 只有在完整缺失窗口加删除证据后才能进入 TOMBSTONE_CONFIRMED；
// REBIRTH_CANDIDATE 仅由已墓碑化标识重现触发；REPLACED 标识禁止与先前实例合并。

package org.sectorbourse.contracts.company;

/** 为单个 NPC 公司市场独立跟踪的存在维度。 */
public enum MarketExistence {
  /** 该市场存在于一个完整的观察窗口中。 */
  PRESENT,

  /** 该市场缺失，但尚未确认永久移除。 */
  MISSING_CANDIDATE,

  /** 完整的缺失窗口和删除证据已确认该墓碑状态。 */
  TOMBSTONE_CONFIRMED,

  /** 一个已墓碑化的外部市场标识重新出现，正处于重生审查中。 */
  REBIRTH_CANDIDATE,

  /** 该市场标识已被替换，不得合并到先前的实例中。 */
  REPLACED
}
