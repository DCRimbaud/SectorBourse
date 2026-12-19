/*
 * 职责：承载单个产业设施参与停产现金流估值的最小不可变证据。
 * 边界：不读取游戏 API、不猜测缺失收入/期限/损失金额；永久损伤和重启成本只能显式提供。
 * 失败语义：设施标识为空或任一已知金额为负时拒绝构造。
 */
package org.sectorbourse.contracts.economy;

import java.util.Objects;
import java.util.OptionalLong;

/** 单个设施的期限化停产估值输入证据。 */
public final class IndustryDisruptionFacilityEvidenceV1 {
  private final String facilityId;
  private final OptionalLong monthlyIncomeMinorUnits;
  private final OptionalLong remainingDisruptedDaysMilli;
  private final OptionalLong permanentDamageMinorUnits;
  private final OptionalLong restartCostMinorUnits;
  private final boolean functional;
  private final boolean disrupted;

  private IndustryDisruptionFacilityEvidenceV1(
      String facilityId,
      OptionalLong monthlyIncomeMinorUnits,
      OptionalLong remainingDisruptedDaysMilli,
      OptionalLong permanentDamageMinorUnits,
      OptionalLong restartCostMinorUnits,
      boolean functional,
      boolean disrupted) {
    this.facilityId = EconomyContractText.requireIdentifier(facilityId, "facilityId");
    this.monthlyIncomeMinorUnits =
        requireOptionalNonNegative(monthlyIncomeMinorUnits, "monthlyIncomeMinorUnits");
    this.remainingDisruptedDaysMilli =
        requireOptionalNonNegative(remainingDisruptedDaysMilli, "remainingDisruptedDaysMilli");
    this.permanentDamageMinorUnits =
        requireOptionalNonNegative(permanentDamageMinorUnits, "permanentDamageMinorUnits");
    this.restartCostMinorUnits =
        requireOptionalNonNegative(restartCostMinorUnits, "restartCostMinorUnits");
    this.functional = functional;
    this.disrupted = disrupted;
  }

  /** 从真实经济行业观察提取可见财务与期限证据，不补造永久损伤或重启成本。 */
  public static IndustryDisruptionFacilityEvidenceV1 from(
      EconomyIndustryObservationV1 observation) {
    Objects.requireNonNull(observation, "observation");
    String facilityId = observation.marketId() + ":" + observation.industryId();
    EconomyIndustryOperationalEvidenceV1 operational = observation.operationalEvidence();
    return new IndustryDisruptionFacilityEvidenceV1(
        facilityId,
        observation.incomeMinorUnits(),
        observation.disruptedDaysMilli(),
        observation.permanentDamageMinorUnits(),
        observation.restartCostMinorUnits(),
        operational.functional(),
        operational.disrupted());
  }

  /** 使用显式证据创建停产估值输入。 */
  public static IndustryDisruptionFacilityEvidenceV1 of(
      String facilityId,
      OptionalLong monthlyIncomeMinorUnits,
      OptionalLong remainingDisruptedDaysMilli,
      OptionalLong permanentDamageMinorUnits,
      OptionalLong restartCostMinorUnits,
      boolean functional,
      boolean disrupted) {
    return new IndustryDisruptionFacilityEvidenceV1(
        facilityId,
        monthlyIncomeMinorUnits,
        remainingDisruptedDaysMilli,
        permanentDamageMinorUnits,
        restartCostMinorUnits,
        functional,
        disrupted);
  }

  public String facilityId() {
    return facilityId;
  }

  public OptionalLong monthlyIncomeMinorUnits() {
    return monthlyIncomeMinorUnits;
  }

  public OptionalLong remainingDisruptedDaysMilli() {
    return remainingDisruptedDaysMilli;
  }

  public OptionalLong permanentDamageMinorUnits() {
    return permanentDamageMinorUnits;
  }

  public OptionalLong restartCostMinorUnits() {
    return restartCostMinorUnits;
  }

  public boolean functional() {
    return functional;
  }

  public boolean disrupted() {
    return disrupted;
  }

  private static OptionalLong requireOptionalNonNegative(OptionalLong value, String field) {
    OptionalLong checked = Objects.requireNonNull(value, field);
    if (checked.isPresent() && checked.getAsLong() < 0L) {
      throw new IllegalArgumentException(field + " must be non-negative");
    }
    return checked;
  }
}
