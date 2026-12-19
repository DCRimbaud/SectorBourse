/*
 * 职责：承载外部结构化来源提供的永久损伤与重启成本证据。
 * 边界：只保存显式非负金额；不从破坏布尔、剩余停产天数或本地化文本推断。
 * 失败语义：负金额或缺失值为 null 时拒绝构造。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.Objects;
import java.util.OptionalLong;

/** 单个游戏工业实例的可选结构化停产成本证据。 */
public final class StarsectorIndustryDisruptionEvidenceV1 {
  private final OptionalLong permanentDamageMinorUnits;
  private final OptionalLong restartCostMinorUnits;

  private StarsectorIndustryDisruptionEvidenceV1(
      OptionalLong permanentDamageMinorUnits, OptionalLong restartCostMinorUnits) {
    this.permanentDamageMinorUnits =
        requireNonNegative(permanentDamageMinorUnits, "permanentDamageMinorUnits");
    this.restartCostMinorUnits = requireNonNegative(restartCostMinorUnits, "restartCostMinorUnits");
  }

  /** 返回两项成本都缺失的保守证据。 */
  public static StarsectorIndustryDisruptionEvidenceV1 empty() {
    return new StarsectorIndustryDisruptionEvidenceV1(OptionalLong.empty(), OptionalLong.empty());
  }

  /** 创建显式结构化证据；任一字段缺失时保持 empty。 */
  public static StarsectorIndustryDisruptionEvidenceV1 of(
      OptionalLong permanentDamageMinorUnits, OptionalLong restartCostMinorUnits) {
    return new StarsectorIndustryDisruptionEvidenceV1(
        permanentDamageMinorUnits, restartCostMinorUnits);
  }

  public OptionalLong permanentDamageMinorUnits() {
    return permanentDamageMinorUnits;
  }

  public OptionalLong restartCostMinorUnits() {
    return restartCostMinorUnits;
  }

  private static OptionalLong requireNonNegative(OptionalLong value, String field) {
    OptionalLong checked = Objects.requireNonNull(value, field);
    if (checked.isPresent() && checked.getAsLong() < 0L) {
      throw new IllegalArgumentException(field + " must be non-negative");
    }
    return checked;
  }
}
