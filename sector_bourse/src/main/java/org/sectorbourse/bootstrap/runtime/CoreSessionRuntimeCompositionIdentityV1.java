/*
 * 职责：定义 CoreSessionRuntime 的显式 Rust 组合身份端口，并校验端口返回的组件闭包。
 * 边界：不实现组件或哈希公式，不构造市场状态，也不保留 Java 计算回退。
 * 失败语义：未绑定端口、空市场、主工具缺失、组件闭包不闭合或哈希非法时均 fail closed。
 * 最近修改：2026-12-20。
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

/** 核心会话 runtime 组合身份的显式 Rust 端口合同。 */
public final class CoreSessionRuntimeCompositionIdentityV1 {
  private CoreSessionRuntimeCompositionIdentityV1() {}

  /** 计算 runtime 组件身份和单/多 lane 组合摘要的显式端口。 */
  public interface PortV1 {
    /** 从完整初始市场、策略与配置派生组件身份和组合摘要。 */
    DerivedIdentityV1 deriveRuntimeIdentity(
        String runtimeId,
        GenerationId generationId,
        Map<String, FillStagedCommitMarketStateV1> markets,
        FillImpactTransitionPolicyV1 impactPolicy,
        OrderReservationPolicyV1 reservationPolicy,
        MarketRuntimeConfigurationV1 configuration);

    /** 返回未绑定端口；任何调用都会显式失败。 */
    static PortV1 unbound() {
      return new PortV1() {
        @Override
        public DerivedIdentityV1 deriveRuntimeIdentity(
            String runtimeId,
            GenerationId generationId,
            Map<String, FillStagedCommitMarketStateV1> markets,
            FillImpactTransitionPolicyV1 impactPolicy,
            OrderReservationPolicyV1 reservationPolicy,
            MarketRuntimeConfigurationV1 configuration) {
          throw new IllegalStateException("runtime composition identity port is unbound");
        }
      };
    }
  }

  /** 从显式端口结果构建已验证 runtime 身份。 */
  public static SessionRuntimeIdentityV1 derive(
      PortV1 port,
      String runtimeId,
      GenerationId generationId,
      Map<String, FillStagedCommitMarketStateV1> markets,
      FillImpactTransitionPolicyV1 impactPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      MarketRuntimeConfigurationV1 configuration) {
    Objects.requireNonNull(port, "port");
    Objects.requireNonNull(runtimeId, "runtimeId");
    Objects.requireNonNull(generationId, "generationId");
    Objects.requireNonNull(markets, "markets");
    Objects.requireNonNull(impactPolicy, "impactPolicy");
    Objects.requireNonNull(reservationPolicy, "reservationPolicy");
    Objects.requireNonNull(configuration, "configuration");
    if (markets.isEmpty()) {
      throw new IllegalArgumentException("markets must not be empty");
    }
    if (!markets.containsKey(configuration.primaryInstrumentId())) {
      throw new IllegalArgumentException(
          "market configuration primary instrument is not present in markets");
    }
    DerivedIdentityV1 derived =
        Objects.requireNonNull(
            port.deriveRuntimeIdentity(
                runtimeId, generationId, markets, impactPolicy, reservationPolicy, configuration),
            "runtime composition identity port result");
    SessionRuntimeComponentV1[] expected = SessionRuntimeComponentV1.values();
    if (derived.components().size() != expected.length) {
      throw new IllegalStateException("runtime composition identity component set is incomplete");
    }
    EnumMap<SessionRuntimeComponentV1, String> components =
        new EnumMap<SessionRuntimeComponentV1, String>(SessionRuntimeComponentV1.class);
    for (int index = 0; index < expected.length; index++) {
      ComponentIdentityV1 component = derived.components().get(index);
      if (component.component() != expected[index]) {
        throw new IllegalStateException(
            "runtime composition identity component order is not canonical");
      }
      components.put(component.component(), component.componentId());
    }
    return new SessionRuntimeIdentityV1(
        runtimeId, generationId, components, derived.compositionHash());
  }

  /** Rust 返回的组件身份闭包与组合摘要。 */
  public static final class DerivedIdentityV1 {
    private final List<ComponentIdentityV1> components;
    private final String compositionHash;

    /** 创建不可变端口结果。 */
    public DerivedIdentityV1(List<ComponentIdentityV1> components, String compositionHash) {
      Objects.requireNonNull(components, "components");
      List<ComponentIdentityV1> copied = new ArrayList<ComponentIdentityV1>(components.size());
      for (ComponentIdentityV1 component : components) {
        copied.add(Objects.requireNonNull(component, "component"));
      }
      this.components = Collections.unmodifiableList(copied);
      this.compositionHash = Objects.requireNonNull(compositionHash, "compositionHash");
    }

    /** 返回按固定组件顺序排列的身份闭包。 */
    public List<ComponentIdentityV1> components() {
      return components;
    }

    /** 返回规范组合摘要。 */
    public String compositionHash() {
      return compositionHash;
    }
  }

  /** 单个 runtime 组件的稳定身份。 */
  public static final class ComponentIdentityV1 {
    private final SessionRuntimeComponentV1 component;
    private final String componentId;

    /** 创建单个组件身份。 */
    public ComponentIdentityV1(SessionRuntimeComponentV1 component, String componentId) {
      this.component = Objects.requireNonNull(component, "component");
      this.componentId = Objects.requireNonNull(componentId, "componentId");
    }

    /** 返回组件枚举身份。 */
    public SessionRuntimeComponentV1 component() {
      return component;
    }

    /** 返回确定性子组件标识。 */
    public String componentId() {
      return componentId;
    }
  }
}
