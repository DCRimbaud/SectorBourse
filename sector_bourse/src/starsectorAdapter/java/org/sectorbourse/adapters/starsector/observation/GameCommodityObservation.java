/*
 * 职责：冻结一个市场商品的供需单位、价格、合法性、标签和 Rust 投影 source hash。
 * 边界：价格保留万分之一信用点单位；列表去空白/去重/排序，类型不持有游戏 API 对象。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.TreeSet;

/** 单一市场内一个经济商品的不可变公共 API 投影。 */
public final class GameCommodityObservation {
  /** 稳定商品标识。 */
  private final String id;

  /** 游戏本地化展示名。 */
  private final String displayName;

  /** 来源模组标识，无法归属时为 {@code unknown}。 */
  private final String sourceModId;

  /** 原版或 Mod 声明的需求类别；空字符串表示旧兼容夹具未提供。 */
  private final String demandClass;

  /** 去空白、去重并按字典序排列的公开标签。 */
  private final List<String> tags;

  /** 当前可用单位数。 */
  private final int availableUnits;

  /** 当前最大供给单位数。 */
  private final int maxSupplyUnits;

  /** 当前最大需求单位数。 */
  private final int maxDemandUnits;

  /** 当前库存单位数，已按游戏观察值取整。 */
  private final long stockpileUnits;

  /** 基础价格，单位为万分之一信用点。 */
  private final long basePriceRaw;

  /** 买入一单位的供给价；不可用时为零。 */
  private final long supplyPriceRaw;

  /** 卖出一单位得到的需求价；不可用时为零。 */
  private final long demandPriceRaw;

  /** 当前出口收入观察值。 */
  private final int exportIncome;

  /** 当前需求价值观察值。 */
  private final int demandValue;

  /** 当前缺口单位数。 */
  private final int deficitUnits;

  /** 当前过剩单位数。 */
  private final int excessUnits;

  /** 该市场商品交易是否违法。 */
  private final boolean illegal;

  /** 供给方向是否合法。 */
  private final boolean supplyLegal;

  /** 需求方向是否合法。 */
  private final boolean demandLegal;

  /** 当前市场商品出口份额，单位为百万分之一。 */
  private final OptionalLong exportMarketSharePpm;

  /** 当前市场商品价值份额，单位为百万分之一。 */
  private final OptionalLong marketValueSharePpm;

  /** 当前商品全局最大出口。 */
  private final OptionalLong maxExportGlobal;

  /** 当前势力对该商品的最大出口。 */
  private final OptionalLong maxExportForFaction;

  /** 当前商品市场总价值，单位为万分之一信用点。 */
  private final OptionalLong marketValueRaw;

  /** 当前势力以外商品市场价值，单位为万分之一信用点。 */
  private final OptionalLong marketValueOutsideFactionRaw;

  /** Rust ABI138 投影返回的 64 位小写 source hash；尚未投影时为空。 */
  private final String sourceHash;

  /** 价格字段单位为万分之一信用点；标签排序后防御性复制，并据此生成稳定观察哈希。 */
  public GameCommodityObservation(
      String id,
      String displayName,
      String sourceModId,
      List<String> tags,
      int availableUnits,
      int maxSupplyUnits,
      int maxDemandUnits,
      long stockpileUnits,
      long basePriceRaw,
      long supplyPriceRaw,
      long demandPriceRaw,
      int exportIncome,
      int demandValue,
      int deficitUnits,
      int excessUnits,
      boolean illegal,
      boolean supplyLegal,
      boolean demandLegal) {
    this(
        id,
        displayName,
        sourceModId,
        tags,
        availableUnits,
        maxSupplyUnits,
        maxDemandUnits,
        stockpileUnits,
        basePriceRaw,
        supplyPriceRaw,
        demandPriceRaw,
        exportIncome,
        demandValue,
        deficitUnits,
        excessUnits,
        illegal,
        supplyLegal,
        demandLegal,
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.empty(),
        OptionalLong.empty());
  }

