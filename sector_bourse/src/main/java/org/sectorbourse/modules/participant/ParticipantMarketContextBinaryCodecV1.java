/*
 * 职责：解码 `SXB-PMC-1` 参与者市场上下文的规范二进制载荷并重建只读领域 DTO。
 * 边界：只接受 Rust `encode_participant_market_context_v1_binary` 的固定字段布局，不接受 JSON。
 * 失败语义：版本、长度、布尔、修改 UTF-8、计数、字段关系或尾部任一错误都立即失败。
 * 线程与生命周期：静态无状态函数。
 */
package org.sectorbourse.modules.participant;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ConflictAdaptationStateV1;
import org.sectorbourse.contracts.participant.ParticipantFlowPolicyV1;
import org.sectorbourse.contracts.participant.ParticipantFlowStateV1;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 参与者上下文的规范二进制解码器。 */
public final class ParticipantMarketContextBinaryCodecV1 {
  private static final int MAGIC = 0x5342_5850;
  private static final int VERSION = 1;
  private static final String PREFIX = "SXB-PMC-1:";
  private static final int MAX_PAYLOAD_BYTES = 16 * 1024 * 1024;

  private ParticipantMarketContextBinaryCodecV1() {}

  /** 解码完整二进制上下文并重建领域镜像。 */
  public static ParticipantMarketContextV1 decode(byte[] source) {
    if (source == null || source.length == 0 || source.length > MAX_PAYLOAD_BYTES) {
      throw new IllegalArgumentException("participant context binary is missing or oversized");
    }
    Reader reader = new Reader(source);
    if (reader.readI32("participant context magic") != MAGIC) {
      throw new IllegalArgumentException("participant context magic is invalid");
    }
    if (reader.readI32("participant context version") != VERSION) {
      throw new IllegalArgumentException("participant context version is unsupported");
    }
    ParticipantOpenInput open = readOpen(reader);
    ParticipantFlowStateV1 state = readFlowState(reader);
    ParticipantFlowPolicyV1 policy = readFlowPolicy(reader);
    ConflictAdaptationStateV1 conflict = readConflict(reader);
    int count = reader.readCount("participant source signal count", 8);
    List<PublicMarketSignalV1> signals = new ArrayList<PublicMarketSignalV1>(count);
    String previousHash = null;
    for (int index = 0; index < count; index++) {
      PublicMarketSignalV1 signal = readSignal(reader);
      if (previousHash != null && previousHash.compareTo(signal.sourceHash()) >= 0) {
        throw new IllegalArgumentException("participant source signals are not sorted and unique");
      }
      previousHash = signal.sourceHash();
      signals.add(signal);
    }
    reader.requireFinished("participant context");
    if (!open.instrumentId().equals(state.instrumentId())
        || !open.instrumentId().equals(conflict.instrumentId())
        || open.dayId() != state.dayId()
        || open.dayId() != conflict.dayId()
        || !open.generationId().equals(state.sourceGeneration())
        || !open.participantStateHash().equals(state.stateHash())
        || open.participantPolicyVersion() != policy.participantPolicyVersion()
        || !state.participantModelVersion().equals(policy.modelVersion())
        || !state.lastPolicyHash().equals(policy.policyHash())) {
      throw new IllegalArgumentException("participant context identities or hashes disagree");
    }
    String canonicalPayload = PREFIX + Base64.getEncoder().encodeToString(source);
    return ParticipantMarketContextV1.fromRustBinaryProjection(
        open, state, policy, conflict, signals, canonicalPayload);
  }

