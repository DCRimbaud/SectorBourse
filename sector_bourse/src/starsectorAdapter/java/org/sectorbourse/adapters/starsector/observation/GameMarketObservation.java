/*
 * 职责：冻结一个可见市场的身份、稳定性、收入、工业、商品和 Rust 投影 source hash。
 * 边界：稳定性/收入保留原始定点单位，OptionalLong 区分缺失与零；不持有可变市场引用。
 * 不变量：标签去重排序，工业/商品顺序由观察器固定，来源哈希由 Rust ABI138 按固定 field order 投影。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.observation;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.TreeSet;

/**
 * 一个可见战役市场的不可变只读投影。
 *
 * <p>数值保留观测单位（稳定性为千分之一，收入为万分之一信用点），可选值区分“无数据”和零。标签排序， 工业/商品列表按调用方提供的稳定顺序复制；source hash 来自 Rust
 * ABI138 投影，类型不持有市场 API 引用。
 */
public final class GameMarketObservation {
  /** 稳定市场标识。 */
  private final String marketId;

  /** 游戏本地化市场名。 */
  private final String name;

  /** 稳定阵营标识。 */
  private final String factionId;

  /** 游戏本地化阵营名。 */
  private final String factionName;

  /** 市场规模等级。 */
  private final int size;

  /** 当前是否由玩家拥有。 */
  private final boolean playerOwned;

  /** 稳定性，单位为千分之一；缺失时区分于零。 */
  private final OptionalLong stabilityMilli;

  /** 净收入，单位为万分之一信用点；缺失时区分于零。 */
  private final OptionalLong netIncomeMinorUnits;

  /** 总收入，单位为万分之一信用点；缺失时区分于零。 */
  private final OptionalLong grossIncomeMinorUnits;

  /** 出口收入，单位为万分之一信用点；缺失时区分于零。 */
  private final OptionalLong exportIncomeMinorUnits;

  /** 工业收入，单位为万分之一信用点；缺失时区分于零。 */
  private final OptionalLong industryIncomeMinorUnits;

  /** 工业维护费，单位为万分之一信用点；缺失时区分于零。 */
  private final OptionalLong industryUpkeepMinorUnits;

  /** 去空白、去重并排序的市场标签。 */
  private final List<String> tags;

  /** 兼容投影使用的工业展示名列表。 */
  private final List<String> industryNames;

  /** 稳定工业 ID 列表，用于跨对象引用。 */
  private final List<String> industryIds;

  /** 当前经济商品数量。 */
  private final int economicCommodityCount;

  /** 按稳定展示名和 ID 排序的工业观察。 */
  private final List<GameIndustryObservation> industries;

  /** 按稳定 ID 排序的商品观察。 */
  private final List<GameCommodityObservation> commodities;

  /** 按条件 ID 和实例 token 排序的市场条件观察。 */
  private final List<GameMarketConditionObservation> conditions;

  /** Rust ABI138 投影返回的市场 source hash；尚未投影时为空。 */
  private final String sourceHash;

  /** 构造不含工业/商品明细的兼容投影。 */
  public GameMarketObservation(
      String marketId,
      String name,
      String factionId,
      String factionName,
      int size,
      List<String> industryNames,
      int economicCommodityCount) {
    this(
        marketId,
        name,
        factionId,
        factionName,
        size,
        false,
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.empty(),
        Collections.<String>emptyList(),
        industryNames,
        Collections.<String>emptyList(),
        economicCommodityCount,
        Collections.<GameIndustryObservation>emptyList(),
        Collections.<GameCommodityObservation>emptyList());
  }

  /** 稳定性单位为千分之一；各项收支单位为万分之一信用点。 */
  public GameMarketObservation(
      String marketId,
      String name,
      String factionId,
      String factionName,
      int size,
      boolean playerOwned,
      OptionalLong stabilityMilli,
      OptionalLong netIncomeMinorUnits,
      OptionalLong grossIncomeMinorUnits,
      OptionalLong exportIncomeMinorUnits,
      OptionalLong industryIncomeMinorUnits,
      OptionalLong industryUpkeepMinorUnits,
      List<String> tags,
      List<String> industryNames,
      List<String> industryIds,
      int economicCommodityCount,
      List<GameIndustryObservation> industries,
      List<GameCommodityObservation> commodities) {
    this(
        marketId,
        name,
        factionId,
        factionName,
        size,
        playerOwned,
        stabilityMilli,
        netIncomeMinorUnits,
        grossIncomeMinorUnits,
        exportIncomeMinorUnits,
        industryIncomeMinorUnits,
        industryUpkeepMinorUnits,
        tags,
        industryNames,
        industryIds,
        economicCommodityCount,
        industries,
        commodities,
        Collections.<GameMarketConditionObservation>emptyList());
  }

