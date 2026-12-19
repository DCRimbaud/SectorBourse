/*
 * 职责：把原始分红 runtime 视图转发给无状态 Rust ABI81，并严格解析为玩家 UI 视图 DTO。
 * 边界：只复制原始字段、校验协议和映射枚举/DTO，不按账户过滤、不发报价布尔、不排序。
 * 失败语义：Rust 拒绝、畸形协议或未知枚举 fail-closed，禁止回退到 Java 视图过滤。
 */
package org.sectorbourse.adapters.starsector.ui;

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
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendActionStatusUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendActionUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendClaimUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendDirectionUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendPaymentItemUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendPaymentStatusUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendReceiptUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendUiViewV1;

/** 原始分红视图到玩家 UI 视图的 Starsector Rust 端口。 */
final class StarsectorDividendUiViewProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion",
                  "status",
                  "authoritySequence",
                  "serviceDay",
                  "activeScenario",
                  "actions",
                  "claims",
                  "receipts",
                  "paymentItems",
                  "diagnosticCode")));
  private static final Set<String> ACTION_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "actionId",
                  "companyId",
                  "instrumentId",
                  "announceDay",
                  "recordDay",
                  "exDay",
                  "payDay",
                  "amountPerShareMinorUnits",
                  "status",
                  "quoteAvailable")));
  private static final Set<String> CLAIM_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "claimId",
                  "actionId",
                  "accountId",
                  "instrumentId",
                  "quantityUnits",
                  "direction",
                  "amountMinorUnits",
                  "recordDay")));
  private static final Set<String> RECEIPT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "claimId",
                  "actionId",
                  "status",
                  "previousCumulativePaidMinorUnits",
                  "paymentAmountMinorUnits",
                  "cumulativePaidMinorUnits",
                  "remainingAmountMinorUnits",
                  "observedDay")));
  private static final Set<String> PAYMENT_ITEM_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "claimId",
                  "actionId",
                  "accountId",
                  "instrumentId",
                  "direction",
                  "claimAmountMinorUnits",
                  "cumulativePaidMinorUnits",
                  "remainingAmountMinorUnits")));

  static final StarsectorDividendUiViewProjectionV1 INSTANCE =
      new StarsectorDividendUiViewProjectionV1(SectorBourseNativeBridge::projectDividendUiView);

  private final UnaryOperator<String> nativeCall;

  StarsectorDividendUiViewProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  DividendUiViewV1 project(
      LiveRuntimeClientV1.DividendViewV1 source,
      String accountId,
      Set<String> quotedInstrumentIds) {
    return project(SourceViewV1.from(source), accountId, quotedInstrumentIds);
  }

  DividendUiViewV1 project(SourceViewV1 source, String accountId, Set<String> quotedInstrumentIds) {
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(quotedInstrumentIds, "quotedInstrumentIds");
    String response;
    try {
      response = nativeCall.apply(requestJson(source, accountId, quotedInstrumentIds));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("dividend UI view native call failed", failure);
    }
    return parseResponse(response);
  }

  static String requestJson(
      SourceViewV1 source, String accountId, Set<String> quotedInstrumentIds) {
    StringBuilder request =
        new StringBuilder(768)
            .append("{\"accountId\":")
            .append(quoted(accountId))
            .append(",\"quotedInstrumentIds\":[");
    int index = 0;
    for (String instrumentId : quotedInstrumentIds) {
      if (index++ > 0) {
        request.append(',');
      }
      request.append(quoted(instrumentId));
    }
    request
        .append("],\"source\":{\"authoritySequence\":")
        .append(source.authoritySequence)
        .append(",\"serviceDay\":")
        .append(source.serviceDay)
        .append(",\"activeScenario\":")
        .append(source.activeScenario == null ? "null" : quoted(source.activeScenario))
        .append(",\"actions\":[");
    index = 0;
    for (SourceActionV1 action : source.actions) {
      if (index++ > 0) {
        request.append(',');
      }
      request
          .append("{\"actionId\":")
          .append(quoted(action.actionId))
          .append(",\"companyId\":")
          .append(quoted(action.companyId))
          .append(",\"instrumentId\":")
          .append(quoted(action.instrumentId))
          .append(",\"announceDay\":")
          .append(action.announceDay)
          .append(",\"recordDay\":")
          .append(action.recordDay)
          .append(",\"exDay\":")
          .append(action.exDay)
          .append(",\"payDay\":")
          .append(action.payDay)
          .append(",\"amountPerShareMinorUnits\":")
          .append(action.amountPerShareMinorUnits)
          .append(",\"status\":")
          .append(quoted(action.status))
          .append('}');
    }
    request.append("],\"claims\":[");
    index = 0;
    for (SourceClaimV1 claim : source.claims) {
      if (index++ > 0) {
        request.append(',');
      }
      request
          .append("{\"claimId\":")
          .append(quoted(claim.claimId))
          .append(",\"actionId\":")
          .append(quoted(claim.actionId))
          .append(",\"accountId\":")
          .append(quoted(claim.accountId))
          .append(",\"instrumentId\":")
          .append(quoted(claim.instrumentId))
          .append(",\"quantityUnits\":")
          .append(claim.quantityUnits)
          .append(",\"direction\":")
          .append(quoted(claim.direction))
          .append(",\"amountMinorUnits\":")
          .append(claim.amountMinorUnits)
          .append(",\"recordDay\":")
          .append(claim.recordDay)
          .append('}');
    }
    request.append("],\"receipts\":[");
    index = 0;
    for (SourceReceiptV1 receipt : source.receipts) {
      if (index++ > 0) {
        request.append(',');
      }
      request
          .append("{\"claimId\":")
          .append(quoted(receipt.claimId))
          .append(",\"actionId\":")
          .append(quoted(receipt.actionId))
          .append(",\"status\":")
          .append(quoted(receipt.status))
          .append(",\"previousCumulativePaidMinorUnits\":")
          .append(receipt.previousCumulativePaidMinorUnits)
          .append(",\"paymentAmountMinorUnits\":")
          .append(receipt.paymentAmountMinorUnits)
          .append(",\"cumulativePaidMinorUnits\":")
          .append(receipt.cumulativePaidMinorUnits)
          .append(",\"remainingAmountMinorUnits\":")
          .append(receipt.remainingAmountMinorUnits)
          .append(",\"observedDay\":")
          .append(receipt.observedDay)
          .append('}');
    }
    request.append("],\"paymentItems\":[");
    index = 0;
    for (SourcePaymentItemV1 item : source.paymentItems) {
      if (index++ > 0) {
        request.append(',');
      }
      request
          .append("{\"claimId\":")
          .append(quoted(item.claimId))
          .append(",\"actionId\":")
          .append(quoted(item.actionId))
          .append(",\"accountId\":")
          .append(quoted(item.accountId))
          .append(",\"instrumentId\":")
          .append(quoted(item.instrumentId))
          .append(",\"direction\":")
          .append(quoted(item.direction))
          .append(",\"claimAmountMinorUnits\":")
          .append(item.claimAmountMinorUnits)
          .append(",\"cumulativePaidMinorUnits\":")
          .append(item.cumulativePaidMinorUnits)
          .append(",\"remainingAmountMinorUnits\":")
          .append(item.remainingAmountMinorUnits)
          .append('}');
    }
    return request.append("]}}").toString();
  }

  static DividendUiViewV1 parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("dividend UI view response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("dividend UI view response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("dividend UI view fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("dividend UI view schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || root.get("authoritySequence") != null
          || root.get("serviceDay") != null
          || root.get("activeScenario") != null
          || !emptyList(root.get("actions"))
          || !emptyList(root.get("claims"))
          || !emptyList(root.get("receipts"))
          || !emptyList(root.get("paymentItems"))) {
        throw new IllegalStateException("dividend UI view failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("dividend UI view success payload is inconsistent");
    }
    long sequence = requiredLong(root.get("authoritySequence"), "authoritySequence");
    long serviceDay = requiredLong(root.get("serviceDay"), "serviceDay");
    Object scenario = root.get("activeScenario");
    if (scenario != null && !(scenario instanceof String)) {
      throw new IllegalStateException("dividend UI view activeScenario is invalid");
    }
    List<DividendActionUiV1> actions = parseActions(root.get("actions"));
    List<DividendClaimUiV1> claims = parseClaims(root.get("claims"));
    List<DividendReceiptUiV1> receipts = parseReceipts(root.get("receipts"));
    List<DividendPaymentItemUiV1> items = parsePaymentItems(root.get("paymentItems"));
    return new DividendUiViewV1(
        sequence, serviceDay, (String) scenario, actions, claims, receipts, items);
  }

  private static List<DividendActionUiV1> parseActions(Object value) {
    List<DividendActionUiV1> result = new ArrayList<DividendActionUiV1>();
    for (Map<?, ?> row : rows(value, ACTION_FIELDS, "action")) {
      Object quote = row.get("quoteAvailable");
      if (!(quote instanceof Boolean)) {
        throw new IllegalStateException("dividend UI action quoteAvailable is invalid");
      }
      DividendActionStatusUiV1 status;
      try {
        status = DividendActionStatusUiV1.valueOf(requiredString(row.get("status"), "status"));
      } catch (RuntimeException failure) {
        throw new IllegalStateException("dividend UI action status is invalid", failure);
      }
      result.add(
          new DividendActionUiV1(
              requiredString(row.get("actionId"), "actionId"),
              requiredString(row.get("companyId"), "companyId"),
              requiredString(row.get("instrumentId"), "instrumentId"),
              requiredLong(row.get("announceDay"), "announceDay"),
              requiredLong(row.get("recordDay"), "recordDay"),
              requiredLong(row.get("exDay"), "exDay"),
              requiredLong(row.get("payDay"), "payDay"),
              requiredLong(row.get("amountPerShareMinorUnits"), "amountPerShareMinorUnits"),
              status,
              ((Boolean) quote).booleanValue()));
    }
    return result;
  }

  private static List<DividendClaimUiV1> parseClaims(Object value) {
    List<DividendClaimUiV1> result = new ArrayList<DividendClaimUiV1>();
    for (Map<?, ?> row : rows(value, CLAIM_FIELDS, "claim")) {
      DividendDirectionUiV1 direction;
      try {
        direction =
            DividendDirectionUiV1.valueOf(requiredString(row.get("direction"), "direction"));
      } catch (RuntimeException failure) {
        throw new IllegalStateException("dividend UI claim direction is invalid", failure);
      }
      result.add(
          new DividendClaimUiV1(
              requiredString(row.get("claimId"), "claimId"),
              requiredString(row.get("actionId"), "actionId"),
              requiredString(row.get("instrumentId"), "instrumentId"),
              requiredLong(row.get("quantityUnits"), "quantityUnits"),
              direction,
              requiredLong(row.get("amountMinorUnits"), "amountMinorUnits"),
              requiredLong(row.get("recordDay"), "recordDay")));
    }
    return result;
  }

  private static List<DividendReceiptUiV1> parseReceipts(Object value) {
    List<DividendReceiptUiV1> result = new ArrayList<DividendReceiptUiV1>();
    for (Map<?, ?> row : rows(value, RECEIPT_FIELDS, "receipt")) {
      DividendPaymentStatusUiV1 status;
      try {
        status = DividendPaymentStatusUiV1.valueOf(requiredString(row.get("status"), "status"));
      } catch (RuntimeException failure) {
        throw new IllegalStateException("dividend UI receipt status is invalid", failure);
      }
      result.add(
          new DividendReceiptUiV1(
              requiredString(row.get("claimId"), "claimId"),
              requiredString(row.get("actionId"), "actionId"),
              status,
              requiredLong(
                  row.get("previousCumulativePaidMinorUnits"), "previousCumulativePaidMinorUnits"),
              requiredLong(row.get("paymentAmountMinorUnits"), "paymentAmountMinorUnits"),
              requiredLong(row.get("cumulativePaidMinorUnits"), "cumulativePaidMinorUnits"),
              requiredLong(row.get("remainingAmountMinorUnits"), "remainingAmountMinorUnits"),
              requiredLong(row.get("observedDay"), "observedDay")));
    }
    return result;
  }

  private static List<DividendPaymentItemUiV1> parsePaymentItems(Object value) {
    List<DividendPaymentItemUiV1> result = new ArrayList<DividendPaymentItemUiV1>();
    for (Map<?, ?> row : rows(value, PAYMENT_ITEM_FIELDS, "payment item")) {
      DividendDirectionUiV1 direction;
      try {
        direction =
            DividendDirectionUiV1.valueOf(requiredString(row.get("direction"), "direction"));
      } catch (RuntimeException failure) {
        throw new IllegalStateException("dividend UI payment direction is invalid", failure);
      }
      result.add(
          new DividendPaymentItemUiV1(
              requiredString(row.get("claimId"), "claimId"),
              requiredString(row.get("actionId"), "actionId"),
              requiredString(row.get("instrumentId"), "instrumentId"),
              direction,
              requiredLong(row.get("claimAmountMinorUnits"), "claimAmountMinorUnits"),
              requiredLong(row.get("cumulativePaidMinorUnits"), "cumulativePaidMinorUnits"),
              requiredLong(row.get("remainingAmountMinorUnits"), "remainingAmountMinorUnits")));
    }
    return result;
  }

  private static List<Map<?, ?>> rows(Object value, Set<String> fields, String label) {
    if (!(value instanceof List)) {
      throw new IllegalStateException("dividend UI " + label + " list is invalid");
    }
    List<Map<?, ?>> result = new ArrayList<Map<?, ?>>();
    for (Object entry : (List<?>) value) {
      if (!(entry instanceof Map)) {
        throw new IllegalStateException("dividend UI " + label + " is not an object");
      }
      Map<?, ?> row = (Map<?, ?>) entry;
      if (!row.keySet().equals(fields)) {
        throw new IllegalStateException("dividend UI " + label + " fields are not canonical");
      }
      result.add(row);
    }
    return result;
  }

  private static boolean emptyList(Object value) {
    return value instanceof List && ((List<?>) value).isEmpty();
  }

  private static long requiredLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException("dividend UI " + label + " is invalid");
    }
    return ((Long) value).longValue();
  }

  private static String requiredString(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("dividend UI " + label + " is invalid");
    }
    return (String) value;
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

  /** 测试与 Provider 共用的原始分红视图传输 DTO。 */
  static final class SourceViewV1 {
    final long authoritySequence;
    final long serviceDay;
    final String activeScenario;
    final List<SourceActionV1> actions;
    final List<SourceClaimV1> claims;
    final List<SourceReceiptV1> receipts;
    final List<SourcePaymentItemV1> paymentItems;

    SourceViewV1(
        long authoritySequence,
        long serviceDay,
        String activeScenario,
        List<SourceActionV1> actions,
        List<SourceClaimV1> claims,
        List<SourceReceiptV1> receipts,
        List<SourcePaymentItemV1> paymentItems) {
      this.authoritySequence = authoritySequence;
      this.serviceDay = serviceDay;
      this.activeScenario = activeScenario;
      this.actions = new ArrayList<SourceActionV1>(actions);
      this.claims = new ArrayList<SourceClaimV1>(claims);
      this.receipts = new ArrayList<SourceReceiptV1>(receipts);
      this.paymentItems = new ArrayList<SourcePaymentItemV1>(paymentItems);
    }

    static SourceViewV1 from(LiveRuntimeClientV1.DividendViewV1 source) {
      Objects.requireNonNull(source, "source");
      List<SourceActionV1> actions = new ArrayList<SourceActionV1>();
      for (LiveRuntimeClientV1.DividendActionViewV1 action : source.actions()) {
        actions.add(
            new SourceActionV1(
                action.actionId(),
                action.companyId(),
                action.instrumentId(),
                action.announceDay(),
                action.recordDay(),
                action.exDay(),
                action.payDay(),
                action.amountPerShareMinorUnits(),
                action.status().name()));
      }
      List<SourceClaimV1> claims = new ArrayList<SourceClaimV1>();
      for (LiveRuntimeClientV1.DividendClaimViewV1 claim : source.claims()) {
        claims.add(
            new SourceClaimV1(
                claim.claimId(),
                claim.actionId(),
                claim.accountId(),
                claim.instrumentId(),
                claim.quantityUnits(),
                claim.direction().name(),
                claim.amountMinorUnits(),
                claim.recordDay()));
      }
      List<SourceReceiptV1> receipts = new ArrayList<SourceReceiptV1>();
      for (LiveRuntimeClientV1.DividendPaymentReceiptViewV1 receipt : source.paymentReceipts()) {
        receipts.add(
            new SourceReceiptV1(
                receipt.claimId(),
                receipt.actionId(),
                receipt.status().name(),
                receipt.previousCumulativePaidMinorUnits(),
                receipt.paymentAmountMinorUnits(),
                receipt.cumulativePaidMinorUnits(),
                receipt.remainingAmountMinorUnits(),
                receipt.observedDay()));
      }
      List<SourcePaymentItemV1> items = new ArrayList<SourcePaymentItemV1>();
      for (LiveRuntimeClientV1.DividendPaymentItemViewV1 item : source.paymentItems()) {
        items.add(
            new SourcePaymentItemV1(
                item.claimId(),
                item.actionId(),
                item.accountId(),
                item.instrumentId(),
                item.direction().name(),
                item.claimAmountMinorUnits(),
                item.cumulativePaidMinorUnits(),
                item.remainingAmountMinorUnits()));
      }
      return new SourceViewV1(
          source.observation().sequence(),
          source.serviceDay(),
          source.activeScenario().orElse(null),
          actions,
          claims,
          receipts,
          items);
    }
  }

  static final class SourceActionV1 {
    final String actionId;
    final String companyId;
    final String instrumentId;
    final long announceDay;
    final long recordDay;
    final long exDay;
    final long payDay;
    final long amountPerShareMinorUnits;
    final String status;

    SourceActionV1(
        String actionId,
        String companyId,
        String instrumentId,
        long announceDay,
        long recordDay,
        long exDay,
        long payDay,
        long amountPerShareMinorUnits,
        String status) {
      this.actionId = actionId;
      this.companyId = companyId;
      this.instrumentId = instrumentId;
      this.announceDay = announceDay;
      this.recordDay = recordDay;
      this.exDay = exDay;
      this.payDay = payDay;
      this.amountPerShareMinorUnits = amountPerShareMinorUnits;
      this.status = status;
    }
  }

  static final class SourceClaimV1 {
    final String claimId;
    final String actionId;
    final String accountId;
    final String instrumentId;
    final long quantityUnits;
    final String direction;
    final long amountMinorUnits;
    final long recordDay;

    SourceClaimV1(
        String claimId,
        String actionId,
        String accountId,
        String instrumentId,
        long quantityUnits,
        String direction,
        long amountMinorUnits,
        long recordDay) {
      this.claimId = claimId;
      this.actionId = actionId;
      this.accountId = accountId;
      this.instrumentId = instrumentId;
      this.quantityUnits = quantityUnits;
      this.direction = direction;
      this.amountMinorUnits = amountMinorUnits;
      this.recordDay = recordDay;
    }
  }

  static final class SourceReceiptV1 {
    final String claimId;
    final String actionId;
    final String status;
    final long previousCumulativePaidMinorUnits;
    final long paymentAmountMinorUnits;
    final long cumulativePaidMinorUnits;
    final long remainingAmountMinorUnits;
    final long observedDay;

    SourceReceiptV1(
        String claimId,
        String actionId,
        String status,
        long previousCumulativePaidMinorUnits,
        long paymentAmountMinorUnits,
        long cumulativePaidMinorUnits,
        long remainingAmountMinorUnits,
        long observedDay) {
      this.claimId = claimId;
      this.actionId = actionId;
      this.status = status;
      this.previousCumulativePaidMinorUnits = previousCumulativePaidMinorUnits;
      this.paymentAmountMinorUnits = paymentAmountMinorUnits;
      this.cumulativePaidMinorUnits = cumulativePaidMinorUnits;
      this.remainingAmountMinorUnits = remainingAmountMinorUnits;
      this.observedDay = observedDay;
    }
  }

  static final class SourcePaymentItemV1 {
    final String claimId;
    final String actionId;
    final String accountId;
    final String instrumentId;
    final String direction;
    final long claimAmountMinorUnits;
    final long cumulativePaidMinorUnits;
    final long remainingAmountMinorUnits;

    SourcePaymentItemV1(
        String claimId,
        String actionId,
        String accountId,
        String instrumentId,
        String direction,
        long claimAmountMinorUnits,
        long cumulativePaidMinorUnits,
        long remainingAmountMinorUnits) {
      this.claimId = claimId;
      this.actionId = actionId;
      this.accountId = accountId;
      this.instrumentId = instrumentId;
      this.direction = direction;
      this.claimAmountMinorUnits = claimAmountMinorUnits;
      this.cumulativePaidMinorUnits = cumulativePaidMinorUnits;
      this.remainingAmountMinorUnits = remainingAmountMinorUnits;
    }
  }
}
