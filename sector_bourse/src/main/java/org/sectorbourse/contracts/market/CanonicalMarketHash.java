// 七个核心市场对象（品种规格、基础快照、开盘/流动性输入、冲击状态、流动性快照与日状态）的规范哈希编码器。
// 每个对象使用独立的域分隔字符串，经 CanonicalWriter 按固定字段顺序写入后做 SHA-256。
// 无状态工具类，MessageDigest 通过 ThreadLocal 复用以保证线程安全。
// 输出为小写十六进制哈希字符串，字段顺序变更会破坏哈希兼容性。

package org.sectorbourse.contracts.market;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.CanonicalByteArrayOutputStream;

/** 七个核心市场对象的规范 {@code SXB_MARKET_HASH_V1} 编码器。 */
final class CanonicalMarketHash {
  private static final char[] LOWER_HEX = "0123456789abcdef".toCharArray();
  private static final String INSTRUMENT_SPEC_DOMAIN = "INSTRUMENT_SPEC_V1";
  private static final String MARKET_BASE_SNAPSHOT_DOMAIN = "MARKET_BASE_SNAPSHOT_V1";
  private static final String PARTICIPANT_OPEN_INPUT_DOMAIN = "PARTICIPANT_OPEN_INPUT_V1";
  private static final String PARTICIPANT_LIQUIDITY_INPUT_DOMAIN = "PARTICIPANT_LIQUIDITY_INPUT_V1";
  private static final String IMPACT_STATE_DOMAIN = "IMPACT_STATE_V1";
  private static final String LIQUIDITY_SNAPSHOT_DOMAIN = "LIQUIDITY_SNAPSHOT_V1";
  private static final String LIQUIDITY_DAY_STATE_DOMAIN = "LIQUIDITY_DAY_STATE_V1";
  private static final ThreadLocal<MessageDigest> SHA_256 =
      new ThreadLocal<MessageDigest>() {
        @Override
        protected MessageDigest initialValue() {
          return newSha256();
        }
      };

  /** 创建一个无状态编码器。 */
  private CanonicalMarketHash() {}