  /** 带公开市场条件实例的完整投影；条件列表必须由观察器稳定排序。 */
  public GameMarketObservation(
      String marketId,
      String name,
      String factionId,
      String factionName,
      int size,
      boolean playerOwned,
      OptionalLong stabilityMilli,
      OptionalLong netIncomeMinorUnits,
      OptionalLong grossIncomeMinorUnits,
      OptionalLong exportIncomeMinorUnits,
      OptionalLong industryIncomeMinorUnits,
      OptionalLong industryUpkeepMinorUnits,
      List<String> tags,
      List<String> industryNames,
      List<String> industryIds,
      int economicCommodityCount,
      List<GameIndustryObservation> industries,
      List<GameCommodityObservation> commodities,
      List<GameMarketConditionObservation> conditions) {
    this.marketId = Objects.requireNonNull(marketId, "marketId");
    this.name = Objects.requireNonNull(name, "name");
    this.factionId = Objects.requireNonNull(factionId, "factionId");
    this.factionName = Objects.requireNonNull(factionName, "factionName");
    this.size = size;
    this.playerOwned = playerOwned;
    this.stabilityMilli = Objects.requireNonNull(stabilityMilli, "stabilityMilli");
    this.netIncomeMinorUnits = Objects.requireNonNull(netIncomeMinorUnits, "netIncomeMinorUnits");
    this.grossIncomeMinorUnits =
        Objects.requireNonNull(grossIncomeMinorUnits, "grossIncomeMinorUnits");
    this.exportIncomeMinorUnits =
        Objects.requireNonNull(exportIncomeMinorUnits, "exportIncomeMinorUnits");
    this.industryIncomeMinorUnits =
        Objects.requireNonNull(industryIncomeMinorUnits, "industryIncomeMinorUnits");
    this.industryUpkeepMinorUnits =
        Objects.requireNonNull(industryUpkeepMinorUnits, "industryUpkeepMinorUnits");
    this.tags = immutableSorted(tags, "tags");
    this.industryNames =
        Collections.unmodifiableList(
            new ArrayList<String>(Objects.requireNonNull(industryNames, "industryNames")));
    this.industryIds =
        Collections.unmodifiableList(
            new ArrayList<String>(Objects.requireNonNull(industryIds, "industryIds")));
    this.economicCommodityCount = economicCommodityCount;
    this.industries =
        Collections.unmodifiableList(
            new ArrayList<GameIndustryObservation>(
                Objects.requireNonNull(industries, "industries")));
    this.commodities =
        Collections.unmodifiableList(
            new ArrayList<GameCommodityObservation>(
                Objects.requireNonNull(commodities, "commodities")));
    this.conditions =
        Collections.unmodifiableList(
            new ArrayList<GameMarketConditionObservation>(
                Objects.requireNonNull(conditions, "conditions")));
    this.sourceHash = null;
  }

  private GameMarketObservation(
      String marketId,
      String name,
      String factionId,
      String factionName,
      int size,
      boolean playerOwned,
      OptionalLong stabilityMilli,
      OptionalLong netIncomeMinorUnits,
      OptionalLong grossIncomeMinorUnits,
      OptionalLong exportIncomeMinorUnits,
      OptionalLong industryIncomeMinorUnits,
      OptionalLong industryUpkeepMinorUnits,
      List<String> tags,
      List<String> industryNames,
      List<String> industryIds,
      int economicCommodityCount,
      List<GameIndustryObservation> industries,
      List<GameCommodityObservation> commodities,
      List<GameMarketConditionObservation> conditions,
      String sourceHash) {
    this.marketId = marketId;
    this.name = name;
    this.factionId = factionId;
    this.factionName = factionName;
    this.size = size;
    this.playerOwned = playerOwned;
    this.stabilityMilli = stabilityMilli;
    this.netIncomeMinorUnits = netIncomeMinorUnits;
    this.grossIncomeMinorUnits = grossIncomeMinorUnits;
    this.exportIncomeMinorUnits = exportIncomeMinorUnits;
    this.industryIncomeMinorUnits = industryIncomeMinorUnits;
    this.industryUpkeepMinorUnits = industryUpkeepMinorUnits;
    this.tags = tags;
    this.industryNames = industryNames;
    this.industryIds = industryIds;
    this.economicCommodityCount = economicCommodityCount;
    this.industries = industries;
    this.commodities = commodities;
    this.conditions = conditions;
    this.sourceHash = requireProjectedSourceHash(sourceHash);
  }

  /** 返回绑定 Rust 已投影子观察和来源哈希的新不可变市场观察。 */
  GameMarketObservation withProjectedSources(
      List<GameIndustryObservation> projectedIndustries,
      List<GameCommodityObservation> projectedCommodities,
      List<GameMarketConditionObservation> projectedConditions,
      String projectedSourceHash) {
    return new GameMarketObservation(
        marketId,
        name,
        factionId,
        factionName,
        size,
        playerOwned,
        stabilityMilli,
        netIncomeMinorUnits,
        grossIncomeMinorUnits,
        exportIncomeMinorUnits,
        industryIncomeMinorUnits,
        industryUpkeepMinorUnits,
        tags,
        industryNames,
        industryIds,
        economicCommodityCount,
        Collections.unmodifiableList(
            new ArrayList<GameIndustryObservation>(
                Objects.requireNonNull(projectedIndustries, "projectedIndustries"))),
        Collections.unmodifiableList(
            new ArrayList<GameCommodityObservation>(
                Objects.requireNonNull(projectedCommodities, "projectedCommodities"))),
        Collections.unmodifiableList(
            new ArrayList<GameMarketConditionObservation>(
                Objects.requireNonNull(projectedConditions, "projectedConditions"))),
        projectedSourceHash);
  }

