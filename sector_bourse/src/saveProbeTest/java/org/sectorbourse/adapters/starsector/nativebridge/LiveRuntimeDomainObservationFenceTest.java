/*
 * 测试职责：验证侧域 mutation 的 sequence 与 committed state hash 栅栏。
 * 边界：只使用内存 observation 夹具，不加载原生库、不启动游戏、不访问存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.persistence.GenerationId;

class LiveRuntimeDomainObservationFenceTest {
  private static final String HASH_A = "a".repeat(64);
  private static final String HASH_B = "b".repeat(64);

  @Test
  void acceptsCommittedMutationAndUnchangedReplay() {
    LiveRuntimeDomainAdapterV1.ObservationV1 before = observation(4L, HASH_A, 10L, 2L);
    LiveRuntimeDomainAdapterV1.ObservationV1 changed = observation(5L, HASH_B, 10L, 2L);
    assertDoesNotThrow(
        () ->
            LiveRuntimeDomainAdapterV1.requireCatalogMutationObservation(
                before, changed, true, 4L));
    assertDoesNotThrow(
        () ->
            LiveRuntimeDomainAdapterV1.requireCatalogMutationObservation(
                before, observation(5L, HASH_B, 10L, 2L), false, 4L));
    assertDoesNotThrow(
        () ->
            LiveRuntimeDomainAdapterV1.requireCatalogMutationObservation(
                before, observation(4L, HASH_A, 10L, 2L), false, 4L));
  }

  @Test
  void rejectsStateHashAndClockViolations() {
    LiveRuntimeDomainAdapterV1.ObservationV1 before = observation(4L, HASH_A, 10L, 2L);
    assertThrows(
        RuntimeException.class,
        () ->
            LiveRuntimeDomainAdapterV1.requireCatalogMutationObservation(
                before, observation(5L, HASH_A, 10L, 2L), true, 4L));
    assertThrows(
        RuntimeException.class,
        () ->
            LiveRuntimeDomainAdapterV1.requireCatalogMutationObservation(
                before, observation(4L, HASH_B, 10L, 2L), false, 4L));
    assertThrows(
        RuntimeException.class,
        () ->
            LiveRuntimeDomainAdapterV1.requireCatalogMutationObservation(
                before, observation(5L, HASH_B, 11L, 2L), true, 4L));
  }

  private static LiveRuntimeDomainAdapterV1.ObservationV1 observation(
      long sequence, String hash, long day, long tick) {
    return new LiveRuntimeDomainAdapterV1.ObservationV1(
        sequence, GenerationId.of(1L), day, tick, tick, hash);
  }
}
