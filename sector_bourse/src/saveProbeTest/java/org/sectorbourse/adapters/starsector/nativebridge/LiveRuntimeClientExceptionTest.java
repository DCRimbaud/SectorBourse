/*
 * 职责：验证 live runtime 异常只消费 Rust 错误契约，防止 Java 按诊断码重新分类。
 * 边界：只检查稳定诊断码语义，不加载 DLL、不访问游戏对象或存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.order.OrderReasonCode;

class LiveRuntimeClientExceptionTest {

  @Test
  void hostStateFenceRemainsRecoverableAndCarriesDomainReason() {
    LiveRuntimeClientException failure =
        exception("SXB-JAVA-LIVE-STATE-FENCE", LiveRuntimeErrorContractV1.hostStateFence());
    assertTrue(failure.isRecoverableCommandFailure());
    assertTrue(failure.retryable());
    assertEquals("ERROR", failure.severity());
    assertEquals("RECOVERABLE", failure.recoverability());
    assertEquals("sxb.error.ui.stale_snapshot", failure.playerMessageKey());
    assertEquals(OrderReasonCode.STALE_VERSION, failure.orderReasonCode().orElseThrow());
    assertTrue(failure.operationId().startsWith("sxb-host-"));
  }

  @Test
  void remoteContractAloneControlsRecoveryWithoutCodeSwitch() {
    LiveRuntimeErrorContractV1 recoverable =
        new LiveRuntimeErrorContractV1(
            LiveRuntimeErrorContractV1.Severity.ERROR,
            LiveRuntimeErrorContractV1.Recoverability.RECOVERABLE,
            false,
            "sxb.error.ui.read_failed",
            "sxb-op-0000000000000001",
            OrderReasonCode.INSUFFICIENT_MARGIN.name());
    LiveRuntimeErrorContractV1 fatal =
        new LiveRuntimeErrorContractV1(
            LiveRuntimeErrorContractV1.Severity.CRITICAL,
            LiveRuntimeErrorContractV1.Recoverability.FATAL,
            false,
            "sxb.error.ui.recovery_required",
            "sxb-op-0000000000000002",
            null);

    assertTrue(exception("SXB-LIVE-COMMAND", recoverable).isRecoverableCommandFailure());
    assertFalse(exception("SXB-LIVE-COMMAND", fatal).isRecoverableCommandFailure());
    assertEquals(
        OrderReasonCode.INSUFFICIENT_MARGIN,
        exception("SXB-LIVE-COMMAND", recoverable).orderReasonCode().orElseThrow());
  }

  private static LiveRuntimeClientException exception(
      String diagnosticCode, LiveRuntimeErrorContractV1 contract) {
    return new LiveRuntimeClientException(diagnosticCode, "", null, null, null, contract);
  }
}