  private static ParticipantOpenInput readOpen(Reader reader) {
    int schemaVersion = reader.nonNegativeInt("open.schemaVersion");
    String inputId = reader.readModifiedUtf8("open.inputId");
    String instrumentId = reader.readModifiedUtf8("open.instrumentId");
    String instrumentSpecHash = reader.readModifiedUtf8("open.instrumentSpecHash");
    long dayId = reader.nonNegativeLong("open.dayId");
    String generationId = reader.readModifiedUtf8("open.generationId");
    long seed = reader.readI64("open.seed");
    String configHash = reader.readModifiedUtf8("open.configHash");
    long participantPolicyVersion = reader.nonNegativeLong("open.participantPolicyVersion");
    long instrumentStateVersion = reader.nonNegativeLong("open.instrumentStateVersion");
    String participantStateHash = reader.readModifiedUtf8("open.participantStateHash");
    String previousDaySummaryHash = reader.readOptionalModifiedUtf8("open.previousDaySummaryHash");
    String marketOpenBaseSnapshotHash = reader.readModifiedUtf8("open.marketOpenBaseSnapshotHash");
    int canonicalEncodingVersion = reader.nonNegativeInt("open.canonicalEncodingVersion");
    return ParticipantOpenInput.create(
        schemaVersion,
        inputId,
        instrumentId,
        instrumentSpecHash,
        dayId,
        generationId,
        seed,
        configHash,
        participantPolicyVersion,
        instrumentStateVersion,
        participantStateHash,
        Optional.ofNullable(previousDaySummaryHash),
        marketOpenBaseSnapshotHash,
        canonicalEncodingVersion,
        RatePpm.ofPpm(reader.readI64("open.retailActivityDeltaPpm")),
        RatePpm.ofPpm(reader.readI64("open.institutionActivityDeltaPpm")),
        RatePpm.ofPpm(reader.readI64("open.factionActivityDeltaPpm")),
        RatePpm.ofUnitInterval(reader.readI64("open.retailParticipationPpm")),
        RatePpm.ofUnitInterval(reader.readI64("open.institutionParticipationPpm")),
        RatePpm.ofUnitInterval(reader.readI64("open.factionParticipationPpm")),
        RateBps.ofMinorUnits(reader.readI64("open.externalFlowPressureBps")),
        RatePpm.ofUnitInterval(reader.readI64("open.attentionPpm")),
        RatePpm.ofUnitInterval(reader.readI64("open.liquidityStressPpm")),
        Quantity.ofUnits(reader.readI64("open.borrowSupplyHintUnits")),
        DataQuality.valueOf(reader.readModifiedUtf8("open.dataQuality")));
  }

  private static ParticipantFlowStateV1 readFlowState(Reader reader) {
    int schemaVersion = reader.requireVersion("state.schemaVersion");
    int canonicalEncodingVersion = reader.requireVersion("state.canonicalEncodingVersion");
    return ParticipantFlowStateV1.create(
        schemaVersion,
        canonicalEncodingVersion,
        reader.readModifiedUtf8("state.instrumentId"),
        reader.nonNegativeLong("state.dayId"),
        reader.nonNegativeLong("state.stateVersion"),
        reader.readModifiedUtf8("state.participantModelVersion"),
        reader.readModifiedUtf8("state.sourceGeneration"),
        RatePpm.ofUnitInterval(reader.readI64("state.retailAttentionPpm")),
        RatePpm.ofPpm(reader.readI64("state.retailSentimentPpm")),
        RatePpm.ofPpm(reader.readI64("state.institutionValuationGapPpm")),
        RatePpm.ofUnitInterval(reader.readI64("state.institutionTargetExposurePpm")),
        RatePpm.ofUnitInterval(reader.readI64("state.institutionRebalanceRatePpm")),
        Quantity.ofUnits(reader.readI64("state.factionBudgetUnits")),
        RatePpm.ofUnitInterval(reader.readI64("state.factionStrategicTargetPpm")),
        RateBps.ofMinorUnits(reader.readI64("state.factionStrategicPressureBps")),
        RatePpm.ofUnitInterval(reader.readI64("state.externalSavingsRatePpm")),
        RatePpm.ofUnitInterval(reader.readI64("state.externalWithdrawalRatePpm")),
        reader.readModifiedUtf8("state.lastPolicyHash"));
  }

  private static ParticipantFlowPolicyV1 readFlowPolicy(Reader reader) {
    int schemaVersion = reader.requireVersion("policy.schemaVersion");
    int canonicalEncodingVersion = reader.requireVersion("policy.canonicalEncodingVersion");
    return ParticipantFlowPolicyV1.create(
        schemaVersion,
        canonicalEncodingVersion,
        reader.nonNegativeLong("policy.participantPolicyVersion"),
        reader.readModifiedUtf8("policy.modelVersion"),
        RatePpm.ofPpm(reader.readI64("policy.retailSentimentWeightPpm")),
        RatePpm.ofUnitInterval(reader.readI64("policy.institutionRebalanceWeightPpm")),
        RatePpm.ofUnitInterval(reader.readI64("policy.factionActivationWeightPpm")),
        RateBps.ofMinorUnits(reader.readI64("policy.retailPressureWeightBps")),
        RateBps.ofMinorUnits(reader.readI64("policy.institutionPressureWeightBps")),
        RateBps.ofMinorUnits(reader.readI64("policy.factionPressureWeightBps")),
        RateBps.ofMinorUnits(reader.readI64("policy.pressureCapBps")),
        RatePpm.ofUnitInterval(reader.readI64("policy.baseLiquidityStressPpm")),
        RatePpm.ofUnitInterval(reader.readI64("policy.retailStressWeightPpm")),
        RatePpm.ofUnitInterval(reader.readI64("policy.institutionStressWeightPpm")),
        RatePpm.ofUnitInterval(reader.readI64("policy.factionStressWeightPpm")),
        RatePpm.ofUnitInterval(reader.readI64("policy.stressCapPpm")),
        RatePpm.ofUnitInterval(reader.readI64("policy.institutionRebalanceRateCapPpm")),
        Quantity.ofUnits(reader.readI64("policy.factionBudgetCapUnits")),
        RatePpm.ofUnitInterval(reader.readI64("policy.externalFlowInfluencePpm")));
  }

