/*
 * 测试职责：以独立参考算法提供 runtime 组合身份端口，供不加载原生 DLL 的 Java 单元测试使用。
 * 边界：仅存在于 src/test，不进入生产 JAR，也不作为生产回退路径。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.testfixtures;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.sectorbourse.application.company.CompanyCatalogIdentityMigrationServiceV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeCompositionIdentityV1;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeComponentV1;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;

/** 测试专用 runtime 组合身份参考端口。 */
public final class TestRuntimeCompositionIdentityPortV1
    implements CoreSessionRuntimeCompositionIdentityV1.PortV1,
        CompanyCatalogIdentityMigrationServiceV1.PortV1 {
  /** 无状态共享实例。 */
  public static final TestRuntimeCompositionIdentityPortV1 INSTANCE =
      new TestRuntimeCompositionIdentityPortV1();

  private TestRuntimeCompositionIdentityPortV1() {}

  @Override
  public CoreSessionRuntimeCompositionIdentityV1.DerivedIdentityV1 deriveRuntimeIdentity(
      String runtimeId,
      GenerationId generationId,
      Map<String, FillStagedCommitMarketStateV1> markets,
      FillImpactTransitionPolicyV1 impactPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      MarketRuntimeConfigurationV1 configuration) {
    Objects.requireNonNull(runtimeId, "runtimeId");
    Objects.requireNonNull(generationId, "generationId");
    Objects.requireNonNull(markets, "markets");
    Objects.requireNonNull(impactPolicy, "impactPolicy");
    Objects.requireNonNull(reservationPolicy, "reservationPolicy");
    Objects.requireNonNull(configuration, "configuration");
    List<CoreSessionRuntimeCompositionIdentityV1.ComponentIdentityV1> components =
        new ArrayList<CoreSessionRuntimeCompositionIdentityV1.ComponentIdentityV1>();
    List<String> componentIds = new ArrayList<String>();
    for (SessionRuntimeComponentV1 component : SessionRuntimeComponentV1.values()) {
      String componentId = runtimeId + "/" + component.name();
      components.add(
          new CoreSessionRuntimeCompositionIdentityV1.ComponentIdentityV1(component, componentId));
      componentIds.add(componentId);
    }
    String compositionHash =
        compositionHash(
            runtimeId,
            generationId,
            markets,
            impactPolicy,
            reservationPolicy,
            configuration,
            componentIds);
    return new CoreSessionRuntimeCompositionIdentityV1.DerivedIdentityV1(
        components, compositionHash);
  }

  @Override
  public String recoverPortfolioCompositionHash(
      String runtimeId,
      GenerationId generationId,
      RuntimeFillPortfolioSnapshotV1 portfolio,
      FillImpactTransitionPolicyV1 impactPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      List<String> componentIds) {
    Objects.requireNonNull(portfolio, "portfolio");
    Objects.requireNonNull(componentIds, "componentIds");
    TreeMap<String, FillStagedCommitMarketStateV1> initialMarkets =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    for (Map.Entry<String, org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1> entry :
        portfolio.markets().entrySet()) {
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
    return compositionHash(
        runtimeId,
        generationId,
        initialMarkets,
        impactPolicy,
        reservationPolicy,
        configuration,
        componentIds);
  }

  private static String compositionHash(
      String runtimeId,
      GenerationId generationId,
      Map<String, FillStagedCommitMarketStateV1> markets,
      FillImpactTransitionPolicyV1 impactPolicy,
      OrderReservationPolicyV1 reservationPolicy,
      MarketRuntimeConfigurationV1 configuration,
      List<String> componentIds) {
    if (markets.isEmpty() || componentIds.isEmpty()) {
      throw new IllegalArgumentException("markets and componentIds must not be empty");
    }
    if (!markets.containsKey(configuration.primaryInstrumentId())) {
      throw new IllegalArgumentException(
          "market configuration primary instrument is not present in markets");
    }
    List<String> fields = new ArrayList<String>();
    fields.add(runtimeId);
    fields.add(generationId.value());
    fields.add(impactPolicy.policyHash());
    fields.add(reservationPolicy.policyHash());
    boolean multiLane = markets.size() > 1;
    if (multiLane) {
      fields.add(configuration.configurationHash());
      fields.add(Integer.toString(markets.size()));
      for (Map.Entry<String, FillStagedCommitMarketStateV1> entry :
          new TreeMap<String, FillStagedCommitMarketStateV1>(markets).entrySet()) {
        fields.add(entry.getKey());
        appendMarket(fields, entry.getValue());
      }
    } else {
      appendMarket(fields, markets.values().iterator().next());
    }
    fields.addAll(componentIds);
    return sha256(
        multiLane
            ? "SECTOR_BOURSE_SESSION_RUNTIME_COMPOSITION_MULTI_V1"
            : "SECTOR_BOURSE_SESSION_RUNTIME_COMPOSITION_V1",
        fields);
  }

  private static void appendMarket(List<String> fields, FillStagedCommitMarketStateV1 market) {
    fields.add(market.snapshot().snapshotHash());
    fields.add(market.dayState().liquidityDayStateHash());
    fields.add(market.impactState().impactStateHash());
    fields.add(Long.toString(market.executablePrice().raw()));
    fields.add(market.instrumentStatus().name());
    fields.add(market.availability().name());
    if (market.participantContext().isPresent()) {
      fields.add(market.participantContext().get().contextHash());
    }
  }

  private static String sha256(String domain, List<String> values) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      update(digest, domain);
      for (String value : values) {
        update(digest, value);
      }
      byte[] bytes = digest.digest();
      StringBuilder output = new StringBuilder(bytes.length * 2);
      for (byte value : bytes) {
        int unsigned = value & 0xff;
        output.append(Character.forDigit(unsigned >>> 4, 16));
        output.append(Character.forDigit(unsigned & 0x0f, 16));
      }
      return output.toString();
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }
}
