/*
 * 测试职责：为 Java 单元测试提供 ABI152 冻结向量传输，替代 native DLL。
 * 边界：只返回预先由旧 Java 17 行为捕获的固定向量，不计算公式或哈希。
 */
package org.sectorbourse.contracts.wallet;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp152ProjectWalletObservationRequestV1T;
import sxb.protocol.SxbOp152ProjectWalletObservationResultV1T;

/** ABI152 钱包转换与观察哈希的冻结测试传输。 */
public final class WalletObservationTestSupportV1 {
  private static final Map<Integer, ConversionVector> CONVERSIONS =
      new HashMap<Integer, ConversionVector>();
  private static final Map<String, ObservationVector> OBSERVATIONS =
      new HashMap<String, ObservationVector>();

  static {
    conversion(0, "OBSERVED", "0.0", 0L);
    conversion(Integer.MIN_VALUE, "OBSERVED", "-0.0", 0L);
    conversion(1_036_831_949, "OBSERVED", "0.1", 1_000L);
    conversion(1_067_319_925, "OBSERVED", "1.23445", 12_345L);
    conversion(1_067_319_841, "OBSERVED", "1.23444", 12_344L);
    conversion(1_150_964_267, "OBSERVED", "1234.5677", 12_345_677L);
    conversion(1, "OBSERVED", "1.4E-45", 0L);
    conversion(1_481_750_295, "OBSERVED", "9.2233718E14", 9_223_371_800_000_000_000L);
    conversion(1_481_750_297, "OUT_OF_RANGE", "9.2233731E14", null);
    conversion(2_139_095_039, "OUT_OF_RANGE", "3.4028235E38", null);
    conversion(2_143_289_344, "NON_FINITE", "NaN", null);
    conversion(2_139_095_040, "NON_FINITE", "Infinity", null);
    conversion(-8_388_608, "NON_FINITE", "-Infinity", null);
    conversion(-1_194_215_657, "NEGATIVE", "-1.0E-4", null);
    conversion(-1_080_163_723, "NEGATIVE", "-1.23445", null);
    conversion(-1_082_130_432, "NEGATIVE", "-1.0", null);
    conversion(1_065_353_216, "OBSERVED", "1.0", 10_000L);
    conversion(1_067_450_368, "OBSERVED", "1.25", 12_500L);
    conversion(1_069_547_520, "OBSERVED", "1.5", 15_000L);
    conversion(1_176_256_512, "OBSERVED", "10000.0", 100_000_000L);
    conversion(1_120_468_992, "OBSERVED", "100.5", 1_005_000L);
    conversion(1_084_227_584, "OBSERVED", "5.0", 50_000L);
    conversion(1_092_616_192, "OBSERVED", "10.0", 100_000L);
    conversion(1_101_004_800, "OBSERVED", "20.0", 200_000L);
    conversion(1_103_626_240, "OBSERVED", "25.0", 250_000L);
    conversion(1_113_325_568, "OBSERVED", "55.0", 550_000L);
    conversion(1_116_995_584, "OBSERVED", "74.0", 740_000L);
    conversion(1_117_126_656, "OBSERVED", "75.0", 750_000L);
    conversion(1_117_782_016, "OBSERVED", "80.0", 800_000L);
    conversion(1_119_092_736, "OBSERVED", "90.0", 900_000L);
    conversion(1_119_748_096, "OBSERVED", "95.0", 950_000L);
    conversion(1_120_272_384, "OBSERVED", "99.0", 990_000L);
    conversion(1_120_403_456, "OBSERVED", "100.0", 1_000_000L);
    conversion(1_779_290_803, "OUT_OF_RANGE", "4.2863384E25", null);

    observation(
        1_150_964_267,
        10_000L,
        12_345L,
        "218-3-14",
        "OBSERVED",
        "NONE",
        "a26e111dde34332baa85bdde77c1363028c02da31b13df2e0ef690dda0b548de");
    observation(
        1_067_450_368,
        10_000L,
        12_345L,
        "218-3-14",
        "OBSERVED",
        "NONE",
        "0e08344d2e08a99fa874cf086831e311c36270ae5333b6a5aa6b87eaaea7a95c");
    observation(
        1_069_547_520,
        10_000L,
        12_345L,
        "218-3-14",
        "OBSERVED",
        "NONE",
        "aa49019b14505ec84c74aff26447ca2536bc6ce405c992d795aabe84e11d06ab");
    observation(
        1_067_450_368,
        20_000L,
        12_345L,
        "218-3-14",
        "OBSERVED",
        "NONE",
        "d005a66d95cb50ef1c748b1d14f93a738239c30317ec8dd9ea0a21d922e21887");
    observation(
        1_067_450_368,
        10_000L,
        12_346L,
        "218-3-14",
        "OBSERVED",
        "NONE",
        "19f0e8fa134cd480fea8b538b0f8c423f61dc1c9b5555d465e5fd2522ed09741");
    observation(
        1_067_450_368,
        10_000L,
        12_345L,
        "218-3-15",
        "OBSERVED",
        "NONE",
        "9b3bf345e11aff6b2e7ea68bec7f4fda961b0c228eb374fe2b9dd8596905c16f");
    observation(
        -1_082_130_432,
        10_000L,
        12_345L,
        "218-3-14",
        "INVALID",
        "NEGATIVE",
        "f929ccfd49a96ae20eeb3af7ea699deabc52ceab6b346d739edf2f37b6945102");
    observation(
        2_143_289_344,
        10_000L,
        12_345L,
        "218-3-14",
        "INVALID",
        "NON_FINITE",
        "74deb87445d204730f09173de74f77fe82d44e3f10c4613a81c13c9f7a49b860");
    observation(
        2_139_095_039,
        10_000L,
        12_345L,
        "218-3-14",
        "INVALID",
        "OUT_OF_RANGE",
        "a63c4f986055178d5d00442b72b9a32e7fdf0eb7031d6cdbccbdb64ffa61f2a4");
    observation(
        1_065_353_216,
        10_000L,
        12_345L,
        "218-3-14",
        "OBSERVED",
        "NONE",
        "673fe638d87f314cc990d2b8605a9d6ce0e242dac5e1cd17a0d319f4d0df9924");
    observation(
        1_176_256_512,
        10_000L,
        100L,
        "100-1-1",
        "OBSERVED",
        "NONE",
        "98493dde7551be2db2be579077b01236ba428d492c3171e6d28e5fdb41f954a0");
    OBSERVATIONS.put(
        "UNAVAILABLE|WALLET_UNAVAILABLE|10000|true|12345|218-3-14",
        new ObservationVector(
            "UNAVAILABLE",
            "WALLET_UNAVAILABLE",
            "b3d40c8510e805e796c8d6654b9d332d8f766c6ce06e59f86986cd9d75d01262"));
    OBSERVATIONS.put(
        "UNAVAILABLE|FRACTIONAL_CREDITS|10000|true|78553|218-3-14",
        new ObservationVector(
            "UNAVAILABLE",
            "FRACTIONAL_CREDITS",
            "adcde9bbfcc4bdd8f72347d235a41c7c516039657e6bc4ab8dedba2daff6f6ee"));
    OBSERVATIONS.put(
        "UNAVAILABLE|CREDIT_LIMIT_EXCEEDED|10000|true|78553|218-3-14",
        new ObservationVector(
            "UNAVAILABLE",
            "CREDIT_LIMIT_EXCEEDED",
            "d6d466da95005076bf93fda123f6cf4a35a249625fd17d384edce2de13640e08"));
    OBSERVATIONS.put(
        "UNAVAILABLE|CLOCK_UNAVAILABLE|10000|false|0|",
        new ObservationVector(
            "UNAVAILABLE",
            "CLOCK_UNAVAILABLE",
            "6d22f1606bbd8762a20dae697137d119a6290918e79fc982e5e39d71a0cdb2b9"));
    OBSERVATIONS.put(
        "UNAVAILABLE|CLOCK_UNAVAILABLE|10000|true|12345|",
        new ObservationVector(
            "UNAVAILABLE",
            "CLOCK_UNAVAILABLE",
            "21f49aabcae10ee96fb5f43d1c917b1454966b22a13abf037455fb6a63d5e0ae"));
    OBSERVATIONS.put(
        "UNAVAILABLE|CLOCK_UNAVAILABLE|10000|false|0|218-3-14",
        new ObservationVector(
            "UNAVAILABLE",
            "CLOCK_UNAVAILABLE",
            "8d588f5c2cac9c0978c7e68c5b4f64b04615e0c7f0e19de97fe69a4b3036a2c6"));
  }

