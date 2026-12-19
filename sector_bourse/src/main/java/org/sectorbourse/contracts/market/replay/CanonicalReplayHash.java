// 无玩家回放对象的确定性规范化哈希工具，包私有，禁止实例化。
// 按域分隔字符串（如 NO_PLAYER_MARKET_DEFINITION_V1）写入标签、UTF-8 长度前缀文本、大端有符号 long、无符号 int、哈希引用及列表。
// 使用 ThreadLocal 复用 SHA-256 摘要，输出小写十六进制哈希引用并经 ReplayContractText 校验。
// 哈希引用按十六进制解码为原始字节写入，列表先写无符号长度再逐项写入，保证跨平台字节级一致。

package org.sectorbourse.contracts.market.replay;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.CanonicalByteArrayOutputStream;
import org.sectorbourse.contracts.market.Quantity;

/** 用于确定性无玩家回放对象的规范化哈希。 */
final class CanonicalReplayHash {
  private static final String DEFINITION_DOMAIN = "NO_PLAYER_MARKET_DEFINITION_V1";
  private static final String FIXTURE_DOMAIN = "NO_PLAYER_MARKET_FIXTURE_V1";
  private static final String INSTRUMENT_SUMMARY_DOMAIN =
      "NO_PLAYER_MARKET_INSTRUMENT_DAY_SUMMARY_V1";
  private static final String DAY_SUMMARY_DOMAIN = "NO_PLAYER_MARKET_DAY_SUMMARY_V1";
  private static final String RESULT_DOMAIN = "NO_PLAYER_MARKET_RESULT_V1";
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
  private CanonicalReplayHash() {}

  static String definition(NoPlayerMarketInstrumentDefinitionV1 value) {
    CanonicalWriter writer = new CanonicalWriter(DEFINITION_DOMAIN);
    writer.text("instrumentId", value.instrumentId());
    writer.text("instrumentSpecHash", value.instrumentSpecHash());
    writer.signedLong("initialCleanMark", value.initialCleanMark().raw());
    writer.signedLong("lotSizeUnits", value.lotSizeUnits().units());
    writer.signedLong("tickSize", value.tickSize().raw());
    writer.signedLong("baseDailyActivityUnits", value.baseDailyActivityUnits().units());
    writer.signedLong("playerParticipationPpm", value.playerParticipationPpm().ppm());
    writer.signedLong("baseSpreadBps", value.baseSpreadBps().minorUnits());
    return writer.finish();
  }

  static String fixture(NoPlayerMarketReplayFixtureV1 value) {
    CanonicalWriter writer = new CanonicalWriter(FIXTURE_DOMAIN);
    writer.text("fixtureId", value.fixtureId());
    writer.signedLong("seed", value.seed());
    writer.text("generationId", value.generationId());
    writer.unsignedInt("ticksPerDay", value.ticksPerDay());
    writer.unsignedInt("days", value.days());
    writer.text("configHash", value.configHash());
    writer.hashRef("participantPolicyHash", value.participantPolicy().policyHash());
    writer.signedLong("tickShareFactorPpm", value.tickShareFactor().ppm());
    writer.hashList("definitionHashes", value.definitionHashes());
    writer.hashList("eventInputHashes", value.eventInputHashes());
    return writer.finish();
  }

  static String instrumentDaySummary(NoPlayerMarketInstrumentDaySummaryV1 value) {
    CanonicalWriter writer = new CanonicalWriter(INSTRUMENT_SUMMARY_DOMAIN);
    writer.text("instrumentId", value.instrumentId());
    writer.text("instrumentKind", value.instrumentKind().name());
    writer.signedLong("openingCleanMark", value.openingCleanMark().raw());
    writer.signedLong("closingCleanMark", value.closingCleanMark().raw());
    writer.signedLong("finalBid", value.finalBid().raw());
    writer.signedLong("finalAsk", value.finalAsk().raw());
    writer.signedLong("dailyActivityVolume", value.dailyActivityVolume().units());
    writer.signedLong("frozenDailyPlayerBudget", value.frozenDailyPlayerBudget().units());
    writer.signedLong("dailyPlayerConsumed", value.dailyPlayerConsumed().units());
    writer.signedLong("fillSequence", value.fillSequence());
    writer.hashRef("closingDayStateHash", value.closingDayStateHash());
    writer.signedLong("closingTickCursor", value.closingTickCursor());
    writer.quantityList("closingTickConsumed", value.rawClosingTickConsumed());
    writer.signedLong("remainingSyntheticLiquidity", value.remainingSyntheticLiquidity().units());
    writer.hashRef("participantCoverageHash", value.participantCoverageHash());
    writer.hashRef("finalSnapshotHash", value.finalSnapshotHash());
    writer.hashRef("finalBaseSnapshotHash", value.finalBaseSnapshotHash());
    writer.hashRef("firstImpactStateHash", value.firstImpactStateHash());
    writer.hashRef("finalImpactStateHash", value.finalImpactStateHash());
    writer.hashRef("firstBasePreviousHash", value.firstBasePreviousHash());
    writer.hashRef(
        "firstParticipantPreviousLiquidityHash", value.firstParticipantPreviousLiquidityHash());
    return writer.finish();
  }

