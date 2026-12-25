// 不可变哈希绑定的次日开盘状态包；校验、品种排序与 bundleHash 由 Rust ABI156 单源计算。

package org.sectorbourse.contracts.runtime;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import sxb.protocol.SxbContractClosureMarketDayOpenBundleResponseV1T;

/** 不可变、哈希绑定的完整下一市场交易日开盘状态。 */
public final class MarketDayOpenBundleV1 {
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
    Objects.requireNonNull(markets, "markets");
    SxbContractClosureMarketDayOpenBundleResponseV1T projected =
        RuntimeContractProtocolV1.marketDayOpenBundle(dayId, markets);
    this.dayId = dayId;
    String[] projectedIds = Objects.requireNonNull(projected.getInstrumentIds(), "instrumentIds");
    Map<String, FillStagedCommitMarketStateV1> copied =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    for (String instrumentId : projectedIds) {
      copied.put(instrumentId, Objects.requireNonNull(markets.get(instrumentId), "openingMarket"));
    }
    this.markets = Collections.unmodifiableMap(copied);
    this.instrumentIds = Collections.unmodifiableList(java.util.Arrays.asList(projectedIds));
    this.bundleHash = Objects.requireNonNull(projected.getBundleHash(), "bundleHash");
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
}