  private WalletObservationTestSupportV1() {}

  /** 初始化并绑定冻结测试传输。 */
  public static void bind() {
    WalletObservationTransportV1.bind(WalletObservationTestSupportV1::invoke);
  }

  private static ResponseEnvelopeV1T invoke(SxbOp152ProjectWalletObservationRequestV1T request) {
    SxbOp152ProjectWalletObservationResultV1T result =
        new SxbOp152ProjectWalletObservationResultV1T();
    result.setConversionStatus("NONE");
    result.setCanonicalText("");
    result.setObservationStatus("NONE");
    result.setObservationIssue("NONE");
    result.setGameDate("");
    result.setSourceHash("");
    switch (request.getKind()) {
      case "CONVERT_FLOAT":
        if (!request.getHasObservedValue()) {
          return invalid();
        }
        return fillConversion(result, requireConversion(request.getObservedValue()));
      case "PROJECT_OBSERVATION_FLOAT":
        if (!request.getHasObservedValue()
            || request.getWalletQuantum() <= 0L
            || !request.getHasGameDay()
            || request.getGameDay() < 0L
            || request.getGameDate() == null
            || request.getGameDate().trim().isEmpty()) {
          return invalid();
        }
        return fillObservation(result, request);
      case "PROJECT_OBSERVATION_UNAVAILABLE":
        if (request.getWalletQuantum() <= 0L
            || (request.getHasGameDay() && request.getGameDay() < 0L)
            || !isUnavailableIssue(request.getUnavailableIssue())) {
          return invalid();
        }
        return fillUnavailable(result, request);
      case "VALIDATE_WALLET_QUANTUM":
        if (request.getWalletQuantum() <= 0L) {
          return invalid();
        }
        return projected(result);
      default:
        return invalid();
    }
  }

