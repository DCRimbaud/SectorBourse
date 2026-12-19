// tick 分配对象的规范整数编码与确定性 CDF 计算，包内私有工具类。
// 以域分隔前缀分别编码策略、曲线与逐 tick 权重，输出小写 SHA-256 哈希。
// normalizedCumulativeWeights 用种子哈希加 tickShareFactor 倾斜生成权重，末 tick 强制为最大 ppm 并校验单调不减。
// cumulativeBudgets 按 ppm 下取整折算累计预算，adjacentBudgets 还原逐 tick 差值；溢出一律抛异常。
// MessageDigest 经 ThreadLocal 复用，编码写入大端序并要求非负整数。

package org.sectorbourse.contracts.market.allocation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.CanonicalByteArrayOutputStream;
import org.sectorbourse.contracts.market.FixedPointMath;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RatePpm;

/** tick 分配对象的规范整数编码与确定性 CDF。 */
final class CanonicalTickAllocationHash {
  private static final String POLICY_DOMAIN = "TICK_ALLOCATION_POLICY_V1";
  private static final String CURVE_DOMAIN = "TICK_ALLOCATION_CURVE_V1";
  private static final String WEIGHT_DOMAIN = "TICK_ALLOCATION_WEIGHT_V1";
  private static final long WEIGHT_MODULUS = 1000000L;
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
  private CanonicalTickAllocationHash() {}

  static String policy(TickAllocationPolicyV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(POLICY_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("instrumentId", value.instrumentId());
    writer.signedLong("dayId", value.dayId());
    writer.text("generationId", value.generationId());
    writer.unsignedInt("ticksPerDay", value.ticksPerDay());
    writer.signedLong("tickAllocationPolicyVersion", value.tickAllocationPolicyVersion());
    writer.text("cdfAlgorithmVersion", value.cdfAlgorithmVersion());
    writer.signedLong("seed", value.seed());
    writer.signedLong("tickShareFactorPpm", value.tickShareFactor().ppm());
    return writer.finish();
  }

  static String curve(TickAllocationCurveV1 value) {
    Objects.requireNonNull(value, "value");
    CanonicalWriter writer = new CanonicalWriter(CURVE_DOMAIN);
    writer.unsignedInt("schemaVersion", value.schemaVersion());
    writer.unsignedInt("canonicalEncodingVersion", value.canonicalEncodingVersion());
    writer.text("instrumentId", value.instrumentId());
    writer.signedLong("dayId", value.dayId());
    writer.text("generationId", value.generationId());
    writer.unsignedInt("ticksPerDay", value.ticksPerDay());
    writer.signedLong("tickAllocationPolicyVersion", value.tickAllocationPolicyVersion());
    writer.hashRef("tickAllocationPolicyHash", value.tickAllocationPolicyHash());
    writer.quantityList("tickCumulativeBudget", value.rawTickCumulativeBudget());
    writer.quantityList("tickBudget", value.rawTickBudget());
    return writer.finish();
  }

  static List<RatePpm> normalizedCumulativeWeights(TickAllocationPolicyV1 policy) {
    Objects.requireNonNull(policy, "policy");
    if (!TickAllocationPolicyV1.SUPPORTED_CDF_ALGORITHM_VERSION.equals(
        policy.cdfAlgorithmVersion())) {
      throw new IllegalArgumentException("unsupported cdfAlgorithmVersion");
    }
    int tickCount = policy.ticksPerDay();
    long[] weights = new long[tickCount];
    long weightTotal = 0L;
    for (int tick = 0; tick < tickCount; tick++) {
      weights[tick] = deterministicWeight(policy, tick);
      weightTotal = FixedPointMath.checkedAdd(weightTotal, weights[tick]);
    }
    List<RatePpm> cumulative = new ArrayList<RatePpm>(tickCount);
    long runningWeight = 0L;
    long previous = 0L;
    for (int tick = 0; tick < tickCount; tick++) {
      runningWeight = FixedPointMath.checkedAdd(runningWeight, weights[tick]);
      long normalized =
          tick == tickCount - 1
              ? RatePpm.UNIT_INTERVAL_MAX_PPM
              : FixedPointMath.mulDivFloor(
                  runningWeight, RatePpm.UNIT_INTERVAL_MAX_PPM, weightTotal);
      if (normalized < previous || normalized > RatePpm.UNIT_INTERVAL_MAX_PPM) {
        throw new IllegalStateException("deterministic CDF normalization is out of order");
      }
      cumulative.add(RatePpm.ofUnitInterval(normalized));
      previous = normalized;
    }
    return Collections.unmodifiableList(cumulative);
  }

  static List<Quantity> cumulativeBudgets(
      TickAllocationPolicyV1 policy, Quantity dailyPlayerBudget) {
    Objects.requireNonNull(dailyPlayerBudget, "dailyPlayerBudget");
    List<RatePpm> normalized = normalizedCumulativeWeights(policy);
    List<Quantity> cumulative = new ArrayList<Quantity>(normalized.size());
    for (int tick = 0; tick < normalized.size(); tick++) {
      long units =
          tick == normalized.size() - 1
              ? dailyPlayerBudget.units()
              : FixedPointMath.mulDivFloor(
                  dailyPlayerBudget.units(), normalized.get(tick).ppm(), WEIGHT_MODULUS);
      cumulative.add(Quantity.ofUnits(units));
    }
    return Collections.unmodifiableList(cumulative);
  }

  static List<Quantity> adjacentBudgets(List<Quantity> cumulative) {
    Objects.requireNonNull(cumulative, "cumulative");
    List<Quantity> budgets = new ArrayList<Quantity>(cumulative.size());
    long previous = 0L;
    for (Quantity value : cumulative) {
      long current = Objects.requireNonNull(value, "cumulative element").units();
      budgets.add(Quantity.ofUnits(FixedPointMath.checkedSubtract(current, previous)));
      previous = current;
    }
    return Collections.unmodifiableList(budgets);
  }

  static String sha256Hex(byte[] bytes) {
    MessageDigest digest = SHA_256.get();
    digest.reset();
    return lowerHex(digest.digest(bytes));
  }

  private static long deterministicWeight(TickAllocationPolicyV1 policy, int tick) {
    CanonicalWriter writer = new CanonicalWriter(WEIGHT_DOMAIN);
    writer.hashRef("tickAllocationPolicyHash", policy.policyHash());
    writer.unsignedInt("tick", tick);
    byte[] digest = writer.finishBytes();
    long raw = 0L;
    for (int index = 0; index < 7; index++) {
      raw = (raw << 8) | (digest[index] & 0xffL);
    }
    long baseWeight = (raw % (WEIGHT_MODULUS - 1L)) + 1L;
    int span = Math.max(1, policy.ticksPerDay() - 1);
    long distance = span - tick;
    long tilt =
        WEIGHT_MODULUS
            + FixedPointMath.mulDivFloor(policy.tickShareFactor().ppm(), distance, (long) span);
    return Math.max(1L, FixedPointMath.mulDivFloor(baseWeight, tilt, WEIGHT_MODULUS));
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

    private void quantityList(String tag, List<Quantity> values) {
      writeText(output, tag);
      writeUnsignedInt(output, values.size(), tag + " size");
      for (Quantity value : values) {
        writeSignedLong(output, Objects.requireNonNull(value, tag + " element").units());
      }
    }

    private String finish() {
      return TickAllocationContractText.requireHashRef(
          sha256Hex(finishBytes()), "canonical tick-allocation hash");
    }

    private byte[] finishBytes() {
      return output.toByteArray();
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
    String checked = TickAllocationContractText.requireHashRef(value, "hash reference");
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
