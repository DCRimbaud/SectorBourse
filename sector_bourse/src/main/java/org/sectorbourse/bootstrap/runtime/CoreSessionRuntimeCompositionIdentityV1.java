/*
 * 职责：由 runtime 标识、初始市场和策略派生确定性的组件身份与 compositionHash。
 * 边界：不读取可变 runtime、不持久化对象；哈希公式委托 contracts.runtime 共享实现。
 * 失败语义：空市场、主工具缺失或配置不一致时拒绝构造。
 */
package org.sectorbourse.bootstrap.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;
import org.sectorbourse.contracts.runtime.RuntimeCompositionHashV1;

/** 核心会话 runtime 组合身份的单一公式。 */
public final class CoreSessionRuntimeCompositionIdentityV1 {
  private CoreSessionRuntimeCompositionIdentityV1() {}

  /** 从调用方已校验的初始市场与配置派生 runtime 身份。 */
  public static SessionRuntimeIdentityV1 derive(
      String runtimeId,
      GenerationId generationId,
      Map<String, FillStagedCommitMarketStateV1> markets,
      FillImpactTransitionPolicyV1 impactPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      MarketRuntimeConfigurationV1 configuration) {
    Objects.requireNonNull(markets, "markets");
    Objects.requireNonNull(configuration, "configuration");
    if (markets.isEmpty()) {
      throw new IllegalArgumentException("markets must not be empty");
    }
    if (!markets.containsKey(configuration.primaryInstrumentId())) {
      throw new IllegalArgumentException(
          "market configuration primary instrument is not present in markets");
    }
    if (markets.size() == 1) {
      return buildIdentity(
          runtimeId,
          generationId,
          markets.values().iterator().next(),
          impactPolicy,
          reservationPolicy);
    }
    EnumMap<SessionRuntimeComponentV1, String> components =
        new EnumMap<SessionRuntimeComponentV1, String>(SessionRuntimeComponentV1.class);
    List<String> componentIds = new ArrayList<String>();
    for (SessionRuntimeComponentV1 component : SessionRuntimeComponentV1.values()) {
      String componentId = runtimeId + "/" + component.name();
      components.put(component, componentId);
      componentIds.add(componentId);
    }
    String compositionHash =
        RuntimeCompositionHashV1.forInitialMarkets(
            runtimeId,
            generationId,
            markets,
            impactPolicy,
            reservationPolicy,
            configuration,
            componentIds);
    return new SessionRuntimeIdentityV1(runtimeId, generationId, components, compositionHash);
  }

  private static SessionRuntimeIdentityV1 buildIdentity(
      String runtimeId,
      GenerationId generationId,
      FillStagedCommitMarketStateV1 market,
      FillImpactTransitionPolicyV1 impactPolicy,
      OrderReservationPolicyV1 reservationPolicy) {
    EnumMap<SessionRuntimeComponentV1, String> components =
        new EnumMap<SessionRuntimeComponentV1, String>(SessionRuntimeComponentV1.class);
    List<String> componentIds = new ArrayList<String>();
    for (SessionRuntimeComponentV1 component : SessionRuntimeComponentV1.values()) {
      String componentId = runtimeId + "/" + component.name();
      components.put(component, componentId);
      componentIds.add(componentId);
    }
    String instrumentId = market.snapshot().instrumentId();
    MarketRuntimeConfigurationV1 configuration =
        new MarketRuntimeConfigurationV1(instrumentId, true, 1, true, false);
    String compositionHash =
        RuntimeCompositionHashV1.forInitialMarkets(
            runtimeId,
            generationId,
            Collections.singletonMap(instrumentId, market),
            impactPolicy,
            reservationPolicy,
            configuration,
            componentIds);
    return new SessionRuntimeIdentityV1(runtimeId, generationId, components, compositionHash);
  }
}
