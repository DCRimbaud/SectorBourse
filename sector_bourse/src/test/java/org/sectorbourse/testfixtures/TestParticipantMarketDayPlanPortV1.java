/*
 * 文件职责：测试专用参与者日初规划独立 oracle，用于校验 ABI97 冻结兼容向量。
 * 边界：只存在于测试源码，不进入生产 JAR，不读取游戏 API、账户、订单或存档。
 */
package org.sectorbourse.testfixtures;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantEventInputV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.ParticipantMarketDayPlanPortV1;
import org.sectorbourse.contracts.participant.ParticipantMarketDayPlanV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 测试专用参与者日初状态转移实现。 */
public final class TestParticipantMarketDayPlanPortV1 implements ParticipantMarketDayPlanPortV1 {
  private static final long NEUTRAL_EXPOSURE_PPM = 500_000L;

  /** 无状态测试单例。 */
  public static final TestParticipantMarketDayPlanPortV1 INSTANCE =
      new TestParticipantMarketDayPlanPortV1();

  private TestParticipantMarketDayPlanPortV1() {}

  /** {@inheritDoc} */
  @Override
  public ParticipantFlowPolicyV1 currentDefaultPolicy() {
    return ParticipantFlowPolicyV1.create(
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
        Quantity.ofUnits(10_000L),
        RatePpm.ofUnitInterval(100_000L));
  }

