/*
 * 测试职责：验证 Rust 权威恢复失败只在当前状态对可自行恢复时才允许 UI 继续重绑。
 * 边界：纯异常分类测试，不加载 native、不访问游戏 API，也不修改运行时状态。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 保护终态恢复失败的 UI 重试策略。 */
class RustTradingAuthorityRecoveryFailureTest {
  @Test
  void terminalRecoveryFailureIsDetectedThroughTheCauseChain() {
    RustTradingAuthorityV1.RecoveryRejectedException direct =
        new RustTradingAuthorityV1.RecoveryRejectedException("stale snapshot");
    IllegalStateException wrapped =
        new IllegalStateException("authority bind", new IllegalArgumentException("outer", direct));

    assertTrue(RustTradingAuthorityV1.isTerminalRecoveryFailure(direct));
    assertTrue(RustTradingAuthorityV1.isTerminalRecoveryFailure(wrapped));
  }

  @Test
  void ordinaryFailuresRemainRetryable() {
    assertFalse(RustTradingAuthorityV1.isTerminalRecoveryFailure(null));
    assertFalse(
        RustTradingAuthorityV1.isTerminalRecoveryFailure(
            new IllegalStateException("native runtime is not ready")));
    assertFalse(
        RustTradingAuthorityV1.isTerminalRecoveryFailure(
            new IllegalArgumentException(
                "transient", new IllegalStateException("transient native load"))));
  }
}
