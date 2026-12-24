/*
 * 职责：把分红 UI 最小数值/状态输入转发给 Rust ABI80 typed 操作，并按 ID 回映原始 DTO。
 * 边界：只映射、校验生成结果和映射对象引用，不决定状态、排序、可支付性或原因码。
 * 失败语义：Rust 拒绝、畸形协议或未知对象引用 fail-closed，禁止本地重算分红状态机。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendActionUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendClaimUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendPaymentItemUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendReceiptUiV1;
import org.sectorbourse.adapters.starsector.ui.DividendUiProvider.DividendUiViewV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbDividendUiProjectionActionRequestV1T;
import sxb.protocol.SxbDividendUiProjectionClaimRequestV1T;
import sxb.protocol.SxbDividendUiProjectionPaymentItemRequestV1T;
import sxb.protocol.SxbDividendUiProjectionPaymentResultV1T;
import sxb.protocol.SxbDividendUiProjectionReceiptRequestV1T;
import sxb.protocol.SxbDividendUiProjectionViewRequestV1T;
import sxb.protocol.SxbOp080ProjectDividendUiRequestV1T;
import sxb.protocol.SxbOp080ProjectDividendUiResultV1T;

/** 玩家分红页状态机的 Starsector Rust 端口。 */
final class StarsectorDividendUiProjectionV1 {
  static final StarsectorDividendUiProjectionV1 INSTANCE =
      new StarsectorDividendUiProjectionV1(StarsectorDividendUiProjectionV1::invokeTyped);

  private final Function<SxbOp080ProjectDividendUiRequestV1T, SxbOp080ProjectDividendUiResultV1T>
      nativeCall;

  StarsectorDividendUiProjectionV1(
      Function<SxbOp080ProjectDividendUiRequestV1T, SxbOp080ProjectDividendUiResultV1T>
          nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  DividendUiPresenterV1.ProjectionV1 project(
      Optional<DividendUiViewV1> view, String selectedActionId) {
    Objects.requireNonNull(view, "view");
    Mapping mapping = Mapping.from(view.orElse(null));
    SxbOp080ProjectDividendUiResultV1T response;
    try {
      response = nativeCall.apply(request(view.orElse(null), selectedActionId));
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("dividend UI projection native call failed", failure);
    }
    return validate(response, mapping);
  }

  static SxbOp080ProjectDividendUiRequestV1T request(
      DividendUiViewV1 view, String selectedActionId) {
    SxbOp080ProjectDividendUiRequestV1T request = new SxbOp080ProjectDividendUiRequestV1T();
    request.setSelectedActionId(selectedActionId);
    if (view == null) {
      request.setView(null);
      return request;
    }
    SxbDividendUiProjectionViewRequestV1T target = new SxbDividendUiProjectionViewRequestV1T();
    target.setServiceDay(view.serviceDay());
    SxbDividendUiProjectionActionRequestV1T[] actions =
        new SxbDividendUiProjectionActionRequestV1T[view.actions().size()];
    for (int index = 0; index < view.actions().size(); index++) {
      DividendActionUiV1 action = view.actions().get(index);
      SxbDividendUiProjectionActionRequestV1T actionTarget =
          new SxbDividendUiProjectionActionRequestV1T();
      actionTarget.setActionId(action.actionId());
      actionTarget.setPayDay(action.payDay());
      actionTarget.setStatus(action.status().name());
      actionTarget.setQuoteAvailable(action.quoteAvailable());
      actions[index] = actionTarget;
    }
    SxbDividendUiProjectionClaimRequestV1T[] claims =
        new SxbDividendUiProjectionClaimRequestV1T[view.claims().size()];
    for (int index = 0; index < view.claims().size(); index++) {
      SxbDividendUiProjectionClaimRequestV1T claimTarget =
          new SxbDividendUiProjectionClaimRequestV1T();
      claimTarget.setClaimId(view.claims().get(index).claimId());
      claims[index] = claimTarget;
    }
    SxbDividendUiProjectionReceiptRequestV1T[] receipts =
        new SxbDividendUiProjectionReceiptRequestV1T[view.receipts().size()];
    for (int index = 0; index < view.receipts().size(); index++) {
      DividendReceiptUiV1 receipt = view.receipts().get(index);
      SxbDividendUiProjectionReceiptRequestV1T receiptTarget =
          new SxbDividendUiProjectionReceiptRequestV1T();
      receiptTarget.setClaimId(receipt.claimId());
      receiptTarget.setStatus(receipt.status().name());
      receipts[index] = receiptTarget;
    }
    SxbDividendUiProjectionPaymentItemRequestV1T[] paymentItems =
        new SxbDividendUiProjectionPaymentItemRequestV1T[view.paymentItems().size()];
    for (int index = 0; index < view.paymentItems().size(); index++) {
      DividendPaymentItemUiV1 item = view.paymentItems().get(index);
      SxbDividendUiProjectionPaymentItemRequestV1T itemTarget =
          new SxbDividendUiProjectionPaymentItemRequestV1T();
      itemTarget.setClaimId(item.claimId());
      itemTarget.setActionId(item.actionId());
      itemTarget.setRemainingAmountMinorUnits(item.remainingAmountMinorUnits());
      paymentItems[index] = itemTarget;
    }
    target.setActions(actions);
    target.setClaims(claims);
    target.setReceipts(receipts);
    target.setPaymentItems(paymentItems);
    request.setView(target);
    return request;
  }

  static DividendUiPresenterV1.ProjectionV1 validate(
      SxbOp080ProjectDividendUiResultV1T response, Mapping mapping) {
    if (response == null) {
      throw new IllegalStateException("dividend UI typed result is null");
    }
    DividendUiPresenterV1.StateV1 state;
    try {
      state = DividendUiPresenterV1.StateV1.valueOf(requiredString(response.getState(), "state"));
    } catch (RuntimeException failure) {
      throw new IllegalStateException("dividend UI state is invalid", failure);
    }
    List<DividendActionUiV1> actions =
        mapUnique(response.getActionIds(), mapping.actions, "actionIds");
    List<DividendClaimUiV1> claims = mapUnique(response.getClaimIds(), mapping.claims, "claimIds");
    List<DividendReceiptUiV1> receipts =
        mapUnique(response.getReceiptIds(), mapping.receipts, "receiptIds");
    List<DividendUiPresenterV1.PaymentViewV1> payments =
        validatePayments(response.getPayments(), mapping);
    return new DividendUiPresenterV1.ProjectionV1(state, actions, claims, receipts, payments);
  }

  private static List<DividendUiPresenterV1.PaymentViewV1> validatePayments(
      SxbDividendUiProjectionPaymentResultV1T[] values, Mapping mapping) {
    if (values == null) {
      throw new IllegalStateException("dividend UI payments are missing");
    }
    List<DividendUiPresenterV1.PaymentViewV1> result =
        new ArrayList<DividendUiPresenterV1.PaymentViewV1>(values.length);
    Set<String> seen = new LinkedHashSet<String>();
    for (SxbDividendUiProjectionPaymentResultV1T payment : values) {
      if (payment == null) {
        throw new IllegalStateException("dividend UI payment is missing");
      }
      String claimId = requiredString(payment.getClaimId(), "claimId");
      String actionId = requiredString(payment.getActionId(), "actionId");
      String key = actionId + "\u0000" + claimId;
      if (!seen.add(key)) {
        throw new IllegalStateException("dividend UI payment reference is duplicated");
      }
      DividendPaymentItemUiV1 item = mapping.paymentItems.get(key);
      if (item == null) {
        throw new IllegalStateException("dividend UI returned unknown payment item " + key);
      }
      String reasonCode = requiredString(payment.getReasonCode(), "reasonCode");
      result.add(
          new DividendUiPresenterV1.PaymentViewV1(
              item, mapping.receipts.get(claimId), payment.getCanPay(), reasonCode));
    }
    return Collections.unmodifiableList(result);
  }

  private static <T> List<T> mapUnique(
      String[] values, java.util.Map<String, T> source, String label) {
    if (values == null) {
      throw new IllegalStateException("dividend UI " + label + " is not a list");
    }
    List<T> result = new ArrayList<T>(values.length);
    Set<String> seen = new LinkedHashSet<String>();
    for (String id : values) {
      id = requiredString(id, label + " element");
      if (!seen.add(id) || !source.containsKey(id)) {
        throw new IllegalStateException("dividend UI " + label + " reference is invalid");
      }
      result.add(source.get(id));
    }
    return Collections.unmodifiableList(result);
  }

  private static String requiredString(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException("dividend UI " + label + " is invalid");
    }
    return value;
  }

