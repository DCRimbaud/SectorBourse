/*
 * 职责：冻结一个可见工业实例的类型、运行状态、收入/维护、破坏时间和商品引用。
 * 边界：金额单位为万分之一信用点，破坏时间单位为千分之一游戏日；商品 ID 排序并防御性复制。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.TreeSet;

/** 一个可见工业实例的不可变公共 API 投影。 */
public final class GameIndustryObservation {
  /** 稳定工业标识。 */
  private final String id;

  /** 游戏本地化展示名。 */
  private final String displayName;

  /** 来源模组标识，无法归属时为 {@code unknown}。 */
  private final String sourceModId;

  /** 去空白、去重并排序的公开标签。 */
  private final List<String> tags;

  /** 是否为普通工业。 */
  private final boolean industry;

  /** 是否为结构设施。 */
  private final boolean structure;

  /** 是否为其他工业类型。 */
  private final boolean other;

  /** 当前是否运转。 */
  private final boolean functional;

  /** 当前是否被破坏。 */
  private final boolean disrupted;

  /** 当前是否在建设中。 */
  private final boolean building;

  /** 当前是否在升级中。 */
  private final boolean upgrading;

  /** 当前收入，单位为万分之一信用点；缺失时为空。 */
  private final OptionalLong incomeMinorUnits;

  /** 当前维护费，单位为万分之一信用点；缺失时为空。 */
  private final OptionalLong upkeepMinorUnits;

  /** 停产剩余时间，单位为千分之一游戏日；缺失时为空。 */
  private final OptionalLong disruptedDaysMilli;

  /** 结构化永久损伤，单位为万分之一信用点；缺失时为空。 */
  private final OptionalLong permanentDamageMinorUnits;

  /** 结构化重启成本，单位为万分之一信用点；缺失时为空。 */
  private final OptionalLong restartCostMinorUnits;

  /** 供给商品 ID，排序后冻结。 */
  private final List<String> supplyCommodityIds;

  /** 需求商品 ID，排序后冻结。 */
  private final List<String> demandCommodityIds;

  /** Rust ABI138 投影返回的规范 source hash；尚未投影时为空。 */
  private final String sourceHash;

  /** 收支单位为万分之一信用点，停产剩余时间单位为千分之一游戏日；商品列表排序后复制。 */
  public GameIndustryObservation(
      String id,
      String displayName,
      String sourceModId,
      List<String> tags,
      boolean industry,
      boolean structure,
      boolean other,
      boolean functional,
      boolean disrupted,
      boolean building,
      boolean upgrading,
      OptionalLong incomeMinorUnits,
      OptionalLong upkeepMinorUnits,
      OptionalLong disruptedDaysMilli,
      List<String> supplyCommodityIds,
      List<String> demandCommodityIds) {
    this(
        id,
        displayName,
        sourceModId,
        tags,
        industry,
        structure,
        other,
        functional,
        disrupted,
        building,
        upgrading,
        incomeMinorUnits,
        upkeepMinorUnits,
        disruptedDaysMilli,
        supplyCommodityIds,
        demandCommodityIds,
        OptionalLong.empty(),
        OptionalLong.empty());
  }

  /** 创建带显式永久损伤与重启成本证据的工业观察。 */
  public GameIndustryObservation(
      String id,
      String displayName,
      String sourceModId,
      List<String> tags,
      boolean industry,
      boolean structure,
      boolean other,
      boolean functional,
      boolean disrupted,
      boolean building,
      boolean upgrading,
      OptionalLong incomeMinorUnits,
      OptionalLong upkeepMinorUnits,
      OptionalLong disruptedDaysMilli,
      List<String> supplyCommodityIds,
      List<String> demandCommodityIds,
      OptionalLong permanentDamageMinorUnits,
      OptionalLong restartCostMinorUnits) {
    this.id = Objects.requireNonNull(id, "id");
    this.displayName = Objects.requireNonNull(displayName, "displayName");
    this.sourceModId = Objects.requireNonNull(sourceModId, "sourceModId");
    this.tags = immutableSorted(tags, "tags");
    this.industry = industry;
    this.structure = structure;
    this.other = other;
    this.functional = functional;
    this.disrupted = disrupted;
    this.building = building;
    this.upgrading = upgrading;
    this.incomeMinorUnits = Objects.requireNonNull(incomeMinorUnits, "incomeMinorUnits");
    this.upkeepMinorUnits = Objects.requireNonNull(upkeepMinorUnits, "upkeepMinorUnits");
    this.disruptedDaysMilli = Objects.requireNonNull(disruptedDaysMilli, "disruptedDaysMilli");
    this.permanentDamageMinorUnits =
        requireNonNegative(permanentDamageMinorUnits, "permanentDamageMinorUnits");
    this.restartCostMinorUnits = requireNonNegative(restartCostMinorUnits, "restartCostMinorUnits");
    this.supplyCommodityIds = immutableSorted(supplyCommodityIds, "supplyCommodityIds");
    this.demandCommodityIds = immutableSorted(demandCommodityIds, "demandCommodityIds");
    this.sourceHash = null;
  }

