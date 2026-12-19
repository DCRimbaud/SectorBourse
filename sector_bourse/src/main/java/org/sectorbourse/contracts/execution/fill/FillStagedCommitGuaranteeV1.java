// 枚举单个暂存填充结果的显式证据范围。
// 当前仅有 IN_PROCESS_LOGICAL_ONLY：普通进程内失败已测试，进程被杀与 Save 恢复视为 NOT_MEASURED。

package org.sectorbourse.contracts.execution.fill;

/** 针对单个暂存填充结果的显式证据范围。 */
public enum FillStagedCommitGuaranteeV1 {
  /** 普通进程内失败已测试，但进程被杀和 Save 恢复为 NOT_MEASURED。 */
  IN_PROCESS_LOGICAL_ONLY
}
