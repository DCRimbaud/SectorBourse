/*
 * 测试职责：确认订单原因码解析覆盖新增触发状态，并对未知扩展值安全降级。
 * 边界：纯值解析，不加载 DLL、不读取存档。
 * 最近修改：2026-12-17。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.order.OrderReasonCode;

class LiveRuntimeOrderReasonParsingTest {
  @Test
  void takeProfitTriggeredParsesWithoutBreakingOrderSnapshot() {
    assertEquals(
        OrderReasonCode.TAKE_PROFIT_TRIGGERED,
        LiveRuntimeDomainAdapterV1.parseOrderReasonOrRecovery("TAKE_PROFIT_TRIGGERED"));
  }

  @Test
  void unknownFutureReasonFallsBackToRecoveryRequired() {
    assertEquals(
        OrderReasonCode.RECOVERY_REQUIRED,
        LiveRuntimeDomainAdapterV1.parseOrderReasonOrRecovery("FUTURE_REASON_FROM_NEWER_NATIVE"));
  }
}