  private static SxbOp080ProjectDividendUiResultV1T invokeTyped(
      SxbOp080ProjectDividendUiRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.PROJECT_DIVIDEND_UI,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "dividend-ui:"
                + Objects.toString(request.getSelectedActionId(), "")
                + ":"
                + (request.getView() == null ? "empty" : request.getView().getServiceDay()));
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.PROJECTED);
    return GeneratedLiveOperationBindingsV1.requireResultOp080(response);
  }

  static final class Mapping {
    private final java.util.Map<String, DividendActionUiV1> actions;
    private final java.util.Map<String, DividendClaimUiV1> claims;
    private final java.util.Map<String, DividendReceiptUiV1> receipts;
    private final java.util.Map<String, DividendPaymentItemUiV1> paymentItems;

    private Mapping(
        java.util.Map<String, DividendActionUiV1> actions,
        java.util.Map<String, DividendClaimUiV1> claims,
        java.util.Map<String, DividendReceiptUiV1> receipts,
        java.util.Map<String, DividendPaymentItemUiV1> paymentItems) {
      this.actions = actions;
      this.claims = claims;
      this.receipts = receipts;
      this.paymentItems = paymentItems;
    }

    static Mapping from(DividendUiViewV1 view) {
      java.util.Map<String, DividendActionUiV1> actions =
          new LinkedHashMap<String, DividendActionUiV1>();
      java.util.Map<String, DividendClaimUiV1> claims =
          new LinkedHashMap<String, DividendClaimUiV1>();
      java.util.Map<String, DividendReceiptUiV1> receipts =
          new LinkedHashMap<String, DividendReceiptUiV1>();
      java.util.Map<String, DividendPaymentItemUiV1> paymentItems =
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