  /** 带跨市场 `CommodityMarketDataAPI` 快照的完整商品观察。 */
  public GameCommodityObservation(
      String id,
      String displayName,
      String sourceModId,
      List<String> tags,
      int availableUnits,
      int maxSupplyUnits,
      int maxDemandUnits,
      long stockpileUnits,
      long basePriceRaw,
      long supplyPriceRaw,
      long demandPriceRaw,
      int exportIncome,
      int demandValue,
      int deficitUnits,
      int excessUnits,
      boolean illegal,
      boolean supplyLegal,
      boolean demandLegal,
      OptionalLong exportMarketSharePpm,
      OptionalLong marketValueSharePpm,
      OptionalLong maxExportGlobal,
      OptionalLong maxExportForFaction,
      OptionalLong marketValueRaw,
      OptionalLong marketValueOutsideFactionRaw) {
    this(
        id,
        displayName,
        sourceModId,
        tags,
        "",
        availableUnits,
        maxSupplyUnits,
        maxDemandUnits,
        stockpileUnits,
        basePriceRaw,
        supplyPriceRaw,
        demandPriceRaw,
        exportIncome,
        demandValue,
        deficitUnits,
        excessUnits,
        illegal,
        supplyLegal,
        demandLegal,
        exportMarketSharePpm,
        marketValueSharePpm,
        maxExportGlobal,
        maxExportForFaction,
        marketValueRaw,
        marketValueOutsideFactionRaw);
  }

  /** 带需求类别的完整商品观察；其余字段语义与原重载一致。 */
  public GameCommodityObservation(
      String id,
      String displayName,
      String sourceModId,
      List<String> tags,
      String demandClass,
      int availableUnits,
      int maxSupplyUnits,
      int maxDemandUnits,
      long stockpileUnits,
      long basePriceRaw,
      long supplyPriceRaw,
      long demandPriceRaw,
      int exportIncome,
      int demandValue,
      int deficitUnits,
      int excessUnits,
      boolean illegal,
      boolean supplyLegal,
      boolean demandLegal,
      OptionalLong exportMarketSharePpm,
      OptionalLong marketValueSharePpm,
      OptionalLong maxExportGlobal,
      OptionalLong maxExportForFaction,
      OptionalLong marketValueRaw,
      OptionalLong marketValueOutsideFactionRaw) {
    this.id = Objects.requireNonNull(id, "id");
    this.displayName = Objects.requireNonNull(displayName, "displayName");
    this.sourceModId = Objects.requireNonNull(sourceModId, "sourceModId");
    this.tags = immutableSorted(tags);
    this.demandClass = demandClass == null ? "" : demandClass.trim();
    this.availableUnits = availableUnits;
    this.maxSupplyUnits = maxSupplyUnits;
    this.maxDemandUnits = maxDemandUnits;
    this.stockpileUnits = stockpileUnits;
    this.basePriceRaw = basePriceRaw;
    this.supplyPriceRaw = supplyPriceRaw;
    this.demandPriceRaw = demandPriceRaw;
    this.exportIncome = exportIncome;
    this.demandValue = demandValue;
    this.deficitUnits = deficitUnits;
    this.excessUnits = excessUnits;
    this.illegal = illegal;
    this.supplyLegal = supplyLegal;
    this.demandLegal = demandLegal;
    this.exportMarketSharePpm =
        requireOptionalNonNegative(exportMarketSharePpm, "exportMarketSharePpm");
    this.marketValueSharePpm =
        requireOptionalNonNegative(marketValueSharePpm, "marketValueSharePpm");
    this.maxExportGlobal = requireOptionalNonNegative(maxExportGlobal, "maxExportGlobal");
    this.maxExportForFaction =
        requireOptionalNonNegative(maxExportForFaction, "maxExportForFaction");
    this.marketValueRaw = requireOptionalNonNegative(marketValueRaw, "marketValueRaw");
    this.marketValueOutsideFactionRaw =
        requireOptionalNonNegative(marketValueOutsideFactionRaw, "marketValueOutsideFactionRaw");
    this.sourceHash = null;
  }

