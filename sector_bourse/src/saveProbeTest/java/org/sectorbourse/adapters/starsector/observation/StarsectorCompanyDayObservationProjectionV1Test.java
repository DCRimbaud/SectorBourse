/*
 * 测试职责：验证 ABI138 公司日观察 typed 请求编码与缺失结果 fail-closed。
 * 边界：只使用不可变观察与假 typed 响应，不启动游戏、不加载 DLL 或访问正式存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedCallV1;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.economy.EconomyAggregationKeyV1;
import org.sectorbourse.contracts.economy.EconomyAggregationKindV1;
import org.sectorbourse.contracts.economy.EconomyClassificationStatusV1;
import org.sectorbourse.contracts.economy.EconomyCommodityObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.EconomySectorDefinitionV1;
import org.sectorbourse.contracts.economy.EconomySectorRoleV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import org.sectorbourse.contracts.market.RatePpm;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.SxbCompanyLifecycleCompanyObservationBatchRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyCompanyMarketObservationViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblyCompanyObservationBatchViewV1T;
import sxb.protocol.SxbEconomyObservationAssemblyRequestV1KindV1;
import sxb.protocol.SxbEnumCoreCompanyMarketOwnershipV1;
import sxb.protocol.SxbOp138AssembleEconomyObservationRequestV1T;
import sxb.protocol.SxbOp138AssembleEconomyObservationResultV1T;

class StarsectorCompanyDayObservationProjectionV1Test {
  @Test
  void companyDayObservationEncoderCarriesCommodityAnchorThroughSharedMapping() {
    EconomyCommodityObservationV1 anchoredCommodity =
        EconomyCommodityObservationV1.fromAuthoritativeFields(
            "ore",
            "ore",
            Optional.of("Ore"),
            OptionalLong.of(100L),
            Collections.<String>emptyList(),
            Collections.singletonList("commodity_anchor"),
            repeat('a', 64));
    EconomyIndustryObservationV1 observation =
        EconomyIndustryObservationV1.fromAuthoritativeFields(
            "market-a",
            "hegemony",
            "hegemony",
            "heavy_industry",
            "heavy_industry",
            Optional.of("Heavy Industry"),
            OptionalLong.of(10L),
            EconomyIndustryKindV1.INDUSTRY,
            EconomyIndustryOperationalEvidenceV1.npcOperating(),
            OptionalLong.of(1_000L),
            OptionalLong.of(200L),
            OptionalLong.empty(),
            OptionalLong.empty(),
            OptionalLong.empty(),
            Collections.<String>emptyList(),
            Collections.<String>emptyList(),
            Collections.singletonList(anchoredCommodity),
            repeat('b', 64));
    EconomySectorClassificationV1 classified =
        EconomySectorClassificationV1.fromAuthoritativeFields(
            observation,
            EconomyClassificationStatusV1.CLASSIFIED,
            Optional.of(
                EconomySectorDefinitionV1.fromAuthoritativeFields(
                    "heavy_industry", EconomySectorRoleV1.MANUFACTURING, repeat('c', 64))),
            Optional.of("rule-heavy_industry"),
            Collections.singletonList("rule-heavy_industry"),
            EconomyAggregationKeyV1.fromCanonicalFields(
                EconomyAggregationKindV1.FACTION_SECTOR,
                "hegemony",
                "hegemony",
                "heavy_industry",
                repeat('d', 64)),
            repeat('e', 64));
    EconomySectorClassificationBatchV1 batch =
        EconomySectorClassificationBatchV1.fromAuthoritativeFields(
            Collections.singletonList(classified), repeat('f', 64), repeat('0', 64));

    sxb.protocol.SxbEconomyCompanyProjectionClassificationBatchRequestV1T encoded =
        StarsectorEconomyTypedWireV1.toCompanyClassificationBatch(batch);

    assertTrue(
        encoded.getResults()[0].getObservation().getHasCommodityAnchor(),
        "ABI138 公司日观察必须携带商品锚；漏写会让首日批次静默裁掉全部公司");
    assertEquals(
        StarsectorEconomyCompanyProjectionAdapterV1.encodeClassificationBatch(batch)
            .getResults()[0]
            .getObservation()
            .getHasCommodityAnchor(),
        encoded.getResults()[0].getObservation().getHasCommodityAnchor());
  }

  @Test
  void mapsPlayerOwnedMarketWithoutOwnerFactionIdIntoLifecycleBatch() {
    SxbEconomyObservationAssemblyCompanyMarketObservationViewV1T row =
        new SxbEconomyObservationAssemblyCompanyMarketObservationViewV1T();
    row.setMarketId("market-a");
    row.setMarketInstanceId("instance-a");
    row.setMarketFingerprintHash(repeat('a', 64));
    row.setOwnerFactionId(null);
    row.setOwnership("PLAYER");
    row.setVisibility("VISIBLE");
    row.setNormalizedSector("heavy_industry");
    row.setSectorClassified(true);
    row.setCoveragePpm(1_000_000L);
    row.setEconomicFlowProxy(100L);
    row.setAssetProxy(100L);
    row.setReadable(true);
    row.setActiveEconomy(true);
    row.setMarketGeneration(1L);
    row.setReplacementEvidence(false);
    SxbEconomyObservationAssemblyCompanyObservationBatchViewV1T batch =
        new SxbEconomyObservationAssemblyCompanyObservationBatchViewV1T();
    batch.setScanId("scan-1");
    batch.setIdempotencyKey("idem-1");
    batch.setCaptureSequence(1L);
    batch.setGameDay(12L);
    batch.setScanStatus("COMPLETE");
    batch.setAdapterEnabled(true);
    batch.setBaselineReady(true);
    batch.setEnvironmentGeneration(1L);
    batch.setSourceObservationHash(repeat('b', 64));
    batch.setObservations(new SxbEconomyObservationAssemblyCompanyMarketObservationViewV1T[] {row});
    batch.setDeletionEvidenceMarketIds(new String[0]);

    SxbCompanyLifecycleCompanyObservationBatchRequestV1T result =
        StarsectorEconomyTypedWireV1.toLifecycleBatch(batch);

    assertEquals(1, result.getObservations().length);
    assertNull(result.getObservations()[0].getOwnerFactionId());
    assertEquals(
        SxbEnumCoreCompanyMarketOwnershipV1.Player, result.getObservations()[0].getOwnership());
  }

  @Test
  void encodesRawObservationCoverageIntoGeneratedTypedRequest() {
    AtomicReference<SxbOp138AssembleEconomyObservationRequestV1T> captured =
        new AtomicReference<SxbOp138AssembleEconomyObservationRequestV1T>();
    LiveRuntimeTypedCallV1 typedCall =
        (operation, typedBody, origin, key) -> {
          captured.set((SxbOp138AssembleEconomyObservationRequestV1T) typedBody);
          return GeneratedLiveOperationBindingsV1.response(
              LiveOperation.ASSEMBLE_ECONOMY_OBSERVATION,
              LiveStatus.ASSEMBLED,
              null,
              new SxbOp138AssembleEconomyObservationResultV1T());
        };
    StarsectorCompanyDayObservationProjectionV1 projection =
        new StarsectorCompanyDayObservationProjectionV1(typedCall);

    assertThrows(
        IllegalStateException.class,
        () ->
            projection.project(
                capture(),
                EconomySectorClassificationBatchV1.fromAuthoritativeFields(
                    Collections.emptyList(), repeat('1', 64), repeat('2', 64)),
                Collections.singletonList(lifecycleState()),
                CompanyCatalogV1.empty(),
                testPolicy(),
                12L,
                Optional.empty()));

    SxbOp138AssembleEconomyObservationRequestV1T request = captured.get();
    assertEquals(
        SxbEconomyObservationAssemblyRequestV1KindV1.AssembleCompanyDayObservation,
        request.getTag());
    assertEquals(12L, request.getGameDay());
    assertNotNull(request.getClassification());
    assertEquals(1, request.getAssembleCompanyDayObservationObservation().getVisibleMarketCount());
    assertEquals(
        0, request.getAssembleCompanyDayObservationObservation().getFailedCommodityCount());
    assertEquals(0, request.getAssembleCompanyDayObservationObservation().getMarkets().length);
    assertEquals(1, request.getCompanyStates().length);
    assertEquals(
        Arrays.asList("market-b", "market-a"),
        Arrays.asList(request.getCompanyStates()[0].getCoveredMarketIds()));
    assertEquals(
        Collections.singletonList("market-a"),
        Arrays.asList(request.getCompanyStates()[0].getMissingMarketIds()));
    assertNotNull(request.getAssembleCompanyDayObservationCatalog());
    assertNotNull(request.getAssembleCompanyDayObservationProjectionPolicy());
    assertTrue(request.getHasShutdownLedgerLastGameDay());
    assertTrue(request.getShutdownLedgerLastGameDayIsNull());
    assertEquals(0, request.getMobileMarketIds().length);
  }

  @Test
  void projectsMobileMarketIdsAndPayloadWithoutRebuildingThemInJava() {
    AtomicReference<SxbOp138AssembleEconomyObservationRequestV1T> captured =
        new AtomicReference<SxbOp138AssembleEconomyObservationRequestV1T>();
    LiveRuntimeTypedCallV1 typedCall =
        (operation, typedBody, origin, key) -> {
          captured.set((SxbOp138AssembleEconomyObservationRequestV1T) typedBody);
          return GeneratedLiveOperationBindingsV1.response(
              LiveOperation.ASSEMBLE_ECONOMY_OBSERVATION,
              LiveStatus.ASSEMBLED,
              null,
              new SxbOp138AssembleEconomyObservationResultV1T());
        };
    StarsectorCompanyDayObservationProjectionV1 projection =
        new StarsectorCompanyDayObservationProjectionV1(typedCall);

    assertThrows(
        IllegalStateException.class,
        () ->
            projection.project(
                captureWithMobile("mobile-market"),
                EconomySectorClassificationBatchV1.fromAuthoritativeFields(
                    Collections.emptyList(), repeat('1', 64), repeat('2', 64)),
                Collections.singletonList(lifecycleState()),
                CompanyCatalogV1.empty(),
                testPolicy(),
                12L,
                Optional.empty()));

    assertNotNull(captured.get());
    assertEquals(
        Collections.singletonList("mobile-market"),
        Arrays.asList(captured.get().getMobileMarketIds()));
  }

  @Test
  void committedMobileIncomeAdjustmentsContainOnlyPositiveListedCompanies() {
    Map<String, Long> adjustments =
        StarsectorEconomyCompanyProjectionAdapterV1.committedMobileIncomeAdjustments(
            Arrays.asList(
                lifecycleStateWithMobile(repeat('1', 64), true, 350L),
                lifecycleStateWithMobile(repeat('2', 64), false, 999L)));
    assertEquals(Long.valueOf(350L), adjustments.get(repeat('1', 64)));
    assertEquals(1, adjustments.size());
  }

  @Test
  void initializationForwardsMobileMarketIdsToTheRustFixedClassificationBoundary() {
    AtomicReference<SxbOp138AssembleEconomyObservationRequestV1T> captured =
        new AtomicReference<SxbOp138AssembleEconomyObservationRequestV1T>();
    LiveRuntimeTypedCallV1 typedCall =
        (operation, typedBody, origin, key) -> {
          captured.set((SxbOp138AssembleEconomyObservationRequestV1T) typedBody);
          return GeneratedLiveOperationBindingsV1.response(
              LiveOperation.ASSEMBLE_ECONOMY_OBSERVATION,
              LiveStatus.INITIALIZED,
              null,
              new SxbOp138AssembleEconomyObservationResultV1T());
        };
    StarsectorCompanyDayObservationProjectionV1 projection =
        new StarsectorCompanyDayObservationProjectionV1(typedCall);
    GameEconomySnapshot economy =
        new GameEconomySnapshot(
            new GameRuntimeIdentity(
                "0.98a", "cycle 1", "Player", "Player", "seed", "normal", false),
            1,
            1,
            0,
            0,
            0,
            0,
            0,
            Collections.<String>emptyList(),
            1,
            1,
            0,
            Collections.<String>emptyList(),
            Collections.<GameMarketObservation>emptyList(),
            EconomySectorClassificationBatchV1.fromAuthoritativeFields(
                Collections.emptyList(), repeat('1', 64), repeat('2', 64)),
            Collections.<String, Integer>emptyMap(),
            Collections.singletonList("mobile-market"));

    assertThrows(
        IllegalStateException.class,
        () ->
            projection.assembleInitialization(
                economy, CompanyCatalogV1.empty(), testPolicy(), 12L, Optional.empty()));

    assertNotNull(captured.get());
    assertEquals(
        Collections.singletonList("mobile-market"),
        Arrays.asList(captured.get().getMobileMarketIds()));
  }

  private static StarsectorEconomyObserver.CaptureV1 capture() {
    return captureWithMobile();
  }

  private static StarsectorEconomyObserver.CaptureV1 captureWithMobile(String... mobileMarketIds) {
    GameMarketObservation market =
        new GameMarketObservation(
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
    return new StarsectorEconomyObserver.CaptureV1(
        new GameRuntimeIdentity("0.98a", "cycle 1", "Player", "Player", "seed", "normal", false),
        2,
        1,
        0,
        0,
        0,
        0,
        0,
        Collections.singletonList("core"),
        1,
        1,
        0,
        Collections.singletonList("heavyindustry"),
        Collections.singletonList(market),
        Collections.<String, Integer>emptyMap(),
        Arrays.asList(mobileMarketIds));
  }

  private static CompanyLifecycleStateV1 lifecycleState() {
    CompanyIdentityV1 identity =
        CompanyIdentityV1.fromCanonicalFields(
            repeat('f', 64),
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "heavy_industry",
            Optional.<String>empty(),
            0L,
            "sxb.company.equity.c123456789012345678901234",
            Optional.empty());
    return CompanyLifecycleStateV1.fromAuthoritativeFields(
        identity,
        MarketExistence.PRESENT,
        ObservationQuality.VALID,
        HistoryMaturity.PARTIAL_HISTORY,
        OwnershipReview.NONE,
        InstrumentLifecycle.ACTIVE,
        false,
        1L,
        1,
        1,
        0,
        0,
        0,
        0,
        10L,
        Optional.<String>empty(),
        repeat('a', 64),
        repeat('b', 64),
        RatePpm.ofUnitInterval(1_000_000L),
        100L,
        100L,
        Arrays.asList("market-b", "market-a"),
        Collections.<org.sectorbourse.contracts.company.CompanyMarketObservationV1>emptyList(),
        Collections.singleton("market-a"),
        Collections.<org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1>emptySet(),
        repeat('c', 64),
        repeat('d', 64));
  }

  private static CompanyLifecycleStateV1 lifecycleStateWithMobile(
      String companyId, boolean listed, long mobileEconomicFlowProxy) {
    CompanyIdentityV1 identity =
        CompanyIdentityV1.fromCanonicalFields(
            companyId,
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            "hegemony",
            "heavy_industry",
            Optional.<String>empty(),
            0L,
            "sxb.company.equity.c" + repeat('1', 24),
            Optional.empty());
    return CompanyLifecycleStateV1.fromAuthoritativeFieldsWithMobile(
        identity,
        MarketExistence.PRESENT,
        ObservationQuality.VALID,
        HistoryMaturity.PARTIAL_HISTORY,
        OwnershipReview.NONE,
        InstrumentLifecycle.ACTIVE,
        listed,
        1L,
        1,
        1,
        0,
        0,
        0,
        0,
        10L,
        Optional.<String>empty(),
        repeat('a', 64),
        repeat('b', 64),
        RatePpm.ofUnitInterval(1_000_000L),
        1_350L,
        2_350L,
        mobileEconomicFlowProxy,
        mobileEconomicFlowProxy * 2L,
        Collections.singletonList("market-a"),
        Collections.<org.sectorbourse.contracts.company.CompanyMarketObservationV1>emptyList(),
        Collections.<String>emptySet(),
        Collections.<org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1>emptySet(),
        repeat('c', 64),
        repeat('d', 64));
  }

  private static String repeat(char value, int count) {
    return new String(new char[count]).replace('\0', value);
  }

  private static EconomyCompanyProjectionPolicyV1 testPolicy() {
    return new EconomyCompanyProjectionPolicyV1(
        "policy-v1",
        EnumSet.of(EconomySectorRoleV1.PRODUCTIVE),
        EnumSet.of(EconomyIndustryKindV1.INDUSTRY),
        true,
        false,
        false,
        false,
        repeat('3', 64));
  }
}
