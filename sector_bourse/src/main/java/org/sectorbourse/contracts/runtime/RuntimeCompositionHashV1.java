/*
 * 职责：由 runtime 标识、初始市场、策略、组合配置和组件标识派生 compositionHash。
 * 边界：只依赖不可变合同，不读取可变 runtime；供 bootstrap 与公司迁移共用同一公式。
 * 失败语义：空市场、缺少主工具或组件标识列表为空时拒绝计算。
 */
package org.sectorbourse.contracts.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationId;

/** 核心会话 runtime compositionHash 的纯合同公式。 */
public final class RuntimeCompositionHashV1 {
  private RuntimeCompositionHashV1() {}

  /** 从完整成交组合的初始 lane 派生可恢复 runtime 的 compositionHash。 */
  public static String forRecoveredPortfolio(
      String runtimeId,
      GenerationId generationId,
      RuntimeFillPortfolioSnapshotV1 portfolio,
      FillImpactTransitionPolicyV1 impactPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      List<String> componentIds) {
    Objects.requireNonNull(portfolio, "portfolio");
    Map<String, FillStagedCommitMarketStateV1> initialMarkets =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    for (Map.Entry<String, RuntimeFillSnapshotV1> entry : portfolio.markets().entrySet()) {
      if (entry.getValue().marketHistory().isEmpty()) {
        throw new IllegalArgumentException("fill portfolio lane has no initial market state");
      }
      initialMarkets.put(entry.getKey(), entry.getValue().marketHistory().get(0));
    }
    MarketRuntimeConfigurationV1 configuration =
        new MarketRuntimeConfigurationV1(
            portfolio.primaryInstrumentId(),
            true,
            Math.max(1, portfolio.instrumentIds().size()),
            true,
            false);
    return forInitialMarkets(
        runtimeId,
        generationId,
        initialMarkets,
        impactPolicy,
        reservationPolicy,
        configuration,
        componentIds);
  }

  /** 从调用方已校验的初始市场与配置派生 compositionHash。 */
  public static String forInitialMarkets(
      String runtimeId,
      GenerationId generationId,
      Map<String, FillStagedCommitMarketStateV1> markets,
      FillImpactTransitionPolicyV1 impactPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      MarketRuntimeConfigurationV1 configuration,
      List<String> componentIds) {
    Objects.requireNonNull(runtimeId, "runtimeId");
    Objects.requireNonNull(generationId, "generationId");
    Objects.requireNonNull(markets, "markets");
    Objects.requireNonNull(impactPolicy, "impactPolicy");
    Objects.requireNonNull(reservationPolicy, "reservationPolicy");
    Objects.requireNonNull(configuration, "configuration");
    Objects.requireNonNull(componentIds, "componentIds");
    if (markets.isEmpty() || componentIds.isEmpty()) {
      throw new IllegalArgumentException("markets and componentIds must not be empty");
    }
    if (!markets.containsKey(configuration.primaryInstrumentId())) {
      throw new IllegalArgumentException(
          "market configuration primary instrument is not present in markets");
    }
    List<String> hashValues = new ArrayList<String>();
    hashValues.add(runtimeId);
    hashValues.add(generationId.value());
    hashValues.add(impactPolicy.policyHash());
    hashValues.add(reservationPolicy.policyHash());
    boolean multiLane = markets.size() > 1;
    if (multiLane) {
      hashValues.add(configuration.configurationHash());
      hashValues.add(Integer.toString(markets.size()));
      for (Map.Entry<String, FillStagedCommitMarketStateV1> entry :
          new TreeMap<String, FillStagedCommitMarketStateV1>(markets).entrySet()) {
        hashValues.add(entry.getKey());
        appendMarket(hashValues, entry.getValue());
      }
    } else {
      appendMarket(hashValues, markets.values().iterator().next());
    }
    hashValues.addAll(componentIds);
    return RuntimeSnapshotDigest.sha256(
        multiLane
            ? "SECTOR_BOURSE_SESSION_RUNTIME_COMPOSITION_MULTI_V1"
            : "SECTOR_BOURSE_SESSION_RUNTIME_COMPOSITION_V1",
        hashValues.toArray(new String[hashValues.size()]));
  }

  private static void appendMarket(List<String> hashValues, FillStagedCommitMarketStateV1 market) {
    hashValues.add(market.snapshot().snapshotHash());
    hashValues.add(market.dayState().liquidityDayStateHash());
    hashValues.add(market.impactState().impactStateHash());
    hashValues.add(Long.toString(market.executablePrice().raw()));
    hashValues.add(market.instrumentStatus().name());
    hashValues.add(market.availability().name());
    if (market.participantContext().isPresent()) {
      hashValues.add(market.participantContext().get().contextHash());
    }
  }
}
