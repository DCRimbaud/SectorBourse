/*
 * 职责：在 Java 市场时钟已经提交后通知组合根同步 Rust 权威交易时钟。
 * 边界：只接收已启动的 CoreSessionRuntime，不读取游戏 API、不修改市场对象、不替代公司生命周期观察。
 * 失败语义：实现抛出的异常由市场时钟脚本捕获并停止本帧，HUD 不得把失败 tick 当成 Rust 成功。
 */
package org.sectorbourse.adapters.starsector.market;

import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;

/** Java 市场 tick 已提交后的窄同步回调。 */
@FunctionalInterface
public interface MarketClockMutationHookV1 {
  /** 在 Java tick 或日开盘提交后执行 Rust 时钟同步。 */
  void afterJavaMarketAdvanced(CoreSessionRuntime runtime);

  /** 返回不执行任何动作的测试/只读默认实现。 */
  static MarketClockMutationHookV1 noop() {
    return ignored -> {
      // 无操作：具体生产组合根会注入 Rust 同步回调。
    };
  }
}
