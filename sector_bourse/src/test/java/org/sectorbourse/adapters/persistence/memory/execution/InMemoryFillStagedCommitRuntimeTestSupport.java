/*
 * 测试职责：为确定性 tick 测试替换 fill runtime 的已提交市场引用。
 * 边界：仅测试源集可用；替换入口不进入生产 API，也不绕过闭包校验。
 */
package org.sectorbourse.adapters.persistence.memory.execution;

import java.util.Objects;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;

/** 仅测试使用、访问内存 fill runtime 持有已提交市场引用的入口。 */
public final class InMemoryFillStagedCommitRuntimeTestSupport {
  private InMemoryFillStagedCommitRuntimeTestSupport() {}

  /**
   * 为确定性 tick 设置替换已提交市场组合。
   *
   * @param runtime 待替换已提交市场状态的 runtime
   * @param state 精确下一已提交市场组合
   * @throws NullPointerException 参数为 {@code null} 时抛出
   */
  public static void replaceMarketState(
      InMemoryFillStagedCommitRuntime runtime, FillStagedCommitMarketStateV1 state) {
    Objects.requireNonNull(runtime, "runtime").replaceMarketStateForTest(state);
  }
}
