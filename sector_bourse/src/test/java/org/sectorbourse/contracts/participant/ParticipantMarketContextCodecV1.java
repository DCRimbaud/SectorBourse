/*
 * 文件职责：在持久化快照中编码和解码参与者市场上下文的版本化规范载荷。
 * 格式：固定 magic/version 和字段顺序的二进制流，再使用标准 Base64 包装。
 * 失败语义：未知版本、截断、尾随字节或字段越界均拒绝，不尝试宽松修复。
 * 最近修改：2026-12-09 22:15:00 +08:00。
 */
package org.sectorbourse.contracts.participant;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.market.DataQuality;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 参与者市场上下文的版本化二进制编解码器。 */
public final class ParticipantMarketContextCodecV1 {
  private static final String PREFIX = "SXB-PMC-1:";
  private static final int MAGIC = 0x53425850;
  private static final int VERSION = 1;

  private ParticipantMarketContextCodecV1() {}

  public static String encode(ParticipantMarketContextV1 value) {
    Objects.requireNonNull(value, "value");
    ParticipantCanonicalBinaryV1.Writer output = new ParticipantCanonicalBinaryV1.Writer();
    output.writeInt(MAGIC);
    output.writeInt(VERSION);
    writeOpen(output, value.openInput());
    writeState(output, value.flowState());
    writePolicy(output, value.flowPolicy());
    writeConflict(output, value.conflictState());
    output.writeInt(value.sourceSignals().size());
    for (PublicMarketSignalV1 signal : value.sourceSignals()) {
      writeSignal(output, signal);
    }
    return PREFIX + output.toBase64();
  }

  public static ParticipantMarketContextV1 decode(String source) {
    Objects.requireNonNull(source, "source");
    if (!source.startsWith(PREFIX)) {
      throw new IllegalArgumentException("participant context prefix is unsupported");
    }
    ParticipantCanonicalBinaryV1.Reader input =
        ParticipantCanonicalBinaryV1.Reader.fromBase64(source.substring(PREFIX.length()));
    if (input.readInt() != MAGIC) {
      throw new IllegalArgumentException("participant context magic is invalid");
    }
    if (input.readInt() != VERSION) {
      throw new IllegalArgumentException("participant context version is unsupported");
    }
    ParticipantOpenInput open = readOpen(input);
    ParticipantFlowStateV1 state = readState(input);
    ParticipantFlowPolicyV1 policy = readPolicy(input);
    ConflictAdaptationStateV1 conflict = readConflict(input);
    int count = input.readInt();
    if (count < 0) {
      throw new IllegalArgumentException("participant source signal count is invalid");
    }
    List<PublicMarketSignalV1> signals = new ArrayList<PublicMarketSignalV1>();
    for (int index = 0; index < count; index++) {
      signals.add(readSignal(input));
    }
    if (input.remaining() != 0) {
      throw new IllegalArgumentException("participant context contains trailing bytes");
    }
    ParticipantMarketContextV1 provisional =
        ParticipantMarketContextV1.fromRustProjection(
            open,
            state,
            policy,
            conflict,
            signals,
            "0000000000000000000000000000000000000000000000000000000000000000",
            "SXB-PMC-1:AA==");
    return ParticipantMarketContextV1.fromRustProjection(
        open,
        state,
        policy,
        conflict,
        signals,
        ParticipantMarketContextHashVerifier.recompute(provisional),
        source);
  }

  private static void writeOpen(
      ParticipantCanonicalBinaryV1.Writer output, ParticipantOpenInput value) {
    output.writeInt(value.schemaVersion());
    output.writeUTF(value.inputId());
    output.writeUTF(value.instrumentId());
    output.writeUTF(value.instrumentSpecHash());
    output.writeLong(value.dayId());
    output.writeUTF(value.generationId());
    output.writeLong(value.seed());
    output.writeUTF(value.configHash());
    output.writeLong(value.participantPolicyVersion());
    output.writeLong(value.instrumentStateVersion());
    output.writeUTF(value.participantStateHash());
    writeOptionalString(output, value.previousDaySummaryHash());
    output.writeUTF(value.marketOpenBaseSnapshotHash());
    output.writeInt(value.canonicalEncodingVersion());
    output.writeLong(value.retailActivityDeltaPpm().ppm());
    output.writeLong(value.institutionActivityDeltaPpm().ppm());
    output.writeLong(value.factionActivityDeltaPpm().ppm());
    output.writeLong(value.retailParticipationPpm().ppm());
    output.writeLong(value.institutionParticipationPpm().ppm());
    output.writeLong(value.factionParticipationPpm().ppm());
    output.writeLong(value.externalFlowPressureBps().minorUnits());
    output.writeLong(value.attentionPpm().ppm());
    output.writeLong(value.liquidityStressPpm().ppm());
    output.writeLong(value.borrowSupplyHintUnits().units());
    output.writeUTF(value.dataQuality().name());
  }