  private GameCommodityObservation(
      String id,
      String displayName,
      String sourceModId,
      List<String> tags,
      String demandClass,
      int availableUnits,
      int maxSupplyUnits,
      int maxDemandUnits,
      long stockpileUnits,
      long basePriceRaw,
      long supplyPriceRaw,
      long demandPriceRaw,
      int exportIncome,
      int demandValue,
      int deficitUnits,
      int excessUnits,
      boolean illegal,
      boolean supplyLegal,
      boolean demandLegal,
      OptionalLong exportMarketSharePpm,
      OptionalLong marketValueSharePpm,
      OptionalLong maxExportGlobal,
      OptionalLong maxExportForFaction,
      OptionalLong marketValueRaw,
      OptionalLong marketValueOutsideFactionRaw,
      String sourceHash) {
    this.id = id;
    this.displayName = displayName;
    this.sourceModId = sourceModId;
    this.tags = tags;
    this.demandClass = demandClass;
    this.availableUnits = availableUnits;
    this.maxSupplyUnits = maxSupplyUnits;
    this.maxDemandUnits = maxDemandUnits;
    this.stockpileUnits = stockpileUnits;
    this.basePriceRaw = basePriceRaw;
    this.supplyPriceRaw = supplyPriceRaw;
    this.demandPriceRaw = demandPriceRaw;
    this.exportIncome = exportIncome;
    this.demandValue = demandValue;
    this.deficitUnits = deficitUnits;
    this.excessUnits = excessUnits;
    this.illegal = illegal;
    this.supplyLegal = supplyLegal;
    this.demandLegal = demandLegal;
    this.exportMarketSharePpm = exportMarketSharePpm;
    this.marketValueSharePpm = marketValueSharePpm;
    this.maxExportGlobal = maxExportGlobal;
    this.maxExportForFaction = maxExportForFaction;
    this.marketValueRaw = marketValueRaw;
    this.marketValueOutsideFactionRaw = marketValueOutsideFactionRaw;
    this.sourceHash = requireProjectedSourceHash(sourceHash);
  }

  /** 返回绑定 Rust 投影来源哈希的新不可变观察。 */
  GameCommodityObservation withProjectedSourceHash(String projectedSourceHash) {
    return new GameCommodityObservation(
        id,
        displayName,
        sourceModId,
        tags,
        demandClass,
        availableUnits,
        maxSupplyUnits,
        maxDemandUnits,
        stockpileUnits,
        basePriceRaw,
        supplyPriceRaw,
        demandPriceRaw,
        exportIncome,
        demandValue,
        deficitUnits,
        excessUnits,
        illegal,
        supplyLegal,
        demandLegal,
        exportMarketSharePpm,
        marketValueSharePpm,
        maxExportGlobal,
        maxExportForFaction,
        marketValueRaw,
        marketValueOutsideFactionRaw,
        projectedSourceHash);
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

  public String demandClass() {
    return demandClass;
  }

  public List<String> tags() {
    return Collections.unmodifiableList(new ArrayList<String>(tags));
  }

  public int availableUnits() {
    return availableUnits;
  }

  public int maxSupplyUnits() {
    return maxSupplyUnits;
  }

  public int maxDemandUnits() {
    return maxDemandUnits;
  }

  public long stockpileUnits() {
    return stockpileUnits;
  }

  public long basePriceRaw() {
    return basePriceRaw;
  }

  public long supplyPriceRaw() {
    return supplyPriceRaw;
  }

  public long demandPriceRaw() {
    return demandPriceRaw;
  }

  public int exportIncome() {
    return exportIncome;
  }

  public int demandValue() {
    return demandValue;
  }

  public int deficitUnits() {
    return deficitUnits;
  }

  public int excessUnits() {
    return excessUnits;
  }

  public boolean illegal() {
    return illegal;
  }

  public boolean supplyLegal() {
    return supplyLegal;
  }

  public boolean demandLegal() {
    return demandLegal;
  }

  public OptionalLong exportMarketSharePpm() {
    return exportMarketSharePpm;
  }

  public OptionalLong marketValueSharePpm() {
    return marketValueSharePpm;
  }

  public OptionalLong maxExportGlobal() {
    return maxExportGlobal;
  }

  public OptionalLong maxExportForFaction() {
    return maxExportForFaction;
  }

  public OptionalLong marketValueRaw() {
    return marketValueRaw;
  }

  public OptionalLong marketValueOutsideFactionRaw() {
    return marketValueOutsideFactionRaw;
  }

  public String sourceHash() {
    if (sourceHash == null) {
      throw new IllegalStateException(
          "commodity observation source hash must be projected by Rust ABI138");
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

  private static List<String> immutableSorted(List<String> values) {
    // 先 trim 和去重再冻结，确保观察顺序与输入列表顺序无关。
    TreeSet<String> sorted = new TreeSet<String>();
    for (String value : Objects.requireNonNull(values, "tags")) {
      String checked = Objects.requireNonNull(value, "tags element").trim();
      if (!checked.isEmpty()) {
        sorted.add(checked);
      }
    }
    return Collections.unmodifiableList(new ArrayList<String>(sorted));
  }

  private static OptionalLong requireOptionalNonNegative(OptionalLong value, String field) {
    Objects.requireNonNull(value, field);
    if (value.isPresent() && value.getAsLong() < 0L) {
      throw new IllegalArgumentException(field + " must be non-negative when present");
    }
    return value;
  }
}
