/*
 * 职责：验证 ABI138 市场分类 typed 请求、哈希绑定与结果闭合。
 * 边界：使用纯值观察与假 typed 调用，不加载 DLL、不访问游戏或存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collections;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbEconomyObservationAssemblyClassificationBatchViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblyRequestV1KindV1;
import sxb.protocol.SxbOp138AssembleEconomyObservationRequestV1T;
import sxb.protocol.SxbOp138AssembleEconomyObservationResultV1T;

class StarsectorEconomyClassifierAdapterTest {
  @Test
  void sendsGeneratedMarketClassificationRequestAndBindsReturnedHashes() {
    EconomySectorClassificationBatchV1 expected =
        new EconomySectorClassificationBatchV1(Collections.emptyList());
    AtomicReference<SxbOp138AssembleEconomyObservationRequestV1T> captured =
        new AtomicReference<SxbOp138AssembleEconomyObservationRequestV1T>();
    StarsectorEconomyClassifierAdapter adapter =
        new StarsectorEconomyClassifierAdapter(
            (operation, body, origin, key) -> {
              captured.set((SxbOp138AssembleEconomyObservationRequestV1T) body);
              return classificationResponse(expected);
            });

    EconomySectorClassificationBatchV1 result =
        adapter.classify(Collections.singletonList(market()));

    assertEquals(
        SxbEconomyObservationAssemblyRequestV1KindV1.ClassifyMarkets, captured.get().getTag());
    assertEquals(1, captured.get().getClassifyMarketsMarkets().length);
    assertEquals("market-a", captured.get().getClassifyMarketsMarkets()[0].getMarketId());
    assertEquals(138, LiveOperation.ASSEMBLE_ECONOMY_OBSERVATION);
    assertEquals(expected.observationSetHash(), result.observationSetHash());
    assertEquals(expected.classificationHash(), result.classificationHash());
    assertEquals(0, result.results().size());
  }

  @Test
  void rejectsMissingClassificationResult() {
    StarsectorEconomyClassifierAdapter adapter =
        new StarsectorEconomyClassifierAdapter(
            (operation, body, origin, key) ->
                GeneratedLiveOperationBindingsV1.response(
                    LiveOperation.ASSEMBLE_ECONOMY_OBSERVATION,
                    LiveStatus.CLASSIFIED,
                    null,
                    new SxbOp138AssembleEconomyObservationResultV1T()));
    assertThrows(
        IllegalStateException.class, () -> adapter.classify(Collections.singletonList(market())));
  }

  private static ResponseEnvelopeV1T classificationResponse(
      EconomySectorClassificationBatchV1 expected) {
    SxbEconomyObservationAssemblyClassificationBatchViewV1T view =
        new SxbEconomyObservationAssemblyClassificationBatchViewV1T();
    view.setObservationSetHash(expected.observationSetHash());
    view.setClassificationHash(expected.classificationHash());
    view.setResults(new sxb.protocol.SxbEconomyObservationAssemblyClassificationResultViewV1T[0]);
    SxbOp138AssembleEconomyObservationResultV1T result =
        new SxbOp138AssembleEconomyObservationResultV1T();
    result.setClassification(view);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.ASSEMBLE_ECONOMY_OBSERVATION, LiveStatus.CLASSIFIED, null, result);
  }

  private static GameMarketObservation market() {
    return new GameMarketObservation(
        "market-a",
        "Market A",
        "Hegemony",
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
        Collections.singletonList(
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
                OptionalLong.of(300L))),
        Collections.<GameCommodityObservation>emptyList());
  }
}
