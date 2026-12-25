/*
 * 职责：承载单个产业设施参与停产现金流估值的最小不可变证据。
 * 边界：本类型只保存显式字段；来源读取与缺失值保守处理由宿主适配器完成，Rust ABI106 校验数值。
 * 失败语义：设施标识为空或任一已知金额为负由 Rust ABI106 拒绝。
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
    this.facilityId = Objects.requireNonNull(facilityId, "facilityId");
    this.monthlyIncomeMinorUnits =
        Objects.requireNonNull(monthlyIncomeMinorUnits, "monthlyIncomeMinorUnits");
    this.remainingDisruptedDaysMilli =
        Objects.requireNonNull(remainingDisruptedDaysMilli, "remainingDisruptedDaysMilli");
    this.permanentDamageMinorUnits =
        Objects.requireNonNull(permanentDamageMinorUnits, "permanentDamageMinorUnits");
    this.restartCostMinorUnits =
        Objects.requireNonNull(restartCostMinorUnits, "restartCostMinorUnits");
    this.functional = functional;
    this.disrupted = disrupted;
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
}
