/*
 * 测试职责：验证结构化停产成本提供者注册表的生命周期与原始来源采集边界。
 * 边界：只使用代理与不可变观察值，不启动游戏或访问正式存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

class StarsectorIndustryDisruptionObservationTest {
  @Test
  void registryRejectsInvalidAndDuplicateSourceIds() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorIndustryDisruptionEvidenceRegistryV1.register(
                "bad source", ignored -> StarsectorIndustryDisruptionEvidenceV1.empty()));
    StarsectorIndustryDisruptionEvidenceRegistryV1.RegistrationV1 registration =
        StarsectorIndustryDisruptionEvidenceRegistryV1.register(
            "test.industry-costs.duplicate",
            ignored -> StarsectorIndustryDisruptionEvidenceV1.empty());
    try {
      assertThrows(
          IllegalStateException.class,
          () ->
              StarsectorIndustryDisruptionEvidenceRegistryV1.register(
                  "test.industry-costs.duplicate",
                  ignored -> StarsectorIndustryDisruptionEvidenceV1.empty()));
    } finally {
      registration.close();
    }
  }

  @Test
  void registryCollectsRawCandidatesWithoutDecidingConflictInJava() {
    StarsectorIndustryDisruptionEvidenceRegistryV1.RegistrationV1 first =
        StarsectorIndustryDisruptionEvidenceRegistryV1.register(
            "test.industry-costs.a",
            ignored ->
                StarsectorIndustryDisruptionEvidenceV1.of(
                    OptionalLong.of(100L), OptionalLong.of(200L)));
    try {
      List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1> single =
          StarsectorIndustryDisruptionEvidenceRegistryV1.resolve(null);
      assertEquals(1, single.size());
      assertEquals("test.industry-costs.a", single.get(0).sourceId());
      assertTrue(single.get(0).available());
      assertEquals(OptionalLong.of(100L), single.get(0).evidence().permanentDamageMinorUnits());
      assertEquals(OptionalLong.of(200L), single.get(0).evidence().restartCostMinorUnits());

      StarsectorIndustryDisruptionEvidenceRegistryV1.RegistrationV1 second =
          StarsectorIndustryDisruptionEvidenceRegistryV1.register(
              "test.industry-costs.b",
              ignored ->
                  StarsectorIndustryDisruptionEvidenceV1.of(
                      OptionalLong.of(101L), OptionalLong.of(200L)));
      try {
        List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1> conflicted =
            StarsectorIndustryDisruptionEvidenceRegistryV1.resolve(null);
        assertEquals(2, conflicted.size());
        assertEquals(
            OptionalLong.of(100L), conflicted.get(0).evidence().permanentDamageMinorUnits());
        assertEquals(
            OptionalLong.of(101L), conflicted.get(1).evidence().permanentDamageMinorUnits());
        assertEquals(OptionalLong.of(200L), conflicted.get(1).evidence().restartCostMinorUnits());
      } finally {
        second.close();
      }
    } finally {
      first.close();
    }

    StarsectorIndustryDisruptionEvidenceRegistryV1.RegistrationV1 failing =
        StarsectorIndustryDisruptionEvidenceRegistryV1.register(
            "test.industry-costs.failure",
            ignored -> {
              throw new IllegalStateException("structured provider failed");
            });
    try {
      List<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1> unavailable =
          StarsectorIndustryDisruptionEvidenceRegistryV1.resolve(null);
      assertEquals(1, unavailable.size());
      assertFalse(unavailable.get(0).available());
      assertFalse(unavailable.get(0).evidence().permanentDamageMinorUnits().isPresent());
      assertFalse(unavailable.get(0).evidence().restartCostMinorUnits().isPresent());
    } finally {
      failing.close();
    }
  }
}
