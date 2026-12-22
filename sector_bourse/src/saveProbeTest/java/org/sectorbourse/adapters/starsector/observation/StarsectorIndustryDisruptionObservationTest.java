/*
 * 测试职责：验证结构化停产成本提供者注册表的合并、冲突与失败边界。
 * 边界：只使用代理与不可变观察值，不启动游戏或访问正式存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

class StarsectorIndustryDisruptionObservationTest {
  @Test
  void registryMergesAgreeingProvidersAndFailsClosedOnConflictOrFailure() {
    StarsectorIndustryDisruptionEvidenceRegistryV1.RegistrationV1 first =
        StarsectorIndustryDisruptionEvidenceRegistryV1.register(
            "test.industry-costs.a",
            ignored ->
                StarsectorIndustryDisruptionEvidenceV1.of(
                    OptionalLong.of(100L), OptionalLong.of(200L)));
    try {
      StarsectorIndustryDisruptionEvidenceV1 single =
          StarsectorIndustryDisruptionEvidenceRegistryV1.resolve(null);
      assertEquals(OptionalLong.of(100L), single.permanentDamageMinorUnits());
      assertEquals(OptionalLong.of(200L), single.restartCostMinorUnits());

      StarsectorIndustryDisruptionEvidenceRegistryV1.RegistrationV1 second =
          StarsectorIndustryDisruptionEvidenceRegistryV1.register(
              "test.industry-costs.b",
              ignored ->
                  StarsectorIndustryDisruptionEvidenceV1.of(
                      OptionalLong.of(101L), OptionalLong.of(200L)));
      try {
        StarsectorIndustryDisruptionEvidenceV1 conflicted =
            StarsectorIndustryDisruptionEvidenceRegistryV1.resolve(null);
        assertFalse(conflicted.permanentDamageMinorUnits().isPresent());
        assertEquals(OptionalLong.of(200L), conflicted.restartCostMinorUnits());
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
      StarsectorIndustryDisruptionEvidenceV1 unavailable =
          StarsectorIndustryDisruptionEvidenceRegistryV1.resolve(null);
      assertFalse(unavailable.permanentDamageMinorUnits().isPresent());
      assertFalse(unavailable.restartCostMinorUnits().isPresent());
    } finally {
      failing.close();
    }
  }
}
