/*
 * 职责：在一次变更屏障租约内冻结全部已提交市场 lane，供报价同步、时钟 fence 和 UI 修订检测复用。
 * 边界：只包含市场状态，不捕获账户、持仓、订单、成交历史或风险组合快照。
 * 不变量：主 lane 存在，工具键与状态身份一致，且全部 lane 共享 generation/day/tick；revisionKey 只按需生成一次。
 * 最近修改：2026-12-10。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;

/** 高频市场报价同步使用的最小不可变已提交状态。 */
public final class CommittedMarketQuoteSnapshotV1 {
  private final SessionRuntimeIdentityV1 identity;
  private final FillStagedCommitMarketStateV1 primary;
  private final Map<String, FillStagedCommitMarketStateV1> markets;

  /** 高频报价同步通常不读取该值，首次 UI 修订检测时才构造全市场稳定键。 */
  private volatile String revisionKey;

  CommittedMarketQuoteSnapshotV1(
      SessionRuntimeIdentityV1 identity,
      FillStagedCommitMarketStateV1 primary,
      Map<String, FillStagedCommitMarketStateV1> markets) {
    this.identity = Objects.requireNonNull(identity, "identity");
    this.primary = Objects.requireNonNull(primary, "primary");
    Objects.requireNonNull(markets, "markets");
    if (markets.isEmpty()) {
      throw new IllegalArgumentException("markets must not be empty");
    }
    TreeMap<String, FillStagedCommitMarketStateV1> copied =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    String generation = identity.generationId().value();
    long day = primary.snapshot().dayId();
    long tick = primary.snapshot().tick();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : markets.entrySet()) {
      String instrumentId = Objects.requireNonNull(entry.getKey(), "instrumentId");
      FillStagedCommitMarketStateV1 market = Objects.requireNonNull(entry.getValue(), "market");
      if (!instrumentId.equals(market.snapshot().instrumentId())
          || !generation.equals(market.snapshot().generationId())
          || day != market.snapshot().dayId()
          || tick != market.snapshot().tick()) {
        throw new IllegalArgumentException("committed market lanes do not share one fence");
      }
      copied.put(instrumentId, market);
    }
    if (!primary.equals(copied.get(primary.snapshot().instrumentId()))) {
      throw new IllegalArgumentException("primary market is absent from the committed lane set");
    }
    this.markets = Collections.unmodifiableMap(copied);
  }

  /** 返回运行时身份。 */
  public SessionRuntimeIdentityV1 identity() {
    return identity;
  }

  /** 返回配置指定的主市场 lane。 */
  public FillStagedCommitMarketStateV1 primary() {
    return primary;
  }

  /** 返回按工具身份稳定排序的全部已提交 lane。 */
  public Map<String, FillStagedCommitMarketStateV1> markets() {
    return markets;
  }

  /** 返回覆盖身份、时钟和每个市场提交哈希的稳定轻量修订键。 */
  public String revisionKey() {
    String current = revisionKey;
    if (current != null) {
      return current;
    }
    synchronized (this) {
      current = revisionKey;
      if (current == null) {
        current = buildRevisionKey();
        revisionKey = current;
      }
    }
    return current;
  }

  private String buildRevisionKey() {
    StringBuilder out = new StringBuilder(512);
    out.append(identity.runtimeId())
        .append('|')
        .append(identity.generationId().value())
        .append('|')
        .append(identity.compositionHash())
        .append('|')
        .append(markets.size());
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : markets.entrySet()) {
      FillStagedCommitMarketStateV1 market = entry.getValue();
      out.append('|')
          .append(entry.getKey())
          .append(':')
          .append(market.snapshot().dayId())
          .append(':')
          .append(market.snapshot().tick())
          .append(':')
          .append(market.snapshot().stateVersion())
          .append(':')
          .append(market.snapshot().snapshotHash())
          .append(':')
          .append(market.dayState().stateVersion())
          .append(':')
          .append(market.dayState().liquidityDayStateHash());
    }
    return out.toString();
  }
}
