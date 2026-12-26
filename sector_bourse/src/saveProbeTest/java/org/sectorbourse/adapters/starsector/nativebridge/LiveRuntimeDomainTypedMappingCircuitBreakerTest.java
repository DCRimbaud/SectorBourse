/*
 * 测试职责：验证熔断证据全部可选字段缺失时仍能安全完成 typed 映射。
 * 边界：只使用内存 DTO 夹具，不加载原生库、不启动游戏、不访问存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.CircuitBreakerEvidenceV1;
import sxb.protocol.SxbRiskRiskCircuitBreakerViewV1T;

class LiveRuntimeDomainTypedMappingCircuitBreakerTest {
  private static final String STATE_HASH =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  @Test
  void mapsMissingOptionalCircuitBreakerFieldsWithoutUnboxingNull() {
    SxbRiskRiskCircuitBreakerViewV1T typed = new SxbRiskRiskCircuitBreakerViewV1T();
    typed.setInstrumentId("equity:a");
    typed.setEvaluationDay(12L);
    typed.setEvaluationTick(4L);
    typed.setPolicyId("circuit-breaker-retail-v1");
    typed.setCurrentMode("NORMAL");
    LiveRuntimeDomainAdapterV1.ObservationV1 observation =
        new LiveRuntimeDomainAdapterV1.ObservationV1(
            0L, GenerationId.of(1L), 12L, 4L, 4L, STATE_HASH);

    List<CircuitBreakerEvidenceV1> evidence =
        LiveRuntimeDomainTypedMappingV1.typedCircuitBreakers(
            new SxbRiskRiskCircuitBreakerViewV1T[] {typed}, observation);

    assertEquals(1, evidence.size());
    CircuitBreakerEvidenceV1 mapped = evidence.get(0);
    assertFalse(mapped.lastTick().isPresent());
    assertFalse(mapped.lastDay().isPresent());
    assertFalse(mapped.lastAcceptedTick().isPresent());
    assertFalse(mapped.lastAcceptedRiskPriceRaw().isPresent());
    assertFalse(mapped.lastAcceptedBidRaw().isPresent());
    assertFalse(mapped.lastAcceptedAskRaw().isPresent());
    assertFalse(mapped.lastObservedPriceRaw().isPresent());
    assertFalse(mapped.currentDayReferencePriceRaw().isPresent());
    assertFalse(mapped.latestRecentMoveBpsRaw().isPresent());
    assertFalse(mapped.pausedUntilTick().isPresent());
    assertFalse(mapped.dailyLimitDay().isPresent());
    assertFalse(mapped.cooldownUntilDay().isPresent());
  }
}
