/*
 * 职责：保存一次主线程经济观察后的市场、失败计数、来源模组和语义分类结果，并提供稳定阵营名与运行时颜色索引。
 * 边界：构造器只做一次防御性复制，只读列表直接暴露已验证的不可变结果；快照不得持有 SectorAPI/MarketAPI 等活对象。
 * 失败语义：单项读取失败通过失败计数保留诊断，不能伪装成完整行情或放宽下游投影。
 * 最近修改：2026-12-10。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;

/**
 * 与游戏 API 解耦的不可变经济快照。
 *
 * <p>保留可见市场、失败市场/工业/商品诊断计数、来源模组和分类结果；构造器负责防御性复制，主观察流程 负责在传入前稳定排序。快照只在主线程观察阶段构造，之后可跨模块只读传递，不持有
 * {@code SectorAPI}/{@code MarketAPI} 等活对象。
 */
public final class GameEconomySnapshot {
  /** 构造快照时捕获的战役身份。 */
  private final GameRuntimeIdentity identity;

  /** 已加载阵营数。 */
  private final int factionCount;

  /** 可见经济市场数。 */
  private final int visibleMarketCount;

  /** 隐藏市场数，不进入可见投影。 */
  private final int hiddenMarketCount;

  /** 仅条件存在或不在经济中的市场数。 */
  private final int conditionOnlyMarketCount;

  /** 读取失败后跳过的市场数。 */
  private final int failedMarketCount;

  /** 读取失败后跳过的工业数。 */
  private final int failedIndustryCount;

  /** 读取失败后跳过的商品数。 */
  private final int failedCommodityCount;

  /** 保留的工业实例总数。 */
  private final int industryInstanceCount;

  /** 去重后的可见工业 ID 数。 */
  private final int uniqueIndustryCount;

  /** 去重后的经济商品数。 */
  private final int economicCommodityCount;

  /** 参与观察的稳定来源模组 ID，按观察器约定排序。 */
  private final List<String> sourceModIds;

  /** 可见工业 ID，去重并保持稳定顺序。 */
  private final List<String> industryIds;

  /** 可见市场投影，按观察器稳定顺序冻结。 */
  private final List<GameMarketObservation> markets;

  /** 阵营标识到本地化显示名的只读索引；同一阵营只保留首个稳定观察值。 */
  private final Map<String, String> factionNamesById;

  /** 阵营标识到 FactionAPI.getBaseUIColor() 原始 ARGB 的只读索引。 */
  private final Map<String, Integer> factionColorsById;

  /** 对每个保留工业执行的不可变语义分类。 */
  private final EconomySectorClassificationBatchV1 classification;

  /** 当前可见、由舰队挂载或直接绑定玩家舰队的移动市场标识。 */
  private final Set<String> mobileMarketIds;

  /** 构造兼容快照：不含逐项失败来源和分类，列表按调用方顺序防御性复制。 */
  public GameEconomySnapshot(
      GameRuntimeIdentity identity,
      int factionCount,
      int visibleMarketCount,
      int hiddenMarketCount,
      int conditionOnlyMarketCount,
      int failedMarketCount,
      int industryInstanceCount,
      int uniqueIndustryCount,
      int economicCommodityCount,
      List<String> industryIds,
      List<GameMarketObservation> markets) {
    this(
        identity,
        factionCount,
        visibleMarketCount,
        hiddenMarketCount,
        conditionOnlyMarketCount,
        failedMarketCount,
        0,
        0,
        Collections.<String>emptyList(),
        industryInstanceCount,
        uniqueIndustryCount,
        economicCommodityCount,
        industryIds,
        markets,
        new EconomySectorClassificationBatchV1(
            Collections.<EconomySectorClassificationV1>emptyList()));
  }

