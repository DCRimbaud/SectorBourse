// 枚举：针对单次 StateStore 写入的显式分支切换意图。
// ORDINARY 保留活动分支标识，SAVE_AS 必须分配新分支标识并保留起始基线。

package org.sectorbourse.contracts.persistence;

/** 针对单次 StateStore 写入的显式分支切换意图。 */
public enum SaveWriteModeV1 {
  /** 必须保留活动分支标识的普通保存。 */
  ORDINARY,

  /** 复制式保存，必须分配新的分支标识，同时保留起始基线。 */
  SAVE_AS
}