  private static ParticipantOpenInput readOpen(ParticipantCanonicalBinaryV1.Reader input) {
    return ParticipantOpenInput.fromAuthoritativeFields(
        input.readInt(),
        input.readUTF(),
        input.readUTF(),
        input.readUTF(),
        input.readLong(),
        input.readUTF(),
        input.readLong(),
        input.readUTF(),
        input.readLong(),
        input.readLong(),
        input.readUTF(),
        readOptionalString(input),
        input.readUTF(),
        input.readInt(),
        RatePpm.ofPpm(input.readLong()),
        RatePpm.ofPpm(input.readLong()),
        RatePpm.ofPpm(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        RateBps.ofMinorUnits(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        Quantity.ofUnits(input.readLong()),
        DataQuality.valueOf(input.readUTF()),
        repeat('f'));
  }

  private static void writeState(
      ParticipantCanonicalBinaryV1.Writer output, ParticipantFlowStateV1 value) {
    output.writeInt(value.schemaVersion());
    output.writeInt(value.canonicalEncodingVersion());
    output.writeUTF(value.instrumentId());
    output.writeLong(value.dayId());
    output.writeLong(value.stateVersion());
    output.writeUTF(value.participantModelVersion());
    output.writeUTF(value.sourceGeneration());
    output.writeLong(value.retailAttentionPpm().ppm());
    output.writeLong(value.retailSentimentPpm().ppm());
    output.writeLong(value.institutionValuationGapPpm().ppm());
    output.writeLong(value.institutionTargetExposurePpm().ppm());
    output.writeLong(value.institutionRebalanceRatePpm().ppm());
    output.writeLong(value.factionBudgetUnits().units());
    output.writeLong(value.factionStrategicTargetPpm().ppm());
    output.writeLong(value.factionStrategicPressureBps().minorUnits());
    output.writeLong(value.externalSavingsRatePpm().ppm());
    output.writeLong(value.externalWithdrawalRatePpm().ppm());
    output.writeUTF(value.lastPolicyHash());
  }

  private static ParticipantFlowStateV1 readState(ParticipantCanonicalBinaryV1.Reader input) {
    return ParticipantFlowStateV1.create(
        input.readInt(),
        input.readInt(),
        input.readUTF(),
        input.readLong(),
        input.readLong(),
        input.readUTF(),
        input.readUTF(),
        RatePpm.ofUnitInterval(input.readLong()),
        RatePpm.ofPpm(input.readLong()),
        RatePpm.ofPpm(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        Quantity.ofUnits(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        RateBps.ofMinorUnits(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        input.readUTF());
  }

  private static void writePolicy(
      ParticipantCanonicalBinaryV1.Writer output, ParticipantFlowPolicyV1 value) {
    output.writeInt(value.schemaVersion());
    output.writeInt(value.canonicalEncodingVersion());
    output.writeLong(value.participantPolicyVersion());
    output.writeUTF(value.modelVersion());
    output.writeLong(value.retailSentimentWeightPpm().ppm());
    output.writeLong(value.institutionRebalanceWeightPpm().ppm());
    output.writeLong(value.factionActivationWeightPpm().ppm());
    output.writeLong(value.retailPressureWeightBps().minorUnits());
    output.writeLong(value.institutionPressureWeightBps().minorUnits());
    output.writeLong(value.factionPressureWeightBps().minorUnits());
    output.writeLong(value.pressureCapBps().minorUnits());
    output.writeLong(value.baseLiquidityStressPpm().ppm());
    output.writeLong(value.retailStressWeightPpm().ppm());
    output.writeLong(value.institutionStressWeightPpm().ppm());
    output.writeLong(value.factionStressWeightPpm().ppm());
    output.writeLong(value.stressCapPpm().ppm());
    output.writeLong(value.institutionRebalanceRateCapPpm().ppm());
    output.writeLong(value.factionBudgetCapUnits().units());
    output.writeLong(value.externalFlowInfluencePpm().ppm());
  }

  private static ParticipantFlowPolicyV1 readPolicy(ParticipantCanonicalBinaryV1.Reader input) {
    return ParticipantFlowPolicyV1.create(
        input.readInt(),
        input.readInt(),
        input.readLong(),
        input.readUTF(),
        RatePpm.ofPpm(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        RateBps.ofMinorUnits(input.readLong()),
        RateBps.ofMinorUnits(input.readLong()),
        RateBps.ofMinorUnits(input.readLong()),
        RateBps.ofMinorUnits(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        Quantity.ofUnits(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()));
  }

  private static void writeConflict(
      ParticipantCanonicalBinaryV1.Writer output, ConflictAdaptationStateV1 value) {
    output.writeInt(value.schemaVersion());
    output.writeInt(value.canonicalEncodingVersion());
    output.writeUTF(value.instrumentId());
    output.writeLong(value.dayId());
    output.writeLong(value.stateVersion());
    output.writeUTF(value.policyHash());
    output.writeLong(value.warIntensityPpm().ppm());
    output.writeLong(value.expectedWarRiskBps().minorUnits());
    output.writeLong(value.warAdaptationPpm().ppm());
    output.writeLong(value.warFatiguePpm().ppm());
    output.writeLong(value.materialDamageSurpriseBps().minorUnits());
    output.writeInt(value.appliedDamageSourceHashes().size());
    for (String hash : value.appliedDamageSourceHashes()) {
      output.writeUTF(hash);
    }
  }

  private static ConflictAdaptationStateV1 readConflict(ParticipantCanonicalBinaryV1.Reader input) {
    int schemaVersion = input.readInt();
    int canonicalEncodingVersion = input.readInt();
    String instrumentId = input.readUTF();
    long dayId = input.readLong();
    long stateVersion = input.readLong();
    String policyHash = input.readUTF();
    RatePpm warIntensity = RatePpm.ofUnitInterval(input.readLong());
    RateBps expectedRisk = RateBps.ofMinorUnits(input.readLong());
    RatePpm adaptation = RatePpm.ofUnitInterval(input.readLong());
    RatePpm fatigue = RatePpm.ofUnitInterval(input.readLong());
    RateBps surprise = RateBps.ofMinorUnits(input.readLong());
    int count = input.readInt();
    if (count < 0) {
      throw new IllegalArgumentException("applied damage source count is invalid");
    }
    List<String> hashes = new ArrayList<String>();
    for (int index = 0; index < count; index++) {
      hashes.add(input.readUTF());
    }
    return ConflictAdaptationStateV1.create(
        schemaVersion,
        canonicalEncodingVersion,
        instrumentId,
        dayId,
        stateVersion,
        policyHash,
        warIntensity,
        expectedRisk,
        adaptation,
        fatigue,
        surprise,
        hashes);
  }

  private static void writeSignal(
      ParticipantCanonicalBinaryV1.Writer output, PublicMarketSignalV1 value) {
    output.writeInt(value.schemaVersion());
    output.writeInt(value.canonicalEncodingVersion());
    output.writeUTF(value.kind().name());
    output.writeUTF(value.sourceId());
    output.writeLong(value.sourceDay());
    output.writeUTF(value.marketId());
    output.writeUTF(value.factionId());
    writeOptionalString(output, value.relatedCommodityId());
    output.writeLong(value.attentionDeltaPpm().ppm());
    output.writeLong(value.pressureDeltaBps().minorUnits());
    output.writeLong(value.factionActivationPpm().ppm());
    output.writeLong(value.liquidityReductionPpm().ppm());
    // 历史 schema 字段名保持不变；实际语义是来源贡献权重。
    output.writeLong(value.sourceWeightPpm().ppm());
    writeOptionalPpm(output, value.capacityLossPpm());
    writeOptionalPpm(output, value.outputLossPpm());
    writeOptionalPpm(output, value.routeDisruptionPpm());
    writeOptionalPpm(output, value.marketAccessLossPpm());
    writeOptionalBps(output, value.expectedDamageBps());
    writeOptionalPpm(output, value.warIntensityPpm());
    output.writeInt(value.expiresAfterDays());
  }

  private static PublicMarketSignalV1 readSignal(ParticipantCanonicalBinaryV1.Reader input) {
    return PublicMarketSignalV1.create(
        input.readInt(),
        input.readInt(),
        PublicMarketSignalKindV1.valueOf(input.readUTF()),
        input.readUTF(),
        input.readLong(),
        input.readUTF(),
        input.readUTF(),
        readOptionalString(input),
        RatePpm.ofPpm(input.readLong()),
        RateBps.ofMinorUnits(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        RatePpm.ofUnitInterval(input.readLong()),
        readOptionalPpm(input),
        readOptionalPpm(input),
        readOptionalPpm(input),
        readOptionalPpm(input),
        readOptionalBps(input),
        readOptionalPpm(input),
        input.readInt());
  }

  private static void writeOptionalString(
      ParticipantCanonicalBinaryV1.Writer output, Optional<String> value) {
    output.writeBoolean(value.isPresent());
    if (value.isPresent()) {
      output.writeUTF(value.get());
    }
  }

  private static Optional<String> readOptionalString(ParticipantCanonicalBinaryV1.Reader input) {
    return input.readBoolean() ? Optional.of(input.readUTF()) : Optional.<String>empty();
  }

  private static void writeOptionalPpm(
      ParticipantCanonicalBinaryV1.Writer output, Optional<RatePpm> value) {
    output.writeBoolean(value.isPresent());
    if (value.isPresent()) {
      output.writeLong(value.get().ppm());
    }
  }

  private static Optional<RatePpm> readOptionalPpm(ParticipantCanonicalBinaryV1.Reader input) {
    return input.readBoolean()
        ? Optional.of(RatePpm.ofUnitInterval(input.readLong()))
        : Optional.<RatePpm>empty();
  }

  private static void writeOptionalBps(
      ParticipantCanonicalBinaryV1.Writer output, Optional<RateBps> value) {
    output.writeBoolean(value.isPresent());
    if (value.isPresent()) {
      output.writeLong(value.get().minorUnits());
    }
  }

  private static Optional<RateBps> readOptionalBps(ParticipantCanonicalBinaryV1.Reader input) {
    return input.readBoolean()
        ? Optional.of(RateBps.ofMinorUnits(input.readLong()))
        : Optional.<RateBps>empty();
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    java.util.Arrays.fill(characters, value);
    return new String(characters);
  }
}
