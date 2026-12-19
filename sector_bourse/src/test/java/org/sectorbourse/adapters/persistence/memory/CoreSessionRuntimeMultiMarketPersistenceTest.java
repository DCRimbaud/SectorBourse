/*
 * 测试职责：验证多市场 runtime 的 StateStore 持久化和单市场 legacy 兼容。
 * 关键不变量：六域必须同代闭合，不能接受部分 lane 或改变已提交哈希。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.projection.PersistentTextCompressionV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionBootstrapSpecV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeBootstrapFactory;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeRiskProjectionV1;
import org.sectorbourse.contracts.company.CompanyLifecyclePolicyV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.company.CompanyScanStatus;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.journal.SectorBourseJournalSnapshotV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.opening.OpeningBalanceIntentJournalSnapshotV1;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CoreSessionRuntimeSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.contracts.settlement.CompanyTerminationEventV1;
import org.sectorbourse.contracts.settlement.SettlementHashV1;
import org.sectorbourse.contracts.settlement.TerminationKindV1;
import org.sectorbourse.modules.company.InMemoryCompanyLifecycleService;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestRuntimeCompositionIdentityPortV1;

/** 保护多市场 StateStore 持久化与旧单市场兼容性。 */
class CoreSessionRuntimeMultiMarketPersistenceTest {
  @Test
  void stateStoreMapperRoundTripsCompanyLifecyclePart() {
    try (CoreSessionRuntime runtime =
        CoreSessionRuntimeBootstrapFactory.create(
            spec("equity:a"),
            SessionRuntimeRiskProjectionV1.unboundEvaluationPort(),
            (barrier, catalog, snapshot) -> new InMemoryCompanyLifecycleService(barrier, catalog),
            FillStagedMarketStatePort.PriceTransitionPortV1.unbound(),
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      runtime.observeCompanyLifecycle(companyBatch(), companyPolicy());
      org.sectorbourse.contracts.company.CompanyLifecycleStateV1 company =
          runtime.companyLifecycle().all().get(0);
      CompanyTerminationEventV1 unsigned =
          new CompanyTerminationEventV1(
              "persistence-termination",
              "persistence-termination-key",
              company.identity().companyId(),
              "equity:a",
              TerminationKindV1.STOCK_DELIST,
              1L,
              company.stateHash(),
              repeat('c'),
              repeat('d'),
              Money.zero(),
              repeat('0'));
      runtime.commitTerminationEvent(
          new CompanyTerminationEventV1(
              unsigned.eventId(),
              unsigned.idempotencyKey(),
              unsigned.companyId(),
              unsigned.instrumentId(),
              unsigned.kind(),
              unsigned.gameDay(),
              unsigned.companyStateHash(),
              unsigned.sourceEvidenceHash(),
              unsigned.feePolicyHash(),
              unsigned.terminationFee(),
              SettlementHashV1.recomputeEventHash(unsigned)));
      CoreSessionRuntimeSnapshotV1 snapshot = runtime.captureStateSnapshot();
      Map<GenerationDomain, String> parts =
          CoreSessionRuntimeStateStoreMapper.encode(snapshot, emptyJournalText());

      assertTrue(parts.get(GenerationDomain.COMPANIES).contains("\"states\""));
      assertTrue(parts.get(GenerationDomain.CORPORATE).contains("persistence-termination"));
      assertEquals(snapshot, CoreSessionRuntimeStateStoreMapper.decode(parts));
    }
  }

  @Test
  void stateStoreMapperRoundTripsPortfolioAndReadsLegacyMarketPart() {
    CoreSessionRuntimeSnapshotV1 primary = runtimeSnapshot("equity:a");
    RuntimeFillSnapshotV1 secondary = runtimeFillSnapshot("equity:b");
    Map<String, RuntimeFillSnapshotV1> fills = new LinkedHashMap<String, RuntimeFillSnapshotV1>();
    fills.put("equity:b", secondary);
    fills.put("equity:a", primary.fills());
    RuntimeFillPortfolioSnapshotV1 portfolio =
        new RuntimeFillPortfolioSnapshotV1("equity:a", fills);
    CoreSessionRuntimeSnapshotV1 multi =
        new CoreSessionRuntimeSnapshotV1(
            primary.runtimeId(),
            primary.generationId(),
            primary.componentIds(),
            primary.compositionHash(),
            primary.impactTransitionPolicy(),
            primary.reservationPolicy(),
            primary.ledger(),
            primary.positions(),
            primary.orders(),
            portfolio);
    String journalText = emptyJournalText();

    Map<GenerationDomain, String> parts =
        CoreSessionRuntimeStateStoreMapper.encode(multi, journalText);

    String marketPart = parts.get(GenerationDomain.MARKET);
    assertTrue(
        marketPart.contains("\"markets\"")
            || marketPart.contains(
                "\"payload_codec\":\"" + PersistentTextCompressionV1.CODEC_ID + "\""));
    assertEquals(multi, CoreSessionRuntimeStateStoreMapper.decode(parts));
    assertThrows(
        IllegalArgumentException.class, () -> CoreSessionRuntimeSnapshotCodec.encode(multi));

    Map<GenerationDomain, String> legacy =
        new java.util.EnumMap<GenerationDomain, String>(GenerationDomain.class);
    legacy.putAll(parts);
    legacy.put(GenerationDomain.MARKET, RuntimeFillSnapshotCodec.encode(primary.fills()));
    CoreSessionRuntimeSnapshotV1 upgraded = CoreSessionRuntimeStateStoreMapper.decode(legacy);
    assertEquals(1, upgraded.fillPortfolio().instrumentIds().size());
    assertEquals(primary, upgraded);
  }

  @Test
  void stateStoreMapperCarriesRustLiveHistoryWithoutChangingLegacyRuntimeDecode() {
    CoreSessionRuntimeSnapshotV1 snapshot = runtimeSnapshot("equity:a");
    String rustSnapshot = "{\"schema_version\":1,\"state_hash\":\"rust-live\"}";
    String productCatalog = "{\"schemaVersion\":1,\"stateHash\":\"product-catalog\"}";
    Map<GenerationDomain, String> parts =
        CoreSessionRuntimeStateStoreMapper.encode(
            snapshot, emptyJournalText(), rustSnapshot, productCatalog);

    CoreSessionRuntimeStateStoreMapper.DecodedRuntimeParts decoded =
        CoreSessionRuntimeStateStoreMapper.decodeWithHistory(parts);
    assertEquals(snapshot, decoded.snapshot());
    assertEquals(rustSnapshot, decoded.rustLiveSnapshotText());
    assertEquals(productCatalog, decoded.rustProductCatalogText());
    assertEquals(snapshot, CoreSessionRuntimeStateStoreMapper.decode(parts));

    Map<GenerationDomain, String> legacy =
        new java.util.EnumMap<GenerationDomain, String>(GenerationDomain.class);
    legacy.putAll(parts);
    legacy.put(
        GenerationDomain.HISTORY, RuntimeDomainPlaceholderCodec.encode(GenerationDomain.HISTORY));
    assertNull(CoreSessionRuntimeStateStoreMapper.decodeWithHistory(legacy).rustLiveSnapshotText());
    assertNull(
        CoreSessionRuntimeStateStoreMapper.decodeWithHistory(legacy).rustProductCatalogText());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CoreSessionRuntimeStateStoreMapper.encode(
                snapshot, emptyJournalText(), null, productCatalog));
  }

