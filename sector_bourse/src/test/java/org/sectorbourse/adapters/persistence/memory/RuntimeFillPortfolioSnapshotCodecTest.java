/*
 * 测试职责：验证多工具 fill portfolio canonical 往返、排序和篡改拒绝。
 * 边界：只处理内存快照文本，不构造真实 fill 或写 StateStore。
 */
package org.sectorbourse.adapters.persistence.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.bootstrap.runtime.CoreSessionBootstrapSpecV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeBootstrapFactory;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.MarketSnapshotHashes;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextHashVerifier;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSealedMigrationV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSealedPortfolioSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeFillSnapshotV1;
import org.sectorbourse.contracts.runtime.RuntimeLedgerSnapshotV1;
import org.sectorbourse.modules.participant.ParticipantMarketBootstrapServiceV1;
import org.sectorbourse.modules.participant.TestPublicMarketSignalInterpreterPortV1;
import org.sectorbourse.testfixtures.TestConflictAdaptationEngineV1;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestParticipantFlowCalculatorV1;
import org.sectorbourse.testfixtures.TestParticipantMarketDayPlanPortV1;
import org.sectorbourse.testfixtures.TestRuntimeCompositionIdentityPortV1;

/** 保护多工具 fill 快照的 canonical 持久化。 */
class RuntimeFillPortfolioSnapshotCodecTest {
  @Test
  void sealedMigrationPreviewCoversMultipleLanesWithoutChangingTheSource() {
    RuntimeFillPortfolioSnapshotV1 portfolio = portfolio();
    RuntimeLedgerSnapshotV1 emptyLedger = new RuntimeLedgerSnapshotV1(Collections.emptyMap());
    String source = RuntimeFillPortfolioSnapshotCodec.encode(portfolio);

    RuntimeFillPortfolioSealedMigrationV1 preview =
        CoreSessionRuntimeStateStoreMapper.previewSealedMarketMigration(source, emptyLedger, 1);
    RuntimeFillSealedPortfolioSnapshotV1 expected =
        RuntimeFillSealedPortfolioSnapshotV1.fromFull(portfolio, 1);

    assertEquals(2, preview.laneCount());
    assertEquals(2, preview.sourceStateCount());
    assertEquals(2, preview.retainedStateCount());
    assertEquals(0, preview.removedStateCount());
    assertEquals(0, preview.archivedRecordCount());
    assertEquals(portfolio.stateHash(), preview.sourceStateHash());
    assertEquals(expected.stateHash(), preview.targetStateHash());
    assertEquals(
        expected,
        RuntimeFillPortfolioSnapshotCodec.decodeSealedCompactWithLedger(
            preview.targetMarketText(), RuntimeLedgerSnapshotCodec.indexTransactions(emptyLedger)));
    assertEquals(source, RuntimeFillPortfolioSnapshotCodec.encode(portfolio));
  }

  @Test
  void roundTripsCompletePortfolioAndCanonicalTextExactly() {
    RuntimeFillPortfolioSnapshotV1 portfolio = portfolio();

    String encoded = RuntimeFillPortfolioSnapshotCodec.encode(portfolio);

    RuntimeFillPortfolioSnapshotV1 decoded = RuntimeFillPortfolioSnapshotCodec.decode(encoded);
    assertEquals(encoded, RuntimeFillPortfolioSnapshotCodec.encode(decoded));
    assertEquals(portfolio, decoded);
    assertEquals(encoded, RuntimeFillPortfolioSnapshotCodec.encode(portfolio));
    ParticipantMarketContextV1 originalContext =
        portfolio
            .primary()
            .marketHistory()
            .get(0)
            .participantContext()
            .orElseThrow(AssertionError::new);
    ParticipantMarketContextV1 decodedContext =
        decoded
            .primary()
            .marketHistory()
            .get(0)
            .participantContext()
            .orElseThrow(AssertionError::new);
    assertEquals(originalContext, decodedContext);
    assertEquals(
        originalContext.contextHash(),
        ParticipantMarketContextHashVerifier.recompute(decodedContext));
    assertEquals(originalContext.sourceSignals(), decodedContext.sourceSignals());
  }