  private GameIndustryObservation(
      String id,
      String displayName,
      String sourceModId,
      List<String> tags,
      boolean industry,
      boolean structure,
      boolean other,
      boolean functional,
      boolean disrupted,
      boolean building,
      boolean upgrading,
      OptionalLong incomeMinorUnits,
      OptionalLong upkeepMinorUnits,
      OptionalLong disruptedDaysMilli,
      OptionalLong permanentDamageMinorUnits,
      OptionalLong restartCostMinorUnits,
      List<String> supplyCommodityIds,
      List<String> demandCommodityIds,
      String sourceHash) {
    this.id = id;
    this.displayName = displayName;
    this.sourceModId = sourceModId;
    this.tags = tags;
    this.industry = industry;
    this.structure = structure;
    this.other = other;
    this.functional = functional;
    this.disrupted = disrupted;
    this.building = building;
    this.upgrading = upgrading;
    this.incomeMinorUnits = incomeMinorUnits;
    this.upkeepMinorUnits = upkeepMinorUnits;
    this.disruptedDaysMilli = disruptedDaysMilli;
    this.permanentDamageMinorUnits = permanentDamageMinorUnits;
    this.restartCostMinorUnits = restartCostMinorUnits;
    this.supplyCommodityIds = supplyCommodityIds;
    this.demandCommodityIds = demandCommodityIds;
    this.sourceHash = requireProjectedSourceHash(sourceHash);
  }

  /** 返回绑定 Rust 已合并停产证据和来源哈希的新不可变观察。 */
  GameIndustryObservation withProjectedEvidence(
      OptionalLong mergedPermanentDamageMinorUnits,
      OptionalLong mergedRestartCostMinorUnits,
      String projectedSourceHash) {
    return new GameIndustryObservation(
        id,
        displayName,
        sourceModId,
        tags,
        industry,
        structure,
        other,
        functional,
        disrupted,
        building,
        upgrading,
        incomeMinorUnits,
        upkeepMinorUnits,
        disruptedDaysMilli,
        requireNonNegative(mergedPermanentDamageMinorUnits, "permanentDamageMinorUnits"),
        requireNonNegative(mergedRestartCostMinorUnits, "restartCostMinorUnits"),
        supplyCommodityIds,
        demandCommodityIds,
        projectedSourceHash);
  }

  /** 返回只绑定 Rust 已合并停产证据、不要求来源哈希的轻量观察。 */
  GameIndustryObservation withMergedEvidence(
      OptionalLong mergedPermanentDamageMinorUnits, OptionalLong mergedRestartCostMinorUnits) {
    return new GameIndustryObservation(
        id,
        displayName,
        sourceModId,
        tags,
        industry,
        structure,
        other,
        functional,
        disrupted,
        building,
        upgrading,
        incomeMinorUnits,
        upkeepMinorUnits,
        disruptedDaysMilli,
        supplyCommodityIds,
        demandCommodityIds,
        requireNonNegative(mergedPermanentDamageMinorUnits, "permanentDamageMinorUnits"),
        requireNonNegative(mergedRestartCostMinorUnits, "restartCostMinorUnits"));
  }

  public String id() {
    return id;
  }

  public String displayName() {
    return displayName;
  }

  public String sourceModId() {
    return sourceModId;
  }

  public List<String> tags() {
    return Collections.unmodifiableList(new ArrayList<String>(tags));
  }

  public boolean industry() {
    return industry;
  }

  public boolean structure() {
    return structure;
  }

  public boolean other() {
    return other;
  }

  public boolean functional() {
    return functional;
  }

  public boolean disrupted() {
    return disrupted;
  }

  public boolean building() {
    return building;
  }

  public boolean upgrading() {
    return upgrading;
  }

  public OptionalLong incomeMinorUnits() {
    return incomeMinorUnits;
  }

  public OptionalLong upkeepMinorUnits() {
    return upkeepMinorUnits;
  }

  public OptionalLong disruptedDaysMilli() {
    return disruptedDaysMilli;
  }

  public OptionalLong permanentDamageMinorUnits() {
    return permanentDamageMinorUnits;
  }

  public OptionalLong restartCostMinorUnits() {
    return restartCostMinorUnits;
  }

  public List<String> supplyCommodityIds() {
    return Collections.unmodifiableList(new ArrayList<String>(supplyCommodityIds));
  }

  public List<String> demandCommodityIds() {
    return Collections.unmodifiableList(new ArrayList<String>(demandCommodityIds));
  }

  public String sourceHash() {
    if (sourceHash == null) {
      throw new IllegalStateException(
          "industry observation source hash must be projected by Rust ABI138");
    }
    return sourceHash;
  }

  private static String requireProjectedSourceHash(String value) {
    if (value == null || value.length() != 64) {
      throw new IllegalArgumentException("sourceHash must be 64 lower-case hexadecimal characters");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalArgumentException(
            "sourceHash must be 64 lower-case hexadecimal characters");
      }
    }
    return value;
  }

  private static OptionalLong requireNonNegative(OptionalLong value, String field) {
    OptionalLong checked = Objects.requireNonNull(value, field);
    if (checked.isPresent() && checked.getAsLong() < 0L) {
      throw new IllegalArgumentException(field + " must be non-negative");
    }
    return checked;
  }

  private static List<String> immutableSorted(List<String> values, String label) {
    // 未知或空标签不会伪造身份；有效标签先去空白去重，保证哈希输入确定。
    TreeSet<String> sorted = new TreeSet<String>();
    for (String value : Objects.requireNonNull(values, label)) {
      String checked = Objects.requireNonNull(value, label + " element").trim();
      if (!checked.isEmpty()) {
        sorted.add(checked);
      }
    }
    return Collections.unmodifiableList(new ArrayList<String>(sorted));
  }
}
