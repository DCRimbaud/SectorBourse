// 将聚合参与者契约的各记录编码为带域分隔前缀的规范字节流并计算小写 SHA-256 哈希。
// 不变量：编码字段顺序与标签固定，任何字段或顺序变更都会改变哈希值，构成编码版本升级。
// 域分隔符（状态、策略、事件、覆盖、观测、日条目、日请求）防止跨记录类型的哈希碰撞。
// 失败语义：SHA-256 不可用时抛出 IllegalStateException；输入记录必须已通过各自构造校验。
// 线程模型：MessageDigest 通过 ThreadLocal 复用，编码器本身无共享可变状态。

package org.sectorbourse.contracts.participant;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.CanonicalByteArrayOutputStream;
import org.sectorbourse.contracts.market.ParticipantOpenInput;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;

/** 聚合参与者契约的规范 {@code SXB_PARTICIPANT_HASH_V1} 编码器。 */
final class CanonicalParticipantHash {
  private static final char[] LOWER_HEX = "0123456789abcdef".toCharArray();
  private static final String STATE_DOMAIN = "PARTICIPANT_FLOW_STATE_V1";
  private static final String POLICY_DOMAIN = "PARTICIPANT_FLOW_POLICY_V1";
  private static final String EVENT_DOMAIN = "PARTICIPANT_EVENT_INPUT_V1";
  private static final String COVERAGE_DOMAIN = "PARTICIPANT_COVERAGE_V1";
  private static final String OBSERVATION_DOMAIN = "PARTICIPANT_TICK_OBSERVATION_V1";
  private static final String DAY_ENTRY_DOMAIN = "PARTICIPANT_DAY_ACCUMULATION_ENTRY_V1";
  private static final String DAY_REQUEST_DOMAIN = "PARTICIPANT_DAY_ACCUMULATION_REQUEST_V1";
  private static final String PUBLIC_SIGNAL_DOMAIN = "PUBLIC_MARKET_SIGNAL_V1";
  private static final String PUBLIC_SIGNAL_BATCH_DOMAIN = "PUBLIC_MARKET_SIGNAL_BATCH_V1";
  private static final String PUBLIC_ASSIGNMENT_DOMAIN = "PUBLIC_MARKET_SIGNAL_ASSIGNMENT_V1";
  private static final String CONFLICT_POLICY_DOMAIN = "CONFLICT_ADAPTATION_POLICY_V1";
  private static final String CONFLICT_STATE_DOMAIN = "CONFLICT_ADAPTATION_STATE_V1";
  private static final ThreadLocal<MessageDigest> SHA_256 =
      new ThreadLocal<MessageDigest>() {
        @Override
        protected MessageDigest initialValue() {
          try {
            return MessageDigest.getInstance("SHA-256");
          } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
          }
        }
      };

  /** 阻止实例化。 */
  private CanonicalParticipantHash() {}

  static String state(ParticipantFlowStateV1 value) {
    CanonicalWriter writer = new CanonicalWriter(STATE_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("instrumentId", value.instrumentId());
    writer.signedLong("dayId", value.dayId());
    writer.signedLong("stateVersion", value.stateVersion());
    writer.text("participantModelVersion", value.participantModelVersion());
    writer.text("sourceGeneration", value.sourceGeneration());
    writer.signedLong("retailAttentionPpm", value.retailAttentionPpm().ppm());
    writer.signedLong("retailSentimentPpm", value.retailSentimentPpm().ppm());
    writer.signedLong("institutionValuationGapPpm", value.institutionValuationGapPpm().ppm());
    writer.signedLong("institutionTargetExposurePpm", value.institutionTargetExposurePpm().ppm());
    writer.signedLong("institutionRebalanceRatePpm", value.institutionRebalanceRatePpm().ppm());
    writer.signedLong("factionBudgetUnits", value.factionBudgetUnits().units());
    writer.signedLong("factionStrategicTargetPpm", value.factionStrategicTargetPpm().ppm());
    writer.signedLong(
        "factionStrategicPressureBps", value.factionStrategicPressureBps().minorUnits());
    writer.signedLong("externalSavingsRatePpm", value.externalSavingsRatePpm().ppm());
    writer.signedLong("externalWithdrawalRatePpm", value.externalWithdrawalRatePpm().ppm());
    writer.hashRef("lastPolicyHash", value.lastPolicyHash());
    return writer.finish();
  }

  static String policy(ParticipantFlowPolicyV1 value) {
    CanonicalWriter writer = new CanonicalWriter(POLICY_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.signedLong("participantPolicyVersion", value.participantPolicyVersion());
    writer.text("modelVersion", value.modelVersion());
    writer.signedLong("retailSentimentWeightPpm", value.retailSentimentWeightPpm().ppm());
    writer.signedLong("institutionRebalanceWeightPpm", value.institutionRebalanceWeightPpm().ppm());
    writer.signedLong("factionActivationWeightPpm", value.factionActivationWeightPpm().ppm());
    writer.signedLong("retailPressureWeightBps", value.retailPressureWeightBps().minorUnits());
    writer.signedLong(
        "institutionPressureWeightBps", value.institutionPressureWeightBps().minorUnits());
    writer.signedLong("factionPressureWeightBps", value.factionPressureWeightBps().minorUnits());
    writer.signedLong("pressureCapBps", value.pressureCapBps().minorUnits());
    writer.signedLong("baseLiquidityStressPpm", value.baseLiquidityStressPpm().ppm());
    writer.signedLong("retailStressWeightPpm", value.retailStressWeightPpm().ppm());
    writer.signedLong("institutionStressWeightPpm", value.institutionStressWeightPpm().ppm());
    writer.signedLong("factionStressWeightPpm", value.factionStressWeightPpm().ppm());
    writer.signedLong("stressCapPpm", value.stressCapPpm().ppm());
    writer.signedLong(
        "institutionRebalanceRateCapPpm", value.institutionRebalanceRateCapPpm().ppm());
    writer.signedLong("factionBudgetCapUnits", value.factionBudgetCapUnits().units());
    writer.signedLong("externalFlowInfluencePpm", value.externalFlowInfluencePpm().ppm());
    return writer.finish();
  }

  static String event(ParticipantEventInputV1 value) {
    CanonicalWriter writer = new CanonicalWriter(EVENT_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("eventId", value.eventId());
    writer.text("instrumentId", value.instrumentId());
    writer.signedLong("dayId", value.dayId());
    writer.signedLong("tick", value.tick());
    writer.signedLong("attentionDeltaPpm", value.attentionDeltaPpm().ppm());
    writer.signedLong("pressureDeltaBps", value.pressureDeltaBps().minorUnits());
    writer.signedLong("factionActivationPpm", value.factionActivationPpm().ppm());
    writer.signedLong("liquidityReductionPpm", value.liquidityReductionPpm().ppm());
    return writer.finish();
  }

  static String coverage(ParticipantCoverageV1 value) {
    CanonicalWriter writer = new CanonicalWriter(COVERAGE_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("coverageId", value.coverageId());
    writer.text("instrumentId", value.instrumentId());
    writer.signedLong("dayId", value.dayId());
    writer.signedLong("tick", value.tick());
    writer.text("generationId", value.generationId());
    writer.unsignedInt("coveredClassCount", value.rawCoveredClasses().size());
    for (ParticipantClassV1 participantClass : value.rawCoveredClasses()) {
      writer.text("coveredClass", participantClass.name());
    }
    writer.unsignedInt("eventInputCount", value.eventInputCount());
    writer.text("dataQuality", value.dataQuality().name());
    return writer.finish();
  }

  static String observation(ParticipantTickObservationV1 value) {
    CanonicalWriter writer = new CanonicalWriter(OBSERVATION_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("instrumentId", value.instrumentId());
    writer.signedLong("dayId", value.dayId());
    writer.signedLong("tick", value.tick());
    writer.text("generationId", value.generationId());
    writer.signedLong("retailFlowPpm", value.retailFlowPpm().ppm());
    writer.signedLong("institutionFlowPpm", value.institutionFlowPpm().ppm());
    writer.signedLong("factionFlowPpm", value.factionFlowPpm().ppm());
    writer.signedLong("retailParticipationPpm", value.retailParticipationPpm().ppm());
    writer.signedLong("institutionParticipationPpm", value.institutionParticipationPpm().ppm());
    writer.signedLong("factionParticipationPpm", value.factionParticipationPpm().ppm());
    writer.signedLong("borrowSupplyHintUnits", value.borrowSupplyHintUnits().units());
    writer.signedLong("flowPressureBps", value.flowPressureBps().minorUnits());
    writer.signedLong("attentionPpm", value.attentionPpm().ppm());
    writer.signedLong("liquidityStressPpm", value.liquidityStressPpm().ppm());
    writer.text("dataQuality", value.dataQuality().name());
    writer.hashRef("coverageHash", value.coverageHash());
    return writer.finish();
  }

  static String dayEntry(ParticipantDayAccumulationEntryV1 value) {
    CanonicalWriter writer = new CanonicalWriter(DAY_ENTRY_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.hashRef("observationHash", value.observation().observationHash());
    writer.optionalHashRef("eventInputHash", value.eventInput());
    return writer.finish();
  }

  static String dayRequest(ParticipantDayAccumulationRequestV1 value) {
    CanonicalWriter writer = new CanonicalWriter(DAY_REQUEST_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.hashRef("openingStateHash", value.openingState().stateHash());
    writer.hashRef("participantPolicyHash", value.policy().policyHash());
    writer.unsignedInt("entryCount", value.rawEntries().size());
    for (ParticipantDayAccumulationEntryV1 entry : value.rawEntries()) {
      writer.hashRef("entryHash", entry.entryHash());
    }
    return writer.finish();
  }

  static String publicSignal(PublicMarketSignalV1 value) {
    CanonicalWriter writer = new CanonicalWriter(PUBLIC_SIGNAL_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("kind", value.kind().name());
    writer.text("sourceId", value.sourceId());
    writer.signedLong("sourceDay", value.sourceDay());
    writer.text("marketId", value.marketId());
    writer.text("factionId", value.factionId());
    writer.optionalText("relatedCommodityId", value.relatedCommodityId());
    writer.signedLong("attentionDeltaPpm", value.attentionDeltaPpm().ppm());
    writer.signedLong("pressureDeltaBps", value.pressureDeltaBps().minorUnits());
    writer.signedLong("factionActivationPpm", value.factionActivationPpm().ppm());
    writer.signedLong("liquidityReductionPpm", value.liquidityReductionPpm().ppm());
    // 规范字段名保持不变以兼容旧哈希；实际语义是来源贡献权重。
    writer.signedLong("confidencePpm", value.sourceWeightPpm().ppm());
    writer.optionalPpm("capacityLossPpm", value.capacityLossPpm());
    writer.optionalPpm("outputLossPpm", value.outputLossPpm());
    writer.optionalPpm("routeDisruptionPpm", value.routeDisruptionPpm());
    writer.optionalPpm("marketAccessLossPpm", value.marketAccessLossPpm());
    writer.optionalBps("expectedDamageBps", value.expectedDamageBps());
    writer.optionalPpm("warIntensityPpm", value.warIntensityPpm());
    writer.unsignedInt("expiresAfterDays", value.expiresAfterDays());
    return writer.finish();
  }

  static String publicSignalBatch(PublicMarketSignalBatchV1 value) {
    CanonicalWriter writer = new CanonicalWriter(PUBLIC_SIGNAL_BATCH_DOMAIN);
    writer.text("instrumentId", value.instrumentId());
    writer.unsignedInt("signalCount", value.signals().size());
    for (PublicMarketSignalV1 signal : value.signals()) {
      writer.hashRef("sourceHash", signal.sourceHash());
    }
    return writer.finish();
  }

  static String publicAssignment(String batchHash, String instrumentId, long dayId, long tick) {
    CanonicalWriter writer = new CanonicalWriter(PUBLIC_ASSIGNMENT_DOMAIN);
    writer.hashRef("batchHash", batchHash);
    writer.text("instrumentId", instrumentId);
    writer.signedLong("dayId", dayId);
    writer.signedLong("tick", tick);
    return writer.finish();
  }

  static String conflictPolicy(ConflictAdaptationPolicyV1 value) {
    CanonicalWriter writer = new CanonicalWriter(CONFLICT_POLICY_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.signedLong("policyVersion", value.policyVersion());
    writer.text("modelVersion", value.modelVersion());
    writer.signedLong("backgroundRiskWeightBps", value.backgroundRiskWeightBps().minorUnits());
    writer.signedLong("materialDamageWeightBps", value.materialDamageWeightBps().minorUnits());
    writer.signedLong("adaptationGainPpm", value.adaptationGainPpm().ppm());
    writer.signedLong("adaptationDecayPpm", value.adaptationDecayPpm().ppm());
    writer.signedLong("fatigueGainPpm", value.fatigueGainPpm().ppm());
    writer.signedLong("fatigueDecayPpm", value.fatigueDecayPpm().ppm());
    writer.signedLong("maximumExpectedWarRiskBps", value.maximumExpectedWarRiskBps().minorUnits());
    writer.unsignedInt("maximumAppliedDamageSources", value.maximumAppliedDamageSources());
    return writer.finish();
  }

  static String conflictState(ConflictAdaptationStateV1 value) {
    CanonicalWriter writer = new CanonicalWriter(CONFLICT_STATE_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("instrumentId", value.instrumentId());
    writer.signedLong("dayId", value.dayId());
    writer.signedLong("stateVersion", value.stateVersion());
    writer.hashRef("policyHash", value.policyHash());
    writer.signedLong("warIntensityPpm", value.warIntensityPpm().ppm());
    writer.signedLong("expectedWarRiskBps", value.expectedWarRiskBps().minorUnits());
    writer.signedLong("warAdaptationPpm", value.warAdaptationPpm().ppm());
    writer.signedLong("warFatiguePpm", value.warFatiguePpm().ppm());
    writer.signedLong("materialDamageSurpriseBps", value.materialDamageSurpriseBps().minorUnits());
    writer.unsignedInt("appliedDamageSourceCount", value.appliedDamageSourceHashes().size());
    for (String sourceHash : value.appliedDamageSourceHashes()) {
      writer.hashRef("damageSourceHash", sourceHash);
    }
    return writer.finish();
  }

  static String context(
      ParticipantOpenInput open,
      ParticipantFlowStateV1 state,
      ParticipantFlowPolicyV1 policy,
      ConflictAdaptationStateV1 conflict,
      java.util.List<PublicMarketSignalV1> signals) {
    CanonicalWriter writer = new CanonicalWriter("PARTICIPANT_MARKET_CONTEXT_V1");
    writer.hashRef("openInputHash", open.inputHash());
    writer.hashRef("flowStateHash", state.stateHash());
    writer.hashRef("flowPolicyHash", policy.policyHash());
    writer.hashRef("conflictStateHash", conflict.stateHash());
    writer.unsignedInt("sourceSignalCount", signals.size());
    for (PublicMarketSignalV1 signal : signals) {
      writer.hashRef("sourceSignalHash", signal.sourceHash());
    }
    return writer.finish();
  }

  static String sha256Hex(byte[] bytes) {
    MessageDigest digest = SHA_256.get();
    digest.reset();
    return lowerHex(digest.digest(bytes));
  }

  private static String lowerHex(byte[] bytes) {
    StringBuilder result = new StringBuilder(bytes.length * 2);
    for (byte value : bytes) {
      int unsigned = value & 0xff;
      result.append(LOWER_HEX[unsigned >>> 4]);
      result.append(LOWER_HEX[unsigned & 0x0f]);
    }
    return result.toString();
  }

  private static final class CanonicalWriter {
    private final CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream(1024);

    private CanonicalWriter(String domain) {
      writeAsciiText(output, domain);
    }

    private void unsignedInt(String tag, int value) {
      writeAsciiText(output, tag);
      writeUnsignedInt(output, value, tag);
    }

    private void signedLong(String tag, long value) {
      writeAsciiText(output, tag);
      writeSignedLong(output, value);
    }

    private void text(String tag, String value) {
      writeAsciiText(output, tag);
      writeText(output, value);
    }

    private void hashRef(String tag, String value) {
      writeAsciiText(output, tag);
      writeHashReference(output, value);
    }

    private void optionalHashRef(String tag, Optional<ParticipantEventInputV1> value) {
      writeAsciiText(output, tag);
      if (!value.isPresent()) {
        output.write(0);
      } else {
        output.write(1);
        writeHashReference(output, value.get().inputHash());
      }
    }

    private void optionalText(String tag, Optional<String> value) {
      writeAsciiText(output, tag);
      if (!value.isPresent()) {
        output.write(0);
      } else {
        output.write(1);
        writeText(output, value.get());
      }
    }

    private void optionalPpm(String tag, Optional<RatePpm> value) {
      writeAsciiText(output, tag);
      if (!value.isPresent()) {
        output.write(0);
      } else {
        output.write(1);
        writeSignedLong(output, value.get().ppm());
      }
    }

    private void optionalBps(String tag, Optional<RateBps> value) {
      writeAsciiText(output, tag);
      if (!value.isPresent()) {
        output.write(0);
      } else {
        output.write(1);
        writeSignedLong(output, value.get().minorUnits());
      }
    }

    private String finish() {
      return ParticipantContractText.requireHashRef(
          sha256Hex(output.toByteArray()), "canonical participant hash");
    }
  }

  private static void writeText(CanonicalByteArrayOutputStream output, String value) {
    Objects.requireNonNull(value, "text");
    byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
    writeUnsignedInt(output, encoded.length, "UTF-8 byte length");
    output.write(encoded, 0, encoded.length);
  }

  private static void writeAsciiText(CanonicalByteArrayOutputStream output, String value) {
    Objects.requireNonNull(value, "text");
    writeUnsignedInt(output, value.length(), "UTF-8 byte length");
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character > 0x7f) {
        throw new IllegalArgumentException("canonical writer tags and domains must be ASCII");
      }
      output.write(character);
    }
  }

  private static void writeUnsignedInt(
      CanonicalByteArrayOutputStream output, int value, String label) {
    if (value < 0) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    output.write((value >>> 24) & 0xff);
    output.write((value >>> 16) & 0xff);
    output.write((value >>> 8) & 0xff);
    output.write(value & 0xff);
  }

  private static void writeSignedLong(CanonicalByteArrayOutputStream output, long value) {
    output.write((int) (value >>> 56) & 0xff);
    output.write((int) (value >>> 48) & 0xff);
    output.write((int) (value >>> 40) & 0xff);
    output.write((int) (value >>> 32) & 0xff);
    output.write((int) (value >>> 24) & 0xff);
    output.write((int) (value >>> 16) & 0xff);
    output.write((int) (value >>> 8) & 0xff);
    output.write((int) value & 0xff);
  }

  private static void writeHashReference(CanonicalByteArrayOutputStream output, String value) {
    Objects.requireNonNull(value, "hash reference");
    if (value.length() != 64) {
      throw new IllegalArgumentException("hash reference must be a lower-case SHA-256 value");
    }
    for (int index = 0; index < value.length(); index += 2) {
      int high = lowerHexNibble(value.charAt(index));
      int low = lowerHexNibble(value.charAt(index + 1));
      if (high < 0 || low < 0) {
        throw new IllegalArgumentException("hash reference must be a lower-case SHA-256 value");
      }
      output.write((high << 4) | low);
    }
  }

  private static int lowerHexNibble(char value) {
    if (value >= '0' && value <= '9') {
      return value - '0';
    }
    if (value >= 'a' && value <= 'f') {
      return value - 'a' + 10;
    }
    return -1;
  }
}