  @Test
  void rejectsWhitespacePrimaryLaneOrderAndHashTampering() {
    String encoded = RuntimeFillPortfolioSnapshotCodec.encode(portfolio());

    assertThrows(
        IllegalArgumentException.class,
        () -> RuntimeFillPortfolioSnapshotCodec.decode(" " + encoded));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decode(
                encoded.replace(
                    "\"primary_instrument_id\":\"equity:a\"",
                    "\"primary_instrument_id\":\"equity:b\"")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decode(
                encoded.replace("\"portfolio_hash\":\"", "\"portfolio_hash\":\"0")));

    String first = "\"instrument_id\":\"equity:a\"";
    String second = "\"instrument_id\":\"equity:b\"";
    String swapped =
        encoded
            .replace(first, "\"instrument_id\":\"__TEMP__\"")
            .replace(second, first)
            .replace("\"instrument_id\":\"__TEMP__\"", second);
    assertThrows(
        IllegalArgumentException.class, () -> RuntimeFillPortfolioSnapshotCodec.decode(swapped));

    String contextPrefix = "SXB-PMC-1:";
    assertTrue(encoded.contains(contextPrefix));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillPortfolioSnapshotCodec.decode(encoded.replace(contextPrefix, "SXB-PMC-2:")));
  }

  @Test
  void legacySnapshotWithoutParticipantContextStillRoundTrips() {
    String encoded =
        RuntimeFillPortfolioSnapshotCodec.encode(
            new RuntimeFillPortfolioSnapshotV1(
                "equity:a", Collections.singletonMap("equity:a", fillSnapshot("equity:a", false))));

    RuntimeFillPortfolioSnapshotV1 decoded = RuntimeFillPortfolioSnapshotCodec.decode(encoded);

    assertFalse(decoded.primary().marketHistory().get(0).participantContext().isPresent());
    assertEquals(encoded, RuntimeFillPortfolioSnapshotCodec.encode(decoded));
  }

  @Test
  void sealedPortfolioV5KeepsTwoLanesSortedAndRoundTrips() {
    RuntimeFillPortfolioSnapshotV1 portfolio = portfolio();
    RuntimeFillSealedPortfolioSnapshotV1 sealed =
        RuntimeFillSealedPortfolioSnapshotV1.fromFull(portfolio, 1);
    RuntimeLedgerSnapshotCodec.TransactionIndex transactionIndex =
        RuntimeLedgerSnapshotCodec.indexTransactions(
            new RuntimeLedgerSnapshotV1(
                Collections.singletonMap("unused-account", Collections.emptyList())));

    assertEquals(Arrays.asList("equity:a", "equity:b"), sealed.instrumentIds());
    assertEquals("equity:a", sealed.primaryInstrumentId());
    assertEquals(portfolio.primary(), sealed.primary().retainedSnapshot());
    String encoded =
        RuntimeFillPortfolioSnapshotCodec.encodeCompactSealedReferenced(sealed, transactionIndex);
    assertTrue(encoded.contains("\"canonical_encoding_version\":5"));
    RuntimeFillSealedPortfolioSnapshotV1 decoded =
        RuntimeFillPortfolioSnapshotCodec.decodeSealedCompactWithLedger(encoded, transactionIndex);
    assertEquals(sealed, decoded);
    assertEquals(
        encoded,
        RuntimeFillPortfolioSnapshotCodec.encodeCompactSealedReferenced(decoded, transactionIndex));
  }

  @Test
  void deltaHistoryReplacesWholeStateWhenOptionalParticipantContextChanges() {
    FillStagedCommitMarketStateV1 withContext =
        fillSnapshot("equity:a", true).marketHistory().get(0);
    FillStagedCommitMarketStateV1 withoutContext =
        new FillStagedCommitMarketStateV1(
            withContext.snapshot(),
            withContext.dayState(),
            withContext.impactState(),
            withContext.instrumentStatus(),
            withContext.availability(),
            withContext.executablePrice(),
            Optional.empty());

    StringBuilder encoded = new StringBuilder();
    RuntimeFillMarketDeltaV1.appendHistory(encoded, Arrays.asList(withContext, withoutContext));
    List<Object> parsed = StrictJson.asArray(StrictJson.parse(encoded.toString()));

    assertTrue(encoded.indexOf("\"path\":\"\"") >= 0);
    assertEquals(
        Arrays.asList(withContext, withoutContext), RuntimeFillMarketDeltaV1.decodeHistory(parsed));
    Map<String, Object> emptyDelta = new LinkedHashMap<String, Object>();
    emptyDelta.put("changes", Collections.emptyList());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillMarketDeltaV1.decodeHistory(
                Arrays.<Object>asList(parsed.get(0), emptyDelta)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            RuntimeFillMarketDeltaV1.appendHistory(
                new StringBuilder(), Collections.<FillStagedCommitMarketStateV1>emptyList()));
  }

  private static RuntimeFillPortfolioSnapshotV1 portfolio() {
    Map<String, RuntimeFillSnapshotV1> fills = new LinkedHashMap<String, RuntimeFillSnapshotV1>();
    fills.put("equity:b", fillSnapshot("equity:b"));
    fills.put("equity:a", fillSnapshot("equity:a"));
    return new RuntimeFillPortfolioSnapshotV1("equity:a", fills);
  }

  private static RuntimeFillSnapshotV1 fillSnapshot(String instrumentId) {
    return fillSnapshot(instrumentId, true);
  }

  private static RuntimeFillSnapshotV1 fillSnapshot(
      String instrumentId, boolean includeParticipantContext) {
    PublicMarketSignalV1 signal =
        PublicMarketSignalV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            PublicMarketSignalKindV1.COMMODITY_DEFICIT,
            "codec-event-" + (instrumentId.endsWith("a") ? "a" : "b"),
            100L,
            "market-codec",
            "faction-codec",
            Optional.<String>empty(),
            RatePpm.ofPpm(10_000L),
            RateBps.ofMinorUnits(-100_000L),
            RatePpm.ofUnitInterval(100_000L),
            RatePpm.ofUnitInterval(20_000L),
            RatePpm.ofUnitInterval(500_000L),
            2);
    CoreSessionBootstrapSpecV1 spec;
    if (includeParticipantContext) {
      ParticipantMarketBootstrapServiceV1.ResultV1 participant =
          new ParticipantMarketBootstrapServiceV1(
                  TestPublicMarketSignalInterpreterPortV1.INSTANCE,
                  TestParticipantFlowCalculatorV1.INSTANCE,
                  TestConflictAdaptationEngineV1.INSTANCE,
                  TestParticipantMarketDayPlanPortV1.INSTANCE)
              .create(
                  "0000000001",
                  instrumentId,
                  100L,
                  42L,
                  1_000L,
                  800L,
                  repeat('a'),
                  repeat('b'),
                  Optional.<String>empty(),
                  MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
                  new PublicMarketSignalBatchV1(instrumentId, Collections.singletonList(signal)),
                  Optional.<ParticipantMarketContextV1>empty());
      spec =
          new CoreSessionBootstrapSpecV1(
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
              policy(),
              reservationPolicy(),
              Collections.emptyList(),
              1L,
              Optional.of(participant.openInput()),
              Optional.of(participant.liquidityInput()),
              Optional.of(participant.context()));
    } else {
      spec =
          new CoreSessionBootstrapSpecV1(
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
              policy(),
              reservationPolicy(),
              Collections.emptyList(),
              1L);
    }
    try (CoreSessionRuntime runtime =
        CoreSessionRuntimeBootstrapFactory.create(
            spec,
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      return runtime.captureStateSnapshot().fills();
    }
  }

  private static FillImpactTransitionPolicyV1 policy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(500_000L),
        RateBps.ofMinorUnits(20L),
        RateBps.ofMinorUnits(100L),
        RateBps.ofMinorUnits(0L),
        "market-math-v1");
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return new OrderReservationPolicyV1(
        "portfolio-codec-reservation-v1",
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }
}