  /** 返回只替换条件来源哈希的市场观察；其余字段与未投影来源哈希保持不变。 */
  GameMarketObservation withProjectedConditions(
      List<GameMarketConditionObservation> projectedConditions) {
    return new GameMarketObservation(
        marketId,
        name,
        factionId,
        factionName,
        size,
        playerOwned,
        stabilityMilli,
        netIncomeMinorUnits,
        grossIncomeMinorUnits,
        exportIncomeMinorUnits,
        industryIncomeMinorUnits,
        industryUpkeepMinorUnits,
        tags,
        industryNames,
        industryIds,
        economicCommodityCount,
        industries,
        commodities,
        Collections.unmodifiableList(
            new ArrayList<GameMarketConditionObservation>(
                Objects.requireNonNull(projectedConditions, "projectedConditions"))));
  }

  /** 返回只替换工业停产证据的市场观察；用于每日公司观察的轻量证据投影。 */
  GameMarketObservation withMergedIndustryEvidence(List<GameIndustryObservation> mergedIndustries) {
    return new GameMarketObservation(
        marketId,
        name,
        factionId,
        factionName,
        size,
        playerOwned,
        stabilityMilli,
        netIncomeMinorUnits,
        grossIncomeMinorUnits,
        exportIncomeMinorUnits,
        industryIncomeMinorUnits,
        industryUpkeepMinorUnits,
        tags,
        industryNames,
        industryIds,
        economicCommodityCount,
        Collections.unmodifiableList(
            new ArrayList<GameIndustryObservation>(
                Objects.requireNonNull(mergedIndustries, "mergedIndustries"))),
        commodities,
        conditions);
  }

  /** 返回剥离市场条件、保留其余字段与停产证据的市场观察；用于公司日轻量投影。 */
  GameMarketObservation withoutConditions() {
    if (conditions.isEmpty()) {
      return this;
    }
    return new GameMarketObservation(
        marketId,
        name,
        factionId,
        factionName,
        size,
        playerOwned,
        stabilityMilli,
        netIncomeMinorUnits,
        grossIncomeMinorUnits,
        exportIncomeMinorUnits,
        industryIncomeMinorUnits,
        industryUpkeepMinorUnits,
        tags,
        industryNames,
        industryIds,
        economicCommodityCount,
        industries,
        commodities);
  }

  public String marketId() {
    return marketId;
  }

  public String name() {
    return name;
  }

  public String factionId() {
    return factionId;
  }

  public String factionName() {
    return factionName;
  }

  public int size() {
    return size;
  }

  public boolean playerOwned() {
    return playerOwned;
  }

  public OptionalLong stabilityMilli() {
    return stabilityMilli;
  }

  public OptionalLong netIncomeMinorUnits() {
    return netIncomeMinorUnits;
  }

  public OptionalLong grossIncomeMinorUnits() {
    return grossIncomeMinorUnits;
  }

  public OptionalLong exportIncomeMinorUnits() {
    return exportIncomeMinorUnits;
  }

  public OptionalLong industryIncomeMinorUnits() {
    return industryIncomeMinorUnits;
  }

  public OptionalLong industryUpkeepMinorUnits() {
    return industryUpkeepMinorUnits;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The constructor stores an immutable unmodifiable list.")
  public List<String> tags() {
    return tags;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The constructor stores an immutable unmodifiable list.")
  public List<String> industryNames() {
    return industryNames;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The constructor stores an immutable unmodifiable list.")
  public List<String> industryIds() {
    return industryIds;
  }

  public int economicCommodityCount() {
    return economicCommodityCount;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The constructor stores an immutable unmodifiable list.")
  public List<GameIndustryObservation> industries() {
    return industries;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The constructor stores an immutable unmodifiable list.")
  public List<GameCommodityObservation> commodities() {
    return commodities;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The constructor stores an immutable unmodifiable list.")
  public List<GameMarketConditionObservation> conditions() {
    return conditions;
  }

  public List<String> commodityIds() {
    List<String> result = new ArrayList<String>();
    for (GameCommodityObservation commodity : commodities) {
      result.add(commodity.id());
    }
    return Collections.unmodifiableList(result);
  }

  public String sourceHash() {
    if (sourceHash == null) {
      throw new IllegalStateException(
          "market observation source hash must be projected by Rust ABI138");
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

  private static List<String> immutableSorted(List<String> values, String label) {
    // trim、去重和冻结同时发生，确保标签顺序不会随游戏返回集合变化。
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