  static String instrumentSpec(InstrumentSpec value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(INSTRUMENT_SPEC_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("instrumentId", value.instrumentId());
    writer.enumeration("kind", value.kind());
    writer.text("code", value.code());
    writer.signedLong("lotSizeUnits", value.lotSizeUnits().units());
    writer.signedLong("tickSize", value.tickSize().raw());
    writer.optionalLong("expiryDay", value.expiryDay());
    writer.enumeration("settlementMode", value.settlementMode());
    writer.text("marginPolicyId", value.marginPolicyId());
    writer.text("liquidityPolicyId", value.liquidityPolicyId());
    writer.text("displayNameKey", value.displayNameKey());
    writer.enumeration("status", value.status());
    writer.optionalText("terminationPolicyId", value.terminationPolicyId());
    return writer.finish();
  }

  static String marketBaseSnapshot(MarketBaseSnapshot value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(MARKET_BASE_SNAPSHOT_DOMAIN);
    writer.text("instrumentId", value.instrumentId());
    writer.hashRef("instrumentSpecHash", value.instrumentSpecHash());
    writer.signedLong("dayId", value.dayId());
    writer.signedLong("tick", value.tick());
    writer.text("generationId", value.generationId());
    writer.signedLong("cleanMark", value.cleanMark().raw());
    writer.enumeration("volatilityState", value.volatilityState());
    writer.textList("eventTags", value.eventTags());
    writer.enumeration("instrumentAvailability", value.instrumentAvailability());
    writer.hashRef("previousMarketBaseSnapshotHash", value.previousMarketBaseSnapshotHash());
    return writer.finish();
  }

  static String participantOpenInput(ParticipantOpenInput value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(PARTICIPANT_OPEN_INPUT_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.text("inputId", value.inputId());
    writer.text("instrumentId", value.instrumentId());
    writer.hashRef("instrumentSpecHash", value.instrumentSpecHash());
    writer.signedLong("dayId", value.dayId());
    writer.text("generationId", value.generationId());
    writer.signedLong("seed", value.seed());
    writer.hashRef("configHash", value.configHash());
    writer.signedLong("participantPolicyVersion", value.participantPolicyVersion());
    writer.signedLong("instrumentStateVersion", value.instrumentStateVersion());
    writer.hashRef("participantStateHash", value.participantStateHash());
    writer.optionalHashRef("previousDaySummaryHash", value.previousDaySummaryHash());
    writer.hashRef("marketOpenBaseSnapshotHash", value.marketOpenBaseSnapshotHash());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.signedLong("retailActivityDeltaPpm", value.retailActivityDeltaPpm().ppm());
    writer.signedLong("institutionActivityDeltaPpm", value.institutionActivityDeltaPpm().ppm());
    writer.signedLong("factionActivityDeltaPpm", value.factionActivityDeltaPpm().ppm());
    writer.signedLong("retailParticipationPpm", value.retailParticipationPpm().ppm());
    writer.signedLong("institutionParticipationPpm", value.institutionParticipationPpm().ppm());
    writer.signedLong("factionParticipationPpm", value.factionParticipationPpm().ppm());
    writer.signedLong("externalFlowPressureBps", value.externalFlowPressureBps().minorUnits());
    writer.signedLong("attentionPpm", value.attentionPpm().ppm());
    writer.signedLong("liquidityStressPpm", value.liquidityStressPpm().ppm());
    writer.signedLong("borrowSupplyHintUnits", value.borrowSupplyHintUnits().units());
    writer.enumeration("dataQuality", value.dataQuality());
    return writer.finish();
  }

  static String participantLiquidityInput(ParticipantLiquidityInput value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(PARTICIPANT_LIQUIDITY_INPUT_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.text("inputId", value.inputId());
    writer.text("openInputId", value.openInputId());
    writer.hashRef("openInputHash", value.openInputHash());
    writer.text("instrumentId", value.instrumentId());
    writer.signedLong("dayId", value.dayId());
    writer.signedLong("tick", value.tick());
    writer.text("generationId", value.generationId());
    writer.signedLong("seed", value.seed());
    writer.hashRef("configHash", value.configHash());
    writer.signedLong("participantPolicyVersion", value.participantPolicyVersion());
    writer.signedLong("instrumentStateVersion", value.instrumentStateVersion());
    writer.hashRef("participantStateHash", value.participantStateHash());
    writer.hashRef("marketBaseSnapshotHash", value.marketBaseSnapshotHash());
    writer.hashRef("previousLiquiditySnapshotHash", value.previousLiquiditySnapshotHash());
    writer.hashRef("taskSetHash", value.taskSetHash());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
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
    writer.enumeration("dataQuality", value.dataQuality());
    return writer.finish();
  }

  static String impactState(ImpactState value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(IMPACT_STATE_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("instrumentId", value.instrumentId());
    writer.signedLong("permanentImpact", value.permanentImpact().minorUnits());
    writer.signedLong("permanentImpactCapBps", value.permanentImpactCapBps().minorUnits());
    writer.signedLong("inventoryPressureBps", value.inventoryPressureBps().minorUnits());
    writer.signedLong("inventoryPressureCapBps", value.inventoryPressureCapBps().minorUnits());
    writer.optionalHashRef("lastPressureInputHash", value.lastPressureInputHash());
    writer.optionalText("lastPressureFillId", value.lastPressureFillId());
    writer.signedLong("lastDecayTick", value.lastDecayTick());
    writer.signedLong("lastFillSeq", value.lastFillSeq());
    writer.text("mathAlgorithmVersion", value.mathAlgorithmVersion());
    writer.signedLong("stateVersion", value.stateVersion());
    return writer.finish();
  }

  static String liquiditySnapshot(LiquiditySnapshot value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(LIQUIDITY_SNAPSHOT_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("instrumentId", value.instrumentId());
    writer.signedLong("tick", value.tick());
    writer.signedLong("dayId", value.dayId());
    writer.text("generationId", value.generationId());
    writer.signedLong("cleanMark", value.cleanMark().raw());
    writer.signedLong("bid", value.bid().raw());
    writer.signedLong("ask", value.ask().raw());
    writer.signedLong("spreadBps", value.spreadBps().minorUnits());
    writer.signedLong("effectiveSpreadBps", value.effectiveSpreadBps().minorUnits());
    writer.signedLong("lotSizeUnits", value.lotSizeUnits().units());
    writer.signedLong("baseVolumeAtOpen", value.baseVolumeAtOpen().units());
    writer.signedLong("tickBudget", value.tickBudget().units());
    writer.signedLong("dailyPlayerBudget", value.dailyPlayerBudget().units());
    writer.signedLong("dailyPlayerConsumed", value.dailyPlayerConsumed().units());
    writer.signedLong("permanentImpact", value.permanentImpact().minorUnits());
    writer.signedLong("temporaryImpactCapBps", value.temporaryImpactCapBps().minorUnits());
    writer.signedLong("permanentImpactCapBps", value.permanentImpactCapBps().minorUnits());
    writer.signedLong("inventoryPressureBps", value.inventoryPressureBps().minorUnits());
    writer.signedLong("inventoryPressureCapBps", value.inventoryPressureCapBps().minorUnits());
    writer.signedLong("impactStateVersion", value.impactStateVersion());
    writer.hashRef("impactStateHash", value.impactStateHash());
    writer.signedLong("liquidityPolicyVersion", value.liquidityPolicyVersion());
    writer.hashRef("liquidityPolicyHash", value.liquidityPolicyHash());
    writer.hashRef("marketBaseSnapshotHash", value.marketBaseSnapshotHash());
    writer.text("participantOpenInputId", value.participantOpenInputId());
    writer.hashRef("participantOpenInputHash", value.participantOpenInputHash());
    writer.text("participantLiquidityInputId", value.participantLiquidityInputId());
    writer.hashRef("participantLiquidityInputHash", value.participantLiquidityInputHash());
    writer.signedLong("stateVersion", value.stateVersion());
    return writer.finish();
  }

  static String liquidityDayState(LiquidityDayState value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(LIQUIDITY_DAY_STATE_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("instrumentId", value.instrumentId());
    writer.signedLong("dayId", value.dayId());
    writer.text("generationId", value.generationId());
    writer.signedLong("liquidityPolicyVersion", value.liquidityPolicyVersion());
    writer.hashRef("liquidityPolicyHash", value.liquidityPolicyHash());
    writer.text("participantOpenInputId", value.participantOpenInputId());
    writer.hashRef("participantOpenInputHash", value.participantOpenInputHash());
    writer.signedLong("baseVolumeAtOpen", value.baseVolumeAtOpen().units());
    writer.unsignedInt("ticksPerDay", value.ticksPerDay());
    writer.signedLong("tickAllocationPolicyVersion", value.tickAllocationPolicyVersion());
    writer.hashRef("tickAllocationPolicyHash", value.tickAllocationPolicyHash());
    writer.quantityList("tickCumulativeBudget", value.rawTickCumulativeBudget());
    writer.quantityList("tickBudget", value.rawTickBudget());
    writer.hashRef("tickAllocationCurveHash", value.tickAllocationCurveHash());
    writer.signedLong(
        "effectivePlayerParticipationPpm", value.effectivePlayerParticipationPpm().ppm());
    writer.signedLong("dailyPlayerBudget", value.dailyPlayerBudget().units());
    writer.signedLong("dailyPlayerConsumed", value.dailyPlayerConsumed().units());
    writer.quantityList("tickConsumed", value.rawTickConsumed());
    writer.signedLong("tickCursor", value.tickCursor());
    writer.signedLong("lastCommittedFillSeq", value.lastCommittedFillSeq());
    writer.signedLong("stateVersion", value.stateVersion());
    return writer.finish();
  }

  static byte[] encodeText(String value) {
    CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream();
    writeText(output, value);
    return output.toByteArray();
  }

  static byte[] encodeUnsignedInt(int value) {
    CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream();
    writeUnsignedInt(output, value, "value");
    return output.toByteArray();
  }

  static byte[] encodeSignedLong(long value) {
    CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream();
    writeSignedLong(output, value);
    return output.toByteArray();
  }

  static byte[] encodeOptionalLong(OptionalLong value) {
    CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream();
    writeOptionalLong(output, value, "value");
    return output.toByteArray();
  }

  static byte[] encodeOptionalText(Optional<String> value) {
    CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream();
    writeOptionalText(output, value, "value");
    return output.toByteArray();
  }

  static byte[] encodeOptionalHashReference(Optional<String> value) {
    CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream();
    writeOptionalHashReference(output, value, "value");
    return output.toByteArray();
  }

  static byte[] encodeHashReference(String value) {
    CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream();
    writeHashReference(output, value, "value");
    return output.toByteArray();
  }

  static byte[] encodeEnumeration(Enum<?> value) {
    return encodeText(Objects.requireNonNull(value, "value").name());
  }

  static byte[] encodeQuantityList(List<Quantity> values) {
    CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream();
    writeQuantityList(output, values, "value");
    return output.toByteArray();
  }

  static String sha256Hex(byte[] value) {
    Objects.requireNonNull(value, "value");
    MessageDigest digest = SHA_256.get();
    digest.reset();
    return lowerHex(digest.digest(value));
  }

  private static MessageDigest newSha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static String lowerHex(byte[] value) {
    char[] digits = new char[value.length * 2];
    int output = 0;
    for (int index = 0; index < value.length; index++) {
      int unsigned = value[index] & 0xff;
      digits[output++] = LOWER_HEX[unsigned >>> 4];
      digits[output++] = LOWER_HEX[unsigned & 0x0f];
    }
    return String.valueOf(digits);
  }

  private static void writeText(CanonicalByteArrayOutputStream output, String value) {
    String checked = requireEncodableText(value);
    byte[] utf8 = checked.getBytes(StandardCharsets.UTF_8);
    writeUnsignedInt(output, utf8.length, "UTF-8 byte length");
    output.write(utf8, 0, utf8.length);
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

  private static void writeOptionalLong(
      CanonicalByteArrayOutputStream output, OptionalLong value, String label) {
    Objects.requireNonNull(value, label);
    if (!value.isPresent()) {
      output.write(0);
      return;
    }
    output.write(1);
    writeSignedLong(output, value.getAsLong());
  }

  private static void writeOptionalText(
      CanonicalByteArrayOutputStream output, Optional<String> value, String label) {
    Objects.requireNonNull(value, label);
    if (!value.isPresent()) {
      output.write(0);
      return;
    }
    output.write(1);
    writeText(output, value.get());
  }

  private static void writeOptionalHashReference(
      CanonicalByteArrayOutputStream output, Optional<String> value, String label) {
    Objects.requireNonNull(value, label);
    if (!value.isPresent()) {
      output.write(0);
      return;
    }
    output.write(1);
    writeHashReference(output, value.get(), label);
  }

  private static void writeHashReference(
      CanonicalByteArrayOutputStream output, String value, String label) {
    Objects.requireNonNull(value, label);
    if (value.length() != 64) {
      throw new IllegalArgumentException(label + " must be a lower-case SHA-256 value");
    }
    for (int index = 0; index < value.length(); index += 2) {
      int high = lowerHexNibble(value.charAt(index));
      int low = lowerHexNibble(value.charAt(index + 1));
      if (high < 0 || low < 0) {
        throw new IllegalArgumentException(label + " must be a lower-case SHA-256 value");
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

  private static void writeQuantityList(
      CanonicalByteArrayOutputStream output, List<Quantity> values, String label) {
    Objects.requireNonNull(values, label);
    writeUnsignedInt(output, values.size(), label + " size");
    for (Quantity value : values) {
      writeSignedLong(output, Objects.requireNonNull(value, label + " element").units());
    }
  }

  private static void writeTextList(
      CanonicalByteArrayOutputStream output, List<String> values, String label) {
    Objects.requireNonNull(values, label);
    writeUnsignedInt(output, values.size(), label + " size");
    for (String value : values) {
      writeText(output, Objects.requireNonNull(value, label + " element"));
    }
  }

  private static String requireEncodableText(String value) {
    Objects.requireNonNull(value, "text");
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (Character.isHighSurrogate(character)) {
        if (index + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(index + 1))) {
          throw new IllegalArgumentException("text contains an unpaired UTF-16 surrogate");
        }
        index++;
      } else if (Character.isLowSurrogate(character)) {
        throw new IllegalArgumentException("text contains an unpaired UTF-16 surrogate");
      } else if (Character.isISOControl(character)) {
        throw new IllegalArgumentException("text must not contain control characters");
      }
    }
    return value;
  }

  private static final class CanonicalWriter {
    private final CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream(1024);

    private CanonicalWriter(String domain) {
      writeText(output, domain);
    }

    private void unsignedInt(String tag, int value) {
      writeText(output, tag);
      writeUnsignedInt(output, value, tag);
    }

    private void signedLong(String tag, long value) {
      writeText(output, tag);
      writeSignedLong(output, value);
    }

    private void text(String tag, String value) {
      writeText(output, tag);
      writeText(output, value);
    }

    private void enumeration(String tag, Enum<?> value) {
      text(tag, Objects.requireNonNull(value, tag).name());
    }

    private void optionalLong(String tag, OptionalLong value) {
      writeText(output, tag);
      writeOptionalLong(output, value, tag);
    }

    private void optionalText(String tag, Optional<String> value) {
      writeText(output, tag);
      writeOptionalText(output, value, tag);
    }

    private void optionalHashRef(String tag, Optional<String> value) {
      writeText(output, tag);
      writeOptionalHashReference(output, value, tag);
    }

    private void hashRef(String tag, String value) {
      writeText(output, tag);
      writeHashReference(output, value, tag);
    }

    private void textList(String tag, List<String> values) {
      writeText(output, tag);
      writeTextList(output, values, tag);
    }

    private void quantityList(String tag, List<Quantity> values) {
      writeText(output, tag);
      writeQuantityList(output, values, tag);
    }

    private String finish() {
      String hash = sha256Hex(output.toByteArray());
      return MarketSnapshotHashes.requireComputedHash(hash, "canonical market hash");
    }
  }
}
