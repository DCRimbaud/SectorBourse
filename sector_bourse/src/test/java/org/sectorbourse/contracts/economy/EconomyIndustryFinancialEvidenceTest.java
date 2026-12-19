// 锁定行业观察证据契约：旧构造路径缺失的财务指标必须保持未知而非补零。
// 规范哈希绑定行业种类、生命周期证据与收入/维护/中断指标，任一变化即哈希变化。
// 本地化显示名不得影响业务观察哈希，保证跨语言证据可比。
// 失败诊断方向：哈希对无关字段敏感或对财务字段不敏感时立即报错。

package org.sectorbourse.contracts.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collections;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/** 测试保留的源类型、生命周期、财务以及区域设置隔离的行业证据。 */
class EconomyIndustryFinancialEvidenceTest {
  @Test
  void legacyConstructorKeepsMetricsUnknownInsteadOfInventingZeroes() {
    EconomyIndustryObservationV1 observation = legacyObservation();

    assertEquals(EconomyIndustryKindV1.INDUSTRY, observation.kind());
    assertEquals(
        EconomyIndustryOperationalEvidenceV1.npcOperating(), observation.operationalEvidence());
    assertFalse(observation.incomeMinorUnits().isPresent());
    assertFalse(observation.upkeepMinorUnits().isPresent());
    assertFalse(observation.disruptedDaysMilli().isPresent());
  }

  @Test
  void canonicalHashBindsKindLifecycleAndFinancialEvidence() {
    EconomyIndustryObservationV1 base =
        evidence(
            "Heavy Industry",
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            10L,
            4L,
            0L);
    EconomyIndustryObservationV1 kind =
        evidence(
            "Heavy Industry",
            EconomyIndustryKindV1.STRUCTURE,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            10L,
            4L,
            0L);
    EconomyIndustryObservationV1 income =
        evidence(
            "Heavy Industry",
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            11L,
            4L,
            0L);
    EconomyIndustryObservationV1 upkeep =
        evidence(
            "Heavy Industry",
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            10L,
            5L,
            0L);
    EconomyIndustryObservationV1 disruption =
        evidence(
            "Heavy Industry",
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            10L,
            4L,
            1L);
    EconomyIndustryObservationV1 playerOwned =
        evidence(
            "Heavy Industry",
            EconomyIndustryKindV1.INDUSTRY,
            new EconomyIndustryOperationalEvidenceV1(true, true, false, false, false),
            10L,
            4L,
            0L);

    assertNotEquals(base.observationHash(), kind.observationHash());
    assertNotEquals(base.observationHash(), income.observationHash());
    assertNotEquals(base.observationHash(), upkeep.observationHash());
    assertNotEquals(base.observationHash(), disruption.observationHash());
    assertNotEquals(base.observationHash(), playerOwned.observationHash());
  }

  @Test
  void localizedDisplayNameDoesNotChangeBusinessObservationHash() {
    EconomyIndustryObservationV1 english =
        evidence(
            "Heavy Industry",
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            10L,
            4L,
            0L);
    EconomyIndustryObservationV1 chinese =
        evidence(
            "重工业",
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            10L,
            4L,
            0L);

    assertEquals(english.observationHash(), chinese.observationHash());
  }

  @Test
  void explicitPermanentDamageAndRestartCostBindHashWithoutChangingLegacyEvidence() {
    EconomyIndustryObservationV1 legacy =
        evidence(
            "Heavy Industry",
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            10L,
            4L,
            0L);
    EconomyIndustryObservationV1 explicitlyAbsent =
        withCosts(OptionalLong.empty(), OptionalLong.empty());
    EconomyIndustryObservationV1 structured =
        withCosts(OptionalLong.of(500L), OptionalLong.of(300L));

    assertEquals(legacy.observationHash(), explicitlyAbsent.observationHash());
    assertNotEquals(legacy.observationHash(), structured.observationHash());
    assertEquals(OptionalLong.of(500L), structured.permanentDamageMinorUnits());
    assertEquals(OptionalLong.of(300L), structured.restartCostMinorUnits());
    assertThrows(
        IllegalArgumentException.class,
        () -> withCosts(OptionalLong.of(-1L), OptionalLong.empty()));
  }

  private static EconomyIndustryObservationV1 legacyObservation() {
    return new EconomyIndustryObservationV1(
        "market",
        "hegemony",
        "heavy-industry",
        Optional.of("Heavy Industry"),
        OptionalLong.empty(),
        Collections.<String>emptyList(),
        Collections.<String>emptyList(),
        Collections.emptyList());
  }

  private static EconomyIndustryObservationV1 evidence(
      String displayName,
      EconomyIndustryKindV1 kind,
      EconomyIndustryOperationalEvidenceV1 operationalEvidence,
      long income,
      long upkeep,
      long disruption) {
    return new EconomyIndustryObservationV1(
        "market",
        "hegemony",
        "heavy-industry",
        Optional.of(displayName),
        OptionalLong.empty(),
        kind,
        operationalEvidence,
        OptionalLong.of(income),
        OptionalLong.of(upkeep),
        OptionalLong.of(disruption),
        Collections.<String>emptyList(),
        Collections.<String>emptyList(),
        Collections.emptyList());
  }

  private static EconomyIndustryObservationV1 withCosts(
      OptionalLong permanentDamageMinorUnits, OptionalLong restartCostMinorUnits) {
    return new EconomyIndustryObservationV1(
        "market",
        "hegemony",
        "heavy-industry",
        Optional.of("Heavy Industry"),
        OptionalLong.empty(),
        EconomyIndustryKindV1.INDUSTRY,
        EconomyIndustryOperationalEvidenceV1.npcOperating(),
        OptionalLong.of(10L),
        OptionalLong.of(4L),
        OptionalLong.of(0L),
        Collections.<String>emptyList(),
        Collections.<String>emptyList(),
        Collections.emptyList(),
        permanentDamageMinorUnits,
        restartCostMinorUnits);
  }
}
