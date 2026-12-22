/*
 * 测试职责：锁定 Java 与 Rust 共用的 operationId/attemptId/incidentId 派生向量。
 * 边界：纯值计算，不加载 DLL、不访问游戏或存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LiveRuntimeOperationContextV1Test {
  private static final String LOGICAL_KEY = "campaign-7/order-submit/42";
  private static final String OPERATION_ID =
      "sxb-op-v1-3cef4a10f15dbbd1f32c87bc740833d501271c8222a4048ad813d21ce3c6365d";
  private static final String ATTEMPT_TWO =
      "sxb-attempt-v1-2d24374ca158112ec01d87eb6777a884bec731de6d227167217b2e52030e3251";
  private static final String INCIDENT =
      "sxb-incident-v1-cfb70989c1a9fd9d85ede7be630073fc959603fc4fb835b4834ed56176676c68";

  @Test
  void matchesRustGoldenDerivationsAndRetryContract() {
    LiveRuntimeOperationContextV1 first =
        LiveRuntimeOperationContextV1.derive(
            LiveRuntimeOperationContextV1.Origin.UI_CLICK, LOGICAL_KEY);

    assertEquals(OPERATION_ID, first.operationId());
    assertEquals(1L, first.attemptNumber());
    assertTrue(first.attemptId().startsWith("sxb-attempt-v1-"));
    assertTrue(first.incidentId().isEmpty());

    LiveRuntimeOperationContextV1 second = first.retry();
    assertEquals(OPERATION_ID, second.operationId());
    assertEquals(2L, second.attemptNumber());
    assertEquals(ATTEMPT_TWO, second.attemptId());
    assertNotEquals(first.attemptId(), second.attemptId());

    LiveRuntimeOperationContextV1 failure = first.forResult("SXB-LIVE-REQUEST");
    assertEquals(INCIDENT, failure.incidentId().orElseThrow());
    assertEquals(failure.incidentId(), second.forResult("SXB-LIVE-REQUEST").incidentId());
    assertNotEquals(
        failure.incidentId().orElseThrow(),
        first.forResult("SXB-LIVE-SUCCESS").incidentId().orElseThrow());
    failure.validateResponse("SXB-LIVE-REQUEST");
    assertThrows(IllegalArgumentException.class, () -> failure.validateResponse("SXB-LIVE-ORDER"));
  }

  @Test
  void rejectsMalformedInputsAndOverflowWithoutProducingPartialContexts() {
    assertThrows(
        NullPointerException.class, () -> LiveRuntimeOperationContextV1.derive(null, LOGICAL_KEY));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            LiveRuntimeOperationContextV1.derive(
                LiveRuntimeOperationContextV1.Origin.UI_CLICK, "contains space"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            LiveRuntimeOperationContextV1.derive(
                LiveRuntimeOperationContextV1.Origin.UI_CLICK, "中文"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            LiveRuntimeOperationContextV1.forAttempt(
                LiveRuntimeOperationContextV1.Origin.UI_CLICK, "sxb-op-v1-not-a-hash", 1L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            LiveRuntimeOperationContextV1.forAttempt(
                LiveRuntimeOperationContextV1.Origin.UI_CLICK, OPERATION_ID, 0L));

    LiveRuntimeOperationContextV1 maximum =
        LiveRuntimeOperationContextV1.forAttempt(
            LiveRuntimeOperationContextV1.Origin.UI_CLICK, OPERATION_ID, 0xffff_ffffL);
    assertThrows(IllegalStateException.class, maximum::retry);
  }
}
