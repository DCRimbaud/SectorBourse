/*
 * 职责：验证 ABI138 原始来源投影的生成请求、哈希映射与数量闭合。
 * 边界：使用纯值观察与假 typed 调用，不加载 DLL、不访问游戏或存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collections;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedCallV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbEconomyObservationAssemblyProjectedHashViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblyProjectedIndustryViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblyRequestV1KindV1;
import sxb.protocol.SxbEconomyObservationAssemblySourceProjectionViewV1T;
import sxb.protocol.SxbOp138AssembleEconomyObservationRequestV1T;
import sxb.protocol.SxbOp138AssembleEconomyObservationResultV1T;

class GameObservationSourceProjectionV1Test {
  private static final String CONDITION_HASH = "a".repeat(64);
  private static final String PRICE_HASH = "b".repeat(64);
  private static final String INDUSTRY_HASH = "c".repeat(64);
  private static final String MARKET_HASH = "d".repeat(64);

  @Test
  void projectsTypedConditionsAndPriceUpdates() {
    GameMarketConditionObservation condition =
        new GameMarketConditionObservation(
            "condition.test",
            "instance-1",
            "core",
            Collections.<String>emptyList(),
            Collections.singletonList("supply"));
    GamePriceUpdateObservation update =
        new GamePriceUpdateObservation(
            "market-a",
            "commodity-a",
            GamePriceUpdateObservation.StateV1.CHEAP,
            OptionalLong.of(10_000L),
            OptionalLong.of(20_000L),
            OptionalLong.empty(),
            OptionalLong.of(500L),
            42L);
    LiveRuntimeTypedCallV1 delivery =
        (operation, typedBody, origin, key) -> {
          assertEquals(LiveOperation.ASSEMBLE_ECONOMY_OBSERVATION, operation);
          assertEquals(LiveRuntimeOperationContextV1.Origin.OBSERVER, origin);
          SxbOp138AssembleEconomyObservationRequestV1T request =
              (SxbOp138AssembleEconomyObservationRequestV1T) typedBody;
          assertEquals(
              SxbEconomyObservationAssemblyRequestV1KindV1.ProjectObservationSources,
              request.getTag());
          return sourceResponse(request.getConditions().length, request.getPriceUpdates().length);
        };
    GameObservationSourceProjectionV1 projection = new GameObservationSourceProjectionV1(delivery);

    assertEquals(
        Collections.singletonList(CONDITION_HASH),
        projection.projectConditions(Collections.singletonList(condition)));
    assertEquals(
        Collections.singletonList(PRICE_HASH),
        projection.projectPriceUpdates(Collections.singletonList(update)));
  }

  @Test
  void rejectsProjectionCountMismatchAndDomainError() {
    GameObservationSourceProjectionV1 mismatch =
        new GameObservationSourceProjectionV1(
            (operation, body, origin, key) -> sourceResponse(0, 0));
    assertThrows(
        IllegalStateException.class,
        () ->
            mismatch.projectConditions(
                Collections.singletonList(
                    new GameMarketConditionObservation(
                        "condition.test",
                        "instance-1",
                        "core",
                        Collections.<String>emptyList(),
                        Collections.<String>emptyList()))));
  }

  @Test
  void industryEvidenceProjectionSkipsCommoditiesConditionsAndMarketHashes() {
    GameIndustryObservation industry =
        new GameIndustryObservation(
            "heavyindustry",
            "Heavy Industry",
            "core",
            Collections.<String>emptyList(),
            true,
            false,
            false,
            true,
            false,
            false,
            false,
            OptionalLong.of(30_000L),
            OptionalLong.of(10_000L),
            OptionalLong.of(60_000L),
            Collections.<String>emptyList(),
            Collections.<String>emptyList(),
            OptionalLong.of(500L),
            OptionalLong.of(300L));
    GameMarketObservation market =
        new GameMarketObservation(
            "market-a",
            "Market A",
            "hegemony",
            "Hegemony",
            5,
            false,
            OptionalLong.of(50_000L),
            OptionalLong.empty(),
            OptionalLong.empty(),
            OptionalLong.empty(),
            OptionalLong.of(30_000L),
            OptionalLong.of(10_000L),
            Collections.<String>emptyList(),
            Collections.singletonList("Heavy Industry"),
            Collections.singletonList("heavyindustry"),
            0,
            Collections.singletonList(industry),
            Collections.<GameCommodityObservation>emptyList(),
            Collections.<GameMarketConditionObservation>emptyList());
    AtomicReference<SxbOp138AssembleEconomyObservationRequestV1T> captured =
        new AtomicReference<SxbOp138AssembleEconomyObservationRequestV1T>();
    GameObservationSourceProjectionV1 projection =
        new GameObservationSourceProjectionV1(
            (operation, typedBody, origin, key) -> {
              assertEquals(LiveOperation.ASSEMBLE_ECONOMY_OBSERVATION, operation);
              SxbOp138AssembleEconomyObservationRequestV1T request =
                  (SxbOp138AssembleEconomyObservationRequestV1T) typedBody;
              captured.set(request);
              return industryEvidenceResponse();
            });

    List<GameObservationSourceProjectionV1.IndustryProjectionV1> result =
        projection.projectIndustryEvidence(
            Collections.singletonList(market),
            Collections.singletonMap(
                industry,
                Collections
                    .<StarsectorIndustryDisruptionEvidenceRegistryV1.SourceCandidateV1>
                        emptyList()));

    SxbOp138AssembleEconomyObservationRequestV1T request = captured.get();
    assertEquals(
        SxbEconomyObservationAssemblyRequestV1KindV1.ProjectObservationSources, request.getTag());
    assertEquals(1, request.getIndustries().length);
    assertEquals(0, request.getCommodities().length);
    assertEquals(0, request.getConditions().length);
    assertEquals(0, request.getPriceUpdates().length);
    assertEquals(0, request.getEvents().length);
    assertEquals(1, request.getProjectObservationSourcesMarkets().length);
    assertEquals(1, result.size());
    assertEquals(INDUSTRY_HASH, result.get(0).sourceHash());
    assertEquals(OptionalLong.of(700L), result.get(0).evidence().permanentDamageMinorUnits());
    assertEquals(OptionalLong.of(900L), result.get(0).evidence().restartCostMinorUnits());
  }

  private static ResponseEnvelopeV1T industryEvidenceResponse() {
    SxbEconomyObservationAssemblyProjectedIndustryViewV1T industry =
        new SxbEconomyObservationAssemblyProjectedIndustryViewV1T();
    industry.setSourceHash(INDUSTRY_HASH);
    industry.setHasPermanentDamageMinorUnits(true);
    industry.setPermanentDamageMinorUnits(700L);
    industry.setHasRestartCostMinorUnits(true);
    industry.setRestartCostMinorUnits(900L);
    SxbEconomyObservationAssemblySourceProjectionViewV1T projection =
        new SxbEconomyObservationAssemblySourceProjectionViewV1T();
    projection.setIndustries(
        new SxbEconomyObservationAssemblyProjectedIndustryViewV1T[] {industry});
    projection.setCommodities(new SxbEconomyObservationAssemblyProjectedHashViewV1T[0]);
    projection.setConditions(new SxbEconomyObservationAssemblyProjectedHashViewV1T[0]);
    projection.setPriceUpdates(new SxbEconomyObservationAssemblyProjectedHashViewV1T[0]);
    projection.setEvents(new SxbEconomyObservationAssemblyProjectedHashViewV1T[0]);
    projection.setMarkets(
        new SxbEconomyObservationAssemblyProjectedHashViewV1T[] {hashView(MARKET_HASH)});
    SxbOp138AssembleEconomyObservationResultV1T result =
        new SxbOp138AssembleEconomyObservationResultV1T();
    result.setSourceProjection(projection);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.ASSEMBLE_ECONOMY_OBSERVATION, LiveStatus.PROJECTED, null, result);
  }

  private static ResponseEnvelopeV1T sourceResponse(int conditionCount, int priceUpdateCount) {
    SxbEconomyObservationAssemblyProjectedHashViewV1T[] conditions =
        new SxbEconomyObservationAssemblyProjectedHashViewV1T[conditionCount];
    for (int index = 0; index < conditionCount; index++) {
      conditions[index] = hashView(CONDITION_HASH);
    }
    SxbEconomyObservationAssemblyProjectedHashViewV1T[] priceUpdates =
        new SxbEconomyObservationAssemblyProjectedHashViewV1T[priceUpdateCount];
    for (int index = 0; index < priceUpdateCount; index++) {
      priceUpdates[index] = hashView(PRICE_HASH);
    }
    SxbEconomyObservationAssemblySourceProjectionViewV1T projection =
        new SxbEconomyObservationAssemblySourceProjectionViewV1T();
    projection.setIndustries(new SxbEconomyObservationAssemblyProjectedIndustryViewV1T[0]);
    projection.setCommodities(new SxbEconomyObservationAssemblyProjectedHashViewV1T[0]);
    projection.setConditions(conditions);
    projection.setPriceUpdates(priceUpdates);
    projection.setEvents(new SxbEconomyObservationAssemblyProjectedHashViewV1T[0]);
    projection.setMarkets(new SxbEconomyObservationAssemblyProjectedHashViewV1T[0]);
    SxbOp138AssembleEconomyObservationResultV1T result =
        new SxbOp138AssembleEconomyObservationResultV1T();
    result.setSourceProjection(projection);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.ASSEMBLE_ECONOMY_OBSERVATION, LiveStatus.PROJECTED, null, result);
  }

  private static SxbEconomyObservationAssemblyProjectedHashViewV1T hashView(String hash) {
    SxbEconomyObservationAssemblyProjectedHashViewV1T view =
        new SxbEconomyObservationAssemblyProjectedHashViewV1T();
    view.setSourceHash(hash);
    return view;
  }
}