  /** 构造带失败工业计数和分类、但无来源模组诊断的兼容快照。 */
  public GameEconomySnapshot(
      GameRuntimeIdentity identity,
      int factionCount,
      int visibleMarketCount,
      int hiddenMarketCount,
      int conditionOnlyMarketCount,
      int failedMarketCount,
      int failedIndustryCount,
      int industryInstanceCount,
      int uniqueIndustryCount,
      int economicCommodityCount,
      List<String> industryIds,
      List<GameMarketObservation> markets,
      EconomySectorClassificationBatchV1 classification) {
    this(
        identity,
        factionCount,
        visibleMarketCount,
        hiddenMarketCount,
        conditionOnlyMarketCount,
        failedMarketCount,
        failedIndustryCount,
        0,
        Collections.<String>emptyList(),
        industryInstanceCount,
        uniqueIndustryCount,
        economicCommodityCount,
        industryIds,
        markets,
        classification);
  }

  /** 构造带失败商品和来源模组诊断的主快照；调用方负责提供稳定顺序和自洽诊断计数。 */
  public GameEconomySnapshot(
      GameRuntimeIdentity identity,
      int factionCount,
      int visibleMarketCount,
      int hiddenMarketCount,
      int conditionOnlyMarketCount,
      int failedMarketCount,
      int failedIndustryCount,
      int failedCommodityCount,
      List<String> sourceModIds,
      int industryInstanceCount,
      int uniqueIndustryCount,
      int economicCommodityCount,
      List<String> industryIds,
      List<GameMarketObservation> markets,
      EconomySectorClassificationBatchV1 classification) {
    this(
        identity,
        factionCount,
        visibleMarketCount,
        hiddenMarketCount,
        conditionOnlyMarketCount,
        failedMarketCount,
        failedIndustryCount,
        failedCommodityCount,
        sourceModIds,
        industryInstanceCount,
        uniqueIndustryCount,
        economicCommodityCount,
        industryIds,
        markets,
        classification,
        Collections.<String, Integer>emptyMap());
  }

  /** 构造带完整诊断、分类与运行时势力颜色的主快照。 */
  public GameEconomySnapshot(
      GameRuntimeIdentity identity,
      int factionCount,
      int visibleMarketCount,
      int hiddenMarketCount,
      int conditionOnlyMarketCount,
      int failedMarketCount,
      int failedIndustryCount,
      int failedCommodityCount,
      List<String> sourceModIds,
      int industryInstanceCount,
      int uniqueIndustryCount,
      int economicCommodityCount,
      List<String> industryIds,
      List<GameMarketObservation> markets,
      EconomySectorClassificationBatchV1 classification,
      Map<String, Integer> factionColorsById) {
    this(
        identity,
        factionCount,
        visibleMarketCount,
        hiddenMarketCount,
        conditionOnlyMarketCount,
        failedMarketCount,
        failedIndustryCount,
        failedCommodityCount,
        sourceModIds,
        industryInstanceCount,
        uniqueIndustryCount,
        economicCommodityCount,
        industryIds,
        markets,
        classification,
        factionColorsById,
        Collections.<String>emptyList());
  }