  private static ResponseEnvelopeV1T fillConversion(
      SxbOp152ProjectWalletObservationResultV1T result, ConversionVector vector) {
    result.setConversionStatus(vector.status);
    result.setCanonicalText(vector.text);
    result.setRawBits(vector.bits);
    result.setHasMinorUnits(vector.minorUnits != null);
    result.setMinorUnits(vector.minorUnits == null ? 0L : vector.minorUnits.longValue());
    result.setRawFloatRoundTripsExactly(true);
    return projected(result);
  }

  private static ResponseEnvelopeV1T fillObservation(
      SxbOp152ProjectWalletObservationResultV1T result,
      SxbOp152ProjectWalletObservationRequestV1T request) {
    int bits = Float.floatToIntBits(request.getObservedValue());
    ConversionVector conversion = requireConversion(request.getObservedValue());
    fillConversion(result, conversion);
    ObservationVector observation =
        OBSERVATIONS.get(
            bits
                + "|"
                + request.getWalletQuantum()
                + "|"
                + request.getGameDay()
                + "|"
                + request.getGameDate());
    if (observation == null) {
      throw new IllegalStateException("missing frozen wallet observation vector");
    }
    result.setObservationStatus(observation.status);
    result.setObservationIssue(observation.issue);
    result.setHasObservationRawText(true);
    result.setObservationRawText(conversion.text);
    result.setHasObservationRawBits(true);
    result.setObservationRawBits(conversion.bits);
    result.setHasObservationMinorUnits(conversion.minorUnits != null);
    result.setObservationMinorUnits(
        conversion.minorUnits == null ? 0L : conversion.minorUnits.longValue());
    result.setHasGameDay(true);
    result.setGameDay(request.getGameDay());
    result.setGameDate(request.getGameDate());
    result.setRawFloatRoundTripsExactly(true);
    result.setSourceHash(observation.hash);
    return projected(result);
  }