  static String daySummary(NoPlayerMarketReplayDaySummaryV1 value) {
    CanonicalWriter writer = new CanonicalWriter(DAY_SUMMARY_DOMAIN);
    writer.signedLong("dayId", value.dayId());
    writer.hashList("instrumentSummaryHashes", value.instrumentSummaryHashes());
    return writer.finish();
  }

  static String result(NoPlayerMarketReplayResultV1 value) {
    CanonicalWriter writer = new CanonicalWriter(RESULT_DOMAIN);
    writer.hashRef("fixtureHash", value.fixtureHash());
    writer.unsignedInt("instrumentCount", value.instrumentCount());
    writer.unsignedInt("totalTicks", value.totalTicks());
    writer.hashRef("participantCoverageHash", value.participantCoverageHash());
    writer.hashList("daySummaryHashes", value.daySummaryHashes());
    return writer.finish();
  }

  static String sha256Hex(byte[] bytes) {
    MessageDigest digest = SHA_256.get();
    digest.reset();
    return lowerHex(digest.digest(bytes));
  }

  private static String lowerHex(byte[] bytes) {
    char[] alphabet = "0123456789abcdef".toCharArray();
    StringBuilder result = new StringBuilder(bytes.length * 2);
    for (byte value : bytes) {
      int unsigned = value & 0xff;
      result.append(alphabet[unsigned >>> 4]);
      result.append(alphabet[unsigned & 0x0f]);
    }
    return result.toString();
  }

  private static final class CanonicalWriter {
    private final CanonicalByteArrayOutputStream output = new CanonicalByteArrayOutputStream();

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

    private void hashRef(String tag, String value) {
      writeText(output, tag);
      writeHashReference(output, value);
    }

    private void hashList(String tag, List<String> values) {
      writeText(output, tag);
      writeUnsignedInt(output, Objects.requireNonNull(values, tag).size(), tag + " size");
      for (String value : values) {
        writeHashReference(output, value);
      }
    }

    private void quantityList(String tag, List<Quantity> values) {
      writeText(output, tag);
      writeUnsignedInt(output, Objects.requireNonNull(values, tag).size(), tag + " size");
      for (Quantity value : values) {
        writeSignedLong(output, Objects.requireNonNull(value, tag + " element").units());
      }
    }

    private String finish() {
      return ReplayContractText.requireHashRef(
          sha256Hex(output.toByteArray()), "canonical replay hash");
    }
  }

  private static void writeText(CanonicalByteArrayOutputStream output, String value) {
    Objects.requireNonNull(value, "text");
    byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
    writeUnsignedInt(output, encoded.length, "UTF-8 byte length");
    output.write(encoded, 0, encoded.length);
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
    for (int shift = 56; shift >= 0; shift -= 8) {
      output.write((int) (value >>> shift) & 0xff);
    }
  }

  private static void writeHashReference(CanonicalByteArrayOutputStream output, String value) {
    String checked = ReplayContractText.requireHashRef(value, "hash reference");
    for (int index = 0; index < checked.length(); index += 2) {
      output.write((hexNibble(checked.charAt(index)) << 4) | hexNibble(checked.charAt(index + 1)));
    }
  }

  private static int hexNibble(char value) {
    if (value >= '0' && value <= '9') {
      return value - '0';
    }
    return value - 'a' + 10;
  }
}
