/*
 * 职责：验证 ABI96 请求编码、冻结状态哈希重建、去重来源传递和错误响应 fail-closed。
 * 边界：使用假原生响应和纯值合约，不加载 DLL、不读取游戏或正式存档。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ConflictAdaptationHashVerifier;
import org.sectorbourse.contracts.participant.ConflictAdaptationPolicyV1;
import org.sectorbourse.contracts.participant.ConflictAdaptationStateV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

class StarsectorConflictAdaptationEngineV1Test {
  private static final String POLICY_HASH =
      "e7a5582e058535a0d44036c630ba52be56e58ae38074b96c362838cd57d64fd2";
  private static final String DAMAGE_A_HASH =
      "8c4e8bea1284ba04c6634a7247b3f4610e490411b1e9d56e71b8006a673e6299";
  private static final String DAMAGE_B_HASH =
      "a790c1ffc77e429fbacce251b8bf71593fd091b192bf5d68cf1d6d3748d8b5d2";

  @Test
  void serializesRawConflictFactsAndClosesFrozenDayOneStateHash() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorConflictAdaptationEngineV1 port =
        new StarsectorConflictAdaptationEngineV1(
            request -> {
              captured.set(request);
              return response(1, 1, 800_000, 15_015_970, 10_000, 5_000, 15_014_000, DAMAGE_A_HASH);
            });

    ConflictAdaptationStateV1 state =
        port.initialize(
            ConflictAdaptationPolicyV1.currentDefault(),
            "equity:a",
            1L,
            Arrays.asList(damageSignal("damage-a"), warSignal("war-a-1", 1L)));

    assertTrue(captured.get().contains("\"operation\":\"INITIALIZE\""));
    assertTrue(captured.get().contains("\"policyHash\":\"" + POLICY_HASH + "\""));
    assertTrue(captured.get().contains("\"instrumentId\":\"equity:a\""));
    assertTrue(captured.get().contains("\"recovery\":false"));
    assertTrue(captured.get().contains("\"sourceWeightPpm\":1000000"));
    assertTrue(captured.get().contains("\"capacityLossPpm\":400000"));
    assertTrue(captured.get().contains("\"warIntensityPpm\":800000"));
    assertEquals(800_000L, state.warIntensityPpm().ppm());
    assertEquals(15_015_970L, state.expectedWarRiskBps().minorUnits());
    assertEquals(10_000L, state.warAdaptationPpm().ppm());
    assertEquals(5_000L, state.warFatiguePpm().ppm());
    assertEquals(15_014_000L, state.materialDamageSurpriseBps().minorUnits());
    assertEquals(Collections.singletonList(DAMAGE_A_HASH), state.appliedDamageSourceHashes());
    assertEquals(
        "55060a5018171b4a7c5766c3e780dd0f864d65c8b209ef5464bf16e9492f7dec", state.stateHash());
    assertEquals(state.stateHash(), ConflictAdaptationHashVerifier.recomputeStateHash(state));
    assertEquals(96, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_CONFLICT_ADAPTATION);
  }

  @Test
  void advanceEncodesPreviousStateAndRestoresFrozenDedupAndRecoveryVectors() {
    ConflictAdaptationStateV1 dayOne =
        StarsectorConflictAdaptationEngineV1.parseResponse(
            response(1, 1, 800_000, 15_015_970, 10_000, 5_000, 15_014_000, DAMAGE_A_HASH));
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorConflictAdaptationEngineV1 port =
        new StarsectorConflictAdaptationEngineV1(
            request -> {
              captured.set(request);
              return response(2, 2, 800_000, 1_940, 20_000, 10_000, 0, DAMAGE_A_HASH);
            });

    ConflictAdaptationStateV1 dayTwo =
        port.advance(
            dayOne,
            ConflictAdaptationPolicyV1.currentDefault(),
            2L,
            Arrays.asList(damageSignal("damage-a"), warSignal("war-a-2", 2L)));

    assertTrue(captured.get().contains("\"operation\":\"ADVANCE\""));
    assertTrue(
        captured.get().contains("\"appliedDamageSourceHashes\":[\"" + DAMAGE_A_HASH + "\"]"));
    assertTrue(captured.get().contains("\"dayId\":2"));
    assertEquals(2L, dayTwo.dayId());
    assertEquals(2L, dayTwo.stateVersion());
    assertEquals(1_940L, dayTwo.expectedWarRiskBps().minorUnits());
    assertEquals(20_000L, dayTwo.warAdaptationPpm().ppm());
    assertEquals(10_000L, dayTwo.warFatiguePpm().ppm());
    assertEquals(0L, dayTwo.materialDamageSurpriseBps().minorUnits());
    assertEquals(Collections.singletonList(DAMAGE_A_HASH), dayTwo.appliedDamageSourceHashes());
    assertEquals(
        "e90594c0181b9e68a9aad3463eaa869ca9b1e5cb4f6e805488e86becba3b5704", dayTwo.stateHash());

    ConflictAdaptationStateV1 damaged =
        StarsectorConflictAdaptationEngineV1.parseResponse(
            response(
                1,
                1,
                800_000,
                30_000_000,
                10_000,
                5_000,
                30_028_000,
                DAMAGE_A_HASH,
                DAMAGE_B_HASH));
    ConflictAdaptationStateV1 recovered =
        StarsectorConflictAdaptationEngineV1.parseResponse(
            response(2, 2, 0, 0, 0, 0, 0, DAMAGE_A_HASH, DAMAGE_B_HASH));
    assertEquals(
        "c4e5379c7c1d4a806b4a6b3c1f559f30c78d5e4775de43511a7ea23b49e7eda4", damaged.stateHash());
    assertEquals(
        "457cafb552cc0ebaed91d1acd44ea38878249751f0eb1d7b3c6c55d0bd69b01b", recovered.stateHash());
  }

  @Test
  void propagatesDomainOverflowAndCapacityFailuresAndRejectsMalformedStates() {
    IllegalArgumentException input =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                StarsectorConflictAdaptationEngineV1.parseResponse(
                    "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                        + "\"diagnosticCode\":\"SXB-CONFLICT-INPUT\",\"state\":null}"));
    assertEquals("SXB-CONFLICT-INPUT", input.getMessage());
    assertThrows(
        ArithmeticException.class,
        () ->
            StarsectorConflictAdaptationEngineV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"diagnosticCode\":\"SXB-CONFLICT-OVERFLOW\",\"state\":null}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorConflictAdaptationEngineV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"diagnosticCode\":\"SXB-CONFLICT-CAPACITY\",\"state\":null}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorConflictAdaptationEngineV1.parseResponse(
                response(1, 1, 0, 0, 0, 0, 0)
                    .replace("\"state\":{", "\"extra\":true,\"state\":{")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorConflictAdaptationEngineV1.parseResponse(
                response(1, 1, 0, 0, 0, 0, 0)
                    .replace("\"expectedWarRiskBps\":0", "\"expectedWarRiskBps\":\"0\"")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorConflictAdaptationEngineV1.parseResponse(
                response(1, 1, 0, 0, 0, 0, 0, DAMAGE_B_HASH, DAMAGE_A_HASH)));
  }

  private static PublicMarketSignalV1 warSignal(String sourceId, long sourceDay) {
    return PublicMarketSignalV1.create(
        1,
        1,
        PublicMarketSignalKindV1.CAMPAIGN_EVENT,
        sourceId,
        sourceDay,
        "market-a",
        "faction-a",
        Optional.<String>empty(),
        RatePpm.ofPpm(10_000L),
        RateBps.ofMinorUnits(0L),
        RatePpm.ofUnitInterval(250_000L),
        RatePpm.ofUnitInterval(0L),
        RatePpm.ofUnitInterval(500_000L),
        Optional.<RatePpm>empty(),
        Optional.<RatePpm>empty(),
        Optional.<RatePpm>empty(),
        Optional.<RatePpm>empty(),
        Optional.<RateBps>empty(),
        Optional.of(RatePpm.ofUnitInterval(800_000L)),
        1);
  }

  private static PublicMarketSignalV1 damageSignal(String sourceId) {
    return PublicMarketSignalV1.create(
        1,
        1,
        PublicMarketSignalKindV1.INDUSTRY_DISRUPTION,
        sourceId,
        1L,
        "market-a",
        "faction-a",
        Optional.<String>empty(),
        RatePpm.ofPpm(50_000L),
        RateBps.ofMinorUnits(-5_000_000L),
        RatePpm.ofUnitInterval(500_000L),
        RatePpm.ofUnitInterval(200_000L),
        RatePpm.ofUnitInterval(1_000_000L),
        Optional.of(RatePpm.ofUnitInterval(400_000L)),
        Optional.of(RatePpm.ofUnitInterval(500_000L)),
        Optional.of(RatePpm.ofUnitInterval(300_000L)),
        Optional.of(RatePpm.ofUnitInterval(200_000L)),
        Optional.of(RateBps.ofMinorUnits(15_000_000L)),
        Optional.<RatePpm>empty(),
        5);
  }

  private static String response(
      long dayId,
      long stateVersion,
      long warIntensityPpm,
      long expectedWarRiskBps,
      long warAdaptationPpm,
      long warFatiguePpm,
      long materialDamageSurpriseBps,
      String... hashes) {
    StringBuilder applied = new StringBuilder();
    for (int index = 0; index < hashes.length; index++) {
      if (index > 0) {
        applied.append(',');
      }
      applied.append('"').append(hashes[index]).append('"');
    }
    return "{"
        + "\"schemaVersion\":1,\"status\":\"PROJECTED\",\"diagnosticCode\":null,"
        + "\"state\":{"
        + "\"instrumentId\":\"equity:a\","
        + "\"dayId\":"
        + dayId
        + ",\"stateVersion\":"
        + stateVersion
        + ",\"policyHash\":\""
        + POLICY_HASH
        + "\",\"warIntensityPpm\":"
        + warIntensityPpm
        + ",\"expectedWarRiskBps\":"
        + expectedWarRiskBps
        + ",\"warAdaptationPpm\":"
        + warAdaptationPpm
        + ",\"warFatiguePpm\":"
        + warFatiguePpm
        + ",\"materialDamageSurpriseBps\":"
        + materialDamageSurpriseBps
        + ",\"appliedDamageSourceHashes\":["
        + applied
        + "]}}";
  }
}
