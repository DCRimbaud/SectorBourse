/*
 * 职责：把分红 UI 最小数值/状态输入转发给 Rust ABI80，并按 ID 回映原始公告、claim、回执和支付项 DTO。
 * 边界：只序列化、严格解析和映射对象引用，不决定状态、排序、可支付性或原因码。
 * 失败语义：Rust 拒绝、畸形协议或未知对象引用 fail-closed，禁止本地重算分红状态机。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendActionUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendClaimUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendPaymentItemUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendReceiptUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendUiViewV1;

/** 玩家分红页状态机的 Starsector Rust 端口。 */
final class StarsectorDividendUiProjectionV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion",
                  "status",
                  "state",
                  "actionIds",
                  "claimIds",
                  "receiptIds",
                  "payments",
                  "diagnosticCode")));
  private static final Set<String> PAYMENT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(Arrays.asList("claimId", "actionId", "canPay", "reasonCode")));

  static final StarsectorDividendUiProjectionV1 INSTANCE =
      new StarsectorDividendUiProjectionV1(SectorBourseNativeBridge::projectDividendUi);

  private final UnaryOperator<String> nativeCall;

  StarsectorDividendUiProjectionV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  DividendUiPresenterV1.ProjectionV1 project(
      Optional<DividendUiViewV1> view, String selectedActionId) {
    Objects.requireNonNull(view, "view");
    Mapping mapping = Mapping.from(view.orElse(null));
    String response;
    try {
      response = nativeCall.apply(requestJson(view.orElse(null), selectedActionId));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("dividend UI projection native call failed", failure);
    }
    return parseResponse(response, mapping);
  }

  static String requestJson(DividendUiViewV1 view, String selectedActionId) {
    StringBuilder request = new StringBuilder(512).append("{\"view\":");
    if (view == null) {
      request.append("null");
    } else {
      request.append("{\"serviceDay\":").append(view.serviceDay()).append(",\"actions\":[");
      int index = 0;
      for (DividendActionUiV1 action : view.actions()) {
        if (index++ > 0) {
          request.append(',');
        }
        request
            .append("{\"actionId\":")
            .append(quoted(action.actionId()))
            .append(",\"payDay\":")
            .append(action.payDay())
            .append(",\"status\":")
            .append(quoted(action.status().name()))
            .append(",\"quoteAvailable\":")
            .append(action.quoteAvailable())
            .append('}');
      }
      request.append("],\"claims\":[");
      index = 0;
      for (DividendClaimUiV1 claim : view.claims()) {
        if (index++ > 0) {
          request.append(',');
        }
        request.append("{\"claimId\":").append(quoted(claim.claimId())).append('}');
      }
      request.append("],\"receipts\":[");
      index = 0;
      for (DividendReceiptUiV1 receipt : view.receipts()) {
        if (index++ > 0) {
          request.append(',');
        }
        request
            .append("{\"claimId\":")
            .append(quoted(receipt.claimId()))
            .append(",\"status\":")
            .append(quoted(receipt.status().name()))
            .append('}');
      }
      request.append("],\"paymentItems\":[");
      index = 0;
      for (DividendPaymentItemUiV1 item : view.paymentItems()) {
        if (index++ > 0) {
          request.append(',');
        }
        request
            .append("{\"claimId\":")
            .append(quoted(item.claimId()))
            .append(",\"actionId\":")
            .append(quoted(item.actionId()))
            .append(",\"remainingAmountMinorUnits\":")
            .append(item.remainingAmountMinorUnits())
            .append('}');
      }
      request.append(']');
      request.append('}');
    }
    return request
        .append(",\"selectedActionId\":")
        .append(selectedActionId == null ? "null" : quoted(selectedActionId))
        .append('}')
        .toString();
  }

  static DividendUiPresenterV1.ProjectionV1 parseResponse(String response, Mapping mapping) {
    if (response == null) {
      throw new IllegalStateException("dividend UI response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("dividend UI response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("dividend UI response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("dividend UI response schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || root.get("state") != null
          || !emptyList(root.get("actionIds"))
          || !emptyList(root.get("claimIds"))
          || !emptyList(root.get("receiptIds"))
          || !emptyList(root.get("payments"))) {
        throw new IllegalStateException("dividend UI failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"PROJECTED".equals(status) || diagnostic != null) {
      throw new IllegalStateException("dividend UI success payload is inconsistent");
    }
    DividendUiPresenterV1.StateV1 state;
    try {
      state = DividendUiPresenterV1.StateV1.valueOf(requiredString(root.get("state"), "state"));
    } catch (RuntimeException failure) {
      throw new IllegalStateException("dividend UI state is invalid", failure);
    }
    List<DividendActionUiV1> actions =
        mapUnique(root.get("actionIds"), mapping.actions, "actionIds");
    List<DividendClaimUiV1> claims = mapUnique(root.get("claimIds"), mapping.claims, "claimIds");
    List<DividendReceiptUiV1> receipts =
        mapUnique(root.get("receiptIds"), mapping.receipts, "receiptIds");
    List<DividendUiPresenterV1.PaymentViewV1> payments =
        parsePayments(root.get("payments"), mapping);
    return new DividendUiPresenterV1.ProjectionV1(state, actions, claims, receipts, payments);
  }

  private static List<DividendUiPresenterV1.PaymentViewV1> parsePayments(
      Object value, Mapping mapping) {
    if (!(value instanceof List)) {
      throw new IllegalStateException("dividend UI payments is not a list");
    }
    List<DividendUiPresenterV1.PaymentViewV1> result =
        new ArrayList<DividendUiPresenterV1.PaymentViewV1>();
    Set<String> seen = new LinkedHashSet<String>();
    for (Object entry : (List<?>) value) {
      if (!(entry instanceof Map)) {
        throw new IllegalStateException("dividend UI payment is not an object");
      }
      Map<?, ?> payment = (Map<?, ?>) entry;
      if (!payment.keySet().equals(PAYMENT_FIELDS)) {
        throw new IllegalStateException("dividend UI payment fields are not canonical");
      }
      String claimId = requiredString(payment.get("claimId"), "claimId");
      String actionId = requiredString(payment.get("actionId"), "actionId");
      String key = actionId + "\u0000" + claimId;
      if (!seen.add(key)) {
        throw new IllegalStateException("dividend UI payment reference is duplicated");
      }
      DividendPaymentItemUiV1 item = mapping.paymentItems.get(key);
      if (item == null) {
        throw new IllegalStateException("dividend UI returned unknown payment item " + key);
      }
      Object canPay = payment.get("canPay");
      if (!(canPay instanceof Boolean)) {
        throw new IllegalStateException("dividend UI payment canPay is invalid");
      }
      String reasonCode = requiredString(payment.get("reasonCode"), "reasonCode");
      result.add(
          new DividendUiPresenterV1.PaymentViewV1(
              item, mapping.receipts.get(claimId), ((Boolean) canPay).booleanValue(), reasonCode));
    }
    return Collections.unmodifiableList(result);
  }

  private static <T> List<T> mapUnique(Object value, Map<String, T> source, String label) {
    if (!(value instanceof List)) {
      throw new IllegalStateException("dividend UI " + label + " is not a list");
    }
    List<T> result = new ArrayList<T>();
    Set<String> seen = new LinkedHashSet<String>();
    for (Object entry : (List<?>) value) {
      String id = requiredString(entry, label + " element");
      if (!seen.add(id) || !source.containsKey(id)) {
        throw new IllegalStateException("dividend UI " + label + " reference is invalid");
      }
      result.add(source.get(id));
    }
    return Collections.unmodifiableList(result);
  }

  private static boolean emptyList(Object value) {
    return value instanceof List && ((List<?>) value).isEmpty();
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

  static final class Mapping {
    private final Map<String, DividendActionUiV1> actions;
    private final Map<String, DividendClaimUiV1> claims;
    private final Map<String, DividendReceiptUiV1> receipts;
    private final Map<String, DividendPaymentItemUiV1> paymentItems;

    private Mapping(
        Map<String, DividendActionUiV1> actions,
        Map<String, DividendClaimUiV1> claims,
        Map<String, DividendReceiptUiV1> receipts,
        Map<String, DividendPaymentItemUiV1> paymentItems) {
      this.actions = actions;
      this.claims = claims;
      this.receipts = receipts;
      this.paymentItems = paymentItems;
    }

    static Mapping from(DividendUiViewV1 view) {
      Map<String, DividendActionUiV1> actions = new LinkedHashMap<String, DividendActionUiV1>();
      Map<String, DividendClaimUiV1> claims = new LinkedHashMap<String, DividendClaimUiV1>();
      Map<String, DividendReceiptUiV1> receipts = new LinkedHashMap<String, DividendReceiptUiV1>();
      Map<String, DividendPaymentItemUiV1> paymentItems =
          new LinkedHashMap<String, DividendPaymentItemUiV1>();
      if (view != null) {
        for (DividendActionUiV1 action : view.actions()) {
          actions.put(action.actionId(), action);
        }
        for (DividendClaimUiV1 claim : view.claims()) {
          claims.put(claim.claimId(), claim);
        }
        for (DividendReceiptUiV1 receipt : view.receipts()) {
          receipts.put(receipt.claimId(), receipt);
        }
        for (DividendPaymentItemUiV1 item : view.paymentItems()) {
          paymentItems.put(item.actionId() + "\u0000" + item.claimId(), item);
        }
      }
      return new Mapping(actions, claims, receipts, paymentItems);
    }
  }
}
