/*
 * 职责：把公司目录迁移预览收束为旧股票工具主键到目标主键的只读映射。
 * 边界：只校验预览内的主键替换，不修改订单、持仓、账本、成交或正式存档。
 * 失败语义：空标识、主键链、重复目标或目标占用其他旧主键时拒绝构造。
 */
package org.sectorbourse.contracts.company;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;

/** 公司目录迁移所需的不可变股票工具主键映射。 */
public final class CompanyCatalogInstrumentMigrationMapV1 {
  private final Map<String, String> targetsByLegacyInstrument;

  private CompanyCatalogInstrumentMigrationMapV1(Map<String, String> targetsByLegacyInstrument) {
    this.targetsByLegacyInstrument =
        Collections.unmodifiableMap(new TreeMap<String, String>(targetsByLegacyInstrument));
  }

  /** 从公司目录迁移预览提取所有需要执行的股票工具主键替换。 */
  public static CompanyCatalogInstrumentMigrationMapV1 from(CompanyCatalogMigrationPlanV1 plan) {
    Objects.requireNonNull(plan, "plan");
    TreeMap<String, String> mappings = new TreeMap<String, String>();
    TreeSet<String> allLegacyInstruments = new TreeSet<String>();
    for (CompanyCatalogMigrationPlanV1.ItemV1 item : plan.items()) {
      allLegacyInstruments.add(required(item.legacyInstrumentId(), "legacyInstrumentId"));
      if (!item.remapsInstrument()) {
        continue;
      }
      mappings.put(item.legacyInstrumentId(), item.targetInstrumentId());
    }
    CompanyCatalogInstrumentMigrationMapV1 result = of(mappings);
    TreeSet<String> collisions = new TreeSet<String>(result.targetsByLegacyInstrument.values());
    collisions.retainAll(allLegacyInstruments);
    if (!collisions.isEmpty()) {
      throw new IllegalArgumentException(
          "instrument migration target collides with an existing legacy key: " + collisions);
    }
    return result;
  }

  /** 从显式主键替换创建映射，供旧数据迁移工具和非公司工具迁移复用。 */
  public static CompanyCatalogInstrumentMigrationMapV1 of(Map<String, String> source) {
    Objects.requireNonNull(source, "source");
    TreeMap<String, String> mappings = new TreeMap<String, String>();
    TreeSet<String> assignedTargets = new TreeSet<String>();
    for (Map.Entry<String, String> entry : source.entrySet()) {
      String legacyInstrument = required(entry.getKey(), "legacyInstrumentId");
      String targetInstrument = required(entry.getValue(), "targetInstrumentId");
      if (legacyInstrument.equals(targetInstrument)) {
        throw new IllegalArgumentException("instrument migration must change identity");
      }
      if (!assignedTargets.add(targetInstrument)) {
        throw new IllegalArgumentException("multiple legacy instruments share a target");
      }
      mappings.put(legacyInstrument, targetInstrument);
    }
    TreeSet<String> collisions = new TreeSet<String>(assignedTargets);
    collisions.retainAll(mappings.keySet());
    if (!collisions.isEmpty()) {
      throw new IllegalArgumentException(
          "instrument migration target collides with an existing legacy key: " + collisions);
    }
    return new CompanyCatalogInstrumentMigrationMapV1(mappings);
  }

  /** 返回旧股票工具主键对应的目标主键。 */
  public Optional<String> resolve(String legacyInstrumentId) {
    return Optional.ofNullable(
        targetsByLegacyInstrument.get(
            Objects.requireNonNull(legacyInstrumentId, "legacyInstrumentId")));
  }

  /** 返回按旧主键排序的只读映射。 */
  public Map<String, String> mappings() {
    return targetsByLegacyInstrument;
  }

  public int size() {
    return targetsByLegacyInstrument.size();
  }

  private static String required(String value, String field) {
    String checked = Objects.requireNonNull(value, field);
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(field + " must not be empty");
    }
    return checked;
  }
}