  /** 构造带完整诊断、分类、运行时势力颜色与移动市场标识的主快照。 */
  public GameEconomySnapshot(
      GameRuntimeIdentity identity,
      int factionCount,
      int visibleMarketCount,
      int hiddenMarketCount,
      int conditionOnlyMarketCount,
      int failedMarketCount,
      int failedIndustryCount,
      int failedCommodityCount,
      List<String> sourceModIds,
      int industryInstanceCount,
      int uniqueIndustryCount,
      int economicCommodityCount,
      List<String> industryIds,
      List<GameMarketObservation> markets,
      EconomySectorClassificationBatchV1 classification,
      Map<String, Integer> factionColorsById,
      List<String> mobileMarketIds) {
    this.identity = Objects.requireNonNull(identity, "identity");
    this.factionCount = factionCount;
    this.visibleMarketCount = visibleMarketCount;
    this.hiddenMarketCount = hiddenMarketCount;
    this.conditionOnlyMarketCount = conditionOnlyMarketCount;
    this.failedMarketCount = failedMarketCount;
    this.failedIndustryCount = failedIndustryCount;
    this.failedCommodityCount = failedCommodityCount;
    this.sourceModIds =
        Collections.unmodifiableList(
            new ArrayList<String>(Objects.requireNonNull(sourceModIds, "sourceModIds")));
    this.industryInstanceCount = industryInstanceCount;
    this.uniqueIndustryCount = uniqueIndustryCount;
    this.economicCommodityCount = economicCommodityCount;
    this.industryIds =
        Collections.unmodifiableList(
            new ArrayList<String>(Objects.requireNonNull(industryIds, "industryIds")));
    this.markets =
        Collections.unmodifiableList(
            new ArrayList<GameMarketObservation>(Objects.requireNonNull(markets, "markets")));
    TreeMap<String, String> factionNames = new TreeMap<String, String>();
    for (GameMarketObservation market : this.markets) {
      if (!factionNames.containsKey(market.factionId())) {
        factionNames.put(market.factionId(), market.factionName());
      }
    }
    this.factionNamesById = Collections.unmodifiableMap(factionNames);
    TreeMap<String, Integer> factionColors = new TreeMap<String, Integer>();
    for (Map.Entry<String, Integer> entry :
        Objects.requireNonNull(factionColorsById, "factionColorsById").entrySet()) {
      String factionId = Objects.requireNonNull(entry.getKey(), "factionColorId").trim();
      if (!factionId.isEmpty()) {
        factionColors.put(factionId, Objects.requireNonNull(entry.getValue(), "factionColor"));
      }
    }
    this.factionColorsById = Collections.unmodifiableMap(factionColors);
    this.classification = Objects.requireNonNull(classification, "classification");
    LinkedHashSet<String> mobileIds = new LinkedHashSet<String>();
    for (String mobileId : Objects.requireNonNull(mobileMarketIds, "mobileMarketIds")) {
      String checked = Objects.requireNonNull(mobileId, "mobileMarketId").trim();
      if (!checked.isEmpty()) {
        mobileIds.add(checked);
      }
    }
    this.mobileMarketIds = Collections.unmodifiableSet(mobileIds);
  }

  public GameEconomySnapshot(
      GameRuntimeIdentity identity,
      int factionCount,
      int visibleMarketCount,
      int hiddenMarketCount,
      int conditionOnlyMarketCount,
      int failedMarketCount,
      int industryInstanceCount,
      int uniqueIndustryCount,
      int economicCommodityCount,
      List<String> industryIds,
      List<GameMarketObservation> markets,
      EconomySectorClassificationBatchV1 classification) {
    this(
        identity,
        factionCount,
        visibleMarketCount,
        hiddenMarketCount,
        conditionOnlyMarketCount,
        failedMarketCount,
        0,
        0,
        Collections.<String>emptyList(),
        industryInstanceCount,
        uniqueIndustryCount,
        economicCommodityCount,
        industryIds,
        markets,
        classification);
  }

  public GameRuntimeIdentity identity() {
    return identity;
  }

  public int factionCount() {
    return factionCount;
  }

  public int visibleMarketCount() {
    return visibleMarketCount;
  }

  public int hiddenMarketCount() {
    return hiddenMarketCount;
  }

  public int conditionOnlyMarketCount() {
    return conditionOnlyMarketCount;
  }

  public int failedMarketCount() {
    return failedMarketCount;
  }

  public int failedIndustryCount() {
    return failedIndustryCount;
  }

  public int failedCommodityCount() {
    return failedCommodityCount;
  }

  public int industryInstanceCount() {
    return industryInstanceCount;
  }

  public int uniqueIndustryCount() {
    return uniqueIndustryCount;
  }

  public int economicCommodityCount() {
    return economicCommodityCount;
  }

  public List<String> sourceModIds() {
    return sourceModIds;
  }

  public List<String> industryIds() {
    return industryIds;
  }

  public List<GameMarketObservation> markets() {
    return markets;
  }

  /** 返回稳定的阵营显示名索引，不因每次 UI 查询复制整张市场列表。 */
  public Map<String, String> factionNamesById() {
    return factionNamesById;
  }

  /** 返回观察层捕获的势力原始 ARGB 颜色；离线预览和旧测试可保持空映射。 */
  public Map<String, Integer> factionColorsById() {
    return factionColorsById;
  }

  public EconomySectorClassificationBatchV1 classification() {
    return classification;
  }

  /** 返回当前可见移动市场的稳定标识集合。 */
  public Set<String> mobileMarketIds() {
    return mobileMarketIds;
  }
}