  private static ResponseEnvelopeV1T fillUnavailable(
      SxbOp152ProjectWalletObservationResultV1T result,
      SxbOp152ProjectWalletObservationRequestV1T request) {
    ObservationVector observation =
        OBSERVATIONS.get(
            "UNAVAILABLE|"
                + request.getUnavailableIssue()
                + "|"
                + request.getWalletQuantum()
                + "|"
                + request.getHasGameDay()
                + "|"
                + request.getGameDay()
                + "|"
                + request.getGameDate());
    if (observation == null) {
      throw new IllegalStateException("missing frozen unavailable observation vector");
    }
    result.setObservationStatus(observation.status);
    result.setObservationIssue(observation.issue);
    result.setHasGameDay(request.getHasGameDay());
    result.setGameDay(request.getGameDay());
    result.setGameDate(request.getGameDate() == null ? "" : request.getGameDate());
    result.setSourceHash(observation.hash);
    return projected(result);
  }

  private static ConversionVector requireConversion(float value) {
    int bits = Float.floatToIntBits(value);
    ConversionVector vector = CONVERSIONS.get(Integer.valueOf(bits));
    if (vector == null) {
      throw new IllegalStateException("missing frozen wallet conversion vector: " + bits);
    }
    return vector;
  }

  private static boolean isUnavailableIssue(String issue) {
    return "WALLET_UNAVAILABLE".equals(issue)
        || "WALLET_READ_FAILED".equals(issue)
        || "CLOCK_UNAVAILABLE".equals(issue)
        || "FRACTIONAL_CREDITS".equals(issue)
        || "CREDIT_LIMIT_EXCEEDED".equals(issue);
  }

  private static ResponseEnvelopeV1T projected(SxbOp152ProjectWalletObservationResultV1T result) {
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.PROJECT_WALLET_OBSERVATION, LiveStatus.PROJECTED, null, result);
  }

  private static ResponseEnvelopeV1T invalid() {
    ResponseEnvelopeV1T response =
        GeneratedLiveOperationBindingsV1.response(
            LiveOperation.PROJECT_WALLET_OBSERVATION,
            LiveStatus.INVALID_INPUT,
            null,
            new SxbOp152ProjectWalletObservationResultV1T());
    response.setDiagnosticCode("SXB-WALLET-OBSERVATION-INPUT");
    return response;
  }

  private static void conversion(int bits, String status, String text, Long minorUnits) {
    CONVERSIONS.put(
        Integer.valueOf(bits),
        new ConversionVector(bits, status, Objects.requireNonNull(text), minorUnits));
  }

  private static void observation(
      int bits, long quantum, long day, String date, String status, String issue, String hash) {
    OBSERVATIONS.put(
        bits + "|" + quantum + "|" + day + "|" + date, new ObservationVector(status, issue, hash));
  }

  private static final class ConversionVector {
    final int bits;
    final String status;
    final String text;
    final Long minorUnits;

    ConversionVector(int bits, String status, String text, Long minorUnits) {
      this.bits = bits;
      this.status = status;
      this.text = text;
      this.minorUnits = minorUnits;
    }
  }

  private static final class ObservationVector {
    final String status;
    final String issue;
    final String hash;

    ObservationVector(String status, String issue, String hash) {
      this.status = status;
      this.issue = issue;
      this.hash = hash;
    }
  }
}
