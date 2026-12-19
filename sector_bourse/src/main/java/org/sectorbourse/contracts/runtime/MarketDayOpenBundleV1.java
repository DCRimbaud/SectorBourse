// 不可变哈希绑定的次日开盘状态包，按品种聚合 FillStagedCommitMarketStateV1 通道。
// 构造时校验：dayId 非负、通道非空、各通道品种与 dayId 一致、tick 游标与 tick 消耗均为零、全部通道共享同一 generationId。
// bundleHash 以固定域 SECTOR_BOURSE_MARKET_DAY_OPEN_BUNDLE_V1 对 dayId、通道数及各通道快照哈希、日状态哈希、冲击哈希、状态枚举与可执行价做
// SHA-256。
// 内部映射与品种列表为不可变副本，按品种字典序排列；构造失败即抛出 IllegalArgumentException，不产生半成品对象。

package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;

/** 不可变、哈希绑定的完整下一市场交易日开盘状态。 */
public final class MarketDayOpenBundleV1 {
  private static final String HASH_DOMAIN = "SECTOR_BOURSE_MARKET_DAY_OPEN_BUNDLE_V1";

  private final long dayId;
  private final Map<String, FillStagedCommitMarketStateV1> markets;
  private final List<String> instrumentIds;
  private final String bundleHash;

  /**
   * 创建一个经过校验的完整日开盘包。
   *
   * @param dayId 新的非负市场交易日
   * @param markets 按交易品种唯一的开盘状态
   * @throws NullPointerException 如果必需参数或元素为 {@code null}
   * @throws IllegalArgumentException 如果任一通道不是已同步的 tick 零点开盘状态
   */
  public MarketDayOpenBundleV1(long dayId, Map<String, FillStagedCommitMarketStateV1> markets) {
    if (dayId < 0L) {
      throw new IllegalArgumentException("dayId must be non-negative");
    }
    Objects.requireNonNull(markets, "markets");
    if (markets.isEmpty()) {
      throw new IllegalArgumentException("markets must not be empty");
    }
    this.dayId = dayId;
    TreeMap<String, FillStagedCommitMarketStateV1> copied =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    String generationId = null;
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : markets.entrySet()) {
      String instrumentId =
          RuntimeSnapshotText.requireIdentifier(entry.getKey(), "instrumentId", 128);
      FillStagedCommitMarketStateV1 market =
          Objects.requireNonNull(entry.getValue(), "openingMarket");
      if (!instrumentId.equals(market.snapshot().instrumentId())
          || !instrumentId.equals(market.dayState().instrumentId())
          || market.snapshot().dayId() != dayId
          || market.dayState().dayId() != dayId
          || market.snapshot().tick() != 0L
          || market.dayState().tickCursor() != 0L
          || market.dayState().dailyPlayerConsumed().units() != 0L) {
        throw new IllegalArgumentException(
            "day-open lane must match the bundle instrument, day, and zero cursor");
      }
      for (org.sectorbourse.contracts.market.Quantity consumed : market.dayState().tickConsumed()) {
        if (consumed.units() != 0L) {
          throw new IllegalArgumentException("day-open tick consumption must be zero");
        }
      }
      if (generationId == null) {
        generationId = market.snapshot().generationId();
      } else if (!generationId.equals(market.snapshot().generationId())) {
        throw new IllegalArgumentException("day-open lanes must share one generation");
      }
      copied.put(instrumentId, market);
    }
    this.markets = Collections.unmodifiableMap(copied);
    this.instrumentIds = Collections.unmodifiableList(new ArrayList<String>(copied.keySet()));
    this.bundleHash = computeHash(this);
  }

  /**
   * 返回新的市场交易日。
   *
   * @return 非负的交易日标识
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 按交易品种字典序返回通道状态。
   *
   * @return 不可变的交易品种到开盘状态映射
   */
  public Map<String, FillStagedCommitMarketStateV1> markets() {
    return markets;
  }

  /**
   * 按字典序返回通道标识。
   *
   * @return 不可变的交易品种标识列表
   */
  public List<String> instrumentIds() {
    return instrumentIds;
  }

  /**
   * 返回规范的开盘包哈希。
   *
   * @return 小写 SHA-256 摘要
   */
  public String bundleHash() {
    return bundleHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof MarketDayOpenBundleV1)) {
      return false;
    }
    MarketDayOpenBundleV1 that = (MarketDayOpenBundleV1) other;
    return dayId == that.dayId
        && markets.equals(that.markets)
        && instrumentIds.equals(that.instrumentIds)
        && bundleHash.equals(that.bundleHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(dayId, markets, instrumentIds, bundleHash);
  }

  private static String computeHash(MarketDayOpenBundleV1 bundle) {
    List<String> fields = new ArrayList<String>();
    fields.add(Long.toString(bundle.dayId));
    fields.add(Integer.toString(bundle.markets.size()));
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : bundle.markets.entrySet()) {
      FillStagedCommitMarketStateV1 market = entry.getValue();
      fields.add(entry.getKey());
      fields.add(market.snapshot().snapshotHash());
      fields.add(market.dayState().liquidityDayStateHash());
      fields.add(market.impactState().impactStateHash());
      fields.add(market.instrumentStatus().name());
      fields.add(market.availability().name());
      fields.add(Long.toString(market.executablePrice().raw()));
    }
    return RuntimeSnapshotDigest.sha256(HASH_DOMAIN, fields.toArray(new String[fields.size()]));
  }
}