  private static ConflictAdaptationStateV1 readConflict(Reader reader) {
    int schemaVersion = reader.requireVersion("conflict.schemaVersion");
    int canonicalEncodingVersion = reader.requireVersion("conflict.canonicalEncodingVersion");
    String instrumentId = reader.readModifiedUtf8("conflict.instrumentId");
    long dayId = reader.nonNegativeLong("conflict.dayId");
    long stateVersion = reader.nonNegativeLong("conflict.stateVersion");
    String policyHash = reader.readModifiedUtf8("conflict.policyHash");
    RatePpm warIntensity = RatePpm.ofUnitInterval(reader.readI64("conflict.warIntensityPpm"));
    RateBps expectedWarRisk = RateBps.ofMinorUnits(reader.readI64("conflict.expectedWarRiskBps"));
    RatePpm warAdaptation = RatePpm.ofUnitInterval(reader.readI64("conflict.warAdaptationPpm"));
    RatePpm warFatigue = RatePpm.ofUnitInterval(reader.readI64("conflict.warFatiguePpm"));
    RateBps materialDamage =
        RateBps.ofMinorUnits(reader.readI64("conflict.materialDamageSurpriseBps"));
    int count = reader.readCount("conflict.appliedDamageSourceHashes", 2);
    List<String> hashes = new ArrayList<String>(count);
    String previous = null;
    for (int index = 0; index < count; index++) {
      String hash = reader.readModifiedUtf8("conflict.damageSourceHash");
      if (previous != null && previous.compareTo(hash) >= 0) {
        throw new IllegalArgumentException(
            "conflict appliedDamageSourceHashes must be sorted and unique");
      }
      previous = hash;
      hashes.add(hash);
    }
    return ConflictAdaptationStateV1.create(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        dayId,
        stateVersion,
        policyHash,
        warIntensity,
        expectedWarRisk,
        warAdaptation,
        warFatigue,
        materialDamage,
        hashes);
  }

  private static PublicMarketSignalV1 readSignal(Reader reader) {
    int schemaVersion = reader.requireVersion("signal.schemaVersion");
    int canonicalEncodingVersion = reader.requireVersion("signal.canonicalEncodingVersion");
    PublicMarketSignalKindV1 kind =
        PublicMarketSignalKindV1.valueOf(reader.readModifiedUtf8("signal.kind"));
    String sourceId = reader.readModifiedUtf8("signal.sourceId");
    long sourceDay = reader.nonNegativeLong("signal.sourceDay");
    String marketId = reader.readModifiedUtf8("signal.marketId");
    String factionId = reader.readModifiedUtf8("signal.factionId");
    String relatedCommodityId = reader.readOptionalModifiedUtf8("signal.relatedCommodityId");
    RatePpm attentionDelta = RatePpm.ofPpm(reader.readI64("signal.attentionDeltaPpm"));
    RateBps pressureDelta = RateBps.ofMinorUnits(reader.readI64("signal.pressureDeltaBps"));
    RatePpm factionActivation =
        RatePpm.ofUnitInterval(reader.readI64("signal.factionActivationPpm"));
    RatePpm liquidityReduction =
        RatePpm.ofUnitInterval(reader.readI64("signal.liquidityReductionPpm"));
    RatePpm sourceWeight = RatePpm.ofUnitInterval(reader.readI64("signal.confidencePpm"));
    Optional<RatePpm> capacityLoss = readOptionalPpm(reader, "signal.capacityLossPpm");
    Optional<RatePpm> outputLoss = readOptionalPpm(reader, "signal.outputLossPpm");
    Optional<RatePpm> routeDisruption = readOptionalPpm(reader, "signal.routeDisruptionPpm");
    Optional<RatePpm> marketAccessLoss = readOptionalPpm(reader, "signal.marketAccessLossPpm");
    Optional<RateBps> expectedDamage = readOptionalBps(reader, "signal.expectedDamageBps");
    Optional<RatePpm> warIntensity = readOptionalPpm(reader, "signal.warIntensityPpm");
    int expiresAfterDays = reader.readI32("signal.expiresAfterDays");
    return PublicMarketSignalV1.create(
        schemaVersion,
        canonicalEncodingVersion,
        kind,
        sourceId,
        sourceDay,
        marketId,
        factionId,
        Optional.ofNullable(relatedCommodityId),
        attentionDelta,
        pressureDelta,
        factionActivation,
        liquidityReduction,
        sourceWeight,
        capacityLoss,
        outputLoss,
        routeDisruption,
        marketAccessLoss,
        expectedDamage,
        warIntensity,
        expiresAfterDays);
  }