  /** {@inheritDoc} */
  @Override
  public ParticipantMarketDayPlanV1 plan(
      String generationId,
      String instrumentId,
      long dayId,
      long seed,
      long sharesOutstandingUnits,
      String instrumentSpecHash,
      long participantPolicyVersion,
      String participantModelVersion,
      String policyHash,
      String marketOpenBaseHash,
      Optional<String> previousDaySummaryHash,
      Optional<ParticipantMarketContextV1> previousContext,
      Optional<ParticipantEventInputV1> eventInput) {
    Objects.requireNonNull(previousDaySummaryHash, "previousDaySummaryHash");
    Objects.requireNonNull(previousContext, "previousContext");
    Objects.requireNonNull(eventInput, "eventInput");
    ParticipantEventInputV1 event = eventInput.orElse(null);
    long attention = event == null ? 0L : event.attentionDeltaPpm().ppm();
    long pressureBps = event == null ? 0L : event.pressureDeltaBps().minorUnits();
    long activation = event == null ? 0L : event.factionActivationPpm().ppm();
    long liquidityStress = event == null ? 0L : event.liquidityReductionPpm().ppm();
    long gapDays =
        previousContext.isPresent()
            ? Math.subtractExact(dayId, previousContext.get().openInput().dayId())
            : 1L;
    ParticipantFlowStateV1 previousState =
        previousContext.isPresent() ? previousContext.get().flowState() : null;
    long previousAttention =
        previousState == null
            ? 0L
            : decayByHalvings(previousState.retailAttentionPpm().ppm(), gapDays);
    long previousSentiment =
        previousState == null
            ? 0L
            : decayByHalvings(previousState.retailSentimentPpm().ppm(), gapDays);
    long previousValuationGap =
        previousState == null
            ? 0L
            : decayByHalvings(previousState.institutionValuationGapPpm().ppm(), gapDays);
    long previousFactionPressure =
        previousState == null
            ? 0L
            : decayByHalvings(previousState.factionStrategicPressureBps().minorUnits(), gapDays);
    long stateVersion =
        previousState == null ? 1L : Math.addExact(previousState.stateVersion(), gapDays);
    long instrumentStateVersion =
        previousContext.isPresent()
            ? Math.addExact(previousContext.get().openInput().instrumentStateVersion(), gapDays)
            : 1L;
    ParticipantFlowStateV1 state =
        ParticipantFlowStateV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            instrumentId,
            dayId,
            stateVersion,
            participantModelVersion,
            generationId,
            RatePpm.ofUnitInterval(clampUnit(previousAttention + attention)),
            RatePpm.ofPpm(clampSignedPpm(previousSentiment + pressureBps / 100L)),
            RatePpm.ofPpm(clampSignedPpm(previousValuationGap + pressureBps / 200L)),
            RatePpm.ofUnitInterval(clampUnit(NEUTRAL_EXPOSURE_PPM + pressureBps / 400L)),
            RatePpm.ofUnitInterval(clampUnit(100_000L + attention / 10L)),
            Quantity.ofUnits(Math.max(1L, sharesOutstandingUnits / 100L)),
            RatePpm.ofUnitInterval(clampUnit(NEUTRAL_EXPOSURE_PPM + activation / 2L)),
            RateBps.ofMinorUnits(clampAddBps(previousFactionPressure, pressureBps)),
            RatePpm.ofUnitInterval(clampUnit(Math.max(0L, pressureBps) / 400L)),
            RatePpm.ofUnitInterval(clampUnit(Math.max(0L, -pressureBps) / 400L)),
            policyHash);
    Optional<String> priorSummary =
        previousDaySummaryHash.isPresent()
            ? previousDaySummaryHash
            : previousContext.isPresent()
                ? Optional.of(previousContext.get().contextHash())
                : Optional.<String>empty();
    String openInputId =
        stableId("participant-open", generationId, instrumentId, Long.toString(dayId));
    ParticipantOpenInput open =
        ParticipantOpenInput.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            openInputId,
            instrumentId,
            instrumentSpecHash,
            dayId,
            generationId,
            seed,
            policyHash,
            participantPolicyVersion,
            instrumentStateVersion,
            state.stateHash(),
            priorSummary,
            marketOpenBaseHash,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            RatePpm.ofPpm(clampSignedPpm(attention)),
            RatePpm.ofPpm(clampSignedPpm(pressureBps / 100L)),
            RatePpm.ofPpm(clampSignedPpm(activation)),
            RatePpm.ofUnitInterval(300_000L),
            RatePpm.ofUnitInterval(400_000L),
            RatePpm.ofUnitInterval(100_000L),
            RateBps.ofMinorUnits(pressureBps),
            RatePpm.ofUnitInterval(clampUnit(attention)),
            RatePpm.ofUnitInterval(clampUnit(liquidityStress)),
            Quantity.ofUnits(Math.max(1L, sharesOutstandingUnits / 100L)),
            DataQuality.VALID);
    String tickInputId =
        stableId("participant-tick", generationId, instrumentId, Long.toString(dayId), "0");
    return new ParticipantMarketDayPlanV1(state, open, tickInputId);
  }

  /** {@inheritDoc} */
  @Override
  public List<Integer> selectCurrentSignals(
      long dayId,
      List<PublicMarketSignalV1> previousSignals,
      List<PublicMarketSignalV1> sourceSignals) {
    Objects.requireNonNull(previousSignals, "previousSignals");
    Objects.requireNonNull(sourceSignals, "sourceSignals");
    Map<String, PublicMarketSignalV1> previousBySource =
        new TreeMap<String, PublicMarketSignalV1>();
    for (PublicMarketSignalV1 previous : previousSignals) {
      previousBySource.put(previous.sourceId(), previous);
    }
    List<Integer> selected = new ArrayList<Integer>();
    for (int index = 0; index < sourceSignals.size(); index++) {
      PublicMarketSignalV1 signal = sourceSignals.get(index);
      PublicMarketSignalV1 previous = previousBySource.get(signal.sourceId());
      if (signal.sourceDay() == dayId && (previous == null || payloadChanged(previous, signal))) {
        selected.add(Integer.valueOf(index));
      }
    }
    return selected;
  }

  private static boolean payloadChanged(
      PublicMarketSignalV1 previous, PublicMarketSignalV1 current) {
    return previous.kind() != current.kind()
        || !previous.marketId().equals(current.marketId())
        || !previous.factionId().equals(current.factionId())
        || !previous.relatedCommodityId().equals(current.relatedCommodityId())
        || !previous.attentionDeltaPpm().equals(current.attentionDeltaPpm())
        || !previous.pressureDeltaBps().equals(current.pressureDeltaBps())
        || !previous.factionActivationPpm().equals(current.factionActivationPpm())
        || !previous.liquidityReductionPpm().equals(current.liquidityReductionPpm())
        || !previous.sourceWeightPpm().equals(current.sourceWeightPpm())
        || !previous.capacityLossPpm().equals(current.capacityLossPpm())
        || !previous.outputLossPpm().equals(current.outputLossPpm())
        || !previous.routeDisruptionPpm().equals(current.routeDisruptionPpm())
        || !previous.marketAccessLossPpm().equals(current.marketAccessLossPpm())
        || !previous.expectedDamageBps().equals(current.expectedDamageBps())
        || !previous.warIntensityPpm().equals(current.warIntensityPpm())
        || previous.expiresAfterDays() != current.expiresAfterDays();
  }

  private static long decayByHalvings(long value, long days) {
    long result = value;
    long halvings = Math.min(Math.max(0L, days), 63L);
    for (long index = 0L; index < halvings && result != 0L; index++) {
      result /= 2L;
    }
    return result;
  }

  private static long clampAddBps(long left, long right) {
    return Math.max(
        RateBps.MIN_MINOR_UNITS, Math.min(RateBps.MAX_MINOR_UNITS, Math.addExact(left, right)));
  }

  private static long clampSignedPpm(long value) {
    return Math.max(-RatePpm.MAX_PPM, Math.min(value, RatePpm.MAX_PPM));
  }

  private static long clampUnit(long value) {
    return Math.max(0L, Math.min(value, RatePpm.UNIT_INTERVAL_MAX_PPM));
  }

  private static String stableId(String prefix, String... parts) {
    StringBuilder input = new StringBuilder(prefix);
    for (String part : parts) {
      input.append('|').append(part);
    }
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256")
              .digest(input.toString().getBytes(StandardCharsets.UTF_8));
      StringBuilder result = new StringBuilder(prefix).append('-');
      for (int index = 0; index < 24; index++) {
        int value = digest[index / 2] & 0xff;
        int nibble = (index & 1) == 0 ? value >>> 4 : value & 0x0f;
        result.append(Character.forDigit(nibble, 16));
      }
      return result.toString();
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }
}