  private static CoreSessionRuntimeSnapshotV1 runtimeSnapshot(String instrumentId) {
    try (CoreSessionRuntime runtime =
        CoreSessionRuntimeBootstrapFactory.create(
            spec(instrumentId),
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      return runtime.captureStateSnapshot();
    }
  }

  private static RuntimeFillSnapshotV1 runtimeFillSnapshot(String instrumentId) {
    try (CoreSessionRuntime runtime =
        CoreSessionRuntimeBootstrapFactory.create(
            spec(instrumentId),
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      return runtime.captureStateSnapshot().fills();
    }
  }

  private static CoreSessionBootstrapSpecV1 spec(String instrumentId) {
    return new CoreSessionBootstrapSpecV1(
        "runtime-" + instrumentId.replace(':', '-'),
        GenerationId.of(1L),
        instrumentId,
        100L,
        8,
        Price.ofRaw(100_000L),
        Price.ofRaw(99_990L),
        Price.ofRaw(100_010L),
        800L,
        100L,
        800L,
        impactPolicy(),
        reservationPolicy(),
        Collections.emptyList());
  }

  private static String emptyJournalText() {
    return SectorBourseJournalCodec.encode(
        new SectorBourseJournalSnapshotV1(
            new OpeningBalanceIntentJournalSnapshotV1(
                "opening-basis-multi-market",
                Collections
                    .<org.sectorbourse.contracts.opening.OpeningBalanceIntentV1>emptyList())));
  }

  private static CompanyLifecyclePolicyV1 companyPolicy() {
    return new CompanyLifecyclePolicyV1(
        1,
        1,
        "persistence-company-test",
        1,
        0L,
        0L,
        RatePpm.ofUnitInterval(1_000_000L),
        false,
        2,
        RatePpm.ofUnitInterval(1_000_000L),
        0L,
        0L,
        2,
        1,
        2,
        1,
        2,
        365,
        RatePpm.ofUnitInterval(500_000L),
        RatePpm.ofUnitInterval(200_000L),
        2);
  }

  private static CompanyObservationBatchV1 companyBatch() {
    return new CompanyObservationBatchV1(
        "persistence-company-scan",
        "persistence-company-batch",
        1L,
        1L,
        CompanyScanStatus.COMPLETE,
        true,
        false,
        1L,
        repeat('a'),
        Collections.singletonList(
            new CompanyMarketObservationV1(
                "market-a",
                "instance-a",
                repeat('b'),
                java.util.Optional.of("faction-a"),
                CompanyMarketOwnership.NPC,
                CompanyMarketVisibility.VISIBLE,
                "sector-a",
                true,
                RatePpm.ofUnitInterval(1_000_000L),
                100L,
                200L,
                true,
                true,
                1L,
                false)),
        Collections.<String>emptySet());
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }

  private static FillImpactTransitionPolicyV1 impactPolicy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(500_000L),
        RateBps.ofMinorUnits(20L),
        RateBps.ofMinorUnits(100L),
        RateBps.ofMinorUnits(0L),
        "market-math-v1");
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return new OrderReservationPolicyV1(
        "multi-market-reservation-v1",
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }
}