  private static Optional<RatePpm> readOptionalPpm(Reader reader, String label) {
    if (!reader.readBool(label + " present")) {
      return Optional.empty();
    }
    return Optional.of(RatePpm.ofUnitInterval(reader.readI64(label)));
  }

  private static Optional<RateBps> readOptionalBps(Reader reader, String label) {
    if (!reader.readBool(label + " present")) {
      return Optional.empty();
    }
    return Optional.of(RateBps.ofMinorUnits(reader.readI64(label)));
  }

  private static final class Reader {
    private final byte[] source;
    private int offset;

    Reader(byte[] source) {
      this.source = source;
    }

    int readI32(String label) {
      require(4, label);
      int value = ByteBuffer.wrap(source, offset, 4).order(ByteOrder.BIG_ENDIAN).getInt();
      offset += 4;
      return value;
    }

    long readI64(String label) {
      require(8, label);
      long value = ByteBuffer.wrap(source, offset, 8).order(ByteOrder.BIG_ENDIAN).getLong();
      offset += 8;
      return value;
    }

    boolean readBool(String label) {
      require(1, label);
      int value = source[offset++] & 0xff;
      if (value == 0) {
        return false;
      }
      if (value == 1) {
        return true;
      }
      throw new IllegalArgumentException(label + " boolean marker is invalid");
    }

    int requireVersion(String label) {
      int value = readI32(label);
      if (value != VERSION) {
        throw new IllegalArgumentException(label + " is unsupported");
      }
      return value;
    }

    int nonNegativeInt(String label) {
      int value = readI32(label);
      if (value < 0) {
        throw new IllegalArgumentException(label + " must be non-negative");
      }
      return value;
    }

    long nonNegativeLong(String label) {
      long value = readI64(label);
      if (value < 0L) {
        throw new IllegalArgumentException(label + " must be non-negative");
      }
      return value;
    }

    int readCount(String label, int minimumBytesPerItem) {
      int count = readI32(label);
      if (count < 0) {
        throw new IllegalArgumentException(label + " is negative");
      }
      int minimum = Math.max(1, minimumBytesPerItem);
      if ((long) count * (long) minimum > source.length - offset) {
        throw new IllegalArgumentException(label + " exceeds remaining payload");
      }
      return count;
    }

    String readModifiedUtf8(String label) {
      require(2, label + " length");
      int length = ((source[offset] & 0xff) << 8) | (source[offset + 1] & 0xff);
      offset += 2;
      require(length, label);
      byte[] withPrefix = new byte[2 + length];
      withPrefix[0] = (byte) ((length >>> 8) & 0xff);
      withPrefix[1] = (byte) (length & 0xff);
      System.arraycopy(source, offset, withPrefix, 2, length);
      offset += length;
      try {
        return new DataInputStream(new ByteArrayInputStream(withPrefix)).readUTF();
      } catch (IOException invalid) {
        throw new IllegalArgumentException(label + " modified UTF-8 is invalid", invalid);
      }
    }

    String readOptionalModifiedUtf8(String label) {
      return readBool(label + " present") ? readModifiedUtf8(label) : null;
    }

    void requireFinished(String label) {
      if (offset != source.length) {
        throw new IllegalArgumentException(label + " contains trailing bytes");
      }
    }

    private void require(int count, String label) {
      if (count < 0 || count > source.length - offset) {
        throw new IllegalArgumentException(label + " is truncated");
      }
    }
  }
}
