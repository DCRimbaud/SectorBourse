/*
 * 职责：把净持仓、收盘价和月度收益率转发给无状态 Rust ABI76，并严格解析不可变股息投影。
 * 边界：只编码原始整数、构造只读 Money/Price DTO，不执行收益率、金额或合计公式。
 * 失败语义：Rust 拒绝或畸形协议 fail-closed，禁止回退到 Java BigInteger 计算。
 */
package org.sectorbourse.adapters.starsector.market;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;

/** 月度模拟股息的 Starsector Rust 端口。 */
final class StarsectorMonthlyDividendIncomeProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final long YIELD_PPM_UPPER_BOUND = 1_000_000L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion",
                  "status",
                  "policyVersion",
                  "monthlyYieldPpm",
                  "lines",
                  "totalIncomeMinorUnits",
                  "totalUpkeepMinorUnits",
                  "netMinorUnits",
                  "diagnosticCode")));
  private static final Set<String> LINE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "instrumentId", "signedUnits", "cleanMarkRaw", "amountMinorUnits", "payable")));

  static final StarsectorMonthlyDividendIncomeProjectionV1 INSTANCE =
      new StarsectorMonthlyDividendIncomeProjectionV1(
          SectorBourseNativeBridge::projectMonthlyDividendIncome);

  private final UnaryOperator<String> nativeCall;

  StarsectorMonthlyDividendIncomeProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  ProjectionV1 project(
      Map<String, Long> signedUnitsByInstrument, Map<String, Price> cleanMarksByInstrument) {
    return projectRequest(signedUnitsByInstrument, cleanMarksByInstrument, null);
  }

  ProjectionV1 project(
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument,
      long monthlyYieldPpm) {
    return projectRequest(
        signedUnitsByInstrument, cleanMarksByInstrument, Long.valueOf(monthlyYieldPpm));
  }

  private ProjectionV1 projectRequest(
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument,
      Long monthlyYieldPpm) {
    Objects.requireNonNull(signedUnitsByInstrument, "signedUnitsByInstrument");
    Objects.requireNonNull(cleanMarksByInstrument, "cleanMarksByInstrument");
    String response;
    try {
      response =
          nativeCall.apply(
              requestJson(signedUnitsByInstrument, cleanMarksByInstrument, monthlyYieldPpm));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("monthly dividend income native call failed", failure);
    }
    return parseResponse(response);
  }

  static String requestJson(
      Map<String, Long> signedUnitsByInstrument,
      Map<String, Price> cleanMarksByInstrument,
      Long monthlyYieldPpm) {
    StringBuilder request = new StringBuilder(512).append("{\"signedUnits\":[");
    int index = 0;
    for (Map.Entry<String, Long> entry : signedUnitsByInstrument.entrySet()) {
      if (index++ > 0) {
        request.append(',');
      }
      request
          .append("{\"instrumentId\":")
          .append(quoted(Objects.requireNonNull(entry.getKey(), "instrumentId")))
          .append(",\"signedUnits\":")
          .append(Objects.requireNonNull(entry.getValue(), "signedUnits").longValue())
          .append('}');
    }
    request.append("],\"cleanMarks\":[");
    index = 0;
    for (Map.Entry<String, Price> entry : cleanMarksByInstrument.entrySet()) {
      if (entry.getKey() == null || entry.getValue() == null) {
        continue;
      }
      if (index++ > 0) {
        request.append(',');
      }
      request
          .append("{\"instrumentId\":")
          .append(quoted(entry.getKey()))
          .append(",\"priceRaw\":")
          .append(entry.getValue().raw())
          .append('}');
    }
    return request
        .append("],\"monthlyYieldPpm\":")
        .append(monthlyYieldPpm == null ? "null" : monthlyYieldPpm.toString())
        .append('}')
        .toString();
  }

  static ProjectionV1 parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("monthly dividend income response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "monthly dividend income response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("monthly dividend income response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("monthly dividend income schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object linesValue = root.get("lines");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || root.get("policyVersion") != null
          || root.get("monthlyYieldPpm") != null
          || root.get("totalIncomeMinorUnits") != null
          || root.get("totalUpkeepMinorUnits") != null
          || root.get("netMinorUnits") != null
          || !(linesValue instanceof List)
          || !((List<?>) linesValue).isEmpty()) {
        throw new IllegalStateException("monthly dividend income failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null || !(linesValue instanceof List)) {
      throw new IllegalStateException("monthly dividend income success payload is inconsistent");
    }
    Object policyVersion = root.get("policyVersion");
    Object monthlyYield = root.get("monthlyYieldPpm");
    Object totalIncome = root.get("totalIncomeMinorUnits");
    Object totalUpkeep = root.get("totalUpkeepMinorUnits");
    Object net = root.get("netMinorUnits");
    if (!(policyVersion instanceof String)
        || ((String) policyVersion).trim().isEmpty()
        || !(monthlyYield instanceof Long)
        || ((Long) monthlyYield).longValue() <= 0L
        || ((Long) monthlyYield).longValue() > YIELD_PPM_UPPER_BOUND
        || !(totalIncome instanceof Long)
        || ((Long) totalIncome).longValue() < 0L
        || !(totalUpkeep instanceof Long)
        || ((Long) totalUpkeep).longValue() < 0L
        || !(net instanceof Long)) {
      throw new IllegalStateException("monthly dividend income totals are inconsistent");
    }
    List<IncomeLineV1> lines = parseLines((List<?>) linesValue);
    return new ProjectionV1(
        (String) policyVersion,
        ((Long) monthlyYield).longValue(),
        lines,
        Money.ofMinorUnits(((Long) totalIncome).longValue()),
        Money.ofMinorUnits(((Long) totalUpkeep).longValue()),
        Money.ofMinorUnits(((Long) net).longValue()));
  }

  private static List<IncomeLineV1> parseLines(List<?> source) {
    List<IncomeLineV1> result = new ArrayList<IncomeLineV1>(source.size());
    String previousInstrumentId = null;
    for (Object value : source) {
      if (!(value instanceof Map)) {
        throw new IllegalStateException("monthly dividend income line is not an object");
      }
      Map<?, ?> line = (Map<?, ?>) value;
      if (!line.keySet().equals(LINE_FIELDS)) {
        throw new IllegalStateException("monthly dividend income line fields are not canonical");
      }
      Object instrumentId = line.get("instrumentId");
      Object signedUnits = line.get("signedUnits");
      Object cleanMarkRaw = line.get("cleanMarkRaw");
      Object amountMinorUnits = line.get("amountMinorUnits");
      Object payable = line.get("payable");
      if (!(instrumentId instanceof String)
          || ((String) instrumentId).trim().isEmpty()
          || !(signedUnits instanceof Long)
          || ((Long) signedUnits).longValue() == 0L
          || !(cleanMarkRaw instanceof Long)
          || ((Long) cleanMarkRaw).longValue() <= 0L
          || ((Long) cleanMarkRaw).longValue() > Price.MAX_RAW
          || !(amountMinorUnits instanceof Long)
          || ((Long) amountMinorUnits).longValue() <= 0L
          || !(payable instanceof Boolean)
          || ((Boolean) payable).booleanValue() != (((Long) signedUnits).longValue() < 0L)) {
        throw new IllegalStateException("monthly dividend income line payload is inconsistent");
      }
      String checkedInstrumentId = (String) instrumentId;
      if (previousInstrumentId != null
          && previousInstrumentId.compareTo(checkedInstrumentId) >= 0) {
        throw new IllegalStateException("monthly dividend income lines are not uniquely sorted");
      }
      previousInstrumentId = checkedInstrumentId;
      result.add(
          new IncomeLineV1(
              checkedInstrumentId,
              ((Long) signedUnits).longValue(),
              Price.ofRaw(((Long) cleanMarkRaw).longValue()),
              Money.ofMinorUnits(((Long) amountMinorUnits).longValue()),
              ((Boolean) payable).booleanValue()));
    }
    return Collections.unmodifiableList(result);
  }

  /** Rust 已计算完成的不可变月度股息投影。 */
  static final class ProjectionV1 {
    private final String policyVersion;
    private final long monthlyYieldPpm;
    private final List<IncomeLineV1> lines;
    private final Money totalIncome;
    private final Money totalUpkeep;
    private final Money net;

    ProjectionV1(
        String policyVersion,
        long monthlyYieldPpm,
        List<IncomeLineV1> lines,
        Money totalIncome,
        Money totalUpkeep,
        Money net) {
      this.policyVersion = Objects.requireNonNull(policyVersion, "policyVersion");
      this.monthlyYieldPpm = monthlyYieldPpm;
      this.lines = Collections.unmodifiableList(new ArrayList<IncomeLineV1>(lines));
      this.totalIncome = Objects.requireNonNull(totalIncome, "totalIncome");
      this.totalUpkeep = Objects.requireNonNull(totalUpkeep, "totalUpkeep");
      this.net = Objects.requireNonNull(net, "net");
    }

    String policyVersion() {
      return policyVersion;
    }

    long monthlyYieldPpm() {
      return monthlyYieldPpm;
    }

    List<IncomeLineV1> lines() {
      return lines;
    }

    Money totalIncome() {
      return totalIncome;
    }

    Money totalUpkeep() {
      return totalUpkeep;
    }

    Money net() {
      return net;
    }
  }

  /** 单标的非零股息行；payable 由 Rust 明确返回。 */
  static final class IncomeLineV1 {
    private final String instrumentId;
    private final long signedUnits;
    private final Price cleanMark;
    private final Money amount;
    private final boolean payable;

    IncomeLineV1(
        String instrumentId, long signedUnits, Price cleanMark, Money amount, boolean payable) {
      this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
      this.signedUnits = signedUnits;
      this.cleanMark = Objects.requireNonNull(cleanMark, "cleanMark");
      this.amount = Objects.requireNonNull(amount, "amount");
      this.payable = payable;
    }

    String instrumentId() {
      return instrumentId;
    }

    long signedUnits() {
      return signedUnits;
    }

    Price cleanMark() {
      return cleanMark;
    }

    Money amount() {
      return amount;
    }

    boolean payable() {
      return payable;
    }
  }

  private static String quoted(String value) {
    StringBuilder output = new StringBuilder(value.length() + 2).append('"');
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      switch (character) {
        case '"':
          output.append("\\\"");
          break;
        case '\\':
          output.append("\\\\");
          break;
        case '\b':
          output.append("\\b");
          break;
        case '\f':
          output.append("\\f");
          break;
        case '\n':
          output.append("\\n");
          break;
        case '\r':
          output.append("\\r");
          break;
        case '\t':
          output.append("\\t");
          break;
        default:
          if (character < 0x20) {
            output.append(
                String.format(java.util.Locale.ROOT, "\\u%04x", Integer.valueOf(character)));
          } else {
            output.append(character);
          }
      }
    }
    return output.append('"').toString();
  }
}
