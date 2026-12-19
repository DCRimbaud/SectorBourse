// 最终发布边界之前注入普通失败的测试接缝接口。
// check 按给定故障点抛出运行时异常，仅用于测试，生产实现应为空操作。

package org.sectorbourse.contracts.execution.fill;

/** 在最终发布边界之前用于普通失败的测试接缝。 */
public interface FillStagedCommitFaultInjectorV1 {
  /**
   * 抛出运行时异常以注入最终发布前的失败。
   *
   * @param point 当前最终发布前的故障点
   */
  void check(FillStagedCommitFaultPointV1 point);
}
