/*
 * 职责：把已提交账户、持仓批次和市场状态编码为 ABI87 请求，并严格还原 Rust 股票风险结果。
 * 边界：只序列化、协议校验和 DTO 映射；不聚合持仓、不选择标记、不计算保证金或风险状态。
 * 失败语义：Rust 拒绝、未知字段、非闭合快照或策略身份漂移均 fail closed，绝不回退 Java 公式。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeRiskProjectionV1;
import org.sectorbourse.contracts.account.CashAccountSnapshotV1;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.risk.StockRiskMarkV1;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.risk.StockRiskPositionValuationV1;
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;

/** 已提交股票风险的 Starsector Rust ABI87 端口。 */
public final class StarsectorCommittedStockRiskEvaluationPortV1
    implements SessionRuntimeRiskProjectionV1.RuntimeRiskEvaluationPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion",
                  "status",
                  "diagnosticCode",
                  "reasonCode",
                  "accountId",
                  "riskPolicyId",
                  "riskPolicyHash",
                  "snapshot")));
  private static final Set<String> SNAPSHOT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "riskStatus",
                  "asOfTick",
                  "cashMinorUnits",
                  "cashFreeMinorUnits",
                  "cashReservedOrderMinorUnits",
                  "cashRestrictedShortMinorUnits",
                  "cashSettlementHoldbackMinorUnits",
                  "cashPayableReserveMinorUnits",
                  "loanMinorUnits",
                  "debtMinorUnits",
                  "payableMinorUnits",
                  "longRiskValueMinorUnits",
                  "shortRiskValueMinorUnits",
                  "grossExposureMinorUnits",
                  "netExposureMinorUnits",
                  "marginEquityMinorUnits",
                  "initialMarginMinorUnits",
                  "maintenanceMarginMinorUnits",
                  "warningMarginMinorUnits",
                  "liquidationMarginMinorUnits",
                  "explicitMarginAmounts",
                  "reservedMarginCapacityMinorUnits",
                  "availableMarginMinorUnits",
                  "riskBufferMinorUnits",
                  "marginRatioPpm",
                  "canOpenRisk",
                  "requiresLiquidation",
                  "positions")));
  private static final Set<String> POSITION_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "instrumentId",
                  "signedUnits",
                  "riskNotionalMinorUnits",
                  "initialMarginMinorUnits",
                  "maintenanceMarginMinorUnits",
                  "warningMarginMinorUnits",
                  "liquidationMarginMinorUnits",
                  "markPriceRaw",
                  "markTick",
                  "markEvidenceHash")));

  /** 生产单例。 */
  public static final StarsectorCommittedStockRiskEvaluationPortV1 INSTANCE =
      new StarsectorCommittedStockRiskEvaluationPortV1(
          SectorBourseNativeBridge::evaluateCommittedStockRisk);

  private final UnaryOperator<String> nativeCall;

  StarsectorCommittedStockRiskEvaluationPortV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  /** {@inheritDoc} */
  @Override
  public StockRiskResultV1 evaluate(
      CashAccountSnapshotV1 account,
      List<PositionLotV1> lots,
      Map<String, FillStagedCommitMarketStateV1> markets,
      StockRiskPolicyV1 policy) {
    Objects.requireNonNull(account, "account");
    Objects.requireNonNull(lots, "lots");
    Objects.requireNonNull(markets, "markets");
    Objects.requireNonNull(policy, "policy");
    String response;
    try {
      response = nativeCall.apply(requestJson(account, lots, markets, policy));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("committed stock risk native call failed", failure);
    }
    return parseResponse(response, account.accountId(), policy);
  }

  static String requestJson(
      CashAccountSnapshotV1 account,
      List<PositionLotV1> lots,
      Map<String, FillStagedCommitMarketStateV1> markets,
      StockRiskPolicyV1 policy) {
    Objects.requireNonNull(account, "account");
    Objects.requireNonNull(lots, "lots");
    Objects.requireNonNull(markets, "markets");
    Objects.requireNonNull(policy, "policy");
    StringBuilder request =
        new StringBuilder(512)
            .append("{\"accountId\":")
            .append(quoted(account.accountId()))
            .append(",\"cashFreeMinorUnits\":")
            .append(account.cashFree().minorUnits())
            .append(",\"orderReservedMinorUnits\":")
            .append(account.orderReserved().minorUnits())
            .append(",\"lots\":[");
    for (int index = 0; index < lots.size(); index++) {
      if (index > 0) {
        request.append(',');
      }
      PositionLotV1 lot = Objects.requireNonNull(lots.get(index), "lot");
      request
          .append("{\"instrumentId\":")
          .append(quoted(lot.instrumentId()))
          .append(",\"signedUnits\":")
          .append(lot.signedQuantity())
          .append('}');
    }
    request.append("],\"markets\":[");
    int marketIndex = 0;
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : markets.entrySet()) {
      if (marketIndex++ > 0) {
        request.append(',');
      }
      String instrumentId = Objects.requireNonNull(entry.getKey(), "market.instrumentId");
      FillStagedCommitMarketStateV1 market = Objects.requireNonNull(entry.getValue(), "market");
      request
          .append("{\"instrumentId\":")
          .append(quoted(instrumentId))
          .append(",\"instrumentStatus\":")
          .append(quoted(market.instrumentStatus().name()))
          .append(",\"availability\":")
          .append(quoted(market.availability().name()))
          .append(",\"bidRaw\":")
          .append(market.snapshot().bid().raw())
          .append(",\"tick\":")
          .append(market.snapshot().tick())
          .append(",\"snapshotHash\":")
          .append(quoted(market.snapshot().snapshotHash()))
          .append('}');
    }
    request
        .append("],\"policy\":{\"policyId\":")
        .append(quoted(policy.policyId()))
        .append(",\"initialMarginRatePpm\":")
        .append(policy.initialMarginRate().ppm())
        .append(",\"maintenanceMarginRatePpm\":")
        .append(policy.maintenanceMarginRate().ppm())
        .append(",\"warningMarginRatePpm\":")
        .append(policy.warningMarginRate().ppm())
        .append(",\"liquidationMarginRatePpm\":")
        .append(policy.liquidationMarginRate().ppm())
        .append(",\"liquidationTargetMarginRatePpm\":")
        .append(policy.liquidationTargetMarginRate().ppm())
        .append(",\"maximumMarkAgeTicks\":")
        .append(policy.maximumMarkAgeTicks())
        .append("}}");
    return request.toString();
  }

  static StockRiskResultV1 parseResponse(
      String response, String expectedAccountId, StockRiskPolicyV1 expectedPolicy) {
    Map<String, Object> root = parseObject(response, "committed stock risk response");
    requireFields(root, RESPONSE_FIELDS, "committed stock risk response");
    requireSchema(root);
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object reason = root.get("reasonCode");
    Object accountId = root.get("accountId");
    Object policyId = root.get("riskPolicyId");
    Object policyHash = root.get("riskPolicyHash");
    Object snapshotValue = root.get("snapshot");
    if ("INVALID_INPUT".equals(status)) {
      if (reason != null
          || snapshotValue != null
          || accountId != null
          || policyId != null
          || policyHash != null) {
        throw new IllegalStateException("committed stock risk failure payload is not closed");
      }
      if (!(diagnostic instanceof String) || ((String) diagnostic).trim().isEmpty()) {
        throw new IllegalStateException("committed stock risk failure lacks diagnostic code");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (diagnostic != null) {
      throw new IllegalStateException("committed stock risk success carries diagnostic code");
    }
    if (!(accountId instanceof String)
        || !expectedAccountId.equals(accountId)
        || !(policyId instanceof String)
        || !expectedPolicy.policyId().equals(policyId)
        || !(policyHash instanceof String)
        || !expectedPolicy.policyHash().equals(policyHash)) {
      throw new IllegalStateException("committed stock risk identity or policy drifted");
    }
    if ("UNAVAILABLE".equals(status)) {
      if (snapshotValue != null || !(reason instanceof String)) {
        throw new IllegalStateException("committed stock risk unavailable payload is invalid");
      }
      return StockRiskResultV1.unavailable(parseReason((String) reason));
    }
    if (!"AVAILABLE".equals(status) || reason != null || !(snapshotValue instanceof Map)) {
      throw new IllegalStateException("committed stock risk available payload is invalid");
    }
    return StockRiskResultV1.available(
        parseSnapshot((Map<?, ?>) snapshotValue, expectedAccountId, expectedPolicy));
  }

  private static StockRiskSnapshotV1 parseSnapshot(
      Map<?, ?> snapshot, String accountId, StockRiskPolicyV1 policy) {
    if (!snapshot.keySet().equals(SNAPSHOT_FIELDS)) {
      throw new IllegalStateException("committed stock risk snapshot fields are not canonical");
    }
    String declaredStatus = requireText(snapshot.get("riskStatus"), "riskStatus");
    StockRiskStatusV1 riskStatus = parseStatus(declaredStatus);
    long asOfTick = requireLong(snapshot.get("asOfTick"), "asOfTick");
    Money cash = money(snapshot.get("cashMinorUnits"), "cashMinorUnits");
    Money cashFree = money(snapshot.get("cashFreeMinorUnits"), "cashFreeMinorUnits");
    Money cashReservedOrder =
        money(snapshot.get("cashReservedOrderMinorUnits"), "cashReservedOrderMinorUnits");
    Money cashRestrictedShort =
        money(snapshot.get("cashRestrictedShortMinorUnits"), "cashRestrictedShortMinorUnits");
    Money cashSettlementHoldback =
        money(snapshot.get("cashSettlementHoldbackMinorUnits"), "cashSettlementHoldbackMinorUnits");
    Money cashPayableReserve =
        money(snapshot.get("cashPayableReserveMinorUnits"), "cashPayableReserveMinorUnits");
    Money loan = money(snapshot.get("loanMinorUnits"), "loanMinorUnits");
    Money debt = money(snapshot.get("debtMinorUnits"), "debtMinorUnits");
    Money payable = money(snapshot.get("payableMinorUnits"), "payableMinorUnits");
    Money longRiskValue = money(snapshot.get("longRiskValueMinorUnits"), "longRiskValueMinorUnits");
    Money shortRiskValue =
        money(snapshot.get("shortRiskValueMinorUnits"), "shortRiskValueMinorUnits");
    Money grossExposure = money(snapshot.get("grossExposureMinorUnits"), "grossExposureMinorUnits");
    Money netExposure = money(snapshot.get("netExposureMinorUnits"), "netExposureMinorUnits");
    Money marginEquity = money(snapshot.get("marginEquityMinorUnits"), "marginEquityMinorUnits");
    Money initialMargin = money(snapshot.get("initialMarginMinorUnits"), "initialMarginMinorUnits");
    Money maintenanceMargin =
        money(snapshot.get("maintenanceMarginMinorUnits"), "maintenanceMarginMinorUnits");
    Money warningMargin = money(snapshot.get("warningMarginMinorUnits"), "warningMarginMinorUnits");
    Money liquidationMargin =
        money(snapshot.get("liquidationMarginMinorUnits"), "liquidationMarginMinorUnits");
    boolean explicitMarginAmounts =
        requireBoolean(snapshot.get("explicitMarginAmounts"), "explicitMarginAmounts");
    Money reservedMarginCapacity =
        money(snapshot.get("reservedMarginCapacityMinorUnits"), "reservedMarginCapacityMinorUnits");
    Money availableMargin =
        money(snapshot.get("availableMarginMinorUnits"), "availableMarginMinorUnits");
    Money riskBuffer = money(snapshot.get("riskBufferMinorUnits"), "riskBufferMinorUnits");
    Object ratio = snapshot.get("marginRatioPpm");
    OptionalLong marginRatioPpm =
        ratio == null
            ? OptionalLong.empty()
            : OptionalLong.of(requireLong(ratio, "marginRatioPpm"));
    boolean declaredCanOpenRisk = requireBoolean(snapshot.get("canOpenRisk"), "canOpenRisk");
    boolean declaredRequiresLiquidation =
        requireBoolean(snapshot.get("requiresLiquidation"), "requiresLiquidation");
    List<StockRiskPositionValuationV1> positions = parsePositions(snapshot.get("positions"));
    StockRiskSnapshotV1 result;
    try {
      result =
          new StockRiskSnapshotV1(
              accountId,
              policy,
              asOfTick,
              cash,
              cashFree,
              cashReservedOrder,
              cashRestrictedShort,
              cashSettlementHoldback,
              cashPayableReserve,
              loan,
              debt,
              payable,
              longRiskValue,
              shortRiskValue,
              grossExposure,
              netExposure,
              marginEquity,
              initialMargin,
              maintenanceMargin,
              warningMargin,
              liquidationMargin,
              explicitMarginAmounts,
              reservedMarginCapacity,
              availableMargin,
              riskBuffer,
              marginRatioPpm,
              riskStatus,
              positions);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "committed stock risk snapshot violates Java contract", failure);
    }
    if (result.status() != riskStatus
        || result.canOpenRisk() != declaredCanOpenRisk
        || result.requiresLiquidation() != declaredRequiresLiquidation) {
      throw new IllegalStateException("committed stock risk derived flags do not close");
    }
    return result;
  }

  private static List<StockRiskPositionValuationV1> parsePositions(Object value) {
    if (!(value instanceof List)) {
      throw new IllegalStateException("committed stock risk positions are invalid");
    }
    List<?> source = (List<?>) value;
    List<StockRiskPositionValuationV1> positions =
        new ArrayList<StockRiskPositionValuationV1>(source.size());
    for (Object entry : source) {
      if (!(entry instanceof Map)) {
        throw new IllegalStateException("committed stock risk position entry is invalid");
      }
      Map<?, ?> position = (Map<?, ?>) entry;
      if (!position.keySet().equals(POSITION_FIELDS)) {
        throw new IllegalStateException("committed stock risk position fields are not canonical");
      }
      try {
        StockRiskMarkV1 mark =
            StockRiskMarkV1.available(
                Price.ofRaw(requireLong(position.get("markPriceRaw"), "markPriceRaw")),
                requireLong(position.get("markTick"), "markTick"),
                requireText(position.get("markEvidenceHash"), "markEvidenceHash"));
        positions.add(
            new StockRiskPositionValuationV1(
                requireText(position.get("instrumentId"), "instrumentId"),
                requireLong(position.get("signedUnits"), "signedUnits"),
                mark,
                money(position.get("riskNotionalMinorUnits"), "riskNotionalMinorUnits"),
                money(position.get("initialMarginMinorUnits"), "initialMarginMinorUnits"),
                money(position.get("maintenanceMarginMinorUnits"), "maintenanceMarginMinorUnits"),
                money(position.get("warningMarginMinorUnits"), "warningMarginMinorUnits"),
                money(position.get("liquidationMarginMinorUnits"), "liquidationMarginMinorUnits")));
      } catch (IllegalArgumentException failure) {
        throw new IllegalStateException(
            "committed stock risk position violates Java contract", failure);
      }
    }
    return positions;
  }

  private static StockRiskStatusV1 parseStatus(String value) {
    try {
      return StockRiskStatusV1.valueOf(value);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("committed stock risk status is unknown", failure);
    }
  }

  private static StockRiskReasonCodeV1 parseReason(String value) {
    try {
      return StockRiskReasonCodeV1.valueOf(value);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("committed stock risk reason is unknown", failure);
    }
  }

  private static Map<String, Object> parseObject(String response, String label) {
    if (response == null) {
      throw new IllegalStateException(label + " is null");
    }
    try {
      return StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException(label + " is not strict JSON", failure);
    }
  }

  private static void requireFields(Map<String, Object> object, Set<String> fields, String label) {
    if (!object.keySet().equals(fields)) {
      throw new IllegalStateException(label + " fields are not canonical");
    }
  }

  private static void requireSchema(Map<String, Object> root) {
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("committed stock risk schema is unsupported");
    }
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException("committed stock risk " + label + " is not an integer");
    }
    return ((Long) value).longValue();
  }

  private static boolean requireBoolean(Object value, String label) {
    if (!(value instanceof Boolean)) {
      throw new IllegalStateException("committed stock risk " + label + " is not boolean");
    }
    return ((Boolean) value).booleanValue();
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("committed stock risk " + label + " is invalid text");
    }
    return (String) value;
  }

  private static Money money(Object value, String label) {
    return Money.ofMinorUnits(requireLong(value, label));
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
