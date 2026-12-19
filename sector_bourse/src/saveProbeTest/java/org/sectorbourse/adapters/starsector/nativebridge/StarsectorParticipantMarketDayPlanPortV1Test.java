/*
 * 职责：验证 ABI97 请求编码、冻结兼容哈希、前日摘要与错误响应 fail-closed。
 * 边界：使用假原生响应和纯值合约，不加载 DLL、不读取游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ConflictAdaptationPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.ParticipantMarketDayPlanV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.testfixtures.TestConflictAdaptationEngineV1;
import org.sectorbourse.testfixtures.TestParticipantMarketDayPlanPortV1;

class StarsectorParticipantMarketDayPlanPortV1Test {
  private static final String POLICY_HASH =
      "004d8e075ac1304c2aae5c32144acf2dbc32917a178dede5e6a1db45c178cd8d";
  private static final String SPEC_HASH = "a".repeat(64);
  private static final String BASE_HASH = "b".repeat(64);
  private static final String OPEN_ID = "participant-open-c1149868a834e38cde49609e";
  private static final String TICK_ID = "participant-tick-8346da1e3565f7e76bbdc999";

  @Test
  void serializesRawDayFactsAndRestoresFrozenStateAndOpenHashes() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorParticipantMarketDayPlanPortV1 port =
        new StarsectorParticipantMarketDayPlanPortV1(
            request -> {
              captured.set(request);
              return response("null");
            });

    ParticipantMarketDayPlanV1 plan =
        port.plan(
            "0000000001",
            "equity:a",
            10L,
            42L,
            10_000_000L,
            SPEC_HASH,
            2L,
            "participant-flow-v2",
            POLICY_HASH,
            BASE_HASH,
            Optional.<String>empty(),
            Optional.<ParticipantMarketContextV1>empty(),
            Optional.of(event()));

    assertTrue(captured.get().contains("\"generationId\":\"0000000001\""));
    assertTrue(captured.get().contains("\"sharesOutstandingUnits\":10000000"));
    assertTrue(captured.get().contains("\"previousContext\":null"));
    assertTrue(captured.get().contains("\"pressureDeltaBps\":-800000"));
    assertTrue(captured.get().contains("\"liquidityReductionPpm\":40000"));
    assertEquals(24_000L, plan.state().retailAttentionPpm().ppm());
    assertEquals(-8_000L, plan.state().retailSentimentPpm().ppm());
    assertEquals(-4_000L, plan.state().institutionValuationGapPpm().ppm());
    assertEquals(498_000L, plan.state().institutionTargetExposurePpm().ppm());
    assertEquals(102_400L, plan.state().institutionRebalanceRatePpm().ppm());
    assertEquals(-800_000L, plan.state().factionStrategicPressureBps().minorUnits());
    assertEquals(2_000L, plan.state().externalWithdrawalRatePpm().ppm());
    assertEquals(
        "9173e27f57f7717313afa8c3edb9c18a8a929bea20d30907488b51156f7ae444",
        plan.state().stateHash());
    assertEquals(OPEN_ID, plan.openInput().inputId());
    assertEquals(
        "34a936c5688db869caf85d571a6ca09bf0d27ab67bbe060af1c51e82aaebbff1",
        plan.openInput().inputHash());
    assertEquals(TICK_ID, plan.tickInputId());
    assertEquals(97, SectorBourseNativeBridge.LIVE_OPERATION_PREPARE_PARTICIPANT_MARKET_DAY_PLAN);
  }

  @Test
  void serializesPreviousContextAndRestoresPriorSummaryFallback() {
    ParticipantMarketDayPlanV1 initial =
        TestParticipantMarketDayPlanPortV1.INSTANCE.plan(
            "0000000001",
            "equity:a",
            10L,
            42L,
            10_000_000L,
            SPEC_HASH,
            2L,
            "participant-flow-v2",
            POLICY_HASH,
            BASE_HASH,
            Optional.<String>empty(),
            Optional.<ParticipantMarketContextV1>empty(),
            Optional.<ParticipantEventInputV1>empty());
    ParticipantMarketContextV1 previous =
        ParticipantMarketContextV1.create(
            initial.openInput(),
            initial.state(),
            policy(),
            TestConflictAdaptationEngineV1.INSTANCE.initialize(
                ConflictAdaptationPolicyV1.currentDefault(),
                "equity:a",
                10L,
                java.util.Collections.emptyList()),
            java.util.Collections.emptyList());
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorParticipantMarketDayPlanPortV1 port =
        new StarsectorParticipantMarketDayPlanPortV1(
            request -> {
              captured.set(request);
              return response("\"" + previous.contextHash() + "\"");
            });

    ParticipantMarketDayPlanV1 next =
        port.plan(
            "0000000001",
            "equity:a",
            11L,
            42L,
            10_000_000L,
            SPEC_HASH,
            2L,
            "participant-flow-v2",
            POLICY_HASH,
            BASE_HASH,
            Optional.<String>empty(),
            Optional.of(previous),
            Optional.<ParticipantEventInputV1>empty());

    assertTrue(captured.get().contains("\"openDayId\":10"));
    assertTrue(captured.get().contains("\"instrumentStateVersion\":1"));
    assertTrue(captured.get().contains("\"contextHash\":\"" + previous.contextHash() + "\""));
    assertTrue(captured.get().contains("\"event\":null"));
    assertEquals(Optional.of(previous.contextHash()), next.openInput().previousDaySummaryHash());
  }

  @Test
  void propagatesDomainFailuresAndRejectsMalformedResponses() {
    StarsectorParticipantMarketDayPlanPortV1 port =
        new StarsectorParticipantMarketDayPlanPortV1(
            request ->
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"diagnosticCode\":\"SXB-PARTICIPANT-DAY-INPUT\",\"plan\":null}");
    IllegalArgumentException input =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                port.plan(
                    "0000000001",
                    "equity:a",
                    10L,
                    42L,
                    10_000_000L,
                    SPEC_HASH,
                    2L,
                    "participant-flow-v2",
                    POLICY_HASH,
                    BASE_HASH,
                    Optional.<String>empty(),
                    Optional.<ParticipantMarketContextV1>empty(),
                    Optional.<ParticipantEventInputV1>empty()));
    assertEquals("SXB-PARTICIPANT-DAY-INPUT", input.getMessage());
    StarsectorParticipantMarketDayPlanPortV1.RequestContext context = context();
    assertThrows(
        ArithmeticException.class,
        () ->
            StarsectorParticipantMarketDayPlanPortV1.parseResponse(
                context,
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"diagnosticCode\":\"SXB-PARTICIPANT-DAY-OVERFLOW\",\"plan\":null}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorParticipantMarketDayPlanPortV1.parseResponse(
                context, response("null").replace("\"plan\":{", "\"extra\":true,\"plan\":{")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorParticipantMarketDayPlanPortV1.parseResponse(
                context,
                response("null")
                    .replace("\"retailAttentionPpm\":24000", "\"retailAttentionPpm\":\"24000\"")));
  }

  @Test
  void resolvesDefaultFlowPolicyThroughAbi99AndChecksFrozenHash() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorParticipantMarketDayPlanPortV1 port =
        new StarsectorParticipantMarketDayPlanPortV1(
            request -> {
              captured.set(request);
              return policyResponse(POLICY_HASH);
            });

    org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1 policy =
        port.currentDefaultPolicy();

    assertEquals("{}", captured.get());
    assertEquals(2L, policy.participantPolicyVersion());
    assertEquals("participant-flow-v2", policy.modelVersion());
    assertEquals(500_000L, policy.retailSentimentWeightPpm().ppm());
    assertEquals(100_000L, policy.pressureCapBps().minorUnits());
    assertEquals(10_000L, policy.factionBudgetCapUnits().units());
    assertEquals(POLICY_HASH, policy.policyHash());
    assertEquals(
        99, SectorBourseNativeBridge.LIVE_OPERATION_RESOLVE_DEFAULT_PARTICIPANT_FLOW_POLICY);

    StarsectorParticipantMarketDayPlanPortV1 mismatch =
        new StarsectorParticipantMarketDayPlanPortV1(request -> policyResponse("0".repeat(64)));
    assertThrows(IllegalStateException.class, mismatch::currentDefaultPolicy);
    StarsectorParticipantMarketDayPlanPortV1 extra =
        new StarsectorParticipantMarketDayPlanPortV1(
            request ->
                policyResponse(POLICY_HASH).replace("\"policy\":{", "\"extra\":true,\"policy\":{"));
    assertThrows(IllegalStateException.class, extra::currentDefaultPolicy);
  }

  @Test
  void selectsChangedSignalIndicesThroughAbi98AndMapsBackToSourceOrder() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorParticipantMarketDayPlanPortV1 port =
        new StarsectorParticipantMarketDayPlanPortV1(
            request -> {
              captured.set(request);
              return "{\"schemaVersion\":1,\"status\":\"SELECTED\","
                  + "\"diagnosticCode\":null,\"selectedIndices\":[2]}";
            });
    PublicMarketSignalV1 previous = signal("event-a", 9L, -1_000_000L);
    List<PublicMarketSignalV1> source =
        Arrays.asList(
            signal("event-a", 10L, -1_000_000L),
            signal("event-b", 10L, -2_000_000L),
            signal("event-a", 10L, -3_000_000L));

    List<Integer> selected = port.selectCurrentSignals(10L, Arrays.asList(previous), source);

    assertEquals(Arrays.asList(Integer.valueOf(2)), selected);
    assertTrue(captured.get().contains("\"dayId\":10"));
    assertTrue(captured.get().contains("\"kind\":\"COMMODITY_DEFICIT\""));
    assertTrue(captured.get().contains("\"pressureDeltaBps\":-1000000"));
    assertTrue(captured.get().contains("\"warIntensityPpm\":null"));
    assertEquals(98, SectorBourseNativeBridge.LIVE_OPERATION_SELECT_PARTICIPANT_MARKET_SIGNALS);
  }

  @Test
  void rejectsMalformedDuplicateAndOutOfRangeSignalSelectionResults() {
    PublicMarketSignalV1 signal = signal("event-a", 10L, -1_000_000L);
    StarsectorParticipantMarketDayPlanPortV1 invalidDomain =
        new StarsectorParticipantMarketDayPlanPortV1(
            request ->
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"diagnosticCode\":\"SXB-PARTICIPANT-SIGNAL-SELECT-INPUT\","
                    + "\"selectedIndices\":null}");
    IllegalArgumentException failure =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                invalidDomain.selectCurrentSignals(
                    10L, java.util.Collections.emptyList(), Arrays.asList(signal)));
    assertEquals("SXB-PARTICIPANT-SIGNAL-SELECT-INPUT", failure.getMessage());

    StarsectorParticipantMarketDayPlanPortV1 duplicate =
        new StarsectorParticipantMarketDayPlanPortV1(
            request ->
                "{\"schemaVersion\":1,\"status\":\"SELECTED\","
                    + "\"diagnosticCode\":null,\"selectedIndices\":[0,0]}");
    assertThrows(
        IllegalStateException.class,
        () ->
            duplicate.selectCurrentSignals(
                10L, java.util.Collections.emptyList(), Arrays.asList(signal)));

    StarsectorParticipantMarketDayPlanPortV1 outOfRange =
        new StarsectorParticipantMarketDayPlanPortV1(
            request ->
                "{\"schemaVersion\":1,\"status\":\"SELECTED\","
                    + "\"diagnosticCode\":null,\"selectedIndices\":[1]}");
    assertThrows(
        IllegalStateException.class,
        () ->
            outOfRange.selectCurrentSignals(
                10L, java.util.Collections.emptyList(), Arrays.asList(signal)));
  }

  private static StarsectorParticipantMarketDayPlanPortV1.RequestContext context() {
    return new StarsectorParticipantMarketDayPlanPortV1.RequestContext(
        "0000000001",
        "equity:a",
        10L,
        42L,
        SPEC_HASH,
        2L,
        "participant-flow-v2",
        POLICY_HASH,
        BASE_HASH);
  }

  private static org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1 policy() {
    return org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        2L,
        "participant-flow-v2",
        RatePpm.ofPpm(500_000L),
        RatePpm.ofUnitInterval(800_000L),
        RatePpm.ofUnitInterval(700_000L),
        RateBps.ofMinorUnits(5_000L),
        RateBps.ofMinorUnits(4_000L),
        RateBps.ofMinorUnits(3_000L),
        RateBps.ofMinorUnits(100_000L),
        RatePpm.ofUnitInterval(50_000L),
        RatePpm.ofUnitInterval(200_000L),
        RatePpm.ofUnitInterval(250_000L),
        RatePpm.ofUnitInterval(150_000L),
        RatePpm.ofUnitInterval(900_000L),
        RatePpm.ofUnitInterval(100_000L),
        org.sectorbourse.contracts.market.Quantity.ofUnits(10_000L),
        RatePpm.ofUnitInterval(100_000L));
  }

  private static ParticipantEventInputV1 event() {
    return ParticipantEventInputV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        "event-test",
        "equity:a",
        10L,
        0L,
        RatePpm.ofPpm(24_000L),
        RateBps.ofMinorUnits(-800_000L),
        RatePpm.ofUnitInterval(200_000L),
        RatePpm.ofUnitInterval(40_000L));
  }

  private static PublicMarketSignalV1 signal(
      String sourceId, long sourceDay, long pressureDeltaBps) {
    return PublicMarketSignalV1.create(
        MarketSchemaVersions.SCHEMA_VERSION,
        MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
        PublicMarketSignalKindV1.COMMODITY_DEFICIT,
        sourceId,
        sourceDay,
        "market-a",
        "faction-a",
        Optional.of("commodity-a"),
        RatePpm.ofPpm(30_000L),
        RateBps.ofMinorUnits(pressureDeltaBps),
        RatePpm.ofUnitInterval(250_000L),
        RatePpm.ofUnitInterval(50_000L),
        RatePpm.ofUnitInterval(800_000L),
        3);
  }

  private static String response(String priorSummaryHash) {
    return "{"
        + "\"schemaVersion\":1,\"status\":\"PROJECTED\",\"diagnosticCode\":null,"
        + "\"plan\":{"
        + "\"stateVersion\":1,\"retailAttentionPpm\":24000,\"retailSentimentPpm\":-8000,"
        + "\"institutionValuationGapPpm\":-4000,\"institutionTargetExposurePpm\":498000,"
        + "\"institutionRebalanceRatePpm\":102400,\"factionBudgetUnits\":100000,"
        + "\"factionStrategicTargetPpm\":600000,"
        + "\"factionStrategicPressureBps\":-800000,"
        + "\"externalSavingsRatePpm\":0,\"externalWithdrawalRatePpm\":2000,"
        + "\"instrumentStateVersion\":1,\"priorSummaryHash\":"
        + priorSummaryHash
        + ",\"openInputId\":\""
        + OPEN_ID
        + "\",\"tickInputId\":\""
        + TICK_ID
        + "\",\"openRetailActivityDeltaPpm\":24000,"
        + "\"openInstitutionActivityDeltaPpm\":-8000,"
        + "\"openFactionActivityDeltaPpm\":200000,"
        + "\"openRetailParticipationPpm\":300000,"
        + "\"openInstitutionParticipationPpm\":400000,"
        + "\"openFactionParticipationPpm\":100000,"
        + "\"openExternalFlowPressureBps\":-800000,"
        + "\"openAttentionPpm\":24000,\"openLiquidityStressPpm\":40000,"
        + "\"openBorrowSupplyHintUnits\":100000}}";
  }

  private static String policyResponse(String policyHash) {
    return "{"
        + "\"schemaVersion\":1,\"status\":\"RESOLVED\",\"diagnosticCode\":null,"
        + "\"policy\":{"
        + "\"schemaVersion\":1,\"canonicalEncodingVersion\":1,"
        + "\"participantPolicyVersion\":2,\"modelVersion\":\"participant-flow-v2\","
        + "\"retailSentimentWeightPpm\":500000,"
        + "\"institutionRebalanceWeightPpm\":800000,"
        + "\"factionActivationWeightPpm\":700000,"
        + "\"retailPressureWeightBps\":5000,\"institutionPressureWeightBps\":4000,"
        + "\"factionPressureWeightBps\":3000,\"pressureCapBps\":100000,"
        + "\"baseLiquidityStressPpm\":50000,\"retailStressWeightPpm\":200000,"
        + "\"institutionStressWeightPpm\":250000,\"factionStressWeightPpm\":150000,"
        + "\"stressCapPpm\":900000,\"institutionRebalanceRateCapPpm\":100000,"
        + "\"factionBudgetCapUnits\":10000,\"externalFlowInfluencePpm\":100000,"
        + "\"policyHash\":\""
        + policyHash
        + "\"}}";
  }
}
